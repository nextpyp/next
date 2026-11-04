package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.cluster.ClusterJob


/**
 * Picks the login node that will run sbatch for a job.
 *
 * A dependency is a SLURM job id, and those ids only exist inside one controller.
 * Logins that share an [Config.Slurm.Login.instance] are treated as that same controller.
 * A missing dependency login id is a job submitted before login nodes were recorded,
 * and is treated as the configured default login.
 */
object SlurmTargets {

	fun choose(
		requestedId: String?,
		dependencyLoginIds: List<String?>,
		logins: List<Config.Slurm.Login>,
		defaultLoginId: String,
	): Config.Slurm.Login {
		val byId = logins.associateBy { it.id }
		val defaultLogin = byId[defaultLoginId]
			?: throw ClusterJob.ValidationFailedException("SLURM default login \"$defaultLoginId\" is not configured")
		fun lookup(id: String): Config.Slurm.Login =
			byId[id]
				?: if (id == "default") {
					defaultLogin
				} else {
					throw ClusterJob.ValidationFailedException(
						"Unknown SLURM login node \"$id\". Configured logins: ${logins.joinToString { it.id }}"
					)
				}
		val requested = requestedId?.takeIf { it.isNotBlank() }?.let { lookup(it) }
		val depLogins = dependencyLoginIds.map { id ->
			if (id.isNullOrBlank()) defaultLogin else lookup(id)
		}
		val depInstances = depLogins.map { it.instance }.distinct()
		if (depInstances.size > 1) {
			throw ClusterJob.ValidationFailedException(
				"This job depends on jobs submitted to different SLURM instances (${depInstances.joinToString()}). " +
					"A SLURM dependency only works inside one controller."
			)
		}
		val depInstance = depInstances.singleOrNull()
		if (requested != null && depInstance != null && requested.instance != depInstance) {
			throw ClusterJob.ValidationFailedException(
				"This job is set to login \"${requested.id}\" (SLURM instance ${requested.instance}), " +
					"but its dependencies were submitted to instance $depInstance."
			)
		}
		if (requested != null) {
			return requested
		}
		return depLogins.firstOrNull() ?: defaultLogin
	}
}
