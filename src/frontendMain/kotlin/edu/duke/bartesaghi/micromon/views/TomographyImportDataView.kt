package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyImportDataNode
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
import kotlin.js.Date


fun Widget.onGoToTomographyImportData(viewport: Viewport, project: ProjectData, job: TomographyImportDataData) {
	onShow(TomographyImportDataView.path(project, job)) {
		viewport.setView(TomographyImportDataView(project, job))
	}
}

class TomographyImportDataView(override val project: ProjectData, val job: TomographyImportDataData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyImportData/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyImportData.get(jobId)
						viewport.setView(TomographyImportDataView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyImportDataData) = "/project/${project.owner.id}/${project.projectId}/tomographyImportData/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyImportDataData) {
			routing.show(path(project, job))
			viewport.setView(TomographyImportDataView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyImportDataData) {
			TomographyImportDataView(project, job as TomographyImportDataData).mountBlockContent(ctx, project, job)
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

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyImportDataNode.type.iconClass)
					.onGoToTomographyImportData(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyImportDataData) {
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

		// show tilt series stats
		bar.add(tiltSeriesStats)

		// show PYP stats
		statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::tomographyImportDataTabIndex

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
						"${ts.numAutoParticles.formatWithDigitGroupsSeparator()} particle(s)"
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
		this@TomographyImportDataView.connector = connector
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
		val job: TomographyImportDataData,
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

			val tomoPanel = TomoMultiPanel(project, job, data, tiltSeries, pickingControls)
			tomoPanel.onLeaveGridAt = ::showFromGrid
			tomoPanel.seriesInclusion = inclusion
			tomoPanel.particlesImage.onParticlesChange = {
				tiltSeriesStats.picked(data, pickingControls)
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
