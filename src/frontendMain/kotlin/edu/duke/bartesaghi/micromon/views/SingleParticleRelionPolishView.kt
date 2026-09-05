package edu.duke.bartesaghi.micromon.views

import edu.duke.bartesaghi.micromon.components.BlockContentContext
import edu.duke.bartesaghi.micromon.services.ISingleParticleRelionPolishService
import edu.duke.bartesaghi.micromon.services.ImageSize
import edu.duke.bartesaghi.micromon.services.SingleParticleRelionPolishData
import io.kvision.html.div
import io.kvision.html.h3
import io.kvision.html.image
import io.kvision.html.p


object SingleParticleRelionPolishView {

	suspend fun mountBlockContent(ctx: BlockContentContext, job: SingleParticleRelionPolishData) {
		val content = ctx.content
		content.addCssClass("relion-polish-view")
		val plots = job.plots
		if (plots.isEmpty()) {
			content.p("No Relion polish plots yet. Run the block to generate B-factor, scale-factor, and motion-track figures.")
			return
		}
		val summary = plots.filter { it.kind == "summary" }
		val tracks = plots.filter { it.kind == "track" }
		if (summary.isNotEmpty()) {
			content.div(classes = setOf("relion-polish-summary")) {
				summary.forEach { plot ->
					div(classes = setOf("relion-polish-card")) {
						h3(plot.title)
						image(
							src = ISingleParticleRelionPolishService.plotImagePath(job.jobId, plot.id, ImageSize.Large),
							alt = plot.title,
							classes = setOf("relion-polish-img")
						)
					}
				}
			}
		}
		if (tracks.isNotEmpty()) {
			content.h3("Particle tracks")
			content.div(classes = setOf("relion-polish-tracks")) {
				tracks.forEach { plot ->
					div(classes = setOf("relion-polish-card")) {
						h3(plot.title)
						image(
							src = ISingleParticleRelionPolishService.plotImagePath(job.jobId, plot.id, ImageSize.Medium),
							alt = plot.title,
							classes = setOf("relion-polish-img")
						)
					}
				}
			}
		}
	}
}
