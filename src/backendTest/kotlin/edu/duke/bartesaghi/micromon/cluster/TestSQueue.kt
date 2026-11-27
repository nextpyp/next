package edu.duke.bartesaghi.micromon.cluster.slurm

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe


class TestSQueue : FunSpec({

	test("parses a running job line") {
		val line = "12345|12345|pyp_cspswarm|ab690|RUNNING|bartesaghilab-gpu|None|gpu-01|00:12:03|02:00:00"
		val parsed = SQueue.parseLine(line)!!
		parsed.parentId shouldBe 12345L
		parsed.taskId shouldBe "12345"
		parsed.name shouldBe "pyp_cspswarm"
		parsed.user shouldBe "ab690"
		parsed.state shouldBe "RUNNING"
		parsed.partition shouldBe "bartesaghilab-gpu"
		parsed.reason.shouldBeNull()
		parsed.nodes shouldBe "gpu-01"
		parsed.timeUsed shouldBe "00:12:03"
		parsed.timeLimit shouldBe "02:00:00"
	}

	test("parses a pending job and keeps the wait reason") {
		val line = "99|99|pyp_launch|alice|PENDING|bartesaghilab-cpu|Resources|(null)|0:00|01:00:00"
		val parsed = SQueue.parseLine(line)!!
		parsed.state shouldBe "PENDING"
		parsed.reason shouldBe "Resources"
		parsed.nodes.shouldBeNull()
		SQueue.reasonDescription("Resources") shouldBe SQueue.JobReason.Resources.description
	}

	test("maps array task ids onto the parent job") {
		SQueue.parentIdFrom("123_4") shouldBe 123L
		SQueue.parentIdFrom("123") shouldBe 123L
		val line = "888|888_3|pyp_cspswarm|bob|RUNNING|gpu|None|n1|00:01:00|04:00:00"
		val parsed = SQueue.parseLine(line)!!
		parsed.parentId shouldBe 888L
		parsed.taskId shouldBe "888_3"
	}

	test("skips invalid-id and short lines") {
		SQueue.parseLine("") shouldBe null
		SQueue.parseLine("slurm_load_jobs error: Invalid job id specified") shouldBe null
		SQueue.parseLine("not-a-job") shouldBe null
	}

	test("keeps job lines that share a chunk with an invalid-id error") {
		val chunk = """
			10|10|pyp_launch|ab690|RUNNING|cpu|None|n1|00:01:00|01:00:00
			slurm_load_jobs error: Invalid job id specified
			9294611|9294611|pyp_relion_refine|ab690|PENDING|bartesaghilab-a6000|Resources||0:00|1-00:00:00
		""".trimIndent()
		val jobs = SQueue.aggregate(SQueue.parseLines(listOf(chunk)))
		jobs.size shouldBe 2
		jobs shouldContainKey 10L
		jobs shouldContainKey 9294611L
		jobs.getValue(9294611L).state shouldBe "PENDING"
		jobs.getValue(9294611L).reason shouldBe "Resources"
		jobs.getValue(9294611L).nodes.shouldBeNull()
	}

	test("aggregates array tasks onto one parent row and prefers RUNNING") {
		val lines = SQueue.parseLines(listOf(
			"10|10_1|pyp_cspswarm|ab690|PENDING|gpu|Resources|(null)|0:00|02:00:00",
			"10|10_2|pyp_cspswarm|ab690|RUNNING|gpu|None|gpu-02|00:05:00|02:00:00",
			"11|11|pyp_launch|ab690|PENDING|cpu|Priority|(null)|0:00|00:30:00"
		))
		val jobs = SQueue.aggregate(lines)
		jobs.size shouldBe 2
		jobs shouldContainKey 10L
		jobs.getValue(10L).state shouldBe "RUNNING"
		jobs.getValue(10L).nodes shouldBe "gpu-02"
		jobs.getValue(11L).state shouldBe "PENDING"
		jobs.getValue(11L).reason shouldBe "Priority"
	}

	test("preferredState ranks running ahead of pending") {
		SQueue.preferredState(listOf("PENDING", "RUNNING")) shouldBe "RUNNING"
		SQueue.preferredState(listOf("PENDING")) shouldBe "PENDING"
		SQueue.preferredState(listOf("CONFIGURING", "PENDING")) shouldBe "CONFIGURING"
	}
})


class TestSlurmQueue : FunSpec({

	test("user queue lists only the jobs that user owns") {
		// job to the user who owns its project or session
		val jobs = listOf("mine" to "alice", "theirs" to "bob", "shared with me" to "bob", "also mine" to "alice")
		SlurmQueue.filterOwned(jobs, "alice") { it.second }.map { it.first } shouldBe listOf("mine", "also mine")
	}

	test("user queue omits jobs with no known owner") {
		val jobs = listOf<Pair<String,String?>>("mine" to "alice", "orphan" to null)
		SlurmQueue.filterOwned(jobs, "alice") { it.second }.map { it.first } shouldBe listOf("mine")
	}

	test("queue omits jobs slurm has no record of") {
		val listed = SQueue.aggregate(SQueue.parseLines(listOf(
			"10|10|pyp_cspswarm|ab690|RUNNING|gpu|None|gpu-02|00:05:00|02:00:00"
		)))
		// 11 finished without anything recording an ending, and the third job never reached the cluster
		val candidates = listOf(10L, 11L, null)
		val paired = SlurmQueue.pairWithListed(candidates, { it }, listed)
		paired.map { it.first } shouldBe listOf(10L)
		paired.single().second.state shouldBe "RUNNING"
	}
})
