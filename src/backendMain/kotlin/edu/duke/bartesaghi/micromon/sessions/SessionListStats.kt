package edu.duke.bartesaghi.micromon.sessions

import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.mongo.Micrographs
import edu.duke.bartesaghi.micromon.mongo.getNumberAsLong
import org.bson.Document


/**
 * Cached per-session numbers for the sessions list page.
 * Recomputed when marked stale (new micrographs/tilts, or a data wipe).
 */
data class SessionListStats(
	val numItems: Long,
	val numFramesOrTilts: Long,
	val recentDataId: String?
) {

	fun toDoc() = Document().apply {
		set("numItems", numItems)
		set("numFramesOrTilts", numFramesOrTilts)
		if (recentDataId != null) {
			set("recentDataId", recentDataId)
		}
	}

	companion object {

		fun empty() =
			SessionListStats(0, 0, null)

		fun fromDoc(doc: Document) = SessionListStats(
			numItems = doc.getNumberAsLong("numItems") ?: 0L,
			numFramesOrTilts = doc.getNumberAsLong("numFramesOrTilts") ?: 0L,
			recentDataId = doc.getString("recentDataId")
		)

		/** Batch-refresh any sessions whose cached list stats are missing or stale. */
		fun refreshStale(sessions: List<Session>) {
			val stale = sessions.filter { it.listStats == null || it.listStatsStale }
			if (stale.isEmpty()) {
				return
			}

			val spa = stale.filterIsInstance<SingleParticleSession>()
			if (spa.isNotEmpty()) {
				val ids = spa.map { it.idOrThrow }
				val counts = Database.instance.micrographs.countsByJobIds(ids)
				val recentIds = Database.instance.micrographs.recentIdsByJobIds(ids, 1)
				for (session in spa) {
					val id = session.idOrThrow
					val count = counts[id] ?: Micrographs.Counts(0, 0)
					session.storeListStats(SessionListStats(
						numItems = count.numMicrographs,
						numFramesOrTilts = count.numFrames,
						recentDataId = recentIds[id]?.firstOrNull()
					))
				}
			}

			val tomo = stale.filterIsInstance<TomographySession>()
			if (tomo.isNotEmpty()) {
				val ids = tomo.map { it.idOrThrow }
				val counts = Database.instance.tiltSeries.countsByJobIds(ids)
				val tiltCounts = Database.instance.tiltSeriesDriftMetadata.countTiltsByOwnerIds(ids)
				val recentIds = Database.instance.tiltSeries.recentIdsByJobIds(ids, 1)
				for (session in tomo) {
					val id = session.idOrThrow
					session.storeListStats(SessionListStats(
						numItems = counts[id] ?: 0L,
						numFramesOrTilts = tiltCounts[id] ?: 0L,
						recentDataId = recentIds[id]?.firstOrNull()
					))
				}
			}
		}
	}
}
