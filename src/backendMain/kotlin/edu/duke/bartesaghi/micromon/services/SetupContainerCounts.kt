package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cluster.Container
import edu.duke.bartesaghi.micromon.cluster.PreviousContainerPrune
import java.nio.file.Files
import java.nio.file.Paths

/**
 * How many running or queued jobs are pinned to each versioned container.
 * The current container is included so a setup view can tell it from the ones still retained.
 */
object SetupContainerCounts {

	fun fileName(path: String?): String? {
		if (path.isNullOrBlank()) {
			return null
		}
		return Paths.get(path).fileName?.toString()
	}

	fun count(containerNames: List<String>, liveName: String?, jobPaths: List<String?>): List<RetainedContainer> {
		val counts = LinkedHashMap<String, Int>()
		for (name in containerNames) {
			counts[name] = 0
		}
		for (path in jobPaths) {
			val name = fileName(path) ?: continue
			if (name in counts) {
				counts[name] = counts.getValue(name) + 1
			}
		}
		return containerNames.map { name ->
			RetainedContainer(
				name = name,
				jobs = counts.getValue(name),
				current = name == liveName
			)
		}
	}

	fun line(row: RetainedContainer): String {
		val word = if (row.jobs == 1) "job" else "jobs"
		return "${row.name} retained: ${row.jobs} $word still using it"
	}

	fun read(): List<RetainedContainer> {
		return try {
			val dir = Config.instance.web.sharedExecDir.resolve("containers")
			if (!Files.isDirectory(dir)) {
				return emptyList()
			}
			val names = ArrayList<String>()
			Files.newDirectoryStream(dir, "pyp-*.sif").use { stream ->
				for (path in stream) {
					if (Files.isRegularFile(path) && !Files.isSymbolicLink(path)) {
						names.add(path.fileName.toString())
					}
				}
			}
			names.sort()
			val live = try {
				Container.pinnedPath("pyp")?.let { fileName(it) }
			} catch (t: Throwable) {
				null
			}
			count(names, live, PreviousContainerPrune.remainingPaths("setup-status"))
		} catch (t: Throwable) {
			emptyList()
		}
	}
}
