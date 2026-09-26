package edu.duke.bartesaghi.micromon.mongo

import com.mongodb.client.MongoDatabase
import com.mongodb.client.model.*
import edu.duke.bartesaghi.micromon.pyp.*
import edu.duke.bartesaghi.micromon.services.*
import org.bson.Document


class ParticleLists(db: MongoDatabase) {

	private val collection = db.getCollection("particleLists")

	init {
		collection.createIndex(Document().apply {
			this["ownerId"] = 1
		})
	}

	private fun filter(ownerId: String, name: String) =
		Filters.eq("_id", "$ownerId/$name")

	private fun filterOwner(ownerId: String) =
		Filters.eq("ownerId", ownerId)

	fun get(ownerId: String, name: String): ParticlesList? =
		collection
			.find(filter(ownerId, name))
			.firstOrNull()
			?.let { ParticlesList.fromDoc(it) }

	fun getOrThrow(ownerId: String, name: String): ParticlesList =
		get(ownerId, name)
			?: throw NoSuchElementException("no particles list with ownerId=$ownerId and name=$name")

	fun getAll(ownerId: String): List<ParticlesList> =
		collection
			.find(filterOwner(ownerId))
			.useCursor { cursor ->
				cursor
					.map { ParticlesList.fromDoc(it) }
					.toList()
			}

	fun createIfNeeded(list: ParticlesList): Boolean =
		trapDuplicateKeyException {
			collection.insertOne(list.toDoc())
		}

	fun delete(ownerId: String, name: String) {
		collection.deleteOne(filter(ownerId, name))
	}

	fun deleteAll(ownerId: String) {
		collection.deleteMany(filterOwner(ownerId))
	}

	fun copyAll(srcOwnerId: String, dstOwnerId: String) {
		collection
			.find(filterOwner(srcOwnerId))
			.useCursor { docs ->
				for (doc in docs) {
					val name = doc.getString("name")
					collection.replaceOne(
						filter(dstOwnerId, name),
						doc.apply {
							set("_id", "$dstOwnerId/$name")
							set("ownerId", dstOwnerId)
						},
						ReplaceOptions().upsert(true)
					)
				}
			}
	}

	private fun ParticlesList.toDoc() = Document().apply {
		this["_id"] = "$ownerId/$name"
		this["ownerId"] = ownerId
		this["name"] = name
		this["type"] = type.id
		this["source"] = source.id
	}

	private fun ParticlesList.Companion.fromDoc(doc: Document): ParticlesList =
		ParticlesList(
			ownerId = doc.getString("ownerId"),
			name = doc.getString("name"),
			type = ParticlesType.getOrThrow(doc.getString("type")),
			source = ParticlesSource.getOrThrow(doc.getString("source"))
		)
}


class SavedParticles<T>(
	val version: ParticlesVersion = ParticlesVersion.DEFAULT,
	val saved: Map<Int,T> = HashMap()
): Map<Int,T> by saved


class Particles(db: MongoDatabase) {

	companion object {

		object Keys {
			const val ownerId = "ownerId"
			const val name = "name"
			const val datumId = "datumId"
			const val nextId = "nextId"
			const val particles = "particles"
			// NOTE: this used to be used for this virions, but now it's for any particle with segmentation thresholds
			//       but don't change database keys unless you really need to
			const val threshold = "virionThreshold"
			const val version = "version"
		}
	}

	private val collection = db.getCollection("particles")

	init {
		collection.createIndex(Document().apply {
			this[Keys.ownerId] = 1
		})
		collection.createIndex(Document().apply {
			this[Keys.ownerId] = 1
			this[Keys.name] = 1
		})
	}


	private fun particleKey(particleId: Int): String =
		"$particleId"
		// just convert the int directly to a string
		// integer-looking string keys are apparently just fine in mongo

	private fun particleQualifiedKey(particleId: Int): String =
		"${Keys.particles}.${particleKey(particleId)}"

	private fun particleQualifiedKeyPath(particleId: Int, subKey: String): String =
		"${particleQualifiedKey(particleId)}.$subKey"

	private fun particleId(particleKey: String): Int? =
		particleKey.toIntOrNull()


	private fun filter(ownerId: String, name: String, datumId: String) =
		Filters.eq("_id", "$ownerId/$name/$datumId")

	private fun filterList(ownerId: String, name: String) =
		Filters.and(
			filterOwner(ownerId),
			Filters.eq(Keys.name, name)
		)

	private fun filterOwner(ownerId: String) =
		Filters.eq(Keys.ownerId, ownerId)

	fun getParticlesVersion(ownerId: String, name: String, datumId: String): ParticlesVersion? =
		collection
			.find(filter(ownerId, name, datumId))
			.firstOrNull()
			?.let { doc -> ParticlesVersion[doc.getInteger(Keys.version)] }

	private fun <T> getParticles(ownerId: String, name: String, datumId: String, mapper: (Document) -> T?): SavedParticles<T>? =
		collection
			.find(filter(ownerId, name, datumId))
			.firstOrNull()
			?.let { doc ->
				val version = ParticlesVersion[doc.getInteger(Keys.version)]
				val saved = doc.getDocument(Keys.particles)
					?.entries
					?.mapNotNull m@{ (key, value) ->
						val particleId = particleId(key)
							?: return@m null
						val particle = (value as? Document)
							?.let(mapper)
							?: return@m null
						particleId to particle
					}
					?.associate { it }
					?: emptyMap()
				SavedParticles(version, saved)
			}

	fun getParticles2D(ownerId: String, name: String, datumId: String): SavedParticles<Particle2DUntyped>? =
		getParticles(ownerId, name, datumId) { doc ->
			Particle2DUntyped.fromDoc(doc)
		}

	fun getParticles3D(ownerId: String, name: String, datumId: String): SavedParticles<Particle3DUntyped>? =
		getParticles(ownerId, name, datumId) { doc ->
			Particle3DUntyped.fromDoc(doc)
		}

	fun countParticles(ownerId: String, name: String, datumId: String): Long? =
		collection.aggregate(listOf(
			Aggregates.match(filter(ownerId, name, datumId)),
			Aggregates.project(Document().apply {
				this["count"] = AggregationOperator.Object.keyCountOrZero(Keys.particles)
			})
		))
			.firstOrNull()
			?.getNumberAsLong("count")

	fun countAllParticles(ownerId: String, name: String): Long =
		collection.aggregate(listOf(
			Aggregates.match(filterList(ownerId, name)),
			Aggregates.group(
				null,
				listOf(
					Accumulators.sum("count", AggregationOperator.Object.keyCountOrZero(Keys.particles))
				)
			)
		))
			.firstOrNull()
			?.getNumberAsLong("count")
			?: 0

	private fun <T> importParticles(ownerId: String, name: String, datumId: String, particles: SavedParticles<T>, mapper: (T) -> Document) {

		val filter = filter(ownerId, name, datumId)

		collection.replaceOne(
			filter,
			Document().apply {
				this[Keys.ownerId] = ownerId
				this[Keys.name] = name
				this[Keys.datumId] = datumId
				this[Keys.version] = particles.version.number
				this[Keys.nextId] = particles.size + 1
				this[Keys.particles] = Document().apply {
					for ((particleId, particle) in particles.saved) {
						this[particleKey(particleId)] = mapper(particle)
					}
				}
			},
			ReplaceOptions().upsert(true)
		)
	}

	fun importParticles2D(ownerId: String, name: String, datumId: String, particles: SavedParticles<Particle2D>) =
		importParticles(ownerId, name, datumId, particles) {
			Document().apply {
				it.toDoc(this)
			}
		}

	fun importParticles3D(ownerId: String, name: String, datumId: String, particles: SavedParticles<Particle3D>) =
		importParticles(ownerId, name, datumId, particles) {
			Document().apply {
				it.toDoc(this)
			}
		}


	private fun addParticle(ownerId: String, name: String, datumId: String, doccer: Document.() -> Unit): Int {

		val filter = filter(ownerId, name, datumId)
		val particleDoc = Document().apply { doccer() }

		// nextId is "next to assign". Both the new nextId and the particle key read the
		// pre-update field in this $set stage, so the first particle is 1 and nextId becomes 2.
		fun nextToAssign() =
			Document("\$ifNull", listOf("\$${Keys.nextId}", 1))

		val after = collection.findOneAndUpdate(
			filter,
			listOf(
				Document("\$set", Document()
					.append(Keys.ownerId, Document("\$ifNull", listOf("\$${Keys.ownerId}", ownerId)))
					.append(Keys.name, Document("\$ifNull", listOf("\$${Keys.name}", name)))
					.append(Keys.datumId, Document("\$ifNull", listOf("\$${Keys.datumId}", datumId)))
					.append(Keys.version, Document("\$ifNull", listOf("\$${Keys.version}", ParticlesVersion.Unbinned.number)))
					.append(Keys.nextId, Document("\$add", listOf(nextToAssign(), 1)))
					.append(Keys.particles, Document("\$mergeObjects", listOf(
						Document("\$ifNull", listOf("\$${Keys.particles}", Document())),
						// the outer list is the operator argument list, so the k/v pair
						// needs its own list to arrive as the array $arrayToObject requires
						Document("\$arrayToObject", listOf(listOf(
							Document("k", Document("\$toString", nextToAssign()))
								.append("v", particleDoc)
						)))
					)))
				)
			),
			FindOneAndUpdateOptions()
				.upsert(true)
				.returnDocument(ReturnDocument.AFTER)
		) ?: throw IllegalStateException("particle upsert returned no document for $ownerId/$name/$datumId")

		val nextId = after.getNumberAsInt(Keys.nextId)
			?: throw IllegalStateException("particle upsert left nextId unset for $ownerId/$name/$datumId")
		return nextId - 1
	}

	fun addParticle2D(ownerId: String, name: String, datumId: String, particle: Particle2D) =
		addParticle(ownerId, name, datumId) {
			particle.toDoc(this)
		}

	fun addParticle3D(ownerId: String, name: String, datumId: String, particle: Particle3D) =
		addParticle(ownerId, name, datumId) {
			particle.toDoc(this)
		}

	fun deleteParticle(ownerId: String, name: String, datumId: String, particleId: Int) {
		collection.updateOne(
			filter(ownerId, name, datumId),
			Updates.unset(particleQualifiedKey(particleId))
		)
	}

	fun deleteAllParticles(ownerId: String, name: String) {
		collection.deleteMany(filterList(ownerId, name))
	}

	fun deleteAllParticles(ownerId: String) {
		collection.deleteMany(filterOwner(ownerId))
	}

	private fun <T> importMetadata(ownerId: String, name: String, datumId: String, metadata: Map<Int,T>, mapper: (T) -> List<Pair<String,Any>>) {

		val updates = metadata
			.entries
			.flatMap { (particleId, m) ->
				mapper(m)
					.map { (key, value) ->
						Updates.set(particleQualifiedKeyPath(particleId, key), value)
					}
			}

		// can't update with zero updates (mongo throws an error),
		// so we don't need to do anything here
		if (updates.isEmpty()) {
			return
		}

		collection.updateOne(
			filter(ownerId, name, datumId),
			Updates.combine(updates),
			UpdateOptions().upsert(true)
		)
	}

	private fun setMetadata(ownerId: String, name: String, datumId: String, particleId: Int, key: String, value: Any?) {
		collection.updateOne(
			filter(ownerId, name, datumId),
			if (value != null) {
				Updates.set(particleQualifiedKeyPath(particleId, key), value)
			} else {
				Updates.unset(particleQualifiedKeyPath(particleId, key))
			}
		)
	}


	fun importThresholds(ownerId: String, name: String, datumId: String, thresholds: Map<Int,Int>) =
		importMetadata(ownerId, name, datumId, thresholds) { threshold ->
			listOf(
				Keys.threshold to threshold
			)
		}

	fun setThreshold(ownerId: String, name: String, datumId: String, particleId: Int, threshold: Int?) =
		setMetadata(ownerId, name, datumId, particleId, Keys.threshold, threshold)

	fun getThresholds(ownerId: String, name: String, datumId: String): Map<Int,Int>? =
		getParticles(ownerId, name, datumId) { doc ->
			doc.getInteger(Keys.threshold)
		}
		?.saved

	fun copyAllParticles(ownerId: String, name: String, newName: String) {
		collection
			.find(filterList(ownerId, name))
			.useCursor { cursor ->
				for (doc in cursor) {

					val datumId = doc.getString(Keys.datumId)
						?: continue

					// re-insert the doc with a new name
					doc["_id"] = "$ownerId/$newName/$datumId"
					doc[Keys.name] = newName

					collection.insertOne(doc)
				}
			}
	}

	fun copyAllParticles(srcOwnerId: String, dstOwnerId: String) {
		collection
			.find(filterOwner(srcOwnerId))
			.useCursor { docs ->
				for (doc in docs) {
					val name = doc.getString(Keys.name)
					val datumId = doc.getString(Keys.datumId)
					collection.replaceOne(
						filter(dstOwnerId, name, datumId),
						doc.apply {
							set("_id", "$dstOwnerId/$name/$datumId")
							set(Keys.ownerId, dstOwnerId)
						},
						ReplaceOptions().upsert(true)
					)
				}
			}
	}

	fun renameAll(ownerId: String, oldName: String, newName: String) {
		collection
			.find(filterList(ownerId, oldName))
			.useCursor { docs ->
				for (doc in docs) {
					val datumId = doc.getString(Keys.datumId)
					collection.insertOne(
						doc.apply {
							set("_id", "$ownerId/$newName/$datumId")
							set(Keys.name, newName)
						}
					)
					collection.deleteOne(filter(ownerId, oldName, datumId))
				}
			}
	}
}


private fun Particle2D.toDoc(doc: Document) {
	doc["x"] = x.v
	doc["y"] = y.v
	doc["r"] = r.v
}
private fun Particle2DUntyped.Companion.fromDoc(doc: Document) =
	Particle2DUntyped(
		x = doc.getNumberAsIntOrThrow("x"),
		y = doc.getNumberAsIntOrThrow("y"),
		r = doc.getDouble("r"),
	)

private fun Particle3D.toDoc(doc: Document) {
	doc["x"] = x.v
	doc["y"] = y.v
	doc["z"] = z.v
	doc["r"] = r.v
}
private fun Particle3DUntyped.Companion.fromDoc(doc: Document) =
	Particle3DUntyped(
		x = doc.getNumberAsIntOrThrow("x"),
		y = doc.getNumberAsIntOrThrow("y"),
		z = doc.getNumberAsIntOrThrow("z"),
		r = doc.getDouble("r")
	)
