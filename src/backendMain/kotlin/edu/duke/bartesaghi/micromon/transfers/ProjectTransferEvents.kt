package edu.duke.bartesaghi.micromon.transfers

import edu.duke.bartesaghi.micromon.Backend
import edu.duke.bartesaghi.micromon.services.ProjectTransferData
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong


/** Fans transfer progress out to open project and dashboard sockets. */
object ProjectTransferEvents {

	fun interface Listener {
		suspend fun onUpdate(transfer: ProjectTransferData)
	}

	private class Registration(
		val userId: String?,
		val projectId: String?,
		val listener: Listener
	)

	private val registrations = ConcurrentHashMap<Long, Registration>()
	private val ids = AtomicLong(1)

	/** Null user/project listens to every transfer (the dashboard). */
	fun add(userId: String?, projectId: String?, listener: Listener): Long {
		val id = ids.getAndIncrement()
		registrations[id] = Registration(userId, projectId, listener)
		return id
	}

	fun remove(id: Long) {
		registrations.remove(id)
	}

	suspend fun fire(transfer: ProjectTransferData) {
		for (registration in registrations.values) {
			if (registration.userId != null &&
				(registration.userId != transfer.userId || registration.projectId != transfer.projectId)
			) {
				continue
			}
			try {
				registration.listener.onUpdate(transfer)
			} catch (t: Throwable) {
				Backend.log.warn("Project transfer listener failed", t)
			}
		}
	}
}
