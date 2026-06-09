package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyPreprocessingNode
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import js.getHTMLElement
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink
import kotlinx.coroutines.Job
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToTomographyPreprocessing(viewport: Viewport, project: ProjectData, job: TomographyPreprocessingData) {
	onShow(TomographyPreprocessingView.path(project, job)) {
		viewport.setView(TomographyPreprocessingView(project, job))
	}
}

class TomographyPreprocessingView(override val project: ProjectData, val job: TomographyPreprocessingData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyPreprocessing/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyPreprocessing.get(jobId)
						viewport.setView(TomographyPreprocessingView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyPreprocessingData) = "/project/${project.owner.id}/${project.projectId}/tomographyPreprocessing/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyPreprocessingData) {
			routing.show(path(project, job))
			viewport.setView(TomographyPreprocessingView(project, job))
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-preprocessing"))

	private var tiltSeriesStats = TiltSeriesStats()

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<TiltSeriesData>? = null
	private var filterTable: FilterTable<TiltSeriesData>? = null
	private var gallery: HyperGallery<TiltSeriesData>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
	private var statsLine: PypStatsLine? = null
	// NOTE: the same instance of these controls should be used for all the tilt series
	private val pickingControls = MultiListParticleControls(project, job)

	private var connector: WebsocketConnector? = null

	/** Mutable map of tilt-series id -> 1-based excluded view indexes; used by gallery overlay and refreshed when exclusions change. */
	private val excludedIndexesByTiltSeries = mutableMapOf<String, List<Int>>()

	private suspend fun refreshGalleryExclusions(tiltSeriesId: String) {
		try {
			val excluded = Services.jobs.getTiltExclusions(job.jobId, tiltSeriesId).exclusionsByTiltIndex
				.filter { it.value }
				.keys
				.sorted()
				.map { it + 1 }
			excludedIndexesByTiltSeries[tiltSeriesId] = excluded
			gallery?.update()
		} catch (_: Throwable) {
			excludedIndexesByTiltSeries.remove(tiltSeriesId)
			gallery?.update()
		}
	}

	override fun init(viewport: Viewport) {

		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Dashboard", icon = "fas fa-tachometer-alt")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyPreprocessingNode.type.iconClass)
					.onGoToTomographyPreprocessing(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()
		val bar = layout.bar
		val content = layout.content

		AppScope.launch {

			// load all the tilt series
			val loadingElem = content.loading("Fetching tilt-series ...")
			val data = TiltSeriesesData()
			pickingControls.onListChange = {
				tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, pickingControls.list)
			}
			val pypStats = try {
				delayAtLeast(200) {
					data.loadForProject(job, job.args.finished?.values)
					// load the auto list by default
					when (data.particles) {
						null -> {
							pickingControls.newParticlesType = null
							pickingControls.setList(null)
						}
						is TiltSeriesesParticlesData.VirusMode -> {
							pickingControls.newParticlesType = ParticlesType.Virions3D
							pickingControls.setList(ParticlesList.autoVirions(job.jobId))
						}
						is TiltSeriesesParticlesData.Data -> {
							pickingControls.newParticlesType = ParticlesType.Particles3D
							pickingControls.setList(ParticlesList.autoParticles3D(job.jobId))
						}
					}
					Services.jobs.pypStats(job.jobId)
				}
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			} finally {
				content.remove(loadingElem)
			}

			val args = try {
				delayAtLeast(200) {
					TomographyPreprocessingNode.pypArgs.get()
				}
			} catch (t: Throwable) {
				content.errorMessage(t)
				return@launch
			}
			val finishedValues = job.args.finished?.values?.toArgValues(args)

			// show tilt series stats
			bar.add(tiltSeriesStats)

			// show PYP stats
			statsLine = PypStatsLine(pypStats)
				.also { bar.add(it) }

			// make the tabs panel
			tabs = content.lazyTabPanel {

				persistence = Storage::tomographyPreprocessingTabIndex

				addTab("Plots", "far fa-chart-bar") { lazyTab ->
					plots = PreprocessingPlots(
						data.tiltSerieses,
						goto = { _, index ->
							showTiltSeries(index, true)
						},
						tooltipImageUrl = { it.imageUrl(job, ImageSize.Small) },
					).apply {
						lazyTab.elem.add(this)
						load()
					}
				}

				addTab("Table", "fas fa-table") { lazyTab ->
					filterTable = FilterTable(
						"Tilt Series",
						data.tiltSerieses,
						TiltSeriesProp.tableColumns,
						TiltSeriesProp.tableColumns,
						writable = project.canWrite(),
						showDetail = { elem, index, tiltSeries ->

							// show the tilt series stuff
							elem.div {
								link(tiltSeries.id, classes = setOf("link"))
									.onClick { showTiltSeries(index, true) }
							}
							elem.add(TiltSeriesImage(project, job, tiltSeries).apply {
								loadParticles()
							})
							elem.add(TiltSeries1DPlot(job, tiltSeries).apply {
								loadData()
							})
							elem.add(TiltSeries2DPlot(job, tiltSeries))
						},
						filterer = FilterTable.Filterer(
							save = { filter -> Services.blocks.saveFilter(job.jobId, filter, PreprocessingFilterType.TABLE) },
							delete = { name -> Services.blocks.deleteFilter(job.jobId, name, PreprocessingFilterType.TABLE) },
							names = { Services.blocks.listFilters(job.jobId, PreprocessingFilterType.TABLE) },
							get = { name -> Services.blocks.getFilter(job.jobId, name, PreprocessingFilterType.TABLE) }
						)
					).apply {
						lazyTab.elem.add(this)
						load()
					}
				}

				addTab("Gallery", "fas fa-image") { lazyTab ->
					// Show gallery immediately; load ignored-views overlay in background so display is not blocked
					gallery = HyperGallery(data.tiltSerieses, ImageSizes.from(ImageSize.Small)).apply {
						html = { tiltSeries ->
							listenToImageSize(document.create.img(src = tiltSeries.imageUrl(job, ImageSize.Small)))
						}
						overlayLabel = { ts ->
							excludedIndexesByTiltSeries[ts.id]
								?.takeIf { it.isNotEmpty() }
								?.let { indices -> "${indices.joinToString(", ")} ignored" }
						}
						linker = { _, index ->
							showTiltSeries(index, true)
						}
					}
					lazyTab.elem.add(gallery!!)
					gallery?.update()
					// Fetch exclusion data in background and refresh overlays when ready
					AppScope.launch {
						try {
							data.tiltSerieses.forEach { ts ->
								excludedIndexesByTiltSeries[ts.id] = Services.jobs.getTiltExclusions(job.jobId, ts.id).exclusionsByTiltIndex
									.filter { it.value }
									.keys
									.sorted()
									.map { it + 1 }
							}
						} catch (_: Throwable) {
							excludedIndexesByTiltSeries.clear()
						}
						gallery?.update()
					}
				}

				liveTab = LiveTab(job, data, tomoRecGenerateHalves = finishedValues?.tomoRecGenerateHalves)
				liveTabId = addTab("Tomograms", "fas fa-desktop") {
					liveTab?.show(it.elem)
				}.id
			}

			// open the websocket connection to listen for server-side updates
			val connector = WebsocketConnector(RealTimeServices.tomographyPreprocessing) { signaler, input, output ->

				// tell the server we want to listen to this session
				output.send(RealTimeC2S.ListenToTiltSerieses(job.jobId).toJson())

				signaler.connected()

				// wait for responses from the server
				for (msgstr in input) {
					when (val msg = RealTimeS2C.fromJson(msgstr)) {
						is RealTimeS2C.UpdatedParameters -> {
							statsLine?.stats = msg.pypStats
							liveTab?.listNav?.reshow()
						}
						is RealTimeS2C.UpdatedTiltSeries -> {
							data.update(msg.tiltSeries)
							tiltSeriesStats.increment(data, msg.tiltSeries)

							// update tabs
							plots?.update(msg.tiltSeries)
							filterTable?.update()
							gallery?.update()
							liveTab?.listNav?.newItem()
						}
						else -> Unit
					}
				}
			}
			this@TomographyPreprocessingView.connector = connector
			layout.barRight.add(WebsocketControl(connector))
			bar.visible = true
			connector.connect()
		}
	}

	override fun close() {

		plots?.close()

		connector?.disconnect()
	}

	private fun showTiltSeries(index: Int, stopLive: Boolean) {

		// make sure the live tab is showing
		liveTabId?.let {
			tabs?.showTab(it)
		}

		liveTab?.listNav?.showItem(index, stopLive)
	}

	private inner class LiveTab(
		val job: TomographyPreprocessingData,
		val data: TiltSeriesesData,
		val tomoRecGenerateHalves: Boolean? = null
	) {

		private val tiltSeriesesElem = Div()
		private var tiltSeriesPanelLoadJob: Job? = null

		val listNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			tiltSeriesPanelLoadJob?.cancel()

			// clear the previous contents
			tiltSeriesesElem.removeAll()

			// some controls here only work when in the real DOM
			if (tiltSeriesesElem.getHTMLElement() == null) {
				return@e
			}

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			// show metadata
			tiltSeriesesElem.div(classes = setOf("stats")) {
				div {
					span("Name: ${tiltSeries.id}, processed on ${Date(tiltSeries.timestamp).toLocaleString()}")
					button("Show Log", classes = setOf("log-button")).onClick {
						LogView.showPopup("Log for Tilt Series: ${tiltSeries.id}") {
							Services.jobs.getLog(job.jobId, tiltSeries.id)
						}
					}
				}
			}

			val loadingElem = tiltSeriesesElem.loading("Loading…")
			tiltSeriesesElem.add(loadingElem)
			tiltSeriesPanelLoadJob = AppScope.launch {
				val half1Exists = Services.jobs.recDataHalf1(job.jobId, tiltSeries.id).isNotEmpty()
				val half2Exists = Services.jobs.recDataHalf2(job.jobId, tiltSeries.id).isNotEmpty()
				tiltSeriesesElem.remove(loadingElem)
				val tomoPanel = TomoMultiPanel(project, job, data, tiltSeries, pickingControls, tomoRecGenerateHalves = tomoRecGenerateHalves, half1Exists = half1Exists, half2Exists = half2Exists)
				tomoPanel.onTiltExclusionChanged = { tiltSeriesId ->
					AppScope.launch { refreshGalleryExclusions(tiltSeriesId) }
				}
				tomoPanel.particlesImage.onParticlesChange = {
					tiltSeriesStats.picked(data, pickingControls)
				}
				tiltSeriesesElem.add(tomoPanel)
				tomoPanel.load()
			}
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab
			elem.add(listNav)
			elem.add(tiltSeriesesElem)

			// start with the newest tilt series
			listNav.showItem(data.tiltSerieses.size - 1, false)
		}
	}
}
