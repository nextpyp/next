package edu.duke.bartesaghi.micromon.linux.userprocessor

import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.EnvVar
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain


class TestUserSwitchCommands : StringSpec({

	"sudo wrap moves the job environment into --env and drops export lines" {
		val cmd = Command("/usr/bin/sbatch", "--wrap", "id")
		cmd.envvars.add(EnvVar("SBATCH_MEM_PER_NODE", "1G"))
		val wrapped = UserSwitchCommands.wrap(
			kind = "sudo",
			username = "alice",
			uid = 1000u,
			helper = UserSwitchCommands.DEFAULT_HELPER,
			quiet = true,
			cmd = cmd,
			jobPath = UserSwitchCommands.DEFAULT_JOB_PATH,
			direct = false
		)
		wrapped.program shouldBe "sudo"
		val text = wrapped.args.joinToString(" ")
		text shouldContain "--expect-uid 1000"
		text shouldContain "--env SBATCH_MEM_PER_NODE=1G"
		text shouldContain "--env PATH=${UserSwitchCommands.DEFAULT_JOB_PATH}"
		text shouldContain "-- /usr/bin/sbatch --wrap id"
		cmd.envvars.shouldBeEmpty()
		wrapped.toShellSafeString() shouldNotContain "export "
	}

	"a direct exec skips sudo when the target is already the caller" {
		val cmd = Command("/bin/true")
		val wrapped = UserSwitchCommands.wrap(
			kind = "sudo",
			username = "nextpyp",
			uid = 50u,
			helper = UserSwitchCommands.DEFAULT_HELPER,
			quiet = false,
			cmd = cmd,
			jobPath = "/usr/bin",
			direct = true
		)
		wrapped.program shouldBe UserSwitchCommands.DEFAULT_HELPER
		wrapped.args.joinToString(" ") shouldContain "run /tmp -- /bin/true"
	}

	"the socket file is named with the nonce, not a pid" {
		UserSwitchCommands.socketFile("abc123", "alice") shouldBe "user-processor-abc123-alice"
		val daemon = UserSwitchCommands.daemon(
			kind = "sudo",
			username = "alice",
			uid = 1000u,
			helper = UserSwitchCommands.DEFAULT_HELPER,
			nonce = "abc123",
			socketDir = "/opt/nextpyp/local/sock",
			tracingLog = null,
			direct = false
		)
		daemon.args.joinToString(" ") shouldContain "--socket-name abc123"
		daemon.args.joinToString(" ") shouldContain "--socket-dir /opt/nextpyp/local/sock"
	}

	"a login probe names requiretty and a missing group" {
		UserSwitchCommands.loginProblems("10.0.0.2", 1, "sudo: a terminal is required to read the password; requiretty")
			.single() shouldContain "requiretty"
		UserSwitchCommands.loginProblems("login-b", 1, "user alice is not allowed to run the helper")
			.single() shouldContain "not allowed"
		UserSwitchCommands.loginProblems("login-a", 0, "User alice may run the helper").shouldBeEmpty()
	}

	"setuid remote commands keep the per-user helper" {
		val perUser = "/nfs/shared/user-processors/user-processor-alice"
		UserSwitchCommands.remoteHelper("setuid", perUser, UserSwitchCommands.DEFAULT_HELPER) shouldBe perUser
		UserSwitchCommands.remoteHelper("setuid", perUser, null) shouldBe perUser
		UserSwitchCommands.remoteHelper("sudo", perUser, "/shared/user-processor") shouldBe "/shared/user-processor"
		UserSwitchCommands.remoteHelper("sshkey", perUser, null) shouldBe UserSwitchCommands.DEFAULT_HELPER

		val wrapped = UserSwitchCommands.wrap(
			kind = "setuid",
			username = "alice",
			uid = 1000u,
			helper = UserSwitchCommands.remoteHelper("setuid", perUser, UserSwitchCommands.DEFAULT_HELPER),
			quiet = false,
			cmd = Command("/usr/bin/sbatch", "job.sh"),
			jobPath = UserSwitchCommands.DEFAULT_JOB_PATH,
			direct = true
		)
		wrapped.program shouldBe perUser
		wrapped.toShellSafeString() shouldNotContain UserSwitchCommands.DEFAULT_HELPER
	}

	"the ssh forced command line names the allow directory" {
		UserSwitchCommands.authorizedKeysLine(
			"/usr/libexec/nextpyp/user-processor",
			"/usr/bin",
			"ssh-ed25519 AAAA alice"
		) shouldContain "ssh-forced --allow-dir /usr/bin"
	}
})
