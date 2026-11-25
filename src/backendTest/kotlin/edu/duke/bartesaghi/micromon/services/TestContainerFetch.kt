package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

class TestContainerFetch : DescribeSpec({

	describe("compute container status") {

		it("names a download in progress, including how much has arrived") {
			val status = ContainerFetch.parse("""
				{"state":"downloading","bytes":3221225472,"total":47244640256,"error":""}
			""".trimIndent())
			val text = ContainerFetch.blockMessage(status, containerExists = false)
			text!!.shouldContain("still downloading")
			text.shouldContain("3 GiB of 44 GiB")
			text.shouldContain("Jobs cannot start")
			text.shouldNotContain("Watch it")
			text.shouldNotContain("fetch-status")
			text.shouldNotContain("{")
			val banner = ContainerFetch.banner(status, containerExists = false)
			banner!!.message.shouldContain("still downloading")
			banner.message.shouldNotContain("Watch it")
			banner.message.shouldNotContain("fetch-status")
			banner.bytes.shouldBe(3221225472)
			banner.total.shouldBe(47244640256)
		}

		it("names a checksum in progress and keeps the amounts for the progress bar") {
			val status = ContainerFetch.parse("""
				{"state":"verifying","bytes":12478251008,"total":46942507008,"error":""}
			""".trimIndent())
			val text = ContainerFetch.blockMessage(status, containerExists = false)
			text!!.shouldContain("being checked")
			text.shouldContain("11.6 GiB of 43.7 GiB")
			text.shouldNotContain("download finished")
			val banner = ContainerFetch.banner(status, containerExists = false)
			banner!!.state.shouldBe("verifying")
			banner.bytes.shouldBe(12478251008)
			banner.total.shouldBe(46942507008)
			banner.message.shouldContain("being checked")
		}

		it("names a failed download instead of calling it a download in progress") {
			val status = ContainerFetch.Status("failed", error = "connection reset")
			val text = ContainerFetch.blockMessage(status, containerExists = false)
			text!!.shouldContain("download failed: connection reset")
			text.shouldContain("nextpyp fetch-containers")
		}

		it("stays quiet once the container file is verified") {
			ContainerFetch.blockMessage(ContainerFetch.Status("verified"), containerExists = true).shouldBe(null)
			ContainerFetch.blockMessage(null, containerExists = true).shouldBe(null)
		}

		it("lets jobs start while the next container downloads beside a working one") {
			ContainerFetch.blockMessage(ContainerFetch.Status("downloading"), containerExists = true).shouldBe(null)
			ContainerFetch.blockMessage(ContainerFetch.Status("verifying"), containerExists = true).shouldBe(null)
			ContainerFetch.blockMessage(ContainerFetch.Status("failed", error = "stale"), containerExists = true).shouldBe(null)
		}

		it("tells the banner that jobs keep running while the next container arrives") {
			val banner = ContainerFetch.banner(ContainerFetch.Status("downloading"), containerExists = true)
			banner!!.message.shouldContain("keep using the installed one")
			banner.message.shouldNotContain("cannot start")
		}

		it("blocks jobs only while no container is installed") {
			val text = ContainerFetch.blockMessage(ContainerFetch.Status("downloading"), containerExists = false)
			text!!.shouldContain("still downloading")
		}
	}
})
