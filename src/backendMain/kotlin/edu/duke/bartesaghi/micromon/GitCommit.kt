package edu.duke.bartesaghi.micromon

import java.nio.file.Files
import java.nio.file.Path


/**
 * The commit a git checkout has checked out, read from its .git directory.
 *
 * Reads files rather than running git, which the website's container need not have.
 * Returns null when [dir] is not a checkout or the commit can't be found.
 */
object GitCommit {

	private val hash = Regex("[0-9a-f]{40,64}")

	fun read(dir: Path): String? = runCatching {
		val gitDir = dir.resolve(".git")
		if (!Files.isDirectory(gitDir)) {
			return null
		}
		val head = Files.readString(gitDir.resolve("HEAD")).trim()
		if (!head.startsWith("ref:")) {
			// detached HEAD
			return head.takeIf { hash.matches(it) }
		}
		val ref = head.removePrefix("ref:").trim()
		val looseRef = gitDir.resolve(ref)
		if (Files.isRegularFile(looseRef)) {
			return Files.readString(looseRef).trim().takeIf { hash.matches(it) }
		}
		val packed = gitDir.resolve("packed-refs")
		if (Files.isRegularFile(packed)) {
			Files.readAllLines(packed)
				.map { it.trim().split(' ') }
				.firstOrNull { it.size == 2 && it[1] == ref }
				?.let { return it[0].takeIf { h -> hash.matches(h) } }
		}
		null
	}.getOrNull()
}
