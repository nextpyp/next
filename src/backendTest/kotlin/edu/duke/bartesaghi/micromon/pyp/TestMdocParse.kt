package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.string.shouldContain


class TestMdocParse : FunSpec({

	val seriesMdoc = """
		PixelSpacing = 2.12
		Voltage = 300
		Magnification = 53000
		ImageFile = TS_54.mrc
		RotationAngle = 175.4

		[ZValue = 0]
		TiltAngle = -60.0
		SubFramePath = X:\\data\\TS_54_001_-60.0.tif
		DateTime = 15-Jan-23  14:32:01
		ExposureDose = 3.2

		[ZValue = 1]
		TiltAngle = -57.0
		SubFramePath = X:\\data\\TS_54_002_-57.0.tif
		DateTime = 15-Jan-23  14:33:10
	""".trimIndent()

	test("parses one mdoc per tilt-series") {
		val parsed = parseMdocText("/data/TS_54.mrc.mdoc", seriesMdoc, multipleMdocs = false)
		parsed.seriesName shouldBe "TS_54"
		parsed.imageFileStem shouldBe "TS_54"
		parsed.tilts.size shouldBe 2
		parsed.tilts[0].filename shouldBe "TS_54_001_-60.0.tif"
		parsed.tilts[0].angle shouldBe -60.0
		parsed.tilts[0].order shouldBe 0
		parsed.tilts[1].order shouldBe 1
		parsed.scope.pixelSpacing shouldBe 2.12
		parsed.scope.voltage shouldBe 300.0
		parsed.scope.rotationAngle shouldBe 175.4
		parsed.scope.exposureDose shouldBe 3.2
	}

	test("uses SubFramePath filename even when multiple mdocs") {
		val parsed = parseMdocText("/data/TS_54_001.tif.mdoc", seriesMdoc, multipleMdocs = true)
		parsed.tilts[0].filename shouldBe "TS_54_001_-60.0.tif"
	}

	test("strips absolute SubFramePath to filename") {
		val text = """
			TiltAngle = 0.0
			SubFramePath = X:\\frames\\00001.tif
			DateTime = 15-Jan-23  14:32:01
		""".trimIndent()
		val parsed = parseMdocText("/data/TS_54.mrc.mdoc", text, multipleMdocs = false)
		parsed.tilts[0].filename shouldBe "00001.tif"
		parsed.seriesName shouldBe "TS_54"
	}

	test("prefixes mdoc name to find movies in the source folder") {
		val text = """
			TiltAngle = 0.0
			SubFramePath = C:\\SerialEM\\00001.tif
			DateTime = 15-Jan-23  14:32:01
		""".trimIndent()
		val parsed = parseMdocText("/data/TS_54.mrc.mdoc", text, multipleMdocs = false)
		val movies = setOf("TS_54_00001.tif")
		markMdocMoviesFound(parsed, movies, prefixWithMdoc = false).tilts[0].movieFound shouldBe false
		val prefixed = markMdocMoviesFound(parsed, movies, prefixWithMdoc = true)
		prefixed.tilts[0].movieFound shouldBe true
		findMdocMovie("00001.tif", "TS_54", movies, prefixWithMdoc = true) shouldBe "TS_54_00001.tif"
	}

	test("overlaps shared mdoc/SubFramePath text when combining names") {
		mdocPrefixedBasename("1_ts11", "ts11_000.tif") shouldBe "1_ts11_000.tif"
		val text = """
			TiltAngle = -0.0
			SubFramePath = ts11_000.tif
			DateTime = 15-Jan-23  14:32:01
		""".trimIndent()
		val parsed = parseMdocText("/data/1_ts11.mdoc", text, multipleMdocs = false)
		parsed.seriesName shouldBe "1_ts11"
		parsed.tilts[0].filename shouldBe "ts11_000.tif"
		val movies = setOf("1_ts11_000.tif")
		markMdocMoviesFound(parsed, movies, prefixWithMdoc = false).tilts[0].movieFound shouldBe false
		markMdocMoviesFound(parsed, movies, prefixWithMdoc = true).tilts[0].movieFound shouldBe true
		findMdocMovie("ts11_000.tif", "1_ts11", movies, prefixWithMdoc = true) shouldBe "1_ts11_000.tif"
	}

	test("double stem of TS_54.mrc.mdoc is TS_54") {
		mdocDoubleStem("TS_54.mrc.mdoc") shouldBe "TS_54"
	}

	test("DateTime formats used by PYP") {
		parseMdocDateTime("15-Jan-23  14:32:01").shouldNotBeNull()
		parseMdocDateTime("2023-Jan-15  14:32:01").shouldNotBeNull().year shouldBe 2023
		parseMdocDateTime("23-Jan-15  14:32:01").shouldNotBeNull()
	}

	test("unmatched DateTime is recorded") {
		val text = """
			TiltAngle = 0.0
			SubFramePath = /data/a.tif
			DateTime = not-a-date
		""".trimIndent()
		val parsed = parseMdocText("a.mdoc", text, multipleMdocs = false)
		parsed.errors.joinToString() shouldContain "cannot be matched"
	}

	test("marks missing movies") {
		val parsed = parseMdocText("/data/TS_54.mrc.mdoc", seriesMdoc, multipleMdocs = false)
		val marked = markMdocMoviesFound(parsed, setOf("TS_54_001_-60.0.tif"))
		marked.tilts.count { it.movieFound } shouldBe 1
		marked.errors.joinToString() shouldContain "not found"
	}

	test("scope fields are consistent across matching mdocs") {
		val a = parseMdocText("/data/TS_54.mrc.mdoc", seriesMdoc, multipleMdocs = false)
		val preview = buildMdocPreview(listOf(a), scopeTiltAxis = 0.0)
		preview.scopePixel.reading shouldBe 2.12
		preview.scopePixel.consistent shouldBe true
		preview.scopeVoltage.reading shouldBe 300.0
		preview.warnings.joinToString() shouldContain "tilt-axis"
	}

	test("header-only scope parse stops before later tilts") {
		val scope = parseMdocScopeHeader(seriesMdoc)
		scope.pixelSpacing shouldBe 2.12
		scope.voltage shouldBe 300.0
		scope.rotationAngle shouldBe 175.4
		scope.magnification shouldBe 53000.0
		scope.exposureDose shouldBe 3.2
	}

	test("header-only scope preview omits series") {
		val scope = parseMdocScopeHeader(seriesMdoc)
		val preview = buildMdocScopePreview(listOf(scope), mdocCount = 1)
		preview.layout shouldBe "scope-only"
		preview.series shouldBe emptyList()
		preview.scopePixel.reading shouldBe 2.12
		preview.scopeDose.reading shouldBe 3.2
	}

	test("zero ExposureDose is treated as missing") {
		val text = """
			PixelSpacing = 1.364
			ExposureDose = 0
			TiltAngle = 0.0
			SubFramePath = /data/ts11_000.tif
			DateTime = 20-Mar-26  11:53:50
		""".trimIndent()
		parseMdocScopeHeader(text).exposureDose shouldBe null
		val parsed = parseMdocText("/data/1_ts11.mdoc", text, multipleMdocs = false)
		parsed.scope.exposureDose shouldBe null
		val preview = buildMdocScopePreview(listOf(parsed.scope), mdocCount = 1)
		preview.scopeDose.present shouldBe false
		preview.scopeDose.reading shouldBe null
	}

	test("ImageFile stem may be a suffix of the mdoc name") {
		val text = """
			ImageFile = ts11
			PixelSpacing = 1.364
			TiltAngle = 0.0
			SubFramePath = /data/ts11_000.tif
			DateTime = 20-Mar-26  11:53:50
		""".trimIndent()
		val parsed = parseMdocText("/data/1_ts11.mdoc", text, multipleMdocs = false)
		parsed.seriesName shouldBe "1_ts11"
		parsed.imageFileStem shouldBe "ts11"
		parsed.errors.none { it.contains("ImageFile stem") } shouldBe true
	}

	test("prefixed movie lookup finds 1_ts11_000.tif") {
		val text = """
			ImageFile = ts11
			TiltAngle = 0.0
			SubFramePath = /mnt/data/ts11_000.tif
			DateTime = 20-Mar-26  11:53:50
		""".trimIndent()
		val parsed = parseMdocText("/data/1_ts11.mdoc", text, multipleMdocs = false)
		val marked = markMdocMoviesFound(
			parsed,
			setOf("1_ts11_000.tif"),
			prefixWithMdoc = true
		)
		marked.tilts.single().movieFound shouldBe true
	}

	test("does not invent voltage when Voltage is absent") {
		val text = """
			PixelSpacing = 1.5
			TiltAngle = 0.0
			SubFramePath = /data/a.tif
			DateTime = 15-Jan-23  14:32:01
		""".trimIndent()
		val parsed = parseMdocText("a.mdoc", text, multipleMdocs = false)
		parsed.scope.voltage shouldBe null
	}

	test("DateTime before SubFramePath is bound to that tilt") {
		val text = """
			DateTime = 01-Jan-30  00:00:00

			[ZValue = 0]
			TiltAngle = -60.0
			DateTime = 15-Jan-23  14:33:10
			SubFramePath = X:\\data\\TS_54_001_-60.0.tif

			[ZValue = 1]
			TiltAngle = -57.0
			DateTime = 15-Jan-23  14:32:01
			SubFramePath = X:\\data\\TS_54_002_-57.0.tif
		""".trimIndent()
		val parsed = parseMdocText("/data/TS_54.mrc.mdoc", text, multipleMdocs = false)
		parsed.errors.none { it.contains("DateTime") } shouldBe true
		parsed.tilts.size shouldBe 2
		parsed.tilts[0].filename shouldBe "TS_54_002_-57.0.tif"
		parsed.tilts[0].angle shouldBe -57.0
		parsed.tilts[0].order shouldBe 0
		parsed.tilts[0].dateTime?.minute shouldBe 32
		parsed.tilts[1].filename shouldBe "TS_54_001_-60.0.tif"
		parsed.tilts[1].angle shouldBe -60.0
		parsed.tilts[1].order shouldBe 1
		parsed.tilts[1].dateTime?.minute shouldBe 33
	}

	test("tilt counts use the most common series size") {
		val summary = summarizeTiltCounts(listOf(41, 41, 23, 41, 0))
		summary.present shouldBe true
		summary.consistent shouldBe false
		summary.reading shouldBe 41.0
		summary.min shouldBe 23.0
		summary.max shouldBe 41.0

		summarizeTiltCounts(listOf(35, 35)).consistent shouldBe true
		summarizeTiltCounts(listOf(30, 40)).reading shouldBe 40.0
		summarizeTiltCounts(emptyList()).present shouldBe false
	}

	test("tilt axis falls back to the title line when RotationAngle is missing") {
		val text = """
			PixelSpacing = 2.12
			Voltage = 300
			ImageFile = TS_54.mrc

			[T = SerialEM: Digitized on EMBL Krios     Tilt axis angle = 85.3, binning = 1  spot = 9  camera = 0]

			[ZValue = 0]
			TiltAngle = -60.0
			SubFramePath = X:\\data\\TS_54_001_-60.0.tif
			DateTime = 15-Jan-23  14:32:01
		""".trimIndent()
		parseMdocScopeHeader(text).rotationAngle shouldBe 85.3
		parseMdocText("/data/TS_54.mrc.mdoc", text, multipleMdocs = false).scope.rotationAngle shouldBe 85.3

		// RotationAngle wins when both are present, matching pyp
		val both = text.replace("TiltAngle = -60.0", "TiltAngle = -60.0\nRotationAngle = 175.4")
		parseMdocScopeHeader(both).rotationAngle shouldBe 175.4
		parseMdocText("/data/TS_54.mrc.mdoc", both, multipleMdocs = false).scope.rotationAngle shouldBe 175.4

		parseMdocTitleTiltAxis("[T = Tilt axis angle = -94.7, binning = 2]") shouldBe -94.7
		parseMdocTitleTiltAxis("[T = SerialEM: no axis here]") shouldBe null
	}

	test("SubFramePath with bracketed angle matches the bracket-free movie name") {
		val movies = setOf("Position_04_001_-10.00_EER.eer", "Position_04_002_-7.00_EER.eer")
		findMdocMovie("Position_04_001[-10.00]_EER.eer", "Position_04", movies, prefixWithMdoc = false) shouldBe
			"Position_04_001_-10.00_EER.eer"
		mdocFrameNameVariants("plain_001.tif") shouldBe listOf("plain_001.tif")
	}

	test("preview reports tilts per series") {
		val a = parseMdocText("/data/TS_54.mrc.mdoc", seriesMdoc, multipleMdocs = true)
		val b = parseMdocText("/data/TS_55.mrc.mdoc", seriesMdoc.replace("TS_54", "TS_55"), multipleMdocs = true)
		val preview = buildMdocPreview(listOf(a, b))
		preview.scopeNumTilts.reading shouldBe 2.0
		preview.scopeNumTilts.consistent shouldBe true
	}
})
