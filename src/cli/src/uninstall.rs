//! `nextpyp uninstall [--purge]`.
//!
//! Without --purge the program is removed and everything a site made is left: the database,
//! the shared data, config.toml, workflows and templates. A later ./install in the same
//! directory adopts them. With --purge those go too, after the person types "purge".
//!
//! Root removes only a fixed set of system paths (the path table plus the unit names this
//! program writes), and only those that belong to this install. Nothing root deletes is named
//! by a file a person could have edited. Accounts and groups are reported, never removed.

use std::fs;
use std::io::IsTerminal;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::Result;

use crate::actor::{self, Verb};
use crate::failure::{exit, Failure};
use crate::layout;
use crate::paths::SysPaths;
use crate::proc;
use crate::svc::{self, Service};
use crate::tree::{self, Tree};
use crate::ui;
use crate::upgrade::InstallLock;

pub struct Options {
	pub here: PathBuf,
	pub purge: bool,
}

const UNITS: &[&str] = &[
	"nextPYP.service",
	"nextPYP-fetch.service",
	"nextPYP-prune.service",
	"nextPYP-prune.timer",
	"nextPYP-rprox.service",
];

const QUICK: Duration = Duration::from_secs(60);

fn fail(code: u8, what: impl Into<String>, why: impl Into<String>, fix: impl Into<String>) -> anyhow::Error {
	Failure::new(code, what, why, fix).into()
}

/// Whether this install is the one the machine's system paths belong to.
fn is_system_install(here: &Path, sys: &SysPaths) -> bool {
	let link = sys.get("install-link");
	let by_link = fs::read_link(&link)
		.map(|t| t == here || fs::canonicalize(&t).ok() == fs::canonicalize(here).ok())
		.unwrap_or(false);
	let by_launcher = [sys.get("launcher"), sys.get("launcher-fallback")]
		.iter()
		.any(|l| actor::launchers_current(here, l) || launcher_names(l, here));
	let by_unit = fs::read_to_string(sys.get("unit-dir").join(UNITS[0]))
		.or_else(|_| fs::read_to_string(sys.get("legacy-unit-dir").join(UNITS[0])))
		.map(|t| t.contains(&format!("{}/", here.display())) || by_link)
		.unwrap_or(false);
	link == here || by_link || by_launcher || by_unit
}

fn launcher_names(launcher: &Path, here: &Path) -> bool {
	fs::read(launcher)
		.map(|bytes| {
			bytes.len() < 4096 && String::from_utf8_lossy(&bytes).contains(&here.display().to_string())
		})
		.unwrap_or(false)
}

/// What root removes for the install at `here`. Returns what was removed, for the report.
fn system_removal(here: &Path) -> Result<String> {
	let sys = SysPaths::load()?;
	if !is_system_install(here, &sys) {
		return Ok("no system integration belongs to this install".to_string());
	}
	let mut removed: Vec<String> = Vec::new();
	let systemctl = proc::available("systemctl");
	// Units first: stopped and disabled before their files go.
	let dirs = [
		sys.get("unit-dir"),
		sys.get("legacy-unit-dir"),
		sys.get("legacy-unit-dir-usr"),
	];
	for unit in UNITS {
		let present = dirs.iter().any(|d| d.join(unit).exists());
		if !present {
			continue;
		}
		if systemctl {
			let _ = proc::run("systemctl", &["disable", unit], QUICK);
			let stop = proc::run(
				"systemctl",
				&["stop", unit],
				crate::timings::get(crate::timings::Timing::StopLimit),
			);
			if let Ok(out) = stop {
				if !out.success() && *unit == UNITS[0] {
					return Err(anyhow::anyhow!("could not stop {unit}: {}", out.tail(1)));
				}
			}
		}
		for dir in &dirs {
			let path = dir.join(unit);
			if path.exists() && fs::remove_file(&path).is_ok() {
				removed.push(path.display().to_string());
			}
		}
	}
	if systemctl && !removed.is_empty() {
		let _ = proc::run("systemctl", &["daemon-reload"], QUICK);
	}
	let mut files = vec![
		sys.get("sudoers"),
		sys.get("user-switch-helper"),
		sys.get("logrotate"),
	];
	for launcher in [sys.get("launcher"), sys.get("launcher-fallback")] {
		// A launcher of another install on this machine is not ours to remove.
		if actor::launchers_current(here, &launcher) || launcher_names(&launcher, here) {
			files.push(launcher.with_file_name("nextpyp-host-processor"));
			files.push(launcher);
		}
	}
	for path in files {
		if fs::symlink_metadata(&path).is_ok() && fs::remove_file(&path).is_ok() {
			removed.push(path.display().to_string());
		}
	}
	let _ = fs::remove_dir(crate::fsx::parent(&sys.get("user-switch-helper")));
	let _ = fs::remove_file(sys.get("run-dir").join("inhibit"));
	let link = sys.get("install-link");
	if fs::symlink_metadata(&link)
		.map(|m| m.file_type().is_symlink())
		.unwrap_or(false)
		&& fs::remove_file(&link).is_ok()
	{
		removed.push(link.display().to_string());
	}
	Ok(removed.join(" "))
}

/// Delete a data folder: as this account, or as the account that owns it.
fn remove_data(path: &Path, here: &Path) -> Result<()> {
	if fs::symlink_metadata(path).is_err() {
		return Ok(());
	}
	let direct = if path.is_dir() {
		fs::remove_dir_all(path)
	} else {
		fs::remove_file(path)
	};
	if direct.is_ok() {
		return Ok(());
	}
	if crate::who::is_root() {
		if let Some(owner) = tree::owner_name(path).filter(|o| o != "root") {
			let target = path.to_path_buf();
			let code = actor::run_as(&owner, here, move || {
				if target.is_dir() {
					fs::remove_dir_all(&target)?;
				} else {
					fs::remove_file(&target)?;
				}
				Ok(exit::OK)
			})?;
			if code == exit::OK && fs::symlink_metadata(path).is_err() {
				return Ok(());
			}
		}
	}
	Err(anyhow::anyhow!(
		"could not delete {}: {}",
		path.display(),
		direct.err().map(|e| e.to_string()).unwrap_or_default()
	))
}

fn root_work(verb: Verb, here: &Path, data: &[PathBuf]) -> Option<Result<String>> {
	match verb {
		Verb::UninstallSystem => Some(system_removal(here)),
		Verb::UninstallData => Some((|| {
			for path in data {
				remove_data(path, here)?;
			}
			Ok(String::new())
		})()),
		_ => None,
	}
}

fn root_do(verb: Verb, here: &Path, data: &[PathBuf]) -> Result<String> {
	if actor::has_root_side() {
		actor::ask(verb)
	} else if crate::who::is_root() {
		root_work(verb, here, data).unwrap_or_else(|| Ok(String::new()))
	} else {
		Ok(String::new())
	}
}

fn resolve(here: &Path, name: &str, fallback: &Path) -> PathBuf {
	let link = here.join(name);
	fs::read_link(&link)
		.map(|t| if t.is_absolute() { t } else { here.join(t) })
		.unwrap_or_else(|_| {
			if link.is_dir() {
				link
			} else {
				fallback.to_path_buf()
			}
		})
}

/// Remove one name from the install directory, whatever it is. A sealed release is read-only,
/// so directories are opened up first.
fn remove_entry(path: &Path) {
	fn open_up(dir: &Path) {
		let _ = crate::fsx::set_mode(dir, 0o755);
		if let Ok(entries) = fs::read_dir(dir) {
			for entry in entries.flatten() {
				if entry.file_type().map(|t| t.is_dir()).unwrap_or(false) {
					open_up(&entry.path());
				}
			}
		}
	}
	let Ok(meta) = fs::symlink_metadata(path) else {
		return;
	};
	let done = if meta.is_dir() {
		open_up(path);
		fs::remove_dir_all(path)
	} else {
		fs::remove_file(path)
	};
	if let Err(err) = done {
		ui::warn(&format!("could not delete {}: {err}", path.display()));
	}
}

pub fn uninstall(opts: &Options) -> Result<u8> {
	let here = if opts.here.is_absolute() {
		opts.here.clone()
	} else {
		std::env::current_dir()?.join(&opts.here)
	};
	let tree = Tree::open(&here)?;
	let has_program = fs::symlink_metadata(here.join(layout::CURRENT)).is_ok()
		|| here.join("installed.toml").is_file()
		|| here.join("nextPYP.sif").exists();
	let has_data = here.join("local").exists() || here.join("config.toml").exists();
	if !has_program && !has_data {
		return Err(fail(
			exit::USAGE,
			format!("{} is not a nextPYP install.", here.display()),
			"It has no release, no version record and no data folders.",
			"Run the uninstall script of the install directory, or pass --here <directory>.",
		));
	}
	let local = resolve(&here, "local", tree.local.look());
	let shared = resolve(&here, "shared", tree.shared.look());
	let shared_exec = resolve(&here, "sharedExec", &tree.shared_exec);
	let config = shared_exec.join("config.toml");
	let service_account = tree::owner_name(&shared).unwrap_or_default();
	let root = crate::who::is_root();
	let owner = {
		let recorded = tree.owner().to_string();
		if recorded.is_empty() {
			tree::owner_name(&here).unwrap_or_default()
		} else {
			recorded
		}
	};
	let purge_data: Vec<PathBuf> = vec![local.clone(), shared.clone()];

	// ---- the question, before anything is touched ----------------------------------------------
	if opts.purge {
		ui::say("These will be deleted:");
		for path in [&local, &shared, &config] {
			ui::say(&format!("  {}", path.display()));
		}
		for name in ["workflows", "templates", "logs"] {
			if here.join(name).exists() {
				ui::say(&format!("  {}", here.join(name).display()));
			}
		}
		if !std::io::stdin().is_terminal() {
			return Err(fail(
				exit::REFUSED,
				"uninstall --purge needs a terminal.",
				"The folders above hold the database and every project; deleting them is confirmed by a person.",
				"Run it again from a terminal and type purge.",
			));
		}
		ui::say("Type purge to delete them:");
		let mut line = String::new();
		let _ = std::io::stdin().read_line(&mut line);
		if line.trim() != "purge" {
			return Err(fail(
				exit::REFUSED,
				"Uninstall was not started.",
				"The confirmation was not purge.",
				"Run it again when you are sure, or without --purge to keep the data.",
			));
		}
	}

	// ---- from here: root work on the root side, the tree as its owner -----------------------------
	{
		let (h, d) = (here.clone(), purge_data.clone());
		let launcher = SysPaths::load()?.get("launcher");
		actor::split_if_root_with(&here, &owner, &launcher, move |verb| root_work(verb, &h, &d))?;
	}
	let _lock = InstallLock::take(&here).ok();
	ui::say(&format!("Uninstalling nextPYP from {}", here.display()));

	// The service: the unit is stopped and removed by root; a user unit by its owner.
	let backend = Service::detect(&tree).backend;
	if root {
		let removed = root_do(Verb::UninstallSystem, &here, &purge_data).map_err(|err| {
			fail(
				exit::REFUSED,
				"The system integration could not be removed.",
				format!("{err:#}"),
				"Stop nextPYP (sudo systemctl stop nextPYP), then run uninstall again.",
			)
		})?;
		for path in removed.split_whitespace() {
			ui::say(&format!("removed {path}"));
		}
	} else if backend == svc::Backend::User {
		let _ = proc::run(
			"systemctl",
			&["--user", "disable", "--now", svc::USER_UNIT],
			crate::timings::get(crate::timings::Timing::StopLimit),
		);
		if let Some(home) = std::env::var_os("HOME") {
			let unit = PathBuf::from(home)
				.join(".config/systemd/user")
				.join(format!("{}.service", svc::USER_UNIT));
			if fs::read_to_string(&unit)
				.map(|t| t.contains(&format!("{}/nextpyp", here.display())))
				.unwrap_or(false)
				&& fs::remove_file(&unit).is_ok()
			{
				ui::say(&format!("removed {}", unit.display()));
				let _ = proc::run("systemctl", &["--user", "daemon-reload"], QUICK);
			}
		}
	} else if backend == svc::Backend::Systemd && is_system_install(&here, &SysPaths::load()?) {
		return Err(fail(
			exit::REFUSED,
			"This install is run by the system service nextPYP.",
			"Removing the unit, the nextpyp command and the sudo rule needs root.",
			format!("Run: sudo \"{}/uninstall\"", here.display()),
		));
	}

	// Nothing is deleted under a running website.
	let service = Service::with_backend(&tree, svc::Backend::Direct);
	if let Some(why) = service.running_because() {
		return Err(fail(
			exit::REFUSED,
			"nextPYP is still running, so its files cannot be removed.",
			why,
			format!(
				"Stop it with: \"{}/nextpyp\" stop. Then run uninstall again.",
				here.display()
			),
		));
	}

	// ---- data, when asked ---------------------------------------------------------------------
	if opts.purge {
		let mut left = Vec::new();
		for path in &purge_data {
			if remove_data(path, &here).is_err() && root_do(Verb::UninstallData, &here, &purge_data).is_err()
			{
				left.push(path.display().to_string());
			}
		}
		if fs::symlink_metadata(&local).is_ok() || fs::symlink_metadata(&shared).is_ok() {
			let _ = root_do(Verb::UninstallData, &here, &purge_data);
		}
		for path in [&local, &shared] {
			if fs::symlink_metadata(path).is_ok() && !left.contains(&path.display().to_string()) {
				left.push(path.display().to_string());
			}
		}
		if !left.is_empty() {
			return Err(fail(
				exit::FAILED,
				"Some data folders could not be deleted.",
				format!("Still present: {}", left.join(", ")),
				"The program was left in place. Check that nothing has files open there, then run uninstall --purge again.",
			));
		}
		remove_entry(&config);
		for name in ["workflows", "templates", "cli"] {
			remove_entry(&here.join(name));
		}
		ui::say("Deleted the data folders named above.");
	}

	// ---- the program ----------------------------------------------------------------------------
	remove_entry(&shared_exec.join("containers"));
	remove_entry(&shared_exec.join("installed.toml"));
	remove_entry(&shared_exec.join("maintenance"));
	let mut names: Vec<&str> = vec![
		layout::CURRENT,
		layout::RELEASES,
		"installed.toml",
		"install.env",
		"maintenance",
		"releases.toml",
		"nextpyp.logrotate",
		"dispatcher.log",
		// From before the releases layout.
		".staging",
		".previous",
		"previous",
		".swap-in-progress",
		".wizard.env",
		"pyp.sif",
		"install-rprox",
		"lib",
	];
	names.extend(layout::LINKED_FILES.iter().copied());
	names.extend(layout::LAUNCHED.iter().copied());
	for name in names {
		remove_entry(&here.join(name));
	}
	if let Ok(entries) = fs::read_dir(&here) {
		for entry in entries.flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			if name.starts_with("failed-") || name.starts_with(".nextpyp-running.") {
				remove_entry(&entry.path());
			}
		}
	}
	if opts.purge {
		for name in ["config.toml", "local", "shared", "sharedExec"] {
			let link = here.join(name);
			if fs::symlink_metadata(&link)
				.map(|m| m.file_type().is_symlink())
				.unwrap_or(false)
			{
				remove_entry(&link);
			}
		}
		let _ = fs::remove_dir(&shared_exec);
	}
	drop(_lock);
	remove_entry(&layout::state_dir(&here));
	remove_entry(&here.join(".install.lock"));
	remove_entry(&here.join(".install.lock.d"));
	if opts.purge {
		remove_entry(&here.join("logs"));
	}

	// ---- what is left -----------------------------------------------------------------------------
	if !opts.purge {
		ui::say("Left in place:");
		for path in [&local, &shared, &config] {
			if path.exists() {
				ui::say(&format!("  {}", path.display()));
			}
		}
		for name in ["workflows", "templates", "logs"] {
			if here.join(name).exists() {
				ui::say(&format!("  {}", here.join(name).display()));
			}
		}
		if let Ok(entries) = fs::read_dir(&local) {
			for entry in entries.flatten() {
				let name = entry.file_name().to_string_lossy().into_owned();
				if name.starts_with("db.previous-")
					|| name.starts_with("db.failed-")
					|| name.starts_with("db.manual-")
				{
					ui::say(&format!("  database backup: {}", entry.path().display()));
				}
			}
		}
		ui::say("A later ./install in this directory uses them again. To delete them as well, install again and run: uninstall --purge");
	}
	if root && !service_account.is_empty() && service_account != "root" && service_account != owner {
		ui::say(&format!(
			"The service account {service_account} and the group nextpyp-users were left in place. Remove them with userdel and groupdel if nothing else uses them."
		));
	}
	ui::ok("Finished uninstalling nextPYP.");
	Ok(exit::OK)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn a_sealed_tree_is_removed_and_a_missing_one_is_fine() {
		let dir = std::env::temp_dir().join(format!("nextpyp-uninstall-{}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(dir.join("releases/1.0-abc/lib")).unwrap();
		fs::write(dir.join("releases/1.0-abc/lib/x"), "x").unwrap();
		crate::fsx::set_mode(&dir.join("releases/1.0-abc/lib"), 0o555).unwrap();
		crate::fsx::set_mode(&dir.join("releases/1.0-abc"), 0o555).unwrap();
		remove_entry(&dir.join("releases"));
		assert!(!dir.join("releases").exists());
		remove_entry(&dir.join("never-there"));
		std::os::unix::fs::symlink("releases/gone", dir.join("current")).unwrap();
		remove_entry(&dir.join("current"));
		assert!(fs::symlink_metadata(dir.join("current")).is_err());
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn folders_are_found_through_their_links() {
		let dir = std::env::temp_dir().join(format!("nextpyp-uninstall-links-{}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(dir.join("elsewhere/local")).unwrap();
		fs::create_dir_all(dir.join("here/shared")).unwrap();
		std::os::unix::fs::symlink(dir.join("elsewhere/local"), dir.join("here/local")).unwrap();
		let here = dir.join("here");
		assert_eq!(
			resolve(&here, "local", Path::new("/x")),
			dir.join("elsewhere/local")
		);
		assert_eq!(resolve(&here, "shared", Path::new("/x")), here.join("shared"));
		assert_eq!(resolve(&here, "sharedExec", Path::new("/x")), PathBuf::from("/x"));
		fs::remove_dir_all(dir).unwrap();
	}
}
