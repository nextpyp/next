package edu.duke.bartesaghi.micromon.pyp

import edu.duke.bartesaghi.micromon.services.ExportServiceProperty
import edu.duke.bartesaghi.micromon.services.ParticlesList
import kotlinx.serialization.Serializable


// all the pyp values that are used directly by the Kotlin code should have identifiers the compiler can check
// hopefully to cut down on simple name drifting bugs, eg if the pyp args get renamed or something like that
// that way, we keep the sting names in one canonical place

// the ___OrThrow variants are useful for reading .pyp_config files, when all the values are guaraneteed to be available


val Args.dataPath: Arg
	get() = argOrThrow("data", "path")
val ArgValues.dataPath: String?
	get() = get(args.dataPath) as String?
val ArgValues.dataPathOrThrow: String
	get() = getOrThrow(args.dataPath) as String

/** Split a comma-separated [dataPath] value into individual path/glob patterns. */
fun parseDataPathCommaSeparated(dataPath: String?): List<String> =
	dataPath
		?.split(',')
		?.map { it.trim() }
		?.filter { it.isNotEmpty() }
		?: emptyList()

/** Join path/glob patterns into a comma-separated [dataPath] value. */
fun List<String>.toDataPathCommaSeparated(): String =
	joinToString(",")

private const val RECURSIVE_DATA_PATH_MARKER = "/**/"

/** Encode a user-facing path/glob for storage when recursive search is enabled. */
fun applyRecursiveDataPath(path: String): String {
	if (path.contains("**")) {
		return path
	}
	val lastSlash = path.lastIndexOf('/')
	if (lastSlash < 0) {
		return path
	}
	return path.substring(0, lastSlash + 1) + "**/" + path.substring(lastSlash + 1)
}

/** Decode a stored path/glob into the user-facing path and recursive flag. */
fun parseDisplayDataPath(storedPath: String): Pair<String, Boolean> {
	if (RECURSIVE_DATA_PATH_MARKER in storedPath) {
		return storedPath.replace(RECURSIVE_DATA_PATH_MARKER, "/") to true
	}
	return storedPath to false
}

/** Whether a stored [dataPath] entry uses recursive search. */
fun storedDataPathIsRecursive(storedPath: String): Boolean =
	RECURSIVE_DATA_PATH_MARKER in storedPath

/** Split a comma-separated value preserving empty entries for index alignment. */
fun parseCommaSeparatedAligned(value: String?): List<String> =
	value
		?.split(',')
		?.map { it.trim() }
		?: emptyList()

val Args.dataPathMdoc: Arg?
	get() = arg("data", "path_mdoc")

val ArgValues.dataPathMdoc: String?
	get() = args.dataPathMdoc
		?.let { get(it) as String? }

val Args.gainReference: Arg?
	get() = arg("gain", "reference")

val Args.dataGain: Arg?
	get() = gainReference

val ArgValues.gainReference: String?
	get() = args.gainReference
		?.let { get(it) as String? }

val ArgValues.dataGain: String?
	get() = gainReference

/** Join gain-reference paths into a comma-separated [gainReference] value (empty entries preserve index alignment). */
fun List<String?>.toDataGainCommaSeparated(): String =
	joinToString(",") { it?.trim().orEmpty() }

/**
 * Whether any gain reference is actually configured.
 *
 * [gainReference] holds one entry per data path, and empty entries are kept to preserve index
 * alignment, so a value like ",," is non-blank but still means no gain reference at all.
 */
val ArgValues.hasGainReference: Boolean
	get() = gainReference
		?.split(',')
		?.any { it.isNotBlank() }
		?: false

// The transforms pyp applies to the gain reference, in the order get_gain_reference applies
// them: horizontal flip, then vertical flip, then a whole number of quarter turns.
// Anything reproducing this orientation for the user has to follow the same order.

val Args.gainFliph: Arg?
	get() = arg("gain", "fliph")

var ArgValues.gainFliph: Boolean?
	get() = args.gainFliph
		?.let { get(it) as Boolean? }
	set(value) { args.gainFliph?.let { set(it, value) } }

val Args.gainFlipv: Arg?
	get() = arg("gain", "flipv")

var ArgValues.gainFlipv: Boolean?
	get() = args.gainFlipv
		?.let { get(it) as Boolean? }
	set(value) { args.gainFlipv?.let { set(it, value) } }

val Args.gainRotation: Arg?
	get() = arg("gain", "rotation")

/**
 * Number of quarter turns. pyp applies these with `numpy.rot90`, which reads as
 * counter-clockwise on screen, despite the parameter being labelled "Clockwise rotation".
 */
var ArgValues.gainRotation: Int?
	get() = args.gainRotation
		?.let { (get(it) as Long?)?.toInt() }
	set(value) { args.gainRotation?.let { set(it, value) } }

val Args.dataParent: Arg
	get() = argOrThrow("data", "parent")
var ArgValues.dataParent: String?
	get() = get(args.dataParent) as String?
	set(value) { set(args.dataParent, value) }

val Args.dataMode: Arg
	get() = argOrThrow("data", "mode")
var ArgValues.dataMode: String?
	get() = get(args.dataMode) as String?
	set(value) { set(args.dataMode, value) }

val Args.dataImport: Arg
	get() = argOrThrow("data", "import")
var ArgValues.dataImport: Boolean?
	get() = get(args.dataImport) as Boolean?
	set(value) { set(args.dataImport, value) }

val Args.dataRetrieve: Arg
	get() = argOrThrow("data", "retrieve")
var ArgValues.dataRetrieve: Boolean?
	get() = get(args.dataRetrieve) as Boolean?
	set(value) { set(args.dataRetrieve, value) }

val Args.extractFmt: Arg
	get() = argOrThrow("extract", "fmt")
var ArgValues.extractFmt: String?
	get() = get(args.extractFmt) as String?
	set(value) { set(args.extractFmt, value) }

val Args.extractStacks: Arg
	get() = argOrThrow("extract", "stacks")
var ArgValues.extractStacks: Boolean?
	get() = get(args.extractStacks) as Boolean?
	set(value) { set(args.extractStacks, value) }

val Args.tomoExtFmt: Arg
	get() = argOrThrow("tomo_ext", "fmt")
var ArgValues.tomoExtFmt: String?
	get() = get(args.tomoExtFmt) as String?
	set(value) { set(args.tomoExtFmt, value) }

val Args.extractBin: Arg
	get() = argOrThrow("extract", "bin")
var ArgValues.extractBin: Long?
	get() = get(args.extractBin) as Long?
	set(value) { set(args.extractBin, value) }

val Args.extractCls: Arg
	get() = argOrThrow("extract", "cls")
var ArgValues.extractCls: Long?
	get() = get(args.extractCls) as Long?
	set(value) { set(args.extractCls, value) }
val ArgValues.extractClsOrThrow: Long
	get() = getOrThrow(args.extractCls) as Long

val Args.extractBox: Arg
	get() = argOrThrow("extract", "box")
val Args.extractBoxDefault: Long
	get() = (extractBox.default as ArgValue.VInt).value
var ArgValues.extractBox: Long?
	get() = get(args.extractBox) as Long?
	set(value) { set(args.extractBox, value) }

/** Number of 2D classes (`relion_classify_optimize.K`), including the block default when unset. */
fun ArgValues.relionClassifyClassCount(): Int {
	val arg = args.arg("relion_classify_optimize", "K") ?: return 0
	val raw = get(arg) ?: arg.default?.value
	return (raw as? Number)?.toInt() ?: 0
}

/**
 * Resources-tab Merge fields on 2D classification.
 * The form shows them only when [relionClassifyNrSplit] is greater than 1, which
 * itself is 1 unless the algorithm is VDAM. Blocks that do not offer `nr_split`
 * skip this cross-tab condition and keep their Merge section.
 */
fun Args.gateMergeResourcesOnVdamSplits(): Args {
	if (args.none { it.isSlurmMergeResource() }) {
		return this
	}
	val maxSplit = arg("relion_classify_optimize", "nr_split")
		?.max
		?.toInt()
		?.coerceAtLeast(2)
		?: 16
	val condition = ArgCondition(
		argId = "nr_split",
		values = (2..maxSplit).map { it.toString() },
		groupId = "relion_classify_optimize",
	)
	return Args(
		blocks,
		groups,
		args.map { arg ->
			if (arg.isSlurmMergeResource()) arg.withCondition(condition) else arg
		}
	)
}

/** Thread counts in the Resources tab, which the site's per-job CPU limit bounds. */
val SLURM_THREAD_ARG_IDS = setOf(
	"tasks",
	"merge_tasks",
	"launch_tasks",
	"daemon_tasks",
	"class2d_tasks",
	"relion_tasks",
	"warp_tasks",
)

/**
 * Stops the form's thread fields at the site's per-job CPU limit.
 * Only a hint: the website refuses a job that asks for more when it is submitted.
 */
fun Args.capThreads(maxCpus: Int): Args =
	capSlurmInts(SLURM_THREAD_ARG_IDS, maxCpus)

/** Memory per thread in the Resources tab, which the site's memory-per-thread limit bounds. */
val SLURM_MEMORY_PER_THREAD_ARG_IDS = setOf(
	"memory_per_task",
	"merge_memory_per_task",
	"launch_memory_per_task",
	"daemon_memory_per_task",
	"class2d_memory_per_task",
	"relion_memory_per_task",
	"warp_memory_per_task",
)

/**
 * Stops the form's memory-per-thread fields at the site's limit, in GB.
 * Only a hint: the website refuses a job that asks for more when it is submitted.
 */
fun Args.capMemoryPerThread(maxGiB: Int): Args =
	capSlurmInts(SLURM_MEMORY_PER_THREAD_ARG_IDS, maxGiB)

private fun Args.capSlurmInts(argIds: Set<String>, limit: Int): Args =
	Args(
		blocks,
		groups,
		args.map { arg ->
			if (arg.groupId == "slurm" && arg.argId in argIds && arg.type is ArgType.TInt) {
				val max = arg.max?.coerceAtMost(limit.toDouble()) ?: limit.toDouble()
				arg.withMax(max)
			} else {
				arg
			}
		}
	)

private fun Arg.isSlurmMergeResource(): Boolean {
	if (groupId != "slurm") {
		return false
	}
	val comma = name.indexOf(", ")
	return comma > 0 && name.substring(0, comma).equals("Merge", ignoreCase = true)
}

/** VDAM-only particle splits (`relion_classify_optimize.nr_split`). EM always returns 1. */
fun ArgValues.relionClassifyNrSplit(): Int {
	val optimizerArg = args.arg("relion_classify_optimize", "optimizer")
	val optimizer = (optimizerArg?.let { get(it) } ?: optimizerArg?.default?.value) as? String
	if (optimizer != "vdam") {
		return 1
	}
	val arg = args.arg("relion_classify_optimize", "nr_split") ?: return 1
	val raw = get(arg) ?: arg.default?.value
	return (raw as? Number)?.toInt()?.coerceIn(1, 16) ?: 1
}

/** Class2D helical segments (`relion_classify_helix.helix`). */
fun ArgValues.relionClassifyHelicalSegments(): Boolean {
	val arg = args.arg("relion_classify_helix", "helix")
		?: args.arg("relion_classify_general", "helix")
		?: return false
	val raw = get(arg) ?: arg.default?.value
	return raw as? Boolean ?: false
}

val Args.ctfMinRes: Arg
	get() = argOrThrow("ctf", "min_res")
val ArgValues.ctfMinResOrThrow: Double
	get() = getOrThrow(args.ctfMinRes) as Double

val Args.scopePixel: Arg
	get() = argOrThrow("scope", "pixel")
val ArgValues.scopePixel: ValueA?
	get() = (get(args.scopePixel) as Double?)?.let { ValueA(it) }
val ArgValues.scopePixelOrThrow: ValueA
	get() = ValueA(getOrThrow(args.scopePixel) as Double)

val Args.scopeVoltage: Arg
	get() = argOrThrow("scope", "voltage")
val ArgValues.scopeVoltage: Double?
	get() = get(args.scopeVoltage) as Double?

val Args.scopeDoseRate: Arg
	get() = argOrThrow("scope", "dose_rate")
val ArgValues.scopeDoseRate: Double?
	get() = get(args.scopeDoseRate) as Double?
val ArgValues.scopeDoseRateOrDefault: Double
	get() = getOrDefault(args.scopeDoseRate) as Double

val Args.scopeTiltAxis: Arg?
	get() = arg("scope", "tilt_axis")
val ArgValues.scopeTiltAxis: Double?
	get() = args.scopeTiltAxis?.let { get(it) as Double? }

val Args.movieNoFrames: Arg?
	get() = arg("movie", "no_frames")
val ArgValues.movieNoFrames: Boolean?
	get() = args.movieNoFrames?.let { get(it) as Boolean? }

/** "EER frames to average": successive EER frames summed into each frame when reading EER movies. */
val Args.movieEerFrames: Arg?
	get() = arg("movie", "eer_frames")
val ArgValues.movieEerFrames: Long?
	get() = args.movieEerFrames?.let { get(it) as Long? }


/**
 * Values for "EER frames to average" that split [frames] EER frames evenly, as (value, resulting frames).
 * Prefers values leaving 10 to 200 averaged frames (typical for motion correction); falls back to every
 * factor between 1 and [frames] when none do.
 */
fun eerFramesSuggestions(frames: Int): List<Pair<Int, Int>> {
	if (frames < 2) {
		return emptyList()
	}
	val factors = (1..frames).filter { frames % it == 0 }
	val typical = factors.filter { frames / it in 10..200 && it > 1 }
	val chosen = typical.ifEmpty { factors.filter { it in 2 until frames } }
	return chosen.map { it to frames / it }
}

val Args.movieSource: Arg?
	get() = arg("movie", "source")
val ArgValues.movieSource: String?
	get() = args.movieSource?.let { get(it) as String? }

val Args.moviePattern: Arg?
	get() = arg("movie", "pattern")
val ArgValues.moviePattern: String?
	get() = args.moviePattern?.let { get(it) as String? }

val ArgValues.movieMdocPrefix: Boolean
	get() = get(MicromonArgs.movieMdocPrefix) as Boolean? ?: false

val ArgValues.movieMdocPrefixSep: String
	get() = (get(MicromonArgs.movieMdocPrefixSep) as String?)?.ifBlank { null } ?: "_"

val ArgValues.movieTiltScheme: String
	get() = (get(MicromonArgs.movieTiltScheme) as String?) ?: ""

val Args.dataBin: Arg
	get() = argOrThrow("data", "bin")
val ArgValues.dataBin: Long?
	get() = get(args.dataBin) as Long?
val ArgValues.dataBinOrDefault: Long
	get() = getOrDefault(args.dataBin) as Long

val Args.tomoRecBinning: Arg
	get() = argOrThrow("tomo_rec", "binning")
val ArgValues.tomoRecBinning: Double?
	get() = get(args.tomoRecBinning) as Double?
val ArgValues.tomoRecBinningOrDefault: Double
	get() = getOrDefault(args.tomoRecBinning) as Double

val Args.tomoRecGenerateHalves: Arg
	get() = argOrThrow("tomo_rec", "generate_halves")
var ArgValues.tomoRecGenerateHalves: Boolean?
	get() = get(args.tomoRecGenerateHalves) as Boolean?
	set(value) { set(args.tomoRecGenerateHalves, value) }

val Args.movieGenerateHalves: Arg
	get() = argOrThrow("movie", "generate_halves")
var ArgValues.movieGenerateHalves: Boolean?
	get() = get(args.movieGenerateHalves) as Boolean?
	set(value) { set(args.movieGenerateHalves, value) }

val Args.tomoDenoiseIsonet2Mask: Arg
	get() = argOrThrow("tomo_denoise", "isonet2_mask")
var ArgValues.tomoDenoiseIsonet2Mask: Boolean?
	get() = get(args.tomoDenoiseIsonet2Mask) as Boolean?
	set(value) { set(args.tomoDenoiseIsonet2Mask, value) }

val Args.refineMode: Arg
	get() = argOrThrow("refine", "mode")
var ArgValues.refineMode: String?
	get() = get(args.refineMode) as String?
	set(value) { set(args.refineMode, value) }

val Args.reconstructCutoff: Arg
	get() = argOrThrow("reconstruct", "cutoff")
var ArgValues.reconstructCutoff: String?
	get() = get(args.reconstructCutoff) as String?
	set(value) { set(args.reconstructCutoff, value) }

val Args.streamTransferTarget: Arg
	get() = argOrThrow("stream", "transfer_target")
var ArgValues.streamTransferTarget: String?
	get() = get(args.streamTransferTarget) as String?
	set(value) { set(args.streamTransferTarget, value) }

val Args.streamSessionGroup: Arg
	get() = argOrThrow("stream", "session_group")
var ArgValues.streamSessionGroup: String?
	get() = get(args.streamSessionGroup) as String?
	set(value) { set(args.streamSessionGroup, value) }

val Args.streamSessionName: Arg
	get() = argOrThrow("stream", "session_name")
var ArgValues.streamSessionName: String?
	get() = get(args.streamSessionName) as String?
	set(value) { set(args.streamSessionName, value) }

/** Tilts per series for tomography sessions (absent in single-particle session args). */
val Args.streamNumTilts: Arg?
	get() = arg("stream", "num_tilts")
val ArgValues.streamNumTilts: Long?
	get() = args.streamNumTilts?.let { get(it) as Long? }

val Args.streamTransferLocal: Arg
	get() = argOrThrow("stream", "transfer_local")
var ArgValues.streamTransferLocal: Boolean?
	get() = get(args.streamTransferLocal) as Boolean?
	set(value) { set(args.streamTransferLocal, value) }

val Args.importMode: Arg
	get() = argOrThrow("import", "mode")
var ArgValues.importMode: String?
	get() = get(args.importMode) as String?
	set(value) { set(args.importMode, value) }

val Args.importReadStar: Arg
	get() = argOrThrow("import", "read_star")
var ArgValues.importReadStar: Boolean?
	get() = get(args.importReadStar) as Boolean?
	set(value) { set(args.importReadStar, value) }

val Args.importRelionPath: Arg
	get() = argOrThrow("import", "relion_path")
val ArgValues.importRelionPath: String?
	get() = get(args.importRelionPath) as String?
val ArgValues.importRelionPathOrThrow: String
	get() = getOrThrow(args.importRelionPath) as String

val Args.sharpenCistemHighResBfactor: Arg
	get() = argOrThrow("sharpen_cistem", "high_res_bfactor")
val Args.defaultSharpenCistemHighResBfactor: Double
	get() = sharpenCistemHighResBfactor.defaultOrThrow.value as Double
val ArgValues.sharpenCistemHighResBfactor: Double?
	get() = get(args.sharpenCistemHighResBfactor) as Double?

val Args.detectNn3dUseDenoised: Arg
	get() = argOrThrow("detect_nn3d", "use_denoised")
val ArgValues.detectNn3dUseDenoised: Boolean?
	get() = getOrDefault(args.detectNn3dUseDenoised) as Boolean

val Args.detectFulltiltUseDenoised: Arg
	get() = argOrThrow("detect_fulltilt", "use_denoised")
val ArgValues.detectFulltiltUseDenoised: Boolean?
	get() = getOrDefault(args.detectFulltiltUseDenoised) as Boolean
val Args.detectEasymodeUseDenoised: Arg
	get() = argOrThrow("detect_easymode", "use_denoised")
val ArgValues.detectEasymodeUseDenoised: Boolean?
	get() = getOrDefault(args.detectEasymodeUseDenoised) as Boolean

val Args.detectMiloUseDenoised: Arg
	get() = argOrThrow("detect_milo", "use_denoised")
val ArgValues.detectMiloUseDenoised: Boolean?
	get() = getOrDefault(args.detectMiloUseDenoised) as Boolean

/** false when the arg is missing from the pyp config (e.g., older pyp versions) */
val ArgValues.detectMiloSkipTomograms: Boolean
	get() {
		val arg = args.arg("detect_milo", "skip_tomograms") ?: return false
		return (get(arg) ?: arg.default?.value) as? Boolean ?: false
	}

val Args.detectMiloNumClusters: Arg
	get() = argOrThrow("detect_milo", "num_clusters")
val ArgValues.detectMiloNumClusters: Int
	get() = (getOrDefault(args.detectMiloNumClusters) as Long).toInt()
val ArgValues.detectMiloNumClustersOrNull: Int?
	get() {
		val arg = args.arg("detect_milo", "num_clusters") ?: return null
		val raw = get(arg) ?: arg.default?.value ?: return null
		return when (raw) {
			is Long -> raw.toInt()
			is Int -> raw
			is Number -> raw.toInt()
			else -> null
		}
	}

val Args.detectMiloUseIterative: Arg
	get() = argOrThrow("detect_milo", "use_iterative")
val ArgValues.detectMiloUseIterative: Boolean?
	get() = getOrDefault(args.detectMiloUseIterative) as Boolean

val Args.detectMiloLabels: Arg
	get() = argOrThrow("detect_milo", "labels")
var ArgValues.detectMiloLabels: String?
	get() = get(args.detectMiloLabels) as String?
	set(value) { set(args.detectMiloLabels, value) }

val Args.detectMiloExcludeLabels: Arg
	get() = argOrThrow("detect_milo", "exclude_labels")
var ArgValues.detectMiloExcludeLabels: Boolean?
	get() = getOrDefault(args.detectMiloExcludeLabels) as Boolean
	set(value) { set(args.detectMiloExcludeLabels, value) }

/** Comma-separated MiLoPYP class labels from a saved train-block arg. */
fun parseDetectMiloClassLabels(raw: String?): List<Int> =
	raw.orEmpty()
		.split(',')
		.mapNotNull { it.trim().toIntOrNull() }
		.filter { it > 0 }
		.distinct()

/**
 * Clusters that should stay selected after applying [labels] as either an include
 * list or, when [exclude] is true, an exclude list.
 */
fun includedMiloClusters(labels: List<Int>, exclude: Boolean, numClusters: Int): List<Int> {
	if (numClusters <= 0 || labels.isEmpty()) {
		return emptyList()
	}
	val named = labels.filter { it in 1..numClusters }.distinct()
	if (named.isEmpty()) {
		return emptyList()
	}
	return if (exclude) {
		(1..numClusters).filter { it !in named.toSet() }
	} else {
		named.sorted()
	}
}

val Args.detectNn3dMiloClasses: Arg
	get() = argOrThrow("detect_nn3d", "milo_classes")
var ArgValues.detectNn3dMiloClasses: String?
	get() = get(args.detectNn3dMiloClasses) as String?
	set(value) { set(args.detectNn3dMiloClasses, value) }

val Args.detectNn3dMiloImport: Arg
	get() = argOrThrow("detect_nn3d", "milo_import")
var ArgValues.detectNn3dMiloImport: String?
	get() = get(args.detectNn3dMiloImport) as String?
	set(value) { set(args.detectNn3dMiloImport, value) }

val Args.detectMethod: Arg
	get() = argOrThrow("detect", "method")
val ArgValues.detectMethod: DetectMethod?
	get() = DetectMethod[get(args.detectMethod) as String?]
val ArgValues.detectMethodOrDefault: DetectMethod
	get() = DetectMethod[getOrDefault(args.detectMethod) as String]
		?: throw NoSuchElementException(
			"detectMethod default ${getOrDefault(args.detectMethod)} is invalid."
				+ " Need one of ${DetectMethod.values().map { it.id }}"
		)

@Serializable
enum class DetectMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Auto("auto", { ParticlesList.autoParticles2D(it) }),
	All("all", { ParticlesList.autoParticles2D(it) }),
	Manual("manual", { ParticlesList.manualParticles2D(it) }),
	Import("import", { ParticlesList.autoParticles2D(it) }),
	PYPTrain("pyp-train", { ParticlesList.manualParticles2D(it) }),
	PYPEval("pyp-eval", { ParticlesList.autoParticles2D(it) }),
	TopazTrain("topaz-train", { ParticlesList.manualParticles2D(it) }),
	TopazEval("topaz-eval", { ParticlesList.autoParticles2D(it) }),
	Amyloid("amyloid", { ParticlesList.autoParticles2D(it) });

	companion object {
		operator fun get(id: String?): DetectMethod? =
			values().find { it.id == id }
	}
}

val Args.detectRad: Arg?
	get() = arg("detect", "rad")
val Args.detect2dRad: Arg?
	get() = arg("detect2d", "rad")

private fun ArgValues.particleRadiusA(arg: Arg?): ValueA? =
	arg?.let { get(it) as Double? }?.let { ValueA(it) }

private fun Arg.defaultRadiusA(): ValueA? =
	(default?.value as? Double)?.let { ValueA(it) }

/** Particle radius from legacy `detect_rad`, or SPA picking `detect2d_rad`. */
val ArgValues.detectRad: ValueA?
	get() = particleRadiusA(args.detectRad)
		?: particleRadiusA(args.detect2dRad)
val ArgValues.detectRadOrThrow: ValueA
	get() = detectRad
		?: throw NoSuchElementException("missing value: detect_rad or detect2d_rad")
/** The explicitly-set detect radius, or the argument's default value when not set. */
val ArgValues.detectRadOrDefault: ValueA?
	get() = detectRad
		?: args.detectRad?.defaultRadiusA()
		?: args.detect2dRad?.defaultRadiusA()


val Args.tomoVirMethod: Arg
	get() = argOrThrow("tomo_vir", "method")
val ArgValues.tomoVirMethod: TomoVirMethod?
	get() = TomoVirMethod[get(args.tomoVirMethod) as String?]
val ArgValues.tomoVirMethodOrDefault: TomoVirMethod
	get() = TomoVirMethod[getOrDefault(args.tomoVirMethod) as String]
		?: throw NoSuchElementException(
			"tomoVirMethod default ${getOrDefault(args.tomoVirMethod)} is invalid."
			+ " Need one of ${TomoVirMethod.values().map { it.id }}"
		)

@Serializable
enum class TomoVirMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Auto("auto", { ParticlesList.autoVirions(it) }),
	Manual("manual", { ParticlesList.manualVirions(it) }),
	PYPTrain("pyp-train", { ParticlesList.manualVirions(it) }),
	PYPEval("pyp-eval", { ParticlesList.autoVirions(it) });

	companion object {
		operator fun get(id: String?): TomoVirMethod? =
			values().find { it.id == id }
	}
}

val Args.tomoVirRad: Arg
	get() = argOrThrow("tomo_vir", "rad")
val ArgValues.tomoVirRad: ValueA?
	get() = (get(args.tomoVirRad) as Double?)?.let { ValueA(it) }
val ArgValues.tomoVirRadOrDefault: ValueA
	get() = ValueA(getOrDefault(args.tomoVirRad) as Double)


val Args.tomoVirBinn: Arg
	get() = argOrThrow("tomo_vir", "binn")
val ArgValues.tomoVirBinn: Long?
	get() = get(args.tomoVirBinn) as Long?
val ArgValues.tomoVirBinnOrDefault: Long
	get() = getOrDefault(args.tomoVirBinn) as Long


val Args.tomoVirDetectMethod: Arg
	get() = argOrThrow("tomo_vir", "detect_method")
val ArgValues.tomoVirDetectMethod: TomoVirDetectMethod?
	get() = TomoVirDetectMethod[get(args.tomoVirDetectMethod) as String?]
val ArgValues.tomoVirDetectMethodOrDefault: TomoVirDetectMethod
	get() = TomoVirDetectMethod[getOrDefault(args.tomoVirDetectMethod) as String]
		?: throw NoSuchElementException(
			"tomoVirDetectMethod default ${getOrDefault(args.tomoVirDetectMethod)} is invalid."
				+ " Need one of ${TomoVirDetectMethod.values().map { it.id }}"
		)

@Serializable
enum class TomoVirDetectMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Auto("template", { ParticlesList.autoParticles3D(it) }),
	Manual("mesh", { ParticlesList.autoParticles3D(it) });

	companion object {
		operator fun get(id: String?): TomoVirDetectMethod? =
			values().find { it.id == id }
	}
}


val Args.tomoPickMethod: Arg
	get() = argOrThrow("tomo_pick", "method")
var ArgValues.tomoPickMethod: TomoPickMethod?
	get() = TomoPickMethod[get(args.tomoPickMethod) as String?]
	set(value) { set(args.tomoPickMethod, value?.id) }
val ArgValues.tomoPickMethodOrDefault: TomoPickMethod
	get() = TomoPickMethod[getOrDefault(args.tomoPickMethod) as String]
		?: throw NoSuchElementException(
			"tomoPickMethod default ${getOrDefault(args.tomoPickMethod)} is invalid."
				+ " Need one of ${TomoPickMethod.values().map { it.id }}"
		)


@Serializable
enum class TomoPickMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Auto("auto", { ParticlesList.autoParticles3D(it) }),
	Import("import", { ParticlesList.autoParticles3D(it) }),
	Manual("manual", { ParticlesList.manualParticles3D(it) }),
	Virions("virions", { ParticlesList.autoParticles3D(it) }),
	Pytom("pytom", { ParticlesList.autoParticles3D(it) }),
	Warp("warp", { ParticlesList.autoParticles3D(it) });

	companion object {
		operator fun get(id: String?): TomoPickMethod? =
			values().find { it.id == id }
	}
}

val Args.tomoSpkMethod: Arg
	get() = argOrThrow("tomo_spk", "method")
var ArgValues.tomoSpkMethod: TomoSpkMethod?
	get() = TomoSpkMethod[get(args.tomoSpkMethod) as String?]
	set(value) { set(args.tomoSpkMethod, value?.id) }
val ArgValues.tomoSpkMethodOrDefault: TomoSpkMethod
	get() = TomoSpkMethod[getOrDefault(args.tomoSpkMethod) as String]
		?: throw NoSuchElementException(
			"tomoSpkMethod default ${getOrDefault(args.tomoSpkMethod)} is invalid."
				+ " Need one of ${TomoSpkMethod.values().map { it.id }}"
		)


@Serializable
enum class TomoSpkMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Auto("auto", { ParticlesList.autoParticles3D(it) }),
	Import("import", { ParticlesList.autoParticles3D(it) }),
	Manual("manual", { ParticlesList.manualParticles3D(it) }),
	PYPTrain("pyp-train", { ParticlesList.autoParticles3D(it) }),
	PYPEval("pyp-eval", { ParticlesList.autoParticles3D(it) }),
	TopazTrain("topaz-train", { ParticlesList.autoParticles3D(it) }),
	TopazEval("topaz-eval", { ParticlesList.autoParticles3D(it) });

	companion object {
		operator fun get(id: String?): TomoSpkMethod? =
			values().find { it.id == id }
	}
}


val Args.tomoSpkRad: Arg
	get() = argOrThrow("tomo_spk", "rad")
val ArgValues.tomoSpkRad: ValueA?
	get() = (get(args.tomoSpkRad) as Double?)?.let { ValueA(it) }
val ArgValues.tomoSpkRadOrDefault: ValueA
	get() = ValueA(getOrDefault(args.tomoSpkRad) as Double)


val Args.tomoPickRad: Arg
	get() = argOrThrow("tomo_pick", "rad")
val ArgValues.tomoPickRad: ValueA?
	get() = (get(args.tomoPickRad) as Double?)?.let { ValueA(it) }
val ArgValues.tomoPickRadOrDefault: ValueA
	get() = ValueA(getOrDefault(args.tomoPickRad) as Double)


val Args.tomoSrfMethod: Arg
	get() = argOrThrow("tomo_srf", "detect_method")
val ArgValues.tomoSrfMethod: TomoSrfMethod?
	get() = TomoSrfMethod[get(args.tomoSrfMethod) as String?]
val ArgValues.tomoSrfMethodOrDefault: TomoSrfMethod
	get() = TomoSrfMethod[getOrDefault(args.tomoSrfMethod) as String]
		?: throw NoSuchElementException(
			"tomoSrfMethod default ${getOrDefault(args.tomoSrfMethod)} is invalid."
				+ " Need one of ${TomoSrfMethod.values().map { it.id }}"
		)

@Serializable
enum class TomoSrfMethod(
	val id: String,
	@ExportServiceProperty(skip=true)
	val particlesList: (ownerId: String) -> ParticlesList?
) {

	None("none", { null }),
	Template("template", { ParticlesList.autoParticles3D(it) }),
	Mesh("mesh", { ParticlesList.autoParticles3D(it) });

	companion object {
		operator fun get(id: String?): TomoSrfMethod? =
			values().find { it.id == id }
	}
}


val Args.tomodrgnVaeTrainEpochs: Arg
	get() = argOrThrow("tomodrgn_vae_train", "epochs")
val ArgValues.tomodrgnVaeTrainEpochs: Int
	get() = (getOrDefault(args.tomodrgnVaeTrainEpochs) as Long).toInt()
val Args.tomodrgnVaeConvergenceFinalMaxima: Arg
	get() = argOrThrow("tomodrgn_vae_convergence", "final_maxima")
val ArgValues.tomodrgnVaeConvergenceFinalMaxima: Int
	get() = (getOrDefault(args.tomodrgnVaeConvergenceFinalMaxima) as Long).toInt()
val Args.tomodrgnVaeConvergenceEpochInterval: Arg
	get() = argOrThrow("tomodrgn_vae_convergence", "epoch_interval")
val ArgValues.tomodrgnVaeConvergenceEpochInterval: Int
	get() = (getOrDefault(args.tomodrgnVaeConvergenceEpochInterval) as Long).toInt()


val Args.tomodrgnAnalyzeSkipumap: Arg
	get() = argOrThrow("tomodrgn_analyze", "skipumap")
val ArgValues.tomodrgnAnalyzeSkipumap: Boolean
	get() = getOrDefault(args.tomodrgnAnalyzeSkipumap) as Boolean
val Args.tomodrgnAnalyzePc: Arg
	get() = argOrThrow("tomodrgn_analyze", "pc")
val ArgValues.tomodrgnAnalyzePc: Int
	get() = (getOrDefault(args.tomodrgnAnalyzePc) as Long).toInt()
val Args.tomodrgnAnalyzeKsample: Arg
	get() = argOrThrow("tomodrgn_analyze", "ksample")
val ArgValues.tomodrgnAnalyzeKsample: Int
	get() = (getOrDefault(args.tomodrgnAnalyzeKsample) as Long).toInt()
val Args.tomodrgnAnalyzeVolumesKsample: Arg
	get() = argOrThrow("tomodrgn_analyze_volumes", "ksample")
val ArgValues.tomodrgnAnalyzeVolumesKsample: Int
	get() = (getOrDefault(args.tomodrgnAnalyzeVolumesKsample) as Long).toInt()

val Args.cryodrgnSkipumap: Arg
	get() = argOrThrow("cryodrgn_analysis", "skipumap")
val ArgValues.cryodrgnSkipumap: Boolean
	get() = getOrDefault(args.cryodrgnSkipumap) as Boolean
val Args.cryodrgnPc: Arg
	get() = argOrThrow("cryodrgn_analysis", "pc")
val ArgValues.cryodrgnPc: Int
	get() = (getOrDefault(args.cryodrgnPc) as Long).toInt()
val Args.cryodrgnKsample: Arg
	get() = argOrThrow("cryodrgn_analysis", "ksample")
val ArgValues.cryodrgnKsample: Int
	get() = (getOrDefault(args.cryodrgnKsample) as Long).toInt()
val Args.cryodrgnEpoch: Arg
	get() = argOrThrow("cryodrgn_train", "epochs")
val ArgValues.cryodrgnEpoch: Int
	get() = (getOrDefault(args.cryodrgnEpoch) as Long).toInt()

val Args.prismEnable: Arg
	get() = argOrThrow("prism", "enable")
var ArgValues.prismEnable: Boolean?
	get() = get(args.prismEnable) as Boolean?
	set(value) { set(args.prismEnable, value) }
val Args.prismTrainNClusters: Arg
	get() = argOrThrow("prism", "train_n_clusters")
val ArgValues.prismTrainNClusters: Int
	get() = (getOrDefault(args.prismTrainNClusters) as Long).toInt()
val Args.prismTrainReal: Arg
	get() = argOrThrow("prism", "train_real")
var ArgValues.prismTrainReal: Boolean?
	get() = get(args.prismTrainReal) as Boolean?
	set(value) { set(args.prismTrainReal, value) }
val Args.prismTrainFft: Arg
	get() = argOrThrow("prism", "train_fft")
var ArgValues.prismTrainFft: Boolean?
	get() = get(args.prismTrainFft) as Boolean?
	set(value) { set(args.prismTrainFft, value) }

val Args.svaMode: Arg
	get() = argOrThrow("sva", "mode")
var ArgValues.svaMode: String?
	get() = get(args.svaMode) as String?
	set(value) { set(args.svaMode, value) }
val Args.svaClassNum: Arg
	get() = argOrThrow("sva_class", "num")
val ArgValues.svaClassNum: Int
	get() = (getOrDefault(args.svaClassNum) as Long).toInt()
val Args.svaIterations: Arg
	get() = argOrThrow("sva_refine", "iter")
val ArgValues.svaIterations: Int
	get() = (getOrDefault(args.svaIterations) as Long).toInt()
var ArgValues.svaRefineIter: Int?
	get() = (get(args.svaIterations) as Long?)?.toInt()
	set(value) { set(args.svaIterations, value?.toLong()) }
val Args.svaClassSelection: Arg
	get() = argOrThrow("sva_class", "selection")
var ArgValues.svaClassSelection: String?
	get() = get(args.svaClassSelection) as String?
	set(value) { set(args.svaClassSelection, value) }
val Args.svaCenteringIterations: Arg
	get() = argOrThrow("sva_centering", "iterations")
val ArgValues.svaCenteringIterations: Int
	get() = (getOrDefault(args.svaCenteringIterations) as Long).toInt()
val Args.svaClassSelectionFraction: Arg
	get() = argOrThrow("sva_class", "selection_fraction")
val ArgValues.svaClassSelectionFraction: Int
	get() = (getOrDefault(args.svaClassSelectionFraction) as Long).toInt()
val Args.svaApplySymmetry: Arg
	get() = argOrThrow("sva_centering", "symmetry")
val ArgValues.svaApplySymmetry: Boolean
	get() = getOrDefault(args.svaApplySymmetry) as Boolean
val Args.svaCSymmetry: Arg
	get() = argOrThrow("sva", "symmetry")
val ArgValues.svaCSymmetry: Int
	get() = (getOrDefault(args.svaCSymmetry) as Long).toInt()

fun ArgValues.svaJobInfoString(classCount: Int? = null): String {
	val iter = svaRefineIter ?: svaIterations
	val extra = when (svaMode) {
		"0" -> "${svaCenteringIterations} centering iteration(s)"
		"1", "2" -> {
			val n = classCount ?: svaClassNum
			if (n > 0) "$n class(es)" else null
		}
		"3" -> "C$svaCSymmetry symmetry"
		else -> null
	}
	return if (extra != null) {
		"Iteration $iter: $extra"
	} else {
		"Iteration $iter"
	}
}

/**
 * arguments for micromon itself and not pyp
 */
object MicromonArgs {

	private fun slurmSectionTemplateArg(
		argId: String,
		sectionPrefix: String,
		jobKind: String,
		condition: ArgCondition? = null,
		hidden: ArgHidden = ArgHidden.none(),
	) = Arg(
		groupId = "slurm",
		argId = argId,
		name = "$sectionPrefix, Cluster Template",
		description = "Override the global Cluster Template for $jobKind jobs",
		type = ArgType.TStr(),
		required = false,
		advanced = true,
		input = ArgInput.ClusterTemplate(),
		target = ArgTarget.Micromon,
		condition = condition,
		hidden = hidden,
	)

	/**
	 * Blocks that export particles through Warp only submit the Warp/M job when the user picks that
	 * export method, so the Warp/M resources follow the same choice. Blocks without the extract tab
	 * (M-core refinement) always run Warp/M and are unaffected.
	 */
	val warpExportSelected = ArgCondition(
		argId = "particle_export",
		values = listOf("warp"),
		groupId = "extract"
	)

	val slurmTemplate = Arg(
		groupId = "slurm",
		argId = "template",
		name = "Cluster Template",
		description = "Job runtime configuration on the cluster. Used by all jobs unless a section template is set.",
		type = ArgType.TStr(),
		required = false,
		input = ArgInput.ClusterTemplate(),
		target = ArgTarget.Micromon
	)

	/** Particle Stack Extraction has no Split or Merge resource section. */
	private val hiddenOnStackExtract = ArgHidden.some(listOf("tomo_stack_extract"))

	val slurmSplitTemplate = slurmSectionTemplateArg(
		"split_template",
		"Split",
		"Split",
		hidden = hiddenOnStackExtract,
	)

	val slurmMergeTemplate = slurmSectionTemplateArg(
		"merge_template",
		"Merge",
		"Merge",
		hidden = hiddenOnStackExtract,
	)

	val slurmRelionTemplate = slurmSectionTemplateArg("relion_template", "Relion", "Relion")

	val slurmWarpTemplate = slurmSectionTemplateArg("warp_template", "Warp/M", "Warp/M", warpExportSelected)

	val slurmPreprocessingTemplate = slurmSectionTemplateArg(
		"preprocess_template",
		"Pre-processing",
		"Pre-processing",
	)

	val slurmClass2dTemplate = slurmSectionTemplateArg(
		"class2d_template",
		"2D classification",
		"2D classification",
	)

	val slurmLaunchCpus = Arg(
		groupId = "slurm",
		argId = "launch_tasks",
		name = "Launch, Threads",
		description = "Number of threads used for Launch job",
		type = ArgType.TInt(),
		required = false,
		default = ArgValue.VInt(1),
		target = ArgTarget.Micromon
	)

	val slurmLaunchMemory = Arg(
		groupId = "slurm",
		argId = "launch_memory_per_task",
		name = "Launch, Memory per thread (GB)",
		description = "Amount of memory per thread used for Launch job (0=all memory in node, GB)",
		type = ArgType.TInt(),
		required = false,
		advanced = true,
		default = ArgValue.VInt(4),
		target = ArgTarget.Micromon
	)

	val slurmLaunchWalltime = Arg(
		groupId = "slurm",
		argId = "launch_walltime",
		name = "Launch, Walltime (dd-hh:mm:ss)",
		description = "Max running time for Launch job (dd-hh:mm:ss)",
		type = ArgType.TStr(),
		required = false,
		advanced = true,
		default = ArgValue.VStr("2:00:00"),
		target = ArgTarget.Micromon
	)

	val slurmLaunchGres = Arg(
		groupId = "slurm",
		argId = "launch_gres",
		name = "Launch, Gres",
		description = "List of generic resource scheduling options for Launch job",
		type = ArgType.TStr(),
		default = ArgValue.VStr(""),
		required = false,
		advanced = true,
		target = ArgTarget.Micromon
	)

	val movieMdocPrefix = Arg(
		groupId = "movie",
		argId = "mdoc_prefix",
		name = "Prefix SubFramePath with mdoc name",
		description = "Look up movies as <mdoc name>_<SubFramePath filename> in the Sources folder",
		type = ArgType.TBool(),
		default = ArgValue.VBool(false),
		required = false,
		// Grouping UI on tomo raw-data import and tomo sessions; PYP preprocess reads this from pyp_params.toml
		hidden = ArgHidden.only(listOf("tomo_import_raw", "stream_tomo")),
		target = ArgTarget.Micromon
	)

	val movieMdocPrefixSep = Arg(
		groupId = "movie",
		argId = "mdoc_prefix_sep",
		name = "Mdoc name prefix separator",
		description = "Text inserted between the mdoc name and the SubFramePath filename",
		type = ArgType.TStr(),
		default = ArgValue.VStr("_"),
		required = false,
		// Consumed by PYP resolve_mdoc_frame_path when movie_mdoc_prefix is set
		hidden = ArgHidden.only(listOf("tomo_import_raw", "stream_tomo")),
		target = ArgTarget.Micromon
	)

	val movieTiltScheme = Arg(
		groupId = "movie",
		argId = "tilt_scheme",
		name = "Tilt scheme",
		description = "Tilt angles in acquisition order, used when SCANORD or ANGLE is missing from filenames",
		type = ArgType.TStr(),
		default = ArgValue.VStr(""),
		required = false,
		hidden = ArgHidden.only(listOf("tomo_import_raw")),
		target = ArgTarget.Micromon
	)

	val movieGroupingArgs = listOf(
		movieMdocPrefix,
		movieMdocPrefixSep,
		movieTiltScheme
	)

	val slurmLaunch = listOf(
		slurmLaunchCpus,
		slurmLaunchMemory,
		slurmLaunchWalltime,
		slurmLaunchGres,
		slurmTemplate,
	)

	val slurmSectionTemplates = listOf(
		slurmSplitTemplate,
		slurmMergeTemplate,
		slurmRelionTemplate,
		slurmWarpTemplate,
		slurmPreprocessingTemplate,
		slurmClass2dTemplate,
	)

	/** Launch resources plus per-section cluster templates shown on the Resources tab. */
	val slurmResourceArgs = slurmLaunch + slurmSectionTemplates

	val args = Args(
		blocks = emptyList(),
		groups = emptyList(),
		args = slurmLaunch
	)
}

/** Resources-tab section that owns a cluster template and corresponding cluster jobs. */
enum class SlurmResourceSection {
	Launch,
	Split,
	Merge,
	Relion,
	Warp,
	Preprocessing,
	Class2d;

	val templateArg: Arg?
		get() = when (this) {
			Launch -> null
			Split -> MicromonArgs.slurmSplitTemplate
			Merge -> MicromonArgs.slurmMergeTemplate
			Relion -> MicromonArgs.slurmRelionTemplate
			Warp -> MicromonArgs.slurmWarpTemplate
			Preprocessing -> MicromonArgs.slurmPreprocessingTemplate
			Class2d -> MicromonArgs.slurmClass2dTemplate
		}
}

private fun ArgValues.slurmTemplateValue(arg: Arg): String? =
	(get(arg) as String?)?.takeIf { it.isNotBlank() }

val ArgValues.slurmTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmTemplate)

val ArgValues.slurmSplitTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmSplitTemplate)

val ArgValues.slurmMergeTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmMergeTemplate)

val ArgValues.slurmRelionTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmRelionTemplate)

val ArgValues.slurmWarpTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmWarpTemplate)

val ArgValues.slurmPreprocessingTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmPreprocessingTemplate)

val ArgValues.slurmClass2dTemplate: String?
	get() = slurmTemplateValue(MicromonArgs.slurmClass2dTemplate)

/**
 * Template for [section]. Unset (or Launch) sections use the global Cluster Template.
 */
fun ArgValues.slurmTemplateFor(section: SlurmResourceSection): String? {
	val specific = section.templateArg?.let { slurmTemplateValue(it) }
	return specific ?: slurmTemplate
}

/**
 * Map a cluster job's type / `pyp_<jobtype>` name onto a Resources-tab section.
 * Launch jobs set `type=launch`; PYP child jobs typically omit type and encode
 * the job kind in [clusterName].
 */
fun slurmResourceSectionForClusterJob(type: String?, clusterName: String?): SlurmResourceSection {
	if (type?.equals("launch", ignoreCase = true) == true) {
		return SlurmResourceSection.Launch
	}
	val name = clusterName
		?.removePrefix("pyp_")
		?.lowercase()
		?: ""
	return when {
		name == "sess_dta" -> SlurmResourceSection.Launch
		name == "sess_pre" -> SlurmResourceSection.Preprocessing
		name == "sess_ref" -> SlurmResourceSection.Class2d
		// Relion and Warp/M jobs run on their own resources, so they win over the "merge" name rule
		name in RELION_CLUSTER_JOB_NAMES -> SlurmResourceSection.Relion
		name in WARP_CLUSTER_JOB_NAMES -> SlurmResourceSection.Warp
		"merge" in name -> SlurmResourceSection.Merge
		name in MERGE_CLUSTER_JOB_NAMES -> SlurmResourceSection.Merge
		else -> SlurmResourceSection.Split
	}
}

private val RELION_CLUSTER_JOB_NAMES = setOf(
	"relion_refine",
	"relion_class3d",
	"relion_ctfrefine",
	"relion_polish",
	"relion_initial_refine",
	"relion_classify",
	"relion_class_ranker",
	"relion_helix_inimodel2d",
	"relion_image_handler",
	"relion_helix_toolbox",
)

private val WARP_CLUSTER_JOB_NAMES = setOf(
	"warptools_refine",
	"warptools_export_particles",
	// MissAlign train/infer GPU jobs take their resources from the Warp/M section (slurm_warp_*)
	"missaligntrain",
	"missaligninfer",
)

private val MERGE_CLUSTER_JOB_NAMES = setOf(
	"prismpyp",
)

val ArgValues.slurmLaunchCpus: Long
	get() = getOrDefault(MicromonArgs.slurmLaunchCpus) as Long

val ArgValues.slurmLaunchMemory: Long
	get() = getOrDefault(MicromonArgs.slurmLaunchMemory) as Long

val ArgValues.slurmLaunchWalltime: String
	get() = getOrDefault(MicromonArgs.slurmLaunchWalltime) as String

val ArgValues.slurmLaunchGres: String?
	get() = get(MicromonArgs.slurmLaunchGres) as String?


val Args.micromonBlock: Arg
	get() = argOrThrow("micromon", "block")
var ArgValues.micromonBlock: String?
	get() = get(args.micromonBlock) as String?
	set(value) { set(args.micromonBlock, value) }
