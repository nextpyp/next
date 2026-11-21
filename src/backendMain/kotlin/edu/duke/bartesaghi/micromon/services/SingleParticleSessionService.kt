package edu.duke.bartesaghi.micromon.services

import com.google.inject.Inject
import edu.duke.bartesaghi.micromon.*
import edu.duke.bartesaghi.micromon.auth.allowedPathOrThrow
import edu.duke.bartesaghi.micromon.auth.authOrThrow
import edu.duke.bartesaghi.micromon.mongo.Database
import edu.duke.bartesaghi.micromon.sessions.AuthInfo
import edu.duke.bartesaghi.micromon.sessions.Session
import edu.duke.bartesaghi.micromon.sessions.SingleParticleSession
import edu.duke.bartesaghi.micromon.sessions.auth
import io.ktor.application.*
import io.kvision.remote.ServiceException


actual class SingleParticleSessionService : ISingleParticleSessionService, Service {

	@Inject
	override lateinit var call: ApplicationCall


	private val sessionRoots = listOf(Session.defaultDir())


	fun auth(sessionId: String, permission: SessionPermission): AuthInfo<SingleParticleSession> =
		auth<SingleParticleSession>(sessionId, permission)

	override suspend fun list(): List<SingleParticleSessionData> = sanitizeExceptions {

		val user = call.authOrThrow()
		val groupsById = Database.instance.groups.getAll().associateBy { it.idOrThrow }
		return Session.listReadableByType(user, SingleParticleSession)
			.filterIsInstance<SingleParticleSession>()
			.map { it.data(user, groupsById) }
	}

	override suspend fun create(args: SingleParticleSessionArgs): SingleParticleSessionData = sanitizeExceptions {

		val user = call.authOrThrow()
		user.authPermissionOrThrow(User.Permission.EditSession)

		// make sure the user can choose that path
		args.path.allowedPathOrThrow(user, extraAllowedRoots=sessionRoots)

		// create the session
		val session = SingleParticleSession(user.id)
		session.args.next = args
		session.create()

		return session.data(user)
	}

	override suspend fun edit(sessionId: String, args: SingleParticleSessionArgs): SingleParticleSessionData = sanitizeExceptions {

		val (user, session) = auth(sessionId, SessionPermission.Write)
		session.args.next = args
		session.update()

		return session.data(user)
	}

	override suspend fun get(sessionId: String): SingleParticleSessionData = sanitizeExceptions {
		val (user, session) = auth(sessionId, SessionPermission.Read)
		return session.data(user)
	}

	override suspend fun delete(sessionId: String) = sanitizeExceptions {

		val session = auth(sessionId, SessionPermission.Write).session

		// don't delete sessions that are currently running
		if (SessionDaemon.values().any { session.isRunning(it) }) {
			throw ServiceException("Session is currently running and can't be deleted. Stop the session before deleting it.")
		}

		session.delete()
	}

	override suspend fun getArgs(): String = sanitizeExceptions {
		call.authOrThrow()
		return SingleParticleSession.args().toJson()
	}

	override suspend fun copy(sessionId: String, args: CopySessionArgs): SingleParticleSessionData = sanitizeExceptions {

		val (user, session) = auth(sessionId, SessionPermission.Write)

		// make sure the user can choose that path
		args.path.allowedPathOrThrow(user, extraAllowedRoots=sessionRoots)

		// make a copy of the session and save it
		val newSession = SingleParticleSession(user.id)
		newSession.args.next = session.args.newestOrThrow().args
			.copy(
				name = args.name,
				path = args.path
			)
		// keep the copy on the same cluster
		newSession.slurmLogin = session.slurmLogin
		newSession.create()

		return newSession.data(user)
	}
}
