package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.RuntimeEnvironment
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.text.PDFTextStripper


@EnabledIf(RuntimeEnvironment.Host::class)
class TestBlockNotes : DescribeSpec({

	describe("note image names") {
		it("accepts generated file names") {
			BlockNotes.isSafeImageName("n1a-abcdef12.png") shouldBe true
		}

		it("rejects path traversal") {
			BlockNotes.isSafeImageName("../notes.md") shouldBe false
			BlockNotes.isSafeImageName("a/b.png") shouldBe false
		}
	}

	describe("pdf export") {
		it("writes a pdf from editor html") {
			val pdf = NotesPdf.render("<h1>Kept class 3</h1><p>Ice on the edge.</p>") { null }
			pdf.decodeToString(0, 4) shouldStartWith "%PDF"
		}

		it("prints the block header above the notes") {
			TestBlockNotes::class.java.getResource("/nextpyp-logo.png") shouldNotBe null
			val pdf = NotesPdf.render(
				"<p>Ice on the edge.</p>",
				NotesPdf.Header(
					projectName = "P12-Apoferritin",
					blockName = "B4-Pre-processing",
					stats = "Voltage 300 kV, Pixel size 0.83 A, Dose rate 1.1 e-/A^2",
					metadata = listOf("1,204 micrograph(s)", "832,110 particle(s)"),
				)
			) { null }
			val text = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }
			text shouldContain "P12-Apoferritin · B4-Pre-processing"
			text shouldContain "1 / 1"
			text shouldContain "Voltage 300 kV"
			text shouldContain "1,204 micrograph(s)"
			text shouldContain "Ice on the edge."
		}
	}
})
