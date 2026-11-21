package edu.duke.bartesaghi.micromon.mongo.migrations

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe


class TestDenoiseSegmentEnable : FunSpec({

	fun migrate(values: String) = DenoiseSegmentEnable.migrate(values.trimMargin())

	test("defaults ran nothing, so nothing changes") {
		migrate("""
			|data_path = "/data/*.tif"
		""") shouldBe null
	}

	test("a default isonet method with its model set turns denoising on") {
		migrate("""
			|tomo_denoise_isonet_model = "/models/net.h5"
		""") shouldBe """
			|tomo_denoise_isonet_model = "/models/net.h5"
			|tomo_denoise_enable = true
		""".trimMargin()
	}

	test("a model of another method doesn't count") {
		migrate("""
			|tomo_denoise_method = "cryocare"
			|tomo_denoise_isonet_model = "/models/net.h5"
		""") shouldBe null
	}

	test("methods without a model turn denoising on") {
		migrate("""
			|tomo_denoise_method = "topaz"
		""") shouldBe """
			|tomo_denoise_method = "topaz"
			|tomo_denoise_enable = true
		""".trimMargin()
	}

	test("a segmentation model, or easymode, turns segmentation on") {
		migrate("""
			|tomo_mem_model = "/models/membrain.ckpt"
		""") shouldBe """
			|tomo_mem_model = "/models/membrain.ckpt"
			|tomo_mem_enable = true
		""".trimMargin()
		migrate("""
			|tomo_mem_method = "easymode"
		""") shouldBe """
			|tomo_mem_method = "easymode"
			|tomo_mem_enable = true
		""".trimMargin()
		migrate("""
			|tomo_mem_model = "None"
		""") shouldBe null
	}

	test("runs twice safely, and leaves a switch the user set alone") {
		val once = migrate("""
			|tomo_denoise_method = "topaz"
		""")!!
		DenoiseSegmentEnable.migrate(once) shouldBe null
		migrate("""
			|tomo_denoise_method = "topaz"
			|tomo_denoise_enable = false
		""") shouldBe null
	}
})
