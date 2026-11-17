package edu.duke.bartesaghi.micromon.services

import edu.duke.bartesaghi.micromon.Config
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant

/**
 * What the Setup tab shows. The website writes only the pending file, never config.toml.
 */
object SetupChecklist {

	private val secret = Regex("(?i)(password|secret|token|sendmail)")

	fun items(
		bindsEmpty: Boolean,
		hostLocal: Boolean,
		auth: AuthType,
		slurm: Boolean,
		webhostWarning: String?,
		fetchState: String?,
		pending: Boolean,
		latest: String?,
		installed: String?,
		fetch: ContainerFetch.Status? = null
	): List<SetupItem> {
		val out = ArrayList<SetupItem>()
		out.add(SetupItem(
			id = "binds",
			title = "Data folders",
			pending = bindsEmpty,
			detail = if (bindsEmpty) {
				"nextPYP can't see any data folders yet."
			} else {
				"Data folders are configured."
			},
			command = "nextpyp config add pyp.binds /path/to/data",
			manual = false
		))
		out.add(SetupItem(
			id = "remote",
			title = "Who can open the website",
			pending = false,
			detail = if (hostLocal) {
				"The website answers on this computer only."
			} else {
				"The website answers on the network."
			},
			command = "nextpyp config set web.host 0.0.0.0",
			manual = false
		))
		out.add(SetupItem(
			id = "auth",
			title = "Sign-in",
			pending = auth == AuthType.None,
			detail = "Authentication is ${auth.id}. A public website should use login.",
			command = "nextpyp config set web.auth login",
			manual = false
		))
		if (slurm) {
			out.add(SetupItem(
				id = "slurm",
				title = "SLURM",
				pending = webhostWarning != null,
				detail = webhostWarning ?: "SLURM is configured.",
				command = "nextpyp config set web.webhost http://hostname:8080",
				manual = webhostWarning != null
			))
			out.add(SetupItem(
				id = "ssh",
				title = "Login host key",
				pending = false,
				detail = "The service account needs a known_hosts entry for each SLURM login host.",
				command = "ssh-keyscan -t ed25519 <host>",
				manual = true
			))
		}
		if (fetchState != null && fetchState != "verified") {
			out.add(SetupItem(
				id = "fetch",
				title = "Compute container",
				pending = true,
				detail = ContainerFetch.explain(fetch ?: ContainerFetch.Status(fetchState)),
				command = if (fetchState == "failed") {
					ContainerFetch.resumeCommand
				} else {
					ContainerFetch.watchCommand
				},
				manual = true
			))
		}
		if (latest != null) {
			out.add(SetupItem(
				id = "update",
				title = "Update available",
				pending = true,
				detail = "nextPYP $latest is available. This install is ${installed ?: "unknown"}.",
				command = "sudo nextpyp upgrade",
				manual = true
			))
		}
		if (pending) {
			out.add(SetupItem(
				id = "pending",
				title = "Saved changes",
				pending = true,
				detail = "Configuration changes are waiting.",
				command = "nextpyp config apply",
				manual = true
			))
		}
		return out
	}

	fun read(): SetupStatus {
		val config = Config.instance
		val bindsEmpty = config.pyp.binds.isEmpty()
		val hostLocal = config.web.host == "127.0.0.1" || config.web.host == "::1" || config.web.host == "localhost"
		val slurm = config.slurm != null
		val webhostWarning = if (slurm && (config.web.webhost.contains("127.0.0.1") || config.web.webhost.contains("localhost"))) {
			"web.webhost still points at this machine, so cluster jobs cannot call the website."
		} else {
			null
		}
		val fetch = readFetch(config)
		val fetchState = fetch?.state
		val pending = Files.isRegularFile(config.web.localDir.resolve("pending").resolve("config.toml"))
		val installed = readInstalledVersion(config)
		val latest = readLatest(config, installed)
		return SetupStatus(
			configPath = try { Config.hostPath() } catch (t: Throwable) { config.web.sharedExecDir.resolve("config.toml").toString() },
			bindsEmpty = bindsEmpty,
			hostIsLocalOnly = hostLocal,
			authType = config.web.auth,
			formsEnabled = config.web.auth != AuthType.None,
			slurmConfigured = slurm,
			webhostWarning = webhostWarning,
			publicUrl = config.web.publicUrl.orEmpty(),
			installedVersion = installed,
			latestVersion = latest,
			fetchState = fetchState,
			pendingConfig = pending,
			items = items(bindsEmpty, hostLocal, config.web.auth, slurm, webhostWarning, fetchState, pending, latest, installed, fetch)
		)
	}

	fun savePending(userId: String, changes: List<PendingChange>) {
		for (change in changes) {
			if (secret.containsMatchIn(change.key)) {
				throw io.kvision.remote.ServiceException(
					"A secret cannot be saved here. Set it with: nextpyp config set ${change.key}"
				)
			}
			if (change.key == "web.publicUrl") {
				val trimmed = change.value.trim()
				if (trimmed.isNotEmpty() && !trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
					throw io.kvision.remote.ServiceException(
						"web.publicUrl must start with http:// or https://"
					)
				}
			}
		}
		val dir = Config.instance.web.localDir.resolve("pending")
		Files.createDirectories(dir)
		val file = dir.resolve("config.toml")
		val body = buildString {
			append("# user = ").append(userId).append('\n')
			append("# time = ").append(Instant.now()).append('\n')
			if (Files.isRegularFile(file)) {
				Files.readAllLines(file).forEach { line ->
					if (!line.startsWith("# user =") && !line.startsWith("# time =")) {
						val replaced = changes.any { line.startsWith("${it.key} =") || line.startsWith("${it.key}=") }
						if (!replaced) {
							append(line).append('\n')
						}
					}
				}
			}
			for (change in changes) {
				val safe = change.value.replace("\"", "")
				append(change.key).append(" = \"").append(safe).append("\"\n")
			}
		}
		Files.writeString(file, body)
		try {
			Files.setPosixFilePermissions(file, setOf(
				PosixFilePermission.OWNER_READ,
				PosixFilePermission.OWNER_WRITE,
				PosixFilePermission.GROUP_READ,
				PosixFilePermission.OTHERS_READ
			))
		} catch (t: Throwable) {
			// Windows and some containers have no POSIX permissions.
		}
	}

	private fun readFetch(config: Config): ContainerFetch.Status? =
		try {
			ContainerFetch.read(config.web.sharedExecDir.resolve("containers"))
		} catch (t: Throwable) {
			null
		}

	private fun readInstalledVersion(config: Config): String? {
		val path = config.web.sharedExecDir.resolve("installed.toml")
		if (!Files.isRegularFile(path)) {
			return null
		}
		return Files.readAllLines(path)
			.firstOrNull { it.trim().startsWith("version") }
			?.substringAfter("=")
			?.trim()
			?.trim('"')
	}

	private fun readLatest(config: Config, installed: String?): String? {
		val path = config.web.localDir.resolve("version-check.json")
		if (!Files.isRegularFile(path)) {
			return null
		}
		val text = Files.readString(path)
		val latest = Regex(""""latest"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1) ?: return null
		return VersionInfo.newer(installed, listOf(latest))
	}
}
