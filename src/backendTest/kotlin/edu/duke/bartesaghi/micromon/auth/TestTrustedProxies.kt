package edu.duke.bartesaghi.micromon.auth

import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.matchers.shouldBe


@EnabledIf(RuntimeEnvironment.Host::class)
class TestTrustedProxies : DescribeSpec({

	describe("trusted proxy peers") {

		it("allows loopback and a matching CIDR") {
			val trusted = listOf("127.0.0.1", "::1", "10.1.2.0/24")
			TrustedProxies.allows("127.0.0.1", trusted) shouldBe true
			TrustedProxies.allows("::1", trusted) shouldBe true
			TrustedProxies.allows("10.1.2.15", trusted) shouldBe true
			TrustedProxies.allows("::ffff:10.1.2.15", trusted) shouldBe true
		}

		it("rejects an address that is not listed") {
			val trusted = listOf("127.0.0.1", "::1")
			TrustedProxies.allows("10.9.8.7", trusted) shouldBe false
			TrustedProxies.allows(null, trusted) shouldBe false
			TrustedProxies.allows("10.1.3.1", listOf("10.1.2.0/24")) shouldBe false
		}
	}
})
