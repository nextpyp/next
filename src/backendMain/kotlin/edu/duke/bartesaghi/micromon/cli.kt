package edu.duke.bartesaghi.micromon

import com.mongodb.client.model.Projections
import edu.duke.bartesaghi.micromon.mongo.Database
import kotlin.system.exitProcess
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter


fun main(argsArray: Array<String>) {

	val args = ArrayDeque(argsArray.toList())

	// run the command
	when (val cmd = args.firstOrNull()) {
		"localdir" -> printLocalDir()
		"shareddatadir" -> printSharedDataDir()
		"sharedexecdir" -> printSharedExecDir()
		"container" -> printContainer()
		"binds" -> printBinds()
		"heapmib" -> printHeapMiB()
		"jmx" -> printJmx()
		"database_memgb" -> printDatabaseMemGB()
		"oomdump" -> printOomdump()
		"activejobs" -> printActiveJobs()
		"summary" -> printSummary()
		"start-settings" -> printStartSettings()
		null -> failCmd("no comamnd")
		else -> failCmd("unrecognized command: $cmd")
	}
}

private fun fail(msg: String): Nothing {
	System.err.println(msg)
	exitProcess(1)
}

private fun failCmd(msg: String): Nothing =
	fail("$msg\nTry one of these commands: [localdir, shareddatadir, sharedexecdir, container, binds, heapmib, database_memgb, jmx, activejobs, summary, start-settings]")


private fun printLocalDir() {
	println(Config.instance.web.localDir)
}

private fun printSharedDataDir() {
	println(Config.instance.web.sharedDir)
}

private fun printSharedExecDir() {
	println(Config.instance.web.sharedExecDir)
}

/** Host path of pyp.container. Upgrades stage the container there, not at an assumed folder. */
private fun printContainer() {
	println(Config.instance.pyp.container)
}

private fun printBinds() {
	val paths = ArrayList<Path>().apply {
		addAll(Config.instance.pyp.binds)
		// Always emit slurm.key paths. Existence is checked on the host in nextpyp:
		// this CLI runs under apptainer --no-home, so Files.exists here can miss a
		// host key that start would bind correctly. nextpyp skips missing sources
		// so a key named in config.toml before the installer creates the file still starts.
		Config.instance.slurm?.logins?.map { it.key }?.distinct()?.forEach { add(it) }
		addAll(Config.instance.web.workflowDirs)
		Config.instance.slurm?.templatesDir?.let { add(it) }
	}
	println(paths.joinToString(" ") { "--bind \"$it\"" })
}

/**
 * Everything `nextpyp start` needs from config.toml, in one run of the JVM: key=value lines,
 * one bind per line. The shell asked eight times, starting the JVM for each answer.
 */
private fun printStartSettings() {
	val web = Config.instance.web
	println("localDir=${web.localDir}")
	println("sharedDir=${web.sharedDir}")
	println("sharedExecDir=${web.sharedExecDir}")
	println("container=${Config.instance.pyp.container}")
	println("heapMiB=${web.heapMiB}")
	println("jmx=${if (web.jmx) "on" else ""}")
	println("databaseGB=${web.databaseGB}")
	println("oomdump=${if (web.oomdump) "on" else ""}")
	println("host=${web.host}")
	println("port=${web.port}")
	val binds = ArrayList<Path>().apply {
		addAll(Config.instance.pyp.binds)
		Config.instance.slurm?.logins?.map { it.key }?.distinct()?.forEach { add(it) }
		addAll(Config.instance.web.workflowDirs)
		Config.instance.slurm?.templatesDir?.let { add(it) }
	}
	for (bind in binds) {
		println("bind=$bind")
	}
}

private fun printHeapMiB() {
	println(Config.instance.web.heapMiB)
}

private fun printJmx() {
	println(if (Config.instance.web.jmx) "on" else "")
}

private fun printDatabaseMemGB() {
	println(Config.instance.web.databaseGB)
}

private fun printOomdump() {
	println(if (Config.instance.web.oomdump) "on" else "")
}

/**
 * Non-secret settings, one per line. Mail commands and passwords are omitted.
 * nextpyp doctor prints this from inside the website container.
 */
private fun printSummary() {
	val web = Config.instance.web
	println("host: ${web.host}")
	println("port: ${web.port}")
	println("auth: ${web.auth}")
	println("local: ${web.localDir}")
	println("shared: ${web.sharedDir}")
	println("sharedExec: ${web.sharedExecDir}")
	println("binds: ${Config.instance.pyp.binds.size}")
	if (web.webhost.isNotBlank()) {
		println("webhost: ${web.webhost}")
	}
	if (!web.publicUrl.isNullOrBlank()) {
		println("publicUrl: ${web.publicUrl}")
	}
}

/**
 * Jobs the database has not finished, with a count, a status breakdown, and
 * the time of each status change. This is not a SLURM query: a job stays
 * recorded until an end is written. Only the last [listedDays] days are listed
 * as running, so an old record does not make an upgrade wait. A blank name,
 * owner, or container is "-". The shell upgrade counts the summary line.
 * A connection failure exits non-zero so the shell can fall back to squeue.
 */
private fun printActiveJobs() {
	val listedDays = 30L
	try {
		data class Event(val status: String, val at: Long)
		data class Row(
			val status: String,
			val name: String,
			val owner: String,
			val container: String,
			val events: List<Event>
		)
		val rows = ArrayList<Row>()
		val logs = Database.instance.cluster.log.findParentsWithoutResult()
		for (doc in logs) {
			if (doc.getString("submitFailure") != null) {
				continue
			}
			val history = doc.get("history") as? List<*> ?: continue
			val events = ArrayList<Event>()
			for (item in history) {
				val entry = item as? List<*> ?: continue
				val status = entry.getOrNull(0) as? String ?: continue
				val at = (entry.getOrNull(1) as? Number)?.toLong() ?: 0L
				events.add(Event(status, at))
			}
			val statusId = events.lastOrNull()?.status ?: continue
			if (statusId == "ended" || statusId == "finished" || statusId == "abandoned") {
				continue
			}
			val id = doc.getString("_id") ?: continue
			val launch = Database.instance.cluster.launches.get(
				id,
				Projections.include("containerPath", "clusterName", "osUsername")
			)
			rows.add(Row(
				statusId,
				launch?.getString("clusterName") ?: "",
				launch?.getString("osUsername") ?: "",
				launch?.getString("containerPath") ?: "",
				events
			))
		}
		val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
		fun formatTime(ms: Long): String =
			if (ms <= 0L) "-" else clock.format(Instant.ofEpochMilli(ms))
		val listedMs = listedDays * 24 * 60 * 60 * 1000
		val now = System.currentTimeMillis()
		fun lastAt(row: Row) = row.events.lastOrNull()?.at ?: 0L
		val recent = rows.filter { row ->
			val at = lastAt(row)
			at <= 0L || now - at <= listedMs
		}
		val older = rows.filter { it !in recent }
		fun olderNote() {
			if (older.isEmpty()) {
				return
			}
			val newest = older.maxOf { lastAt(it) }
			val line = if (older.size == 1) {
				"1 unfinished record is older than $listedDays days and is not listed."
			} else {
				"${older.size} unfinished records are older than $listedDays days and are not listed."
			}
			println("$line The newest was ${formatTime(newest)}.")
		}
		if (recent.isEmpty()) {
			println("No nextPYP jobs are running.")
			olderNote()
			return
		}
		val known = listOf("submitted", "launched", "started", "canceling")
		val counts = recent.groupingBy { it.status }.eachCount()
		val summary = counts.entries
			.sortedWith(compareBy<Map.Entry<String, Int>> {
				val index = known.indexOf(it.key)
				if (index < 0) known.size else index
			}.thenBy { it.key })
			.joinToString(", ") { "${it.value} ${it.key}" }
		val noun = if (recent.size == 1) "job" else "jobs"
		println("${recent.size} nextPYP $noun: $summary")
		println("Listed from the database, not from SLURM. A job stays here until an end is recorded.")
		println()
		fun age(ms: Long): String {
			if (ms <= 0L) {
				return ""
			}
			val elapsed = System.currentTimeMillis() - ms
			if (elapsed < 0L) {
				return ""
			}
			val minutes = elapsed / 60_000L
			return when {
				minutes < 1L -> " (just now)"
				minutes < 60L -> " (${minutes}m ago)"
				minutes < 60L * 24 -> " (${minutes / 60}h ago)"
				else -> " (${minutes / (60 * 24)}d ago)"
			}
		}
		fun eventsText(events: List<Event>): String {
			val last = events.lastIndex
			return events.mapIndexed { index, event ->
				val whenText = formatTime(event.at)
				val suffix = if (index == last) age(event.at) else ""
				"${event.status} $whenText$suffix"
			}.joinToString(", ")
		}
		fun shown(value: String) = value.ifBlank { "-" }
		val statusWidth = maxOf("status".length, recent.maxOf { it.status.length })
		val nameWidth = maxOf("name".length, recent.maxOf { shown(it.name).length })
		val ownerWidth = maxOf("owner".length, recent.maxOf { shown(it.owner).length })
		val containerWidth = maxOf("container".length, recent.maxOf { shown(it.container).length })
		fun cell(value: String, width: Int) = value.padEnd(width)
		println("  ${cell("status", statusWidth)} | ${cell("name", nameWidth)} | ${cell("owner", ownerWidth)} | ${cell("container", containerWidth)} | events")
		for (row in recent) {
			println("  ${cell(row.status, statusWidth)} | ${cell(shown(row.name), nameWidth)} | ${cell(shown(row.owner), ownerWidth)} | ${cell(shown(row.container), containerWidth)} | ${eventsText(row.events)}")
		}
		olderNote()
	} catch (t: Throwable) {
		System.err.println("activejobs: ${t.message ?: t::class.simpleName}")
		exitProcess(1)
	}
}
