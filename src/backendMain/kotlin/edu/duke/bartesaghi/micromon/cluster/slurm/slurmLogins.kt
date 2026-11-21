package edu.duke.bartesaghi.micromon.cluster.slurm

import edu.duke.bartesaghi.micromon.Config
import io.kvision.remote.ServiceException


/**
 * Validate a SLURM login node (cluster) id chosen for a project or session.
 * Blank means "follow the server default" and is stored as null.
 */
fun checkedSlurmLogin(id: String?): String? {
	if (id.isNullOrBlank()) {
		return null
	}
	val slurm = Config.instance.slurm
		?: throw ServiceException("SLURM is not configured on this server")
	if (slurm.loginById[id] == null) {
		throw ServiceException("Unknown SLURM login node \"$id\"")
	}
	return id
}
