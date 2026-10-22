package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Paths


@EnabledIf(RuntimeEnvironment.Host::class)
class TestSeriesLog : DescribeSpec({

	describe("per-series log file name") {

		it("uses the tilt-series name as a single log file") {
			seriesLogFileName("TS_01") shouldBe "TS_01.log"
		}

		it("reads the project log, not swarm/log") {
			seriesLogPath(Paths.get("/proj/swarm"), "TS_01.log") shouldBe Paths.get("/proj/log/TS_01.log")
			seriesLogPath(Paths.get("/proj"), "TS_01.log") shouldBe Paths.get("/proj/log/TS_01.log")
		}

		it("rejects a name that is a path") {
			seriesLogFileName("../etc/passwd") shouldBe null
			seriesLogFileName("raw/TS_01") shouldBe null
			seriesLogFileName("a\\b") shouldBe null
			seriesLogFileName("") shouldBe null
			seriesLogFileName(".") shouldBe null
			seriesLogFileName("..") shouldBe null
		}
	}

	describe("tail of a combined bundle log") {

		it("keeps the last lines and a trailing newline") {
			"a\nb\nc\n".takeTailLines(2) shouldBe "b\nc\n"
		}

		it("keeps the last lines when the text does not end in a newline") {
			"a\nb\nc".takeTailLines(2) shouldBe "b\nc"
		}

		it("returns the whole text when it is shorter than the tail") {
			"a\nb".takeTailLines(5) shouldBe "a\nb"
		}

		it("returns nothing for an empty log") {
			"".takeTailLines(2) shouldBe ""
		}
	}
})
