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

		it("still blocks while a partial file is on disk") {
			val text = ContainerFetch.blockMessage(ContainerFetch.Status("downloading"), containerExists = true)
			text!!.shouldContain("still downloading")
		}
	}
})
