//! Who does what. An upgrade started by root does not run as root: almost all of it happens in
//! the install tree, which belongs to the install owner (and on a root-squashed export root
//! cannot even write there). But a few steps need root: stopping and starting the system
//! unit, writing the launchers in /usr/bin, refreshing the per-user processors.
//!
//! So a root-started command splits once, at the very beginning, while a terminal may still be
//! there to ask for a password: the process forks, the child becomes the install owner and
//! runs the whole command, and the parent stays root and does only what the child asks for
//! from a fixed list of verbs, over a private socket. Nothing depends on a sudo ticket staying
//! valid for the length of an upgrade, and root never acts on a path the child made up: every
//! verb is about this install or the nextPYP unit, by name.

use std::io::{BufRead, BufReader, Write};
use std::os::unix::net::UnixStream;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::Duration;

use anyhow::{anyhow, Context, Result};

use crate::fsx;
use crate::hooks;
use crate::proc;
use crate::svc;
use crate::timings::{self, Timing};

/// What the root side will do. Nothing else.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Verb {
	/// systemctl stop nextPYP
	StopUnit,
	/// systemctl start nextPYP
	StartUnit,
	/// Write the launcher and the host-processor link in the system bin directory.
	Launchers,
	/// Run the install's `nextpyp upgrade-users`.
	UserProcessors,
	/// Hold the unit off while releases are switched, and let it go again.
	InhibitOn,
	InhibitOff,
	/// The installer's root work, in the order it happens. What each one does is fixed by
	/// the plan the installer made before it split; the request carries no arguments.
	InstallEarly,
	InstallDirs,
	InstallConfig,
	InstallLate,
	InstallStart,
	InstallFetch,
	/// The uninstaller's root work.
	UninstallSystem,
	UninstallData,
	/// The database snapshot of an upgrade, done as the account that owns the local directory
	/// (see snap.rs). Their arguments are a version or a file name, never a path.
	SnapMeasure,
	SnapTake,
	SnapRestore,
	SnapCommit,
	/// `apptainer instance list` as the account that owns the local directory.
	InstanceList,
}

impl Verb {
	pub fn as_str(self) -> &'static str {
		match self {
			Verb::StopUnit => "stop-unit",
			Verb::StartUnit => "start-unit",
			Verb::Launchers => "launchers",
			Verb::UserProcessors => "user-processors",
			Verb::InhibitOn => "inhibit-on",
			Verb::InhibitOff => "inhibit-off",
			Verb::InstallEarly => "install-early",
			Verb::InstallDirs => "install-dirs",
			Verb::InstallConfig => "install-config",
			Verb::InstallLate => "install-late",
			Verb::InstallStart => "install-start",
			Verb::InstallFetch => "install-fetch",
			Verb::UninstallSystem => "uninstall-system",
			Verb::UninstallData => "uninstall-data",
			Verb::SnapMeasure => "snap-measure",
			Verb::SnapTake => "snap-take",
			Verb::SnapRestore => "snap-restore",
			Verb::SnapCommit => "snap-commit",
			Verb::InstanceList => "instance-list",
		}
	}

	/// How many arguments a request for this verb carries.
	pub fn arity(self) -> usize {
		match self {
			Verb::SnapMeasure | Verb::SnapTake => 1,
			Verb::SnapRestore => 2,
			_ => 0,
		}
	}

	pub fn parse(s: &str) -> Option<Verb> {
		Some(match s {
			"stop-unit" => Verb::StopUnit,
			"start-unit" => Verb::StartUnit,
			"launchers" => Verb::Launchers,
			"user-processors" => Verb::UserProcessors,
			"inhibit-on" => Verb::InhibitOn,
			"inhibit-off" => Verb::InhibitOff,
			"install-early" => Verb::InstallEarly,
			"install-dirs" => Verb::InstallDirs,
			"install-config" => Verb::InstallConfig,
			"install-late" => Verb::InstallLate,
			"install-start" => Verb::InstallStart,
			"install-fetch" => Verb::InstallFetch,
			"uninstall-system" => Verb::UninstallSystem,
			"uninstall-data" => Verb::UninstallData,
			"snap-measure" => Verb::SnapMeasure,
			"snap-take" => Verb::SnapTake,
			"snap-restore" => Verb::SnapRestore,
			"snap-commit" => Verb::SnapCommit,
			"instance-list" => Verb::InstanceList,
			_ => return None,
		})
	}
}

static BROKER: OnceLock<Mutex<UnixStream>> = OnceLock::new();

/// Whether this process has a root side to ask.
pub fn has_root_side() -> bool {
	BROKER.get().is_some()
}

/// An argument root accepts: a version or a file name. Never empty, never a path, never
/// something that reads as an option or a hidden file.
pub fn safe_arg(arg: &str) -> bool {
	!arg.is_empty()
		&& arg.len() <= 200
		&& !arg.starts_with(['.', '-'])
		&& arg
			.chars()
			.all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-' | '+'))
}

/// The verb and arguments of one request line, when root does that.
fn parse_request(line: &str) -> Option<(Verb, Vec<String>)> {
	let mut words = line.split(' ');
	let verb = Verb::parse(words.next()?)?;
	let args: Vec<String> = words.map(str::to_string).collect();
	if args.len() != verb.arity() || !args.iter().all(|a| safe_arg(a)) {
		return None;
	}
	Some((verb, args))
}

/// Ask the root side to do one thing. Ok(message) when it did; Err with what it said when not.
pub fn ask(verb: Verb) -> Result<String> {
	ask_with(verb, &[])
}

/// As `ask`, for a verb that takes arguments.
pub fn ask_with(verb: Verb, args: &[&str]) -> Result<String> {
	if args.len() != verb.arity() {
		return Err(anyhow!("{} takes {} arguments", verb.as_str(), verb.arity()));
	}
	if let Some(bad) = args.iter().find(|a| !safe_arg(a)) {
		return Err(anyhow!("{bad:?} cannot be sent to the root side of this command"));
	}
	let lock = BROKER.get().ok_or_else(|| anyhow!("no root side"))?;
	let mut stream = lock.lock().unwrap_or_else(|p| p.into_inner());
	let mut line = verb.as_str().to_string();
	for arg in args {
		line.push(' ');
		line.push_str(arg);
	}
	writeln!(stream, "{line}").context("the root side of this command is gone")?;
	let mut line = String::new();
	BufReader::new(&*stream)
		.read_line(&mut line)
		.context("the root side of this command is gone")?;
	let line = line.trim_end();
	match line.split_once(' ') {
		Some(("ok", rest)) => Ok(rest.to_string()),
		_ if line == "ok" => Ok(String::new()),
		Some(("err", rest)) => Err(anyhow!("{rest}")),
		_ => Err(anyhow!("the root side answered: {line}")),
	}
}

/// Serve requests until the other side closes. `act` performs a verb and returns its message.
pub fn serve(stream: UnixStream, mut act: impl FnMut(Verb, &[String]) -> Result<String>) {
	let mut writer = match stream.try_clone() {
		Ok(w) => w,
		Err(_) => return,
	};
	for line in BufReader::new(stream).lines() {
		let Ok(line) = line else { break };
		let reply = match parse_request(line.trim()) {
			None => "err that is not something root does for this command".to_string(),
			Some((verb, args)) => match act(verb, &args) {
				Ok(message) => format!("ok {}", one_line(&message)),
				// The whole chain: "which step" alone does not say what went wrong.
				Err(err) => format!("err {}", one_line(&format!("{err:#}"))),
			},
		};
		if writeln!(writer, "{reply}").is_err() {
			break;
		}
	}
}

fn one_line(text: &str) -> String {
	text.lines()
		.map(str::trim)
		.filter(|l| !l.is_empty())
		.collect::<Vec<_>>()
		.join(" | ")
}

/// What root does for each verb, for the install at `here`.
pub fn perform(verb: Verb, args: &[String], here: &Path, launcher: &Path) -> Result<String> {
	match verb {
		Verb::SnapMeasure | Verb::SnapTake | Verb::SnapRestore | Verb::SnapCommit => {
			crate::snap::for_root_side(verb, args, here)
		}
		Verb::InstanceList => {
			let tree = crate::tree::Tree::open(here)?;
			let account = crate::snap::local_owner(&tree)?;
			let out = proc::run(
				"apptainer",
				&["instance", "list", "-u", &account],
				Duration::from_secs(30),
			)?;
			if out.success() {
				Ok(out.stdout_text())
			} else {
				Err(anyhow!("{}", out.tail(2)))
			}
		}
		Verb::StopUnit => unit("stop", timings::get(Timing::StopLimit)),
		Verb::StartUnit => unit("start", timings::get(Timing::HealthLimit)),
		Verb::Launchers => {
			write_launchers(here, launcher)?;
			Ok(String::new())
		}
		Verb::UserProcessors => {
			let script = here.join("nextpyp");
			let out = proc::run(
				&script.to_string_lossy(),
				&["upgrade-users"],
				Duration::from_secs(300),
			)?;
			if out.success() {
				Ok(String::new())
			} else {
				Err(anyhow!("{}", out.tail(2)))
			}
		}
		Verb::InhibitOn => {
			let dir = crate::paths::SysPaths::load()?.get("run-dir");
			fsx::ensure_dir(&dir)?;
			fsx::write_atomic(
				&dir.join("inhibit"),
				format!("{}\n", here.display()).as_bytes(),
				0o644,
			)?;
			Ok(String::new())
		}
		Verb::InhibitOff => {
			let dir = crate::paths::SysPaths::load()?.get("run-dir");
			let _ = std::fs::remove_file(dir.join("inhibit"));
			Ok(String::new())
		}
		Verb::InstallEarly
		| Verb::InstallDirs
		| Verb::InstallConfig
		| Verb::InstallLate
		| Verb::InstallStart
		| Verb::InstallFetch
		| Verb::UninstallSystem
		| Verb::UninstallData => Err(anyhow!("{} is not part of this command", verb.as_str())),
	}
}

fn unit(action: &str, limit: Duration) -> Result<String> {
	let out = proc::run("systemctl", &[action, svc::UNIT], limit)?;
	if out.success() {
		Ok(String::new())
	} else {
		let text = format!("{}\n{}", out.stdout_text(), out.stderr_text());
		Err(anyhow!("{}", one_line(&text)))
	}
}

/// The launcher in the system bin directory and the host-processor link beside it: written
/// once, pointing at the install, so no later upgrade needs to touch them.
pub fn write_launchers(here: &Path, launcher: &Path) -> Result<()> {
	let text = launcher_text(here);
	if std::fs::read_to_string(launcher)
		.map(|t| t != text)
		.unwrap_or(true)
	{
		fsx::write_atomic(launcher, text.as_bytes(), 0o755)?;
	}
	let hp = launcher.with_file_name("nextpyp-host-processor");
	let target = here.join("host-processor");
	if hp.exists() && std::fs::read_link(&hp).map(|t| t != target).unwrap_or(true) {
		fsx::symlink_atomic(&target, &hp)?;
	}
	Ok(())
}

pub fn launcher_text(here: &Path) -> String {
	format!(
		"#!/bin/sh\n# nextPYP launcher: the install is {0}.\nexec '{0}/nextpyp' \"$@\"\n",
		here.display()
	)
}

/// Whether the system launchers already are what `write_launchers` would write.
pub fn launchers_current(here: &Path, launcher: &Path) -> bool {
	let hp = launcher.with_file_name("nextpyp-host-processor");
	let text_ok = std::fs::read_to_string(launcher)
		.map(|t| t == launcher_text(here))
		.unwrap_or(false);
	let hp_ok = !hp.exists()
		|| std::fs::read_link(&hp)
			.map(|t| t == here.join("host-processor"))
			.unwrap_or(false);
	text_ok && hp_ok
}

struct Account {
	uid: u32,
	gid: u32,
	home: PathBuf,
}

fn lookup(name: &str) -> Option<Account> {
	let p = crate::accounts::passwd(name)?;
	Some(Account {
		uid: p.uid,
		gid: p.gid,
		home: p.home,
	})
}

fn drop_to(name: &str, account: &Account, here: &Path) -> Result<()> {
	if hooks::real_euid() != 0 {
		// The test machine: this process only acts as root. Becoming another account is a
		// change of persona, which the fake system tools read.
		if hooks::persona().is_none() {
			return Err(anyhow!(
				"could not switch to the account {name}: this process is not root"
			));
		}
		std::env::set_var("NPT_PERSONA", name);
	} else {
		let cname = std::ffi::CString::new(name).map_err(|_| anyhow!("bad account name"))?;
		// SAFETY: plain libc calls with valid arguments; the order (groups, gid, uid) is the
		// one that cannot leave extra privileges behind.
		let dropped = unsafe {
			libc::initgroups(cname.as_ptr(), account.gid) == 0
				&& libc::setgid(account.gid) == 0
				&& libc::setuid(account.uid) == 0
		};
		if !dropped || hooks::real_euid() == 0 {
			return Err(anyhow!(
				"could not switch to the account {name}: {}",
				std::io::Error::last_os_error()
			));
		}
	}
	std::env::set_var("HOME", &account.home);
	std::env::set_var("USER", name);
	std::env::set_var("LOGNAME", name);
	if std::env::current_dir().is_err() || std::fs::read_dir(".").is_err() {
		let _ = std::env::set_current_dir(here);
	}
	Ok(())
}

/// Run `work` as `name` in a child process and return its exit code. The child reports its
/// own failure; the caller only sees the code. When this process already is `name` (or is not
/// root at all), the work runs here.
pub fn run_as(name: &str, here: &Path, work: impl FnOnce() -> Result<u8>) -> Result<u8> {
	if hooks::euid() != 0 || name.is_empty() || name == "root" {
		return work();
	}
	let account = lookup(name).ok_or_else(|| anyhow!("{name} is not an account on this machine"))?;
	// SAFETY: fork in a single-threaded process; the child only runs `work` and exits.
	let pid = unsafe { libc::fork() };
	if pid < 0 {
		return Err(anyhow!("could not fork: {}", std::io::Error::last_os_error()));
	}
	if pid == 0 {
		let code = match drop_to(name, &account, here).and_then(|()| work()) {
			Ok(code) => code,
			Err(err) => crate::report(&err),
		};
		std::process::exit(code as i32);
	}
	let mut status = 0;
	// SAFETY: waitpid on our own child with a valid status pointer.
	unsafe {
		libc::waitpid(pid, &mut status, 0);
	}
	Ok(if libc::WIFEXITED(status) {
		libc::WEXITSTATUS(status) as u8
	} else {
		(128 + libc::WTERMSIG(status)) as u8
	})
}

/// As `run_as`, for work whose answer the caller needs: Ok(message) when it did the work, Err
/// with what went wrong when not. The child does not report the failure itself.
pub fn run_as_answer(name: &str, here: &Path, work: impl FnOnce() -> Result<String>) -> Result<String> {
	if hooks::euid() != 0 || name.is_empty() || name == "root" {
		return work();
	}
	let account = lookup(name).ok_or_else(|| anyhow!("{name} is not an account on this machine"))?;
	let (mut parent_end, mut child_end) = UnixStream::pair().context("could not create a socket")?;
	// SAFETY: fork in a single-threaded process; the child only runs `work` and exits.
	let pid = unsafe { libc::fork() };
	if pid < 0 {
		return Err(anyhow!("could not fork: {}", std::io::Error::last_os_error()));
	}
	if pid == 0 {
		drop(parent_end);
		let reply = match drop_to(name, &account, here).and_then(|()| work()) {
			Ok(message) => format!("ok {}", one_line(&message)),
			Err(err) => format!("err {}", one_line(&format!("{err:#}"))),
		};
		let code = if writeln!(child_end, "{reply}").is_ok() {
			0
		} else {
			1
		};
		std::process::exit(code);
	}
	drop(child_end);
	let mut line = String::new();
	let _ = BufReader::new(&mut parent_end).read_line(&mut line);
	let mut status = 0;
	// SAFETY: waitpid on our own child with a valid status pointer.
	unsafe {
		libc::waitpid(pid, &mut status, 0);
	}
	let line = line.trim_end();
	match line.split_once(' ') {
		Some(("ok", rest)) => Ok(rest.to_string()),
		_ if line == "ok" => Ok(String::new()),
		Some(("err", rest)) => Err(anyhow!("{rest}")),
		_ => Err(anyhow!(
			"the work as {name} ended with no answer (status {status})"
		)),
	}
}

/// Do `work` as the account that owns `dir`. Root that changes a file in somebody else's
/// folder leaves it root's (and on a root-squashed export cannot change it at all), so root
/// does it as that folder's owner. Anyone else does it as themselves.
pub fn as_owner_of(dir: &Path, here: &Path, work: impl FnOnce() -> Result<String>) -> Result<String> {
	if hooks::euid() != 0 {
		return work();
	}
	match crate::tree::owner_name(dir) {
		Some(owner) if owner != "root" => run_as_answer(&owner, here, work),
		_ => work(),
	}
}

/// Root becomes `name` for the rest of this command (the website runs as its service account,
/// never as root). Nothing is left behind as root.
pub fn become_account(name: &str, here: &Path) -> Result<()> {
	if hooks::euid() != 0 {
		return Ok(());
	}
	let account = lookup(name).ok_or_else(|| anyhow!("{name} is not an account on this machine"))?;
	drop_to(name, &account, here)
}

/// When root runs a command on an install somebody else owns: split. The caller continues as
/// the owner (this function returns in the child); the parent stays root, serves the fixed
/// verbs, and exits with the child's status. For any other caller this does nothing.
pub fn split_if_root(here: &Path, owner: &str, launcher: &Path) -> Result<()> {
	split_if_root_with(here, owner, launcher, |_| None)
}

/// As `split_if_root`, for a command with root work of its own: `extra` answers the verbs it
/// knows on the root side, with whatever the command had planned before the split.
pub fn split_if_root_with(
	here: &Path,
	owner: &str,
	launcher: &Path,
	mut extra: impl FnMut(Verb) -> Option<Result<String>>,
) -> Result<()> {
	if hooks::euid() != 0 || owner.is_empty() || owner == "root" {
		return Ok(());
	}
	let account = lookup(owner)
		.ok_or_else(|| anyhow!("the install owner {owner} is not an account on this machine"))?;
	let (root_end, owner_end) = UnixStream::pair().context("could not create the root helper's socket")?;
	// SAFETY: fork in a process that has not started a thread yet; each side continues with
	// its own copy of the single-threaded state.
	let pid = unsafe { libc::fork() };
	if pid < 0 {
		return Err(anyhow!("could not fork: {}", std::io::Error::last_os_error()));
	}
	if pid > 0 {
		// The root side. It must outlive Ctrl-C and a dropped session: the child decides
		// what an interrupt means, and it may be in the middle of a switch.
		drop(owner_end);
		// SAFETY: setting dispositions to SIG_IGN is always sound.
		unsafe {
			libc::signal(libc::SIGINT, libc::SIG_IGN);
			libc::signal(libc::SIGTERM, libc::SIG_IGN);
			libc::signal(libc::SIGHUP, libc::SIG_IGN);
		}
		let here = here.to_path_buf();
		let launcher = launcher.to_path_buf();
		serve(root_end, |verb, args| match extra(verb) {
			Some(answer) => answer,
			None => perform(verb, args, &here, &launcher),
		});
		let mut status = 0;
		// SAFETY: waitpid on our own child with a valid status pointer.
		unsafe {
			libc::waitpid(pid, &mut status, 0);
		}
		let code = if libc::WIFEXITED(status) {
			libc::WEXITSTATUS(status)
		} else {
			128 + libc::WTERMSIG(status)
		};
		std::process::exit(code);
	}
	// The owner side.
	drop(root_end);
	drop_to(owner, &account, here)?;
	let _ = BROKER.set(Mutex::new(owner_end));
	Ok(())
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn the_root_side_does_only_its_verbs() {
		let (a, b) = UnixStream::pair().unwrap();
		let server = std::thread::spawn(move || {
			let mut seen = Vec::new();
			serve(a, |verb, args| {
				seen.push((verb, args.to_vec()));
				match verb {
					Verb::StopUnit => Ok(String::new()),
					Verb::StartUnit => Err(anyhow!("Job for nextPYP.service failed\nSee the journal")),
					_ => Ok("done".to_string()),
				}
			});
			seen
		});
		let mut client = b.try_clone().unwrap();
		let mut reader = BufReader::new(b);
		let mut ask = |text: &str| {
			writeln!(client, "{text}").unwrap();
			let mut line = String::new();
			reader.read_line(&mut line).unwrap();
			line.trim_end().to_string()
		};
		assert_eq!(ask("stop-unit"), "ok");
		assert_eq!(
			ask("start-unit"),
			"err Job for nextPYP.service failed | See the journal"
		);
		assert_eq!(ask("launchers"), "ok done");
		assert!(ask("rm -rf /").starts_with("err that is not something root does"));
		assert!(ask("stop-unit other.service").starts_with("err that is not something root does"));
		// The snapshot verbs take a version or a file name, and nothing else.
		assert_eq!(ask("snap-take 2.0.0"), "ok done");
		assert_eq!(ask("snap-restore db.previous-2.0.0 test-3fb83a7943be"), "ok done");
		for bad in [
			"snap-take",
			"snap-take 2.0.0 extra",
			"snap-take ../../etc",
			"snap-take /etc",
			"snap-take .hidden",
			"snap-take -rf",
			"snap-take a b",
			"snap-restore db",
			"snap-commit now",
		] {
			assert!(
				ask(bad).starts_with("err that is not something root does"),
				"root accepted {bad:?}"
			);
		}
		drop(client);
		drop(reader);
		let s = |v: &[&str]| v.iter().map(|a| a.to_string()).collect::<Vec<_>>();
		assert_eq!(
			server.join().unwrap(),
			vec![
				(Verb::StopUnit, vec![]),
				(Verb::StartUnit, vec![]),
				(Verb::Launchers, vec![]),
				(Verb::SnapTake, s(&["2.0.0"])),
				(Verb::SnapRestore, s(&["db.previous-2.0.0", "test-3fb83a7943be"])),
			]
		);
	}

	#[test]
	fn verbs_round_trip() {
		for v in [
			Verb::StopUnit,
			Verb::StartUnit,
			Verb::Launchers,
			Verb::UserProcessors,
			Verb::SnapMeasure,
			Verb::SnapTake,
			Verb::SnapRestore,
			Verb::SnapCommit,
			Verb::InstanceList,
		] {
			assert_eq!(Verb::parse(v.as_str()), Some(v));
		}
	}

	#[test]
	fn launchers_are_written_once_and_recognised() {
		let dir = std::env::temp_dir().join(format!("nextpyp-actor-{}", std::process::id()));
		let _ = std::fs::remove_dir_all(&dir);
		std::fs::create_dir_all(dir.join("bin")).unwrap();
		std::fs::create_dir_all(dir.join("install")).unwrap();
		let launcher = dir.join("bin/nextpyp");
		std::fs::write(&launcher, "#!/bin/bash\n# an old copy of the script\n").unwrap();
		std::fs::write(dir.join("bin/nextpyp-host-processor"), "old binary").unwrap();
		assert!(!launchers_current(&dir.join("install"), &launcher));
		write_launchers(&dir.join("install"), &launcher).unwrap();
		assert!(launchers_current(&dir.join("install"), &launcher));
		assert!(std::fs::read_to_string(&launcher)
			.unwrap()
			.contains("/install/nextpyp' \"$@\""));
		assert_eq!(
			std::fs::read_link(dir.join("bin/nextpyp-host-processor")).unwrap(),
			dir.join("install/host-processor")
		);
	}
}
