package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain


class TestMoviePattern : FunSpec({

	test("movie2regex matches starred timestamp pattern from PYP") {
		val pattern = "TILTSERIES_SCANORD_ANGLE_*_*.*.*.tif"
		val name = "2Dvs3D_53-11_00001_-0.0_Jul31_16.50.54.tif"
		movie2regex(pattern).contains("\\_") shouldBe false
		val parsed = matchMovieFilename(pattern, name).shouldNotBeNull()
		parsed.series shouldBe "2Dvs3D_53-11"
		parsed.scanOrd shouldBe 1
		parsed.angle shouldBe -0.0
	}

	test("movie2regex default pattern matches tutorial filename") {
		val regex = Regex(movie2regex("TILTSERIES_SCANORD_ANGLE.tif"))
		val match = regex.matchEntire("TS_54_037_57.0.tif").shouldNotBeNull()
		val parsed = matchMovieFilename("TILTSERIES_SCANORD_ANGLE.tif", "TS_54_037_57.0.tif").shouldNotBeNull()
		parsed.series shouldBe "TS_54"
		parsed.scanOrd shouldBe 37
		parsed.angle shouldBe 57.0
		match.groupValues[1] shouldBe "TS_54"
	}

	test("movie2regex parses negative and zero angles") {
		val parsed = matchMovieFilename("TILTSERIES_SCANORD_ANGLE.tif", "TS_01_001_-0.0.tif").shouldNotBeNull()
		parsed.series shouldBe "TS_01"
		parsed.scanOrd shouldBe 1
		parsed.angle shouldBe -0.0
	}

	test("movie2regex keeps EER literal suffix") {
		val parsed = matchMovieFilename("TILTSERIES_SCANORD_ANGLE_EER.eer", "TS_12_008_42.0_EER.eer").shouldNotBeNull()
		parsed.series shouldBe "TS_12"
		parsed.scanOrd shouldBe 8
		parsed.angle shouldBe 42.0
	}

	test("preview groups files by TILTSERIES") {
		val files = listOf(
			"TS_54_037_57.0.tif",
			"TS_54_038_60.0.tif",
			"TS_01_001_-0.0.tif",
			"gain.tif"
		)
		val preview = previewMoviePattern(files, "TILTSERIES_SCANORD_ANGLE.tif")
		preview.groups shouldHaveSize 2
		preview.groups.map { it.series } shouldBe listOf("TS_01", "TS_54")
		preview.unmatched shouldBe listOf("gain.tif")
	}

	test("pieces round-trip the default pattern") {
		val pattern = "TILTSERIES_SCANORD_ANGLE.tif"
		moviePatternPiecesToString(parseMoviePatternPieces(pattern)) shouldBe pattern
	}

	test("parse and rebuild pattern parts") {
		val defaultParts = parseMoviePatternParts("TILTSERIES_SCANORD_ANGLE.tif")
		defaultParts.tokens shouldBe setOf(
			MoviePatternToken.TILTSERIES,
			MoviePatternToken.SCANORD,
			MoviePatternToken.ANGLE
		)
		defaultParts.middleLiteral shouldBe ""
		defaultParts.extension shouldBe "tif"
		rebuildMoviePattern(defaultParts) shouldBe "TILTSERIES_SCANORD_ANGLE.tif"

		val eerParts = parseMoviePatternParts("TILTSERIES_SCANORD_ANGLE_EER.eer")
		eerParts.middleLiteral shouldBe "_EER"
		rebuildMoviePattern(eerParts) shouldBe "TILTSERIES_SCANORD_ANGLE_EER.eer"

		val withoutSeries = withPatternToken(defaultParts, MoviePatternToken.TILTSERIES, enabled = false)
		rebuildMoviePattern(withoutSeries) shouldBe "SCANORD_ANGLE.tif"
		rebuildMoviePattern(withPatternToken(withoutSeries, MoviePatternToken.TILTSERIES, enabled = true)) shouldBe
			"TILTSERIES_SCANORD_ANGLE.tif"
	}

	test("split keeps floating-point angles together") {
		splitFilenameSegments("TS_54_037_57.0.tif").map { it.text } shouldBe listOf(
			"TS", "_", "54", "_", "037", "_", "57.0", ".", "tif"
		)
		splitFilenameSegments("TS_01_001_-0.0.tif").map { it.text } shouldBe listOf(
			"TS", "_", "01", "_", "001", "_", "-0.0", ".", "tif"
		)
		splitFilenameSegments("TS_12_008_42.0_EER.eer").map { it.text } shouldBe listOf(
			"TS", "_", "12", "_", "008", "_", "42.0", "_", "EER", ".", "eer"
		)
	}

	test("split treats brackets as delimiters around signed angles") {
		splitFilenameSegments("Position_1_002[-7.00]_EER.eer").map { it.text } shouldBe listOf(
			"Position", "_", "1", "_", "002", "[", "-7.00", "]", "_", "EER", ".", "eer"
		)
		splitFilenameSegments("TS_01_001(-0.0).tif").map { it.text } shouldBe listOf(
			"TS", "_", "01", "_", "001", "(", "-0.0", ")", ".", "tif"
		)
	}

	test("annotate bracketed angle builds a matching pattern") {
		val name = "Position_1_002[-7.00]_EER.eer"
		val segments = splitFilenameSegments(name)
		val series = segments.mapIndexedNotNull { index, segment ->
			index.takeIf { !segment.isDelimiter && (segment.text == "Position" || segment.text == "1") }
		}.toSet()
		val scan = segments.indexOfFirst { it.text == "002" }
		val angle = segments.indexOfFirst { it.text == "-7.00" }
		val ignore = setOf(segments.indexOfFirst { it.text == "EER" })
		val pattern = moviePatternFromLabeledSegments(name, series, scan, angle, ignore)
		pattern shouldBe "TILTSERIES_SCANORD[ANGLE]_*.eer"
		val parsed = matchMovieFilename(pattern, name).shouldNotBeNull()
		parsed.series shouldBe "Position_1"
		parsed.scanOrd shouldBe 2
		parsed.angle shouldBe -7.00
	}

	test("annotate consecutive series segments") {
		val name = "TS_54_037_57.0.tif"
		val segments = splitFilenameSegments(name)
		val series = segments.mapIndexedNotNull { index, segment ->
			index.takeIf { !segment.isDelimiter && (segment.text == "TS" || segment.text == "54") }
		}.toSet()
		val scan = segments.indexOfFirst { it.text == "037" }
		val angle = segments.indexOfFirst { it.text == "57.0" }
		val pattern = moviePatternFromLabeledSegments(name, series, scan, angle)
		pattern shouldBe "TILTSERIES_SCANORD_ANGLE.tif"
		val parsed = matchMovieFilename(pattern, name).shouldNotBeNull()
		parsed.series shouldBe "TS_54"
		parsed.scanOrd shouldBe 37
		parsed.angle shouldBe 57.0
	}

	test("annotate ignore becomes star") {
		val name = "TS_12_008_42.0_EER.eer"
		val segments = splitFilenameSegments(name)
		val series = segments.mapIndexedNotNull { index, segment ->
			index.takeIf { !segment.isDelimiter && (segment.text == "TS" || segment.text == "12") }
		}.toSet()
		val scan = segments.indexOfFirst { it.text == "008" }
		val angle = segments.indexOfFirst { it.text == "42.0" }
		val ignore = setOf(segments.indexOfFirst { it.text == "EER" })
		val pattern = moviePatternFromLabeledSegments(name, series, scan, angle, ignore)
		pattern shouldBe "TILTSERIES_SCANORD_ANGLE_*.eer"
		val parsed = matchMovieFilename(pattern, name).shouldNotBeNull()
		parsed.series shouldBe "TS_12"
		parsed.angle shouldBe 42.0
		matchMovieFilename(pattern, "TS_12_008_42.0_FOO.eer").shouldNotBeNull()
	}

	test("annotate ignore keeps punctuation in wildcards") {
		wildcardPatternForIgnored("16.50.54") shouldBe "*.*.*"
		wildcardPatternForIgnored("Jul31") shouldBe "*"
		val name = "2Dvs3D_53-11_00001_-0.0_Jul31_16.50.54.tif"
		val segments = splitFilenameSegments(name)
		val series = segments.mapIndexedNotNull { index, segment ->
			index.takeIf { !segment.isDelimiter && segment.text in setOf("2Dvs3D", "53", "11") }
		}.toSet()
		val scan = segments.indexOfFirst { it.text == "00001" }
		val angle = segments.indexOfFirst { it.text == "-0.0" }
		val ignore = setOf(
			segments.indexOfFirst { it.text == "Jul31" },
			segments.indexOfFirst { it.text == "16.50.54" }
		)
		val pattern = moviePatternFromLabeledSegments(name, series, scan, angle, ignore)
		pattern shouldBe "TILTSERIES_SCANORD_ANGLE_*_*.*.*.tif"
		matchMovieFilename(pattern, name).shouldNotBeNull().series shouldBe "2Dvs3D_53-11"
	}

	test("infer annotation from pattern for another matching filename") {
		val pattern = "TILTSERIES_SCANORD_ANGLE_*_*.*.*.tif"
		val first = "2Dvs3D_53-11_00001_-0.0_Jul31_16.50.54.tif"
		val second = "2Dvs3D_53-11_00002_-1.5_Aug01_09.12.00.tif"
		val firstAnnotation = inferAnnotationFromPattern(pattern, first).shouldNotBeNull()
		firstAnnotation.seriesIndices.isNotEmpty() shouldBe true
		firstAnnotation.scanOrdIndex.shouldNotBeNull()
		firstAnnotation.angleIndex.shouldNotBeNull()
		firstAnnotation.ignoreIndices shouldHaveSize 2

		val secondAnnotation = inferAnnotationFromPattern(pattern, second).shouldNotBeNull()
		secondAnnotation.seriesIndices shouldBe firstAnnotation.seriesIndices
		secondAnnotation.scanOrdIndex shouldBe firstAnnotation.scanOrdIndex
		secondAnnotation.angleIndex shouldBe firstAnnotation.angleIndex
		secondAnnotation.ignoreIndices shouldBe firstAnnotation.ignoreIndices
	}

	test("suggest finds the default pattern for tutorial names") {
		val files = listOf("TS_54_037_57.0.tif", "TS_54_038_60.0.tif", "TS_01_001_-0.0.tif")
		val suggestions = suggestMoviePatterns(files)
		suggestions.map { it.pattern } shouldContain "TILTSERIES_SCANORD_ANGLE.tif"
	}

	test("tilt scheme fills missing angles from scanord") {
		val scheme = parseTiltScheme("-60\n-57\n-54")
		scheme.angleForScanord(1) shouldBe -57.0
		val match = matchMovieFilename("TILTSERIES_SCANORD.tif", "TS_54_001.tif").shouldNotBeNull()
		match.scanOrd shouldBe 1
		match.angle shouldBe null
		applyTiltScheme(match, scheme).angle shouldBe -57.0
	}

	test("tilt scheme fills missing scanord from angle") {
		val scheme = parseTiltScheme("-60.0\n-57.0\n-54.0")
		scheme.scanordForAngle(-57.0) shouldBe 1
		val match = matchMovieFilename("TILTSERIES_ANGLE.tif", "TS_54_-57.0.tif").shouldNotBeNull()
		match.angle shouldBe -57.0
		match.scanOrd shouldBe null
		applyTiltScheme(match, scheme).scanOrd shouldBe 1
	}

	test("tilt scheme accepts explicit order:angle lines") {
		val scheme = parseTiltScheme("0: -0.0\n1: 3.0\n2: -3.0")
		scheme.angleForScanord(2) shouldBe -3.0
		scheme.scanordForAngle(-3.0) shouldBe 2
	}

	test("collects scanords and angles from matched filenames") {
		val files = listOf("TS_54_000.tif", "TS_54_001.tif", "TS_54_003.tif", "gain.tif")
		collectMatchedScanords(files, "TILTSERIES_SCANORD.tif") shouldBe listOf(0, 1, 3)
		val angled = listOf("TS_54_-60.0.tif", "TS_54_-57.0.tif", "TS_54_0.0.tif")
		collectMatchedAngles(angled, "TILTSERIES_ANGLE.tif") shouldBe listOf(-60.0, -57.0, 0.0)
		serializeTiltSchemeScanordToAngle(mapOf(1 to -57.0, 0 to -60.0)) shouldBe "0: -60.0\n1: -57.0"
		serializeTiltSchemeAngleToScanord(mapOf(-57.0 to 1, -60.0 to 0)) shouldBe "-60.0: 0\n-57.0: 1"
	}

	test("scanord and angle examples prefer the largest series") {
		val files = listOf(
			"TS_A_0.tif", "TS_A_1.tif",
			"TS_B_0.tif", "TS_B_1.tif", "TS_B_2.tif",
		)
		val scanExamples = collectMatchedScanordExamples(files, "TILTSERIES_SCANORD.tif")
		scanExamples.map { it.scanOrd } shouldBe listOf(0, 1, 2)
		scanExamples.forEach { it.filename.startsWith("TS_B_") shouldBe true }

		val angled = listOf(
			"TS_A_-60.0.tif",
			"TS_B_-60.0.tif", "TS_B_0.0.tif", "TS_B_60.0.tif",
		)
		val angleExamples = collectMatchedAngleExamples(angled, "TILTSERIES_ANGLE.tif")
		angleExamples.map { it.angle } shouldBe listOf(-60.0, 0.0, 60.0)
		angleExamples.forEach { it.filename.startsWith("TS_B_") shouldBe true }
	}

	test("completeMoviePatternGroups keeps fullest complete series only") {
		val preview = previewMoviePattern(
			listOf(
				"TS_1_0_-60.0.tif", "TS_1_1_0.0.tif",
				"TS_2_0_-60.0.tif", "TS_2_1_0.0.tif", "TS_2_2_60.0.tif",
				"TS_3_0.tif",
			),
			"TILTSERIES_SCANORD_ANGLE.tif"
		)
		val complete = completeMoviePatternGroups(preview, limit = 2)
		complete.map { it.series } shouldBe listOf("TS_2", "TS_1")
		complete.all { group -> group.tilts.all { it.angle != null && it.scanOrd != null } } shouldBe true
	}

	test("buildTiltSchemeSidecars writes rawtlt in sorted filename order when ANGLE missing") {
		val files = listOf("TS_54_002.tif", "TS_54_000.tif", "TS_54_001.tif")
		val scheme = parseTiltScheme("0: -0.0\n1: 3.0\n2: -3.0")
		val sidecars = buildTiltSchemeSidecars(files, "TILTSERIES_SCANORD.tif", scheme)
		sidecars shouldHaveSize 1
		sidecars[0].series shouldBe "TS_54"
		sidecars[0].order shouldBe null
		// sorted: 000, 001, 002 → angles for scanords 0, 1, 2
		sidecars[0].rawtlt shouldBe listOf("0", "3", "-3")
	}

	test("buildTiltSchemeSidecars writes order in sorted filename order when SCANORD missing") {
		val files = listOf("TS_01_3.0.tif", "TS_01_-0.0.tif", "TS_01_-3.0.tif")
		val scheme = parseTiltScheme("0: -0.0\n1: 3.0\n2: -3.0")
		val sidecars = buildTiltSchemeSidecars(files, "TILTSERIES_ANGLE.tif", scheme)
		sidecars shouldHaveSize 1
		sidecars[0].rawtlt shouldBe null
		// sorted: -0.0, -3.0, 3.0 filenames... wait string sort:
		// "TS_01_-0.0.tif", "TS_01_-3.0.tif", "TS_01_3.0.tif"
		sidecars[0].order shouldBe listOf("0", "2", "1")
	}

	test("buildTiltSchemeSidecars skips when pattern has both tokens") {
		val scheme = parseTiltScheme("-60\n-57")
		buildTiltSchemeSidecars(
			listOf("TS_54_000_-60.0.tif"),
			"TILTSERIES_SCANORD_ANGLE.tif",
			scheme
		) shouldHaveSize 0
	}
})
