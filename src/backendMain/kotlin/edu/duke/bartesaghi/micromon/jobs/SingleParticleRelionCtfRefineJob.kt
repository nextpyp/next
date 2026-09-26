package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleRelionCtfRefineNodeConfig
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleRelionCtfRefineJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleRelionCtfRefineArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var jobInfoString: String? = null

	companion object : JobInfo {

		override val config = SingleParticleRelionCtfRefineNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleRelionCtfRefineData::class

		override fun fromDoc(doc: Document) = SingleParticleRelionCtfRefineJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleRelionCtfRefineArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleRelionCtfRefineArgs.fromDoc(it) }
			jobInfoString = doc.getString("jobInfoString")
			fromDoc(doc)
		}

		private fun SingleParticleRelionCtfRefineArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleRelionCtfRefineArgs.Companion.fromDoc(doc: Document) =
			SingleParticleRelionCtfRefineArgs(
				doc.getString("values")
			)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		updates.add(Updates.set("jobInfoString", jobInfoString))
	}

	override fun isChanged() = args.hasNext()

	override suspend fun data() =
		SingleParticleRelionCtfRefineData(
			commonData(),
			args,
			diagramImageURL(),
			particleCountInfo()
		)

	override suspend fun launch(runId: Int) {

		val project = projectOrThrow()

		wwwDir.recreate()

		inRefinements?.resolveJob<Job>()
			?: throw IllegalStateException("no Relion refinement input configured")

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		pypArgs.extractFmt = "frealign"

		Pyp.csp.launch(project, runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	override fun wipeData() {
		args.unrun()
		jobInfoString = null
		update()
	}

	fun diagramImageURL(): String =
		ISingleParticleRelionCtfRefineService.logfileThumbPath(idOrThrow, ImageSize.Small)

	private fun particleCountInfo(): String {
		val stored = jobInfoString?.takeIf { it.isNotBlank() }
		if (stored != null) {
			return try {
				jobInfoWithSourceParticleCounts(stored)
			} catch (_: Throwable) {
				stored
			}
		}
		return try {
			val n = spaDisplayedParticleCountForDisplay() ?: 0L
			if (n > 0L) "${formatParticleCount(n)} particles" else ""
		} catch (_: Throwable) {
			""
		}
	}

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
