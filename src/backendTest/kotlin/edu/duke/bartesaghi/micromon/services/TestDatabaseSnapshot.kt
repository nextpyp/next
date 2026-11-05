package edu.duke.bartesaghi.micromon.services

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

class TestDatabaseSnapshot : DescribeSpec({

	describe("database snapshot report") {

		it("formats a kibibyte count as gibibytes") {
			DatabaseSnapshot.formatGib(1024L * 1024L).shouldBe("1.0")
		}

		it("says when the copy would be instant") {
			DatabaseSnapshotReport("12.0", true).sentence()
				.shouldBe("Database: 12.0 GiB. A snapshot would be instant.")
			DatabaseSnapshotReport("12.0", false).sentence()
				.shouldBe("Database: 12.0 GiB. A snapshot would be a full copy.")
		}
	}
})
