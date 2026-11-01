package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyWarpPreprocessingNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import js.getHTMLElement
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img


fun Widget.onGoToTomographyWarpPreprocessing(viewport: Viewport, project: ProjectData, job: TomographyWarpPreprocessingData) {
	onShow(TomographyWarpPreprocessingView.path(project, job)) {
		viewport.setView(TomographyWarpPreprocessingView(project, job))
	}
}

class TomographyWarpPreprocessingView(override val project: ProjectData, val job: TomographyWarpPreprocessingData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyWarpPreprocessing/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyWarpPreprocessing.get(jobId)
						viewport.setView(TomographyWarpPreprocessingView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyWarpPreprocessingData) = "/project/${project.owner.id}/${project.projectId}/tomographyWarpPreprocessing/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyWarpPreprocessingData) {
			routing.show(path(project, job))
			viewport.setView(TomographyWarpPreprocessingView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyWarpPreprocessingData) {
			TomographyWarpPreprocessingView(project, job as TomographyWarpPreprocessingData).mountBlockContent(ctx, project, job)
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

	private var connector: WebsocketConnector? = null

	/** Mutable map of tilt-series id -> 1-based excluded view indexes. */
	private val excludedIndexesByTiltSeries = mutableMapOf<String, List<Int>>()

	private suspend fun refreshExcludedViews(tiltSeriesId: String) {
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
				navLink(job.numberedName, icon = TomographyWarpPreprocessingNode.type.iconClass)
					.onGoToTomographyWarpPreprocessing(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyWarpPreprocessingData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the tilt series
		val loadingElem = content.loading("Fetching tilt-series ...")
		val data = TiltSeriesesData()
		val pypStats = try {
			delayAtLeast(200) {
				data.loadForProject(job, job.args.finished?.values)
				Services.jobs.pypStats(job.jobId)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		// show tilt series stats
		tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, null)
		bar.add(tiltSeriesStats)

		// show PYP stats
		statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::tomographyWarpPreprocessingTabIndex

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
					TiltSeriesProp.tableColumns
						.toList()
						// pure preprocessing doesn't have particles, so omit that column from the table
						.filter { it != TiltSeriesProp.NumParticles },
					TiltSeriesProp.tableColumns
						.toList()
						// pure preprocessing doesn't have particles, so omit that column from the table
						.filter { it != TiltSeriesProp.NumParticles },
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
					TiltSeriesProp.tableColumns
						.filter { it != TiltSeriesProp.NumParticles },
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

			liveTab = LiveTab(job, data)
			liveTabId = addTab("Tilt Series", "fas fa-desktop") {
				liveTab?.show(it.elem)
			}.id
		}

		AppScope.launch {
			loadAllExcludedViews(data.tiltSerieses)
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.tomographyWarpPreprocessing) { signaler, input, output ->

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
		this@TomographyWarpPreprocessingView.connector = connector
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
		val job: TomographyWarpPreprocessingData,
		val data: TiltSeriesesData
	) {

		private var liveHeader: LiveCurrentItemHeader? = null

		private val tiltSeriesesElem = Div()

		val listNav: BigListNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			// clear the previous contents
			tiltSeriesesElem.clearNavContent()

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

			val tomoPanel = TomoMultiPanel(project, job, data, tiltSeries)
			tomoPanel.onLeaveGridAt = ::showFromGrid
			tomoPanel.seriesInclusion = inclusion
			tomoPanel.onTiltExclusionChanged = { tiltSeriesId ->
				AppScope.launch { refreshExcludedViews(tiltSeriesId) }
			}
			tomoPanel.onTiltExclusionsAppliedToAll = {
				AppScope.launch { loadAllExcludedViews(data.tiltSerieses) }
			}
			tiltSeriesesElem.add(tomoPanel)
			inclusion.wireDatumStatusTab(tomoPanel.tabs, 0, tiltSeries.id)
			AppScope.launch {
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
