package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySegmentationClosedNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToTomographySegmentationClosed(viewport: Viewport, project: ProjectData, job: TomographySegmentationClosedData) {
	onShow(TomographySegmentationClosedView.path(project, job)) {
		viewport.setView(TomographySegmentationClosedView(project, job))
	}
}

class TomographySegmentationClosedView(override val project: ProjectData, val job: TomographySegmentationClosedData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographySegmentationClosed/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographySegmentationClosed.get(jobId)
						viewport.setView(TomographySegmentationClosedView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographySegmentationClosedData) = "/project/${project.owner.id}/${project.projectId}/tomographySegmentationClosed/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographySegmentationClosedData) {
			routing.show(path(project, job))
			viewport.setView(TomographySegmentationClosedView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographySegmentationClosedData) {
			TomographySegmentationClosedView(project, job as TomographySegmentationClosedData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-preprocessing"))

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<TiltSeriesData>? = null
	private var filterTable: FilterTable<TiltSeriesData>? = null
	private var scatter: ScatterSelect<TiltSeriesData>? = null
	private val inclusion = InclusionPropagation(job.jobId)
	private var gallery: HyperGallery<TiltSeriesData>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
	private var segmentationTab: SegmentationTab? = null
	// NOTE: the same instance of these controls should be used for all the tilt series
	private val pickingControls = SingleListParticleControls(project, job)

	private var connector: WebsocketConnector? = null

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographySegmentationClosedNode.type.iconClass)
					.onGoToTomographySegmentationClosed(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographySegmentationClosedData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the tilt series
		val loadingElem = content.loading("Fetching tilt-series ...")
		val data = TiltSeriesesData()
		val pypStats = try {
			delayAtLeast(200) {
				data.loadForProject(job, job.args.finished?.values)
				when (val particles = data.particles) {
					null -> Unit
					is TiltSeriesesParticlesData.Data -> particles.list?.let { pickingControls.load(it) }
					is TiltSeriesesParticlesData.VirusMode -> particles.virions.list?.let { pickingControls.load(it) }
				}
				Services.jobs.pypStats(job.jobId)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		// show tilt series stats
		val tiltSeriesStats = TiltSeriesStats()
		tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, pickingControls.list)
		bar.add(tiltSeriesStats)

		// show PYP stats
		val statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// start with the newest tilt series
		val listNav = BigListNav(data.tiltSerieses, onSearch=data::searchById)
		listNav.showItem(data.tiltSerieses.size - 1, false)

		tabs = content.lazyTabPanel {

			persistence = Storage::tomographySegmentationClosedTabIndex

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
					},
					onOpenDatum = { index, _ -> showTiltSeries(index, true) },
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
					linker = { _, index ->
						showTiltSeries(index, true)
					}
				}
				inclusion.installGallery(lazyTab.elem, gallery!!)
			}

			liveTab = LiveTab(data, listNav, tiltSeriesStats)
			liveTabId = addTab("Particles", "fas fa-crosshairs") {
				liveTab?.show(it.elem)
			}.id

			segmentationTab = SegmentationTab(data, listNav)
			addTab("Segmentation", "fas fa-viruses") {
				segmentationTab?.show(it.elem)
			}
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.tomographySegmentationClosed) { signaler, input, output ->

			// tell the server we want to listen to this session
			output.send(RealTimeC2S.ListenToTiltSerieses(job.jobId).toJson())

			signaler.connected()

			// wait for responses from the server
			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> {
						listNav.reshow()
						statsLine.stats = msg.pypStats
					}
					is RealTimeS2C.UpdatedTiltSeries -> {
						data.update(msg.tiltSeries)
						tiltSeriesStats.increment(data, msg.tiltSeries)

						// update tabs
						plots?.update(msg.tiltSeries)
						filterTable?.update(msg.tiltSeries)
						scatter?.update(msg.tiltSeries)
						gallery?.update()
						listNav.newItem()
					}
					else -> Unit
				}
			}
		}
		this@TomographySegmentationClosedView.connector = connector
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
		val data: TiltSeriesesData,
		mainListNav: BigListNav,
		val stats: TiltSeriesStats
	) {

		private val tiltSeriesesElem = Div()

		val listNav = mainListNav.clone e@{ index ->

			// clear the previous contents
			tiltSeriesesElem.clearNavContent()

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			fun addReconstructionContent(container: Container) {
				val particlesImage = TomoParticlesImage.forProject(project, job, data, tiltSeries, pickingControls)
				particlesImage.onParticlesChange = {
					stats.picked(data, pickingControls)
				}
				container.add(particlesImage)
				container.add(TomoSideViewImage(job.jobId, tiltSeries.id, tiltSeries.sideViewDimsForMeasure()))
				AppScope.launch {
					particlesImage.load()
				}
			}

			tiltSeriesesElem.flatLazyTabPanel {
				addTab(tiltSeries.id) { lazyTab ->
					addReconstructionContent(lazyTab.elem)
				}
				addLogTab("Processed on ${Date(tiltSeries.timestamp).toLocaleString()}") {
					Services.jobs.getLog(job.jobId, tiltSeries.id)
				}
			}.also { panel ->
				inclusion.wireDatumStatusTab(panel, 0, tiltSeries.id)
			}
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab
			inclusion.installLive(elem, listNav, data.tiltSerieses, "Tilt-series")
			elem.add(tiltSeriesesElem)

			listNav.reshowLocal()
			listNav.revalidateVisibility()
		}
	}

	private inner class SegmentationTab(
		val data: TiltSeriesesData,
		mainListNav: BigListNav
	) {

		private val tiltSeriesesElem = Div()

		val listNav = mainListNav.clone e@{ index ->

			// clear the previous contents
			tiltSeriesesElem.clearNavContent()

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			tiltSeriesesElem.flatLazyTabPanel {
				addTab("Segmentation") { lazyTab ->
					val thresholds = TomoVirionThresholds(project, job, tiltSeries)
					lazyTab.elem.add(thresholds)
					AppScope.launch {
						thresholds.load()
					}
				}
				addLogTab("Processed on ${Date(tiltSeries.timestamp).toLocaleString()}") {
					Services.jobs.getLog(job.jobId, tiltSeries.id)
				}
			}
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab
			elem.add(listNav)
			elem.add(tiltSeriesesElem)

			listNav.reshowLocal()
		}
	}
}
