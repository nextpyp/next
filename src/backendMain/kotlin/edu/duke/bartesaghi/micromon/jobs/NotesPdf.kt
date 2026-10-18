package edu.duke.bartesaghi.micromon.jobs

import com.openhtmltopdf.pdfboxout.PdfRendererBuilder
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Entities
import java.io.ByteArrayOutputStream
import java.util.Base64


/**
 * Renders editor HTML to a PDF. Image sources that point at this block's `notes-images`
 * folder are inlined; everything else is dropped so the renderer never fetches a URL.
 */
object NotesPdf {

	/** Identity and status printed above the notes. */
	data class Header(
		val projectName: String,
		val blockName: String,
		val stats: String?,
		val metadata: List<String>,
	)

	private val imgSrc = Regex("""(<img\b[^>]*\bsrc\s*=\s*")([^"]*)(")""", RegexOption.IGNORE_CASE)
	private val imageNameInSrc = Regex("""notes-images/([A-Za-z0-9][A-Za-z0-9._-]{0,80})""")
	private val logoPng: ByteArray? by lazy {
		NotesPdf::class.java.getResourceAsStream("/nextpyp-logo.png")?.use { it.readBytes() }
	}

	fun render(html: String, header: Header? = null, imageBytes: (String) -> ByteArray?): ByteArray {
		val withImages = imgSrc.replace(html) { match ->
			val src = match.groupValues[2]
			val name = imageNameInSrc.find(src)?.groupValues?.get(1)
			val bytes = name?.let(imageBytes)
			if (name == null || bytes == null) {
				""
			} else {
				val mime = BlockNotes.imageContentType(name) ?: return@replace ""
				if (mime == "image/webp" || mime == "image/gif") {
					""
				} else {
					val data = Base64.getEncoder().encodeToString(bytes)
					match.groupValues[1] + "data:$mime;base64,$data" + match.groupValues[3]
				}
			}
		}
		val document = Jsoup.parse("""
			<html>
			<head>
			<meta charset="utf-8"/>
			<style>
			@page {
				margin: 36pt 40pt 36pt 40pt;
				@bottom-center {
					content: counter(page) " / " counter(pages);
					font-family: Helvetica, sans-serif;
					font-size: 8pt;
					color: #5c6778;
				}
			}
			body { font-family: Helvetica, sans-serif; font-size: 12pt; line-height: 1.45; color: #1c2430; }
			h1 { font-size: 20pt; margin: 0 0 10pt; }
			h2 { font-size: 16pt; margin: 14pt 0 6pt; }
			h3 { font-size: 13pt; margin: 12pt 0 4pt; }
			p { margin: 0 0 8pt; }
			ul, ol { margin: 0 0 8pt 18pt; }
			pre, code { font-family: Courier, monospace; }
			pre { background: #f4f6f8; padding: 8pt; white-space: pre-wrap; }
			table { border-collapse: collapse; width: 100%; margin: 0 0 10pt; }
			th, td { border: 1px solid #cfd4de; padding: 4pt 6pt; text-align: left; vertical-align: top; }
			th { background: #f4f6f8; }
			aside { border-left: 3px solid #007bff; background: #f4f7fb; padding: 6pt 8pt; margin: 0 0 10pt; }
			img { max-width: 100%; }
			mark { background: #fff3bf; }
			p[data-spacing="tight"], h1[data-spacing="tight"], h2[data-spacing="tight"], h3[data-spacing="tight"] { margin-top: 2pt; margin-bottom: 2pt; line-height: 1.25; }
			p[data-spacing="relaxed"], h1[data-spacing="relaxed"], h2[data-spacing="relaxed"], h3[data-spacing="relaxed"] { margin-top: 12pt; margin-bottom: 12pt; line-height: 1.8; }
			.notes-header { width: 100%; border-bottom: 1px solid #cfd4de; margin: 0 0 8pt; padding: 0 0 4pt; page-break-inside: avoid; }
			.notes-header td { border: none; background: transparent; padding: 0 0 0 8pt; vertical-align: middle; }
			.notes-header td.logo { width: 78pt; padding: 0; }
			.notes-header img { width: 72pt; height: auto; }
			.notes-name { font-size: 11pt; font-weight: bold; margin: 0 0 1pt; }
			.notes-value { font-size: 8pt; color: #1c2430; margin: 0; line-height: 1.3; }
			</style>
			</head>
			<body>${headerHtml(header)}<div class="notes-body">$withImages</div></body>
			</html>
		""".trimIndent())
		document.outputSettings()
			.syntax(Document.OutputSettings.Syntax.xml)
			.escapeMode(Entities.EscapeMode.xhtml)
		document.select("script, iframe, object, embed").remove()
		val xhtml = document.html()
		val out = ByteArrayOutputStream()
		PdfRendererBuilder()
			.useFastMode()
			.withHtmlContent(xhtml, null)
			.toStream(out)
			.run()
		return out.toByteArray()
	}

	private fun headerHtml(header: Header?): String {
		if (header == null) {
			return ""
		}
		val logo = logoPng?.let { bytes ->
			val data = Base64.getEncoder().encodeToString(bytes)
			"""<td class="logo"><img src="data:image/png;base64,$data" width="72" alt="nextPYP"/></td>"""
		}.orEmpty()
		val title = listOf(header.projectName, header.blockName)
			.filter { it.isNotBlank() }
			.joinToString(" · ")
		val lines = listOfNotNull(
			header.stats?.takeIf { it.isNotBlank() },
			header.metadata.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString(" · "),
		).joinToString("") { """<div class="notes-value">${esc(it)}</div>""" }
		return """
			<table class="notes-header">
			<tr>
			$logo
			<td>
			<div class="notes-name">${esc(title)}</div>
			$lines
			</td>
			</tr>
			</table>
		""".trimIndent()
	}

	private fun esc(text: String): String =
		text.replace("&", "&amp;")
			.replace("<", "&lt;")
			.replace(">", "&gt;")
			.replace("\"", "&quot;")
}
