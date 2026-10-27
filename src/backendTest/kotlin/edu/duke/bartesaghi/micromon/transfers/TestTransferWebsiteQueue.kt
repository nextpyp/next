package edu.duke.bartesaghi.micromon.transfers

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking


class TestTransferWebsiteQueue : FunSpec({

	test("a second transfer stays queued until the first website step finishes") {
		runBlocking {
			val queue = WebsiteWorkQueue()
			val order = mutableListOf<String>()
			val firstInside = CompletableDeferred<Unit>()
			val releaseFirst = CompletableDeferred<Unit>()
			val secondQueued = CompletableDeferred<Unit>()

			val first = launch {
				queue.run(
					markWaiting = { order += "first-queued" },
					stillActive = { true }
				) {
					order += "first-start"
					firstInside.complete(Unit)
					releaseFirst.await()
					order += "first-end"
				}
			}
			firstInside.await()

			val second = launch {
				queue.run(
					markWaiting = {
						order += "second-queued"
						secondQueued.complete(Unit)
					},
					stillActive = { true }
				) {
					order += "second-start"
				}
			}
			secondQueued.await()
			order shouldBe listOf("first-start", "second-queued")

			releaseFirst.complete(Unit)
			first.join()
			second.join()
			order shouldBe listOf("first-start", "second-queued", "first-end", "second-start")
		}
	}

	test("waiters run in arrival order") {
		runBlocking {
			val queue = WebsiteWorkQueue()
			val order = mutableListOf<String>()
			val firstInside = CompletableDeferred<Unit>()
			val releaseFirst = CompletableDeferred<Unit>()
			val secondQueued = CompletableDeferred<Unit>()
			val thirdQueued = CompletableDeferred<Unit>()

			val first = launch {
				queue.run(markWaiting = {}, stillActive = { true }) {
					order += "1"
					firstInside.complete(Unit)
					releaseFirst.await()
				}
			}
			firstInside.await()

			val second = launch {
				queue.run(
					markWaiting = { secondQueued.complete(Unit) },
					stillActive = { true }
				) { order += "2" }
			}
			secondQueued.await()

			val third = launch {
				queue.run(
					markWaiting = { thirdQueued.complete(Unit) },
					stillActive = { true }
				) { order += "3" }
			}
			thirdQueued.await()

			releaseFirst.complete(Unit)
			first.join()
			second.join()
			third.join()
			order shouldBe listOf("1", "2", "3")
		}
	}

	test("a transfer stopped while waiting does not run") {
		runBlocking {
			val queue = WebsiteWorkQueue()
			val firstInside = CompletableDeferred<Unit>()
			val releaseFirst = CompletableDeferred<Unit>()
			val secondQueued = CompletableDeferred<Unit>()
			var active = true
			var ran = false

			val first = launch {
				queue.run(markWaiting = {}, stillActive = { true }) {
					firstInside.complete(Unit)
					releaseFirst.await()
				}
			}
			firstInside.await()

			val second = launch {
				queue.run(
					markWaiting = { secondQueued.complete(Unit) },
					stillActive = { active }
				) {
					ran = true
				}
			}
			secondQueued.await()
			active = false
			releaseFirst.complete(Unit)
			first.join()
			second.join()
			ran shouldBe false
		}
	}
})
