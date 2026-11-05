package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Size of local/db and whether a copy would be instant.
 * Cached briefly so page loads do not measure the database every time.
 */
object DatabaseSnapshot {

	private const val cacheMs = 60_000L
	private var cachedAt = 0L
	private var cached: DatabaseSnapshotReport? = null

	fun formatGib(kib: Long): String =
		String.format(Locale.US, "%.1f", kib / 1024.0 / 1024.0)

	fun read(): DatabaseSnapshotReport? {
		val now = System.currentTimeMillis()
		if (now - cachedAt < cacheMs) {
			return cached
		}
		val report = measure()
		cachedAt = now
		cached = report
		return report
	}

	private fun measure(): DatabaseSnapshotReport? {
		return try {
			val local = Config.instance.web.localDir
			val db = local.resolve("db")
			if (!Files.isDirectory(db)) {
				return null
			}
			val kib = duKib(db.toString()) ?: return null
			DatabaseSnapshotReport(formatGib(kib), reflink(local.toString()))
		} catch (t: Throwable) {
			null
		}
	}

	private fun duKib(path: String): Long? {
		val process = ProcessBuilder("du", "-sk", path)
			.redirectErrorStream(true)
			.start()
		if (!process.waitFor(10, TimeUnit.SECONDS)) {
			process.destroyForcibly()
			return null
		}
		if (process.exitValue() != 0) {
			return null
		}
		val line = process.inputStream.bufferedReader().readLine() ?: return null
		return line.trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull()
	}

	private fun reflink(dir: String): Boolean {
		val probe = "$dir/.np-reflink-probe-report"
		val copy = "$probe.copy"
		return try {
			Files.writeString(java.nio.file.Paths.get(probe), "probe")
			val process = ProcessBuilder("cp", "--reflink=always", probe, copy).start()
			process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
		} catch (t: Throwable) {
			false
		} finally {
			Files.deleteIfExists(java.nio.file.Paths.get(probe))
			Files.deleteIfExists(java.nio.file.Paths.get(copy))
		}
	}
}
