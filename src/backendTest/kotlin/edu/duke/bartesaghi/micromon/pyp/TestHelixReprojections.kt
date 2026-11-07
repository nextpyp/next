package edu.duke.bartesaghi.micromon.pyp

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.io.path.name


class TestHelixReprojections : FunSpec({

	fun stack(nx: Int, ny: Int, slices: List<FloatArray>, extended: ByteArray = ByteArray(0)): ByteArray {
		val header = ByteArray(MrcStack.HEADER_BYTES)
		val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
		buf.putInt(nx)
		buf.putInt(ny)
		buf.putInt(slices.size)
		buf.putInt(MrcStack.MODE_FLOAT)
		buf.position(92)
		buf.putInt(extended.size)
		val pixels = ByteBuffer.allocate(nx * ny * slices.size * 4).order(ByteOrder.LITTLE_ENDIAN)
		for (slice in slices) {
			for (value in slice) {
				pixels.putFloat(value)
			}
		}
		return header + extended + pixels.array()
	}

	test("reads the slice count and one slice from a float32 stack") {
		val bytes = stack(
			nx = 2,
			ny = 2,
			slices = listOf(
				floatArrayOf(1f, 2f, 3f, 4f),
				floatArrayOf(5f, 6f, 7f, 8f),
			),
		)
		val header = MrcStack.header(bytes)
		header.nz shouldBe 2
		header.nx shouldBe 2
		header.ny shouldBe 2
		MrcStack.slice(bytes, 1).toList() shouldBe listOf(5f, 6f, 7f, 8f)
	}

	test("skips the extended header before the first slice") {
		val bytes = stack(
			nx = 1,
			ny = 1,
			slices = listOf(floatArrayOf(9f)),
			extended = byteArrayOf(1, 2, 3, 4),
		)
		MrcStack.header(bytes).nsymbt shouldBe 4
		MrcStack.slice(bytes, 0).toList() shouldBe listOf(9f)
	}

	test("picks run_it010 over an earlier summed-classes stack") {
		val dir = Files.createTempDirectory("helix-reprojections")
		try {
			Files.write(dir.resolve("run_it001_summed_classes.mrcs"), byteArrayOf(1))
			Files.write(dir.resolve("run_it001_reprojections.mrcs"), byteArrayOf(1))
			Files.write(dir.resolve("run_it010_summed_classes.mrcs"), byteArrayOf(1))
			Files.write(dir.resolve("run_it010_reprojections.mrcs"), byteArrayOf(1))
			val located = HelixReprojections.locate(dir)
			located.iteration shouldBe 10
			located.summed!!.name shouldBe "run_it010_summed_classes.mrcs"
			located.reprojections!!.name shouldBe "run_it010_reprojections.mrcs"
			HelixReprojections.iterations(dir).map { it.iteration } shouldBe listOf(1, 10)
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	test("reports no stacks when the helix directory is missing") {
		val dir = Files.createTempDirectory("helix-reprojections-missing")
		try {
			val located = HelixReprojections.locate(dir.resolve("relion").resolve("HelixInimodel2d"))
			located.iteration shouldBe null
			located.summed shouldBe null
			located.reprojections shouldBe null
		} finally {
			dir.toFile().deleteRecursively()
		}
	}
})
