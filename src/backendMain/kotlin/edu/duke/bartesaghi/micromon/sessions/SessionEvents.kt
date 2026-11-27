package edu.duke.bartesaghi.micromon.sessions

import edu.duke.bartesaghi.micromon.cluster.ClusterJob
import edu.duke.bartesaghi.micromon.pyp.ArgValues
import edu.duke.bartesaghi.micromon.pyp.TwoDClasses
import edu.duke.bartesaghi.micromon.services.ClusterJobResultType
import edu.duke.bartesaghi.micromon.services.SessionDaemon


/**
 * Collects and translates session events from various sources, like ClusterJob and PypService
 */
class SessionEvents {

	inner class Listener(val sessionId: String) : AutoCloseable {

		var onDaemonSubmitted: (suspend (String, SessionDaemon) -> Unit)? = null
		var onDaemonStarted: (suspend (String, SessionDaemon) -> Unit)? = null
		var onDaemonFinished: (suspend (String, SessionDaemon) -> Unit)? = null

		var onJobSubmitted: (suspend (String, String, Int) -> Unit)? = null
		var onJobStarted: (suspend (String) -> Unit)? = null
		var onJobArrayStart: (suspend (String, Int) -> Unit)? = null
		var onJobArrayEnd: (suspend (String, Int, Int, Int) -> Unit)? = null
		var onJobFinished: (suspend (String, ClusterJobResultType) -> Unit)? = null

		var onMicrograph: (suspend (String) -> Unit)? = null
		var onTwoDClasses: (suspend (TwoDClasses) -> Unit)? = null
		var onTiltSeries: (suspend (String) -> Unit)? = null
		var onParams: (suspend (ArgValues) -> Unit)? = null
		var onExport: (suspend (SessionExport) -> Unit)? = null

		override fun close() {
			synchronized(this@SessionEvents) {
				listeners[sessionId]?.remove(this)
			}
		}
	}

	private val listeners = HashMap<String,MutableList<Listener>>()


	init {
		// NOTE: Every cluster job event comes through here, whoever owns the job.
		//       The listeners are what pick out the ones to forward: a job whose owner has someone
		//       listening is a job of a session that some page is showing.
		//       There used to be an extra check against a set of "active" sessions, filled in when a
		//       session started. That set lived in memory, so a website restart emptied it and running
		//       sessions stopped getting events. And it was emptied as soon as the first of a session's
		//       jobs noticed they'd all ended, which dropped the events of the jobs ending alongside it.
		ClusterJob.addListener(object : ClusterJob.Listener {

			override suspend fun onSubmit(clusterJob: ClusterJob) {
				val targets = getListeners(clusterJob.ownerId)
				if (targets.isEmpty()) return

				// get the daemon, if any
				val daemon = SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName)

				// forward message to clients if needed
				if (daemon != null) {
					targets.forEach { it.onDaemonSubmitted?.invoke(clusterJob.idOrThrow, daemon) }
				} else if (clusterJob.webName != null) {
					targets.forEach { it.onJobSubmitted?.invoke(clusterJob.idOrThrow, clusterJob.webName, clusterJob.commands.numJobs) }
				}
			}

			override suspend fun onStart(ownerId: String?, dbid: String) {
				val targets = getListeners(ownerId)
				if (targets.isEmpty()) return

				// get the daemon, if any
				val clusterJob = ClusterJob.get(dbid) ?: return
				val daemon = SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName)

				// forward message to clients if needed
				if (daemon != null) {
					targets.forEach { it.onDaemonStarted?.invoke(dbid, daemon) }
				} else {
					targets.forEach { it.onJobStarted?.invoke(dbid) }
				}
			}

			override suspend fun onStartArray(ownerId: String?, dbid: String, arrayId: Int, numStarted: Int) {
				val targets = getListeners(ownerId)
				if (targets.isEmpty()) return

				val clusterJob = ClusterJob.get(dbid) ?: return
				if (SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName) != null) return

				targets.forEach { it.onJobArrayStart?.invoke(dbid, numStarted) }
			}

			override suspend fun onEndArray(ownerId: String?, dbid: String, arrayId: Int, numEnded: Int, numCanceled: Int, numFailed: Int) {
				val targets = getListeners(ownerId)
				if (targets.isEmpty()) return

				val clusterJob = ClusterJob.get(dbid) ?: return
				if (SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName) != null) return

				targets.forEach { it.onJobArrayEnd?.invoke(dbid, numEnded, numCanceled, numFailed) }
			}

			override suspend fun onEnd(ownerId: String?, dbid: String, resultType: ClusterJobResultType) {
				val targets = getListeners(ownerId)
				if (targets.isEmpty()) return

				// get the daemon, if any
				val clusterJob = ClusterJob.get(dbid) ?: return
				val daemon = SessionDaemon.getByClusterJobClusterName(clusterJob.clusterName)

				// forward message to clients if needed
				if (daemon != null) {
					targets.forEach { it.onDaemonFinished?.invoke(dbid, daemon) }
				} else {
					targets.forEach { it.onJobFinished?.invoke(dbid, resultType) }
				}
			}
		})
	}

	fun addListener(sessionId: String): Listener {
		val listener = Listener(sessionId)
		synchronized(this) {
			listeners.getOrPut(sessionId) { ArrayList() }.add(listener)
		}
		return listener
	}

	/**
	 * Returns a copy, since pages come and go while events are being sent,
	 * and the list itself can't be iterated safely while it changes.
	 */
	fun getListeners(sessionId: String?): List<Listener> {
		sessionId ?: return emptyList()
		return synchronized(this) {
			listeners[sessionId]?.toList() ?: emptyList()
		}
	}
}
