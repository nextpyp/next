package edu.duke.bartesaghi.micromon.services

import io.kvision.annotations.KVBindingRoute
import io.kvision.annotations.KVService
import kotlinx.serialization.Serializable


@KVService
interface IIntegratedRefinementService {

    @KVBindingRoute("refinements/getReconstruction")
    suspend fun getReconstruction(jobId: String, reconstructionId: String): ReconstructionData

    @KVBindingRoute("refinements/getReconstructions")
    suspend fun getReconstructions(jobId: String): List<ReconstructionData>

	@KVBindingRoute("refinements/getReconstructionPlotsData")
    suspend fun getReconstructionPlotsData(jobId: String, reconstructionId: String): ReconstructionPlotsData

	/** Per-iteration Class3D metrics from `run_it*_model.star`. Empty for other blocks. */
	@KVBindingRoute("refinements/getRelionClass3dHistory")
	suspend fun getRelionClass3dHistory(jobId: String): List<RelionClass3dIterationPoint>

	@KVBindingRoute("refinements/getLog")
	suspend fun getLog(jobId: String, reconstructionId: String): String

	@KVBindingRoute("refinements/get")
	suspend fun getRefinements(jobId: String): List<RefinementData>

	@KVBindingRoute("refinementBundles/get")
	suspend fun getRefinementBundles(jobId: String): List<RefinementBundleData>

	@KVBindingRoute("refinements/bildData")
	suspend fun getBildData(jobId: String, reconstructionId: String): Option<FileDownloadData>

	/** Latest helix inimodel2d summed-classes and reprojection stacks. Counts are 0 when a file is missing. */
	@KVBindingRoute("refinements/getHelixReprojections")
	suspend fun getHelixReprojections(jobId: String): HelixReprojectionsData
}


/** One of the two MRC stacks shown on the helical initial-model Reprojections tab. */
enum class HelixReprojectionKind(val id: String, val fileSuffix: String) {
	Summed("summed", "summed_classes"),
	Reprojections("reprojections", "reprojections");

	fun filename(iteration: Int, width: Int = 3): String {
		val label = iteration.toString().padStart(width, '0')
		return "run_it${label}_${fileSuffix}.mrcs"
	}

	companion object {
		operator fun get(id: String): HelixReprojectionKind? =
			values().find { it.id == id }
	}
}


@Serializable
data class HelixReprojectionIteration(
	val iteration: Int,
	val summedCount: Int = 0,
	val summedWidth: Int = 0,
	val summedHeight: Int = 0,
	val reprojectionCount: Int = 0,
	val reprojectionWidth: Int = 0,
	val reprojectionHeight: Int = 0,
)

@Serializable
data class HelixReprojectionsData(
	/** File iterations under `relion/HelixInimodel2d`, lowest first. */
	val iterations: List<HelixReprojectionIteration> = emptyList(),
)


@Serializable
data class ReconstructionData(
    override val id: String,
    val timestamp: Long,
    val classNum: Int,
    val iteration: Int
) : HasID

/**
 * different from ReconstructionData
 * perfectly clear, right?
 */
@Serializable
data class ReconstructionMetaData(
	val particlesTotal: Double,
	val particlesUsed: Double,
	val phaseResidual: Double,
	val occ: Double,
	val logp: Double,
	val sigma: Double
) {
	// define the companion object, so non-common code can extend it
	companion object
}

@Serializable
data class RelionResolutionHistory(
	val iterations: List<Int>,
	val resolutions: List<Double>
)

/** One class in one Class3D iteration. Resolution is Relion's SSNR estimate, not an FSC. */
@Serializable
data class RelionClass3dClassPoint(
	val classNum: Int,
	val particleCount: Int,
	/** Soft occupancy from `_rlnClassDistribution`, in \[0, 1\]. */
	val particleFraction: Double,
	val resolutionAngstrom: Double? = null,
	/** `_rlnAccuracyRotations`, degrees. Null when the model does not record it. */
	val accuracyRotations: Double? = null
)

/** Class3D metrics for one iteration, including classes that have not separated yet. */
@Serializable
data class RelionClass3dIterationPoint(
	val iteration: Int,
	/** Average maximum class probability. Null when the model header does not record it. */
	val averagePmax: Double? = null,
	val classes: List<RelionClass3dClassPoint>
)

@Serializable
data class ReconstructionPlots(
	val defRotHistogram: List<List<Double>>,
	val defRotScores: List<List<Double>>,
	val rotHist: Histogram,
	val defHist: Histogram,
	val scoresHist: Histogram,
	val occHist: Histogram,
	val logpHist: Histogram,
	val sigmaHist: Histogram,
	val occPlot: List<Double>? = null,
	val relionResolutionHistory: RelionResolutionHistory? = null
) {

	// define the companion object, so non-common code can extend it
	companion object

	@Serializable
	data class Histogram(
		val n: List<Double>,
		val bins: List<Double>
	) {
		// define the companion object, so non-common code can extend it
		companion object
	}
}

@Serializable
class ReconstructionPlotsData(
	val plots: ReconstructionPlots,
	val metadata: ReconstructionMetaData,
	val fsc: List<List<Double>>
)


class Reconstructions {

	class ByIteration(val iteration: Int) {

		private val list = ArrayList<ReconstructionData>()

		private val byClass = HashMap<Int,ReconstructionData>()

		val classes: List<Int> get() =
			byClass.keys.sorted()

		/** returns all the reconstructions, in class number order */
		fun all(): List<ReconstructionData> =
			classes.map { byClass[it]!! }

		fun withClass(classNum: Int): ReconstructionData? =
			byClass[classNum]

		fun add(reconstruction: ReconstructionData) {
			list.add(reconstruction)
			byClass[reconstruction.classNum] = reconstruction
		}
	}

	private val byId = HashMap<String,ReconstructionData>()
	private val byIteration = HashMap<Int,ByIteration>()

	// NOTE: we need a single instance of the sorted iteration list
	//       for consumers like the BigListNav (since it expects a live reference),
	//       but things like byIteration.keys.sorted() makes a copy of the list and then sorts it
	//       but that's not live at all.
	private val _iterations = ArrayList<Int>()
	val iterations: List<Int> = _iterations

	fun hasIteration(iteration: Int): Boolean =
		byIteration.containsKey(iteration)

	fun withIteration(iteration: Int): ByIteration? =
		byIteration[iteration]

	/** returns all the reconstructions, but sorted by iteration, then class */
	fun all(): List<ReconstructionData> =
		iterations.flatMap { iteration ->
			byIteration[iteration]!!.all()
		}

	fun add(reconstruction: ReconstructionData) {
		byId[reconstruction.id] = reconstruction
		byIteration.getOrPut(reconstruction.iteration) { ByIteration(reconstruction.iteration) }
			.add(reconstruction)
		if (reconstruction.iteration !in _iterations) {
			_iterations.add(reconstruction.iteration)
			_iterations.sort()
		}
	}

	fun maxNumClasses(): Int =
		byIteration.values
			.maxOfOrNull { it.classes.size }
			?: 0
}

/**
 * Keep up with MRC file suffixes
 */
enum class MRCType(
	val id: String,
	val filenameFragment: String?,
	val usesIteration: Boolean,
	val extension: String = "mrc"
) {

	HALF1("half1", "half1", false),
	HALF2("half2", "half2", false),
	FILTSHARP("filtsharp", "filtsharp", false),
	CROP("crop","crop", true),
	RESMAP("resmap","resmap", true),
	FULL("full", null, true),
	STACK("stack", null, true, "mrcs");

	companion object {

		operator fun get(id: String): MRCType? =
			values().find { it.id == id }
	}
}


@Serializable
data class RefinementData(
	val jobId: String,
	/** eg a micrograph id or a tilt series id */
	val dataId: String,
	override val iteration: Int,
	val timestamp: Long
) : HasIDIterated {

	override val id = dataId
}


@Serializable
data class RefinementBundleData(
	val jobId: String,
	val refinementBundleId: String,
	override val iteration: Int,
	val timestamp: Long
) : HasIDIterated {

	override val id = refinementBundleId
}


interface HasIDIterated : HasID {
	val iteration: Int
}
