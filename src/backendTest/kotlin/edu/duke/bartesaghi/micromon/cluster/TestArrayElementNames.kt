package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe


@EnabledIf(RuntimeEnvironment.Host::class)
class TestArrayElementNames : DescribeSpec({

	// the shape pyp submits, trimmed from commands-grid-*.sh scripts on this cluster: one line of a
	// swarm file, wrapped in bash, wrapped in the container launch
	fun pypCommand(vararg args: String) =
		"""singularity --quiet exec --no-home --bind="/nfs/bartesaghilab" "/nfs/bartesaghilab/www/files/pyp/pyp.sif" """ +
			"""/bin/bash -c "cd '/nfs/project/swarm'; export cspswarm=cspswarm; """ +
			"""/opt/pyp/bin/run/pyp ${args.joinToString(" ")} --path '/nfs/project' 2>&1 | tee '../log/out.log'""""

	// the merge command pyp appends to every batch of a bundled csp array, which works on no one file
	val localMerge = pypCommand(
		"--stacks_files stacks.txt",
		"--par_files pars.txt",
		"--output_basename \$OUTPUT_BASENAME",
	)

	describe("naming an array's elements") {

		it("reads the tilt-series each element was given") {
			val commands = CommandsGrid(listOf(
				listOf(pypCommand("--file 'TS_01'")),
				listOf(pypCommand("--file 'TS_02'")),
			))
			commands.arrayElementNames() shouldBe listOf(
				listOf("TS_01"),
				listOf("TS_02"),
			)
		}

		it("drops the folder a micrograph was named under") {
			// preprocessing blocks pass the file as it sits under the project, refinement blocks by name
			val commands = CommandsGrid(listOf(
				listOf(pypCommand("--file 'raw/14sep05c_00024sq_00003hl_00002es.frames'")),
			))
			commands.arrayElementNames() shouldBe listOf(
				listOf("14sep05c_00024sq_00003hl_00002es.frames"),
			)
		}

		it("names every file of a bundled element") {
			// with a bundle size above one, an element works through several files in sequence
			val commands = CommandsGrid(listOf(
				listOf(
					pypCommand("--file 'TS_01'"),
					pypCommand("--file 'TS_02'"),
					localMerge,
				),
			))
			commands.arrayElementNames() shouldBe listOf(
				listOf("TS_01", "TS_02"),
			)
		}

		it("names an element once however many of its commands say the same file") {
			val commands = CommandsGrid(listOf(
				listOf(
					pypCommand("--file 'TS_01'"),
					pypCommand("--file 'TS_01'"),
				),
			))
			commands.arrayElementNames() shouldBe listOf(listOf("TS_01"))
		}

		it("leaves an element that works on no one file unnamed") {
			// eg a class merge or a refinement iteration, whose elements are not files at all
			val commands = CommandsGrid(listOf(
				listOf(pypCommand("--iter 4", "--classId 1")),
				listOf(localMerge),
			))
			commands.arrayElementNames() shouldBe listOf(emptyList(), emptyList())
		}

		it("does not take another argument ending in -files for the file") {
			CommandsGrid(listOf(listOf(localMerge))).arrayElementsAreNamed() shouldBe false
		}

		it("has nothing to say about a session's array") {
			// one command that picks its own line out of the swarm file at run time, so the names are in
			// that file rather than here
			val commands = CommandsScript(
				commands = listOf(
					"""eval `cat 'pre_process.swarm' | awk -v line=${'$'}SLURM_ARRAY_TASK_ID '{if (NR == line) print ${'$'}0}'`"""
				),
				params = null,
				arraySize = 240,
			)
			commands.arrayElementNames() shouldBe emptyList()
			commands.arrayElementsAreNamed() shouldBe false
		}

		it("has nothing to say about a job whose commands file is gone") {
			val commands = CommandsArchived(
				commandType = CommandsGrid.ID,
				arraySize = 240,
				bundleSize = null,
				representativeCommand = "(commands file missing)",
				params = null,
			)
			commands.arrayElementNames() shouldBe emptyList()
			commands.arrayElementsAreNamed() shouldBe false
		}

		it("answers whether searching by name can work from the first element alone") {
			CommandsGrid(listOf(listOf(pypCommand("--file 'TS_01'")))).arrayElementsAreNamed() shouldBe true
			CommandsGrid(listOf(listOf(pypCommand("--iter 4")))).arrayElementsAreNamed() shouldBe false
			CommandsGrid(emptyList()).arrayElementsAreNamed() shouldBe false
		}
	}
})
