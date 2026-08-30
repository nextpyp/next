package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Paths


class TestSvaParticleClassFilter : FunSpec({

	test("filters a txt table with a class header") {
		val text = """
			particle	x	y	z	class
			p1	1	2	3	1
			p2	4	5	6	2
			p3	7	8	9	1
			p4	0	0	0	3
		""".trimIndent()
		val parsed = SvaParticleClassFilter.parse(text)
		parsed.countsByClass() shouldBe mapOf(1 to 2, 2 to 1, 3 to 1)
		val filtered = parsed.filter(setOf(1, 3))
		filtered.lines().filter { it.startsWith("p") } shouldBe listOf(
			"p1	1	2	3	1",
			"p3	7	8	9	1",
			"p4	0	0	0	3"
		)
		parsed.selectedCount(setOf(1, 3)) shouldBe 3
	}

	test("converts 0-indexed class numbers to 1-indexed") {
		val text = """
			name class
			a 0
			b 1
			c 0
		""".trimIndent()
		val parsed = SvaParticleClassFilter.parse(text)
		parsed.countsByClass() shouldBe mapOf(1 to 2, 2 to 1)
		parsed.filter(setOf(1)).lines().filter { it.startsWith("a") || it.startsWith("c") }.size shouldBe 2
	}

	test("detects a dense integer class column without a header") {
		val text = """
			10.0 20.0 30.0 1
			11.0 21.0 31.0 2
			12.0 22.0 32.0 1
			13.0 23.0 33.0 2
		""".trimIndent()
		val parsed = SvaParticleClassFilter.parse(text)
		parsed.countsByClass() shouldBe mapOf(1 to 2, 2 to 2)
		parsed.filter(setOf(2)).lines().filter { it.isNotBlank() }.size shouldBe 2
	}

	test("filters Relion star particle rows by rlnClassNumber") {
		val text = """
			data_optics

			loop_
			_rlnOpticsGroup #1
			1

			data_particles

			loop_
			_rlnCoordinateX #1
			_rlnClassNumber #2
			10.0 1
			20.0 2
			30.0 1
		""".trimIndent()
		val parsed = SvaParticleClassFilter.parse(text)
		parsed.kind shouldBe SvaParticleClassFilter.Kind.Star
		parsed.countsByClass() shouldBe mapOf(1 to 2, 2 to 1)
		val filtered = parsed.filter(setOf(1))
		filtered.contains("20.0 2") shouldBe false
		filtered.contains("10.0 1") shouldBe true
		filtered.contains("data_optics") shouldBe true
	}

	test("scores class-named files higher") {
		val parsed = SvaParticleClassFilter.parse(
			"""
			class
			1
			2
			""".trimIndent()
		)
		val classScore = SvaParticleClassFilter.scoreCandidate(Paths.get("particles_class_assignment.txt"), parsed)
		val otherScore = SvaParticleClassFilter.scoreCandidate(Paths.get("notes.txt"), parsed)
		(classScore > otherScore) shouldBe true
	}

	test("prefers iteration class lists over refined_classes") {
		val iteration = SvaParticleClassFilter.nameScore("dataset_iteration_003_classes.txt")
		val refined = SvaParticleClassFilter.nameScore("dataset_refined_classes.txt")
		(iteration > refined) shouldBe true
	}

	test("reads 0-based cutOffset as 1-based class numbers") {
		val header = (listOf("number") + (1..30).map { "c$it" } + listOf("cutOffset", "filename")).joinToString("\t")
		val zeros = (1..30).joinToString("\t") { "0" }
		val text = """
			$header
			1	$zeros	0	a.rec
			2	$zeros	9	b.rec
			3	$zeros	1	c.rec
		""".trimIndent()
		val parsed = SvaParticleClassFilter.parse(text)
		parsed.countsByClass() shouldBe mapOf(1 to 1, 10 to 1, 2 to 1)
	}
})
