//! Starting and stopping the website itself: the Apptainer instance, the host processor
//! beside it, and what they need from config.toml.
//!
//! `start` asks the website container for its settings once (the shell asked eight times,
//! starting the JVM for each answer), pins the release by resolving `current` before anything
//! runs, and undoes what it started when a later step fails. `stop` waits until everything is
//! gone, and only signals a process it has checked is one of ours. On a site that systemd
//! manages, a person typing start, stop or restart is routed to the unit, so the unit's idea
//! of the site and reality cannot drift apart.

use std::fs;
use std::io::IsTerminal;
use std::net::{SocketAddr, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};

use crate::actor;
use crate::failure::{exit, Failure};
use crate::fsx;
use crate::layout;
use crate::paths::SysPaths;
use crate::proc;
use crate::svc::{self, Backend, Service};
use crate::timings::{self, Timing};
use crate::tree::{self, Tree};
use crate::txn;
use crate::ui;

/// What config.toml says, as the website container reads it.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Settings {
	pub local: PathBuf,
	pub shared: PathBuf,
	pub shared_exec: PathBuf,
	pub heap_mib: String,
	pub jmx: String,
	pub database_gb: String,
	pub oomdump: String,
	pub binds: Vec<PathBuf>,
}

const CLI_CLASS: &str = "edu.duke.bartesaghi.micromon.CliKt";

pub(crate) fn cli(container: &Path, config: &Path, command: &str) -> Result<proc::Output> {
	let bind = format!("{}:/var/micromon/config.toml", config.display());
	let image = container.to_string_lossy();
	proc::run(
		"apptainer",
		&[
			"exec",
			"--bind",
			&bind,
			"--no-home",
			&image,
			"java",
			"-Xmx64M",
			"-Djava.awt.headless=true",
			"-Dlogback.configurationFile=logback-cli.xml",
			"@/opt/micromon/bin/classpath.txt",
			CLI_CLASS,
			command,
		],
		Duration::from_secs(120),
	)
}

pub fn parse_settings(text: &str) -> Settings {
	let mut s = Settings::default();
	for line in text.lines() {
		let Some((key, value)) = line.split_once('=') else {
			continue;
		};
		match key.trim() {
			"localDir" => s.local = PathBuf::from(value),
			"sharedDir" => s.shared = PathBuf::from(value),
			"sharedExecDir" => s.shared_exec = PathBuf::from(value),
			"heapMiB" => s.heap_mib = value.to_string(),
			"jmx" => s.jmx = value.to_string(),
			"databaseGB" => s.database_gb = value.to_string(),
			"oomdump" => s.oomdump = value.to_string(),
			"bind" => s.binds.push(PathBuf::from(value)),
			_ => {}
		}
	}
	s
}

/// The binds as the older CLI prints them: `--bind "a" --bind "b"`.
fn parse_old_binds(text: &str) -> Vec<PathBuf> {
	let mut out = Vec::new();
	let mut rest = text;
	while let Some(at) = rest.find("--bind \"") {
		let after = &rest[at + 8..];
		match after.find('"') {
			Some(end) => {
				out.push(PathBuf::from(&after[..end]));
				rest = &after[end + 1..];
			}
			None => break,
		}
	}
	out
}

/// Ask the website container for everything `start` needs: one run of the JVM, or, for a
/// container from before `start-settings`, one run per value as the shell did.
fn read_settings(container: &Path, config: &Path) -> Result<Settings> {
	let out = cli(container, config, "start-settings")?;
	if out.success() {
		return Ok(parse_settings(&out.stdout_text()));
	}
	if !out.stderr_text().contains("unrecognized command") {
		return Err(Failure::new(
			exit::PREFLIGHT,
			"The website container could not read config.toml.",
			format!("It said: {}", out.tail(3).replace('\n', " | ")),
			format!(
				"Fix {} (nextpyp config check), then start again.",
				config.display()
			),
		)
		.into());
	}
	let one = |command: &str| -> Result<String> {
		let out = cli(container, config, command)?;
		if !out.success() {
			return Err(Failure::new(
				exit::PREFLIGHT,
				"The website container could not read config.toml.",
				format!("It said: {}", out.tail(3).replace('\n', " | ")),
				format!(
					"Fix {} (nextpyp config check), then start again.",
					config.display()
				),
			)
			.into());
		}
		Ok(out.stdout_text().lines().last().unwrap_or("").trim().to_string())
	};
	Ok(Settings {
		local: PathBuf::from(one("localdir")?),
		shared: PathBuf::from(one("shareddatadir")?),
		shared_exec: PathBuf::from(one("sharedexecdir")?),
		heap_mib: one("heapmib")?,
		jmx: one("jmx")?,
		database_gb: one("database_memgb")?,
		oomdump: one("oomdump")?,
		binds: parse_old_binds(&one("binds")?),
	})
}

// ---- who may run this, and as whom ----------------------------------------------------------

/// The account the website runs as: PYP_USER of install.env when it names one, else the
/// owner of the local directory.
pub fn service_account(tree: &Tree) -> Option<String> {
	if let Ok(text) = fs::read_to_string(tree.here.join("install.env")) {
		for line in text.lines() {
			if let Some(user) = line.strip_prefix("PYP_USER=") {
				let user = user.trim();
				if !user.is_empty() && tree::uid_of(user).is_some() {
					return Some(user.to_string());
				}
			}
		}
	}
	tree.service_account()
}

/// Start, stop and restart may be run by the install owner, root, the admin group, or the
/// service account itself. Root becomes the service account for the work.
fn become_service(tree: &Tree) -> Result<()> {
	let me = tree::current_user();
	let service = service_account(tree);
	let owner = tree.owner();
	let allowed = crate::who::is_root()
		|| owner.is_empty()
		|| me == owner
		|| service.as_deref() == Some(me.as_str())
		|| in_group(tree.installed.get("adminGroup"));
	if !allowed {
		return Err(Failure::new(
			exit::REFUSED,
			format!("This install is owned by {owner}."),
			format!("It is being run as {me}."),
			format!(
				"Run it as {owner}, as {}, or with sudo.",
				service.as_deref().unwrap_or("the service account")
			),
		)
		.into());
	}
	if let Some(service) = service {
		if crate::who::is_root() && service != "root" {
			actor::become_account(&service, &tree.here)?;
		} else if service != me && !crate::who::is_root() {
			return Err(Failure::new(
				exit::REFUSED,
				format!("The website runs as {service}."),
				format!("This command is being run as {me}, which cannot become {service}."),
				format!("Run: sudo -u {service} nextpyp <command>, or use sudo."),
			)
			.into());
		}
	}
	Ok(())
}

fn in_group(group: &str) -> bool {
	if group.is_empty() {
		return false;
	}
	proc::run("id", &["-Gn"], Duration::from_secs(10))
		.map(|o| o.stdout_text().split_whitespace().any(|g| g == group))
		.unwrap_or(false)
}

/// A person at a shell, on a site a unit manages: the unit does it. systemd marks the
/// processes it starts with INVOCATION_ID, so the unit's own ExecStart is not routed back.
fn route_to_unit(tree: &Tree, action: &str) -> Result<Option<u8>> {
	if std::env::var_os("INVOCATION_ID").is_some() {
		return Ok(None);
	}
	let service = Service::detect(tree);
	let (limit, user_flag): (Duration, &[&str]) = match service.backend {
		Backend::Direct => return Ok(None),
		Backend::Systemd => (timings::get(Timing::HealthLimit), &[]),
		Backend::User => (timings::get(Timing::HealthLimit), &["--user"]),
	};
	let unit = if service.backend == Backend::Systemd {
		svc::UNIT
	} else {
		svc::USER_UNIT
	};
	ui::say(&format!(
		"This website is managed by {}: asking it to {action}.",
		if service.backend == Backend::Systemd {
			"systemd"
		} else {
			"your user systemd"
		}
	));
	let sudo: &[&str] = if service.backend == Backend::Systemd && !crate::who::is_root() {
		&["sudo", "-n"]
	} else {
		&[]
	};
	if action != "stop" {
		crate::svc::clear_start_limit(sudo, user_flag, unit);
	}
	let out = if !sudo.is_empty() {
		proc::run("sudo", &["-n", "systemctl", action, unit], limit)?
	} else {
		let mut args: Vec<&str> = user_flag.to_vec();
		args.extend_from_slice(&[action, unit]);
		proc::run("systemctl", &args, limit)?
	};
	if !out.success() {
		return Err(Failure::new(
			exit::REFUSED,
			format!("systemd did not {action} nextPYP."),
			format!("It said: {}", out.tail(2).replace('\n', " | ")),
			format!("Run: sudo systemctl {action} {unit}"),
		)
		.into());
	}
	Ok(Some(exit::OK))
}

// ---- helpers ------------------------------------------------------------------------------------

/// The pid of a running instance named nextPYP of this account, or None.
fn instance_pid() -> Option<u32> {
	let out = proc::run("apptainer", &["instance", "list"], Duration::from_secs(30)).ok()?;
	for line in out.stdout_text().lines().skip(1) {
		let mut parts = line.split_whitespace();
		if parts.next() == Some(svc::INSTANCE) {
			return Some(parts.next().and_then(|p| p.parse().ok()).unwrap_or(0));
		}
	}
	None
}

fn pid_alive(pid: u32) -> bool {
	pid != 0 && Path::new("/proc").join(pid.to_string()).exists()
}

/// The pids named by processor sockets: (socket path, pid, is a user processor).
fn processor_sockets(sockdir: &Path) -> Vec<(PathBuf, u32, bool)> {
	let mut out = Vec::new();
	if let Ok(entries) = fs::read_dir(sockdir) {
		for entry in entries.flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			let found = if let Some(rest) = name.strip_prefix("host-processor-") {
				rest.parse::<u32>().ok().map(|p| (p, false))
			} else if let Some(rest) = name.strip_prefix("user-processor-") {
				rest.split('-')
					.next()
					.and_then(|p| p.parse::<u32>().ok())
					.map(|p| (p, true))
			} else {
				None
			};
			if let Some((pid, user)) = found {
				out.push((entry.path(), pid, user));
			}
		}
	}
	out
}

/// Whether a pid is one of our processors: a pid in a socket name can have been reused by
/// anything, and nothing else is ever signalled.
fn is_processor(pid: u32) -> bool {
	fs::read_to_string(format!("/proc/{pid}/comm"))
		.map(|c| {
			let c = c.trim();
			c.starts_with("host-processor")
				|| c.starts_with("user-processor")
				|| c.starts_with("nextpyp-host")
		})
		.unwrap_or(false)
}

/// Whether this machine has an NVIDIA GPU: the tool, the device node, or the loaded driver
/// (which is there before anything created the node, whatever PATH a service runs with).
pub(crate) fn has_nvidia() -> bool {
	proc::available("nvidia-smi")
		|| Path::new("/dev/nvidia0").exists()
		|| Path::new("/proc/driver/nvidia").is_dir()
}

/// Whether this machine has an AMD GPU: the tool, the compute device, or a render node whose
/// vendor is AMD.
pub(crate) fn has_amd() -> bool {
	if proc::available("rocm-smi") || Path::new("/dev/kfd").exists() {
		return true;
	}
	let Ok(nodes) = fs::read_dir("/dev/dri") else {
		return false;
	};
	nodes.flatten().any(|node| {
		let name = node.file_name().to_string_lossy().into_owned();
		name.starts_with("renderD")
			&& fs::read_to_string(format!("/sys/class/drm/{name}/device/vendor"))
				.map(|v| v.trim().eq_ignore_ascii_case("0x1002"))
				.unwrap_or(false)
	})
}

/// Whether containers get --nv: PYP_NV says so either way, else what the machine has.
pub(crate) fn want_nv() -> bool {
	match std::env::var("PYP_NV").as_deref() {
		Ok("true" | "on" | "yes") => true,
		Ok("false" | "off" | "no") => false,
		_ => has_nvidia(),
	}
}

pub(crate) fn want_rocm() -> bool {
	match std::env::var("PYP_ROCM").as_deref() {
		Ok("true" | "on" | "yes") => true,
		Ok("false" | "off" | "no") => false,
		_ => has_amd(),
	}
}

/// Quote one word the way the shell's printf %q does, for NEXTPYP_APPTAINER_ARGS.
pub fn shell_quote(word: &str) -> String {
	if word.is_empty() {
		return "''".to_string();
	}
	let mut out = String::new();
	for c in word.chars() {
		if c.is_ascii_alphanumeric() || matches!(c, '_' | '.' | '/' | ':' | '=' | '@' | '%' | '+' | ',' | '-')
		{
			out.push(c);
		} else {
			out.push('\\');
			out.push(c);
		}
	}
	out
}

const MONGO_TEMPLATE: &str = "systemLog:
  destination: file
  logAppend: true
  logRotate: reopen
  path: $NEXTPYP_LOCAL/logs/mongod.log

storage:
  dbPath: $NEXTPYP_LOCAL/db
  journal:
    enabled: true
  wiredTiger:
    engineConfig:
      cacheSizeGB: $NEXTPYP_DATABASE_MEMGB

processManagement:
  fork: false
  timeZoneInfo: /usr/share/zoneinfo

net:
  port: 27017
  bindIp: localhost
  bindIpAll: false
  unixDomainSocket:
    pathPrefix: $NEXTPYP_LOCAL/db
";

fn mongo_listening() -> bool {
	let addr: SocketAddr = "127.0.0.1:27017".parse().expect("a literal address");
	TcpStream::connect_timeout(&addr, Duration::from_secs(1)).is_ok()
}

fn refuse_unfinished(tree: &Tree) -> Result<()> {
	if let Some(record) = txn::read_active(&tree.here)? {
		if record.owner.is_gone() {
			return Err(Failure::new(
				exit::REFUSED,
				format!(
					"An earlier {} did not finish (it stopped at {}).",
					record.kind,
					record.phase.as_str()
				),
				"The install may be between two releases, so the website is not started on it.",
				"Run: nextpyp recover",
			)
			.into());
		}
	}
	Ok(())
}

// ---- start --------------------------------------------------------------------------------------

/// A developer run from a source tree: `nextpyp start <source> <gradle caches> run|test`.
/// The "install" is `<source>/run`; the build output of the source tree is bound over what
/// the container ships, and `test` runs the test main instead of starting an instance.
pub struct Dev {
	pub source: PathBuf,
	pub gradle_cache: PathBuf,
	pub main: String,
}

impl Dev {
	pub fn here(&self) -> PathBuf {
		self.source.join("run")
	}

	/// The binds a developer run adds, as Apptainer takes them.
	fn binds(&self) -> Result<Vec<String>> {
		let mut binds = Vec::new();
		let missing = |what: &str, path: &Path| -> anyhow::Error {
			Failure::new(
				exit::PREFLIGHT,
				format!("Development {what} not found."),
				format!("Expected {}.", path.display()),
				"Build the project first (the Gradle task for this run does it), then start again.",
			)
			.into()
		};
		let mut dir = |host: PathBuf, inside: &str, optional: bool| -> Result<()> {
			if host.is_dir() {
				ui::say(&format!("using development folder at: {}", host.display()));
				binds.push(if inside.is_empty() {
					host.display().to_string()
				} else {
					format!("{}:{inside}", host.display())
				});
				Ok(())
			} else if optional {
				Ok(())
			} else {
				Err(missing("folder", &host))
			}
		};
		dir(self.gradle_cache.clone(), "", false)?;
		let build = self.source.join("build");
		match self.main.as_str() {
			"run" => dir(build.join("libs"), "/opt/micromon/libs", false)?,
			_ => {
				dir(
					build.join("classes/kotlin/backend/main"),
					"/opt/micromon/classes/main",
					false,
				)?;
				dir(
					build.join("processedResources/backend/main"),
					"/opt/micromon/resources/main",
					false,
				)?;
				dir(
					build.join("classes/kotlin/backend/test"),
					"/opt/micromon/classes/test",
					false,
				)?;
				dir(
					build.join("processedResources/backend/test"),
					"/opt/micromon/resources/test",
					true,
				)?;
			}
		}
		let mut files: Vec<(PathBuf, &str, bool)> = Vec::new();
		if self.main == "run" {
			files.push((self.source.join("config/init.sh"), "/opt/micromon/init.sh", false));
			files.push((
				self.source.join("config/micromon.sh"),
				"/opt/micromon/bin/micromon.sh",
				false,
			));
		}
		files.push((
			build.join(format!("classpath.dev.{}.txt", self.main)),
			"/opt/micromon/bin/classpath.txt",
			false,
		));
		if let Some(pyp) = std::env::var_os("PYP_SRC").filter(|v| !v.is_empty()) {
			files.push((
				PathBuf::from(pyp).join("config/pyp_config.toml"),
				"/opt/micromon/pyp_config.toml",
				true,
			));
		}
		for (host, inside, optional) in files {
			if host.is_file() {
				ui::say(&format!("using development file at: {}", host.display()));
				binds.push(format!("{}:{inside}", host.display()));
			} else if !optional {
				return Err(missing("file", &host));
			}
		}
		Ok(binds)
	}
}

pub fn start(here: &Path) -> Result<u8> {
	start_with(here, None)
}

pub fn start_dev(dev: &Dev) -> Result<u8> {
	if !matches!(dev.main.as_str(), "run" | "test") {
		return Err(Failure::new(
			exit::USAGE,
			"A developer start is: nextpyp start <source> <gradle caches> run|test",
			format!("Got \"{}\" where run or test belongs.", dev.main),
			"Start the installed website with: nextpyp start",
		)
		.into());
	}
	ui::say(&format!(
		"looking for development files at {} ...",
		dev.source.display()
	));
	start_with(&dev.here(), Some(dev))
}

fn start_with(here: &Path, dev: Option<&Dev>) -> Result<u8> {
	let tree = Tree::open(here)?;
	if dev.is_none() {
		refuse_unfinished(&tree)?;
		if let Some(code) = route_to_unit(&tree, "start")? {
			return Ok(code);
		}
		become_service(&tree)?;
	}
	let dev_binds = match dev {
		Some(dev) => dev.binds()?,
		None => Vec::new(),
	};

	// The release is pinned here: whatever `current` points at now is what runs, even if an
	// upgrade flips the link while the site is up.
	let container = fs::canonicalize(tree.here.join("nextPYP.sif")).map_err(|_| {
		Failure::new(
			exit::PREFLIGHT,
			"Website container not found.",
			format!("Expected {}.", tree.here.join("nextPYP.sif").display()),
			"Run nextpyp upgrade <version> to install it, or ./install.",
		)
	})?;
	if !tree.config.is_file() {
		return Err(Failure::new(
			exit::PREFLIGHT,
			"Configuration file not found.",
			format!("Expected {}.", tree.config.display()),
			"Restore config.toml, or run ./install.",
		)
		.into());
	}
	ui::say("Reading config.toml with the website container.");
	let settings = read_settings(&container, &tree.config)?;
	for (what, dir) in [
		("Local", &settings.local),
		("Shared data", &settings.shared),
		("Shared exec", &settings.shared_exec),
	] {
		if !dir.is_dir() {
			return Err(Failure::new(
				exit::PREFLIGHT,
				format!("{what} folder does not exist."),
				format!(
					"config.toml names {}. It is created during installation.",
					dir.display()
				),
				"Fix the path in config.toml, or create the folder as the service account.",
			)
			.into());
		}
	}
	let sockdir = settings.local.join("sock");
	fsx::ensure_dir(&sockdir)?;
	fsx::ensure_dir(&settings.local.join("logs"))?;

	// A socket whose process is gone would make this start look already running.
	for (sock, pid, _) in processor_sockets(&sockdir) {
		if !pid_alive(pid) {
			if fs::remove_file(&sock).is_ok() {
				ui::say(&format!("Removed stale socket {}", sock.display()));
			} else {
				return Err(Failure::new(
					exit::REFUSED,
					format!("Could not remove stale socket {}.", sock.display()),
					"It belongs to another account, and this folder has the sticky bit.",
					format!("Remove it as its owner: sudo rm -f -- {}", sock.display()),
				)
				.into());
			}
		}
	}
	match instance_pid() {
		Some(pid) if pid_alive(pid) => {
			ui::say(&format!("nextPYP is already running (pid {pid})."));
			ui::say("To start it again, run: nextpyp restart");
			return Ok(exit::OK);
		}
		Some(_) => {
			ui::say("Replacing a leftover nextPYP instance.");
			let _ = proc::run(
				"apptainer",
				&["instance", "stop", svc::INSTANCE],
				Duration::from_secs(60),
			);
		}
		None => {}
	}

	// The host processor, beside the instance. If anything after this fails, it is stopped
	// again: a start that did not happen leaves nothing running.
	let mut host_processor: Option<u32> = None;
	if std::env::var_os("PYP_HOSTPROCESSOR_OFF")
		.map(|v| v.is_empty())
		.unwrap_or(true)
	{
		let system = SysPaths::load()?
			.get("launcher")
			.with_file_name("nextpyp-host-processor");
		let exec = if system.is_file() && dev.is_none() {
			system
		} else {
			tree.here.join("host-processor")
		};
		if !exec.is_file() {
			return Err(Failure::new(
				exit::PREFLIGHT,
				"Host processor executable not found.",
				format!("Expected {}.", exec.display()),
				"Run nextpyp upgrade <version> to install it again.",
			)
			.into());
		}
		let log = fs::OpenOptions::new()
			.create(true)
			.append(true)
			.open(settings.local.join("logs/hostprocessor"))
			.context("could not open the host processor log")?;
		let mut command = Command::new(&exec);
		if dev.is_some() {
			command.args(["--log", "host_processor=trace"]);
		}
		let child = command
			.current_dir(&sockdir)
			.stdin(Stdio::null())
			.stdout(log.try_clone()?)
			.stderr(log)
			.spawn()
			.with_context(|| format!("could not start {}", exec.display()))?;
		ui::say(&format!("Host processor started (pid {}).", child.id()));
		host_processor = Some(child.id());
		// It keeps running after this command ends; it is not ours to wait for.
		std::mem::forget(child);
	}
	let test_run = dev.is_some_and(|d| d.main == "test");
	let result = start_instance(
		&tree,
		&settings,
		&container,
		&sockdir,
		host_processor,
		&dev_binds,
		dev.is_some(),
		test_run,
	);
	if !matches!(result, Ok(Started::Now)) || test_run {
		if let Some(pid) = host_processor {
			// SAFETY: a signal to the process this command started a moment ago.
			unsafe {
				libc::kill(pid as i32, libc::SIGTERM);
			}
			ui::say(&format!(
				"Stopped the host processor started for this attempt (pid {pid})."
			));
		}
	}
	result.map(|_| exit::OK)
}

enum Started {
	Now,
	/// Another start won the race: an instance is there and alive.
	Already,
}

#[allow(clippy::too_many_arguments)]
fn start_instance(
	tree: &Tree,
	settings: &Settings,
	container: &Path,
	sockdir: &Path,
	host_processor: Option<u32>,
	dev_binds: &[String],
	dev: bool,
	test_run: bool,
) -> Result<Started> {
	let mut binds: Vec<String> = dev_binds.to_vec();
	binds.extend([
		format!("{}:/var/micromon/config.toml", tree.config.display()),
		settings.local.display().to_string(),
		settings.shared.display().to_string(),
	]);
	if settings.shared_exec != settings.shared {
		binds.push(settings.shared_exec.display().to_string());
	}
	for bind in &settings.binds {
		// A key or folder named in config.toml before it exists must not stop the website:
		// Apptainer fails the whole start when a bind source is missing.
		if bind.exists() {
			binds.push(bind.display().to_string());
		} else {
			ui::warn(&format!("skipping missing bind {}", bind.display()));
		}
	}
	// Socket paths are limited to 108 bytes, so the socket folder gets a short name inside.
	binds.push(format!("{}:/run/nextpyp/sock", sockdir.display()));

	// MongoDB: a socket left in /tmp by a crashed run keeps the next one from starting.
	let mongo_sock = Path::new("/tmp/mongodb-27017.sock");
	if mongo_sock.exists() {
		if mongo_listening() {
			ui::warn(&format!(
				"MongoDB is already listening on port 27017. Its socket was left in place: {}",
				mongo_sock.display()
			));
		} else {
			ui::say(&format!(
				"Removing a leftover MongoDB socket: {}",
				mongo_sock.display()
			));
			if fs::remove_file(mongo_sock).is_err() {
				ui::warn(&format!(
					"{} belongs to another account and was not removed. Run: sudo rm -f {}",
					mongo_sock.display(),
					mongo_sock.display()
				));
			}
		}
	}
	let template = settings.local.join("db/mongod.conf.template");
	fsx::ensure_dir(&settings.local.join("db"))?;
	fsx::write_atomic(&template, MONGO_TEMPLATE.as_bytes(), 0o644)?;
	binds.push(format!("{}:/etc/mongod.conf.template", template.display()));

	let mut args: Vec<String> = Vec::new();
	for bind in &binds {
		args.push("--bind".to_string());
		args.push(bind.clone());
	}
	args.push("--writable-tmpfs".to_string());
	args.push("--no-home".to_string());
	if want_nv() {
		args.push("--nv".to_string());
	}
	if want_rocm() {
		args.push("--rocm".to_string());
	}
	args.push(container.display().to_string());

	let launcher = SysPaths::load()?.get("launcher");
	let bin = if launcher.is_file() {
		launcher
	} else {
		tree.here.join("nextpyp")
	};
	let quoted: Vec<String> = args.iter().map(|a| shell_quote(a)).collect();
	let mut env: Vec<(String, String)> = vec![
		("NEXTPYP_LOCAL".into(), settings.local.display().to_string()),
		("NEXTPYP_HEAPMIB".into(), settings.heap_mib.clone()),
		("NEXTPYP_JMX".into(), settings.jmx.clone()),
		("NEXTPYP_DATABASE_MEMGB".into(), settings.database_gb.clone()),
		("NEXTPYP_OOMDUMP".into(), settings.oomdump.clone()),
		(
			"NEXTPYP_HOSTPROCESSOR_PID".into(),
			host_processor.map(|p| p.to_string()).unwrap_or_default(),
		),
		("NEXTPYP_BIN".into(), bin.display().to_string()),
		("PYP_CONFIG_HOST".into(), tree.config.display().to_string()),
		("NEXTPYP_APPTAINER_ARGS".into(), format!("{} ", quoted.join(" "))),
	];
	if dev {
		env.push(("NEXTPYP_LOGS".into(), "dev".into()));
	} else if let Ok(logs) = std::env::var("NEXTPYP_LOGS") {
		env.push(("NEXTPYP_LOGS".into(), logs));
	}
	if test_run {
		// The tests are a program run in the container, not an instance: its output is the
		// developer's to watch, and its end is the end of this command.
		ui::say("Running the tests in the website container.");
		let mut command = Command::new("apptainer");
		command.arg("exec").args(&args).args([
			"java",
			"-Xmx2G",
			"-Djava.awt.headless=true",
			"-Dlogback.configurationFile=logback-test.xml",
			"@/opt/micromon/bin/classpath.txt",
			"edu.duke.bartesaghi.micromon.DevvmKt",
		]);
		for (key, value) in &env {
			command.env(key, value);
		}
		let status = command.status().context("could not run apptainer")?;
		ui::say(&format!("apptainer/JVM exited ({status})."));
		return Ok(Started::Now);
	}

	ui::say("Starting the website container.");
	let run = |env: &[(String, String)]| -> Result<proc::Output> {
		let mut cmd: Vec<&str> = vec!["instance", "start"];
		cmd.extend(args.iter().map(String::as_str));
		cmd.push(svc::INSTANCE);
		proc::run_with_env("apptainer", &cmd, env, Duration::from_secs(300))
	};
	let mut out = run(&env)?;
	if !out.success() {
		match instance_pid() {
			Some(pid) if pid_alive(pid) => {
				ui::say(&format!("nextPYP is already running (pid {pid})."));
				ui::say("To start it again, run: nextpyp restart");
				return Ok(Started::Already);
			}
			Some(_) => {
				ui::say("Replacing a leftover nextPYP instance.");
				let _ = proc::run(
					"apptainer",
					&["instance", "stop", svc::INSTANCE],
					Duration::from_secs(60),
				);
				out = run(&env)?;
			}
			None => {}
		}
	}
	if !out.success() {
		return Err(Failure::new(
			exit::FAILED,
			"The nextPYP instance did not start.",
			format!("Apptainer said: {}", out.tail(3).replace('\n', " | ")),
			"Run nextpyp stop, then nextpyp start. The website log is in the local folder under logs/.",
		)
		.into());
	}
	// A person watching gets the wait; systemd and scripts do their own.
	if std::io::stderr().is_terminal() || std::env::var("NP_HEALTH_SPIN").map(|v| v == "1").unwrap_or(false) {
		let service = Service::with_backend(tree, Backend::Direct);
		if !service.wait_healthy() {
			for log in ["init.log", "micromon", "mongod"] {
				let path = settings.local.join("logs").join(log);
				if let Ok(text) = fs::read_to_string(&path) {
					ui::say(&format!("Last lines of {}:", path.display()));
					let lines: Vec<&str> = text.lines().collect();
					for line in &lines[lines.len().saturating_sub(20)..] {
						ui::detail(line, true);
					}
				}
			}
			return Err(Failure::new(
				exit::FAILED,
				format!(
					"The instance started, but nothing answered at {}.",
					tree.listen_url()
				),
				"The website was still starting, or it stopped during startup.",
				"Read the logs above, then run nextpyp status.",
			)
			.into());
		}
		ui::ok("Website is answering.");
		ui::say(&format!("Open: {}", tree.open_url()));
	}
	Ok(Started::Now)
}

// ---- stop ---------------------------------------------------------------------------------------

pub fn stop(here: &Path) -> Result<u8> {
	let tree = Tree::open(here)?;
	if let Some(code) = route_to_unit(&tree, "stop")? {
		return Ok(code);
	}
	become_service(&tree)?;
	stop_direct(&tree)
}

fn stop_direct(tree: &Tree) -> Result<u8> {
	let sockdir = tree.local.look().join("sock");
	let mut anything = false;
	if instance_pid().is_some() {
		anything = true;
		// Long enough for MongoDB to flush: a killed mongod can need a repair on next start.
		let secs = timings::get(Timing::StopLimit).as_secs().max(1).to_string();
		let out = proc::run(
			"apptainer",
			&["instance", "stop", "-t", &secs, svc::INSTANCE],
			timings::get(Timing::StopLimit) + Duration::from_secs(30),
		)?;
		if !out.success() && instance_pid().is_some() {
			return Err(Failure::new(
				exit::FAILED,
				"The nextPYP instance did not stop.",
				format!("Apptainer said: {}", out.tail(2).replace('\n', " | ")),
				"Run: apptainer instance stop nextPYP",
			)
			.into());
		}
	}
	// User processors first: they panic when the host processor's end of their pipe closes.
	for user_first in [true, false] {
		for (_, pid, is_user) in processor_sockets(&sockdir) {
			if is_user != user_first || !pid_alive(pid) {
				continue;
			}
			if !is_processor(pid) {
				ui::warn(&format!(
					"pid {pid} is named by a processor socket but is another program now; it was left alone."
				));
				continue;
			}
			anything = true;
			ui::say(&format!(
				"Stopping the {} processor (pid {pid}).",
				if is_user { "user" } else { "host" }
			));
			// SAFETY: SIGTERM to a process just checked to be one of our processors.
			unsafe {
				libc::kill(pid as i32, libc::SIGTERM);
			}
		}
	}
	let started = Instant::now();
	let limit = timings::get(Timing::StopLimit);
	loop {
		let left = instance_pid().is_some()
			|| processor_sockets(&sockdir)
				.iter()
				.any(|(_, pid, _)| pid_alive(*pid) && is_processor(*pid));
		if !left {
			break;
		}
		if started.elapsed() > limit {
			return Err(Failure::new(
				exit::FAILED,
				"nextPYP did not stop completely.",
				format!(
					"After {}, the instance or a processor is still running.",
					ui::human_duration(limit)
				),
				"Run nextpyp status to see what is left.",
			)
			.into());
		}
		std::thread::sleep(Duration::from_millis(200));
	}
	if anything {
		ui::ok("nextPYP is stopped.");
	} else {
		ui::warn("nextPYP is not running.");
	}
	Ok(exit::OK)
}

pub fn restart(here: &Path) -> Result<u8> {
	let tree = Tree::open(here)?;
	// A configuration that cannot work is found before the running website is stopped.
	if let Err(err) = crate::tools::check_quietly(&tree) {
		crate::report(&err);
		return Err(Failure::new(
			exit::HEALTH,
			"nextpyp check failed. The running website was not restarted.",
			"The problem is described above.",
			"Fix it, then run: nextpyp restart",
		)
		.into());
	}
	if let Some(code) = route_to_unit(&tree, "restart")? {
		return Ok(code);
	}
	become_service(&tree)?;
	stop_direct(&tree)?;
	start(here)
}

// ---- status -------------------------------------------------------------------------------------

pub fn status(here: &Path, json: bool) -> Result<u8> {
	let tree = Tree::open(here)?;
	let service = Service::detect(&tree);
	let running = service.running_because();
	let answering = svc::answers(&tree.listen_url());
	let mut rows: Vec<(&str, String)> = vec![
		("version", tree.version().to_string()),
		("release", layout::current(&tree.here).unwrap_or_default()),
		("previous", tree.previous_version().to_string()),
		("install", tree.here.display().to_string()),
		("managed by", service.backend.as_str().to_string()),
		(
			"website",
			match (&running, answering) {
				(Some(_), true) => "running and answering".to_string(),
				(Some(why), false) => format!("running, not answering ({why})"),
				(None, true) => "answering, although nothing of this install runs".to_string(),
				(None, false) => "stopped".to_string(),
			},
		),
		("url", tree.open_url()),
		(
			"maintenance",
			if svc::maintenance_is_on(&tree) {
				"on".to_string()
			} else {
				"off".to_string()
			},
		),
	];
	// The compute container, and a download of it that is under way or failed.
	let store = crate::container::Store::new(&tree.containers, tree.version());
	rows.push((
		"compute container",
		match store.live_name() {
			Some(name) if tree.containers.join(&name).exists() => name,
			Some(name) => format!("{name} (missing)"),
			None if tree.containers.join(crate::container::FILE).is_file() => "pyp.sif".to_string(),
			None => "not installed".to_string(),
		},
	));
	if let Some(status) = store.read_status() {
		if status.state != crate::container::State::Verified {
			rows.push((
				"container download",
				format!(
					"{} {}{}",
					status.state.as_str(),
					ui::amounts(status.bytes, status.total),
					if status.error.is_empty() {
						String::new()
					} else {
						format!(" ({})", status.error)
					}
				),
			));
		}
	}
	if let Some((_, free)) = crate::check::space_kib(&tree.containers) {
		rows.push(("free space", ui::human_bytes(free * 1024)));
	}
	if tree.local.look().join("pending/config.toml").is_file() {
		rows.push((
			"pending configuration",
			"waiting; see nextpyp config diff, apply with nextpyp config apply".to_string(),
		));
	}
	let mut newer: Vec<String> = Vec::new();
	for dir in layout::EDITABLE {
		if let Ok(files) = layout::list_files(&tree.here.join(dir)) {
			newer.extend(
				files
					.into_iter()
					.filter(|f| f.ends_with(".new"))
					.map(|f| format!("{dir}/{f}")),
			);
		}
	}
	if !newer.is_empty() {
		rows.push(("release copies of files you edited", newer.join(", ")));
	}
	if let Some(record) = txn::read_active(&tree.here)? {
		rows.push((
			"unfinished",
			format!(
				"{} to {} stopped at {}; run nextpyp recover",
				record.kind,
				record.to_version,
				record.phase.as_str()
			),
		));
	}
	if json {
		let body: Vec<String> = rows
			.iter()
			.map(|(k, v)| {
				format!(
					"  \"{}\": \"{}\"",
					k.replace(' ', "_"),
					v.replace('\\', "\\\\").replace('"', "\\\"")
				)
			})
			.collect();
		println!("{{\n{},\n  \"ok\": true\n}}", body.join(",\n"));
	} else {
		for (k, v) in rows {
			match status_tone(k, &v) {
				Some(tone) => println!("{k}: {}", ui::tone(tone, &v)),
				None => println!("{k}: {v}"),
			}
		}
	}
	Ok(exit::OK)
}

/// Which status values stand out on a terminal: a healthy website, and states that need
/// someone to look or act. Everything else is plain.
fn status_tone(key: &str, value: &str) -> Option<ui::Tone> {
	use ui::Tone::{Bad, Caution, Good};
	match key {
		"website" if value == "running and answering" => Some(Good),
		"website" if value.starts_with("running, not answering") => Some(Bad),
		"website" => Some(Caution),
		"maintenance" if value == "on" => Some(Caution),
		"compute container" if value == "not installed" || value.ends_with("(missing)") => Some(Bad),
		"container download" if value.starts_with("failed") => Some(Bad),
		"container download" => Some(Caution),
		"pending configuration" | "release copies of files you edited" => Some(Caution),
		"unfinished" => Some(Bad),
		_ => None,
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn start_settings_are_read_in_one_answer() {
		let s = parse_settings("localDir=/x/local\nsharedDir=/x/shared\nsharedExecDir=/x/exec\ncontainer=/x/exec/containers/pyp.sif\nheapMiB=2048\njmx=\ndatabaseGB=1.5\noomdump=on\nbind=/data\nbind=/data two\n");
		assert_eq!(s.local, PathBuf::from("/x/local"));
		assert_eq!(s.heap_mib, "2048");
		assert_eq!(s.jmx, "");
		assert_eq!(s.oomdump, "on");
		assert_eq!(s.binds, vec![PathBuf::from("/data"), PathBuf::from("/data two")]);
	}

	#[test]
	fn the_older_bind_list_is_understood() {
		assert_eq!(
			parse_old_binds("--bind \"/a\" --bind \"/b c\""),
			vec![PathBuf::from("/a"), PathBuf::from("/b c")]
		);
		assert!(parse_old_binds("").is_empty());
	}

	#[test]
	fn words_are_quoted_as_the_shell_does() {
		assert_eq!(shell_quote("/opt/nextpyp/local"), "/opt/nextpyp/local");
		assert_eq!(shell_quote("/data/my files:/mnt"), "/data/my\\ files:/mnt");
		assert_eq!(shell_quote("it's"), "it\\'s");
		assert_eq!(shell_quote(""), "''");
	}

	#[test]
	fn only_our_processors_count_as_processors() {
		// This test process is not one.
		assert!(!is_processor(std::process::id()));
		assert!(!is_processor(4_000_000));
	}
}
