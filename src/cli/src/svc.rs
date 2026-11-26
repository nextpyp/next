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
			if let Some(pid) = pid {
				if Path::new("/proc").join(pid.to_string()).exists() {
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
		let started = Instant::now();
		let mut spinner = ui::Spinner::new("Waiting for the website to stop", limit);
		while let Some(why) = self.running_because() {
			if started.elapsed() > limit {
				spinner.finish();
				return Err(Failure::new(
					exit::PREFLIGHT,
					"nextPYP did not stop.",
					format!("After {}, {why}.", ui::human_duration(limit)),
					"Nothing was changed. Stop it by hand (systemctl stop nextPYP, or nextpyp stop), then run the same command again.",
				)
				.into());
			}
			spinner.tick();
			std::thread::sleep(Duration::from_millis(250));
		}
		spinner.finish();
		Ok(())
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
