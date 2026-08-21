package edu.duke.bartesaghi.micromon

import io.kotest.assertions.withClue
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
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

		it("treats pyp's progress level as ordinary") {
			logSeverityOf(-10) shouldBe LogSeverity.Normal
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

		it("ends the block at a blank line") {
			val log = traceback.take(3) + listOf("", "  still indented, but a new block")
			classify(log).last() shouldBe LogSeverity.Normal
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
