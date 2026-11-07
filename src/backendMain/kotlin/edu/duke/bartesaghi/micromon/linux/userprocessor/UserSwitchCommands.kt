package edu.duke.bartesaghi.micromon.linux.userprocessor

import edu.duke.bartesaghi.micromon.linux.Command
import java.security.SecureRandom


/**
 * Argv for the helper. Setuid keeps today's per-user binary. Sudo and the
 * login-node sshkey backend put environment into --env and do not leave
 * export lines in front of the command.
 */
object UserSwitchCommands {

	const val HELPER_INTERFACE = "1"
	const val DEFAULT_HELPER = "/usr/libexec/nextpyp/user-processor"
	const val DEFAULT_JOB_PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
	const val DEFAULT_USERS_GROUP = "nextpyp-users"

	private val nonceRandom = SecureRandom()

	fun nonce(): String {
		val bytes = ByteArray(8)
		nonceRandom.nextBytes(bytes)
		return bytes.joinToString("") { "%02x".format(it) }
	}

	fun socketFile(nonce: String, username: String) = "user-processor-$nonce-$username"

	/**
	 * Setuid login commands run the per-user binary. Sudo and sshkey use the
	 * configured login helper, which defaults to the copy installed on the node.
	 * A configured path is not used for setuid, so each user keeps their own file.
	 */
	fun remoteHelper(kind: String, perUserHelper: String, configuredHelper: String?): String =
		if (kind == "setuid") {
			perUserHelper
		} else {
			configuredHelper ?: DEFAULT_HELPER
		}

	fun wrap(
		kind: String,
		username: String,
		uid: UInt,
		helper: String,
		quiet: Boolean,
		cmd: Command,
		jobPath: String,
		direct: Boolean
	): Command {
		val inner = ArrayList<String>()
		inner.add("--expect-uid")
		inner.add(uid.toString())
		if (quiet) {
			inner.add("--quiet")
		}
		inner.add("run")
		if (kind == "sudo" || kind == "sshkey") {
			val assignments = ArrayList<String>()
			for (env in cmd.envvars) {
				assignments.add("${env.name}=${env.value}")
			}
			assignments.add("PATH=$jobPath")
			cmd.envvars.clear()
			for (assignment in assignments) {
				inner.add("--env")
				inner.add(assignment)
			}
		}
		inner.add("/tmp")
		// End of helper options. The program's own flags, such as sbatch --mem,
		// must not be parsed as helper flags.
		inner.add("--")
		return if (kind == "sudo" && !direct) {
			Command(
				"sudo",
				ArrayList<String>().also {
					it.add("-n")
					it.add("-u")
					it.add(username)
					it.add(helper)
					it.addAll(inner)
					it.add(cmd.program)
					it.addAll(cmd.args)
				}
			)
		} else {
			cmd.wrap(helper, inner)
		}
	}

	fun daemon(
		kind: String,
		username: String,
		uid: UInt,
		helper: String,
		nonce: String,
		socketDir: String,
		tracingLog: String?,
		direct: Boolean
	): Command {
		val args = ArrayList<String>()
		args.add("--expect-uid")
		args.add(uid.toString())
		if (tracingLog != null) {
			args.add("--log")
			args.add(tracingLog)
		}
		args.add("daemon")
		args.add("--socket-name")
		args.add(nonce)
		args.add("--socket-dir")
		args.add(socketDir)
		return if (kind == "sudo" && !direct) {
			Command("sudo", ArrayList<String>().also {
				it.add("-n")
				it.add("-u")
				it.add(username)
				it.add(helper)
				it.addAll(args)
			})
		} else {
			Command(helper, args)
		}
	}

	/** Problems reported for one login host. Empty when the probe succeeded. */
	fun loginProblems(host: String, exitCode: Int, output: String): List<String> {
		if (exitCode == 0 && !output.contains("not allowed", ignoreCase = true)) {
			return emptyList()
		}
		val detail = output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(8).joinToString(" ")
		val why = when {
			detail.contains("requiretty", ignoreCase = true) -> "sudo requires a terminal (requiretty)"
			detail.contains("not in", ignoreCase = true) || detail.contains("not allowed", ignoreCase = true) -> "the user is not allowed to run the helper"
			detail.contains("pam_", ignoreCase = true) -> "PAM denied the switch"
			detail.isEmpty() -> "the check failed"
			else -> detail
		}
		return listOf("$host: $why")
	}

	fun authorizedKeysLine(helper: String, allowDir: String, publicKey: String): String =
		"restrict,command=\"$helper ssh-forced --allow-dir $allowDir\" $publicKey"
}

/** Replaced in tests. The default opens one BatchMode SSH and returns its output. */
object LoginNodeProbe {
	var run: (host: String, user: String, helper: String, kind: String) -> Pair<Int, String> = { host, user, helper, kind ->
		val remote = if (kind == "sshkey") "$helper --version" else "sudo -n -l -u $user $helper"
		try {
			val proc = ProcessBuilder(
				"ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=8", host, remote
			).redirectErrorStream(true).start()
			val text = proc.inputStream.bufferedReader().readText()
			proc.waitFor() to text
		} catch (t: Throwable) {
			1 to (t.message ?: "ssh failed")
		}
	}
}
