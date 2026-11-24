package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.formatWithDigitGroupsSeparator
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographyPickingNode
import edu.duke.bartesaghi.micromon.nodes.TomographyDenoisingEvalNodeConfig
import edu.duke.bartesaghi.micromon.nodes.TomographyPickingNodeConfig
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


fun Widget.onGoToTomographyPicking(viewport: Viewport, project: ProjectData, job: TomographyPickingData) {
	onShow(TomographyPickingView.path(project, job)) {
		viewport.setView(TomographyPickingView(project, job))
	}
}

class TomographyPickingView(override val project: ProjectData, val job: TomographyPickingData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/tomographyPicking/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.tomographyPicking.get(jobId)
						viewport.setView(TomographyPickingView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: TomographyPickingData) = "/project/${project.owner.id}/${project.projectId}/tomographyPicking/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: TomographyPickingData) {
			routing.show(path(project, job))
			viewport.setView(TomographyPickingView(project, job))
		}
	

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPickingData) {
			TomographyPickingView(project, job as TomographyPickingData).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "tomography-picking"))

	private var tabs: LazyTabPanel? = null
	private var plots: PreprocessingPlots<TiltSeriesData>? = null
	/** Tilt series backing the picking UI (plots/table/gallery); used to refresh plots after live particle counts update. */
	private var pickingData: TiltSeriesesData? = null
	private var filterTable: FilterTable<TiltSeriesData>? = null
	private var scatter: ScatterSelect<TiltSeriesData>? = null
	private val inclusion = InclusionPropagation(job.jobId)
	private var gallery: HyperGallery<TiltSeriesData>? = null
	private var liveTab: LiveTab? = null
	private var liveTabId: Int? = null
	// NOTE: the same instance of these controls should be used for all the tilt series
	private val pickingControls = SingleListParticleControls(project, job)

	private var connector: WebsocketConnector? = null

	/** Per tilt-series counts for the active picking list; used by the Gallery tab overlay. */
	private val galleryParticleCountByTiltSeriesId = HashMap<String, Long>()

	private suspend fun refreshGalleryOverlayCounts(data: TiltSeriesesData) {
		val list = pickingControls.list
		if (list == null) {
			galleryParticleCountByTiltSeriesId.clear()
			return
		}
		for (ts in data.tiltSerieses) {
			galleryParticleCountByTiltSeriesId[ts.id] =
				Services.particles.countParticles(OwnerType.Project, job.jobId, list.name, ts.id).unwrap() ?: 0L
		}
	}

	private suspend fun refreshGalleryOverlayCount(tiltSeriesId: String) {
		val list = pickingControls.list ?: return
		galleryParticleCountByTiltSeriesId[tiltSeriesId] =
			Services.particles.countParticles(OwnerType.Project, job.jobId, list.name, tiltSeriesId).unwrap() ?: 0L
	}

	private fun refreshPlotsAfterParticleCounts(tiltSeriesId: String? = null) {
		val pdata = pickingData ?: return
		val p = plots ?: return
		if (tiltSeriesId != null) {
			pdata.tiltSerieses.find { it.id == tiltSeriesId }?.let { p.update(it) }
		} else {
			pdata.tiltSerieses.forEach { p.update(it) }
		}
	}

	override fun init(viewport: Viewport) {


		// update the navbar
		viewport.navbarElem.apply {
			navex {
				navLink("Projects", icon = "fas fa-folder-open")
					.onGoToDashboard()
				navLink(project.numberedName, icon = "fas fa-project-diagram")
					.onGoToProject(project)
				navLink(job.numberedName, icon = TomographyPickingNode.type.iconClass)
					.onGoToTomographyPicking(viewport, project, job)
			}
		}

		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: TomographyPickingData) {
		val bar = ctx.bar
		val content = ctx.content

		val data = TiltSeriesesData()
		pickingData = data
		val tiltSeriesStats = TiltSeriesStats()

		pickingControls.onListChange = {
			AppScope.launch {
				tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, pickingControls.list)
				refreshGalleryOverlayCounts(data)
				gallery?.update()
				refreshPlotsAfterParticleCounts()
				filterTable?.update()
				scatter?.update()
			}
		}

		// load all the tilt series
		val loadingElem = content.loading("Fetching tilt-series ...")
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
				TomographyPickingNode.pypArgs.get()
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		}
		val finishedValues = job.args.finished?.values?.toArgValues(args)
		/** Tomograms come from Denoising (eval): denoised slice thumbs live under that upstream job dir, not the picking job. */
		val galleryDenoisedSourceJobId = job.common.inputs[TomographyPickingNodeConfig.tomograms.id]
			?.takeIf { it.dataId == TomographyDenoisingEvalNodeConfig.outTomograms.id }
			?.jobId
		val hasDenoisedInput = galleryDenoisedSourceJobId != null

		// show tilt series stats
		tiltSeriesStats.loadCounts(data, OwnerType.Project, job.jobId, pickingControls.list)
		bar.add(tiltSeriesStats)

		// show PYP stats
		val statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		// make the tabs panel
		tabs = content.lazyTabPanel {

			persistence = Storage::tomographyPickingTabIndex

			addTab("Plots", "far fa-chart-bar") { lazyTab ->
				plots = PreprocessingPlots(
					data.tiltSerieses,
					goto = { _, index ->
						showTiltSeries(index, true)
					},
					tooltipImageUrl = {
						galleryDenoisedSourceJobId?.let { jid -> it.denoisedUrl(jid, ImageSize.Small) }
							?: it.imageUrl(job, ImageSize.Small)
					},
					particlePlotValue = { ts ->
						(galleryParticleCountByTiltSeriesId[ts.id] ?: ts.numAutoParticles.toLong()).toDouble()
					},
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
					// MissAlign columns are always blank here
					TiltSeriesProp.values().filter { it !in TiltSeriesProp.missAlignColumns },
					writable = project.canWrite(),
					propValueOverride = { prop, ts ->
						if (prop == TiltSeriesProp.NumParticles) {
							(galleryParticleCountByTiltSeriesId[ts.id] ?: ts.numAutoParticles.toLong()).toDouble()
						} else {
							null
						}
					},
					showDetail = { elem, index, tiltSeries ->
						elem.add(TiltSeriesImage(project, job, tiltSeries, galleryDenoisedSourceJobId).apply {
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
						valueOverride = { prop, ts ->
						if (prop == TiltSeriesProp.NumParticles) {
							(galleryParticleCountByTiltSeriesId[ts.id] ?: ts.numAutoParticles.toLong()).toDouble()
						} else {
							null
						}
					},
				
				showDetail = { elem, index, tiltSeries ->
						elem.add(TiltSeriesImage(project, job, tiltSeries, galleryDenoisedSourceJobId).apply {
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
						val src = galleryDenoisedSourceJobId?.let { jid ->
							tiltSeries.denoisedUrl(jid, ImageSize.Small)
						} ?: tiltSeries.imageUrl(job, ImageSize.Small)
						listenToImageSize(document.create.img(src = src))
					}
					overlayLabel = { ts ->
						val count = galleryParticleCountByTiltSeriesId[ts.id] ?: ts.numAutoParticles.toLong()
						"${count.formatWithDigitGroupsSeparator()} particle(s)"
					}
					linker = { _, index ->
						showTiltSeries(index, true)
					}
				}
				inclusion.installGallery(lazyTab.elem, gallery!!)
			}

			liveTab = LiveTab(data, tiltSeriesStats, finishedValues?.tomoPickMethod, hasDenoisedInput)
			liveTabId = addTab("Tomograms", "fas fa-tv") {
				liveTab?.show(it.elem)
			}.id
		}

		AppScope.launch {
			refreshGalleryOverlayCounts(data)
			gallery?.update()
			refreshPlotsAfterParticleCounts()
			filterTable?.update()
			scatter?.update()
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
						plots?.update(msg.tiltSeries)
						filterTable?.update(msg.tiltSeries)
						scatter?.update(msg.tiltSeries)
						AppScope.launch {
							refreshGalleryOverlayCount(msg.tiltSeries.id)
							gallery?.update()
							refreshPlotsAfterParticleCounts(msg.tiltSeries.id)
							filterTable?.update(msg.tiltSeries)
							scatter?.update(msg.tiltSeries)
						}
						liveTab?.listNav?.newItem()
					}
					else -> Unit
				}
			}
		}
		this@TomographyPickingView.connector = connector
		ctx.barRight.add(WebsocketControl(connector))
		bar.visible = true
		connector.connect()
	}



	override fun close() {
		plots?.close()
		pickingData = null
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
		val tomoPickMethod: TomoPickMethod?,
		val showDenoisedToggle: Boolean
	) {

		private var liveHeader: LiveCurrentItemHeader? = null

		private val tiltSeriesesElem = Div()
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
				val showDenoisedTab = if (showDenoisedToggle) {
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
					showDenoised = showDenoisedTab,
					showScores = tomoPickMethod == TomoPickMethod.Pytom || tomoPickMethod == TomoPickMethod.Warp || tomoPickMethod == TomoPickMethod.Auto,
					hideDownloadBadges = tomoPickMethod != TomoPickMethod.Pytom,
					showScoreMetrics = tomoPickMethod == TomoPickMethod.Pytom,
					hideOriginalTabWhenOnlyTab = true,
					originalTabTitle = tiltSeries.id,
					pickingControls = pickingControls
				)
				tomoPanel.bindPickingParticlesSync {
					stats.picked(data, pickingControls)
					AppScope.launch {
						refreshGalleryOverlayCount(tiltSeries.id)
						gallery?.update()
						refreshPlotsAfterParticleCounts(tiltSeries.id)
						filterTable?.update()
						scatter?.update()
					}
					Unit
				}
				tiltSeriesesElem.clearNavContent()
				tiltSeriesesElem.add(tomoPanel)
				tomoPanel.tabs?.let { inclusion.wireDatumStatusTab(it, 0, tiltSeries.id) }

				tomoPanel.load()
				try {
					val updated = Services.jobs.getTiltSeries(job.jobId, tiltSeries.id)
					val idx = data.tiltSerieses.indexOfFirst { it.id == tiltSeries.id }
					if (idx >= 0) {
						data.tiltSerieses[idx] = updated
						AppScope.launch {
							refreshGalleryOverlayCount(tiltSeries.id)
							gallery?.update()
							refreshPlotsAfterParticleCounts(tiltSeries.id)
							filterTable?.update()
							scatter?.update()
						}
					}
				} catch (_: Throwable) { }
			}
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
