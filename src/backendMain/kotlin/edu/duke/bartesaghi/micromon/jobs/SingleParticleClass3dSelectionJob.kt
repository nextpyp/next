package edu.duke.bartesaghi.micromon.jobs

import com.mongodb.client.model.Updates
import edu.duke.bartesaghi.micromon.mongo.getDocument
import edu.duke.bartesaghi.micromon.nodes.SingleParticleClass3dSelectionNodeConfig
import edu.duke.bartesaghi.micromon.projects.Project
import edu.duke.bartesaghi.micromon.projects.RepresentativeImage
import edu.duke.bartesaghi.micromon.projects.RepresentativeImageType
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import io.kvision.remote.ServiceException
import org.bson.Document
import org.bson.conversions.Bson


class SingleParticleClass3dSelectionJob(
	userId: String,
	projectId: String
) : Job(userId, projectId, config) {

	val args = JobArgs<SingleParticleClass3dSelectionArgs>()
	var inRefinements: CommonJobData.DataId? by InputProp(config.refinementsIn)
	var selection = Class3dSelectionJobs.Stored()

	companion object : JobInfo {

		override val config = SingleParticleClass3dSelectionNodeConfig
		override val dataType = JobInfo.DataType.Micrograph
		override val dataClass = SingleParticleClass3dSelectionData::class

		override fun fromDoc(doc: Document) = SingleParticleClass3dSelectionJob(
			doc.getString("userId"),
			doc.getString("projectId")
		).apply {
			args.finished = doc.getDocument("finishedArgs")?.let { SingleParticleClass3dSelectionArgs.fromDoc(it) }
			args.next = doc.getDocument("nextArgs")?.let { SingleParticleClass3dSelectionArgs.fromDoc(it) }
			selection = Class3dSelectionJobs.read(doc)
			fromDoc(doc)
		}

		private fun SingleParticleClass3dSelectionArgs.toDoc() = Document().also { doc ->
			doc["values"] = values
		}

		private fun SingleParticleClass3dSelectionArgs.Companion.fromDoc(doc: Document) =
			SingleParticleClass3dSelectionArgs(
				doc.getString("values")
			)
	}

	override fun createDoc(doc: Document) {
		super.createDoc(doc)
		doc["finishedArgs"] = args.finished?.toDoc()
		doc["nextArgs"] = args.next?.toDoc()
		Class3dSelectionJobs.write(doc, selection)
	}

	override fun updateDoc(updates: MutableList<Bson>) {
		super.updateDoc(updates)
		updates.add(Updates.set("finishedArgs", args.finished?.toDoc()))
		updates.add(Updates.set("nextArgs", args.next?.toDoc()))
		val stored = Document()
		Class3dSelectionJobs.write(stored, selection)
		stored.forEach { (key, value) ->
			updates.add(Updates.set(key, value))
		}
	}

	override fun isChanged() = args.hasNext()

	private var upstreamMemo: SingleParticleRelionClass3dJob? = null
	private var upstreamMemoSet = false

	fun findUpstreamClass3dJob(): SingleParticleRelionClass3dJob? {
		if (upstreamMemoSet) {
			return upstreamMemo
		}
		var current: Job? = inRefinements?.let { try { it.resolveJob<Job>() } catch (_: Exception) { null } }
		while (current != null) {
			if (current is SingleParticleRelionClass3dJob) {
				upstreamMemo = current
				upstreamMemoSet = true
				return current
			}
			val parents = current.inputs.toList()
			current = if (parents.size == 1) {
				try { parents[0].resolveJob<Job>() } catch (_: Exception) { null }
			} else {
				null
			}
		}
		upstreamMemoSet = true
		return null
	}

	fun iterations() = Class3dSelectionJobs.iterations(findUpstreamClass3dJob())

	/** Drop a selection that names an iteration or class the latest Class3D run no longer has. */
	fun reconcileWithUpstream(): Boolean {
		val changed = Class3dSelectionJobs.reconcile(selection, iterations())
		if (changed && finishedArgValues() != null) {
			stale = true
		}
		return changed
	}

	fun selectedClassNums(): List<Int> {
		val classes = Class3dSelectionJobs.iteration(selection, iterations())?.classes.orEmpty()
		return Class3dSelectionJobs.selectedClassNums(classes, selection.excludedClassNums)
	}

	fun selectedParticleCount(): Long =
		Class3dSelectionJobs.particleCount(
			Class3dSelectionJobs.iteration(selection, iterations())?.classes.orEmpty(),
			selection.excludedClassNums
		)

	override suspend fun data() =
		SingleParticleClass3dSelectionData(
			commonData(),
			args,
			diagramImageURL(),
			selection.excludedClassNums,
			selection.selectedIteration,
			selectedParticleCount().takeIf { it > 0L } ?: spaDisplayedParticleCountForDisplay(),
			selectedClassNums()
		)

	fun catalog() = Class3dSelectionJobs.catalog(findUpstreamClass3dJob(), iterations())

	fun selectionState() = Class3dSelectionJobs.selectionState(this, selection, iterations())

	suspend fun writeSelectedClassesFile() {
		val iteration = Class3dSelectionJobs.iteration(selection, iterations())
		val included = selectedClassNums()
		Class3dSelectionJobs.writeFiles(this, iteration?.iteration ?: selection.selectedIteration, included)
	}

	override suspend fun launch(runId: Int) {
		wwwDir.recreate()
		reconcileWithUpstream()
		val included = selectedClassNums()
		if (iterations().isEmpty()) {
			throw ServiceException("No 3D classes found on the upstream Relion 3D classification")
		}
		if (included.isEmpty()) {
			throw ServiceException("Select at least one 3D class before running 3D Class Selection")
		}
		writeSelectedClassesFile()

		val pypArgs = launchArgValues()
		pypArgs.dataMode = "spr"
		Pyp.pyp.launch(projectOrThrow(), runId, pypArgs, "Launch", "pyp_launch")

		args.run()
		update()
	}

	override fun representativeImage(): RepresentativeImage? =
		findUpstreamClass3dJob()?.representativeImage()

	override fun representativeImageUrl(repImage: RepresentativeImage): String? =
		findUpstreamClass3dJob()?.representativeImageUrl(repImage)

	override suspend fun finished() {
		writeSelectedClassesFile()
		selection.finishedSelectedIteration = selection.selectedIteration
		selection.finishedExcludedClassNums = selection.excludedClassNums
		val count = selectedParticleCount()
		if (count > 0L) {
			rememberDisplayedParticleCount(count)
		}
		stale = false
		update()
		Project.representativeImages[userId, projectId, RepresentativeImageType.Map, idOrThrow] = representativeImage()
	}

	override fun wipeData() {
		if (args.finished != null) {
			if (args.next == null) {
				args.next = args.finished
			}
			args.finished = null
		}
		selection = Class3dSelectionJobs.Stored()
		stale = true
		displayedParticleCount = null
		update()
	}

	fun diagramImageURL(): String =
		findUpstreamClass3dJob()?.diagramImageURL()
			?: "img/placeholder/${ImageSize.Small.id}"

	override fun newestArgValues(): ArgValuesToml? =
		args.newest()?.args?.values

	override fun finishedArgValues(): ArgValuesToml? =
		args.finished?.values
}
