package edu.duke.bartesaghi.micromon.transfers

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext


/**
 * One-at-a-time gate for the transfer work that stays in the website process:
 * export metadata dumps, copy metadata clones, and import database inserts.
 * File copies stay on SLURM and are not gated here.
 *
 * Waiters run in arrival order. A transfer stopped while it is waiting does not
 * run when its turn arrives.
 */
internal class WebsiteWorkQueue(
	private val permits: Semaphore = Semaphore(permits = 1)
) {

	suspend fun run(
		markWaiting: suspend () -> Unit,
		stillActive: suspend () -> Boolean,
		block: suspend () -> Unit
	): Boolean {
		var held = permits.tryAcquire()
		try {
			if (!held) {
				markWaiting()
				permits.acquire()
				held = true
			}
			if (!stillActive()) {
				return false
			}
			withContext(Dispatchers.IO) {
				block()
			}
			return true
		} finally {
			if (held) {
				permits.release()
			}
		}
	}
}


object TransferWebsiteQueue {

	private val queue = WebsiteWorkQueue()

	/**
	 * @return false when the transfer was stopped before its turn, and the body did not run.
	 */
	suspend fun run(transfer: ProjectTransfer, block: suspend () -> Unit): Boolean =
		queue.run(
			markWaiting = { markQueued(transfer.id) },
			stillActive = { ProjectTransfer.get(transfer.id)?.isActive() == true },
			block = block
		)

	private suspend fun markQueued(transferId: String) {
		val current = ProjectTransfer.get(transferId) ?: return
		if (!current.isActive()) {
			return
		}
		current.progress = current.progress.copy(
			phase = "queued",
			message = "Waiting for another transfer"
		)
		if (!current.save()) {
			return
		}
		ProjectTransferEvents.fire(current.toData())
	}
}
