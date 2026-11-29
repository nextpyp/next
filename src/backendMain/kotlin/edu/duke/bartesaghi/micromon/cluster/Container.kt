package edu.duke.bartesaghi.micromon.cluster

import edu.duke.bartesaghi.micromon.Config
import edu.duke.bartesaghi.micromon.linux.Posix
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.div
import kotlin.io.path.isDirectory


sealed interface Container {

	val id: String
	val sifPath: Path
	val binds: List<String>
	/**
	 * The folder with the code this container runs, bound over its own: the link to the
	 * installed release's, or a checkout. Null for a container without one.
	 */
	val codeLink: Path? get() = null
	/** True when a job must stop if that folder is not there, false to run the container's own code. */
	val codeRequired: Boolean get() = false

	fun prelaunchCommands(): List<String> = emptyList()


	companion object {

		fun fromId(id: String?): Container? =
			when (id) {
				null -> null
				else -> all.find { it.id == id }
					?: throw IllegalArgumentException("unrecognized container id: $id")
			}

		/**
		 * Absolute path a new job should keep using, symlink resolved.
		 * Follow-up jobs copy the path stored on their parent instead of calling this again,
		 * so a chain stays on the container it started with after an upgrade retargets the symlink.
		 */
		fun pinnedPath(id: String?): String? {
			val container = fromId(id) ?: return null
			return try {
				container.sifPath.toRealPath().toString()
			} catch (t: Throwable) {
				container.sifPath.toString()
			}
		}

		/**
		 * Real path of the code folder a new job should keep using, or null when there is none
		 * (a release from before code shipped beside the container). Pinned and inherited like
		 * the container path, so a chain keeps the code that was made for its container. A
		 * checkout has no link to follow, so its jobs run whatever it holds when they start.
		 */
		fun pinnedCode(id: String?): String? {
			val link = fromId(id)?.codeLink ?: return null
			return try {
				link.takeIf { (it / "src").isDirectory() }?.toRealPath()?.toString()
			} catch (t: Throwable) {
				null
			}
		}

		/**
		 * The code folder for a command the website runs now (webrpc, previews): the one a
		 * new job would pin. A folder that config.toml names is used even when the website
		 * does not see it, so the command fails when it is not there rather than run other code.
		 */
		fun liveCode(id: String?): String? {
			val container = fromId(id) ?: return null
			return pinnedCode(id)
				?: container.codeLink?.takeIf { container.codeRequired }?.toString()
		}

		/**
		 * The parts of pyp's code, each bound over the same path under /opt/pyp. The rest of
		 * the container's /opt/pyp, the programs and models in external above all, stays
		 * (but see codeExtras).
		 */
		val codeParts = listOf("src", "bin", "config", "nextpyp.toml")

		/**
		 * The packages developed alongside pyp, bound the same way when the folder has them.
		 * A checkout does; a release's code does not, and the container's copies run.
		 */
		val codeExtras = listOf("cet_pick", "postprocessing", "prismpyp", "spr_pick")
			.map { "external/$it" }

		/** The binds of pyp's own code. What runs with them (webrpc, previews) uses no extras. */
		fun codeBinds(code: String): List<String> =
			codeParts.map { "$code/$it:/opt/pyp/$it:ro" }

		/**
		 * The launch script's lines that bind the code: the folder the job pinned (--code), or
		 * else the one the link names when the job starts. Without either, the container's own
		 * code runs, unless the folder is [required]: then the job stops.
		 *
		 * pyp looks for the folder at its own path too, when it starts a container itself. The
		 * [shared] folders are bound already; a folder anywhere else, a checkout, is bound here.
		 */
		fun codeScript(link: Path?, shared: List<Path>, required: Boolean = false, d: String = "$"): String {
			link ?: return ":"
			val parts = codeParts.joinToString(" ")
			val extras = codeExtras.joinToString(" ")
			return ArrayList<String>().apply {
				if (required) {
					add("if [ ! -d \"$link/src\" ]; then")
					add("\techo \"ERROR: pyp.sources in config.toml is not a folder with pyp's code: $link\" >&2")
					add("\texit 1")
					add("fi")
				}
				add("if [ -z \"${d}code_path\" ] && [ -d \"$link/src\" ]; then")
				add("\tcode_path=${d}(readlink -f \"$link\")")
				add("fi")
				add("if [ -n \"${d}code_path\" ]; then")
				add("\tfor part in $parts; do")
				add("\t\textra_apptainer_args=\"${d}extra_apptainer_args --bind=${d}code_path/${d}part:/opt/pyp/${d}part:ro\"")
				add("\tdone")
				add("\tfor part in $extras; do")
				add("\t\tif [ -d \"${d}code_path/${d}part\" ]; then")
				add("\t\t\textra_apptainer_args=\"${d}extra_apptainer_args --bind=${d}code_path/${d}part:/opt/pyp/${d}part:ro\"")
				add("\t\tfi")
				add("\tdone")
				add("fi")
				if (shared.none { link.startsWith(it) }) {
					add("if [ -d \"$link\" ]; then")
					add("\tadd_host_bind \"$link\"")
					add("fi")
				}
			}.joinToString("\n\t")
		}

		const val canonicalConfigPath = "/var/pyp/config.toml"

		// lazy, so what needs no configuration (codeBinds) works without one
		val all: List<Container> by lazy {
			when (Config.instance.pyp.mock) {
				null -> listOf(
					Pyp
					// TODO: someday: more containers here?
				)
				else -> listOf(MockPyp)
			}
		}

		fun launchCommand(container: Container): String {

			// build the args needed to run the apptainer container
			val args = mutableListOf(
				// don't automatically pull in random stuff from the user's home directory
				// this confuses the hell out of Python package lookups
				"--no-home"
			)

			// add container-specific binds
			for (path in container.binds) {
				args.add("--bind=$path")
			}

			// add binds needed for all containers
			args.add("--bind=${Config.instance.web.sharedDir}")
			if (Config.instance.web.sharedExecDir != Config.instance.web.sharedDir) {
				args.add("--bind=${Config.instance.web.sharedExecDir}")
			}

			return "apptainer --quiet exec ${args.joinToString(" ", transform=Posix::quote)}"
		}

		fun launchScript(): String {

			val defaultContainer = all.first()

			// make a val with the dollar sign, since it's hard to escape that character in """ strings
			val d = "$"

			val containerConfigs = all.map { container ->
				"""
					|
					|${container.id})
					|	${container.prelaunchCommands().joinToString("\n\t")}
					|	if [ -z "${d}sif_path" ]; then
					|		sif_path="${container.sifPath}"
					|	fi
					|	${codeScript(container.codeLink, Config.instance.web.run { listOf(sharedDir, sharedExecDir) }, container.codeRequired, d)}
					|	${launchCommand(container)} --pwd="${d}pwd_path" ${d}extra_apptainer_args "${d}sif_path" "$@"
					|	;;
				""".trimMargin()
			}

			return """
				|#!/bin/sh
				|
				|show_help() {
				|	echo "nextpyp container launcher usage:"
				|	echo "  launcher [--id <id>] [--sif <sif_path>] [--pwd <pwd_path>] [--nv] [--rocm] [--host-srun] -- <cmd>"
				|	echo "where:"
				|	echo "  <id> is the id of the container"
				|	echo "    one of: [${all.joinToString(", ") { it.id }}]"
				|	echo "    If no id is given, \`${defaultContainer.id}\` is used."
				|	echo "  <sif_path> is the path to the container .sif file."
				|	echo "    If no sif_path is given, the default path for the given container id is used."
				|	echo "  <pwd_path> is the working directory of the process to be launched."
				|	echo "             If no path is given, the path \`/tmp\` is used."
				|	echo "  --nv turns on apptainer's NVidia support."
				|	echo "  --rocm turns on apptainer's AMD ROCm support."
				|	echo "  --host-srun binds the host SLURM client into the container, so multi-node"
				|	echo "             MPI jobs can start remote daemons with srun."
				|	echo "  <cmd> is the command (including arguments) of the process to run inside the container."
				|}
				|
				|if [ "$#" = 0 ]; then
				|	show_help
				|	exit
				|fi
				|
				|# set defaults
				|id=${defaultContainer.id}
				|sif_path=
				|code_path=
				|pwd_path=/tmp
				|use_nv=0
				|use_rocm=0
				|use_host_srun=0
				|
				|# parse arguments
				|while :; do
				|	case ${d}1 in
				|	
				|		--help)
				|			show_help
				|			exit
				|			;;
				|		
				|		--id)
				|			if [ -n "${d}2" ]; then
				|				id=$2
				|				shift
				|			else
				|				echo "ERROR: missing <id>"
				|				exit 1
				|			fi
				|			;;
				|			
				|		--sif)
				|			if [ -n "${d}2" ]; then
				|				sif_path=$2
				|				shift
				|			else
				|				echo "ERROR: missing <sif_path>"
				|				exit 1
				|			fi
				|			;;
				|			
				|		--code)
				|			if [ -n "${d}2" ]; then
				|				code_path=$2
				|				shift
				|			else
				|				echo "ERROR: missing <code_path>"
				|				exit 1
				|			fi
				|			;;
				|
				|		--pwd)
				|			if [ -n "${d}2" ]; then
				|				pwd_path=$2
				|				shift
				|			else
				|				echo "ERROR: missing <pwd_path>"
				|				exit 1
				|			fi
				|			;;
				|			
				|		--nv)
				|			use_nv=1
				|			;;
				|
				|		--rocm)
				|			use_rocm=1
				|			;;
				|
				|		--host-srun)
				|			use_host_srun=1
				|			;;
				|
				|		--)
				|			shift
				|			break
				|			# end of options: cmd and args now in $@
				|			;;
				|			
				|		-?*)
				|			echo "ERROR: unknown option: ${d}1"
				|			exit 1
				|			;;
				|
				|		*)
				|			break
				|			;;
				|	esac
				|	shift
				|done
				|
				|# build apptainer arguments
				|extra_apptainer_args=
				|if [ "${d}use_nv" = 1 ]; then
				|	extra_apptainer_args="${d}extra_apptainer_args --nv"
				|fi
				|if [ "${d}use_rocm" = 1 ]; then
				|	extra_apptainer_args="${d}extra_apptainer_args --rocm"
				|fi
				|
				|host_slurm_libdir=
				|host_slurm_conf=
				|
				|# adds a bind of a host path to the same path inside the container, once
				|add_host_bind() {
				|	case " ${d}extra_apptainer_args " in
				|		*" --bind=${d}1:${d}1 "*)
				|			return
				|			;;
				|	esac
				|	extra_apptainer_args="${d}extra_apptainer_args --bind=${d}1:${d}1"
				|}
				|
				|if [ "${d}use_host_srun" = 1 ]; then
				|	# Bind the host SLURM client into the container, at the same paths it uses
				|	# on the host, so its RPATH and dlopen()s still resolve. Everything here is
				|	# discovered rather than assumed, since layouts vary: plugins live in
				|	# /usr/lib64/slurm on RHEL but /usr/lib/<arch>/slurm-wlm on Debian, and
				|	# configless sites keep slurm.conf in the slurmd spool cache, not /etc/slurm.
				|	host_srun=
				|	for candidate in ${d}(command -v srun 2>/dev/null) /usr/bin/srun /opt/slurm/bin/srun /usr/local/bin/srun; do
				|		if [ -x "${d}candidate" ]; then
				|			host_srun=${d}(readlink -f "${d}candidate")
				|			break
				|		fi
				|	done
				|	if [ -n "${d}host_srun" ]; then
				|		add_host_bind "${d}host_srun"
				|		extra_apptainer_args="${d}extra_apptainer_args --bind=${d}host_srun:/opt/nextpyp-host/bin/srun"
				|		host_slurm_bindir=${d}(dirname "${d}host_srun")
				|		for tool in scontrol squeue sinfo; do
				|			if [ -x "${d}host_slurm_bindir/${d}tool" ]; then
				|				host_tool=${d}(readlink -f "${d}host_slurm_bindir/${d}tool")
				|				add_host_bind "${d}host_tool"
				|				extra_apptainer_args="${d}extra_apptainer_args --bind=${d}host_tool:/opt/nextpyp-host/bin/${d}tool"
				|			fi
				|		done
				|		# the directory holding libslurmfull.so is also the plugin directory srun
				|		# dlopen()s, so bind the whole thing when it belongs to slurm alone
				|		for lib in ${d}(ldd "${d}host_srun" 2>/dev/null | awk '{for (i = 1; i <= NF; i++) if (substr(${d}i, 1, 1) == "/") print ${d}i}'); do
				|			case "${d}lib" in
				|				*/libslurm*)
				|					libdir=${d}(dirname "${d}lib")
				|					case "${d}(basename "${d}libdir")" in
				|						*slurm*)
				|							host_slurm_libdir=${d}libdir
				|							add_host_bind "${d}libdir"
				|							;;
				|						*)
				|							add_host_bind "${d}lib"
				|							;;
				|					esac
				|					;;
				|			esac
				|		done
				|	fi
				|	for dir in /usr/lib64/slurm /usr/lib/slurm /usr/lib/*/slurm /usr/lib/*/slurm-wlm /opt/slurm/lib/slurm /opt/slurm/lib64/slurm; do
				|		if [ -d "${d}dir" ]; then
				|			if [ -z "${d}host_slurm_libdir" ]; then
				|				host_slurm_libdir=${d}dir
				|			fi
				|			add_host_bind "${d}dir"
				|		fi
				|	done
				|	# the auth plugin needs libmunge and the munge socket, neither of which shows
				|	# up in ldd of srun itself
				|	for lib in /usr/lib64/libmunge.so* /usr/lib/libmunge.so* /usr/lib/*/libmunge.so* /opt/munge/lib/libmunge.so* /opt/munge/lib64/libmunge.so*; do
				|		if [ -e "${d}lib" ]; then
				|			add_host_bind "${d}lib"
				|		fi
				|	done
				|	for dir in /var/run/munge /run/munge /opt/munge/var/run/munge; do
				|		if [ -d "${d}dir" ]; then
				|			add_host_bind "${d}dir"
				|		fi
				|	done
				|	if [ -n "${d}SLURM_CONF" ] && [ -f "${d}SLURM_CONF" ]; then
				|		host_slurm_conf=${d}SLURM_CONF
				|	else
				|		for conf in /var/spool/slurmd/conf-cache/slurm.conf /var/spool/slurm/conf-cache/slurm.conf /etc/slurm/slurm.conf /etc/slurm-llnl/slurm.conf /opt/slurm/etc/slurm.conf /usr/local/etc/slurm.conf; do
				|			if [ -f "${d}conf" ]; then
				|				host_slurm_conf=${d}conf
				|				break
				|			fi
				|		done
				|	fi
				|	if [ -n "${d}host_slurm_conf" ]; then
				|		# slurm reads siblings of slurm.conf too (cgroup.conf, plugstack.conf, ...),
				|		# but only bind the directory when it isn't shared with unrelated files
				|		confdir=${d}(dirname "${d}host_slurm_conf")
				|		case "${d}(basename "${d}confdir")" in
				|			*slurm*|conf-cache)
				|				add_host_bind "${d}confdir"
				|				;;
				|			*)
				|				add_host_bind "${d}host_slurm_conf"
				|				;;
				|		esac
				|	fi
				|	# slurm.conf names a SlurmUser the SIF has no account for, so srun fails with
				|	# "Invalid user for SlurmUser". Bind a tiny passwd/group that adds that service
				|	# account plus the submitting user (from host getent, including SSSD) without
				|	# replacing the whole host /etc/passwd.
				|	slurm_user=slurm
				|	if [ -n "${d}host_slurm_conf" ]; then
				|		parsed=${d}(awk -F= '/^SlurmUser=/ {print ${d}2; exit}' "${d}host_slurm_conf")
				|		if [ -n "${d}parsed" ]; then
				|			slurm_user=${d}parsed
				|		fi
				|	fi
				|	if getent passwd "${d}slurm_user" >/dev/null 2>&1; then
				|		host_srun_nss=${d}(mktemp -d /tmp/nextpyp-host-srun-nss.XXXXXX)
				|		{
				|			getent passwd root
				|			getent passwd nobody
				|			getent passwd "${d}slurm_user"
				|			getent passwd "${d}(id -u)"
				|		} 2>/dev/null | grep -v '^${d}' | sort -u > "${d}host_srun_nss/passwd"
				|		{
				|			getent group root
				|			getent group nobody
				|			getent group "${d}slurm_user"
				|			getent group "${d}(id -g)"
				|			for gid in ${d}(id -G); do
				|				getent group "${d}gid"
				|			done
				|		} 2>/dev/null | grep -v '^${d}' | sort -u > "${d}host_srun_nss/group"
				|		extra_apptainer_args="${d}extra_apptainer_args --bind=${d}host_srun_nss/passwd:/etc/passwd"
				|		extra_apptainer_args="${d}extra_apptainer_args --bind=${d}host_srun_nss/group:/etc/group"
				|	fi
				|fi
				|
				|# clear any previous apptainer binds, since we'll set the ones we want explicitly
				|# see: https://apptainer.org/docs/user/main/bind_paths_and_mounts.html#user-defined-bind-paths
				|APPTAINER_BIND=
				|SINGULARITY_BIND=
				|
				|# pick the container
				|case ${d}id in
				|	${containerConfigs.joinToString("\n\t")}
				|
				|	*)
				|		echo "ERROR: unrecognized container id: ${d}id"
				|		exit 1
				|		;;
				|esac
			""".trimMargin()
		}
	}

	class Pyp {
		companion object : Container {

			override val id = "pyp"
			override val sifPath = Config.instance.pyp.container
			override val codeLink: Path? = Config.instance.pyp.sources
			override val codeRequired = Config.instance.pyp.sourcesNamed

			override val binds = Config.instance.pyp.run {
				ArrayList<String>().apply {

					// add the config file bind
					add("${Config.hostPath()}:$canonicalConfigPath")

					// add the config binds
					for (bind in binds) {
						add(bind.toString())
					}

					// add the scratch bind
					add(scratch.toString())

					// and add extra binds to allow nesting
					// (ie, the host side of the asymmetrical binds)
					// pyp's code is bound by the launch script, which knows if it is there
					add(Config.hostPath())
				}
			}

			val pypDir: Path =
				Paths.get("/opt/pyp")

			override fun prelaunchCommands() = ArrayList<String>().apply {

				// make the scratch dir
				add("mkdir -p \"${Config.instance.pyp.scratch}\"")

				// forward environment variables to PYP
				add("export PYP_CONFIG=\"$canonicalConfigPath\"")

				// let pyp find the host srun bound in by --host-srun, along with the
				// libraries and slurm.conf discovered on the host alongside it
				add("export PATH=\"/opt/nextpyp-host/bin:\$PATH\"")
				add("if [ -n \"\${host_slurm_libdir:-}\" ]; then export LD_LIBRARY_PATH=\"\$host_slurm_libdir:\$LD_LIBRARY_PATH\"; fi")
				add("if [ -n \"\${host_slurm_conf:-}\" ]; then export SLURM_CONF=\"\$host_slurm_conf\"; fi")

				// add library lookup paths if needed
				Config.instance.pyp.cudaLibs
					.takeIf { it.isNotEmpty() }
					?.let { paths ->
						val pathsList = paths.joinToString(":") { "\\\"$it\\\"" }
						add("export LD_LIBRARY_PATH=\"\$LD_LIBRARY_PATH:$pathsList\"")
					}
			}

			/**
			 * Returns the command-line invocation of the run version of the named command
			 */
			fun run(name: String): String =
				"\"${pypDir / "bin/run" / name}\""

			fun cmdWebrpc(vararg args: String): String =
				ArrayList<String>().apply {
					add("apptainer")
					add("--quiet")
					add("exec")
					add("--no-home")
					liveCode(id)?.let { code ->
						for (bind in codeBinds(code)) {
							add("--bind=\"$bind\"")
						}
					}
					add("\"${Config.instance.pyp.container}\"")
					add(run("webrpc"))
					addAll(args)
				}.joinToString(" ")
		}
	}

	// TODO: make it easy to describe new containers based on the config for the pyp container

	/**
	 * A container definition to help speed up testing the website when it interacts with pyp
	 */
	class MockPyp {
		companion object  : Container {

			override val id = "mock-pyp"
			override val sifPath = configOrThrow.container

			val exec = "/usr/bin/mock-pyp"

			override val binds = listOf(
				// add the pyp sources bind, so we can get the argument config file
				"${Config.instance.pyp.sources}:/opt/pyp",
				// and the mock pyp executable
				"${configOrThrow.exec}:${exec}",
				// extra binds needed for nesting container launches
				// (ie, the host side of the asymmetrical binds)
				"$sifPath",
				"${Config.instance.pyp.sources}",
				"${configOrThrow.exec}"
			)

			private val configOrThrow: Config.Pyp.Mock get() =
				Config.instance.pyp.mock
					?: throw NoSuchElementException("missing pyp.mock config")

			fun cmdWebrpc(vararg args: String): String =
				ArrayList<String>().apply {
					add(configOrThrow.exec.toString())
					add("webrpc")
					addAll(args)
				}.joinToString(" ")
		}
	}
}
