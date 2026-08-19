package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.*
import edu.duke.bartesaghi.micromon.pyp.relionClassifyHelicalSelectionByDendrogram
import edu.duke.bartesaghi.micromon.pyp.toArgValues
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.Widget
import io.kvision.html.*
import io.kvision.navbar.navLink
import js.unshadow
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.iframe
import kotlin.js.Date


class SingleParticleClass2dView(
	override val project: ProjectData,
	val job: JobData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParamsList(
				"^/project/($urlToken)/($urlToken)/${SingleParticleClass2dRefinementNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = SingleParticleClass2dRefinementNode.getJob(jobId)
						viewport.setView(SingleParticleClass2dView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: JobData): String =
			"/project/${project.owner.id}/${project.projectId}/${SingleParticleClass2dRefinementNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: JobData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleClass2dView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			SingleParticleClass2dView(project, job).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "class2d-view"))

	private val list = ArrayList<TwoDClassesData>()
	private val descriptionElem = Div(classes = setOf("description"))
	private val gallery = TwoDClassGallery(showPills = false)

	private var nav: BigListNav? = null
	private var connector: WebsocketConnector? = null
	private var statsLine: PypStatsLine? = null

	override fun init(viewport: Viewport) {


		val nodeInfo = job.clientInfo

		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = nodeInfo.type.iconClass)
					.onClick { go(viewport, project, job) }
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
		val bar = ctx.bar
		val content = ctx.content
		content.addCssClass("class2d-view")

		val loadingElem = content.loading("Fetching 2D class data ...")
		val (twoDClasses, pypStats, pypArgs) = try {
			delayAtLeast(200) {
				Triple(
					Services.singleParticleClass2dRefinement.getTwoDClasses(job.jobId)
						.sortedBy { it.created },
					Services.jobs.pypStats(job.jobId),
					SingleParticleClass2dRefinementNode.pypArgs.get()
				)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		val showClusteringTab = job.newestArgValues()
			?.toArgValues(pypArgs)
			?.relionClassifyHelicalSelectionByDendrogram() == true

		list.addAll(twoDClasses)

		// populate the status bar — same two-line format as the pre-processing block
		val d = job.asDynamic()
		val numMicrographs = (d.numMicrographs as? Number)?.toLong() ?: 0L
		val numParticles = (d.numParticles as? Number)?.toLong() ?: 0L
		bar.div(
			"Total: ${numMicrographs.formatWithDigitGroupsSeparator()} micrographs, ${numParticles.formatWithDigitGroupsSeparator()} particles",
			classes = setOf("micrograph-stats")
		)
		statsLine = PypStatsLine(pypStats).also { bar.add(it) }

		// listen for live 2D class updates
		val connector = WebsocketConnector(RealTimeServices.reconstruction) { signaler, input, output ->
			output.send(RealTimeC2S.ListenToReconstruction(job.jobId).toJson())
			signaler.connected()
			for (msgstr in input) {
			when (val msg = RealTimeS2C.fromJson(msgstr)) {
				is RealTimeS2C.UpdatedParameters -> {
					statsLine?.stats = msg.pypStats
				}
			is RealTimeS2C.UpdatedTwoDClasses -> {
				list.add(msg.twoDClasses)
				nav?.newItem()
			}
			is RealTimeS2C.ClearedTwoDClasses -> {
				list.clear()
				nav?.cleared()
				updateImage()
			}
				else -> Unit
			}
			}
		}
		this@SingleParticleClass2dView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		connector.connect()

		// navigation bar: one entry per iteration / classes set
		val nav = BigListNav(
			items = list,
			initialIndex = list.indices.lastOrNull(),
			initialLive = true,
			has100 = false,
			onShow = { updateImage() }
		)
		this@SingleParticleClass2dView.nav = nav

		content.lazyTabPanel {
			persistence = Storage::singleParticleClass2dRefinementTabIndex

			addTab("2D Classes", "fas fa-th-large") { lazyTab ->
				lazyTab.elem.addCssClass("classes-tab")
				lazyTab.elem.div(classes = setOf("controls")) {
					add(nav)
					add(descriptionElem)
				}
				lazyTab.elem.add(gallery)
			}

			if (showClusteringTab) {
				addTab("Bi-hierarchical clustering", "fas fa-file-pdf") { lazyTab ->
					lazyTab.elem.addCssClass("pdf-tab")
					lazyTab.elem.div(classes = setOf("pdf-viewer")) {
						add(pdfViewer(ISingleParticleClass2dRefinementService.logfilePdfPath(job.jobId)))
					}
				}
			}
		}

		updateImage()
	}



	private fun updateImage() {

		descriptionElem.content = ""

		if (list.isEmpty()) {
			gallery.classes = emptyList()
			gallery.metadataLabels = emptyList()
			return
		}

		val currentIndex = nav?.currentIndex
			?: run {
				gallery.classes = emptyList()
				return
			}

		val twoDClasses = list.getOrNull(currentIndex)
			?: run {
				gallery.classes = emptyList()
				return
			}

		descriptionElem.content = "Iteration ${currentIndex + 1} at ${Date(twoDClasses.created).toLocaleString()}"
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlJob(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
	}

	override fun close() {
		connector?.disconnect()
	}
}

private fun pdfViewer(url: String): Widget {
	val iframe = document.create.iframe {
		src = url
	}
	iframe.style.width = "100%"
	iframe.style.height = "100%"
	iframe.style.border = "none"
	return unshadow(iframe, setOf("pdf-embed"))
}
