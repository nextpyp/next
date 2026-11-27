package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.TomlParseException
import edu.duke.bartesaghi.micromon.pyp.Arg
import edu.duke.bartesaghi.micromon.pyp.ArgType
import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.capMemoryPerThread
import edu.duke.bartesaghi.micromon.pyp.capThreads
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain


class TestResourceCap : FunSpec({

	fun request(vararg pairs: Pair<String?,String>) =
		ResourceRequest.parse(pairs.toList())

	fun cpus(n: Int) = "cpus-per-task" to "$n"
	fun mem(value: String) = "mem" to value
	fun gres(value: String) = "gres" to value


	context("reading a request") {

		test("a job with no resource arguments holds one core") {
			request() shouldBe ResourceRequest(cpus = 1, gpus = 0)
		}

		test("cores and gpus") {
			request(cpus(8), "mem" to "32G", "time" to "2:00:00") shouldBe ResourceRequest(8, 0, 32*1024)
			request(cpus(4), gres("gpu")) shouldBe ResourceRequest(4, 1)
			request(cpus(4), gres("gpu:2")) shouldBe ResourceRequest(4, 2)
			request(cpus(4), gres("gpu:a100:2")) shouldBe ResourceRequest(4, 2)
			request(gres("tmpfs:10G,gpu:1")) shouldBe ResourceRequest(1, 1)
			request(gres("tmpfs:10G")) shouldBe ResourceRequest(1, 0)
		}

		test("memory") {
			request(mem("32G")).memMiB shouldBe 32*1024L
			request(mem("32g")).memMiB shouldBe 32*1024L
			request(mem("500M")).memMiB shouldBe 500L
			request(mem("2048")).memMiB shouldBe 2048L
			request(mem("1T")).memMiB shouldBe 1024*1024L
			request(mem("0G")).memMiB shouldBe 0L
			request(cpus(4), "nodes" to "2", mem("16G")).memMiB shouldBe 32*1024L
			request().memMiB.shouldBeNull()
		}

		test("multi-node jobs count every node") {
			request(cpus(16), "nodes" to "2", gres("gpu:1")) shouldBe ResourceRequest(32, 2)
			request(cpus(2), "ntasks" to "6") shouldBe ResourceRequest(12, 0)
			request(cpus(4), "nodes" to "2", "ntasks-per-node" to "3") shouldBe ResourceRequest(24, 0)
		}

		test("an unreadable value is an error") {
			shouldThrow<IllegalArgumentException> { request("cpus-per-task" to "lots") }
			shouldThrow<IllegalArgumentException> { request("cpus-per-task" to "0") }
			shouldThrow<IllegalArgumentException> { request("nodes" to "two") }
			shouldThrow<IllegalArgumentException> { request(gres("gpu:one")) }
			shouldThrow<IllegalArgumentException> { request(mem("lots")) }
			shouldThrow<IllegalArgumentException> { request(mem("-4G")) }
		}
	}


	context("refusing a job") {

		val cap = ResourceCap(maxCpus = 8, maxGpus = 1, maxCpusPerGpu = null)

		test("a job within the limits is accepted") {
			cap.problems(request(cpus(8), gres("gpu:1"))).shouldBeEmpty()
		}

		test("too many threads") {
			val problems = cap.problems(request(cpus(16)))
			problems shouldHaveSize 1
			problems[0] shouldBe "This job asks for 16 threads, but this site allows 8 per job. Lower the threads in the Resources tab."
		}

		test("too many gpus") {
			val problems = cap.problems(request(cpus(2), gres("gpu:2")))
			problems shouldHaveSize 1
			problems[0] shouldContain "This job asks for 2 GPUs, but this site allows 1 per job."
		}

		test("both at once") {
			cap.problems(request(cpus(16), gres("gpu:2"))) shouldHaveSize 2
		}

		test("0 gpus refuses gpu jobs and nothing else") {
			val noGpus = ResourceCap(maxCpus = null, maxGpus = 0, maxCpusPerGpu = null)
			noGpus.problems(request(cpus(64))).shouldBeEmpty()
			noGpus.problems(request(gres("gpu"))) shouldBe listOf(
				"This job asks for 1 GPU, but this site does not allow GPU jobs."
			)
		}
	}


	context("threads per gpu") {

		val cap = ResourceCap(maxCpus = null, maxGpus = null, maxCpusPerGpu = 12)

		test("scales with the gpus requested") {
			cap.problems(request(cpus(12), gres("gpu:1"))).shouldBeEmpty()
			cap.problems(request(cpus(24), gres("gpu:2"))).shouldBeEmpty()
			cap.problems(request(cpus(25), gres("gpu:2"))) shouldHaveSize 1
		}

		test("names the limit") {
			cap.problems(request(cpus(16), gres("gpu:1"))) shouldBe listOf(
				"This job uses 1 GPU and asks for 16 threads, but this site allows 12 threads per GPU." +
				" Lower the threads in the Resources tab."
			)
		}

		test("does not apply to cpu jobs") {
			cap.problems(request(cpus(64))).shouldBeEmpty()
		}
	}


	context("memory per thread") {

		val cap = ResourceCap(maxCpus = null, maxGpus = null, maxCpusPerGpu = null, maxMemoryGiBPerCpu = 8)

		test("scales with the threads requested") {
			cap.problems(request(cpus(4), mem("32G"))).shouldBeEmpty()
			cap.problems(request(cpus(4), mem("33G"))) shouldHaveSize 1
			cap.problems(request(cpus(1), mem("8G"))).shouldBeEmpty()
		}

		test("names the limit") {
			cap.problems(request(cpus(4), mem("64G"))) shouldBe listOf(
				"This job asks for 64 GB of memory for 4 threads, but this site allows 8 GB per thread." +
				" Lower the memory per thread in the Resources tab."
			)
		}

		test("all the memory of a node is refused") {
			cap.problems(request(cpus(4), mem("0G"))) shouldHaveSize 1
			cap.problems(request(cpus(4), mem("0G")))[0] shouldContain "all the memory of a node"
		}

		test("a job that does not say how much memory is not limited") {
			cap.problems(request(cpus(4))).shouldBeEmpty()
		}

		test("does not throttle arrays") {
			cap.throttle(request(cpus(4), mem("32G")), arraySize = 100, requested = null).shouldBeNull()
		}
	}


	context("array throttle") {

		val cap = ResourceCap(maxCpus = 8, maxGpus = 2, maxCpusPerGpu = null)

		test("an array that fits runs all at once") {
			cap.throttle(request(cpus(2)), arraySize = 4, requested = null).shouldBeNull()
		}

		test("an array that does not fit is limited by cores") {
			cap.throttle(request(cpus(2)), arraySize = 100, requested = null) shouldBe 4
			cap.throttle(request(cpus(3)), arraySize = 100, requested = null) shouldBe 2
		}

		test("and by gpus") {
			cap.throttle(request(cpus(1), gres("gpu:1")), arraySize = 100, requested = null) shouldBe 2
		}

		test("a smaller limit the job asked for is kept") {
			cap.throttle(request(cpus(2)), arraySize = 100, requested = 3) shouldBe 3
		}

		test("a larger limit the job asked for is lowered") {
			cap.throttle(request(cpus(2)), arraySize = 100, requested = 50) shouldBe 4
		}

		test("a limit the job asked for that is not a limit is ignored") {
			cap.throttle(request(cpus(2)), arraySize = 100, requested = 0) shouldBe 4
			cap.throttle(request(cpus(2)), arraySize = 3, requested = 10).shouldBeNull()
		}

		test("one element that takes the whole limit runs one at a time") {
			cap.throttle(request(cpus(8)), arraySize = 10, requested = null) shouldBe 1
		}

		test("threads per gpu alone does not throttle") {
			ResourceCap(maxCpus = null, maxGpus = null, maxCpusPerGpu = 4)
				.throttle(request(cpus(4), gres("gpu:1")), arraySize = 100, requested = 7) shouldBe 7
		}
	}


	context("form") {

		fun arg(argId: String, max: Double? = null) =
			Arg(groupId = "slurm", argId = argId, name = argId, description = "", type = ArgType.TInt(), max = max)

		test("memory per thread fields stop at the limit") {
			val args = Args.from(listOf(
				arg("memory_per_task"),
				arg("launch_memory_per_task"),
				arg("tasks"),
			)).capMemoryPerThread(8)
			args.arg("slurm", "memory_per_task")?.max shouldBe 8.0
			args.arg("slurm", "launch_memory_per_task")?.max shouldBe 8.0
			args.arg("slurm", "tasks")?.max.shouldBeNull()
		}

		test("thread fields stop at the limit") {
			val args = Args.from(listOf(
				arg("tasks"),
				arg("merge_tasks", max = 4.0),
				arg("memory_per_task"),
			)).capThreads(8)
			args.arg("slurm", "tasks")?.max shouldBe 8.0
			args.arg("slurm", "merge_tasks")?.max shouldBe 4.0
			args.arg("slurm", "memory_per_task")?.max.shouldBeNull()
		}
	}


	context("config") {

		val base = """
			[pyp]
			scratch = "/tmp/scratch"

			[web]
			localDir = "/tmp/local"
			sharedDir = "/tmp/shared"
			sharedExecDir = "/tmp/exec"
		""".trimIndent()

		fun config(extra: String = "") =
			Config("$base\n$extra")

		test("absent keys are no limit") {
			val web = config().web
			web.maxCpusPerJob.shouldBeNull()
			web.maxGpusPerJob.shouldBeNull()
			web.maxCpusPerGpu.shouldBeNull()
			ResourceCap.from(web).shouldBeNull()
			config().resourceCapWarnings().shouldBeEmpty()
		}

		test("values are read") {
			val web = config("maxCpusPerJob = 64\nmaxGpusPerJob = 0\nmaxCpusPerGpu = 12\nmaxMemoryGiBPerCpu = 8").web
			ResourceCap.from(web) shouldBe ResourceCap(64, 0, 12, 8)
			ResourceCap.from(config("maxMemoryGiBPerCpu = 8").web) shouldBe ResourceCap(null, null, null, 8)
		}

		test("out-of-range values are refused") {
			shouldThrow<TomlParseException> { config("maxCpusPerJob = 0") }
				.message shouldContain "web.maxCpusPerJob must be at least 1"
			shouldThrow<TomlParseException> { config("maxGpusPerJob = -1") }
			shouldThrow<TomlParseException> { config("maxCpusPerGpu = 0") }
			shouldThrow<TomlParseException> { config("maxMemoryGiBPerCpu = 0") }
			shouldThrow<TomlParseException> { config("maxCpusPerJob = \"lots\"") }
				.message shouldContain "whole number"
		}

		test("a per-job limit that is not a per-user total is called out") {
			config("maxCpusPerJob = 8").resourceCapWarnings() shouldHaveSize 2
			config("maxCpusPerJob = 8\nmaxProjectsPerUser = 1\nallowParallelJobRuns = false")
				.resourceCapWarnings() shouldHaveSize 1  // still standalone
		}
	}
})
