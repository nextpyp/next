//! Everyday operations on an install: the maintenance flag, a manual database copy, and
//! removing what an upgrade left behind once nothing uses it.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::Result;

use crate::check;
use crate::container;
use crate::failure::{exit, Failure};
use crate::jobs;
use crate::layout;
use crate::proc;
use crate::site;
use crate::svc::{self, Service};
use crate::tree::{self, Tree};
use crate::ui;
use crate::upgrade::InstallLock;
use crate::who;

/// The install owner, root, or a member of the admin group. `also_service` lets the website's
/// own account in (it asks for a prune when the last job on an old container ends).
fn require_admin(tree: &Tree, also_service: bool) -> Result<()> {
	let owner = tree.owner();
	if owner.is_empty() || who::is_root() {
		return Ok(());
	}
	let me = tree::current_user();
	if me == owner {
		return Ok(());
	}
	let group = tree.installed.get("adminGroup");
	if !group.is_empty() {
		if let Ok(out) = proc::run("id", &["-Gn"], Duration::from_secs(10)) {
			if out.stdout_text().split_whitespace().any(|g| g == group) {
				return Ok(());
			}
		}
	}
	if also_service && site::service_account(tree).as_deref() == Some(me.as_str()) {
		return Ok(());
	}
	Err(Failure::new(
		exit::REFUSED,
		format!("This install is owned by {owner}."),
		format!("It is being run as {me}."),
		format!("Run it as {owner}, or with sudo."),
	)
	.into())
}

// ---- maintenance ------------------------------------------------------------------------------

pub enum Maintenance {
	On(String),
	Off,
	Status,
}

pub fn maintenance(here: &Path, action: Maintenance) -> Result<u8> {
	let tree = Tree::open(here)?;
	match action {
		Maintenance::Status => {
			match fs::read_to_string(tree.here.join("maintenance")) {
				Ok(text) => {
					ui::say("Maintenance is on. New jobs are refused.");
					for line in text.lines() {
						ui::say(&format!("  {line}"));
					}
					ui::say("Clear it with: nextpyp maintenance off");
				}
				Err(_) => ui::say("Maintenance is off."),
			}
			Ok(exit::OK)
		}
		Maintenance::On(why) => {
			require_admin(&tree, false)?;
			// The flags are the install owner's files: root writes them as that account.
			who::as_owner(&tree, || svc::maintenance_on(&tree, &why).map(|()| String::new()))?;
			ui::say("Maintenance is on. New jobs will be refused.");
			ui::say("Clear it with: nextpyp maintenance off");
			Ok(exit::OK)
		}
		Maintenance::Off => {
			require_admin(&tree, false)?;
			who::as_owner(&tree, || svc::maintenance_off(&tree).map(|()| String::new())).map_err(|err| {
				Failure::new(
					exit::FAILED,
					"Maintenance is still on.",
					format!("{err:#}"),
					format!("Run it as {}, or with sudo.", tree.owner_or_dir_owner()),
				)
			})?;
			ui::say("Maintenance is off.");
			Ok(exit::OK)
		}
	}
}

// ---- backup-db --------------------------------------------------------------------------------

pub fn backup_db(here: &Path, dest: Option<PathBuf>) -> Result<u8> {
	let tree = Tree::open(here)?;
	require_admin(&tree, false)?;
	let db = tree.local.look().join("db");
	if !db.is_dir() {
		return Err(Failure::new(
			exit::PREFLIGHT,
			"No database directory.",
			format!("Expected {}.", db.display()),
			"Check localDir in the configuration.",
		)
		.into());
	}
	let stamp = svc::utc_now().replace([':', '-'], "");
	let dest = dest.unwrap_or_else(|| tree.local.look().join(format!("db.manual-{stamp}")));
	if dest.exists() {
		return Err(Failure::new(
			exit::REFUSED,
			format!("{} already exists.", dest.display()),
			"A database copy is never written over something else.",
			"Name a directory that does not exist yet.",
		)
		.into());
	}
	if Service::detect(&tree).is_running() {
		ui::warn("The website is running. MongoDB rewrites its files in place, so a copy taken now may not be restorable. Stop the website first for a copy you can rely on.");
	}
	ui::say(&format!("Copying the database to {}", dest.display()));
	// The copy is made as the website's account, which owns the database.
	who::as_service_here(&tree, |side| {
		let db = side.local.join("db");
		let (s, d) = (
			db.to_string_lossy().into_owned(),
			dest.to_string_lossy().into_owned(),
		);
		let partial = format!("{d}.partial");
		let out = proc::run(
			"cp",
			&["-a", "--reflink=auto", &s, &partial],
			Duration::from_secs(24 * 3600),
		)?;
		if !out.success() {
			let _ = fs::remove_dir_all(&partial);
			return Err(Failure::new(
				exit::PREFLIGHT,
				"The database copy failed.",
				format!(
					"cp said: {}",
					out.stderr_text().lines().next().unwrap_or("nothing")
				),
				"Name a destination the website's account may write in, or free space there.",
			)
			.into());
		}
		fs::rename(&partial, &dest)?;
		Ok(String::new())
	})?;
	ui::ok(&format!("Database copy: {}", dest.display()));
	Ok(exit::OK)
}

// ---- prune ------------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Prune {
	/// Say what could be removed.
	Report,
	/// Remove it now, even if a job might still use the old container.
	Force,
	/// Remove it only when no job is running.
	WhenIdle,
}

/// What an upgrade left behind: the previous version's compute container, and releases that
/// are neither in use nor the one a rollback would return to.
pub fn prune(here: &Path, mode: Prune) -> Result<u8> {
	let tree = Tree::open(here)?;
	require_admin(&tree, mode == Prune::WhenIdle)?;
	if mode == Prune::WhenIdle && !who::is_root() && !check::writable(&tree.here) {
		// The website asks for this as its own account. Where that is not the install owner
		// it may not touch the owner's files: say who does it instead of failing on the lock.
		let owner = tree.owner_or_dir_owner();
		ui::say(&format!(
			"{} cannot remove files of the install, which belongs to {owner}.",
			tree::current_user()
		));
		let timer = crate::paths::SysPaths::load()
			.map(|p| p.get("unit-dir").join("nextPYP-prune.timer").is_file())
			.unwrap_or(false);
		if timer {
			ui::say(&format!("The hourly nextPYP-prune timer removes it as {owner}."));
		} else {
			ui::warn(&format!(
				"Nothing removes the previous container on its own here (this install has no nextPYP-prune timer). Run as {owner}: nextpyp prune --when-idle"
			));
		}
		return Ok(exit::OK);
	}
	let _lock = InstallLock::take(&tree.here)?;
	let mut delete = mode == Prune::Force;
	if mode == Prune::WhenIdle {
		match jobs::look(&tree).count() {
			None => {
				ui::warn("Jobs cannot be seen, so this install is treated as not idle. Nothing was deleted.");
				ui::say("Run nextpyp prune --force to delete the previous container anyway (a job that has it open on NFS can then fail).");
				return Ok(exit::OK);
			}
			Some(0) => {
				ui::say("No active jobs. Removing what the last upgrade left behind.");
				delete = true;
			}
			Some(n) => {
				ui::say(&format!("{n} jobs are still active. Nothing was deleted."));
				return Ok(exit::OK);
			}
		}
	}
	remove_leftovers(&tree, delete, mode == Prune::Force);
	Ok(exit::OK)
}

/// After an upgrade with PYP_KEEP_PREVIOUS=false: the previous container goes at once, but
/// only when no job could still be using it.
pub fn drop_previous_if_unkept(tree: &Tree) {
	if std::env::var("PYP_KEEP_PREVIOUS")
		.map(|v| v != "false")
		.unwrap_or(true)
	{
		return;
	}
	match jobs::look(tree).count() {
		Some(0) => remove_leftovers(tree, true, false),
		other => {
			ui::warn(&format!(
				"PYP_KEEP_PREVIOUS=false, but jobs could not be confirmed idle ({}).",
				other
					.map(|n| n.to_string())
					.unwrap_or_else(|| "unknown".to_string())
			));
			ui::say("The previous version was left in place. Run nextpyp prune --when-idle when no jobs are running.");
		}
	}
}

fn remove_leftovers(tree: &Tree, delete: bool, forced: bool) {
	// Read again: an upgrade that just finished wrote a new record.
	let installed = Tree::open(&tree.here)
		.map(|t| t.installed)
		.unwrap_or_else(|_| tree.installed.clone());
	let live_target = fs::read_link(tree.containers.join(container::FILE))
		.map(|t| t.to_string_lossy().into_owned())
		.unwrap_or_default();
	let mut names: Vec<String> = fs::read_dir(&tree.containers)
		.map(|d| {
			d.flatten()
				.map(|e| e.file_name().to_string_lossy().into_owned())
				.collect()
		})
		.unwrap_or_default();
	names.sort();
	// Every container but the one in use: earlier builds, the previous release's, test images.
	// Jobs pin the container they started with, so they go only when no job is running.
	for name in names {
		if !(name.starts_with("pyp-") && name.ends_with(".sif")) {
			continue;
		}
		if name == live_target {
			continue;
		}
		let path = tree.containers.join(&name);
		if container::same_file(&path, &tree.containers.join(container::FILE)) {
			// Another name of the container in use, from before names carried a hash. It
			// costs no space; it goes when no job can still be holding it by that name.
			if delete && fs::remove_file(&path).is_ok() {
				let _ = fs::remove_file(format!("{}.sha256", path.display()));
				ui::say(&format!("removed {name}, an older name of the container in use"));
			}
			continue;
		}
		if !delete {
			ui::say(&format!("old container kept: {name}"));
			continue;
		}
		if forced {
			ui::warn(&format!(
				"deleting {name} while a job might still have it open. On NFS that job can fail with ESTALE."
			));
		}
		match fs::remove_file(&path) {
			Ok(()) => {
				let _ = fs::remove_file(format!("{}.sha256", path.display()));
				ui::say(&format!("deleted {name}"));
			}
			Err(err) => {
				ui::warn(&format!("Could not delete {name}: {err}."));
				ui::say("Run nextpyp prune --when-idle as the install owner.");
			}
		}
	}
	// A download that stopped half way leaves its file in .staging. One that is running holds
	// the fetch lock.
	let staging = tree.containers.join(".staging");
	if staging.is_dir() {
		let store = container::Store::new(&tree.containers, installed.get("version"));
		if container::holder(&store).is_some_and(|h| !h.is_gone()) {
			ui::say("left in place: .staging (a container download is running)");
		} else if !delete {
			ui::say("unfinished download kept: .staging");
		} else {
			match remove_release(&staging) {
				Ok(()) => ui::say("deleted .staging, an unfinished download"),
				Err(err) => ui::warn(&format!("Could not delete .staging: {err}.")),
			}
		}
	}
	if !delete {
		ui::say("Delete them with: nextpyp prune --when-idle, or nextpyp prune --force");
	}
	// Releases: the one in use and the one a rollback returns to stay.
	let current = layout::current(&tree.here).unwrap_or_default();
	let previous = installed.get("previousRelease").to_string();
	for release in layout::list_releases(&tree.here) {
		if release == current || release == previous {
			continue;
		}
		let dir = layout::release_dir(&tree.here, &release);
		if !delete {
			ui::say(&format!("older release kept: {release}"));
			continue;
		}
		match remove_release(&dir) {
			Ok(()) => ui::say(&format!("deleted release {release}")),
			Err(err) => ui::warn(&format!("Could not delete release {release}: {err}.")),
		}
	}
	// pyp's code of the releases that are gone.
	if delete && !current.is_empty() {
		crate::code::prune(&tree.here, &tree.containers, &current);
	}
}

/// A sealed release is read-only; make its directories writable, then remove it.
fn remove_release(dir: &Path) -> std::io::Result<()> {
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
	open_up(dir);
	fs::remove_dir_all(dir)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn a_sealed_release_can_be_removed() {
		let dir = std::env::temp_dir().join(format!("nextpyp-admin-{}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(dir.join("lib")).unwrap();
		fs::write(dir.join("lib/x"), "x").unwrap();
		crate::fsx::set_mode(&dir.join("lib/x"), 0o444).unwrap();
		crate::fsx::set_mode(&dir.join("lib"), 0o555).unwrap();
		remove_release(&dir).unwrap();
		assert!(!dir.exists());
	}
}
