package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePreprocessingNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.span
import io.kvision.navbar.navLink
import kotlinx.browser.document
import kotlinx.html.dom.create
import kotlinx.html.js.img
import kotlin.js.Date


fun Widget.onGoToSingleParticlePreprocessing(viewport: Viewport, project: ProjectData, job: SingleParticlePreprocessingData) {
	onShow(SingleParticlePreprocessingView.path(project, job)) {
		viewport.setView(SingleParticlePreprocessingView(project, job))
	}
}

class SingleParticlePreprocessingView(override val project: ProjectData, val job: SingleParticlePreprocessingData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticlePreprocessing/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticlePreprocessing.get(jobId)
						viewport.setView(SingleParticlePreprocessingView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticlePreprocessingData) = "/project/${project.owner.id}/${project.projectId}/singleParticlePreprocessing/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: SingleParticlePreprocessingData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticlePreprocessingView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticlePreprocessingData) {
			SingleParticlePreprocessingView(project, job as SingleParticlePreprocessingData).mountBlockContent(ctx, project, job)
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
	private var prismpypFiltersSection: PrismPypFiltersSection? = null
	private var gallery: HyperGallery<MicrographMetadata>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
	private var statsLine: PypStatsLine? = null
	// NOTE: the same instance of these controls should be used for all the micrographs
	private val particleControls = MultiListParticleControls(project, job, ParticlesType.Particles2D, ParticlesList.autoParticles2D(job.jobId))

	private var connector: WebsocketConnector? = null

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = SingleParticlePreprocessingNode.type.iconClass)
					.onGoToSingleParticlePreprocessing(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticlePreprocessingData) {
		val bar = ctx.bar
		val content = ctx.content

		// load all the micrographs
		val loadingElem = content.loading("Fetching micrographs ...")
		val (micrographs, pypStats, args) = try {
			delayAtLeast(200) {
				Triple(
					Services.jobs.getMicrographs(job.jobId)
						.sortedBy { it.timestamp }
						.toMutableList(),
					Services.jobs.pypStats(job.jobId),
					SingleParticlePreprocessingNode.pypArgs.get()
				)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}

		val finshedValues = job.args.finished?.values?.toArgValues(args)

		// show micrograph stats
		micrographStatsElem = bar.div("", classes = setOf("micrograph-stats"))
		updateMicrographStats(micrographs)

		// show PYP stats
		statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::singleParticlePreprocessingTabIndex

			addTab("Plots", "far fa-chart-bar") { lazyTab ->
				plots = PreprocessingPlots(
					micrographs,
					goto = { _, index ->
						showMicrograph(index, true)
					},
					tooltipImageUrl = { it.imageUrl(job, ImageSize.Small) },
				).apply {
					lazyTab.elem.add(this)
					load()
				}
			}

			addTab("Table", "fas fa-table") { lazyTab ->
				filterTable = FilterTable(
					"Micrograph",
					micrographs,
					MicrographProp.tableColumns,
					MicrographProp.filterProps,
					writable = project.canWrite(),
					showDetail = { elem, index, micrograph ->
						elem.add(MicrographImage(project, job, micrograph, particleControls, null).apply {
							loadParticles()
						})
						elem.add(Micrograph1DPlot(job, micrograph).apply {
							loadData()
						})
						elem.add(Micrograph2DPlot(job, micrograph))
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
					MicrographProp.tableColumns,
					writable = project.canWrite(),
					jobId = job.jobId,
					inclusion = inclusion,
				
				showDetail = { elem, index, micrograph ->
						elem.add(MicrographImage(project, job, micrograph, particleControls, null).apply {
							loadParticles()
						})
						elem.add(Micrograph1DPlot(job, micrograph).apply {
							loadData()
						})
						elem.add(Micrograph2DPlot(job, micrograph))
					},).apply {
					lazyTab.elem.add(this)
					load()
				}
			}


			addTab("Gallery", "fas fa-image") { lazyTab ->
				gallery = HyperGallery(micrographs, ImageSizes.from(ImageSize.Small)).apply {
					html = { micrograph ->
						listenToImageSize(document.create.img(src = micrograph.imageUrl(job, ImageSize.Small)))
					}
					overlayLabel = { micrograph ->
						"${micrograph.numAutoParticles.formatWithDigitGroupsSeparator()} particle(s)"
					}
					linker = linker@{ _, index ->
						showMicrograph(index, true)
					}
				}
				inclusion.installGallery(lazyTab.elem, gallery!!)
			}

			val showAmyloidTab = try {
				finshedValues?.detectMethod == DetectMethod.Amyloid
			} catch (_: NoSuchElementException) {
				false
			}
			liveTab = LiveTab(job, micrographs, finshedValues?.detectRadOrDefault, showAmyloidTab)
			liveTabId = addTab("Micrographs", "fas fa-desktop") {
				liveTab?.show(it.elem)
			}.id

			val prismEnable = try {
				finshedValues?.prismEnable == true
			} catch (_: NoSuchElementException) {
				false
			}
			if (prismEnable) {
				// Default to true when arg not in schema so both tabs show; only hide when explicitly false
				val prismTrainReal = try {
					finshedValues?.prismTrainReal != false
				} catch (_: NoSuchElementException) {
					true
				}
				val prismTrainFft = try {
					finshedValues?.prismTrainFft != false
				} catch (_: NoSuchElementException) {
					true
				}
				addTab("prismPYP", "fas fa-gem") { lazyTab ->
					val nClusters = try {
						finshedValues?.prismTrainNClusters ?: 0
					} catch (_: NoSuchElementException) {
						0
					}
					prismpypFiltersSection = PrismPypFiltersSection(
						jobId = job.jobId,
						nClusters = nClusters,
						writable = project.canWrite(),
						prismTrainReal = prismTrainReal,
						prismTrainFft = prismTrainFft
					).apply {
						lazyTab.elem.add(this)
					}
				}
			}
		}

		// open the websocket connection to listen for server-side updates
		val connector = WebsocketConnector(RealTimeServices.singleParticlePreprocessing) { signaler, input, output ->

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
		this@SingleParticlePreprocessingView.connector = connector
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
		val numParticles = particleControls.numParticles.formatWithDigitGroupsSeparator()
		micrographStatsElem?.content = "Total: $numMicrographs micrographs, $numParticles particles"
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
		prismpypFiltersSection?.update()
		gallery?.update()
		liveTab?.listNav?.newItem()
	}

	// TODO: this shares a lot of code with the other proprocessing views... could it be refactored?
	private inner class LiveTab(
		val job: SingleParticlePreprocessingData,
		val micrographs: MutableList<MicrographMetadata>,
		val newParticleRadiusA: ValueA?,
		val showAmyloidTab: Boolean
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

			fun addPreprocessingContent(container: Container) {
				container.add(particleControls)
				container.addRearrangeablePanels(
					RearrangeablePanels.SP_MICROGRAPH,
					listOf(
						"micrograph" to MicrographImage(
							project,
							job,
							micrograph,
							particleControls,
							newParticleRadiusA
						).apply {
							loadParticles()
							onParticlesChange = {
								updateMicrographStats(micrographs)
							}
						},
						"motion" to MicrographMotionPlot(job, micrograph).apply {
							loadData()
						},
						"ctf1d" to Micrograph1DPlot(job, micrograph).apply {
							loadData()
						},
						"ctf2d" to Micrograph2DPlot(job, micrograph)
					)
				)
			}

			micrographElem.flatLazyTabPanel {
				persistence = Storage::singleParticlePreprocessingMicrographsSubTabIndex
				addTab(micrograph.id) { lazyTab ->
					addPreprocessingContent(lazyTab.elem)
				}
				if (showAmyloidTab) {
					addTab("Amyloid") { lazyTab ->
						lazyTab.elem.add(MicrographAmyloidImage(job, micrograph))
					}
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
			inclusion.installLive(elem, listNav, micrographs, "Micrograph")
			elem.add(micrographElem)

			// start with the newest micrograph
			listNav.showItem(micrographs.size - 1, false)
			listNav.revalidateVisibility()
		}
	}
}
