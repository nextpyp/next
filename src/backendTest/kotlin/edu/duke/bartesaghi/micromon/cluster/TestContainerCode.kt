package edu.duke.bartesaghi.micromon.cluster

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.div


/**
 * The lines of the launch script that put pyp's code into the container, run by sh as a
 * job would run them.
 */
class TestContainerCode : FunSpec({

	val parts = listOf("src", "bin", "config", "nextpyp.toml")

	fun codeFolder(at: Path): Path {
		Files.createDirectories(at / "src")
		return at
	}

	class Ran(val exitCode: Int, val out: String, val err: String)

	/** runs the lines for a job started with or without --code; out is the apptainer arguments they add */
	fun run(link: Path?, shared: List<Path>, pinned: String = "", required: Boolean = false): Ran {
		val script = """
			|extra_apptainer_args=
			|code_path=$1
			|add_host_bind() {
			|	extra_apptainer_args="${'$'}extra_apptainer_args --bind=$1:$1"
			|}
			|	${Container.codeScript(link, shared, required)}
			|printf '%s' "${'$'}extra_apptainer_args"
		""".trimMargin()
		val process = ProcessBuilder("sh", "-c", script, "sh", pinned).start()
		val out = process.inputStream.readBytes().toString(Charsets.UTF_8)
		val err = process.errorStream.readBytes().toString(Charsets.UTF_8)
		return Ran(process.waitFor(), out, err)
	}

	fun binds(link: Path?, shared: List<Path>, pinned: String = "", required: Boolean = false): List<String> {
		val ran = run(link, shared, pinned, required)
		ran.exitCode shouldBe 0
		return ran.out.split(' ').filter { it.isNotEmpty() }
	}

	fun partBinds(code: Path): List<String> =
		parts.map { "--bind=$code/$it:/opt/pyp/$it:ro" }

	test("a release's code is bound part by part, from the folder the link names") {
		val shared = Files.createTempDirectory("containerCode").toRealPath()
		val release = codeFolder(shared / "containers" / "pyp-code-1.0.0-abc")
		val link = Files.createSymbolicLink(shared / "containers" / "pyp-code", release.fileName)
		binds(link, listOf(shared)) shouldBe partBinds(release)
	}

	test("a checkout is bound the same way, and at its own path for the containers pyp starts") {
		val shared = Files.createTempDirectory("containerCode").toRealPath()
		val checkout = codeFolder(Files.createTempDirectory("containerCode").toRealPath())
		binds(checkout, listOf(shared)) shouldBe partBinds(checkout) + "--bind=$checkout:$checkout"
	}

	test("the packages developed alongside pyp come from a checkout that has them") {
		val checkout = codeFolder(Files.createTempDirectory("containerCode").toRealPath())
		// one in the checkout, one a link to its own repository, as on the development site
		Files.createDirectories(checkout / "external" / "postprocessing")
		val repo = Files.createTempDirectory("containerCode").toRealPath()
		Files.createSymbolicLink(checkout / "external" / "cet_pick", repo)
		binds(checkout, emptyList()) shouldBe partBinds(checkout) + listOf(
			"--bind=$checkout/external/cet_pick:/opt/pyp/external/cet_pick:ro",
			"--bind=$checkout/external/postprocessing:/opt/pyp/external/postprocessing:ro",
			"--bind=$checkout:$checkout"
		)
	}

	test("the container keeps the rest of its programs and models") {
		val checkout = codeFolder(Files.createTempDirectory("containerCode").toRealPath())
		for (name in listOf("models", "cistem2", "fulltilt", "prismpyp")) {
			Files.createDirectories(checkout / "external" / name)
		}
		binds(checkout, emptyList()).filter { "/opt/pyp/external" in it || it.endsWith(":/opt/pyp") } shouldBe listOf(
			"--bind=$checkout/external/prismpyp:/opt/pyp/external/prismpyp:ro"
		)
	}

	test("a job keeps the code it was started with") {
		val shared = Files.createTempDirectory("containerCode").toRealPath()
		val old = codeFolder(shared / "containers" / "pyp-code-1.0.0-abc")
		val new = codeFolder(shared / "containers" / "pyp-code-1.1.0-def")
		val link = Files.createSymbolicLink(shared / "containers" / "pyp-code", new.fileName)
		binds(link, listOf(shared), pinned = old.toString()) shouldBe partBinds(old)
	}

	test("a folder that is not there is skipped, and the container's own code runs") {
		val shared = Files.createTempDirectory("containerCode").toRealPath()
		binds(shared / "containers" / "pyp-code", listOf(shared)) shouldBe emptyList()
		binds(Path.of("/no/such/pyp"), listOf(shared)) shouldBe emptyList()
	}

	test("a folder that config.toml names and is not there stops the job, and says why") {
		val shared = Files.createTempDirectory("containerCode").toRealPath()
		val empty = Files.createTempDirectory("containerCode").toRealPath()
		for (folder in listOf(Path.of("/no/such/pyp"), empty)) {
			val ran = run(folder, listOf(shared), required = true)
			ran.exitCode shouldBe 1
			ran.out shouldBe ""
			ran.err.trim() shouldBe "ERROR: pyp.sources in config.toml is not a folder with pyp's code: $folder"
		}
		// even for a job that was started while the folder was there
		val pinned = codeFolder(Files.createTempDirectory("containerCode").toRealPath())
		run(Path.of("/no/such/pyp"), listOf(shared), pinned = pinned.toString(), required = true).exitCode shouldBe 1
	}

	test("a folder that config.toml names and is there is bound as before") {
		val checkout = codeFolder(Files.createTempDirectory("containerCode").toRealPath())
		binds(checkout, emptyList(), required = true) shouldBe partBinds(checkout) + "--bind=$checkout:$checkout"
	}

	test("a container without code adds nothing") {
		binds(null, emptyList()) shouldBe emptyList()
	}
})
