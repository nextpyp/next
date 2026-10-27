package edu.duke.bartesaghi.micromon.transfers

import org.bson.Document


/**
 * Rewrites job ids, directory names, and absolute paths inside Mongo documents
 * and TOML text. Used by import and by an in-instance clone.
 *
 * Path prefixes are replaced before job ids, longest first, so a project path
 * rewrite cannot swallow a more specific job directory that still has to move.
 */
object Remap {

	data class Context(
		/** old job id -> new job id */
		val jobIds: Map<String, String>,
		/** old absolute path prefix -> new absolute path prefix */
		val pathRewrites: List<Pair<String, String>> = emptyList(),
		/** old job directory name -> new job directory name */
		val dirRenames: List<Pair<String, String>> = emptyList()
	) {
		val newJobIds: Set<String> = jobIds.values.toSet()

		private val paths = pathRewrites
			.filter { it.first.isNotEmpty() && it.first != it.second }
			.sortedByDescending { it.first.length }

		private val dirs = dirRenames
			.filter { it.first.isNotEmpty() && it.first != it.second }
			.sortedByDescending { it.first.length }

		private val ids = jobIds.entries
			.filter { it.key.isNotEmpty() && it.key != it.value }
			.sortedByDescending { it.key.length }

		fun rewriteText(text: String): String {
			var out = text
			for ((old, new) in paths) {
				if (old in out) {
					out = out.replace(old, new)
				}
			}
			for ((old, new) in dirs) {
				if (old in out) {
					out = out.replace(old, new)
				}
			}
			for ((old, new) in ids) {
				if (old in out) {
					out = out.replace(old, new)
				}
			}
			return out
		}
	}


	fun rewriteDocument(doc: Document, ctx: Context): Document {
		val out = Document()
		for ((key, value) in doc) {
			out[rewriteKey(key, ctx)] = rewriteValue(value, ctx)
		}
		return out
	}

	/**
	 * Drop inputs whose upstream block is not part of the transfer.
	 * [attach] fills a matching socket (or the only socket) with a live block.
	 */
	fun clearMissingInputs(doc: Document, ctx: Context, attach: Attach?) {
		val inputs = doc.get("inputs") as? Document ?: return
		val keys = inputs.keys.toList()
		val cleared = ArrayList<String>()
		for (key in keys) {
			val input = inputs.get(key) as? Document ?: continue
			val jobId = input.getString("jobId") ?: continue
			// Keep a socket when its block was remapped (value already the new id,
			// or still the old id if this runs before the text rewrite).
			val kept = jobId in ctx.newJobIds || ctx.jobIds.containsKey(jobId)
			if (!kept) {
				inputs[key] = null
				cleared.add(key)
			}
		}
		if (attach == null || cleared.isEmpty()) {
			return
		}
		val slot = when {
			attach.inputId != null && attach.inputId in cleared -> attach.inputId
			cleared.size == 1 -> cleared[0]
			attach.dataId in cleared -> attach.dataId
			else -> null
		} ?: return
		inputs[slot] = Document().apply {
			this["jobId"] = attach.jobId
			this["dataId"] = attach.dataId
		}
	}

	data class Attach(
		val inputId: String?,
		val jobId: String,
		val dataId: String
	)

	private fun rewriteKey(key: String, ctx: Context): String =
		ctx.jobIds[key] ?: key

	private fun rewriteValue(value: Any?, ctx: Context): Any? =
		when (value) {
			is String -> ctx.rewriteText(value)
			is Document -> rewriteDocument(value, ctx)
			is List<*> -> value.map { rewriteValue(it, ctx) }
			else -> value
		}
}
