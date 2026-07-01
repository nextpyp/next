package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleDenoisingTrainingNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.navbar.navLink


fun Widget.onGoToSingleParticleDenoisingTraining(viewport: Viewport, project: ProjectData, job: SingleParticleDenoisingTrainingData) {
	onShow(SingleParticleDenoisingTrainingView.path(project, job)) {
		viewport.setView(SingleParticleDenoisingTrainingView(project, job))
	}
}

class SingleParticleDenoisingTrainingView(override val project: ProjectData, val job: SingleParticleDenoisingTrainingData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleDenoisingTraining/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleDenoisingTraining.get(jobId)
						viewport.setView(SingleParticleDenoisingTrainingView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleDenoisingTrainingData) = "/project/${project.owner.id}/${project.projectId}/singleParticleDenoisingTraining/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleDenoisingTrainingData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleDenoisingTrainingView(project, job))
		}


		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleDenoisingTrainingData) {
			SingleParticleDenoisingTrainingView(project, job as SingleParticleDenoisingTrainingData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "single-particle-preprocessing"))

	private var micrographStatsElem = null as Div?

	private var tabs: LazyTabPanel? = null
	private var statsLine: PypStatsLine? = null

	private var connector: WebsocketConnector? = null

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Dashboard", icon = "fas fa-tachometer-alt")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = SingleParticleDenoisingTrainingNode.type.iconClass)
					.onGoToSingleParticleDenoisingTraining(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleDenoisingTrainingData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the micrographs
		val loadingElem = content.loading("Fetching micrographs ...")
		val (micrographs, pypStats) = try {
			delayAtLeast(200) {
				Pair(
					Services.jobs.getMicrographs(job.jobId)
						.sortedBy { it.timestamp }
						.toMutableList(),
					Services.jobs.pypStats(job.jobId)
				)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		// show micrograph stats
		micrographStatsElem = bar.div("", classes = setOf("micrograph-stats"))
		updateMicrographStats(micrographs)

		// show PYP stats
		statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::singleParticleDenoisingTrainingTabIndex

			addTab("Training Loss", "far fa-chart-bar") { lazyTab ->
				PlotsTab(lazyTab.elem)
			}
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.singleParticleDenoisingTrain) { signaler, input, output ->

			// tell the server we want to listen to this session
			output.send(RealTimeC2S.ListenToSingleParticlePreprocessing(job.jobId).toJson())

			signaler.connected()

			// wait for responses from the server
			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> {
						statsLine?.stats = msg.pypStats
					}
					is RealTimeS2C.UpdatedMicrograph -> updateMicrograph(msg.micrograph, micrographs)
					else -> Unit
				}
			}
		}
		this@SingleParticleDenoisingTrainingView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}



	override fun close() {
		connector?.disconnect()
	}

	private fun updateMicrographStats(micrographs: List<MicrographMetadata>) {
		val numMicrographs = micrographs.size.formatWithDigitGroupsSeparator()
		micrographStatsElem?.content = "Total: $numMicrographs micrographs"
	}

	private fun updateMicrograph(micrograph: MicrographMetadata, micrographs: MutableList<MicrographMetadata>) {

		// update the main list, if needed
		val index = micrographs.indexOfFirst { it.id == micrograph.id }
		if (index >= 0) {
			micrographs[index] = micrograph
		} else {
			micrographs.add(micrograph)
		}

		updateMicrographStats(micrographs)
	}

	private inner class PlotsTab(
		elem: Container
	) {

		init {
			elem.add(SizedPanel("Model loss", Storage.singleParticleDenoisingTrainingResultsSize).apply {
				val img = image(ISingleParticleDenoisingTrainingService.trainResultsPath(job.jobId), classes = setOf("full-width-image"))
				img?.refresh()
				// set the panel resize handler
				onResize = { newSize: ImageSize ->
					img.src = ISingleParticleDenoisingTrainingService.trainResultsPath(job.jobId)
					Storage.singleParticleDenoisingTrainingResultsSize = newSize
				}
			})
		}
	}
}
