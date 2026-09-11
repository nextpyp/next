package edu.duke.bartesaghi.micromon


/**
 * How prominently a log line should be called out in the UI.
 */
enum class LogSeverity {
	Normal,
	Warning,
	Error,
}


/**
 * How chatty a log record is, for showing or hiding DEBUG and TRACE lines.
 *
 * Separate from [LogSeverity], which is about problems. A DEBUG line can still be an error
 * (a failure signal), and those stay visible either way.
 */
enum class LogRecordLevel {
	Trace,
	Debug,
	Other,
}


/**
 * Strip ANSI SGR sequences, eg the colors pyp's `decorate_emit` wraps around the level token.
 *
 * Lives here rather than beside the frontend's ANSI rendering so the severity classifier and the
 * renderer cannot disagree about what counts as a control sequence.
 *
 * The escape byte is part of the match. Real pyp output is `ESC [ 3 2 m`, so a pattern of just
 * `\[\d+m` turns `[ESC[32mINFO ESC[0m]` into `[<ESC>INFO<ESC>]` and leaves the stray escapes to be
 * mistaken for content - which defeats any attempt to read the level token out of it. The escape is
 * optional and the parameters allow `;` so multi-attribute codes like `ESC[1;32m` also match.
 */
fun String.stripAnsiControls(): String =
	replace(ansiControlPattern, "")

private val ansiControlPattern = Regex("\u001b?\\[[0-9;]*m")


// Python logging levels, which is what pyp reports. Note pyp also uses -10 for progress records.
private const val warningLevel = 30
private const val errorLevel = 40
private const val infoLevel = 20
private const val debugLevel = 10
private const val traceLevel = 5

private val levelNumbersByToken = mapOf(
	"CRITICAL" to 50,
	"ERROR" to errorLevel,
	"WARNING" to warningLevel,
	"INFO" to infoLevel,
	"DEBUG" to debugLevel,
	"TRACE" to traceLevel,
)

// NOTE: the closing bracket must be escaped. Kotlin/JS compiles every Regex with the unicode flag
// (`new RegExp(pattern, toFlags(options, 'gu'))`), and in unicode mode a lone `]` is a SyntaxError,
// even though the JVM accepts it. This is a top-level val, so getting it wrong throws while the
// module is still loading and the whole frontend renders as a blank page.
private val levelToken = Regex("""\[([A-Za-z]+)\]""")


/**
 * Classify a streamed log message, which carries its level as a number already.
 */
fun logSeverityOf(level: Int): LogSeverity = when {
	level >= errorLevel -> LogSeverity.Error
	level >= warningLevel -> LogSeverity.Warning
	else -> LogSeverity.Normal
}


/**
 * Whether a streamed record is DEBUG or TRACE, from the numeric level pyp reports.
 *
 * INFO and above, and the made-up progress level, are [LogRecordLevel.Other]: they are always shown.
 * The bands match python's logging scale, which is also how a streamed number is bucketed.
 */
fun logRecordLevelOf(level: Int): LogRecordLevel = when {
	level >= infoLevel -> LogRecordLevel.Other
	level >= debugLevel -> LogRecordLevel.Debug
	level >= traceLevel -> LogRecordLevel.Trace
	else -> LogRecordLevel.Other
}


/**
 * Whether a raw log line is DEBUG or TRACE, from the `[LEVEL]` token in the text.
 *
 * Pass [levelPrefix] when the line has already been split into columns, eg [LineInfo.prefix].
 */
fun logRecordLevelOf(line: String, levelPrefix: String? = null): LogRecordLevel =
	when (logLevelToken(line, levelPrefix)) {
		"DEBUG" -> LogRecordLevel.Debug
		"TRACE" -> LogRecordLevel.Trace
		else -> LogRecordLevel.Other
	}


/**
 * Carries a record's level onto the lines below it that are part of the same record.
 *
 * A record's level is written once, on its first line, so a multi-line message - a dataframe, a
 * table, the output pyp collected from a command it ran - reaches a log file as a header followed by
 * lines that say nothing about themselves at all:
 *
 * 	2026-08-20 10:18:16 [DEBUG] pyp/refine/frealign/frealign.py:3101 | Reconstruction summary
 * 	  class  particles  score
 * 	      1      12043  0.812
 *
 * Read one at a time those lines are [LogRecordLevel.Other] and stay on screen when the record they
 * belong to is hidden, which is a section with its heading cut off rather than a section hidden.
 *
 * A line that opens a record sets the level; anything else continues the record above it, which in a
 * log file is the only thing it can be - a subprocess's output arrives as records of its own, one per
 * line, rather than as loose text. Nothing else about a continuation line is read, so a body line
 * quoting `[INFO]` stays part of whatever record it sits under.
 *
 * The streamed view needs none of this: a record arrives there as one message, newlines included, and
 * carries its level as a number beside the text.
 *
 * Stateful and order dependent: feed it every line of a log, in order, exactly once.
 */
class LogBlockRecordLevel {

	private var level = LogRecordLevel.Other

	fun of(line: String): LogRecordLevel {
		if (line.startsLogRecord()) {
			level = logRecordLevelOf(line)
		}
		return level
	}
}


private fun logLevelToken(line: String, levelPrefix: String? = null): String? =
	levelToken.find((levelPrefix ?: line).stripAnsiControls())
		?.groupValues
		?.get(1)
		?.uppercase()


/**
 * Classify a raw log line, whose level is only available as a `[LEVEL]` token in the text.
 *
 * Pass [levelPrefix] when the line has already been split into columns, eg [LineInfo.prefix];
 * the token is looked for in the whole line otherwise.
 *
 * Both this and [logSeverityOf] route through the same level thresholds, so a line classified from
 * pyp's stream and the same line classified from the output file agree.
 */
fun classifyLogSeverity(line: String, levelPrefix: String? = null): LogSeverity {

	// Check the failure signals first. They all mean Error, which outranks anything the level token
	// could say, and a line like `ERROR(S):` logged at INFO must still read as a problem: these are
	// the same patterns the backend uses to mark the job failed, so disagreeing with them would mean
	// a log that looks clean under a block that says it failed.
	if (line.hasFailureSignal()) {
		return LogSeverity.Error
	}

	// A tqdm bar that rode in on stderr is often stamped WARNING, because that pipe is logged a
	// level higher. The bar is still just progress: counting tens of thousands of them as warnings
	// is what made IsoNet training logs unreadable.
	if (NativeProgressInfo.isProgress(line)) {
		return LogSeverity.Normal
	}

	val level = levelNumbersByToken[logLevelToken(line, levelPrefix)]
		?: return LogSeverity.Normal
	return logSeverityOf(level)
}


/**
 * Severity of one streamed record: the numeric level pyp sent, or whatever the text itself says,
 * whichever is worse — except a progress bar, which is never a problem even when it arrived as
 * WARNING.
 */
fun streamedLineSeverity(level: Int, text: String): LogSeverity =
	if (NativeProgressInfo.isProgress(text)) {
		LogSeverity.Normal
	} else {
		maxOf(logSeverityOf(level), classifyLogSeverity(text))
	}


/**
 * The failure signals the backend already treats as evidence a job failed: the patterns from
 * `ClusterJob.Result.applyOutputSignals` and the SLURM cancellation line from `SBatch.jobResult`,
 * plus a Python traceback.
 *
 * Deliberately short. A bare `Error` substring match would light up half of a healthy log.
 *
 * This runs once per line over entire logs, which can reach tens of thousands of lines, so each
 * pattern is screened by a cheap literal before any regex or ANSI stripping happens.
 */
private fun String.hasFailureSignal(): Boolean {

	if (contains("ERROR(S):")
		|| contains("Warp/M command failed")
		|| contains(tracebackHeader)
	) {
		return true
	}
	// The two lines python writes between chained tracebacks:
	//   During handling of the above exception, another exception occurred:
	//   The above exception was the direct cause of the following exception:
	// so a chained failure reads as one block instead of two with a gap. One `contains` covers both,
	// and the phrase is specific enough not to appear in ordinary output.
	if (contains(chainedExceptionPhrase)) {
		return true
	}
	if (contains("nextPYP") && nextPypFailed.containsMatchIn(this)) {
		return true
	}
	if (contains("CANCELLED") && jobCancelled.containsMatchIn(this)) {
		return true
	}
	// Warp and M are .NET programs, and pyp dumps the tail of their output when one fails, so a crash
	// arrives as a .NET dump rather than a python traceback. The runtime writes the exception's type
	// and message under one of these, then its stack. No backend counterpart: the backend has already
	// decided the job failed from `Warp/M command failed`, which pyp logs alongside.
	if (contains("Unhandled") && unhandledException.containsMatchIn(this)) {
		return true
	}
	// What the shell reports when a process dies on a signal, ie `Aborted (core dumped)` below a .NET
	// stack, or `Bus error (core dumped)` below a python one.
	if (contains(coreDumped)) {
		return true
	}
	// The shell's own complaints about the script it is running. These land below the traceback of the
	// process that just died, and are the tail of the same failure.
	if (contains(": line ") && shellDiagnostic.containsMatchIn(this)) {
		return true
	}
	// A .NET exception reported mid-line, which is how a whole dump arrives when pyp puts the tail of a
	// failed Warp/M command in the message of one record.
	if (contains("Exception") && dotnetExceptionReport.containsMatchIn(this)) {
		return true
	}
	return false
}

private val nextPypFailed = Regex("""nextPYP \([^)]+\) failed""")

/*
SLURM cancellation. `SBatch.jobResult` anchors its own copy on a `slurmstepd` prefix:

	slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 ***

but the lines actually in this cluster's logs carry a timestamp instead, and hostnames here contain
dashes that `\w+` will not match:

	[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 CANCELLED AT ...

so anchor on the part both forms share. Note this is deliberately broader than the backend's
pattern, which means a cancelled job can be highlighted here without the backend having recorded the
cancellation from its output - that gap is pre-existing and changing job status is out of scope.
*/
private val jobCancelled = Regex("""\*\*\* JOB \d+ ON [\w.-]+ CANCELLED""")

private const val tracebackHeader = "Traceback (most recent call last):"
private const val chainedExceptionPhrase = "above exception"

/** `Unhandled exception.` from .NET, `Unhandled Exception:` from Mono. */
private val unhandledException = Regex("""Unhandled [Ee]xception""")

private const val coreDumped = "(core dumped)"

/**
 * A complaint from the shell running the job, which prefixes them with the script and the line it was
 * reading:
 *
 * 	/opt/pyp/bin/run/rli: line 6: 4131008 Bus error (core dumped) relion_initial_refine=...
 * 	/nfs/.../containerize.sh: line 233: unexpected EOF while looking for matching `"'
 * 	/nfs/.../containerize.sh: line 237: syntax error: unexpected end of file
 *
 * Anchored on the whole prefix, at the start of the line, since bash writes it only for problems -
 * matching `: line \d+:` anywhere would catch any log line quoting a file position instead.
 */
private val shellDiagnostic = Regex("""^\S+: line \d+: """)

/**
 * A .NET exception being reported, anywhere in a line:
 *
 * 	System.Runtime.InteropServices.ExternalException (0x80004005): Command execution failed
 * 	{"status":500,"detail":"System.Exception: Could not successfully read exposure ...
 *
 * The .NET side reports its errors in JSON, with the newlines escaped, so a whole dump can arrive inline
 * on a single line. None of the shapes [LogBlockSeverity] knows can see that: they all key on where a
 * line starts, and this one starts with the JSON. Older logs have it worse, from when pyp handed the tail
 * of a failed Warp/M command to its logger as the message of one record.
 *
 * Requiring the type name to be followed by `: ` or ` (0x` is what separates a thrown exception from
 * prose mentioning one, eg `Handling an ArgumentException here is expected`. The prefix is optional so a
 * bare `Exception: ` matches as well as a fully qualified name.
 */
private val dotnetExceptionReport = Regex("""[\w.`+]*Exception(: | \(0x)""")

/**
 * A line at column zero that is still part of a .NET dump: the type and message of the exception, or
 * of an inner one, eg
 *
 * 	System.Runtime.InteropServices.ExternalException (0x80004005): Command execution failed
 *
 * Anchored at the start of the line and requiring the name to end in `Exception`, so prose that
 * merely mentions one does not match. Type names can be generic or nested, hence the backtick and
 * plus. The frames below each of these are indented, and need no pattern of their own.
 */
private val dotnetExceptionType = Regex("""^[A-Za-z_][\w.`+]*Exception\b""")


/**
 * Carries a multi-line error's severity onto the lines that describe it.
 *
 * A python traceback arrives as separate lines, and only the first of them says anything a per-line
 * classifier can see: the stack frames and the exception line below them have no level token, so
 * classifying each line on its own highlights the `Traceback` header and leaves the actual error -
 * `FileNotFoundError: /scratch/.../TS_54.allboxes not found.` - looking like ordinary output.
 *
 * A .NET dump is the same problem in a different shape, and turns up because Warp and M are .NET
 * programs whose output pyp dumps when one of them fails.
 *
 * This is anchored on those two shapes rather than the more general rule of inheriting severity until
 * the next log record starts. That general rule is not usable here: these logs carry long stretches
 * of output with no record header at all, and measured over 16k of them it ran for up to 1316
 * consecutive lines and flagged 86% of all lines, versus 17% classified on their own. Anchoring on
 * the shape keeps every block inside the dump and leaves logs without one completely untouched, which
 * was half the sample.
 *
 * Stateful and order dependent: feed it every line of a log, in order, exactly once.
 */
class LogBlockSeverity {

	/** The shape of the multi-line failure being read, each of which ends differently. */
	private enum class Dump {
		Traceback,
		DotnetException,
	}

	private var dump: Dump? = null

	/**
	 * Whether the traceback that follows continues an earlier one, ie python has written one of the
	 * "above exception" phrases. Survives the blank lines python puts either side of that phrase.
	 */
	private var chained = false

	/**
	 * Whether the line just classified was part of a failure that no log record has closed off.
	 *
	 * What follows a dump is often the shell's account of the same failure, arriving from a different
	 * writer and so in no particular shape: the crash of the process that wrote the traceback, then
	 * the shell's complaints about the script it was still reading.
	 *
	 * 	FileNotFoundError: [Errno 2] No such file or directory: '/bin/sh'
	 * 	/opt/pyp/bin/run/rli: line 6: 4131008 Bus error (core dumped) relion_initial_refine=...
	 * 	/nfs/.../containerize.sh: line 233: unexpected EOF while looking for matching `"'
	 * 	/nfs/.../containerize.sh: line 237: syntax error: unexpected end of file
	 *
	 * Each of those lines is a failure signal in its own right, so they are highlighted either way.
	 * This is what keeps them part of the error above rather than counting as three more.
	 *
	 * It also decides whether a blank line is drawn as part of the failure, and a blank sustains it, so
	 * a run of blanks inside one failure neither breaks the colour nor splits the count.
	 */
	private var describingProblem = false

	/**
	 * Whether the line just classified was part of a failure at all, a log record included.
	 *
	 * Separate from [describingProblem] because a record can be followed by its own payload: the
	 * traceback under `ERROR: pyp exiting` is the same failure said at greater length, and should count
	 * once. A blank line below a record is only a blank line, though, which is why the two questions are
	 * not one flag.
	 */
	private var problemAbove = false

	/**
	 * How [line] should be shown, given the [base] severity it classified to on its own.
	 *
	 * Tracks the two flags around the decision, so no branch below has to remember to.
	 */
	fun of(line: String, base: LogSeverity): ClassifiedLine {
		val classified = classifyInDump(line, line.recordMessage(), base)
		// only Error lines can extend a problem, and only Error lines pay for the record test
		val severe = classified.severity == LogSeverity.Error
		problemAbove = severe
		describingProblem = severe && !line.startsLogRecord()
		return classified
	}

	/**
	 * The shapes below are read from [content], the message of a log record rather than the whole line,
	 * because a subprocess's output reaches the log one line per record: pyp reads the pipes of the
	 * programs it runs and logs each line as it arrives. So the frames of a crash turn up as
	 *
	 * 	2026-08-20 10:18:16 [WARNING] pyp/system/local_run.py:198 |    at Warp.WorkerWrapper.SendCommand
	 *
	 * whose indentation - the whole of what marks it as part of the dump above - is behind the record's
	 * own timestamp. Read as whole lines, every frame of a dump looked like a fresh line at column zero,
	 * which ended the block at its first frame and counted the rest one by one.
	 *
	 * Whether a line *is* a record is still asked of the whole line, since that is where the answer is.
	 */
	private fun classifyInDump(line: String, content: String, base: LogSeverity): ClassifiedLine {

		// A blank line does not end a dump. Python 3.13 writes one after a frame whose source snippet
		// it broke across lines, and the frames below it are still the same traceback - which is what
		// left a 55-line traceback highlighted for only its first 11 lines. What ends the block is the
		// line back at column zero further down.
		//
		// It is drawn as part of the failure it sits inside, so one error reads as one band of colour
		// rather than as several with gaps where python happened to write a blank. Keyed on the failure
		// still being described rather than on a dump being open, because the blanks python puts either
		// side of `During handling of the above exception` fall between two dumps and not inside one.
		if (content.isBlank()) {
			return if (describingProblem) {
				ClassifiedLine(LogSeverity.Error, continuesProblem = true)
			} else {
				ClassifiedLine(base, continuesProblem = false)
			}
		}

		if (content.contains(tracebackHeader)) {
			val continues = chained
			dump = Dump.Traceback
			chained = false
			return ClassifiedLine(base, continuesProblem = continues)
		}

		// links the traceback that just ended to the one about to start, so a chained failure counts
		// and navigates as one problem rather than as three
		if (content.contains(chainedExceptionPhrase)) {
			dump = null
			chained = true
			return ClassifiedLine(base, continuesProblem = true)
		}

		// the header the runtime writes above a .NET exception's type, message and stack
		if (content.contains("Unhandled") && unhandledException.containsMatchIn(content)) {
			dump = Dump.DotnetException
			chained = false
			return ClassifiedLine(base, continuesProblem = false)
		}

		return when (dump) {
			null -> {
				chained = false
				ClassifiedLine(base, continuesProblem = continuesDescription(line, base))
			}
			Dump.Traceback -> tracebackLine(line, content, base)
			Dump.DotnetException -> dotnetExceptionLine(content, base)
		}
	}

	/**
	 * Whether this line carries on describing the failure above rather than raising a new one.
	 *
	 * A log record never does, however severe it is: pyp's `ERROR nextPYP (relion_initial_refine)
	 * failed` is its own statement about the job, and counting it separately is the point of having a
	 * count at all.
	 */
	private fun continuesDescription(line: String, base: LogSeverity): Boolean =
		problemAbove && base == LogSeverity.Error && !line.startsLogRecord()

	private fun tracebackLine(line: String, content: String, base: LogSeverity): ClassifiedLine {

		// the stack frames and the source line under each one are indented
		if (content.isIndented()) {
			return ClassifiedLine(LogSeverity.Error, continuesProblem = true)
		}

		// back at column zero, so the traceback is over either way
		dump = null

		// Output from elsewhere can interleave into the middle of a traceback, and a record saying
		// something unremarkable is exactly that: it keeps its own severity and closes the block.
		if (base == LogSeverity.Normal && line.startsLogRecord()) {
			return ClassifiedLine(base, continuesProblem = false)
		}

		// Otherwise this is the exception itself, the single most useful line in the block - either
		// bare, or as the last of the records a subprocess's crash arrives as, in which case its own
		// severity is only the pipe it came from and says nothing this does not already know.
		return ClassifiedLine(LogSeverity.Error, continuesProblem = true)
	}

	/**
	 * A .NET dump does not end where a traceback would.
	 *
	 * Python writes its frames first and the exception last, so the first line back at column zero is
	 * the end of it. The .NET runtime writes them the other way around and repeats the pair for every
	 * inner exception:
	 *
	 * 	Unhandled exception. System.Exception: Something went wrong during refinement.
	 * 	System.Runtime.InteropServices.ExternalException (0x80004005): Command execution failed
	 * 	   at Warp.WorkerWrapper.SendCommand(NamedSerializableObject command)
	 * 	   at MCore.MCore.Main(String[] args)
	 * 	Aborted (core dumped)
	 *
	 * so a line at column zero only ends it once it stops naming an exception.
	 */
	private fun dotnetExceptionLine(content: String, base: LogSeverity): ClassifiedLine {

		if (content.isIndented() || dotnetExceptionType.containsMatchIn(content)) {
			return ClassifiedLine(LogSeverity.Error, continuesProblem = true)
		}

		// whatever this line turns out to be, there is no more dump. `Aborted (core dumped)` is the end
		// of this same crash rather than a second problem, and joins the dump above it that way - which
		// it must do on its own severity, since arriving as a record of its own is no longer a sign that
		// a line is a statement in its own right.
		dump = null
		return ClassifiedLine(base, continuesProblem = base == LogSeverity.Error)
	}
}

private fun String.isIndented(): Boolean =
	this[0] == ' ' || this[0] == '\t'


/**
 * How to show one line of a log.
 *
 * [continuesProblem] is what keeps a count of problems from becoming a count of lines: a traceback is
 * one error however many frames it has, so only the line that starts it should be counted, navigated
 * to, or given a tick in the overview strip.
 */
data class ClassifiedLine(
	val severity: LogSeverity,
	val continuesProblem: Boolean,
)


/** Does this line open a new log record, ie `2023-10-11 10:40:42 [INFO] pyp_main.py:57 | msg`? */
private fun String.startsLogRecord(): Boolean =
	recordStart.containsMatchIn(stripAnsiControls())

private val recordStart = Regex("""^\d{4}-\d{2}-\d{2}[ T]""")

/**
 * What a record actually says, with the timestamp, level and source position it was logged from taken
 * off the front. Lines that are not records are already only what they say.
 *
 * Only the one space the format puts after the bar is removed, so the indentation that tells a stack
 * frame from the line that threw survives. Nothing else about the message is touched, and a message
 * containing bars keeps all of them: the first one is the separator.
 */
private fun String.recordMessage(): String {
	if (!startsLogRecord()) {
		return this
	}
	val bar = indexOf('|')
	if (bar < 0) {
		return this
	}
	return substring(bar + 1).removePrefix(" ")
}
