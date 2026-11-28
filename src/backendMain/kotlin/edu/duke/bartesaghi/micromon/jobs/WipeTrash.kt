package edu.duke.bartesaghi.micromon.jobs

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.exists
import edu.duke.bartesaghi.micromon.linux.Command
import edu.duke.bartesaghi.micromon.linux.hostprocessor.UnavailableError
import edu.duke.bartesaghi.micromon.linux.userprocessor.deleteDirRecursivelyAs
import edu.duke.bartesaghi.micromon.listDirs
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.slowIOs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.div


/**
 * Restart-safe cleanup for sidelined `.wipe-*` job, project and session folders.
 *
 * Prefer a host-processor `rm -rf` so deletion keeps running if the website JVM
 * restarts. Fall back to the in-process/user-processor delete, and also scan for
 * leftover wipe folders on startup to finish any that were abandoned.
 */
object WipeTrash {

	private val log = LoggerFactory.getLogger(WipeTrash::class.java)

	private val inProgress = ConcurrentHashMap.newKeySet<String>()

	fun isWipeTrashName(name: String): Boolean =
		name.startsWith(".wipe-")
			&& !name.contains('/')
			&& !name.contains('\\')

	/**
	 * Kick off deletion of [path] (must be a `.wipe-*` folder). Safe to call
	 * multiple times for the same path; concurrent attempts are coalesced.
	 */
	fun deleteAsync(path: Path, osUsername: String?) {
		val name = path.fileName?.toString()
		if (name == null || !isWipeTrashName(name)) {
			log.error("Refusing to delete non-wipe path: {}", path)
			return
		}

		val key = path.toAbsolutePath().normalize().toString()
		if (!inProgress.add(key)) {
			log.debug("Wipe trash delete already in progress: {}", path)
			return
		}

		Backend.instance.scope.launch(Dispatchers.IO) {
			try {
				delete(path, osUsername)
			} catch (t: Throwable) {
				log.error("Failed to delete wipe trash: $path", t)
			} finally {
				inProgress.remove(key)
			}
		}
	}

	/** Scan shared project trees for leftover `.wipe-*` folders and delete them. */
	fun resumeAbandoned() {
		Backend.instance.scope.launch(Dispatchers.IO) {
			try {
				val leftovers = slowIOs { findWipeTrashDirs() }
				if (leftovers.isEmpty()) {
					log.info("No abandoned wipe trash folders found")
					return@launch
				}
				log.info("Resuming delete for {} abandoned wipe trash folder(s)", leftovers.size)
				for (path in leftovers) {
					deleteAsync(path, osUsernameFor(path))
				}
			} catch (t: Throwable) {
				log.error("Failed scanning for abandoned wipe trash", t)
			}
		}
	}

	private suspend fun delete(path: Path, osUsername: String?) {

		// Host-side rm survives website container/JVM restarts.
		try {
			val proc = Backend.instance.hostProcessor.exec(
				Command("rm", "-rf", "--", path.toAbsolutePath().normalize().toString())
			)
			log.info("Started durable wipe trash delete (host pid={}): {}", proc.pid, path)

			while (proc.status().isRunning) {
				delay(2_000)
			}

			val stillThere = slowIOs { path.exists() }
			if (stillThere) {
				throw Error("Host rm finished but wipe trash still exists: $path")
			}
			log.info("Wipe trash deleted: {}", path)
			return
		} catch (_: UnavailableError) {
			log.warn("Host processor unavailable; falling back to in-process wipe delete for {}", path)
		} catch (t: Throwable) {
			log.warn("Host wipe delete failed for {}; falling back to in-process delete", path, t)
		}

		// Falls back to the existing recursive delete (dies with the JVM; resumeAbandoned repairs that).
		path.deleteDirRecursivelyAs(osUsername)
		log.info("Wipe trash deleted (in-process): {}", path)
	}

	private fun findWipeTrashDirs(): List<Path> {
		val shared = Config.instance.web.sharedDir
		val found = ArrayList<Path>()
		for (rootName in listOf("users", "os-users")) {
			val root = shared / rootName
			for (userDir in root.listDirs()) {
				val projectsDir = userDir / "projects"
				for (projectDir in projectsDir.listDirs()) {
					// Whole project sidelined at users/.../projects/.wipe-<projectId>-...
					if (isWipeTrashName(projectDir.fileName.toString())) {
						found.add(projectDir)
						continue
					}
					// Job wipe leftovers inside a still-present project.
					for (child in projectDir.listDirs()) {
						if (isWipeTrashName(child.fileName.toString())) {
							found.add(child)
						}
					}
				}
			}
		}
		// Session wipe leftovers inside each session folder, wherever the session keeps its files.
		for (session in Session.all()) {
			val sessionDir = try {
				session.dir
			} catch (t: Throwable) {
				continue
			}
			for (child in sessionDir.listDirs()) {
				if (isWipeTrashName(child.fileName.toString())) {
					found.add(child)
				}
			}
		}
		return found
	}

	private fun osUsernameFor(path: Path): String? {
		val shared = Config.instance.web.sharedDir.toAbsolutePath().normalize()
		val abs = path.toAbsolutePath().normalize()
		if (!abs.startsWith(shared)) {
			return null
		}
		val rel = shared.relativize(abs)
		// os-users/<osUsername>/projects/<projectId>/.wipe-...
		// os-users/<osUsername>/projects/.wipe-<projectId>-...
		if (rel.nameCount >= 2 && rel.getName(0).toString() == "os-users") {
			return rel.getName(1).toString()
		}
		return null
	}
}
