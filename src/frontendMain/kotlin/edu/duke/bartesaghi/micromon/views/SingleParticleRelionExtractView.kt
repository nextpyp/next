package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.ExtractPreviewGallery
import edu.duke.bartesaghi.micromon.components.showArtifactSize
import edu.duke.bartesaghi.micromon.diagram.nodes.SingleParticleRelionExtractNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.navbar.navLink


class SingleParticleRelionExtractView(
	override val project: ProjectData,
	val job: JobData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParamsList(
				"^/project/($urlToken)/($urlToken)/${SingleParticleRelionExtractNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = SingleParticleRelionExtractNode.getJob(jobId)
						viewport.setView(SingleParticleRelionExtractView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: JobData): String =
			"/project/${project.owner.id}/${project.projectId}/${SingleParticleRelionExtractNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: JobData) {
			routing.show(path(project, job))
			viewport.setView(SingleParticleRelionExtractView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			SingleParticleRelionExtractView(project, job).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "relion-extract-view"))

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
		content.addCssClass("relion-extract-view")

		var extractJob = try {
			if (job is SingleParticleRelionExtractData) {
				job
			} else {
				SingleParticleRelionExtractNode.getJob(job.jobId)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		}
		// Project load skips per-average counts. Fetch them when the view opens.
		if (extractJob.galleryImageURLs.isNotEmpty() && extractJob.galleryParticleCounts.isEmpty()) {
			extractJob = try {
				SingleParticleRelionExtractNode.getJob(extractJob.jobId)
			} catch (t: Throwable) {
				content.errorMessage(t)
				return
			}
		}

		bar.div(
			"Total: ${extractJob.numParticles.displayCount()} extracted particle(s)",
			classes = setOf("micrograph-stats")
		)
		bar.showArtifactSize(extractJob.artifactBytes) {
			Services.singleParticleRelionExtract.artifactSize(extractJob.jobId)
		}
		content.add(ExtractPreviewGallery(
			"Particle averages",
			extractJob.galleryImageURLs,
			"No particle averages yet. Run the block to generate them.",
			extractJob.galleryParticleCounts
		))
	}
}
