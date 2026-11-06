package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

class TestVersionInfo : DescribeSpec({

	describe("version-info.js") {

		it("reads a list of versions and ignores the file as code") {
			VersionInfo.parse("""var versions = ["0.7.5", "0.8.0", "latest"];""")
				.shouldBe(listOf("0.7.5", "0.8.0", "latest"))
		}

		it("rejects anything that is not a version list") {
			VersionInfo.parse("""var versions = ["0.7.5"]; alert(1)""")
				.shouldBe(null)
		}

		it("names a newer release and stays quiet when this install is current") {
			VersionInfo.newer("0.7.5", listOf("0.7.5", "0.8.0", "latest")).shouldBe("0.8.0")
			VersionInfo.newer("0.8.0", listOf("0.7.5", "0.8.0")).shouldBe(null)
		}
	}
})
