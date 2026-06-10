package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyPickingOpenNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink
import kotlin.js.Date


fun Widget.onGoToTomographyPickingOpen(viewport: Viewport, project: ProjectData, job: TomographyPickingOpenData) {
	onShow(TomographyPickingOpenView.path(project, job)) {
		viewport.setView(TomographyPickingOpenView(project, job))
	}
}

class TomographyPickingOpenView(override val project: ProjectData, val job: TomographyPickingOpenData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyPickingOpen/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyPickingOpen.get(jobId)
						viewport.setView(TomographyPickingOpenView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyPickingOpenData) = "/project/${project.owner.id}/${project.projectId}/tomographyPickingOpen/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyPickingOpenData) {
			routing.show(path(project, job))
			viewport.setView(TomographyPickingOpenView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPickingOpenData) {
			TomographyPickingOpenView(project, job as TomographyPickingOpenData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-picking"))

	// NOTE: the same instance of these controls should be used for all the tilt series
	private val pickingControls = SingleListParticleControls(project, job)

	private var connector: WebsocketConnector? = null

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Dashboard", icon = "fas fa-tachometer-alt")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyPickingOpenNode.type.iconClass)
					.onGoToTomographyPickingOpen(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPickingOpenData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the tilt series
		val loadingElem = content.loading("Fetching tilt-series ...")
		val data = TiltSeriesesData()
		try {
			delayAtLeast(200) {
				data.loadForProject(job, job.args.finished?.values)
				when (val particles = data.particles) {
					null -> Unit
					is TiltSeriesesParticlesData.Data -> particles.list?.let { pickingControls.load(it) }
					else -> console.warn("Unexpected particles data: ${particles::class.simpleName}, skipping particles list")
				}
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

		val tiltSeriesesElem = Div()
		val listNav = BigListNav(data.tiltSerieses, onSearch=data::searchById) e@{ index ->

			// clear the previous contents
			tiltSeriesesElem.removeAll()

			// get the indexed tilt series, if any
			val tiltSeries = data.tiltSerieses.getOrNull(index)
			if (tiltSeries == null) {
				tiltSeriesesElem.div("No tilt series to show", classes = setOf("empty"))
				return@e
			}

			// show the tilt series content in tabs
			tiltSeriesesElem.nestedLazyTabPanel {

				persistence = Storage::tomographyPickingOpenTabIndex

				addTab("Particles", "fas fa-crosshairs") { lazyTab ->

					val particlesImage = TomoParticlesImage.forProject(project, job, data, tiltSeries, pickingControls)
					particlesImage.onParticlesChange = {
						tiltSeriesStats.picked(data, pickingControls)
					}
					lazyTab.elem.add(particlesImage)

					lazyTab.elem.add(TomoSideViewImage(job.jobId, tiltSeries.id, tiltSeries.sideViewDimsForMeasure()))

					AppScope.launch {
						particlesImage.load()
					}
				}
				addLogTab("Log for ${tiltSeries.id} processed on ${Date(tiltSeries.timestamp).toLocaleString()}") {
					Services.jobs.getLog(job.jobId, tiltSeries.id)
				}
			}
		}

		content.add(listNav)
		content.add(tiltSeriesesElem)

		// start with the newest tilt series
		listNav.showItem(data.tiltSerieses.size - 1, false)

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.tomographyPickingOpen) { signaler, input, output ->

			// tell the server we want to listen to this session
			output.send(RealTimeC2S.ListenToTiltSerieses(job.jobId).toJson())

			signaler.connected()

			// wait for responses from the server
			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> {
						listNav.reshow()
					}
					is RealTimeS2C.UpdatedTiltSeries -> {
						data.update(msg.tiltSeries)
						tiltSeriesStats.increment(data, msg.tiltSeries)
						listNav.newItem()
					}
					else -> Unit
				}
			}
		}
		this@TomographyPickingOpenView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}



	override fun close() {
		connector?.disconnect()
	}
}
