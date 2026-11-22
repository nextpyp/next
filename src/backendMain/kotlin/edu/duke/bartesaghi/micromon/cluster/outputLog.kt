package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.linux.userprocessor.readerAs
import edu.duke.bartesaghi.micromon.use
import java.io.ByteArrayOutputStream
import java.nio.file.Path


/**
 * How much of a cluster job's output is kept in the database and shown on the website.
 *
 * Any program a job runs can be verbose, and the whole output used to be loaded into one string, stored
 * in Mongo and sent to the browser. Past this, only the start and the end are kept, which is where a
 * job says what it is doing and how it ended.
 */
object OutputLimits {
	const val headBytes = 256 * 1024
	const val tailBytes = 1792 * 1024

	/** Error lines from the omitted middle kept with the output, so failures there are still detected. */
	const val maxMiddleErrorLines = 200

	/** Longer lines are not checked for errors, nor kept in memory while reading. */
	const val maxScannedLineBytes = 64 * 1024
}


/**
 * Collects the start and the end of a stream of bytes, without holding the rest of it.
 *
 * Lines between the two that look like pyp errors (see [containsLogError]) are kept as well.
 */
class HeadTailCollector(
	private val headBytes: Int = OutputLimits.headBytes,
	private val tailBytes: Int = OutputLimits.tailBytes,
	private val maxMiddleErrorLines: Int = OutputLimits.maxMiddleErrorLines,
	private val maxScannedLineBytes: Int = OutputLimits.maxScannedLineBytes
) {

	private val head = ByteArrayOutputStream()
	private val tail = ByteArray(tailBytes)
	private var tailPos = 0
	private var tailFilled = 0

	var totalBytes = 0L
		private set

	/** The line being read past the head, for the error check. */
	private val line = ByteArrayOutputStream()
	private var lineStart = 0L
	private var lineTooLong = false

	private data class ErrorLine(val offset: Long, val text: String)
	private val errorLines = ArrayList<ErrorLine>()
	private var errorLinesDropped = 0

	val truncated: Boolean get() =
		totalBytes > headBytes + tailBytes

	fun add(chunk: ByteArray, size: Int = chunk.size) {
		var i = 0

		// fill the head first
		if (head.size() < headBytes) {
			val n = minOf(size, headBytes - head.size())
			head.write(chunk, 0, n)
			totalBytes += n
			i = n
			lineStart = totalBytes
		}

		while (i < size) {
			val b = chunk[i]

			tail[tailPos] = b
			tailPos = (tailPos + 1) % tailBytes
			if (tailFilled < tailBytes) {
				tailFilled += 1
			}

			if (b == '\n'.code.toByte()) {
				endLine()
				lineStart = totalBytes + 1
			} else if (!lineTooLong) {
				if (line.size() < maxScannedLineBytes) {
					line.write(b.toInt())
				} else {
					lineTooLong = true
					line.reset()
				}
			}

			totalBytes += 1
			i += 1
		}
	}

	private fun endLine() {
		if (!lineTooLong && line.size() > 0) {
			val text = line.toString(Charsets.UTF_8)
			if (text.containsLogError()) {
				if (errorLines.size < maxMiddleErrorLines) {
					errorLines.add(ErrorLine(lineStart, text))
				} else {
					errorLinesDropped += 1
				}
			}
		}
		line.reset()
		lineTooLong = false
	}

	private fun tailBytes(): ByteArray {
		val out = ByteArray(tailFilled)
		val start = (tailPos - tailFilled + tailBytes) % tailBytes
		for (j in 0 until tailFilled) {
			out[j] = tail[(start + j) % tailBytes]
		}
		return out
	}

	/**
	 * The collected text. When the middle was left out, a note in its place says how much, and [fullPath]
	 * says where the complete output can be found.
	 */
	fun text(fullPath: Path?): String {

		if (!truncated) {
			return (head.toByteArray() + tailBytes()).toString(Charsets.UTF_8)
		}

		// cut at line ends, so neither side starts or ends with half a line or half a character
		val headText = head.toString(Charsets.UTF_8).let { s ->
			s.lastIndexOf('\n').takeIf { it >= 0 }?.let { s.substring(0, it + 1) } ?: s
		}
		val tailText = tailBytes().toString(Charsets.UTF_8).let { s ->
			s.indexOf('\n').takeIf { it >= 0 }?.let { s.substring(it + 1) } ?: s
		}

		// errors already in the tail are not repeated
		val tailStart = totalBytes - tailFilled
		val middleErrors = errorLines.filter { it.offset < tailStart }

		val omittedMiB = (totalBytes - headText.length - tailText.length).coerceAtLeast(0) / (1024.0*1024.0)
		return buildString {
			append(headText)
			append("\n[... ")
			append("%.1f MiB of output left out here".format(omittedMiB))
			if (fullPath != null) {
				append(". The complete output is kept in $fullPath until this job is deleted")
			}
			append(" ...]\n")
			if (middleErrors.isNotEmpty()) {
				append("[Errors from the part left out:]\n")
				for (e in middleErrors) {
					append(e.text)
					append('\n')
				}
				if (errorLinesDropped > 0) {
					append("[... and $errorLinesDropped more error lines ...]\n")
				}
			}
			append("\n")
			append(tailText)
		}
	}
}


/**
 * Reads a cluster output file as its start and end, see [OutputLimits].
 *
 * Streams the file, so a log of many gigabytes does not have to fit in memory.
 */
suspend fun Path.readOutputAs(username: String?): HeadTailCollector {
	val collector = HeadTailCollector()
	readerAs(username).use { reader ->
		while (true) {
			val chunk = reader.read() ?: break
			collector.add(chunk)
		}
	}
	return collector
}
