package edu.duke.bartesaghi.micromon.sessions

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestSessionListStats : FunSpec({

	test("round-trips through a Mongo document") {
		val stats = SessionListStats(
			numItems = 12,
			numFramesOrTilts = 480,
			recentDataId = "mic-9"
		)
		val restored = SessionListStats.fromDoc(stats.toDoc())
		restored shouldBe stats
	}

	test("empty stats omit the recent id") {
		val doc = SessionListStats.empty().toDoc()
		doc.containsKey("recentDataId") shouldBe false
		SessionListStats.fromDoc(doc) shouldBe SessionListStats.empty()
	}
})
