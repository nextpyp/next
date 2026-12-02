package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cluster.slurm.TemplateEngine
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files


/**
 * Stockholm 2026: the Session 3 workflows asked for cpu-amd.peb, which the workshop site did not have,
 * and participants only saw "Internal Error".
 */
class TestMissingTemplate : FunSpec({

	val dir = Files.createTempDirectory("nextpyp-templates")
	Files.writeString(dir.resolve("default.peb"), """
		#---
		title = "Default"
		#---
		#!/bin/bash
	""".trimIndent())
	Files.writeString(dir.resolve("gpu-a6000.peb"), """
		#---
		title = "NVIDIA A6000 Ada"
		#---
		#!/bin/bash
	""".trimIndent())

	val slurm = Config("""
		[web]
		localDir = "/tmp/local"
		sharedDir = "/tmp/shared"
		sharedExecDir = "/tmp/exec"

		[pyp]
		scratch = "/tmp/scratch"

		[slurm]
		host = "login.example"
		templatesDir = "$dir"
	""".trimIndent()).slurm!!

	afterSpec {
		dir.toFile().deleteRecursively()
	}

	test("an existing template loads") {
		TemplateEngine(slurm).templateOrThrow("gpu-a6000.peb").relPath.toString() shouldBe "gpu-a6000.peb"
		TemplateEngine(slurm).templateOrThrow(null).relPath.toString() shouldBe "default.peb"
	}

	test("a missing template names itself and the templates the site has") {
		val ex = shouldThrow<ClusterJob.ValidationFailedException> {
			TemplateEngine(slurm).templateOrThrow("cpu-amd.peb")
		}
		ex.reason shouldContain "The cluster template cpu-amd.peb does not exist on this site."
		ex.reason shouldContain "Resources tab"
		ex.reason shouldContain "Default (default.peb), NVIDIA A6000 Ada (gpu-a6000.peb)"
	}

	test("a path outside the templates folder is refused the same way") {
		val ex = shouldThrow<ClusterJob.ValidationFailedException> {
			TemplateEngine(slurm).templateOrThrow("../secret.peb")
		}
		ex.reason shouldContain "does not exist on this site"
		ex.reason shouldNotContain dir.toString()
	}
})
