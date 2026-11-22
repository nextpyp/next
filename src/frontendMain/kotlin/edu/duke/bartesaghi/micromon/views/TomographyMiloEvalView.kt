package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyMiloEvalNode
import edu.duke.bartesaghi.micromon.pyp.TiltSeriesesData
import edu.duke.bartesaghi.micromon.pyp.detectMiloSkipTomograms
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToTomographyMiloEval(viewport: Viewport, project: ProjectData, job: TomographyMiloEvalData) {
	onShow(TomographyMiloEvalView.path(project, job)) {
		viewport.setView(TomographyMiloEvalView(project, job))
	}
}

class TomographyMiloEvalView(override val project: ProjectData, val job: TomographyMiloEvalData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyMiloEval/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyMiloEval.get(jobId)
						viewport.setView(TomographyMiloEvalView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyMiloEvalData) = "/project/${project.owner.id}/${project.projectId}/tomographyMiloEval/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyMiloEvalData) {
			routing.show(path(project, job))
			viewport.setView(TomographyMiloEvalView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyMiloEvalData) {
			TomographyMiloEvalView(project, job as TomographyMiloEvalData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-milo-eval"))

	private val tiltSeriesStats = TiltSeriesStats()

	private var tabs: LazyTabPanel? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null

	private var connector: WebsocketConnector? = null


	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyMiloEvalNode.type.iconClass)
					.onGoToTomographyMiloEval(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyMiloEvalData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the tilt series
		val loadingElem = content.loading("Fetching tilt-series ...")
		val data = TiltSeriesesData()
		var skipTomograms = false
		val pypStats = try {
			delayAtLeast(200) {
				data.loadForProject(job, job.args.finished?.values)
				// when 3D tomogram visualizations were skipped, the Gallery and Tomograms tabs have no images
				skipTomograms = job.args.finished?.values
					?.toArgValues(TomographyMiloEvalNode.pypArgs.get())
					?.detectMiloSkipTomograms
					?: false
				Services.jobs.pypStats(job.jobId)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		// show tilt series stats
		tiltSeriesStats.set(data)
		bar.add(tiltSeriesStats)

		// show PYP stats
		val statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		tabs = content.lazyTabPanel {

			persistence = Storage::tomographyMiloEvalTabIndex

			addTab("Mapping", "far fa-chart-bar") { lazyTab ->
				PlotsTab(lazyTab.elem)
			}

			addTab("Clusters", "fas fa-th-large") { lazyTab ->
				lazyTab.elem.add(MiloClusterMatrixPanel(
					jobId = job.jobId,
					clusters = job.clusters.ifEmpty {
						(1..job.numClusters).map { MiloClusterInfo(it) }
					},
					initialSelected = job.selectedClusters,
					writable = project.canWrite()
				))
			}

			if (skipTomograms) {
				return@lazyTabPanel
			}

			addTab("Gallery", "fas fa-image") { lazyTab ->
				HyperGallery(data.tiltSerieses, ImageSizes.from(ImageSize.Small)).apply {
					html = { tiltSeries ->
						val url = ITomographyMiloEvalService.results3dTiltSeriesPath(job.jobId, tiltSeries.id, ImageSize.Small)
						listenToImageSize(document.create.img(src = url))
					}
					linker = { _, index ->
						showTiltSeries(index, true)
					}
					lazyTab.elem.add(this)
					update()
				}
			}

			liveTab = LiveTab(data)
			liveTabId = addTab("Tomograms", "fas fa-tv") { lazyTab ->
				liveTab?.show(lazyTab.elem)
			}.id
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.tomographyPicking) { signaler, input, output ->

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
					liveTab?.listNav?.newItem()
				}
					else -> Unit
				}
			}
		}
		this@TomographyMiloEvalView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}



	override fun close() {
		connector?.disconnect()
	}

	private fun showTiltSeries(index: Int, stopLive: Boolean) {

		// make sure the live tab is showing
		liveTabId?.let {
			tabs?.showTab(it)
		}

		liveTab?.listNav?.showItem(index, stopLive)
	}


	private inner class PlotsTab(
		elem: Container
	) {

		// show the file download
		val fileDownload = FileDownloadBadge(
			filetype = ".tbz",
			url = ITomographyMiloEvalService.dataPath(job.jobId),
			filename = "${job.jobId}_milo.tbz",
			loader = { Services.tomographyMiloEval.data(job.jobId) }
		)

		// show the file uplaod
		val fileUpload = FileUpload(
			ITomographyMiloEvalService.uploadPath(job.jobId),
			label = ".parquet",
			filename = "particles.parquet",
			accept = ".parquet"
		)

		init {

			fileDownload.load()

			elem.div(classes = setOf("files")) {
				span("Download:")
				add(fileDownload)
				span("Upload:")
				add(fileUpload)
			}

			elem.add(SizedPanel("Class labels", Storage.miloResults2dSize).apply {
				val img = image(ITomographyMiloEvalService.results2dLabelsPath(job.jobId, size), classes = setOf("full-width-image"))

				// set the panel resize handler
				onResize = { newSize: ImageSize ->
					img.src = ITomographyMiloEvalService.results2dLabelsPath(job.jobId, size)
					Storage.miloResults2dSize = newSize
				}
			})

			elem.add(SizedPanel("UMAP embedding", Storage.miloResults2dLabelsSize).apply {
				val img = image(ITomographyMiloEvalService.results2dPath(job.jobId, size), classes = setOf("full-width-image"))

				// set the panel resize handler
				onResize = { newSize: ImageSize ->
					img.src = ITomographyMiloEvalService.results2dPath(job.jobId, size)
					Storage.miloResults2dLabelsSize = newSize
				}
			})

		}
	}


	private inner class LiveTab(
		val data: TiltSeriesesData
	) {

		private val tiltSeriesesElem = Div()

		val listNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			// clear the previous contents
			tiltSeriesesElem.clearNavContent()

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			tiltSeriesesElem.flatLazyTabPanel {
				addTab(tiltSeries.id) { lazyTab ->
					val particlesImage = TomoParticlesImage.forProject(
						project,
						job,
						data,
						tiltSeries,
						particleControls = ShowListParticleControls(ParticlesList.autoParticles3D(job.jobId)),
						spriteUrl = "/kv/jobs/${job.jobId}/data/${tiltSeries.id}/milopypTomogramMontage"
					)
					lazyTab.elem.add(particlesImage)
					AppScope.launch {
						particlesImage.load()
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

			// start with the newest tilt series
			listNav.showItem(data.tiltSerieses.size - 1, false)
		}
	}
}
