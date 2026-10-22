package edu.duke.bartesaghi.micromon.cluster

import java.nio.file.Path


/**
 * How many lines of an array element's combined output to send when its per-series log file is missing.
 *
 * One series is about this long. The combined output of a bundle is several times that, which is what
 * overwhelms the log pane, so the fallback stays at one series' worth.
 */
const val seriesLogTailLines = 4_000


/**
 * File name of the per-series log pyp writes under the project's `log/` directory.
 *
 * [name] is a micrograph or tilt-series name, one path segment. Anything with a separator is rejected
 * so a caller cannot turn this into a path.
 */
fun seriesLogFileName(name: String): String? {
	if (name.isEmpty() || name == "." || name == "..") {
		return null
	}
	if (name.any { it == '/' || it == '\\' || it == '\u0000' }) {
		return null
	}
	return "$name.log"
}


/**
 * The per-series log for a cluster job: `log/{fileName}` under the project.
 *
 * A split job is launched with its directory set to `project/swarm`, and the swarm line writes
 * `../log/{name}.log`. Nothing is stored in `swarm/log`. A job whose directory is already the
 * project writes `log/{name}.log` beside that directory.
 */
fun seriesLogPath(jobDir: Path, fileName: String): Path {
	val projectDir = if (jobDir.fileName?.toString() == "swarm") {
		jobDir.parent ?: jobDir
	} else {
		jobDir
	}
	return projectDir.resolve("log").resolve(fileName)
}


/** The last [maxLines] lines of this text, including a trailing newline when the text had one. */
fun String.takeTailLines(maxLines: Int): String {
	if (maxLines <= 0 || isEmpty()) {
		return ""
	}
	var newlines = 0
	var i = lastIndex
	if (this[i] == '\n') {
		i--
	}
	while (i >= 0) {
		if (this[i] == '\n') {
			newlines++
			if (newlines == maxLines) {
				return substring(i + 1)
			}
		}
		i--
	}
	return this
}
