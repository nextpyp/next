package edu.duke.bartesaghi.micromon

import com.sun.management.UnixOperatingSystemMXBean
import edu.duke.bartesaghi.micromon.cluster.Commands
import edu.duke.bartesaghi.micromon.linux.countAmdGpus
import edu.duke.bartesaghi.micromon.linux.countCudaGpus
import edu.duke.bartesaghi.micromon.linux.userprocessor.UserSwitchCommands
import edu.duke.bartesaghi.micromon.services.AuthType
import org.tomlj.Toml
import org.tomlj.TomlTable
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.div
import kotlin.math.max


/**
 * Parses the PYP configuration file.
 * See /pyp/docs/config.rst for a description of the configuration standard.
 */
class Config(toml: String) {

	companion object {

		/** path of the config file on the host (ie, outside of the container */
		fun hostPath(): String =
			System.getenv("PYP_CONFIG_HOST")
				?: throw NoSuchElementException("no host pyp config path")

		private var _instance: Config? = null

		val instance: Config get() =
			_instance ?: install(Config(Paths.get("/var/micromon/config.toml").readString()))

		fun install(config: Config): Config {
			_instance = config
			return config
		}

		fun uninstall() {
			_instance = null
		}
	}

	data class Pyp(
		val container: Path,
		/**
		 * The folder with pyp's code, bound part by part over the container's (see
		 * Container.codeBinds): the one config.toml names, a checkout for development, or
		 * else the pyp-code link beside the container, where the installer puts a release's.
		 */
		val sources: Path,
		/**
		 * True when config.toml names the folder. Jobs then stop when it is not there: code
		 * other than the one asked for must not run in its place. The default folder may be
		 * missing (a release from before code shipped beside the container).
		 */
		val sourcesNamed: Boolean,
		val scratch: Path,
		val binds: List<Path>,
		val cudaLibs: List<Path>,
		val mock: Mock?
	) {
		
		companion object {
			
			val bindsDenyList = listOf(
				"/",
				"/bin/**",
				"/dev/**",
				"/environment/**",
				"/etc/**",
				"/lib/**",
				"/lib64/**",
				"/opt/**",
				"/proc/**",
				"/root/**",
				"/run/**",
				"/sbin/**",
				"/scif/**",
				"/singularity/**",
				"/apptainer/**",
				"/srv/**",
				"/sys/**",
				"/usr/**",
				"/var/**"
			)

			fun isDenied(path: Path): Boolean =
				bindsDenyList.any { denyPathStr ->
					if (denyPathStr.endsWith("/**")) {
						// if two stars, match any subdirectory
						val denyPath = Paths.get(denyPathStr.substring(0, denyPathStr.length - 3))
						path.startsWith(denyPath)
					} else {
						// otherwise, only an exact match
						val denyPath = Paths.get(denyPathStr)
						path == denyPath
					}
				}
		}

		data class Mock(
			val container: Path,
			val exec: Path
		)

		init {
			// check the binds against the denylist
			val deniedBinds = binds.filter { isDenied(it) }
			if (deniedBinds.isNotEmpty()) {
				throw IllegalArgumentException("The following binds are not allowed:\n\t${deniedBinds.joinToString("\n\t")}")
			}
		}
	}
	val pyp: Pyp

	data class Slurm(
		val templatesDir: Path,
		/** Login id used when a project or job does not name one. */
		val defaultLoginId: String,
		val logins: List<Login>,
		/** Login-node backend. Null means use [Web.userSwitch]. */
		val userSwitch: String? = null,
		/** Helper on the login node. The one-file variant points this at the shared copy. */
		val helperPath: Path = Paths.get(UserSwitchCommands.DEFAULT_HELPER),
	) {

		val commandsConfig = Commands.Config()

		val loginById: Map<String,Login> = logins.associateBy { it.id }

		val defaultLogin: Login get() =
			loginById.getValue(defaultLoginId)

		/**
		 * Blank means the configured default login.
		 * An id that is not configured returns null.
		 */
		fun loginForJob(id: String?): Login? =
			when {
				id.isNullOrBlank() -> defaultLogin
				loginById[id] != null -> loginById[id]
				// Jobs submitted through the old single-host config are stored as "default".
				id == "default" -> defaultLogin
				else -> null
			}

		/**
		 * One SSH (or local) endpoint that can run sbatch, squeue, and scancel.
		 * Logins that share [instance] talk to the same SLURM controller, so job ids
		 * and dependencies are only meaningful inside that instance.
		 */
		data class Login(
			val id: String,
			val name: String,
			val instance: String,
			val user: String,
			val host: String?,
			val key: Path,
			val port: Int,
			val maxConnections: Int,
			val timeoutSeconds: Int,
			val path: Path,
		) {

			fun cmd(name: String): String =
				(path / name).toString()

			val cmdSbatch: String get() = cmd("sbatch")
			val cmdScancel: String get() = cmd("scancel")
			val cmdSqueue: String get() = cmd("squeue")
		}
	}
	val slurm: Slurm?

	data class Standalone(
		val availableCpus: Int = defaultAvailableCpus,
		val availableMemoryGiB: Int = defaultAvailableMemoryGiB,
		val availableGpus: Int = defaultAvailableGpus
	) {

		val commandsConfig = Commands.Config()

		companion object {
			val defaultAvailableCpus = max(1, Runtime.getRuntime().availableProcessors() - 1)
			val defaultAvailableMemoryGiB = run {
				val os = ManagementFactory.getOperatingSystemMXBean() as UnixOperatingSystemMXBean
				// by default, only manage 80% of total memory
				val totalBytes = (os.totalPhysicalMemorySize*0.8).toLong()
				(totalBytes/1024/1024/1024).toInt()
			}
			val defaultAvailableGpus = countCudaGpus() + countAmdGpus()
		}
	}
	val standalone: Standalone?

	data class Web(
		val host: String,
		val port: Int,
		val localDir: Path,
		val sharedDir: Path,
		val sharedExecDir: Path,
		val auth: AuthType,
		val webhost: String,
		/**
		 * Browser-facing base URL for human links (alarm notifications).
		 * When null/blank, [webhost] is used. Keep [webhost] as the cluster-reachable URL.
		 */
		val publicUrl: String?,
		val debug: Boolean,
		val cmdSendmail: String?,
		val filesystems: List<Filesystem>,
		val heapMiB: Int,
		val databaseGB: Double,
		val jmx: Boolean,
		val oomdump: Boolean,
		val workflowDirs: List<Path>,
		val demo: Boolean,
		val maxProjectsPerUser: Int?,
		/**
		 * Most cores one cluster job may hold at once, counting every running element of an array.
		 * Null means no limit. Users with the Admin permission are not limited.
		 */
		val maxCpusPerJob: Int? = null,
		/** Most GPUs one cluster job may hold at once. 0 refuses GPU jobs. Null means no limit. */
		val maxGpusPerJob: Int? = null,
		/** Most threads a GPU job may ask for, per GPU it requests. Null means no limit. */
		val maxCpusPerGpu: Int? = null,
		/** Most memory a job may ask for, in GiB per thread it asks for. Null means no limit. */
		val maxMemoryGiBPerCpu: Int? = null,
		/** When true, independent dependency chains can run in parallel; when false, only one job runs per project at a time. */
		val allowParallelJobRuns: Boolean,
		val minPasswordLength: Int,
		/** Peers allowed to supply [authHeader]. Default is loopback only. */
		val trustedProxies: List<String>,
		/** Request header that carries the already-authenticated user id. */
		val authHeader: String,
		/** setuid (default when absent) or sudo. sshkey is only valid on the login node. */
		val userSwitch: String,
		/** PATH given to commands the sudo helper runs. */
		val jobPath: String,
		/** Group allowed to be the target of the helper. */
		val usersGroup: String,
		/** Daily check for a newer release. Air-gapped sites set this false. */
		val updateCheck: Boolean = true
	) {

		data class Filesystem(
			val dir: Path,
			val name: String,
			val lowSpaceAlert: LowSpaceAlert?
		) {
			data class LowSpaceAlert(
				val GiB: Int,
				val intervalHrs: Int,
				val emailAddress: String
			)
		}

		/**
		 * Origin for links people open from alarm notifications.
		 * Strips a trailing `/` or `/#` so callers can always append `/#/…` SPA paths.
		 */
		fun alarmLinkBase(): String {
			val raw = publicUrl?.trim()?.takeIf { it.isNotEmpty() } ?: webhost
			return raw.trimEnd('/')
				.removeSuffix("/#")
				.removeSuffix("#")
				.trimEnd('/')
		}
	}
	val web: Web

	init {

		// parse the TOML
		val doc = Toml.parse(toml)
		if (doc.hasErrors()) {
			throw TomlParseException("TOML parsing failure:\n${doc.errors().joinToString("\n")}")
		}

		web = doc.getTableOrThrow("web").run {
			val host = getString("host") ?: "127.0.0.1"
			// NOTE: for security reasons, we should only bind to localhost by default, rather than all network iterfaces
			val port = getInt("port") ?: 8080
			Web(
				host = host,
				port = port,
				localDir = getStringOrThrow("localDir").toPath(),
				sharedDir = getStringOrThrow("sharedDir").toPath(),
				sharedExecDir = getStringOrThrow("sharedExecDir").toPath(),
				auth = AuthType[getString("auth")] ?: AuthType.Login,
				webhost = getString("webhost") ?: "http://$host:$port",
				publicUrl = getString("publicUrl")?.trim()?.takeIf { it.isNotEmpty() },
				debug = getBoolean("debug") ?: false,
				cmdSendmail = getString("sendmail"),
				filesystems = mapTables("web.filesystem") { table, pos ->
					Web.Filesystem(
						table.getStringOrThrow("path", pos).toPath(),
						table.getStringOrThrow("name", pos),
						table.getTable("lowSpaceAlert")?.run {
							val alertPos = table.inputPositionOf("lowSpaceAlert")
							Web.Filesystem.LowSpaceAlert(
								getIntOrThrow("gib", alertPos),
								getIntOrThrow("hrs", alertPos),
								getStringOrThrow("email", alertPos)
							)
						}
					)
				},
				heapMiB = getInt("heapMiB") ?: 2048,
				databaseGB = getIntoDouble("databaseGB") ?: 1.0,
				jmx = getBoolean("jmx") ?: false,
				oomdump = getBoolean("oomdump") ?: false,
				workflowDirs = getArray("workflowDirs")?.run {
					indices.map { i ->
						getString(i).toPath()
					}
				} ?: emptyList(),
				demo = getBoolean("demo") ?: false,
				maxProjectsPerUser = getInt("maxProjectsPerUser"),
				maxCpusPerJob = getLimit("maxCpusPerJob", 1),
				maxGpusPerJob = getLimit("maxGpusPerJob", 0),
				maxCpusPerGpu = getLimit("maxCpusPerGpu", 1),
				maxMemoryGiBPerCpu = getLimit("maxMemoryGiBPerCpu", 1),
				allowParallelJobRuns = getBoolean("allowParallelJobRuns") ?: true,
				minPasswordLength = getInt("minPasswordLength") ?: 12,
				trustedProxies = getArray("trustedProxies")?.run {
					indices.map { getString(it) }.filter { it.isNotBlank() }
				}?.takeIf { it.isNotEmpty() } ?: listOf("127.0.0.1", "::1"),
				authHeader = getString("authHeader")?.takeIf { it.isNotBlank() } ?: "X-userid",
				userSwitch = (getString("userSwitch")?.trim()?.takeIf { it.isNotEmpty() } ?: "setuid").also {
					if (it != "setuid" && it != "sudo") {
						throw TomlParseException("web.userSwitch must be setuid or sudo")
					}
				},
				jobPath = getString("jobPath")?.trim()?.takeIf { it.isNotEmpty() } ?: UserSwitchCommands.DEFAULT_JOB_PATH,
				usersGroup = getString("usersGroup")?.trim()?.takeIf { it.isNotEmpty() } ?: UserSwitchCommands.DEFAULT_USERS_GROUP,
				updateCheck = getBoolean("updateCheck") ?: true
			)
		}

		pyp = doc.getTableOrThrow("pyp").run {
			val container = getString("container")?.toPath()
				?: (web.sharedExecDir / "containers" / "pyp.sif")
			Pyp(
				container = container,
				// beside the container, where the installer puts it
				sources = getString("sources")?.toPath()
					?: ((container.parent ?: web.sharedExecDir) / "pyp-code"),
				sourcesNamed = getString("sources") != null,
				scratch = getStringOrThrow("scratch").toPath(),
				binds = getArray("binds")?.run {
					indices.map { i ->
						getString(i).toPath()
					}
				} ?: emptyList(),
				// NOTE: there's a `containerExec` option that is used by the pyp launcher, but not the website
				cudaLibs = getArray("cudaLibs")?.run {
					indices.map { i ->
						getString(i).toPath()
					}
				} ?: emptyList(),
				mock = getTable("mock")?.run {
					Pyp.Mock(
						getStringOrThrow("container").toPath(),
						getStringOrThrow("exec").toPath()
					)
				}
			)
		}

		slurm = doc.getTable("slurm")?.let { parseSlurm(it) }

		standalone = doc.getTable("standalone")?.run {
			Standalone(
				availableCpus = getInt("availableCpus") ?: Standalone.defaultAvailableCpus,
				availableMemoryGiB = getInt("availableMemoryGiB") ?: Standalone.defaultAvailableMemoryGiB,
				availableGpus = getInt("availableGpus") ?: Standalone.defaultAvailableGpus
			)
		}
	}

	override fun toString() = StringBuilder().apply {
		val indent = "                    "
		append("""
			|[pyp]
			|        container:  ${pyp.container}
			|          sources:  ${pyp.sources}
			|          scratch:  ${pyp.scratch}
			|            binds:  ${pyp.binds.joinToString("\n$indent")}
			|         cudaLibs:  ${pyp.cudaLibs.joinToString("\n$indent")}
			|
		""".trimMargin())
		if (slurm != null) {
			append("[slurm]\n")
			append("    default login:  ${slurm.defaultLoginId}\n")
			append("    templates dir:  ${slurm.templatesDir}\n")
			for (login in slurm.logins) {
				val where = login.host?.let { "$it:${login.port}" } ?: "(local)"
				append("    login ${login.id}:  ${login.name}, instance ${login.instance}, $where, user ${login.user}\n")
			}
			append("\n")
		} else {
			val standalone = standalone ?: Standalone()
			append("""
				|[standalone]
				|     available cpus:  ${standalone.availableCpus}
				|   available memory:  ${standalone.availableMemoryGiB} GiB
				|     available gpus:  ${standalone.availableGpus}
				|
			""".trimMargin())
		}
		append("""
			|[web]
			|             host:  ${web.host}
			|             port:  ${web.port}
			|        local dir:  ${web.localDir}
			|       shared dir:  ${web.sharedDir}
			|  shared exec dir:  ${web.sharedExecDir}
			|             auth:  ${web.auth}
			|          webhost:  ${web.webhost}
			|       public URL:  ${web.publicUrl ?: "(same as webhost)"}
			|            debug:  ${web.debug}
			|     sendmail cmd:  ${web.cmdSendmail}
			|         heap MiB:  ${web.heapMiB}
			|      database GB:  ${web.databaseGB}
			|              JMX:  ${web.jmx}
			|   OOM heap dumps:  ${web.oomdump}
			|    workflow dirs:  ${web.workflowDirs.joinToString("\n$indent")}
			|        demo mode:  ${web.demo}
			|     max projects:  ${web.maxProjectsPerUser ?: "(no limit)"}
			|  max cpus per job:  ${web.maxCpusPerJob ?: "(no limit)"}
			|  max gpus per job:  ${web.maxGpusPerJob ?: "(no limit)"}
			|  max cpus per gpu:  ${web.maxCpusPerGpu ?: "(no limit)"}
			|   max GiB per cpu:  ${web.maxMemoryGiBPerCpu ?: "(no limit)"}
			|    parallel jobs:  ${web.allowParallelJobRuns}
			|   trusted proxies:  ${web.trustedProxies.joinToString(", ")}
			|       auth header:  ${web.authHeader}
			|       user switch:  ${web.userSwitch}
			|          job path:  ${web.jobPath}
			|       users group:  ${web.usersGroup}
		""".trimMargin())
	}.toString()

	private fun parseSlurm(table: TomlTable): Slurm {
		val templatesDir = table.getStringOrThrow("templatesDir").toPath()
		val userDefault = table.getString("user") ?: System.getProperty("user.name")
		val keyDefault = table.getString("key")?.toPath() ?: SshPoolConfig.defaultKeyPath
		val portDefault = table.getInt("port") ?: SshPoolConfig.defaultPort
		val maxDefault = table.getInt("maxConnections") ?: SshPoolConfig.defaultPoolSize
		val timeoutDefault = table.getInt("timeoutSeconds") ?: SshPoolConfig.defaultTimeoutSeconds
		val pathDefault = table.getString("path")?.toPath() ?: Paths.get("/usr/bin")

		val parsedLogins = table.mapTables("login") { loginTable, pos ->
			val id = loginTable.getStringOrThrow("id", pos).trim()
			if (!SLURM_LOGIN_ID.matches(id)) {
				throw TomlParseException("invalid slurm login id \"$id\"", pos)
			}
			val host = loginTable.getString("host")?.takeIf { it.isNotBlank() }
			val instance = loginTable.getString("instance")?.trim()?.takeIf { it.isNotEmpty() } ?: id
			if (!SLURM_LOGIN_ID.matches(instance)) {
				throw TomlParseException("invalid slurm instance id \"$instance\"", pos)
			}
			val name = loginTable.getString("name")?.trim()?.takeIf { it.isNotEmpty() }
				?: host
				?: id
			Slurm.Login(
				id = id,
				name = name,
				instance = instance,
				user = loginTable.getString("user") ?: userDefault,
				host = host,
				key = loginTable.getString("key")?.toPath() ?: keyDefault,
				port = loginTable.getInt("port") ?: portDefault,
				maxConnections = loginTable.getInt("maxConnections") ?: maxDefault,
				timeoutSeconds = loginTable.getInt("timeoutSeconds") ?: timeoutDefault,
				path = loginTable.getString("path")?.toPath() ?: pathDefault,
			)
		}
		if (parsedLogins.isNotEmpty() && !table.getString("host").isNullOrBlank()) {
			throw TomlParseException(
				"[slurm] host cannot be combined with [[slurm.login]]. " +
					"Put each login node in [[slurm.login]] and set defaultLogin."
			)
		}

		val logins = if (parsedLogins.isEmpty()) {
			val host = table.getString("host")?.takeIf { it.isNotBlank() }
			listOf(Slurm.Login(
				id = "default",
				name = host ?: "Local",
				instance = "default",
				user = userDefault,
				host = host,
				key = keyDefault,
				port = portDefault,
				maxConnections = maxDefault,
				timeoutSeconds = timeoutDefault,
				path = pathDefault,
			))
		} else {
			parsedLogins
		}

		val duplicateIds = logins.groupBy { it.id }.filterValues { it.size > 1 }.keys
		if (duplicateIds.isNotEmpty()) {
			throw TomlParseException("duplicate slurm login id(s): ${duplicateIds.joinToString()}")
		}
		val local = logins.filter { it.host == null }
		if (local.size > 1) {
			throw TomlParseException(
				"only one slurm login can omit host (local submission): ${local.joinToString { it.id }}"
			)
		}

		val requestedDefault = table.getString("defaultLogin") ?: table.getString("default")
		val defaultLoginId = when {
			requestedDefault != null -> requestedDefault.trim()
			logins.size == 1 -> logins[0].id
			else -> throw TomlParseException(
				"[slurm] has ${logins.size} login nodes; set defaultLogin to one of: ${logins.joinToString { it.id }}"
			)
		}
		if (logins.none { it.id == defaultLoginId }) {
			throw TomlParseException("slurm defaultLogin \"$defaultLoginId\" is not a configured login id")
		}

		val loginSwitch = table.getString("userSwitch")?.trim()?.takeIf { it.isNotEmpty() }
		if (loginSwitch != null && loginSwitch != "setuid" && loginSwitch != "sudo" && loginSwitch != "sshkey") {
			throw TomlParseException("slurm.userSwitch must be setuid, sudo, or sshkey")
		}
		val helperPath = table.getString("helperPath")?.trim()?.takeIf { it.isNotEmpty() }?.toPath()
			?: Paths.get(UserSwitchCommands.DEFAULT_HELPER)
		return Slurm(templatesDir, defaultLoginId, logins, loginSwitch, helperPath)
	}

	/** What the per-job CPU and GPU limits do not cover with this config, for the startup log. */
	fun resourceCapWarnings(): List<String> {
		if (web.maxCpusPerJob == null && web.maxGpusPerJob == null) {
			return emptyList()
		}
		val warnings = ArrayList<String>()
		if (slurm == null) {
			warnings.add(
				"web.maxCpusPerJob and web.maxGpusPerJob refuse single jobs that are too large," +
				" but standalone mode does not limit how many array elements run at once."
			)
		}
		if (web.allowParallelJobRuns || web.maxProjectsPerUser == null) {
			warnings.add(
				"web.maxCpusPerJob and web.maxGpusPerJob apply to each job, not to each user." +
				" A user can exceed them by running several blocks or projects at once." +
				" Set web.maxProjectsPerUser = 1 and web.allowParallelJobRuns = false to make them a per-user total."
			)
		}
		return warnings
	}

	/** Login-node backend. Falls back to the web host backend, which is never sshkey. */
	fun loginUserSwitch(): String =
		slurm?.userSwitch ?: web.userSwitch
}

private val SLURM_LOGIN_ID = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}")

/** An optional whole-number limit. Absent means no limit; a value below [min] is a config error. */
private fun TomlTable.getLimit(key: String, min: Int): Int? {
	val value = get(key)
		?: return null
	val n = (value as? Long)
		?: throw TomlParseException("web.$key must be a whole number, but found $value", inputPositionOf(key))
	if (n < min || n > Int.MAX_VALUE) {
		throw TomlParseException("web.$key must be at least $min, but found $n", inputPositionOf(key))
	}
	return n.toInt()
}
