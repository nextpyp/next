package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.*
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticlePrismPypNode
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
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

	override fun init(viewport: Viewport) {
		val layout = viewport.requireProjectJobsLayout()

		AppScope.launch {
			mountBlockContent(BlockContentContext(viewport, layout, project, job), project, job)
		}
	}

	suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: SingleParticlePrismPypData) {
		val content = ctx.content

		val args = try {
			delayAtLeast(200) {
				SingleParticlePrismPypNode.pypArgs.get()
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		}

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
	}
}
