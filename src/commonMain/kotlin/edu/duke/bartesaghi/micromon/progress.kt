package edu.duke.bartesaghi.micromon


/**
 * Represents progress information written by the `tqdm` library used by pyp
 */
data class TQDMProgressInfo(
	val value: Int,
	val max: Int,
	val timeElapsed: String?,
	val timeRemaining: String?,
	val rate: Double?,
	val unit: String
) {
	companion object {

		@Suppress("RegExpRedundantEscape")
		// ASCII `#` / digit fills, or tqdm's unicode block glyphs. Width is not fixed: IsoNet and
		// others are not always the 10-column bar the first pyp samples used. A postfix after `]`
		// (`Loss: …`, `Learning rate: …`) is still a bar.
		// WARNING: Even though IntelliJ says the `\\]` is a redundant escape, it's actually necessary in Kotlin/JS land.
		//          Don't trust the IDE, it LIES!! =P
		private val isRegex = Regex(
			"^\\r?.*( \\||: |:)?[0-9 ]{1,3}%\\|[# 0-9\u2588\u2589\u258A\u258B\u258C\u258D\u258E\u258F]{1,}\\| \\d+/\\d+ \\[.*\\].*$"
		)
		private val rateRegex = Regex("([0-9.? ]+)([a-zA-Z/]+)")

		fun isProgress(line: String): Boolean =
			isRegex.matches(line)

		fun from(line: String): TQDMProgressInfo? {

			// The regex is the gate. Splitting on `|` and `,` also "parses" an ordinary record whose
			// message starts with a thousands-separated count. pyp's `2,322 functions(s) finished`
			// becomes 2/322, and the log then draws that as a second, empty bar after the real one.
			if (!isProgress(line)) {
				return null
			}

			// messages look like, eg:
			// (unknown file):0 |  0%|          | 0/100 [00:00<?, ?it/s]
			// (unknown file):0 | 10%|#         | 10/100 [00:00<00:04, 19.96it/s]
			// (unknown file):0 | 20%|##        | 20/100 [00:01<00:04, 18.37it/s]
			// (unknown file):0 | 30%|###       | 30/100 [00:01<00:03, 18.78it/s]
			// (unknown file):0 | 40%|####      | 40/100 [00:02<00:03, 18.83it/s]
			// (unknown file):0 | 50%|#####     | 50/100 [00:02<00:02, 18.81it/s]
			// (unknown file):0 | 60%|######    | 60/100 [00:03<00:02, 18.90it/s]
			// (unknown file):0 | 70%|#######   | 70/100 [00:03<00:01, 19.06it/s]
			// (unknown file):0 | 80%|########  | 80/100 [00:04<00:01, 19.22it/s]
			// (unknown file):0 | 90%|######### | 90/100 [00:04<00:00, 19.21it/s]
			// (unknown file):0 |100%|##########| 100/100 [00:05<00:00, 19.16it/s]
			// (unknown file):0 |100%|##########| 100/100 [00:05<00:00, 18.98it/s]
			// or even, eg:
			//   0%|          | 0/1 [00:00<?, ?it/s]
			// or even, eg:
			// `Progress:  10%|#         | 10/100 [00:00<00:04, 19.96it/s]`
			// `Progress:  98%|#####8    | 88/100 [00:00<00:04, 19.96it/s]`
			// or even, eg:
			// `\rProgress:  98%|#####8    | 88/100 [00:00<00:04, 19.96it/s]`
			// or even, eg:
			// `2025-01-16 15:05:26.9869 -05:00  INFO MockPyp: 83%|########3 | 83/100 [00:00<00:05, 5.6it/s]`
			// or IsoNet2 training, unicode fill and a postfix after the bracket:
			// `Epoch 20:   2%|▏         | 6/374 [00:01<01:53,  3.25 batch/s, Loss: 1.61203, Learning rate: 3.0000e-04]`

			val parts = line
				.dropWhile { it == '\r' }
				.split("|")
				.lastOrNull()
				?.split(" ", "/", "[", "<", ",", "]")
				?.filter { it.isNotBlank() }
				?: return null

			// the rate and the units can't be split by a delimiter, so use a regex
			val ratePart = parts.getOrNull(4)
			val matcher = ratePart?.let { rateRegex.matchEntire(it) }
			val rate: Double?
			val unit: String
			if (matcher != null) {
				rate = matcher.groups[1]?.value?.toDoubleOrNull()
				unit = "${matcher.groups[2]?.value ?: "?"}/${parts.getOrNull(5) ?: "?"}"
			} else {
				// `3.25 batch/s` already split on the space, unlike the glued `19.96it/s`
				rate = ratePart?.toDoubleOrNull()
				unit = parts.getOrNull(5) ?: "?/?"
			}

			return TQDMProgressInfo(
				value = parts.getOrNull(0)?.toIntOrNull() ?: return null,
				max = parts.getOrNull(1)?.toIntOrNull() ?: return null,
				timeElapsed = parts.getOrNull(2)
					.takeIf { it != "?" },
				timeRemaining = parts.getOrNull(3)
					.takeIf { it != "?" },
				rate = rate,
				unit = unit
			)
		}
	}

	fun matches(next: TQDMProgressInfo): Boolean =
		this.max == next.max
			&& this.value <= next.value

	fun toNative(): NativeProgressInfo =
		NativeProgressInfo(
			value = value,
			max = max,
			timeElapsed = timeElapsed,
			timeRemaining = timeRemaining,
			rate = rate,
			unit = unit,
			family = NativeProgressInfo.Family.Tqdm
		)
}


/**
 * Relion's mouse-to-the-cheese progress bar, printed by `progress_bar()` in every Relion binary.
 *
 * Examples:
 * ```
 * 000/??? sec ~~(,_,">                                                          [oo]
 *   49/  56 sec ....................................................~~(,_,">    [oo]
 *   56/  56 sec ............................................................~~(,_,"> yum!
 *  3.05/3.02 min ............................................................~~(,_,"> yum!
 *  0.04/1.19 hrs ..~~(,_,">
 * ```
 */
data class RelionProgressInfo(
	val value: Int,
	val max: Int,
	val timeLabel: String,
	val done: Boolean
) {
	companion object {

		const val BAR_WIDTH = 60

		/** Relion prints this ASCII mouse walking toward the cheese. */
		const val MOUSE = """~~(,_,">"""

		private val timeRegex = Regex("\\d+\\.?\\d*\\s*/\\s*(?:\\?+|\\d+\\.?\\d*)\\s+(?:sec|min|hrs)")

		fun isProgress(line: String): Boolean =
			line.contains(MOUSE) && timeRegex.containsMatchIn(line)

		fun from(line: String): RelionProgressInfo? {
			val segment = line
				.split('\r', '\n')
				.lastOrNull { it.contains(MOUSE) && timeRegex.containsMatchIn(it) }
				?: line.takeIf { it.contains(MOUSE) }
				?: return null

			val mouseAt = segment.lastIndexOf(MOUSE)
			if (mouseAt < 0) {
				return null
			}

			val before = segment.substring(0, mouseAt)
			val after = segment.substring(mouseAt + MOUSE.length)
			val timeMatch = timeRegex.findAll(before).lastOrNull()
				?: return null

			val dots = before
				.substring(timeMatch.range.last + 1)
				.trimStart()
				.takeWhile { it == '.' }

			return RelionProgressInfo(
				value = if (after.contains("yum!")) BAR_WIDTH else dots.length.coerceIn(0, BAR_WIDTH),
				max = BAR_WIDTH,
				timeLabel = timeMatch.value.trim(),
				done = after.contains("yum!")
			)
		}
	}

	fun matches(next: RelionProgressInfo): Boolean =
		this.max == next.max
			&& this.value <= next.value

	fun toNative(): NativeProgressInfo =
		NativeProgressInfo(
			value = value,
			max = max,
			timeElapsed = timeLabel,
			timeRemaining = null,
			rate = null,
			unit = "",
			family = NativeProgressInfo.Family.Relion
		)
}


/**
 * Progress parsed from a log line, ready for the native log progress bar.
 */
data class NativeProgressInfo(
	val value: Int,
	val max: Int,
	val timeElapsed: String?,
	val timeRemaining: String?,
	val rate: Double?,
	val unit: String,
	val family: Family
) {
	enum class Family { Tqdm, Relion }

	companion object {

		fun isProgress(line: String): Boolean =
			RelionProgressInfo.isProgress(line) || TQDMProgressInfo.isProgress(line)

		fun from(line: String): NativeProgressInfo? =
			RelionProgressInfo.from(line)?.toNative()
				?: TQDMProgressInfo.from(line)?.toNative()
	}

	fun matches(next: NativeProgressInfo): Boolean =
		family == next.family
			&& max == next.max
			&& value <= next.value
}


fun <T> Sequence<T>.collapseProgress(
	transformer: ((T) -> T)? = null,
	liner: (T) -> String
): Sequence<T> = object : Sequence<T> {

	val input = this@collapseProgress.iterator()
		.peeking()
	val buf = ArrayDeque<T>()

	override fun iterator(): Iterator<T> = object : Iterator<T> {

		override fun hasNext(): Boolean =
			buf.isNotEmpty() || input.hasNext()

		override fun next(): T {

			// consume any buffered lines, if available
			buf.removeFirstOrNull()
				?.let { return it }

			var progress: T? = null
			var blank: T? = null

			while (true) {

				// get the next line, if any
				val line = input
					.takeIf { input.hasNext() }
					?.next()
					?: break

				val linestr = liner(line)
				if (NativeProgressInfo.isProgress(linestr)) {
					// this line is progress info: aggregate it with later lines if possible
					progress =
						if (transformer != null) {
							transformer(line)
						} else {
							line
						}
					blank = null
				} else if (progress != null) {
					// had progress lines before, but this line isn't progress info:
					if (linestr.isBlank() && blank == null) {
						// blank lines are sometimes between the progress messages
						// ignore up to one of them and skip to the next non-blank line
						blank = line
						continue
					} else {
						// buffer this line (and the blank, if there) for the next time and return last progress line as the aggregate
						blank?.let { buf.add(it) }
						buf.add(line)
						return progress
					}
				} else {
					// no progress, all line
					if (linestr.isBlank()) {
						// except sometimes we get blank lines *before* the first progress message,
						// so we need to look ahead to filter those out too
						val peekLine = input
							.takeIf { it.hasNext() }
							?.peek()
						if (peekLine != null && NativeProgressInfo.isProgress(liner(peekLine))) {
							blank = peekLine
							continue
						}
					}
					return line
				}
			}

			return progress
				?: throw NoSuchElementException()
		}
	}
}


fun String.collapseProgress(): String =
	lineSequence()
		.collapseProgress { it }
		.joinToString("\n")


/**
 * remove the preceeding carriage returns from progress messages
 * apparently pyp's logging library likes to put them there
 */
fun <T> carriageReturnTrimmer(liner: (T) -> String, factory: (T, String) -> T): (T) -> T =
	{ item ->
		val line = liner(item).trim('\r')
		factory(item, line)
	}
