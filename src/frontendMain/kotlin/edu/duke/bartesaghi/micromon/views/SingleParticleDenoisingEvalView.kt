package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleDenoisingEvalNode
import edu.duke.bartesaghi.micromon.nodes.SingleParticleDenoisingEvalNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToSingleParticleDenoisingEval(viewport: Viewport, project: ProjectData, job: SingleParticleDenoisingEvalData) {
	onShow(SingleParticleDenoisingEvalView.path(project, job)) {
		viewport.setView(SingleParticleDenoisingEvalView(project, job))
	}
}

class SingleParticleDenoisingEvalView(override val project: ProjectData, val job: SingleParticleDenoisingEvalData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticleDenoisingEval/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticleDenoisingEval.get(jobId)
						viewport.setView(SingleParticleDenoisingEvalView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticleDenoisingEvalData) = "/project/${project.owner.id}/${project.projectId}/singleParticleDenoisingEval/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticleDenoisingEvalData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleDenoisingEvalView(project, job))
		}


		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleDenoisingEvalData) {
			SingleParticleDenoisingEvalView(project, job as SingleParticleDenoisingEvalData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "single-particle-preprocessing"))

	private var micrographStatsElem = null as Div?

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<MicrographMetadata>? = null
	private var filterTable: FilterTable<MicrographMetadata>? = null
	private var scatter: ScatterSelect<MicrographMetadata>? = null
	private val inclusion = InclusionPropagation(job.jobId)
	private var gallery: HyperGallery<MicrographMetadata>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
	private var statsLine: PypStatsLine? = null

	private var connector: WebsocketConnector? = null

	/** Original (pre-denoising) micrographs live under the upstream producer job's workspace, not this job. */
	private val originalMicrographsJobId: String? get() =
		job.common.inputs[SingleParticleDenoisingEvalNodeConfig.inMicrographs.id]?.jobId

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = SingleParticleDenoisingEvalNode.type.iconClass)
					.onGoToSingleParticleDenoisingEval(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticleDenoisingEvalData) {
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

			persistence = Storage::singleParticleDenoisingEvalTabIndex

			addTab("Plots", "far fa-chart-bar") { lazyTab ->
				plots = PreprocessingPlots(
					micrographs,
					goto = { _, index ->
						showMicrograph(index, true)
					},
					tooltipImageUrl = { it.denoisedUrl(job, ImageSize.Small) },
				).apply {
					lazyTab.elem.add(this)
					load()
				}
			}

			addTab("Table", "fas fa-table") { lazyTab ->
				filterTable = FilterTable(
					"Micrograph",
					micrographs,
					MicrographProp.tableColumns
						.filter { it != MicrographProp.NumParticles },
					MicrographProp.filterProps
						.filter { it != MicrographProp.NumParticles },
					writable = project.canWrite(),
					showDetail = { elem, index, micrograph ->
						originalMicrographsJobId?.let { jobId ->
							elem.add(OriginalMicrographImage(jobId, micrograph))
						}
						elem.add(DenoisedMicrographImage(project, job, micrograph))
					},
					onOpenDatum = { index, _ -> showMicrograph(index, true) },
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
					micrographs,
					MicrographProp.tableColumns
						.filter { it != MicrographProp.NumParticles },
					writable = project.canWrite(),
					jobId = job.jobId,
					inclusion = inclusion,
				
				showDetail = { elem, index, micrograph ->
						originalMicrographsJobId?.let { jobId ->
							elem.add(OriginalMicrographImage(jobId, micrograph))
						}
						elem.add(DenoisedMicrographImage(project, job, micrograph))
					},).apply {
					lazyTab.elem.add(this)
					load()
				}
			}


			addTab("Gallery", "fas fa-image") { lazyTab ->
				gallery = HyperGallery(micrographs, ImageSizes.from(ImageSize.Small)).apply {
					html = { micrograph ->
						listenToImageSize(document.create.img(src = micrograph.denoisedUrl(job, ImageSize.Small)))
					}
					linker = linker@{ _, index ->
						showMicrograph(index, true)
					}
				}
				inclusion.installGallery(lazyTab.elem, gallery!!)
			}

			liveTab = LiveTab(job, micrographs)
			liveTabId = addTab("Micrographs", "fas fa-desktop") {
				liveTab?.show(it.elem)
			}.id
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.singleParticleDenoisingEval) { signaler, input, output ->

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
		this@SingleParticleDenoisingEvalView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}



	override fun close() {

		plots?.close()

		connector?.disconnect()
	}

	private fun updateMicrographStats(micrographs: List<MicrographMetadata>) {
		val numMicrographs = micrographs.size.formatWithDigitGroupsSeparator()
		micrographStatsElem?.content = "Total: $numMicrographs micrographs"
	}

	private fun showMicrograph(index: Int, stopLive: Boolean) {

		// make sure the live tab is showing
		liveTabId?.let {
			tabs?.showTab(it)
		}

		liveTab?.listNav?.showItem(index, stopLive)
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

		// update tabs
		plots?.update(micrograph)
		filterTable?.update(micrograph)
		scatter?.update(micrograph)
		gallery?.update()
		liveTab?.listNav?.newItem()
	}

	private inner class LiveTab(
		val job: SingleParticleDenoisingEvalData,
		val micrographs: MutableList<MicrographMetadata>
	) {

		private val micrographElem = Div()

		val listNav = BigListNav(micrographs, onSearch=micrographs::searchById) e@{ index ->

			// clear the previous contents
			micrographElem.clearNavContent()

			// get the indexed micrograph, if any
			val micrograph = micrographs.getOrNull(index)
			if (micrograph == null) {
				micrographElem.div("No micrographs to show", classes = setOf("empty"))
				return@e
			}

			micrographElem.flatLazyTabPanel {
				persistence = Storage::singleParticleDenoisingEvalMicrographsSubTabIndex
				addTab(micrograph.id) { lazyTab ->
					val originalJobId = originalMicrographsJobId
					if (originalJobId != null) {
						lazyTab.elem.add(OriginalMicrographImage(originalJobId, micrograph).apply {
							addHeaderDownload(FileDownloadBadge(
								filetype = ".mrc",
								url = "kv/jobs/$originalJobId/data/${micrograph.id}/mrc",
								filename = "${micrograph.id}.mrc",
								loader = { Services.jobs.micrographData(originalJobId, micrograph.id) }
							).apply {
								load()
							})
						})
					} else {
						lazyTab.elem.div("No original micrograph to show", classes = setOf("empty"))
					}
				}
				addTab("Denoised") { lazyTab ->
					lazyTab.elem.add(DenoisedMicrographImage(project, job, micrograph).apply {
						addHeaderDownload(FileDownloadBadge(
							filetype = ".mrc",
							url = "kv/jobs/${job.jobId}/data/${micrograph.id}/mrcDenoised",
							filename = "${micrograph.id}_den.mrc",
							loader = { Services.jobs.micrographDataDenoised(job.jobId, micrograph.id) }
						).apply {
							load()
						})
					})
				}
				addLogTab("Processed on ${Date(micrograph.timestamp).toLocaleString()}") {
					Services.jobs.getLog(job.jobId, micrograph.id)
				}
			}.also { panel ->
				inclusion.wireDatumStatusTab(panel, 0, micrograph.id)
			}
		}

		fun show(elem: Container) {

			elem.addCssClass("live")

			// layout the tab
			// The Included/Excluded pill now lives on the micrograph-named tab (via
			// wireDatumStatusTab), so we don't add the standalone header above the tabs.
			inclusion.installLive(elem, listNav, micrographs, "Micrograph")
			elem.add(micrographElem)

			// start with the newest micrograph
			listNav.showItem(micrographs.size - 1, false)
			listNav.revalidateVisibility()
		}
	}
}
