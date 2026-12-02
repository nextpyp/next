package edu.duke.bartesaghi.micromon.workflows

import edu.duke.bartesaghi.micromon.pyp.Args
import edu.duke.bartesaghi.micromon.pyp.fromToml
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestWorkflowAuto : FunSpec({

	val args = Args.fromToml("""
		|
		|[blocks.b1]
		|name = "Block 1"
		|description = "block 1"
		|tabs = [ "sva", "csp" ]
		|
		|[tabs.sva]
		|_name = "SVA"
		|_description = "sva"
		|
		|[tabs.sva.parfile]
		|name = "Volumes"
		|description = "volumes"
		|type = "path"
		|path = { type="files" }
		|input = { type="txtfile" }
		|allow_auto = [ "tomo_sva_center" ]
		|
		|[tabs.csp]
		|_name = "CSP"
		|_description = "csp"
		|
		|[tabs.csp.parfile_tomo]
		|name = "Par file"
		|description = "par file"
		|type = "path"
		|path = { type="files" }
		|input = { type="txtfile" }
		|
		|[tabs.csp.notes]
		|name = "Notes"
		|description = "notes"
		|type = "path"
		|path = { type="files" }
		|
	""".trimMargin())

	test("an allow_auto block list limits workflow auto to those blocks") {
		val parfile = args.argOrThrow("sva_parfile")
		// by block id, as workflows store it, and by pyp block name
		parfile.supportsWorkflowAuto("tomo-sva-center") shouldBe true
		parfile.supportsWorkflowAuto("tomo_sva_center") shouldBe true
		parfile.supportsWorkflowAuto("tomo-sva-classify") shouldBe false
	}

	test("args without an allow_auto list keep the rule by input type") {
		args.argOrThrow("csp_parfile_tomo").supportsWorkflowAuto("tomo-sva-classify") shouldBe true
		args.argOrThrow("csp_notes").supportsWorkflowAuto("tomo-sva-center") shouldBe false
	}
})
