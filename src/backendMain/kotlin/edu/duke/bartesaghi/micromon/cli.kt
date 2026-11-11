package edu.duke.bartesaghi.micromon

import com.mongodb.client.model.Projections
import edu.duke.bartesaghi.micromon.mongo.Database
import kotlin.system.exitProcess
import java.nio.file.Path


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
		null -> failCmd("no comamnd")
		else -> failCmd("unrecognized command: $cmd")
	}
}

private fun fail(msg: String): Nothing {
	System.err.println(msg)
	exitProcess(1)
}

private fun failCmd(msg: String): Nothing =
	fail("$msg\nTry one of these commands: [localdir, shareddatadir, sharedexecdir, container, binds, heapmib, database_memgb, jmx, activejobs, summary]")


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
		Config.instance.slurm?.logins?.map { it.key }?.distinct()?.forEach { add(it) }
		addAll(Config.instance.web.workflowDirs)
		Config.instance.slurm?.templatesDir?.let { add(it) }
	}
	println(paths.joinToString(" ") { "--bind \"$it\"" })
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
}

/**
 * One line per nextPYP job that has not finished:
 * JOB <status> <container path or empty> <cluster name> <os user>
 * The shell upgrade uses this. A connection failure exits non-zero so the
 * shell can fall back to squeue.
 */
private fun printActiveJobs() {
	try {
		val logs = Database.instance.cluster.log.findParentsWithoutResult()
		var running = 0
		for (doc in logs) {
			if (doc.getString("submitFailure") != null) {
				continue
			}
			val history = doc.get("history") as? List<*> ?: continue
			val last = history.lastOrNull() as? List<*> ?: continue
			val statusId = last.getOrNull(0) as? String ?: continue
			if (statusId == "ended" || statusId == "finished" || statusId == "abandoned") {
				continue
			}
			val id = doc.getString("_id") ?: continue
			val launch = Database.instance.cluster.launches.get(
				id,
				Projections.include("containerPath", "clusterName", "osUsername")
			)
			val path = launch?.getString("containerPath") ?: ""
			val name = launch?.getString("clusterName") ?: ""
			val owner = launch?.getString("osUsername") ?: ""
			println("JOB\t$statusId\t$path\t$name\t$owner")
			running += 1
		}
		if (running == 0) {
			println("No nextPYP jobs are running.")
		}
	} catch (t: Throwable) {
		System.err.println("activejobs: ${t.message ?: t::class.simpleName}")
		exitProcess(1)
	}
}
