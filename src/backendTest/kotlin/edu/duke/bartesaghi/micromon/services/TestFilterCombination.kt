package edu.duke.bartesaghi.micromon.services

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kvision.remote.ServiceException


class TestFilterCombination : FunSpec({

	fun filter(name: String, tables: List<String> = emptyList(), plots: List<String> = emptyList()) =
		PreprocessingFilter(
			name = name,
			ranges = emptyList(),
			excludedIds = emptyList(),
			tableFilterNames = tables,
			plotFilterNames = plots,
		)

	test("intersects every table and lasso member") {
		val combo = filter("keep-both", tables = listOf("ctf", "motion"), plots = listOf("lasso-a"))
		val ids = resolveCombinationIds(
			combo,
			availableTables = setOf("ctf", "motion"),
			availablePlots = setOf("lasso-a"),
			resolveTable = { name ->
				when (name) {
					"ctf" -> listOf("m1", "m2", "m3")
					"motion" -> listOf("m2", "m3", "m4")
					else -> emptyList()
				}
			},
			resolvePlot = { listOf("m1", "m3", "m5") },
		)
		ids.toSet() shouldBe setOf("m3")
	}

	test("keeps a table name plain and marks lasso and combination values") {
		encodeFilterChoice(PreprocessingFilterType.TABLE, "good ctf") shouldBe "good ctf"
		encodeFilterChoice(PreprocessingFilterType.PLOT, "tight cluster") shouldBe "PLOT\u001ftight cluster"
		encodeFilterChoice(PreprocessingFilterType.COMBO, "ctf and cluster") shouldBe "COMBO\u001fctf and cluster"
		parseFilterChoice("good ctf") shouldBe FilterChoice("good ctf", PreprocessingFilterType.TABLE)
		parseFilterChoice("PLOT\u001ftight cluster") shouldBe FilterChoice("tight cluster", PreprocessingFilterType.PLOT)
		parseFilterChoice("COMBO\u001fctf and cluster") shouldBe FilterChoice("ctf and cluster", PreprocessingFilterType.COMBO)
		parseFilterChoice(null) shouldBe null
		parseFilterChoice(NoneFilterOption) shouldBe null
	}

	test("reports a missing member instead of dropping it") {
		val combo = filter("broken", tables = listOf("ctf"), plots = listOf("gone"))
		val error = shouldThrow<ServiceException> {
			resolveCombinationIds(
				combo,
				availableTables = setOf("ctf"),
				availablePlots = emptySet(),
				resolveTable = { listOf("m1") },
				resolvePlot = { emptyList() },
			)
		}
		error.message shouldBe "combination broken references missing lasso filter \"gone\""
	}
})
