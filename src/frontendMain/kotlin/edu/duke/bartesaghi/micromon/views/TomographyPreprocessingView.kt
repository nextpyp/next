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
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPreprocessingData) {
			TomographyPreprocessingView(project, job as TomographyPreprocessingData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-preprocessing"))

	private var tiltSeriesStats = TiltSeriesStats()

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<TiltSeriesData>? = null
	private var filterTable: FilterTable<TiltSeriesData>? = null
	private var scatter: ScatterSelect<TiltSeriesData>? = null
	private val inclusion = InclusionPropagation(job.jobId)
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
			filterTable?.update()
			scatter?.update()
		} catch (_: Throwable) {
			excludedIndexesByTiltSeries.remove(tiltSeriesId)
			gallery?.update()
			filterTable?.update()
			scatter?.update()
		}
	}

	private suspend fun loadAllExcludedViews(tiltSerieses: List<TiltSeriesData>) {
		try {
			tiltSerieses.forEach { ts ->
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
		filterTable?.update()
		scatter?.update()
	}

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyPreprocessingNode.type.iconClass)
					.onGoToTomographyPreprocessing(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPreprocessingData) {
		val bar = ctx.bar
		val content = ctx.content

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
			return
		} finally {
			content.remove(loadingElem)
		}

		val args = try {
			delayAtLeast(200) {
				TomographyPreprocessingNode.pypArgs.get()
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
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
						elem.add(TiltSeriesImage(project, job, tiltSeries).apply {
							loadParticles()
						})
						elem.add(TiltSeries1DPlot(job, tiltSeries).apply {
							loadData()
						})
						elem.add(TiltSeries2DPlot(job, tiltSeries))
					},
					onOpenDatum = { index, _ -> showTiltSeries(index, true) },
					excludedViews = { ts -> excludedIndexesByTiltSeries[ts.id] },
					filterer = FilterTable.Filterer(
						save = { filter -> Services.blocks.saveFilter(job.jobId, filter, PreprocessingFilterType.TABLE) },
						delete = { name -> Services.blocks.deleteFilter(job.jobId, name, PreprocessingFilterType.TABLE) },
						names = { Services.blocks.listFilters(job.jobId, PreprocessingFilterType.TABLE) },
						get = { name -> Services.blocks.getFilter(job.jobId, name, PreprocessingFilterType.TABLE) }
					)
				).apply {
					lazyTab.elem.add(this)
					load()
					inclusion.attachFilterTable(this)
				}
			}

			addTab("Scatter", "fas fa-braille") { lazyTab ->
				scatter = jobScatterSelect(
					data.tiltSerieses,
					TiltSeriesProp.tableColumns,
					writable = project.canWrite(),
					jobId = job.jobId,
					inclusion = inclusion,
				
				showDetail = { elem, index, tiltSeries ->
						elem.add(TiltSeriesImage(project, job, tiltSeries).apply {
							loadParticles()
						})
						elem.add(TiltSeries1DPlot(job, tiltSeries).apply {
							loadData()
						})
						elem.add(TiltSeries2DPlot(job, tiltSeries))
					},).apply {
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
				inclusion.installGallery(lazyTab.elem, gallery!!)
			}

			liveTab = LiveTab(job, data, tomoRecGenerateHalves = finishedValues?.tomoRecGenerateHalves)
			liveTabId = addTab("Tomograms", "fas fa-desktop") {
				liveTab?.show(it.elem)
			}.id
		}

		// Load excluded views once for the table column and gallery overlays
		AppScope.launch {
			loadAllExcludedViews(data.tiltSerieses)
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
						filterTable?.update(msg.tiltSeries)
						scatter?.update(msg.tiltSeries)
						gallery?.update()
						liveTab?.listNav?.newItem()
					}
					else -> Unit
				}
			}
		}
		this@TomographyPreprocessingView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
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

		private var liveHeader: LiveCurrentItemHeader? = null

		private val tiltSeriesesElem = Div()
		private var tiltSeriesPanelLoadJob: Job? = null

		val listNav: BigListNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			tiltSeriesPanelLoadJob?.cancel()

			// some controls here only work when in the real DOM
			if (tiltSeriesesElem.getHTMLElement() == null) {
				return@e
			}

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.clearNavContent()
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			if (tiltSeriesesElem.getChildren().isEmpty()) {
				tiltSeriesesElem.loading("Loading…")
			}

			tiltSeriesPanelLoadJob = AppScope.launch {
				val half1Exists = Services.jobs.recDataHalf1(job.jobId, tiltSeries.id).isNotEmpty()
				val half2Exists = Services.jobs.recDataHalf2(job.jobId, tiltSeries.id).isNotEmpty()
				val tomoPanel = TomoMultiPanel(project, job, data, tiltSeries, pickingControls, tomoRecGenerateHalves = tomoRecGenerateHalves, half1Exists = half1Exists, half2Exists = half2Exists)
				tomoPanel.onLeaveGridAt = ::showFromGrid
				tomoPanel.seriesInclusion = inclusion
				tomoPanel.onTiltExclusionChanged = { tiltSeriesId ->
					AppScope.launch { refreshGalleryExclusions(tiltSeriesId) }
				}
				tomoPanel.onTiltExclusionsAppliedToAll = {
					AppScope.launch { loadAllExcludedViews(data.tiltSerieses) }
				}
				tomoPanel.particlesImage.onParticlesChange = {
					tiltSeriesStats.picked(data, pickingControls)
				}
				tiltSeriesesElem.clearNavContent()
				tiltSeriesesElem.add(tomoPanel)
				inclusion.wireDatumStatusTab(tomoPanel.tabs, 0, tiltSeries.id)
				tomoPanel.load()
			}
		}

		private fun showFromGrid(index: Int) {
			listNav.showItem(index, true)
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab
			liveHeader = inclusion.installLive(elem, listNav, data.tiltSerieses, "Tilt-series")
			elem.add(tiltSeriesesElem)

			// start with the newest tilt series
			listNav.showItem(data.tiltSerieses.size - 1, false)
			listNav.revalidateVisibility()
		}
	}
}
