//! The website as a service: one way to ask whether it runs, one way to stop it, one way to
//! start it, whatever manages it (systemd, a user unit, or nothing).
//!
//! "Running" is a single predicate used as a hard gate after a stop: the unit is active, or
//! an Apptainer instance named nextPYP exists for the service account, or a processor socket
//! names a live process. A stop is not finished until all of that is false.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};

use crate::actor;
use crate::failure::{exit, Failure};
use crate::fsx;
use crate::hooks;
use crate::proc;
use crate::timings::{self, Timing};
use crate::tree::{self, Tree};
use crate::ui;

pub const UNIT: &str = "nextPYP";
pub const USER_UNIT: &str = "nextpyp";
pub const INSTANCE: &str = "nextPYP";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Backend {
	/// The system unit nextPYP.service.
	Systemd,
	/// The per-user unit nextpyp.service.
	User,
	/// No unit: the nextpyp script starts and stops the instance.
	Direct,
}

impl Backend {
	pub fn as_str(self) -> &'static str {
		match self {
			Backend::Systemd => "systemd",
			Backend::User => "user",
			Backend::Direct => "direct",
		}
	}

	pub fn parse(s: &str) -> Option<Backend> {
		match s {
			"systemd" => Some(Backend::Systemd),
			"user" => Some(Backend::User),
			"direct" => Some(Backend::Direct),
			_ => None,
		}
	}
}

pub struct Service<'a> {
	pub tree: &'a Tree,
	pub backend: Backend,
}

const SHORT: Duration = Duration::from_secs(30);

/// Stop or start the system unit: directly as root, through the root side of a command that
/// root started, and only as a last resort through `sudo -n`. Err holds what was said.
/// systemd counts deliberate starts against the unit's StartLimitBurst too, not only the
/// restarts after a crash: an install, an upgrade and a rollback within a minute, and the next
/// start is refused ("start request repeated too quickly"). Before starting on purpose, the
/// count is cleared. `prefix` is how systemctl is run (["sudo", "-n"], or nothing). Best effort:
/// a start that is still refused says so itself.
pub fn clear_start_limit(prefix: &[&str], user_flag: &[&str], unit: &str) {
	let mut argv: Vec<&str> = prefix.to_vec();
	argv.push("systemctl");
	argv.extend_from_slice(user_flag);
	argv.extend_from_slice(&["reset-failed", unit]);
	let _ = proc::run(argv[0], &argv[1..], SHORT);
}

/// Show the last lines the unit logged. systemctl only says that a start failed and where
/// to look; what `nextpyp start` said inside the unit (what happened, why, what to do) is in
/// the journal, and a person should not have to know that. Best effort: nothing is shown
/// when the journal cannot be read.
pub fn show_unit_log(user_flag: &[&str], unit: &str) {
	if !proc::available("journalctl") {
		return;
	}
	let mut args: Vec<&str> = user_flag.to_vec();
	args.extend_from_slice(&["-u", unit, "-n", "15", "--no-pager", "-o", "cat"]);
	let read = |program: &str, argv: &[&str]| -> Option<String> {
		proc::run(program, argv, SHORT)
			.ok()
			.filter(|o| o.success())
			.map(|o| o.stdout_text())
			.filter(|t| !t.trim().is_empty())
	};
	let mut text = read("journalctl", &args);
	if text.is_none() && user_flag.is_empty() && !crate::who::is_root() && proc::available("sudo") {
		let mut argv = vec!["-n", "journalctl"];
		argv.extend_from_slice(&args);
		text = read("sudo", &argv);
	}
	let Some(text) = text else {
		return;
	};
	ui::say(&format!(
		"Last lines of the service's log (journalctl -u {unit}):"
	));
	for line in text.lines().filter(|l| !l.trim().is_empty()) {
		ui::detail(line, true);
	}
}

fn system_unit(action: &str, limit: Duration) -> Result<std::result::Result<(), String>> {
	if crate::who::is_split() {
		let verb = if action == "stop" {
			actor::Verb::StopUnit
		} else {
			actor::Verb::StartUnit
		};
		return Ok(actor::ask(verb).map(|_| ()).map_err(|e| e.to_string()));
	}
	let out = if crate::who::is_root() || !proc::available("sudo") {
		if action != "stop" {
			clear_start_limit(&[], &[], UNIT);
		}
		proc::run("systemctl", &[action, UNIT], limit)?
	} else {
		// PYP_SUDO=doas for machines that use doas where others use sudo.
		let sudo = match std::env::var("PYP_SUDO").as_deref() {
			Ok("doas") => "doas",
			_ => "sudo",
		};
		if action != "stop" {
			clear_start_limit(&[sudo, "-n"], &[], UNIT);
		}
		proc::run(sudo, &["-n", "systemctl", action, UNIT], limit)?
	};
	Ok(if out.success() {
		Ok(())
	} else {
		Err(last_line(&out))
	})
}

impl<'a> Service<'a> {
	/// Find out what manages the website of this install.
	pub fn detect(tree: &'a Tree) -> Service<'a> {
		let backend = if !proc::available("systemctl") {
			Backend::Direct
		} else if proc::run("systemctl", &["cat", &format!("{UNIT}.service")], SHORT)
			.map(|o| o.success())
			.unwrap_or(false)
		{
			Backend::Systemd
		} else if proc::run(
			"systemctl",
			&["--user", "cat", &format!("{USER_UNIT}.service")],
			SHORT,
		)
		.map(|o| o.success())
		.unwrap_or(false)
		{
			Backend::User
		} else {
			Backend::Direct
		};
		Service { tree, backend }
	}

	pub fn with_backend(tree: &'a Tree, backend: Backend) -> Service<'a> {
		Service { tree, backend }
	}

	fn unit_active(&self) -> bool {
		match self.backend {
			Backend::Systemd => proc::run("systemctl", &["is-active", "--quiet", UNIT], SHORT)
				.map(|o| o.success())
				.unwrap_or(false),
			Backend::User => proc::run("systemctl", &["--user", "is-active", "--quiet", USER_UNIT], SHORT)
				.map(|o| o.success())
				.unwrap_or(false),
			Backend::Direct => false,
		}
	}

	/// `apptainer instance list` for the account the website runs as, one line per row. None
	/// when this process cannot list that account's instances: only root can, so a command root
	/// split asks its root side, and the install owner without sudo cannot see them at all.
	fn instance_rows(&self) -> Option<Vec<String>> {
		if !proc::available("apptainer") {
			return None;
		}
		let me = tree::current_user();
		let account = self.tree.service_account().unwrap_or_else(|| me.clone());
		let text = if account == me {
			proc::run("apptainer", &["instance", "list"], SHORT)
				.ok()?
				.stdout_text()
		} else if crate::who::is_root() {
			proc::run("apptainer", &["instance", "list", "-u", &account], SHORT)
				.ok()?
				.stdout_text()
		} else if actor::has_root_side() {
			// The root side's answer is one line, its rows joined with " | ".
			actor::ask(actor::Verb::InstanceList)
				.ok()?
				.split(" | ")
				.collect::<Vec<_>>()
				.join("\n")
		} else {
			return None;
		};
		Some(text.lines().map(str::to_string).collect())
	}

	/// The pid of the Apptainer instance named nextPYP, listed as the service account.
	fn instance_pid(&self) -> Option<u32> {
		for line in self.instance_rows()?.iter().skip(1) {
			let mut parts = line.split_whitespace();
			if parts.next() == Some(INSTANCE) {
				return Some(parts.next().and_then(|p| p.parse().ok()).unwrap_or(0));
			}
		}
		None
	}

	/// Whether this process can see the service account's instances at all.
	pub fn can_list_instances(&self) -> bool {
		self.instance_rows().is_some()
	}

	/// The image the instance named nextPYP runs, when this account can list it.
	pub fn instance_image(&self) -> Option<PathBuf> {
		for line in self.instance_rows()?.iter().skip(1) {
			let mut parts = line.split_whitespace();
			if parts.next() == Some(INSTANCE) {
				// name, pid, (ip, empty), image: the image is the last field.
				return parts.last().map(PathBuf::from);
			}
		}
		None
	}

	/// A processor socket whose pid is alive: host-processor-<pid>, user-processor-<pid>-<user>.
	fn live_socket(&self) -> Option<PathBuf> {
		let dir = self.tree.local.look().join("sock");
		for entry in fs::read_dir(&dir).ok()?.flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			let pid = if let Some(rest) = name.strip_prefix("host-processor-") {
				rest.parse::<u32>().ok()
			} else if let Some(rest) = name.strip_prefix("user-processor-") {
				rest.split('-').next().and_then(|p| p.parse::<u32>().ok())
			} else {
				None
			};
			// A pid in a socket's name may since belong to anything: only a live processor counts.
			if let Some(pid) = pid {
				if is_processor(pid) {
					return Some(entry.path());
				}
			}
		}
		None
	}

	/// Why the website counts as running, or None when nothing of it runs.
	pub fn running_because(&self) -> Option<String> {
		if self.unit_active() {
			return Some(match self.backend {
				Backend::Systemd => format!("the system service {UNIT} is active"),
				_ => format!("the user service {USER_UNIT} is active"),
			});
		}
		if let Some(pid) = self.instance_pid() {
			return Some(format!(
				"an Apptainer instance named {INSTANCE} is running (pid {pid})"
			));
		}
		if let Some(sock) = self.live_socket() {
			return Some(format!("a live processor socket is open: {}", sock.display()));
		}
		None
	}

	pub fn is_running(&self) -> bool {
		self.running_because().is_some()
	}

	/// Run the install's own nextpyp script, as the service account when we are root.
	fn script(&self, verb: &str, limit: Duration) -> Result<proc::Output> {
		let script = self.tree.here.join("nextpyp");
		let script = script.to_string_lossy();
		let me = tree::current_user();
		match self.tree.service_account() {
			Some(account) if account != me && crate::who::is_root() => {
				proc::run("runuser", &["-u", &account, "--", &script, verb], limit)
			}
			_ => proc::run(&script, &[verb], limit),
		}
	}

	/// Stop the website and wait until nothing of it runs.
	pub fn stop(&self) -> Result<()> {
		let limit = timings::get(Timing::StopLimit);
		let result = match self.backend {
			Backend::Systemd => system_unit("stop", limit)?,
			Backend::User => as_result(proc::run("systemctl", &["--user", "stop", USER_UNIT], limit)?),
			Backend::Direct => as_result(self.script("stop", limit)?),
		};
		if let Err(said) = result {
			let why = match self.backend {
				Backend::Systemd if !crate::who::is_root() && !actor::has_root_side() => {
					"Stopping the system service needs root, and sudo did not succeed without a password."
						.to_string()
				}
				_ => format!("The stop command said: {said}"),
			};
			return Err(Failure::new(
				exit::PREFLIGHT,
				"Could not stop nextPYP.",
				why,
				"Re-run this command with sudo, or stop the website yourself and run it again.",
			)
			.into());
		}
		if self.backend != Backend::Direct {
			self.stop_stray_instance()?;
			self.stop_stray_processors()?;
		}
		let started = Instant::now();
		let mut spinner = ui::Spinner::new("Waiting for the website to stop", limit);
		while let Some(why) = self.running_because() {
			if started.elapsed() > limit {
				spinner.finish();
				return Err(Failure::new(
					exit::PREFLIGHT,
					"nextPYP did not stop.",
					format!("After {}, {why}.", ui::human_duration(limit)),
					format!(
						"Nothing was changed. Stop it by hand ({}), then run the same command again.",
						self.stop_by_hand()
					),
				)
				.into());
			}
			spinner.tick();
			std::thread::sleep(Duration::from_millis(250));
		}
		spinner.finish();
		Ok(())
	}

	/// The website's instance after its unit was stopped. systemd ends every process of a unit
	/// when it stops it, so an instance that is still there was started outside the unit: by
	/// hand, or by an older release. Stopping the unit does not stop it; its account must.
	fn stop_stray_instance(&self) -> Result<()> {
		let Some(pid) = self.instance_pid() else {
			return Ok(());
		};
		if pid != 0 && pid_in_our_unit(pid) {
			// Still the unit's, on its way down.
			return Ok(());
		}
		let account = self
			.tree
			.service_account()
			.unwrap_or_else(|| "the website's account".to_string());
		let from = pid_cgroup(pid)
			.filter(|c| c.contains("/session-") && c.ends_with(".scope"))
			.map(|_| " from a login session")
			.unwrap_or("");
		ui::say(&format!(
			"The website runs outside {}: its Apptainer instance (pid {pid}, as {account}) was started{from}, so stopping the unit does not stop it. Stopping the instance as {account}.",
			self.unit_name()
		));
		crate::who::as_service(self.tree, crate::who::ServiceOp::StopInstance).map_err(|err| {
			Failure::new(
				exit::PREFLIGHT,
				"nextPYP did not stop.",
				format!(
					"Its instance runs outside {}, and stopping it failed: {err:#}",
					self.unit_name()
				),
				format!(
					"Nothing was changed. Stop it by hand ({}), then run the same command again.",
					self.stop_by_hand()
				),
			)
		})?;
		Ok(())
	}

	/// The website's processors after its unit was stopped: a host processor started with a
	/// website outside the unit outlives it. As with the instance, its account stops it.
	fn stop_stray_processors(&self) -> Result<()> {
		let strays = stray_processors(&self.tree.local.look().join("sock"));
		if strays.is_empty() {
			return Ok(());
		}
		let account = self
			.tree
			.service_account()
			.unwrap_or_else(|| "the website's account".to_string());
		let pids: Vec<String> = strays.iter().map(|(_, pid)| pid.to_string()).collect();
		ui::say(&format!(
			"Processors of the website run outside {} (pid {}). Stopping them as {account}.",
			self.unit_name(),
			pids.join(", ")
		));
		crate::who::as_service(self.tree, crate::who::ServiceOp::StopProcessors).map_err(|err| {
			Failure::new(
				exit::PREFLIGHT,
				"nextPYP did not stop.",
				format!(
					"Processors of the website run outside {}: {err:#}",
					self.unit_name()
				),
				format!(
					"Nothing was changed. Stop them by hand (sudo kill {}), then run the same command again.",
					pids.join(" ")
				),
			)
		})?;
		Ok(())
	}

	fn unit_name(&self) -> String {
		match self.backend {
			Backend::User => format!("{USER_UNIT}.service"),
			_ => format!("{UNIT}.service"),
		}
	}

	/// What stops this website by hand: the unit, and an instance outside it.
	fn stop_by_hand(&self) -> String {
		let account = self
			.tree
			.service_account()
			.unwrap_or_else(|| "<the website's account>".to_string());
		let unit = match self.backend {
			Backend::Systemd => format!("sudo systemctl stop {UNIT}"),
			Backend::User => format!("systemctl --user stop {USER_UNIT}"),
			Backend::Direct => "nextpyp stop".to_string(),
		};
		format!(
			"{unit}; and outside it: sudo -u {account} apptainer instance stop {INSTANCE}, sudo pkill -u {account} -x host-processor"
		)
	}

	/// Start the website. Returns when the start command has returned; health is separate.
	pub fn start(&self) -> Result<()> {
		// Whoever held the unit off for a switch is done by the time it asks for a start.
		inhibit(self.backend, false);
		let limit = timings::get(Timing::HealthLimit);
		let result = match self.backend {
			Backend::Systemd => system_unit("start", limit)?,
			Backend::User => as_result(proc::run("systemctl", &["--user", "start", USER_UNIT], limit)?),
			Backend::Direct => as_result(self.script("start", limit)?),
		};
		if let Err(said) = result {
			return Err(Failure::new(
				exit::HEALTH,
				"nextPYP did not start.",
				format!("The start command said: {said}"),
				"Read the website log, then run: nextpyp start",
			)
			.into());
		}
		Ok(())
	}

	/// Wait until the website answers on its port. False when it never did within the limit.
	pub fn wait_healthy(&self) -> bool {
		let url = self.tree.listen_url();
		let limit = timings::get(Timing::HealthLimit);
		let poll = timings::get(Timing::HealthPoll);
		let started = Instant::now();
		let mut spinner = ui::Spinner::new("Waiting for the website", limit);
		loop {
			if answers(&url) {
				spinner.finish();
				return true;
			}
			if started.elapsed() > limit {
				spinner.finish();
				return false;
			}
			spinner.tick();
			std::thread::sleep(poll);
		}
	}
}

/// Hold the unit off, or let it go. While releases are being switched, a start that systemd
/// or a person asks for must not happen: the units carry
/// `ConditionPathExists=!<runtime dir>/nextpyp/inhibit`, so such a start is skipped, not
/// failed. Best effort: without root (and without a root side) the system unit cannot be held,
/// and the transaction relies on its own checks.
pub fn inhibit(backend: Backend, on: bool) {
	let file = match backend {
		Backend::Direct => return,
		Backend::User => match std::env::var_os("XDG_RUNTIME_DIR").filter(|d| !d.is_empty()) {
			Some(dir) => PathBuf::from(dir).join("nextpyp/inhibit"),
			None => return,
		},
		Backend::Systemd => {
			if !crate::who::is_root() {
				if actor::has_root_side() {
					let _ = actor::ask(if on {
						actor::Verb::InhibitOn
					} else {
						actor::Verb::InhibitOff
					});
				}
				return;
			}
			match crate::paths::SysPaths::load() {
				Ok(paths) => paths.get("run-dir").join("inhibit"),
				Err(_) => return,
			}
		}
	};
	if on {
		if fsx::ensure_dir(fsx::parent(&file)).is_ok() {
			let _ = fsx::write_atomic(&file, b"a nextPYP upgrade is switching releases\n", 0o644);
		}
	} else {
		let _ = fs::remove_file(&file);
	}
}

/// Whether anything answers at `url` (any HTTP status counts: the site is up).
pub fn answers(url: &str) -> bool {
	if proc::available("curl") {
		return proc::run(
			"curl",
			&["-sS", "-o", "/dev/null", "--max-time", "2", url],
			Duration::from_secs(5),
		)
		.map(|o| o.success())
		.unwrap_or(false);
	}
	proc::run(
		"wget",
		&["-q", "-O", "/dev/null", "--timeout=2", "--tries=1", url],
		Duration::from_secs(5),
	)
	.map(|o| o.success())
	.unwrap_or(false)
}

fn as_result(out: proc::Output) -> std::result::Result<(), String> {
	if out.success() {
		Ok(())
	} else {
		Err(last_line(&out))
	}
}

fn last_line(out: &proc::Output) -> String {
	let text = format!("{}\n{}", out.stdout_text(), out.stderr_text());
	text.lines()
		.map(str::trim)
		.rfind(|l| !l.is_empty())
		.unwrap_or("nothing")
		.to_string()
}

// ---- maintenance ------------------------------------------------------------------------------

/// The flag that makes the website refuse new jobs. It lives in the install directory and is
/// copied to sharedExec, where the website reads it.
/// The copy the website reads is written first, so a failure never leaves the install's flag
/// saying "on" while the website takes jobs.
/// Whether a pid is one of our processors: a pid in a socket name can have been reused by
/// anything, and nothing else is ever signalled.
pub fn is_processor(pid: u32) -> bool {
	fs::read_to_string(format!("/proc/{pid}/comm"))
		.map(|c| {
			let c = c.trim();
			c.starts_with("host-processor")
				|| c.starts_with("user-processor")
				|| c.starts_with("nextpyp-host")
		})
		.unwrap_or(false)
}

/// Processors named by the sockets of `sockdir` that are alive and not in the website's unit.
fn stray_processors(sockdir: &Path) -> Vec<(PathBuf, u32)> {
	let mut out = Vec::new();
	for entry in fs::read_dir(sockdir).into_iter().flatten().flatten() {
		let name = entry.file_name().to_string_lossy().into_owned();
		let pid = name
			.strip_prefix("host-processor-")
			.and_then(|r| r.parse::<u32>().ok())
			.or_else(|| {
				name.strip_prefix("user-processor-")
					.and_then(|r| r.split('-').next())
					.and_then(|p| p.parse::<u32>().ok())
			});
		if let Some(pid) = pid {
			if is_processor(pid) && !pid_in_our_unit(pid) {
				out.push((entry.path(), pid));
			}
		}
	}
	out
}

/// The uid a process runs as, from /proc.
fn pid_uid(pid: u32) -> Option<u32> {
	let status = fs::read_to_string(format!("/proc/{pid}/status")).ok()?;
	status
		.lines()
		.find_map(|l| l.strip_prefix("Uid:"))
		.and_then(|rest| rest.split_whitespace().next())
		.and_then(|u| u.parse().ok())
}

/// Stop the stray processors that are this account's (who.rs ServiceOp): SIGTERM, then SIGKILL
/// after 15s, and their sockets go. Err names those that are another account's, or that
/// would not end.
pub fn stop_processors_as_me(sockdir: &Path) -> Result<String> {
	let me = hooks::real_euid();
	let strays = stray_processors(sockdir);
	let (mine, others): (Vec<_>, Vec<_>) = strays.into_iter().partition(|(_, pid)| pid_uid(*pid) == Some(me));
	for (_, pid) in &mine {
		// SAFETY: a signal to a processor of this account, checked just above.
		unsafe {
			libc::kill(*pid as i32, libc::SIGTERM);
		}
	}
	let deadline = Instant::now() + Duration::from_secs(15);
	while mine.iter().any(|(_, pid)| is_processor(*pid)) && Instant::now() < deadline {
		std::thread::sleep(Duration::from_millis(200));
	}
	for (_, pid) in &mine {
		if is_processor(*pid) {
			// SAFETY: as above; it did not end on SIGTERM.
			unsafe {
				libc::kill(*pid as i32, libc::SIGKILL);
			}
		}
	}
	std::thread::sleep(Duration::from_millis(300));
	let mut left = Vec::new();
	for (sock, pid) in mine.iter().chain(others.iter()) {
		if is_processor(*pid) {
			let who = pid_uid(*pid)
				.and_then(tree::user_name)
				.unwrap_or_else(|| "another account".to_string());
			left.push(format!("pid {pid} ({who})"));
		} else {
			let _ = fs::remove_file(sock);
		}
	}
	if left.is_empty() {
		Ok(String::new())
	} else {
		Err(anyhow::anyhow!("still running: {}", left.join(", ")))
	}
}

/// The control group of a process, as /proc tells it (cgroup v2: one "0::<path>" line).
fn pid_cgroup(pid: u32) -> Option<String> {
	let text = fs::read_to_string(format!("/proc/{pid}/cgroup")).ok()?;
	text.lines()
		.find_map(|l| l.strip_prefix("0::"))
		.or_else(|| text.lines().find_map(|l| l.rsplit_once(':').map(|(_, p)| p)))
		.map(str::to_string)
}

fn in_unit_cgroup(cgroup: &str) -> bool {
	cgroup.contains(&format!("/{UNIT}.service")) || cgroup.contains(&format!("/{USER_UNIT}.service"))
}

fn pid_in_our_unit(pid: u32) -> bool {
	pid_cgroup(pid).is_some_and(|c| in_unit_cgroup(&c))
}

/// Whether this process runs as the website's own unit (its ExecStart and ExecStop). Not the
/// same as INVOCATION_ID being set: every process of any service has that, a terminal or an
/// editor started by the user's systemd included, and from there `nextpyp start` would start
/// the website beside its unit instead of asking the unit.
pub fn inside_own_unit() -> bool {
	// The fake systemd of the tests has no control groups; its units' processes carry
	// INVOCATION_ID, and only they.
	if hooks::persona().is_some() {
		return std::env::var_os("INVOCATION_ID").is_some();
	}
	match fs::read_to_string("/proc/self/cgroup") {
		Ok(text) => text.lines().any(in_unit_cgroup),
		Err(_) => std::env::var_os("INVOCATION_ID").is_some(),
	}
}

/// `apptainer instance stop` of the website's instance, as this account (who.rs ServiceOp).
pub fn stop_instance_as_me() -> Result<String> {
	let out = proc::run(
		"apptainer",
		&["instance", "stop", "-t", "60", INSTANCE],
		Duration::from_secs(90),
	)?;
	if out.success() {
		Ok(String::new())
	} else {
		Err(anyhow::anyhow!("{}", last_line(&out)))
	}
}

pub fn maintenance_on(tree: &Tree, why: &str) -> Result<()> {
	let text = format!("who={}\nwhen={}\nwhy={why}\n", tree::current_user(), utc_now());
	if tree.shared_exec != tree.here && tree.shared_exec.is_dir() {
		fsx::write_atomic(&tree.shared_exec.join("maintenance"), text.as_bytes(), 0o444)?;
	}
	fsx::write_atomic(&tree.here.join("maintenance"), text.as_bytes(), 0o644)?;
	Ok(())
}

/// Err names a flag that is still there: the website's copy first, since that one refuses jobs.
pub fn maintenance_off(tree: &Tree) -> Result<()> {
	if tree.shared_exec != tree.here {
		let flag = tree.shared_exec.join("maintenance");
		fsx::remove_file_gone(&flag).with_context(|| format!("could not remove {}", flag.display()))?;
	}
	let flag = tree.here.join("maintenance");
	fsx::remove_file_gone(&flag).with_context(|| format!("could not remove {}", flag.display()))?;
	Ok(())
}

/// For the steps of an upgrade that clear the flag on their way out: a flag left behind is
/// said, not swallowed.
pub fn maintenance_off_or_warn(tree: &Tree) {
	if let Err(err) = maintenance_off(tree) {
		ui::warn(&format!(
			"{err:#}. New jobs stay refused until it is gone: nextpyp maintenance off"
		));
	}
}

pub fn maintenance_is_on(tree: &Tree) -> bool {
	tree.here.join("maintenance").exists()
}

pub fn utc_now() -> String {
	let secs = std::time::SystemTime::now()
		.duration_since(std::time::UNIX_EPOCH)
		.map(|d| d.as_secs())
		.unwrap_or(0);
	let days = (secs / 86400) as i64;
	// Civil date from days since the epoch.
	let z = days + 719_468;
	let era = z.div_euclid(146_097);
	let doe = z.rem_euclid(146_097);
	let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
	let y = yoe + era * 400;
	let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
	let mp = (5 * doy + 2) / 153;
	let d = doy - (153 * mp + 2) / 5 + 1;
	let m = if mp < 10 { mp + 3 } else { mp - 9 };
	let y = if m <= 2 { y + 1 } else { y };
	format!(
		"{y:04}-{m:02}-{d:02}T{:02}:{:02}:{:02}Z",
		(secs / 3600) % 24,
		(secs / 60) % 60,
		secs % 60
	)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn backends_round_trip() {
		for b in [Backend::Systemd, Backend::User, Backend::Direct] {
			assert_eq!(Backend::parse(b.as_str()), Some(b));
		}
		assert_eq!(Backend::parse("other"), None);
	}

	#[test]
	fn the_clock_prints_utc() {
		let now = utc_now();
		assert_eq!(now.len(), 20);
		assert!(now.ends_with('Z'));
	}
}
