package edu.duke.bartesaghi.micromon.transfers

import edu.duke.bartesaghi.micromon.services.ProjectTransferMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json


/**
 * `manifest.json` at the root of a bundle directory (and the first member of a `.tar`).
 * Format version 1. Older readers should refuse a higher version.
 */
@Serializable
data class BundleManifest(
	val format: Int = FORMAT,
	val created: Long,
	/** Folder name inside the bundle directory and at the root of the `.tar`. */
	val bundleRoot: String,
	val sourceInstance: String,
	val mode: String,
	val includeLogs: Boolean,
	val project: BundleProject,
	val blocks: List<BundleBlock>,
	val externalRefs: List<String> = emptyList(),
	val warnings: List<String> = emptyList(),
	/** Raw job documents (`Document.toJson()`), so an import can create blocks before the archive is unpacked. */
	val jobDocuments: List<String> = emptyList()
) {

	fun toJson(): String = json.encodeToString(this)

	companion object {
		const val FORMAT = 1
		const val FILE = "manifest.json"

		private val json = Json {
			encodeDefaults = true
			ignoreUnknownKeys = true
			prettyPrint = true
		}

		fun fromJson(text: String): BundleManifest = json.decodeFromString(text)

		fun mode(mode: ProjectTransferMode): String =
			when (mode) {
				ProjectTransferMode.Full -> "full"
				ProjectTransferMode.Light -> "light"
			}
	}
}


@Serializable
data class BundleProject(
	val name: String,
	val projectId: String,
	val userId: String,
	val dir: String
)


@Serializable
data class BundleBlock(
	val jobId: String,
	val configId: String,
	val jobNumber: Int?,
	val name: String,
	val dirName: String,
	val sourceDir: String,
	val inputs: List<BundleInput> = emptyList()
)


@Serializable
data class BundleInput(
	val id: String,
	val jobId: String,
	val dataId: String
)


/** Rules passed to `nextpyp_bundle.py` when the export mode is metadata and previews. */
@Serializable
data class LightRules(
	val skipDirNames: List<String> = listOf("mrc", "swarm"),
	val skipRelPrefixes: List<String> = listOf("frealign/scratch"),
	val skipSuffixes: List<String> = listOf(".mrc", ".rec", ".ali", ".st", ".tif", ".eer", ".mrcs", ".par"),
	val includeDirNames: List<String> = listOf("www", "webp", "pkl", "log", "notes-images"),
	val includeSuffixes: List<String> = listOf(".toml", ".micrographs", ".films", ".md", ".pdf", ".webp"),
	val includeNames: List<String> = listOf(
		"notes.md", "notes.updated", "notes.pdf", ".pyp_config.toml", "pyp_params.toml"
	),
	/** Kept whatever their size: STA classification's _averages.bin is the class membership state
	 * that Class Selection reads next to _classes.txt, and is often larger than [maxFileBytes]. */
	val includeNameSuffixes: List<String> = listOf("_averages.bin"),
	val maxFileBytes: Long = 64L * 1024L * 1024L
)


@Serializable
data class BundlePlan(
	val mode: String,
	val jobs: List<BundlePlanJob>,
	val pathRewrites: List<PathRewrite> = emptyList(),
	val renames: List<PathRewrite> = emptyList(),
	val light: LightRules? = null,
	val bundleDir: String? = null,
	val tarPath: String? = null,
	val tarRoot: String? = null,
	val removeAfterTar: String? = null,
	val extractTar: String? = null,
	val extractDir: String? = null
) {
	fun toJson(): String = planJson.encodeToString(this)

	companion object {
		private val planJson = Json {
			encodeDefaults = true
			prettyPrint = true
		}
	}
}


@Serializable
data class BundlePlanJob(
	val src: String,
	val dst: String,
	val oldDirName: String,
	val newDirName: String
)


@Serializable
data class PathRewrite(
	val old: String,
	val new: String
)
