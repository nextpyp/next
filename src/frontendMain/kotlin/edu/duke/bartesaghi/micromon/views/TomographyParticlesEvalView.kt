package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyParticlesEvalNode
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


fun Widget.onGoToTomographyParticlesEval(viewport: Viewport, project: ProjectData, job: TomographyParticlesEvalData) {
	onShow(TomographyParticlesEvalView.path(project, job)) {
		viewport.setView(TomographyParticlesEvalView(project, job))
	}
}

class TomographyParticlesEvalView(override val project: ProjectData, val job: TomographyParticlesEvalData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyParticlesEval/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyParticlesEval.get(jobId)
						viewport.setView(TomographyParticlesEvalView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyParticlesEvalData) = "/project/${project.owner.id}/${project.projectId}/tomographyParticlesEval/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyParticlesEvalData) {
			routing.show(path(project, job))
			viewport.setView(TomographyParticlesEvalView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyParticlesEvalData) {
			TomographyParticlesEvalView(project, job as TomographyParticlesEvalData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-picking"))

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<TiltSeriesData>? = null
	private var filterTable: FilterTable<TiltSeriesData>? = null
	private var scatter: ScatterSelect<TiltSeriesData>? = null
	private val inclusion = InclusionPropagation(job.jobId)
	private var gallery: HyperGallery<TiltSeriesData>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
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
				navLink(job.numberedName, icon = TomographyParticlesEvalNode.type.iconClass)
					.onGoToTomographyParticlesEval(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyParticlesEvalData) {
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
					else -> console.warn("Unexpected particles data: ${particles::class.simpleName}, skipping particles list")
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
				TomographyParticlesEvalNode.pypArgs.get()
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		}
		val finishedValues = job.args.finished?.values?.toArgValues(args)

		// show tilt series stats
		val tiltSeriesStats = TiltSeriesStats()
		tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, pickingControls.list)
		bar.add(tiltSeriesStats)

		// show PYP stats
		val statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::tomographyParticlesEvalTabIndex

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

			liveTab = LiveTab(data, tiltSeriesStats,showDenoised=finishedValues?.detectNn3dUseDenoised)
			liveTabId = addTab("Particles", "fas fa-crosshairs") {
				liveTab?.show(it.elem)
			}.id
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.tomographyParticlesEval) { signaler, input, output ->

			// tell the server we want to listen to this session
			output.send(RealTimeC2S.ListenToTiltSerieses(job.jobId).toJson())

			signaler.connected()

			// wait for responses from the server
			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> {
						liveTab?.listNav?.reshow()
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
						liveTab?.listNav?.newItem()
					}
					else -> Unit
				}
			}
		}
		this@TomographyParticlesEvalView.connector = connector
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
		val stats: TiltSeriesStats,
		val showDenoised: Boolean?
	) {

		val tiltSeriesesElem = Div()
		private val denoisedAvailabilityByTiltSeriesId = HashMap<String, Boolean>()
		private var lastRequestedIndex: Int? = null

		val listNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.clearNavContent()
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}
			lastRequestedIndex = index

			AppScope.launch {

				val showDenoisedTab = if (showDenoised == true) {
					denoisedAvailabilityByTiltSeriesId.getOrPut(tiltSeries.id) {
						try {
							Services.jobs.denData(job.jobId, tiltSeries.id).isNotEmpty()
						} catch (t: Throwable) {
							console.warn("Failed to query denoised data availability for tilt series ${tiltSeries.id}", t)
							false
						}
					}
				} else {
					false
				}

				// Ignore stale requests if the user has already selected another tilt series.
				if (lastRequestedIndex != index) {
					return@launch
				}

				val tomoPanel = TomoDualPanel(
					project,
					job,
					data,
					tiltSeries,
					pickingControls = pickingControls,
					showDenoised = showDenoisedTab,
					hideSideViews = false,
					hideDownloadBadges = false,
					hideOriginalTabWhenOnlyTab = true,
					originalTabTitle = tiltSeries.id
				)
				tiltSeriesesElem.clearNavContent()
				tiltSeriesesElem.add(tomoPanel)
				tomoPanel.tabs?.let { inclusion.wireDatumStatusTab(it, 0, tiltSeries.id) }
				tomoPanel.load()
			}
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab (Included/Excluded pill lives on the tilt-series-named tab)
			inclusion.installLive(elem, listNav, data.tiltSerieses, "Tilt-series")
			elem.add(tiltSeriesesElem)

			// start with the newest tilt series
			listNav.showItem(data.tiltSerieses.size - 1, false)
			listNav.revalidateVisibility()
		}
	}
}
