package edu.duke.bartesaghi.micromon

import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.hostprocessor.UnavailableError
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets


class Email(val cmd: String?) {

	private val log = LoggerFactory.getLogger(javaClass)

	fun send(to: String, subject: String, body: String) {

		// log the email
		log.info("""
			|EMAIL:
			|        to: $to
			|   subject: $subject
			|$body
		""".trimMargin())

		if (cmd == null) {
			log.info("Didn't send email. No sendmail command configured.")
			return
		}

		val message = """
			|Subject: $subject
			|$body
			|
		""".trimMargin()

		// sendmail lives on the host; the website container usually cannot see /usr/sbin.
		// Prefer the host-processor so the configured path runs outside the container.
		try {
			val result = runBlocking { sendOnHost(cmd, to, message) }
			log.info("Sent email via host processor (exit code=${result.exitCode})\n${result.console}")
			if (result.exitCode != null && result.exitCode != 0) {
				throw RuntimeException("sendmail exited with code ${result.exitCode}")
			}
			return
		} catch (_: UnavailableError) {
			log.warn("Host processor unavailable; trying sendmail inside the container")
		}

		val result = ProcessBuilder()
			.command(cmd, to)
			.stream {
				it.bufferedWriter().run {
					write(message)
					flush()
				}
			}
			.waitFor()

		log.info("Sent email (exit code=${result.exitCode})\n" + result.console.joinToString("\n"))
		if (result.exitCode != 0) {
			throw RuntimeException("sendmail exited with code ${result.exitCode}")
		}
	}

	private suspend fun sendOnHost(cmd: String, to: String, message: String):
		edu.duke.bartesaghi.micromon.linux.hostprocessor.HostProcessor.StreamingProcess.ProcessRun {
		val process = Backend.instance.hostProcessor.execStream(
			Command(cmd, to),
			stdin = true,
			stdout = true,
			stderr = true
		)
		process.stdin.write(message.toByteArray(StandardCharsets.UTF_8))
		process.stdin.close()
		return process.run()
	}
}
