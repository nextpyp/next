package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * One outbound request a day for the published version list.
 * It never delays startup. The request body is not logged.
 * The user agent carries only the installed version.
 */
object UpdateCheck {

	fun start() {
		val web = try {
			Config.instance.web
		} catch (t: Throwable) {
			return
		}
		if (!web.updateCheck) {
			return
		}
		val thread = Thread {
			try {
				runOnce(web.localDir.resolve("version-check.json"), web.sharedExecDir.resolve("installed.toml"))
			} catch (t: Throwable) {
				System.err.println("update check failed: ${t.javaClass.simpleName}")
			}
		}
		thread.name = "nextpyp-update-check"
		thread.isDaemon = true
		thread.start()
	}

	fun runOnce(statusFile: java.nio.file.Path, installedFile: java.nio.file.Path) {
		if (Files.isRegularFile(statusFile)) {
			val age = Files.getLastModifiedTime(statusFile).toInstant()
			if (age.isAfter(Instant.now().minus(1, ChronoUnit.DAYS))) {
				return
			}
		}
		val installed = if (Files.isRegularFile(installedFile)) {
			Files.readAllLines(installedFile)
				.firstOrNull { it.trim().startsWith("version") }
				?.substringAfter("=")
				?.trim()
				?.trim('"')
		} else {
			null
		}
		val connection = URL("https://nextpyp.app/files/pyp/version-info.js").openConnection() as HttpURLConnection
		connection.connectTimeout = 10_000
		connection.readTimeout = 10_000
		connection.setRequestProperty("User-Agent", "nextPYP/${installed ?: "unknown"}")
		connection.inputStream.use { input ->
			val text = input.bufferedReader().use { it.readText() }
			val versions = VersionInfo.parse(text) ?: return
			val latest = VersionInfo.newer(installed, versions) ?: versions.lastOrNull { it != "latest" } ?: return
			val body = """{"latest":"$latest","installed":"${installed ?: ""}","checkedAt":"${Instant.now()}"}""" + "\n"
			Files.createDirectories(statusFile.parent)
			Files.writeString(statusFile, body)
		}
	}
}
