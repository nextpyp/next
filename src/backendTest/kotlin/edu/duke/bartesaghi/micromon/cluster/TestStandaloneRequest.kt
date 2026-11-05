package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cluster.standalone.StandaloneRequest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain


class TestStandaloneRequest : FunSpec({

	val machine = Config.Standalone(availableCpus = 8, availableMemoryGiB = 64, availableGpus = 2)
	val noGpus = Config.Standalone(availableCpus = 8, availableMemoryGiB = 64, availableGpus = 0)

	fun args(vararg pairs: Pair<String?,String>) =
		pairs.toList()

	fun parse(vararg pairs: Pair<String?,String>): StandaloneRequest {
		val warnings = ArrayList<String>()
		return StandaloneRequest.parse(args(*pairs)) { warnings.add(it) }
	}

	test("reads cpus, memory, and gpus") {
		val r = parse("cpus-per-task" to "4", "mem" to "16G", "gres" to "gpu:1")
		r shouldBe StandaloneRequest(numCpus = 4, memGiB = 16, numGpus = 1)
	}

	test("a job with no resource arguments asks for nothing") {
		parse() shouldBe StandaloneRequest(null, null, null)
		parse().overCapacity(noGpus).shouldBeEmpty()
	}

	test("an unreadable value is reported and leaves that resource unconstrained") {
		val warnings = ArrayList<String>()
		val r = StandaloneRequest.parse(args("cpus-per-task" to "lots", "mem" to "500M")) { warnings.add(it) }
		r shouldBe StandaloneRequest(null, null, null)
		warnings shouldHaveSize 2
	}

	test("a malformed gres is an error") {
		shouldThrow<IllegalArgumentException> {
			parse("gres" to "gpu:one")
		}
	}

	test("a request that fits is accepted") {
		parse("cpus-per-task" to "8", "mem" to "64G", "gres" to "gpu:2")
			.overCapacity(machine).shouldBeEmpty()
	}

	test("a gpu request on a machine that counted none names the fix") {
		val problems = parse("gres" to "gpu:1").overCapacity(noGpus)
		problems shouldHaveSize 1
		problems[0] shouldContain "This job asks for 1 GPU, but this standalone instance has 0."
		problems[0] shouldContain "PYP_NV=true"
		problems[0] shouldContain "availableGpus"
	}

	test("more gpus than the machine has is refused without the PYP_NV hint") {
		val problems = parse("gres" to "gpu:4").overCapacity(machine)
		problems shouldHaveSize 1
		problems[0] shouldContain "This job asks for 4 GPUs, but this standalone instance has 2."
		problems[0] shouldContain "raise availableGpus"
	}

	test("every oversized resource is named") {
		val problems = parse("cpus-per-task" to "16", "mem" to "128G", "gres" to "gpu:3").overCapacity(machine)
		problems shouldHaveSize 3
		problems[0] shouldContain "16 CPUs, but this standalone instance has 8"
		problems[1] shouldContain "128 GiB of memory, but this standalone instance has 64 GiB"
		problems[2] shouldContain "3 GPUs, but this standalone instance has 2"
	}
})
