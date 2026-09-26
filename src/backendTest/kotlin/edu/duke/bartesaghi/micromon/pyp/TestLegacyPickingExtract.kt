package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestLegacyPickingExtract : FunSpec({

	test("picks the retired extract group on picking-ish blocks") {
		LegacyPickingExtract.appliesTo("tomo_picking") shouldBe true
		LegacyPickingExtract.appliesTo("tomo_par_open") shouldBe true
		LegacyPickingExtract.appliesTo("tomo_par_close") shouldBe true
		LegacyPickingExtract.appliesTo("tomo_particles_eval") shouldBe true
		LegacyPickingExtract.appliesTo("tomo_fulltilt_eval") shouldBe true
		LegacyPickingExtract.appliesTo("tomo_milo_eval") shouldBe true
		LegacyPickingExtract.appliesTo("spr_picking") shouldBe false
		LegacyPickingExtract.appliesTo("tomo_subvol_extract") shouldBe false
	}

	test("detects saved tomo_ext values") {
		LegacyPickingExtract.tomlHasGroupValues(null) shouldBe false
		LegacyPickingExtract.tomlHasGroupValues("") shouldBe false
		LegacyPickingExtract.tomlHasGroupValues("tomo_pick_method = \"auto\"\n") shouldBe false
		LegacyPickingExtract.tomlHasGroupValues("tomo_ext_size = 128\n") shouldBe true
		LegacyPickingExtract.tomlHasGroupValues("tomo_pick_method = \"auto\"\ntomo_ext_fmt = \"3DAVG\"\n") shouldBe true
	}

	test("shows extract only when saved values already have the extract group") {
		LegacyPickingExtract.includeInForm() shouldBe false
		LegacyPickingExtract.includeInForm("tomo_ext_binn = 2\n") shouldBe true
		LegacyPickingExtract.includeInForm("tomo_pick_method = \"auto\"\n") shouldBe false
	}

	test("pyp config still hides extract on new picking blocks") {
		val config = listOf(
			java.io.File("../pyp/config/pyp_config.toml"),
			java.io.File("/nfs/bartesaghilab/micromon/research-bartesaghilab-03/pyp/config/pyp_config.toml")
		).firstOrNull { it.exists() } ?: return@test
		val args = Args.fromToml(config.readText())
		args.blockOrThrow("tomo_picking").groupIds.contains("tomo_ext") shouldBe false
		args.blockOrThrow("tomo_par_open").groupIds.contains("tomo_ext") shouldBe false
		args.blockOrThrow("tomo_par_close").groupIds.contains("tomo_ext") shouldBe false
		args.blockOrThrow("tomo_particles_eval").groupIds.contains("tomo_ext") shouldBe false
		args.blockOrThrow("tomo_fulltilt_eval").groupIds.contains("tomo_ext") shouldBe false
		args.blockOrThrow("tomo_milo_eval").groupIds.contains("tomo_ext") shouldBe false
		val restored = args.filter("tomo_picking").plusGroups(args, listOf("tomo_ext"))
		restored.group("tomo_ext")!!.name shouldBe "Particle extraction"
		restored.arg("tomo_ext", "fmt") shouldBe args.arg("tomo_ext", "fmt")
		restored.arg("tomo_ext", "size") shouldBe args.arg("tomo_ext", "size")
		restored.arg("tomo_ext", "binn") shouldBe args.arg("tomo_ext", "binn")
	}
})
