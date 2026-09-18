package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.*
import edu.duke.bartesaghi.micromon.pyp.relionClassifyHelicalSelectionByDendrogram
import edu.duke.bartesaghi.micromon.pyp.relionClassifyNrSplit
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
	private val splitStates = linkedMapOf<Int, SplitState>()

	private class SplitState(
		val list: ArrayList<TwoDClassesData>,
		val descriptionElem: Div,
		val gallery: TwoDClassGallery
	) {
		var nav: BigListNav? = null
	}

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

		val argValues = job.newestArgValues()?.toArgValues(pypArgs)
		val showClusteringTab = argValues?.relionClassifyHelicalSelectionByDendrogram() == true
		val nrSplit = argValues?.relionClassifyNrSplit() ?: 1
		val observedSplits = twoDClasses.mapNotNull { it.resolvedSplitIndex() }.distinct().sorted()
		val splitIndexes = when {
			nrSplit > 1 -> (1..nrSplit).toList()
			observedSplits.size > 1 -> observedSplits
			else -> emptyList()
		}

		list.addAll(twoDClasses)

		// populate the status bar — same two-line format as the pre-processing block
		val d = job.asDynamic()
		val numClasses = (d.numClasses as? Number)?.toLong() ?: 0L
		val numParticles = (d.numParticles as? Number)?.toLong() ?: 0L
		val splitLabel = if (splitIndexes.size > 1) {
			", ${splitIndexes.size} splits"
		} else {
			""
		}
		bar.div(
			"Total: ${numClasses.formatWithDigitGroupsSeparator()} class(es), ${numParticles.formatWithDigitGroupsSeparator()} extracted particles$splitLabel",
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
				val split = msg.twoDClasses.resolvedSplitIndex()
				val splitState = split?.let { splitStates[it] }
				if (splitState != null) {
					splitState.list.add(msg.twoDClasses)
					splitState.nav?.newItem()
				} else {
					nav?.newItem()
				}
			}
			is RealTimeS2C.ClearedTwoDClasses -> {
				list.clear()
				nav?.cleared()
				splitStates.values.forEach { state ->
					state.list.clear()
					state.nav?.cleared()
					showClasses(state.list, state.nav, state.descriptionElem, state.gallery)
				}
				updateImage()
			}
				else -> Unit
			}
			}
		}
		this@SingleParticleClass2dView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		connector.connect()

		if (splitIndexes.size > 1) {
			content.lazyTabPanel {
				persistence = Storage::singleParticleClass2dRefinementTabIndex
				for (split in splitIndexes) {
					val splitList = ArrayList(twoDClasses.filter { it.resolvedSplitIndex() == split }.sortedBy { it.created })
					val splitState = SplitState(
						list = splitList,
						descriptionElem = Div(classes = setOf("description")),
						gallery = TwoDClassGallery(showPills = false)
					)
					splitStates[split] = splitState
					addTab("Split $split", "fas fa-th-large") { lazyTab ->
						val splitNav = BigListNav(
							items = splitState.list,
							initialIndex = splitState.list.indices.lastOrNull(),
							initialLive = true,
							has100 = false,
							onShow = { showClasses(splitState.list, splitState.nav, splitState.descriptionElem, splitState.gallery) }
						)
						splitState.nav = splitNav
						lazyTab.elem.addCssClass("classes-tab")
						lazyTab.elem.div(classes = setOf("controls")) {
							add(splitNav)
							add(splitState.descriptionElem)
						}
						lazyTab.elem.add(splitState.gallery)
						showClasses(splitState.list, splitState.nav, splitState.descriptionElem, splitState.gallery)
					}
					if (showClusteringTab) {
						addTab("Clustering (split $split)", "fas fa-file-pdf") { lazyTab ->
							lazyTab.elem.addCssClass("pdf-tab")
							lazyTab.elem.div(classes = setOf("pdf-viewer")) {
								add(pdfViewer(ISingleParticleClass2dRefinementService.logfilePdfPath(job.jobId, split)))
							}
						}
					}
				}
			}
			return
		}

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

	private fun showClasses(
		items: List<TwoDClassesData>,
		nav: BigListNav?,
		descriptionElem: Div,
		gallery: TwoDClassGallery
	) {
		descriptionElem.content = ""
		if (items.isEmpty()) {
			gallery.classes = emptyList()
			gallery.metadataLabels = emptyList()
			return
		}
		val currentIndex = nav?.currentIndex
			?: run {
				gallery.classes = emptyList()
				return
			}
		val twoDClasses = items.getOrNull(currentIndex)
			?: run {
				gallery.classes = emptyList()
				return
			}
		descriptionElem.content = "Iteration ${currentIndex + 1} at ${Date(twoDClasses.created).toLocaleString()}"
		gallery.imageUrl = { classNum, size -> twoDClasses.classImageUrlJob(classNum, size) }
		gallery.metadataLabels = twoDClasses.metadataLabels
		gallery.classes = twoDClasses.classes
	}

	private fun updateImage() {
		showClasses(list, nav, descriptionElem, gallery)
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
