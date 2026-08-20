package edu.duke.bartesaghi.micromon.mongo.migrations

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestRelionWarpResources : FunSpec({

	val renames = mapOf(
		"slurm_tasks" to "slurm_relion_tasks",
		"relion_refine_computation_j" to "slurm_relion_j"
	)

	test("renames legacy arg ids and leaves everything else alone") {
		val values = """
			|particle_rad = 65
			|slurm_tasks = 31
			|relion_refine_computation_j = 4
			|relion_refine_computation_pool = 10
		""".trimMargin()

		renameArgValues(values, renames) shouldBe """
			|particle_rad = 65
			|slurm_relion_tasks = 31
			|slurm_relion_j = 4
			|relion_refine_computation_pool = 10
		""".trimMargin()
	}

	test("reports no change when there is nothing to rename") {
		renameArgValues("slurm_relion_tasks = 31", renames) shouldBe null
	}

	test("keeps a value already saved under the new arg id") {
		val values = """
			|slurm_tasks = 31
			|slurm_relion_tasks = 64
		""".trimMargin()

		renameArgValues(values, renames) shouldBe null
	}
})
