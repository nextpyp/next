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

	/** A limit the Setup tab can edit. [min] is null for an on/off setting. */
	class Limit(
		val key: String,
		val label: String,
		val help: String,
		val min: Int?,
		val value: (Config.Web) -> Any?
	) {
		val isBool: Boolean get() = min == null
	}

	val limits = listOf(
		Limit(
			"web.maxProjectsPerUser", "Projects per user",
			"The most projects one user may own.",
			1, { it.maxProjectsPerUser }
		),
		Limit(
			"web.allowParallelJobRuns", "Run blocks of a project at the same time",
			"Off runs one block per project at a time, which makes the limits below a total for each user.",
			null, { it.allowParallelJobRuns }
		),
		Limit(
			"web.maxCpusPerJob", "Threads per job",
			"The most threads one job may hold at once. Split tasks beyond it wait their turn.",
			1, { it.maxCpusPerJob }
		),
		Limit(
			"web.maxGpusPerJob", "GPUs per job",
			"The most GPUs one job may hold at once. 0 refuses GPU jobs.",
			0, { it.maxGpusPerJob }
		),
		Limit(
			"web.maxCpusPerGpu", "Threads per GPU",
			"The most threads a GPU job may ask for, for each GPU it asks for.",
			1, { it.maxCpusPerGpu }
		),
		Limit(
			"web.maxMemoryGiBPerCpu", "Memory per thread (GB)",
			"The most memory a job may ask for, for each thread it asks for.",
			1, { it.maxMemoryGiBPerCpu }
		),
	)

	/**
	 * The problem with a value for a limit, or null when it is fine.
	 * An empty value removes the limit.
	 */
	fun limitProblem(limit: Limit, value: String): String? {
		val v = value.trim()
		val min = limit.min
		return if (min == null) {
			if (v == "true" || v == "false") null else "${limit.key} must be true or false."
		} else if (v.isEmpty()) {
			null
		} else {
			val n = v.toIntOrNull()
			when {
				n == null -> "${limit.key} must be a whole number, or empty for no limit."
				n < min -> "${limit.key} must be at least $min, or empty for no limit."
				else -> null
			}
		}
	}

	fun readLimits(web: Config.Web, pending: Map<String,String>): List<SetupLimit> =
		limits.map { limit ->
			SetupLimit(
				key = limit.key,
				label = limit.label,
				help = limit.help,
				isBool = limit.isBool,
				min = limit.min,
				value = limit.value(web)?.toString() ?: "",
				pending = pending[limit.key]
			)
		}

	/** The key = "value" lines of a pending file. */
	fun parsePending(text: String): Map<String,String> =
		text.lines()
			.filter { !it.trimStart().startsWith("#") && it.contains('=') }
			.associate { line ->
				val (key, value) = line.split('=', limit = 2)
				key.trim() to value.trim().removeSurrounding("\"")
			}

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
		val pendingFile = config.web.localDir.resolve("pending").resolve("config.toml")
		val pending = Files.isRegularFile(pendingFile)
		val pendingValues = try {
			if (pending) parsePending(Files.readString(pendingFile)) else emptyMap()
		} catch (t: Throwable) {
			emptyMap()
		}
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
			items = items(bindsEmpty, hostLocal, config.web.auth, slurm, webhostWarning, fetchState, pending, latest, installed, fetch),
			limits = readLimits(config.web, pendingValues)
		)
	}

	fun savePending(userId: String, changes: List<PendingChange>) {
		for (change in changes) {
			if (secret.containsMatchIn(change.key)) {
				throw io.kvision.remote.ServiceException(
					"A secret cannot be saved here. Set it with: nextpyp config set ${change.key}"
				)
			}
			limits.firstOrNull { it.key == change.key }?.let { limit ->
				limitProblem(limit, change.value)?.let { throw io.kvision.remote.ServiceException(it) }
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
