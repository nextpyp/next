package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.TomlParseException
import edu.duke.bartesaghi.micromon.cluster.slurm.SlurmTargets
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.nio.file.Paths


class TestSlurmLogins : FunSpec({

	val base = """
		[web]
		localDir = "/tmp/local"
		sharedDir = "/tmp/shared"
		sharedExecDir = "/tmp/exec"

		[pyp]
		scratch = "/tmp/scratch"
	""".trimIndent()

	fun config(slurm: String) =
		Config("$base\n\n$slurm")

	fun login(id: String, instance: String = id) =
		Config.Slurm.Login(
			id = id,
			name = id,
			instance = instance,
			user = "pyp",
			host = "$id.example",
			key = Paths.get("/tmp/key"),
			port = 22,
			maxConnections = 8,
			timeoutSeconds = 300,
			path = Paths.get("/usr/bin"),
		)

	test("a single host is one default login") {
		val slurm = config("""
			[slurm]
			host = "login.example"
			templatesDir = "/tmp/templates"
		""".trimIndent()).slurm!!
		slurm.logins shouldHaveSize 1
		slurm.defaultLoginId shouldBe "default"
		slurm.defaultLogin.host shouldBe "login.example"
		slurm.defaultLogin.instance shouldBe "default"
		slurm.loginForJob(null)?.id shouldBe "default"
		slurm.loginForJob("missing").shouldBeNull()
	}

	test("login entries keep a shared instance and a default") {
		val slurm = config("""
			[slurm]
			user = "pyp"
			templatesDir = "/tmp/templates"
			defaultLogin = "dcc-a"

			[[slurm.login]]
			id = "dcc-a"
			name = "DCC A"
			instance = "dcc"
			host = "dcc-login-01.example"

			[[slurm.login]]
			id = "dcc-b"
			name = "DCC B"
			instance = "dcc"
			host = "dcc-login-02.example"

			[[slurm.login]]
			id = "hardac"
			name = "HARDAC"
			host = "hardac-login.example"
			path = "/opt/slurm/bin"
		""".trimIndent()).slurm!!

		slurm.logins.map { it.id } shouldBe listOf("dcc-a", "dcc-b", "hardac")
		slurm.defaultLoginId shouldBe "dcc-a"
		slurm.loginById.getValue("dcc-b").instance shouldBe "dcc"
		slurm.loginById.getValue("hardac").instance shouldBe "hardac"
		slurm.loginById.getValue("hardac").path shouldBe Paths.get("/opt/slurm/bin")
		slurm.loginById.getValue("dcc-b").user shouldBe "pyp"
		slurm.loginForJob("default")?.id shouldBe "dcc-a"
	}

	test("several logins require a default") {
		shouldThrow<TomlParseException> {
			config("""
				[slurm]
				templatesDir = "/tmp/templates"

				[[slurm.login]]
				id = "a"
				host = "a.example"

				[[slurm.login]]
				id = "b"
				host = "b.example"
			""".trimIndent())
		}
	}

	test("a requested login is kept when dependencies share its instance") {
		val dccA = login("dcc-a", "dcc")
		val dccB = login("dcc-b", "dcc")
		val hardac = login("hardac")
		val chosen = SlurmTargets.choose(
			requestedId = "dcc-b",
			dependencyLoginIds = listOf("dcc-a"),
			logins = listOf(dccA, dccB, hardac),
			defaultLoginId = "dcc-a",
		)
		chosen.id shouldBe "dcc-b"
	}

	test("dependencies on another SLURM instance are rejected") {
		val dcc = login("dcc")
		val hardac = login("hardac")
		shouldThrow<ClusterJob.ValidationFailedException> {
			SlurmTargets.choose(
				requestedId = "hardac",
				dependencyLoginIds = listOf("dcc"),
				logins = listOf(dcc, hardac),
				defaultLoginId = "dcc",
			)
		}
	}

	test("a job with no login follows its dependency's login") {
		val dccA = login("dcc-a", "dcc")
		val dccB = login("dcc-b", "dcc")
		val chosen = SlurmTargets.choose(
			requestedId = null,
			dependencyLoginIds = listOf("dcc-b"),
			logins = listOf(dccA, dccB),
			defaultLoginId = "dcc-a",
		)
		chosen.id shouldBe "dcc-b"
	}

	test("the single-host login id follows the configured default") {
		val dcc = login("dcc")
		val chosen = SlurmTargets.choose(
			requestedId = "default",
			dependencyLoginIds = emptyList(),
			logins = listOf(dcc),
			defaultLoginId = "dcc",
		)
		chosen.id shouldBe "dcc"
	}

	test("a missing dependency login id follows the default") {
		val dcc = login("dcc")
		val chosen = SlurmTargets.choose(
			requestedId = null,
			dependencyLoginIds = listOf(null),
			logins = listOf(dcc),
			defaultLoginId = "dcc",
		)
		chosen.id shouldBe "dcc"
	}
})
