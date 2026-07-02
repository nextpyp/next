package edu.duke.bartesaghi.micromon.files

import edu.duke.bartesaghi.micromon.appendString
import edu.duke.bartesaghi.micromon.createDirsIfNeeded
import edu.duke.bartesaghi.micromon.writeString
import java.nio.file.Path
import kotlin.io.path.exists


class Speeds(val gbps: List<Double>) {

	companion object {

		fun append(path: Path, gbps: Double) {
			if (!gbps.isFinite() || gbps <= 0.0) {
				return
			}
			val line = when {
				gbps == Double.POSITIVE_INFINITY -> "inf"
				gbps == Double.NEGATIVE_INFINITY -> "-inf"
				else -> gbps.toString()
			}
			if (path.exists()) {
				path.appendString("$line\n")
			} else {
				path.parent.createDirsIfNeeded()
				path.writeString("$line\n")
			}
		}

		fun from(text: String): Speeds {

			val numbers = try {
				text
					.split("\n")
					.filter { it.isNotBlank() }
					.map {
						when (it) {
							"inf" -> Double.POSITIVE_INFINITY
							"-inf" -> Double.NEGATIVE_INFINITY
							else -> it.toDouble()
						}
					}
			} catch (t: Throwable) {
				throw RuntimeException("can't parse speed file:\n$text", t)
			}

			return Speeds(numbers)
		}
	}
}
