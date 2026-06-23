package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.Node
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePrismPypNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.core.*
import io.kvision.html.*
import io.kvision.html.div
import io.kvision.html.Div


class SingleParticlePrismPypView(override val project: ProjectData, val job: SingleParticlePrismPypData) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParams("^/project/($urlToken)/($urlToken)/singleParticlePrismPyp/($urlToken)$") { userId, projectId, jobId ->
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = Services.singleParticlePrismPyp.get(jobId)
						viewport.setView(SingleParticlePrismPypView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: SingleParticlePrismPypData) =
			"/project/${project.owner.id}/${project.projectId}/singleParticlePrismPyp/${job.jobId}"

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticlePrismPypData) {
			SingleParticlePrismPypView(project, job).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "single-particle-prismpyp"))

	private var prismpypFiltersSection: PrismPypFiltersSection? = null
	private var micrographStatsElem: Div? = null
	private var statsLine: PypStatsLine? = null
	private var connector: WebsocketConnector? = null
	private var blockNode: Node? = null
	private var jobData: SingleParticlePrismPypData = job
	private var micrographs: MutableList<MicrographMetadata> = mutableListOf()

	override fun init(viewport: Viewport) {
		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	override fun close() {
		FocusBlockStats.unregister(job.jobId)
		connector?.disconnect()
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticlePrismPypData) {
		val bar = ctx.bar
		val content = ctx.content
		blockNode = ctx.node
		jobData = job

		val loadingElem = content.loading("Fetching micrographs ...")
		val (loadedMicrographs, pypStats, args) = try {
			delayAtLeast(200) {
				Triple(
					Services.jobs.getMicrographs(job.jobId)
						.sortedBy { it.timestamp }
						.toMutableList(),
					Services.jobs.pypStats(job.jobId),
					SingleParticlePrismPypNode.pypArgs.get()
				)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		} finally {
			content.remove(loadingElem)
		}
		micrographs = loadedMicrographs

		micrographStatsElem = bar.div("", classes = setOf("micrograph-stats"))
		updateMicrographStats()
		syncDiagramMicrographCount()

		statsLine = PypStatsLine(pypStats)
			.also { bar.add(it) }

		val finishedValues = job.args.finished?.values?.toArgValues(args)

		val prismTrainReal = try {
			finishedValues?.prismTrainReal != false
		} catch (_: NoSuchElementException) {
			true
		}
		val prismTrainFft = try {
			finishedValues?.prismTrainFft != false
		} catch (_: NoSuchElementException) {
			true
		}
		val nClusters = try {
			finishedValues?.prismTrainNClusters ?: 0
		} catch (_: NoSuchElementException) {
			0
		}

		prismpypFiltersSection = PrismPypFiltersSection(
			jobId = job.jobId,
			nClusters = nClusters,
			writable = project.canWrite(),
			prismTrainReal = prismTrainReal,
			prismTrainFft = prismTrainFft
		).also {
			content.add(it)
		}

		val wsConnector = WebsocketConnector(RealTimeServices.singleParticlePrismPyp) { signaler, input, output ->
			output.send(RealTimeC2S.ListenToSingleParticlePreprocessing(job.jobId).toJson())
			signaler.connected()

			for (msgstr in input) {
				when (val msg = RealTimeS2C.fromJson(msgstr)) {
					is RealTimeS2C.UpdatedParameters -> {
						statsLine?.stats = msg.pypStats
					}
					is RealTimeS2C.UpdatedMicrograph -> updateMicrograph(msg.micrograph)
					else -> Unit
				}
			}
		}
		connector = wsConnector
		ctx.barRight.add(WebsocketControl(wsConnector))
		bar.visible = true
		wsConnector.connect()

		FocusBlockStats.register(job.jobId) { updated ->
			onJobDataUpdated(updated as? SingleParticlePrismPypData ?: return@register)
		}
	}

	private fun effectiveMicrographCount(): Long =
		maxOf(micrographs.size.toLong(), jobData.numMicrographs)

	private fun updateMicrographStats() {
		val numMicrographs = effectiveMicrographCount().formatWithDigitGroupsSeparator()
		micrographStatsElem?.content = "Total: $numMicrographs micrographs"
	}

	private fun syncDiagramMicrographCount() {
		val node = blockNode ?: return
		val current = node.baseJob as? SingleParticlePrismPypData ?: return
		val count = effectiveMicrographCount()
		if (current.numMicrographs == count) {
			return
		}
		node.baseJob = current.copy(numMicrographs = count)
	}

	private fun onJobDataUpdated(updated: SingleParticlePrismPypData) {
		jobData = updated
		updateMicrographStats()
		syncDiagramMicrographCount()

		if (updated.numMicrographs > micrographs.size) {
			AppScope.launch {
				try {
					micrographs = Services.jobs.getMicrographs(job.jobId)
						.sortedBy { it.timestamp }
						.toMutableList()
					updateMicrographStats()
					syncDiagramMicrographCount()
				} catch (_: Throwable) {
					// keep the server-reported count even if listing micrographs fails
				}
			}
		}
	}

	private fun updateMicrograph(micrograph: MicrographMetadata) {
		val index = micrographs.indexOfFirst { it.id == micrograph.id }
		if (index >= 0) {
			micrographs[index] = micrograph
		} else {
			micrographs.add(micrograph)
		}

		jobData = jobData.copy(numMicrographs = effectiveMicrographCount())
		updateMicrographStats()
		syncDiagramMicrographCount()
	}
}
