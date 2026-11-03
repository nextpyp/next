package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.components.ExtractPreviewGallery
import edu.duke.bartesaghi.micromon.components.showArtifactSize
import edu.duke.bartesaghi.micromon.diagram.nodes.TomographySubvolExtractNode
import edu.duke.bartesaghi.micromon.diagram.nodes.clientInfo
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.html.Div
import io.kvision.html.div
import io.kvision.navbar.navLink


class TomographySubvolExtractView(
	override val project: ProjectData,
	val job: JobData
) : View, HasProjectJobsPanel {

	companion object : Routed {

		override fun register(routing: Routing, viewport: Viewport) {
			routing.registerParamsList(
				"^/project/($urlToken)/($urlToken)/${TomographySubvolExtractNode.urlFragment}/($urlToken)$"
			) { params ->
				val userId = params[0]
				val projectId = params[1]
				val jobId = params[2]
				AppScope.launch {
					try {
						val project = Services.projects.get(userId, projectId)
						val job = TomographySubvolExtractNode.getJob(jobId)
						viewport.setView(TomographySubvolExtractView(project, job))
					} catch (t: Throwable) {
						viewport.setView(ErrorView(t))
					}
				}
			}
		}

		fun path(project: ProjectData, job: JobData): String =
			"/project/${project.owner.id}/${project.projectId}/${TomographySubvolExtractNode.urlFragment}/${job.jobId}"

		fun go(viewport: Viewport, project: ProjectData, job: JobData) {
			routing.show(path(project, job))
			viewport.setView(TomographySubvolExtractView(project, job))
		}

		suspend fun mountBlockContent(ctx: BlockContentContext, project: ProjectData, job: JobData) {
			TomographySubvolExtractView(project, job).mountBlockContent(ctx, project, job)
		}
	}

	override val routed = Companion

	override val focusJobId get() = job.jobId
	override val elem = Div(classes = setOf("dock-page", "extract-preview-view"))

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
		content.addCssClass("extract-preview-view")

		val extractJob = try {
			if (job is TomographySubvolExtractData) {
				job
			} else {
				TomographySubvolExtractNode.getJob(job.jobId)
			}
		} catch (t: Throwable) {
			content.errorMessage(t)
			return
		}

		bar.div(
			"Total: ${extractJob.numSeries.displayCount()} tilt-series",
			classes = setOf("micrograph-stats")
		)
		bar.showArtifactSize(extractJob.artifactBytes) {
			Services.tomographySubvolExtract.artifactSize(extractJob.jobId)
		}
		bar.div(
			"Extracted: ${extractJob.numParticles.displayCount()} sub-volume(s)",
			classes = setOf("micrograph-stats")
		)
		content.add(ExtractPreviewGallery(
			"Sub-volume Projections",
			extractJob.galleryImageURLs,
			"No sub-volume previews yet. Run the block to generate z-projections."
		))
	}
}
