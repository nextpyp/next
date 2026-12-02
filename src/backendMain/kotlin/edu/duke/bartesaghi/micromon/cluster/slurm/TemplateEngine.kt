package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.linux.Posix
import edu.duke.bartesaghi.micromon.services.TemplateData
import edu.duke.bartesaghi.micromon.services.ClusterTemplateEdit
import io.pebbletemplates.pebble.PebbleEngine
import io.pebbletemplates.pebble.error.PebbleException
import io.pebbletemplates.pebble.extension.AbstractExtension
import io.pebbletemplates.pebble.extension.Filter
import io.pebbletemplates.pebble.extension.core.DefaultFilter
import io.pebbletemplates.pebble.loader.Loader
import io.pebbletemplates.pebble.template.EvaluationContext
import io.pebbletemplates.pebble.template.PebbleTemplate
import org.tomlj.Toml
import java.io.Reader
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.div
import kotlin.io.path.isDirectory
import kotlin.io.path.relativeTo


/**
 * A templating engine for SLURM sbatch scripts, powered by Pebble:
 * https://pebbletemplates.io/
 */
class TemplateEngine(val config: Config.Slurm) {

	companion object {

		fun findTemplates(config: Config.Slurm): List<Template> {
			return Files.walk(config.templatesDir).use { paths ->
				paths
					.filter { !it.isDirectory() }
					.map { it.relativeTo(config.templatesDir) }
					.toList()
					.mapNotNull { Template.Key(config, it).toTemplate() }
			}
		}
	}


	// configure pebble
	private val pebble = PebbleEngine.Builder()
		// set an explicit loader, so we can tightly control where templates can come from (and not come from)
		.loader(object : Loader<Template.Key> {

			// ignore these
			override fun setCharset(charset: String?) {}
			override fun setPrefix(prefix: String?) {}
			override fun setSuffix(suffix: String?) {}

			override fun resolveRelativePath(relativePath: String?, anchorPath: String?) =
				// don't try to resolve relative paths
				relativePath

			override fun resourceExists(templateName: String?): Boolean {
				templateName ?: return false
				return Template.Key(config, templateName)
					.exists()
			}

			override fun createCacheKey(templateName: String?): Template.Key? {
				templateName ?: return null
				return Template.Key(config, templateName)
			}

			override fun getReader(cacheKey: Template.Key?): Reader? {
				val template = cacheKey?.toTemplate()
					?: return null
				val (_, content) = template.parse()
				return content.reader()
			}
		})
		// fail early and fast if we try to print a variable in a template that doesn't exist
		.strictVariables(true)
		// Pebble's built-in escaping only works for eg. HTML,JS,JSON,CSS outputs,
		// so implement our own escaping strategy here based on POSIX shell quoting
		.addEscapingStrategy("shell") { input ->
			input?.let { Posix.quote(it) }
		}
		.defaultEscapingStrategy("shell")
		.extension(object : AbstractExtension() {

			override fun getFilters(): Map<String,Filter> = mapOf(
				"exists" to ExistsFilter(),
				"gresHasName" to GresHasNameFilter()
			)
		})
		.build()

	fun template(path: String? = null): Template? =
		Template.Key(config, path).toTemplate()

	/**
	 * The template a job asks for, or a ValidationFailedException the user can act on.
	 * A block or workflow can name a template this site does not have (eg. one copied from another site),
	 * and without this check the job would fail with a bare FileNotFoundException.
	 */
	fun templateOrThrow(path: String? = null): Template {
		val key = Template.Key(config, path)
		val template = key.toTemplate()
		if (template != null && template.absPath.exists()) {
			return template
		}
		throw ClusterJob.ValidationFailedException(missingTemplateMessage(key.path.toString()))
	}

	private fun missingTemplateMessage(path: String): String {
		val available = try {
			findTemplates(config)
				.mapNotNull { t ->
					try {
						val data = t.readData()
						"${data.title} (${data.path})"
					} catch (t2: Throwable) {
						null
					}
				}
				.sorted()
		} catch (t: Throwable) {
			emptyList()
		}
		return buildString {
			append("The cluster template $path does not exist on this site. ")
			append("Choose another Cluster Template in the Resources tab (shown under Advanced options).")
			if (available.isNotEmpty()) {
				append(" Templates on this site: ${available.joinToString(", ")}.")
			}
		}
	}

	fun eval(template: Template): String {

		val writer = StringWriter()
		val context = mapOf(
			"user" to template.args.user,
			"job" to template.args.job
		)

		try {
			val compiledTemplate = pebble.getTemplate(template.relPath.toString())
			compiledTemplate.evaluate(writer, context)
		} catch (ex: PebbleException) {

			// format the pebble exceptions in a user-friendly way
			val out = StringBuilder()

			out.println("There was an error processing the SLURM template:")

			var e: PebbleException? = ex
			while (e != null) {

				// show this exception
				out.println(e.pebbleMessage ?: "(unknown reason)")
				if (e.fileName != null || e.lineNumber != null) {
					out.println("  at ${e.fileName ?: "?"}:${e.lineNumber ?: "?"}")
				}

				// recurse to nested causes if needed
				e = e.cause as? PebbleException
				if (e != null) {
					out.print("Caused by: ")
				}
			}

			throw ClusterJob.ValidationFailedException(out.toString())
		}

		return writer.toString().trim()
	}
}


class Template(val relPath: Path, val absPath: Path) {

	class Key(val config: Config.Slurm, val path: Path) {

		companion object {
			const val DEFAULT = "default.peb"
		}

		constructor(config: Config.Slurm, path: String? = null) : this(config, Paths.get(path ?: DEFAULT))

		// hashCode() and equals() implementations are required by Pebble for cache key objects
		override fun hashCode(): Int =
			path.hashCode()
		override fun equals(other: Any?): Boolean =
			other is Key
				&& this.path == other.path

		val absPath: Path? get() {

			// path must not be absolute
			if (path.isAbsolute) {
				return null
			}

			// path must not contain any parent segments: eg, ..
			if (path.any { it.toString() == ".." }) {
				return null
			}

			return config.templatesDir / path
		}

		fun exists(): Boolean =
			absPath?.exists()
				?: false

		fun toTemplate(): Template? =
			absPath?.let { Template(this.path, it) }

		fun toTemplateOrThrow(): Template =
			toTemplate()
				?: throw MissingTemplateException(this)
	}


	class TemplateArgs {
		val user = HashMap<String,Any>()
		val job = HashMap<String,Any>()
	}
	val args = TemplateArgs()


	/**
	 * Split the template file into a preceeding "front matter" section (which is a TOML doc, delimited by boundary lines)
	 * and a proceeding "template" section (which is the pebble doc)
	 */
	fun parse(): Pair<String,String> {

		val frontMatterLines = ArrayList<String>()
		val templateLines = ArrayList<String>()

		val modeStart = 0
		val modeFrontMatter = 1
		val modeTemplate = 2
		val boundaryLine = "#---"
		var mode = modeStart

		absPath
			.readString()
			.lineSequence()
			.forEach { line ->

				when (mode) {

					modeStart -> {

						// skip lines until the first boundary
						if (line == boundaryLine) {
							mode = modeFrontMatter
						}

						// but preserve line numbers so syntax errors still make sense
						frontMatterLines.add("")
						templateLines.add("")
					}

					modeFrontMatter -> {

						// collect lines until the next boundary
						if (line == boundaryLine) {
							mode = modeTemplate
						} else {
							frontMatterLines.add(line)
						}

						// but preserve line numbers so syntax errors still make sense
						templateLines.add("")
					}

					modeTemplate -> {
						// collect all the rest of the lines
						templateLines.add(line)
					}
				}
			}

		fun List<String>.toDoc(): String =
			joinToString("\n")

		return frontMatterLines.toDoc() to templateLines.toDoc()
	}

	fun readData(): TemplateData {

		// parse the TOML from the template front matter
		val (toml, _) = parse()
		val doc = Toml.parse(toml)
		if (doc.hasErrors()) {
			throw TomlParseException("""
				|Failed to parse cluster template font matter: $absPath:
				|${doc.errors().joinToString("\n")}
			""".trimMargin())
		}

		// read the metadata from the TOML
		return TemplateData(
			path = relPath.toString(),
			title = doc.getStringOrThrow("title"),
			description = doc.getString("description")
		)
	}

	/**
	 * Read the template for admin editing (front matter fields + body without line-number padding).
	 */
	fun readEdit(): ClusterTemplateEdit {

		val boundary = "#---"
		val lines = absPath.readString().lineSequence().toList()

		var i = 0
		while (i < lines.size && lines[i] != boundary) {
			i++
		}
		if (i >= lines.size) {
			throw TomlParseException("Cluster template missing opening front-matter boundary: $absPath")
		}
		i++ // past first boundary

		val frontMatterLines = ArrayList<String>()
		while (i < lines.size && lines[i] != boundary) {
			frontMatterLines.add(lines[i])
			i++
		}
		if (i >= lines.size) {
			throw TomlParseException("Cluster template missing closing front-matter boundary: $absPath")
		}
		i++ // past second boundary

		val toml = frontMatterLines.joinToString("\n")
		val doc = Toml.parse(toml)
		if (doc.hasErrors()) {
			throw TomlParseException("""
				|Failed to parse cluster template front matter: $absPath:
				|${doc.errors().joinToString("\n")}
			""".trimMargin())
		}

		return ClusterTemplateEdit(
			path = relPath.toString(),
			title = doc.getStringOrThrow("title"),
			description = doc.getString("description"),
			comment = doc.getString("comment"),
			body = lines.drop(i).joinToString("\n")
		)
	}

	fun writeEdit(edit: ClusterTemplateEdit) {

		// ensure parent directories exist (for nested relative paths)
		absPath.parent
			?.takeIf { !it.exists() }
			?.let { Files.createDirectories(it) }

		absPath.writeString(formatEdit(edit))
	}

	companion object {

		fun formatEdit(edit: ClusterTemplateEdit): String =
			buildString {
				append("#---\n")
				append("title = ").append(tomlQuoted(edit.title.trim())).append('\n')
				edit.description?.trim()?.takeIf { it.isNotEmpty() }?.let { desc ->
					append("description = ").append(tomlQuoted(desc)).append('\n')
				}
				edit.comment?.trim()?.takeIf { it.isNotEmpty() }?.let { comment ->
					append("comment = ").append(tomlQuoted(comment)).append('\n')
				}
				append("#---\n")
				val body = edit.body.trimEnd()
				if (body.isNotEmpty()) {
					append('\n')
					append(body)
					append('\n')
				}
			}

		private fun tomlQuoted(value: String): String =
			buildString {
				append('"')
				for (ch in value) {
					when (ch) {
						'\\' -> append("\\\\")
						'"' -> append("\\\"")
						'\n' -> append("\\n")
						'\r' -> append("\\r")
						'\t' -> append("\\t")
						else -> append(ch)
					}
				}
				append('"')
			}
	}
}


data class MissingTemplateException(
	val relPath: Path,
	val templatesDir: Path,
	val absPath: Path?
) : NoSuchElementException("""
	|No template file found:
	|           path:  $relPath
	|  templates dir:  $templatesDir
	|       resolved:  $absPath
""".trimIndent()) {

	constructor(key: Template.Key) : this(key.path, key.config.templatesDir, key.absPath)
}


class ExistsFilter : DefaultFilter() {
	// NOTE: extend DefaultFilter so we can use the magic it has in strict variables mode

	override fun getArgumentNames(): MutableList<String>? =
		// no arguments
		null

	override fun apply(
		input: Any?,
		args: MutableMap<String, Any>?,
		self: PebbleTemplate?,
		context: EvaluationContext?,
		lineNumber: Int
	): Boolean =
		input != null
}


class GresHasNameFilter : DefaultFilter() {

	override fun getArgumentNames(): MutableList<String> =
		mutableListOf("name")

	override fun apply(
		input: Any?,
		args: MutableMap<String, Any>?,
		self: PebbleTemplate?,
		context: EvaluationContext?,
		lineNumber: Int
	): Boolean {

		// validate the input
		@Suppress("NAME_SHADOWING")
		val input: String = (input as? String)
			?: return false

		// validate the argument
		val name: String = (args?.get("name") as? String)
			?: return false

		val gres = try {
			Gres.parseAll(input)
		} catch (t: Throwable) {
			// couldn't parse the gres string; assume the name was not mentioned
			return false
		}

		return gres.any { it.name == name }
	}
}
