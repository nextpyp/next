package edu.duke.bartesaghi.micromon

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe


@EnabledIf(RuntimeEnvironment.Host::class)
class TestLogSeverity : DescribeSpec({

	// pyp wraps the level token in ANSI, so the realistic samples below embed real escape bytes
	val esc = "\u001b"
	fun pyp(level: String, color: Int, msg: String) =
		"2026-08-20 10:18:16 [$esc[${color}m$level$esc[0m] $esc[1mpyp/pyp_main.py$esc[0m:5804 | $msg"

	/** Classify a whole log the way LogView does: one line at a time, in order. */
	fun classifyAll(log: List<String>): List<ClassifiedLine> {
		val blocks = LogBlockSeverity()
		return log.map { blocks.of(it, classifyLogSeverity(it)) }
	}

	fun classify(log: List<String>): List<LogSeverity> =
		classifyAll(log).map { it.severity }

	/** Which rows a log's lines belong to, the way LogView reads a log file: in order, once each. */
	fun recordLevels(log: List<String>): List<LogRecordLevel> {
		val blocks = LogBlockRecordLevel()
		return log.map { blocks.of(it) }
	}

	/** How many problems LogView counts for this log, ie what the count chip shows. */
	fun countProblems(log: List<String>): Int {
		var count = 0
		var open: LogSeverity? = null
		for (line in classifyAll(log)) {
			if (line.severity == LogSeverity.Normal) {
				continue
			}
			if (line.continuesProblem && open == line.severity) {
				continue
			}
			open = line.severity
			count += 1
		}
		return count
	}

	// lifted verbatim from out-eFshTsCR1uvk994U.1.log on this cluster
	val traceback = listOf(
		"Traceback (most recent call last):",
		"""  File "/opt/pyp/bin/run/pyp", line 3684, in <module>""",
		"    csp_swarm(args.file, parameters, int(args.iter), args.skip, args.debug)",
		"""  File "/opt/pyp/src/pyp/utils/timer.py", line 78, in wrapper_timer""",
		"    return func(*args, **kwargs)",
		"""  File "/opt/pyp/bin/run/pyp", line 2368, in csp_swarm""",
		"    [allboxes, allparxs] = csp_extract_coordinates(",
		"FileNotFoundError: /scratch/pyp/4743479_1/TS_54/TS_54.allboxes not found.",
	)

	/*
	The shape python 3.13 writes, trimmed from a relion_initial_refine failure the user reported.
	Note the blank lines *inside* it, which older pythons never wrote: they follow a frame whose
	source snippet had to be broken across lines. The traceback ran 55 lines and only its first 11
	were highlighted, because a blank line used to close the block.
	*/
	val tracebackWithBlanks = listOf(
		"Traceback (most recent call last):",
		"""  File "/opt/pyp/bin/run/pyp", line 6415, in <module>""",
		"""  File "/opt/pyp/src/pyp/refine/relion/relion5.py", line 3131, in _initial_refine_relion_tomo""",
		"      _publish_ready_initial_model_iterations(",
		"      ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^",
		"        parameters,",
		"",
		"""  File "/opt/pyp/src/pyp/refine/relion/relion5.py", line 2200, in _stream_relion_shell_command""",
		"""    f.write("\n")""",
		"    ^^^^^^^^^^",
		"  ...<3 lines>...",
		"",
		"",
		"""  File "/opt/pyp/src/pyp/system/local_run.py", line 106, in run_shell_command""",
		"    [output, error] = subprocess.Popen(",
		"                      ~~~~~~~~~~~~~~~~^",
		"FileNotFoundError: [Errno 2] No such file or directory: '/bin/sh'",
	)

	/*
	How a Warp/M crash arrives, trimmed from a warptools_refine failure the user reported. Warp and M
	are .NET programs, so pyp's tail of their output holds a .NET dump: the exception's type and
	message at column zero, its stack indented below, repeated for the inner exception, and the
	runtime's abort at the end. None of it was highlighted, the classifier knowing only tracebacks.
	*/
	val dotnetDump = listOf(
		"Unhandled exception. System.Exception: Something went wrong during refinement. " +
			"Sorry! Here are the details:",
		"""System.Runtime.InteropServices.ExternalException (0x80004005): {"type":"Processing error",""" +
			""""title":"Command execution failed","status":500}""",
		"   at Warp.WorkerWrapper.SendCommand(NamedSerializableObject command) in " +
			"/home/runner/work/WarpLib/WorkerWrapper.cs:line 239",
		"   at MCore.MCore.DoProcessing() in /home/runner/work/MCore/MCore.cs:line 446",
		"   at MCore.MCore.Main(String[] args) in /home/runner/work/MCore/MCore.cs:line 102",
		"Aborted (core dumped)",
	)

	/*
	How the tail of a failed Warp/M command reaches the log: pyp hands it to its logger as the message
	of one record, and the .NET side reports its errors as JSON with the newlines escaped, so an entire
	dump - exception, inner exception and stack - arrives inline on a single line. Trimmed from a
	warptools_export_particles failure the user reported, where the record either side of it was called
	out and the dump itself was drawn as ordinary output.
	*/
	val inlineDump = """"Processing error","title":"Command execution failed","status":500,""" +
		""""detail":"System.Exception: Could not successfully read exposure within the specified number """ +
		"""of attempts.\n    at Warp.Image.FromFilePatient(Int32 attempts, Int32 mswait, String path)\n""" +
		"""    at Warp.WorkerWrapper.SendCommand(NamedSerializableObject command)"}"""

	/*
	The same crash as it arrives from a running subprocess: pyp reads the pipes of the programs it runs
	and logs each line as its own record, at WARNING for the error channel. Every frame therefore sits
	behind a timestamp, and the indentation that says it belongs to the dump is no longer at the start
	of the line.
	*/
	val dotnetDumpAsRecords = dotnetDump.map { pyp("WARNING", 33, it) }
	val tracebackAsRecords = traceback.map { pyp("WARNING", 33, it) }

	describe("ANSI stripping") {

		it("removes the escape byte, not just the bracket") {
			// the whole point: a leftover escape breaks level-token matching
			pyp("INFO", 32, "hello").stripAnsiControls() shouldBe
				"2026-08-20 10:18:16 [INFO] pyp/pyp_main.py:5804 | hello"
		}

		it("handles multi-parameter codes") {
			"$esc[1;32mbold green$esc[0m".stripAnsiControls() shouldBe "bold green"
		}

		it("leaves ordinary text alone") {
			"no codes here".stripAnsiControls() shouldBe "no codes here"
		}
	}

	describe("classifying by level token") {

		val cases = listOf(
			"INFO" to LogSeverity.Normal,
			"DEBUG" to LogSeverity.Normal,
			"TRACE" to LogSeverity.Normal,
			"WARNING" to LogSeverity.Warning,
			"ERROR" to LogSeverity.Error,
			"CRITICAL" to LogSeverity.Error,
		)

		for ((level, expected) in cases) {
			it("reads $level as $expected, through the ANSI colors") {
				classifyLogSeverity(pyp(level, 32, "a message")) shouldBe expected
			}
		}

		it("agrees with the numeric entry point used for streamed messages") {
			// a line must not change color depending on which view it is shown in
			logSeverityOf(20) shouldBe classifyLogSeverity(pyp("INFO", 32, "x"))
			logSeverityOf(30) shouldBe classifyLogSeverity(pyp("WARNING", 33, "x"))
			logSeverityOf(40) shouldBe classifyLogSeverity(pyp("ERROR", 31, "x"))
			logSeverityOf(50) shouldBe classifyLogSeverity(pyp("CRITICAL", 31, "x"))
		}

		it("does not treat nonsense or missing levels as problems") {
			logSeverityOf(-10) shouldBe LogSeverity.Normal
		}

		it("does not treat a tqdm bar logged at WARNING as a warning") {
			// IsoNet2 writes tqdm to stderr; stream_shell_command used to stamp that WARNING.
			val bar = "Epoch 20:   2%|\u258F         | 6/374 [00:01<01:53,  3.25 batch/s, Loss: 1.61203, Learning rate: 3.0000e-04]"
			val line = pyp("WARNING", 33, bar)
			classifyLogSeverity(line) shouldBe LogSeverity.Normal
			streamedLineSeverity(30, bar) shouldBe LogSeverity.Normal
			countProblems(listOf(line)) shouldBe 0
		}
	}

	describe("record level") {

		it("reads DEBUG and TRACE from the token, through the ANSI colors") {
			logRecordLevelOf(pyp("DEBUG", 36, "x")) shouldBe LogRecordLevel.Debug
			logRecordLevelOf(pyp("TRACE", 35, "x")) shouldBe LogRecordLevel.Trace
			logRecordLevelOf(pyp("INFO", 32, "x")) shouldBe LogRecordLevel.Other
			logRecordLevelOf(pyp("WARNING", 33, "x")) shouldBe LogRecordLevel.Other
		}

		it("agrees with the numeric entry point used for streamed messages") {
			logRecordLevelOf(10) shouldBe logRecordLevelOf(pyp("DEBUG", 36, "x"))
			logRecordLevelOf(5) shouldBe logRecordLevelOf(pyp("TRACE", 35, "x"))
			logRecordLevelOf(20) shouldBe LogRecordLevel.Other
			logRecordLevelOf(-10) shouldBe LogRecordLevel.Other
		}

		it("buckets numbers the way python's logging scale does") {
			logRecordLevelOf(19) shouldBe LogRecordLevel.Debug
			logRecordLevelOf(9) shouldBe LogRecordLevel.Trace
			logRecordLevelOf(4) shouldBe LogRecordLevel.Other
		}
	}

	describe("record level across a multi-line record") {

		/*
		The level is written once, on the record's first line, so the body of a table logged at DEBUG
		carries nothing of its own. Read a line at a time it counted as ordinary output and stayed on
		screen with the heading above it hidden.
		*/
		val debugTable = listOf(
			pyp("DEBUG", 36, "Reconstruction summary"),
			"  class  particles  score",
			"      1      12043  0.812",
			"      2       9871  0.774",
		)

		it("hides the body of a DEBUG record along with its first line") {
			recordLevels(debugTable) shouldBe List(debugTable.size) { LogRecordLevel.Debug }
		}

		it("ends the record at the next one, whatever its level") {
			recordLevels(debugTable + pyp("INFO", 32, "done")).last() shouldBe LogRecordLevel.Other
		}

		it("carries a TRACE record the same way") {
			recordLevels(listOf(pyp("TRACE", 35, "parameters"), "  csp_Grid = 1,1,1")) shouldBe
				listOf(LogRecordLevel.Trace, LogRecordLevel.Trace)
		}

		it("reads nothing out of a continuation line") {
			// a body line quoting a level is still part of the record it sits under
			recordLevels(listOf(pyp("DEBUG", 36, "grepping the logs"), "found: [INFO] all good")) shouldBe
				listOf(LogRecordLevel.Debug, LogRecordLevel.Debug)
		}

		it("shows the lines above the first record, which belong to no record at all") {
			// eg what slurm writes before pyp starts
			recordLevels(listOf("cgroup: memory 64G", pyp("DEBUG", 36, "starting"))) shouldBe
				listOf(LogRecordLevel.Other, LogRecordLevel.Debug)
		}

		it("leaves a log of ordinary records alone") {
			val log = listOf(
				pyp("INFO", 32, "one"),
				pyp("WARNING", 33, "two"),
				pyp("INFO", 32, "three"),
			)
			recordLevels(log) shouldBe List(log.size) { LogRecordLevel.Other }
		}
	}

	describe("failure signals in lines that never reached pyp's logger") {

		val errors = listOf(
			"ERROR(S): something went wrong",
			"Warp/M command failed",
			"Traceback (most recent call last):",
			"nextPYP (some step) failed",
			// the form actually found in this cluster's logs: timestamped, dashed hostname
			"[2026-05-27T14:23:03.300] error: *** JOB 7935478 ON hpc-bartesaghi-ferc-u-x29-27 " +
				"CANCELLED AT 2026-05-27T14:23:03 DUE to SIGNAL Terminated ***",
			// the form documented in SBatch.jobResult
			"slurmstepd-mathpad: error: *** JOB 13 ON mathpad CANCELLED AT 2020-07-16T11:37:37 ***",
		)

		for (line in errors) {
			it("flags: ${line.take(48)}") {
				classifyLogSeverity(line) shouldBe LogSeverity.Error
			}
		}

		it("outranks the level token, so highlighting cannot contradict the job status") {
			classifyLogSeverity(pyp("INFO", 32, "ERROR(S): it still failed")) shouldBe LogSeverity.Error
		}
	}

	describe("not crying wolf") {

		// real lines from this cluster's logs, none of which are problems
		val normal = listOf(
			pyp("INFO", 32, "Job 8586312 running nextPYP v0.7.4 on hpc-bartesaghi-ferc-u-w29-6"),
			pyp("INFO", 32, "Initial model (de novo): /usr/local/bin/relion_refine --K 1 --iter 100"),
			pyp("INFO", 32, "Created temporary folder /scratch/pyp/ab690/8586312"),
			pyp("INFO", 32, "Loading results took: 00h 00m 00s"),
			// prose containing the word, which a bare substring match would light up
			"2026-08-20 10:18:16 [INFO] a.py:1 | retrying after a transient error condition",
			"2026-08-20 10:18:16 [INFO] a.py:1 | error_threshold set to 0.5",
			"a line with no structure at all",
			"",
		)

		for (line in normal) {
			it("leaves alone: ${line.take(48).ifEmpty { "(empty)" }}") {
				withClue(line) {
					classifyLogSeverity(line) shouldBe LogSeverity.Normal
				}
			}
		}
	}

	describe("spanning a multi-line error") {

		it("highlights every line of the traceback, not just its first") {
			classify(traceback) shouldBe traceback.map { LogSeverity.Error }
		}

		it("includes the exception line, which is the one worth reading") {
			// it is unindented and has no level token, so on its own it classifies as Normal
			classifyLogSeverity(traceback.last()) shouldBe LogSeverity.Normal
			classify(traceback).last() shouldBe LogSeverity.Error
		}

		it("stops at the end of the block") {
			val log = traceback + listOf(
				pyp("ERROR", 31, "PYP (cspswarm) failed"),
				pyp("INFO", 32, "PYP launching on host hpc-bartesaghi-25.rc.duke.edu"),
				"some later unstructured output",
			)
			classify(log).takeLast(3) shouldBe listOf(
				LogSeverity.Error,   // its own level token
				LogSeverity.Normal,
				LogSeverity.Normal,  // the block must not run on past the traceback
			)
		}

		it("leaves a log with no traceback exactly as classified") {
			val log = listOf(
				pyp("INFO", 32, "Loading results took: 00h 00m 00s"),
				pyp("WARNING", 33, "CSPT modes to run: [-2]"),
				"  an indented line that is not part of anything",
				pyp("ERROR", 31, "PYP (cspswarm) failed"),
				"  another indented line after an error",
			)
			classify(log) shouldBe log.map { classifyLogSeverity(it) }
		}

		it("carries on past the blank lines python 3.13 writes inside a traceback") {
			// the reported bug: the frames below the first blank line went unhighlighted
			classify(tracebackWithBlanks) shouldBe tracebackWithBlanks.map { LogSeverity.Error }
		}

		it("highlights those blank lines too, so the error is one unbroken band") {
			// they were left as ordinary output at first, which showed as gaps down the block
			val blanks = tracebackWithBlanks.indices.filter { tracebackWithBlanks[it].isBlank() }
			blanks.shouldNotBeEmpty()
			val classified = classify(tracebackWithBlanks)
			for (i in blanks) {
				withClue("line $i") {
					classified[i] shouldBe LogSeverity.Error
				}
			}
		}

		it("takes in the shell's account of the crash below the traceback") {
			// the process that wrote the traceback dies, and the shell reports that and then trips over
			// the script it was still reading: all one failure, from three different writers
			val log = tracebackWithBlanks + listOf(
				"/opt/pyp/bin/run/rli: line 6: 4131008 Bus error            (core dumped) " +
					"relion_initial_refine=relion_initial_refine \$pyp \"\$@\"",
				"/nfs/bartesaghilab/micromon/shared/batch/containerize.sh: line 233: " +
					"unexpected EOF while looking for matching `\"'",
				"/nfs/bartesaghilab/micromon/shared/batch/containerize.sh: line 237: " +
					"syntax error: unexpected end of file",
			)
			classify(log).takeLast(3) shouldBe List(3) { LogSeverity.Error }
			// and all of it is the one failure, not four
			countProblems(log) shouldBe 1
		}

		it("still counts pyp's own ERROR below a crash separately") {
			val log = tracebackWithBlanks + listOf(
				"Aborted (core dumped)",
				pyp("ERROR", 31, "nextPYP (relion_initial_refine) failed"),
			)
			countProblems(log) shouldBe 2
		}

		it("does not take a quoted file position for a shell complaint") {
			// `: line N:` appears in plenty of ordinary output; the shell's prefix starts the line
			val log = listOf(
				pyp("INFO", 32, "compiled template.peb: line 12: ok"),
				"see /opt/pyp/x.py: line 40: for details",
			)
			classify(log) shouldBe List(2) { LogSeverity.Normal }
		}

		it("leaves blank lines outside a dump alone") {
			val log = listOf(pyp("INFO", 32, "Loading results took: 00h 00m 00s"), "", "")
			classify(log) shouldBe List(3) { LogSeverity.Normal }
		}

		it("still ends that traceback at its exception line") {
			val log = tracebackWithBlanks + listOf(
				pyp("INFO", 32, "Loading results took: 00h 00m 00s"),
				"  indented output that has nothing to do with the traceback",
			)
			classify(log).takeLast(2) shouldBe listOf(LogSeverity.Normal, LogSeverity.Normal)
		}

		it("counts a traceback with blank lines in it as one error") {
			countProblems(tracebackWithBlanks) shouldBe 1
		}

		it("spans a .NET dump, stack and all") {
			// the reported bug: only the pyp records either side of this were highlighted
			classify(dotnetDump) shouldBe dotnetDump.map { LogSeverity.Error }
		}

		it("counts a .NET crash as one error, including the abort that ends it") {
			countProblems(dotnetDump) shouldBe 1
		}

		it("ends a .NET dump at the next log record") {
			val log = dotnetDump + listOf(
				pyp("ERROR", 31, "nextPYP (warptools_refine) failed"),
				pyp("INFO", 32, "Filesystem      Size  Used Avail Use% Mounted on"),
				"  an indented line well below the crash",
			)
			classify(log).takeLast(3) shouldBe listOf(
				LogSeverity.Error,   // its own level token, and its own problem
				LogSeverity.Normal,
				LogSeverity.Normal,
			)
			// pyp's own ERROR is a statement about the job, so it counts separately from the crash
			countProblems(log) shouldBe 2
		}

		it("flags a dump that arrives inline in one record's message") {
			classifyLogSeverity(inlineDump) shouldBe LogSeverity.Error
		}

		it("reads the record and the tail it announces as one error") {
			// pyp says the command failed, then says it again at length; `Aborted (core dumped)` is the
			// shell's word on the same crash. Three lines, one failure.
			val log = listOf(
				pyp("ERROR", 31, "Warp/M command failed (exit 134). Output tail:"),
				inlineDump,
				"Aborted (core dumped)",
			)
			classify(log) shouldBe List(3) { LogSeverity.Error }
			countProblems(log) shouldBe 1
		}

		it("still counts the record below that tail on its own") {
			val log = listOf(
				pyp("ERROR", 31, "Warp/M command failed (exit 134). Output tail:"),
				inlineDump,
				pyp("ERROR", 31, "nextPYP (warptools_export_particles) failed"),
			)
			countProblems(log) shouldBe 2
		}

		it("leaves the blank below a record alone") {
			// a record's payload joins it, but a blank line below one is only a blank line
			val log = listOf(pyp("ERROR", 31, "PYP (cspswarm) failed"), "", "")
			classify(log).takeLast(2) shouldBe List(2) { LogSeverity.Normal }
		}

		it("spans a dump that arrives one record per line") {
			// which is how a running subprocess's crash arrives: read from its pipes line by line and
			// logged as it comes, so the shape is in the messages rather than in the lines
			classify(dotnetDumpAsRecords) shouldBe dotnetDumpAsRecords.map { LogSeverity.Error }
			countProblems(dotnetDumpAsRecords) shouldBe 1
		}

		it("spans a traceback that arrives one record per line") {
			classify(tracebackAsRecords) shouldBe tracebackAsRecords.map { LogSeverity.Error }
			countProblems(tracebackAsRecords) shouldBe 1
		}

		it("reads the exception line of one, though its record only says WARNING") {
			// it came from the error channel, which is all its level ever said; the block knows better
			classifyLogSeverity(tracebackAsRecords.last()) shouldBe LogSeverity.Warning
			classify(tracebackAsRecords).last() shouldBe LogSeverity.Error
		}

		it("ends a dump of records at the next record that is not part of it") {
			val log = dotnetDumpAsRecords + listOf(
				pyp("ERROR", 31, "Command failed (exit code 134): WarpTools ts_export_particles"),
				pyp("INFO", 32, "Loading results took: 00h 00m 00s"),
			)
			classify(log).takeLast(2) shouldBe listOf(LogSeverity.Error, LogSeverity.Normal)
			// pyp's own account of the failure is its own statement, and counts as one
			countProblems(log) shouldBe 2
		}

		it("keeps a bar in a record's message out of it") {
			// the first bar separates the message from what was logged; the rest are the message
			val log = listOf(pyp("INFO", 32, "columns: a | b | c"))
			classify(log) shouldBe listOf(LogSeverity.Normal)
		}

		it("does not take prose about an exception for a dump") {
			val log = listOf(
				pyp("INFO", 32, "Handling an ArgumentException here is expected"),
				"ExceptionHandler configured",
				"  an indented line that is not a stack frame",
			)
			classify(log) shouldBe List(log.size) { LogSeverity.Normal }
		}

		it("lets an interleaved log record keep its own severity") {
			// concurrent writers can drop a record into the middle of a traceback
			val log = traceback.take(3) + listOf(pyp("INFO", 32, "Loading results took: 00h 00m 00s"))
			classify(log).last() shouldBe LogSeverity.Normal
		}

		it("spans chained exceptions as one block") {
			val log = traceback + listOf(
				"",
				"During handling of the above exception, another exception occurred:",
				"",
			) + traceback
			// the phrase between the two tracebacks is a signal in its own right, so the whole run
			// reads as one problem rather than two with an unexplained gap
			classify(log).filterIndexed { i, _ -> log[i].isNotBlank() }
				.shouldBe(List(traceback.size*2 + 1) { LogSeverity.Error })
		}

		it("highlights the blanks python puts either side of the chained phrase") {
			// reported after the blanks *inside* a traceback were fixed: these fall between two dumps
			// rather than inside one, which left two bands of colour with gaps that read as two errors
			val log = traceback + listOf(
				"",
				"During handling of the above exception, another exception occurred:",
				"",
			) + traceback
			classify(log) shouldBe List(log.size) { LogSeverity.Error }
			countProblems(log) shouldBe 1
		}

		it("stops highlighting blanks once ordinary output resumes") {
			/*
			The blank directly below a failure is highlighted, since whether the failure carries on past
			it is not knowable until the line after - and reading ahead is not an option here: past the
			first 1000 lines the view formats only the problem lines and lumps the rest together, so a
			blank inside a crash has to classify as part of it to be drawn as part of it at all. It
			reads as padding under the block. What must not happen is the colour carrying on down the
			log, which is what the record below ends.
			*/
			val log = traceback + listOf("", pyp("INFO", 32, "carrying on"), "")
			classify(log).takeLast(3) shouldBe listOf(
				LogSeverity.Error,
				LogSeverity.Normal,
				LogSeverity.Normal,
			)
			countProblems(log) shouldBe 1
		}
	}

	describe("counting problems rather than lines") {

		it("counts a whole traceback as one error") {
			// this is the bug: every line of it is an error line, but there is only one error
			classify(traceback).count { it == LogSeverity.Error } shouldBe traceback.size
			countProblems(traceback) shouldBe 1
		}

		it("counts two tracebacks in a row as two") {
			countProblems(traceback + listOf(pyp("INFO", 32, "carrying on")) + traceback) shouldBe 2
		}

		it("counts a chained traceback as one, however many links") {
			val chained = traceback +
				listOf("", "During handling of the above exception, another exception occurred:", "") +
				traceback
			countProblems(chained) shouldBe 1
		}

		it("still counts errors logged back to back separately") {
			// adjacency must not merge them: neither line is a continuation of the other
			countProblems(listOf(
				pyp("ERROR", 31, "PYP (cspswarm) failed"),
				pyp("ERROR", 31, "PYP (csp_local_merge) failed"),
			)) shouldBe 2
		}

		it("counts errors and warnings as separate problems") {
			countProblems(listOf(
				pyp("WARNING", 33, "CSPT modes to run: [-2]"),
				pyp("ERROR", 31, "PYP (cspswarm) failed"),
			)) shouldBe 2
		}

		it("marks only the traceback's first line as starting the problem") {
			val classified = classifyAll(traceback)
			classified.map { it.continuesProblem } shouldBe
				listOf(false) + List(traceback.size - 1) { true }
		}
	}
})
