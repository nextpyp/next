package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain


class TestDedupeFlatTomlKeys : FunSpec({

	test("keeps last duplicate assignment") {
		val dirty = """
			data_path = "/a"
			movie_mdoc_prefix = true
			movie_source = "mdoc"
			movie_mdoc_prefix = false
		""".trimIndent()
		val clean = dirty.dedupeFlatTomlKeys()
		clean.lines().count { it.startsWith("movie_mdoc_prefix") } shouldBe 1
		clean shouldBe """
			data_path = "/a"
			movie_mdoc_prefix = false
			movie_source = "mdoc"
		""".trimIndent()
		// must be parseable as unique-key TOML
		clean.shouldNotContain("movie_mdoc_prefix = true")
	}

	test("toToml does not emit duplicate keys when Args list is duplicated") {
		val arg = MicromonArgs.movieMdocPrefix
		val args = Args.from(listOf(arg, arg))
		val values = ArgValues(args)
		values[arg] = false
		val toml = values.toToml()
		toml.lines().count { it.startsWith("movie_mdoc_prefix") } shouldBe 1
	}
})
