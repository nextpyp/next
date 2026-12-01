package edu.duke.bartesaghi.micromon.jobs

import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job as CoroutineJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap


class TestResumeAfterRestart : DescribeSpec({

	describe("launchEachIsolated (issue 122)") {

		it("resumes the other projects when one fails, even in a scope with a plain Job") {

			// a plain Job: an uncaught failure would cancel the scope and every other launch
			val scope = CoroutineScope(CoroutineJob() + Dispatchers.Default)
			val resumed = ConcurrentHashMap.newKeySet<String>()
			val failed = ConcurrentHashMap.newKeySet<String>()

			val launched = JobRunner.launchEachIsolated(
				scope,
				listOf("p1", "p2", "p3"),
				onError = { item, _ -> failed.add(item) }
			) { item ->
				if (item == "p2") {
					throw IllegalStateException("no such project")
				}
				resumed.add(item)
			}
			runBlocking { launched.joinAll() }

			resumed shouldBe setOf("p1", "p3")
			failed shouldBe setOf("p2")
			scope.isActive shouldBe true
		}

		it("launches nothing without projects") {
			val scope = CoroutineScope(CoroutineJob() + Dispatchers.Default)
			JobRunner.launchEachIsolated<String>(scope, emptyList(), onError = { _, _ -> }) { }
				.size shouldBe 0
		}
	}
})
