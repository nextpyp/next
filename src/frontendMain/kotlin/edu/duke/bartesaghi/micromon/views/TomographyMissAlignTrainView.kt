package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyMissAlignTrainNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Container
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img


fun Widget.onGoToTomographyMissAlignTrain(viewport: Viewport, project: ProjectData, job: TomographyMissAlignTrainData) {
	onShow(TomographyMissAlignTrainView.path(project, job)) {
		viewport.setView(TomographyMissAlignTrainView(project, job))
	}
}

class TomographyMissAlignTrainView(override val project: ProjectData, val job: TomographyMissAlignTrainData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyMissAlignTrain/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyMissAlignTrain.get(jobId)
						viewport.setView(TomographyMissAlignTrainView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyMissAlignTrainData) =
			"/project/${project.owner.id}/${project.projectId}/tomographyMissAlignTrain/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyMissAlignTrainData) {
			routing.show(path(project, job))
			viewport.setView(TomographyMissAlignTrainView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyMissAlignTrainData) {
			TomographyMissAlignTrainView(project, job).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-picking"))

	private var gallery: HyperGallery<TiltSeriesData>? = null
	private var trainingPlots: MissAlignTrainingPlots? = null
	private var latestMetrics: MissAlignTrainingMetrics? = null
	private var connector: WebsocketConnector? = null

	override fun init(viewport: Viewport) {
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyMissAlignTrainNode.type.iconClass)
					.onGoToTomographyMissAlignTrain(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()
		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyMissAlignTrainData) {
		val bar = ctx.bar
		val content = ctx.content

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

		val tiltSeriesStats = TiltSeriesStats()
		tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, null)
		bar.add(tiltSeriesStats)

		val statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		content.lazyTabPanel {
			persistence = Storage::tomographyMissAlignTrainTabIndex

			addTab("Training", "far fa-chart-bar") { lazyTab ->
				trainingPlots = MissAlignTrainingPlots {
					Services.tomographyMissAlignTrain.trainingMetrics(job.jobId).unwrap()
				}.apply {
					lazyTab.elem.add(this)
					// the websocket may have delivered metrics before this tab was first opened
					latestMetrics?.let { setMetrics(it) } ?: load()
				}
			}

			addTab("Gallery", "fas fa-image") { lazyTab ->
				gallery = HyperGallery(data.tiltSerieses, ImageSizes.from(ImageSize.Small)).apply {
					html = { tiltSeries ->
						listenToImageSize(document.create.img(src = tiltSeries.imageUrl(job, ImageSize.Small)))
					}
					linker = { _, index -> }
					lazyTab.elem.add(this)
					update()
				}
			}
		}

		val connector = WebsocketConnector(RealTimeServices.tomographyMissAlignTrain) { signaler, input, output ->
			output.send(RealTimeC2S.ListenToTiltSerieses(job.jobId).toJson())
			signaler.connected()
			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> statsLine.stats = msg.pypStats
					is RealTimeS2C.UpdatedTiltSeries -> {
						data.update(msg.tiltSeries)
						tiltSeriesStats.increment(data, msg.tiltSeries)
						gallery?.update()
					}
					is RealTimeS2C.MissAlignTrainingMetricsUpdated -> {
						latestMetrics = msg.metrics
						trainingPlots?.setMetrics(msg.metrics)
					}
					else -> Unit
				}
			}
		}
		this.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}

	override fun close() {
		trainingPlots?.close()
		connector?.disconnect()
	}
}