//! The database snapshot of an upgrade.
//!
//! It is `local/db.previous-<old version>`, the name the documentation gives. The copy is
//! written under a hidden name and renamed when complete, so a directory with that name is
//! always a whole copy. Every reason not to take it is found while the website still runs
//! (`plan`); once planned, a copy that fails stops the upgrade. `PYP_BACKUP_DB=false` is the
//! way to upgrade without one.
//!
//! local/ is the service side of the install (who.rs): every step in it is a `ServiceOp`, done
//! as the account that owns it, by `run_op`. What runs before and after decides and talks.

use std::fs;
use std::io::IsTerminal;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{anyhow, Result};

use crate::failure::{exit, Failure};
use crate::fsx;
use crate::proc;
use crate::tree::Tree;
use crate::ui;
use crate::who::{self, ServiceOp, ServiceSide};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Plan {
	/// No database, or the operator declined one with PYP_BACKUP_DB=false / an explicit limit.
	None,
	/// A snapshot from an upgrade that did not finish is there: it holds the database from
	/// before that upgrade and is kept.
	Keep(PathBuf),
	/// Copy the database (its size in KiB, for the progress line).
	Take(u64),
}

/// What is found in the local directory before the snapshot is planned.
#[derive(Debug, Clone, PartialEq, Eq)]
enum Found {
	NoDatabase,
	Pending,
	/// The size of the database in KiB (None when it could not be measured), and whether the
	/// owner of the local directory can write in it.
	Database {
		kib: Option<u64>,
		writable: bool,
	},
}

impl Found {
	fn encode(&self) -> String {
		match self {
			Found::NoDatabase => "none".to_string(),
			Found::Pending => "pending".to_string(),
			Found::Database { kib, writable } => format!(
				"db {} {}",
				kib.map(|k| k.to_string()).unwrap_or_else(|| "-".to_string()),
				if *writable { "writable" } else { "unwritable" }
			),
		}
	}

	fn decode(text: &str) -> Option<Found> {
		let words: Vec<&str> = text.split_whitespace().collect();
		Some(match words.as_slice() {
			["none"] => Found::NoDatabase,
			["pending"] => Found::Pending,
			["db", kib, w] => Found::Database {
				kib: if *kib == "-" {
					None
				} else {
					Some(kib.parse().ok()?)
				},
				writable: match *w {
					"writable" => true,
					"unwritable" => false,
					_ => return None,
				},
			},
			_ => return None,
		})
	}
}

pub fn dest(tree: &Tree, old_version: &str) -> PathBuf {
	dest_in(tree.local.look(), old_version)
}

fn dest_in(local: &Path, old_version: &str) -> PathBuf {
	local.join(format!("db.previous-{}", version_word(old_version)))
}

/// An install with no version record is imported as release `legacy-<sha12>` (layout.rs), and
/// rollback looks for the snapshot by that release's version: `legacy`.
pub fn version_word(old_version: &str) -> &str {
	if old_version.is_empty() {
		"legacy"
	} else {
		old_version
	}
}

fn state_file(snapshot: &Path) -> PathBuf {
	let name = snapshot
		.file_name()
		.map(|n| n.to_string_lossy().into_owned())
		.unwrap_or_default();
	fsx::parent(snapshot).join(".snapshot-state").join(name)
}

pub fn is_pending(snapshot: &Path) -> bool {
	snapshot.is_dir()
		&& fs::read_to_string(state_file(snapshot))
			.map(|t| t.lines().any(|l| l == "state=pending"))
			.unwrap_or(false)
}

/// The upgrade finished: its snapshot is an ordinary old backup from now on.
pub fn commit(tree: &Tree) {
	if let Err(err) = who::as_service(tree, ServiceOp::SnapCommit) {
		ui::warn(&format!("could not mark the database snapshot as done: {err:#}"));
	}
}

/// The unfinished copy of an interrupted snapshot is debris; a finished snapshot is a backup.
pub fn drop_partial(tree: &Tree, from_version: &str) {
	let op = ServiceOp::SnapDropPartial {
		from_version: version_word(from_version).to_string(),
	};
	if let Err(err) = who::as_service(tree, op) {
		ui::warn(&format!(
			"could not remove the unfinished database snapshot: {err:#}"
		));
	}
}

fn refuse(what: String, why: &str) -> anyhow::Error {
	Failure::new(
		exit::PREFLIGHT,
		what,
		why,
		"Free space or run nextpyp backup-db, then re-run the same command. To upgrade with no snapshot, set PYP_BACKUP_DB=false.",
	)
	.into()
}

/// Free space of the filesystem holding `path`, in KiB.
fn free_kib(path: &Path) -> Option<u64> {
	let c = std::ffi::CString::new(path.to_string_lossy().as_bytes()).ok()?;
	let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
	// SAFETY: c is a valid C string and st is ours.
	if unsafe { libc::statvfs(c.as_ptr(), &mut st) } != 0 {
		return None;
	}
	Some((st.f_bavail as u64).saturating_mul(st.f_frsize as u64) / 1024)
}

/// Size of a directory tree in KiB. None when du could not read all of it: a partial size
/// would pass the space check wrongly.
fn du_kib(dir: &Path) -> Option<u64> {
	let out = proc::run("du", &["-sk", &dir.to_string_lossy()], Duration::from_secs(600)).ok()?;
	if !out.success() {
		return None;
	}
	out.stdout_text().split_whitespace().next()?.parse().ok()
}

fn find(tree: &Tree, old_version: &str) -> Result<Found> {
	let op = ServiceOp::SnapMeasure {
		from_version: version_word(old_version).to_string(),
	};
	let answer = who::as_service(tree, op)?;
	Found::decode(&answer).ok_or_else(|| anyhow!("the look at the database answered {answer:?}"))
}

/// Decide about the snapshot while the website is still running.
pub fn plan(tree: &Tree, old_version: &str, assume_yes: bool) -> Result<Plan> {
	let src = tree.local.look().join("db");
	if std::env::var("PYP_BACKUP_DB")
		.map(|v| v != "true")
		.unwrap_or(false)
	{
		if src.is_dir() {
			ui::warn("database snapshot skipped (PYP_BACKUP_DB=false)");
		}
		return Ok(Plan::None);
	}
	let (kib, writable) = match find(tree, old_version)? {
		Found::NoDatabase => return Ok(Plan::None),
		Found::Pending => return Ok(Plan::Keep(dest(tree, old_version))),
		Found::Database { kib, writable } => (kib, writable),
	};
	let local = tree.local.look();
	let kib = kib.ok_or_else(|| {
		refuse(
			format!("Could not measure the database in {}.", src.display()),
			"Without its size, the space for a snapshot cannot be checked.",
		)
	})?;
	if !writable {
		return Err(refuse(
			format!(
				"Could not write in {}, so the database cannot be snapshotted.",
				local.display()
			),
			"A disk quota is a likely cause: df can still show free space when a quota is full.",
		));
	}
	if let Some(free) = free_kib(local) {
		if free < kib {
			return Err(refuse(
				format!(
					"Not enough free space in {} to snapshot the database ({}).",
					local.display(),
					ui::human_bytes(kib * 1024)
				),
				"Without a snapshot the database cannot be put back if the new version fails after changing it.",
			));
		}
	}
	let explicit = std::env::var("PYP_BACKUP_DB_MAX_GB")
		.ok()
		.filter(|v| !v.is_empty());
	let max_gb: u64 = explicit.as_deref().and_then(|v| v.parse().ok()).unwrap_or(50);
	if kib > max_gb * 1024 * 1024 {
		ui::warn(&format!(
			"Database is {}, over PYP_BACKUP_DB_MAX_GB={max_gb}.",
			ui::human_bytes(kib * 1024)
		));
		if explicit.is_some() {
			ui::warn("Snapshot skipped. Run beforehand: nextpyp backup-db");
			return Ok(Plan::None);
		}
		let answer = if !assume_yes && std::io::stdin().is_terminal() {
			eprint!("Snapshot anyway? The website is still running. [y/N] ");
			let mut line = String::new();
			let _ = std::io::stdin().read_line(&mut line);
			matches!(line.trim(), "y" | "Y")
		} else {
			false
		};
		if !answer {
			return Err(Failure::new(
				exit::REFUSED,
				format!(
					"The upgrade was stopped: the database is {}, over the default snapshot limit of {max_gb} GiB.",
					ui::human_bytes(kib * 1024)
				),
				"A database that large is not copied without being told to. Nothing was changed.",
				"Set PYP_BACKUP_DB_MAX_GB above that size to snapshot it, or PYP_BACKUP_DB=false to upgrade with no snapshot.",
			)
			.into());
		}
	}
	Ok(Plan::Take(kib))
}

/// Take the planned snapshot. The website must be stopped. Returns the snapshot directory.
pub fn take(tree: &Tree, old_version: &str, plan: &Plan) -> Result<Option<PathBuf>> {
	let kib = match plan {
		Plan::None => return Ok(None),
		Plan::Keep(path) => {
			ui::say(&format!(
				"Keeping the database snapshot from the upgrade that did not finish: {}",
				path.display()
			));
			return Ok(Some(path.clone()));
		}
		Plan::Take(kib) => *kib,
	};
	ui::say(&format!(
		"Snapshotting the database ({})",
		ui::human_bytes(kib * 1024)
	));
	let op = ServiceOp::SnapTake {
		from_version: version_word(old_version).to_string(),
	};
	who::as_service(tree, op)
		.map_err(|err| refuse("The database snapshot failed.".to_string(), &format!("{err:#}")))?;
	Ok(Some(dest(tree, old_version)))
}

/// Put a snapshot back as the database. The database written by the newer version is moved
/// aside as `db.failed-<version>-<time>`, never deleted. The website must be stopped. The
/// snapshot must be a folder of local/: the work there is named by the folder's name.
pub fn restore(tree: &Tree, snapshot: &Path, failed_version: &str) -> Result<PathBuf> {
	let local = tree.local.look();
	let real = |p: &Path| fs::canonicalize(p).unwrap_or_else(|_| p.to_path_buf());
	let name = snapshot
		.file_name()
		.map(|n| n.to_string_lossy().into_owned())
		.filter(|_| real(fsx::parent(snapshot)) == real(local))
		.ok_or_else(|| {
			anyhow!(
				"{} is not in {}: move it there first (as the account that owns {}), then run the same command again",
				snapshot.display(),
				local.display(),
				local.display()
			)
		})?;
	let op = ServiceOp::SnapRestore {
		name,
		failed_version: version_word(failed_version).to_string(),
	};
	let aside = who::as_service(tree, op)
		.map_err(|err| anyhow!("could not restore {}: {err:#}", snapshot.display()))?;
	Ok(PathBuf::from(aside))
}

// ---- the work itself, as the account that owns local/ ----------------------------------------

/// Run one `ServiceOp` of this module. The caller (who.rs) is already that account.
pub fn run_op(op: &ServiceOp, side: &ServiceSide) -> Result<String> {
	match op {
		ServiceOp::SnapMeasure { from_version } => Ok(find_in(side, from_version).encode()),
		ServiceOp::SnapTake { from_version } => {
			take_in(side, from_version).map(|p| p.to_string_lossy().into_owned())
		}
		ServiceOp::SnapRestore { name, failed_version } => {
			if name == "db" || name.starts_with("db.failed-") || name.starts_with('.') || name.contains('/') {
				return Err(anyhow!("{name} is not a database snapshot"));
			}
			let snapshot = side.local.join(name);
			if !snapshot.is_dir() {
				return Err(anyhow!("{} is not a directory", snapshot.display()));
			}
			restore_in(side, &snapshot, failed_version).map(|p| p.to_string_lossy().into_owned())
		}
		ServiceOp::SnapCommit => {
			commit_in(side);
			Ok(String::new())
		}
		ServiceOp::SnapDropPartial { from_version } => {
			let partial = side.local.join(format!(".db.previous-{from_version}.partial"));
			if partial.exists() {
				fs::remove_dir_all(&partial)
					.map_err(|e| anyhow!("could not remove {}: {e}", partial.display()))?;
			}
			Ok(String::new())
		}
		_ => Err(anyhow!("that is not snapshot work")),
	}
}

fn find_in(side: &ServiceSide, old_version: &str) -> Found {
	let src = side.local.join("db");
	if !src.is_dir() {
		return Found::NoDatabase;
	}
	if is_pending(&dest_in(&side.local, old_version)) {
		return Found::Pending;
	}
	let kib = du_kib(&src);
	let probe = side.local.join(format!(".np-write-probe.{}", std::process::id()));
	let writable = fs::write(&probe, b"").is_ok();
	let _ = fs::remove_file(&probe);
	Found::Database { kib, writable }
}

fn take_in(side: &ServiceSide, old_version: &str) -> Result<PathBuf> {
	let snapshot = dest_in(&side.local, old_version);
	let src = side.local.join("db");
	let name = snapshot
		.file_name()
		.map(|n| n.to_string_lossy().into_owned())
		.unwrap_or_default();
	let partial = side.local.join(format!(".{name}.partial"));
	let replaced = side.local.join(format!(".{name}.replaced"));
	remove_tree(&partial);
	remove_tree(&replaced);
	let out = proc::run(
		"cp",
		&[
			"-a",
			"--reflink=auto",
			&src.to_string_lossy(),
			&partial.to_string_lossy(),
		],
		Duration::from_secs(24 * 3600),
	)?;
	if !out.success() {
		remove_tree(&partial);
		return Err(refuse(
			"The database snapshot failed.".to_string(),
			&format!(
				"cp said: {}",
				out.stderr_text().lines().next().unwrap_or("nothing")
			),
		));
	}
	// The copy is complete. Only now does it take the place of an older snapshot of that name.
	if snapshot.exists() {
		ui::say(&format!(
			"Replacing the older database snapshot {}",
			snapshot.display()
		));
		fs::rename(&snapshot, &replaced)?;
	}
	fsx::rename_durable(&partial, &snapshot)?;
	remove_tree(&replaced);
	let state = state_file(&snapshot);
	fsx::ensure_dir(fsx::parent(&state))?;
	fsx::write_atomic(
		&state,
		format!(
			"state=pending\ntaken={}\nfrom={old_version}\n",
			crate::svc::utc_now()
		)
		.as_bytes(),
		0o644,
	)?;
	Ok(snapshot)
}

fn restore_in(side: &ServiceSide, snapshot: &Path, failed_version: &str) -> Result<PathBuf> {
	let db = side.local.join("db");
	let stamp = crate::svc::utc_now().replace([':', '-'], "");
	let aside = side.local.join(format!("db.failed-{failed_version}-{stamp}"));
	if db.exists() {
		fs::rename(&db, &aside).map_err(|e| anyhow!("could not move {} aside: {e}", db.display()))?;
	}
	if let Err(err) = fs::rename(snapshot, &db) {
		// Put the database back where it was rather than leave none.
		let _ = fs::rename(&aside, &db);
		return Err(anyhow!("could not restore {}: {err}", snapshot.display()));
	}
	let _ = fs::remove_file(state_file(snapshot));
	let _ = fsx::sync_dir(&side.local);
	Ok(aside)
}

fn commit_in(side: &ServiceSide) {
	let dir = side.local.join(".snapshot-state");
	if let Ok(entries) = fs::read_dir(&dir) {
		for entry in entries.flatten() {
			if let Ok(text) = fs::read_to_string(entry.path()) {
				if text.lines().any(|l| l == "state=pending") {
					let _ = fsx::write_atomic(
						&entry.path(),
						text.replace("state=pending", "state=done").as_bytes(),
						0o644,
					);
				}
			}
		}
	}
}

fn remove_tree(path: &Path) {
	if path.exists() {
		let _ = fs::remove_dir_all(path);
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	fn tree_at(name: &str) -> Tree {
		let here = std::env::temp_dir().join(format!("nextpyp-snap-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&here);
		fs::create_dir_all(here.join("local/db")).unwrap();
		fs::write(here.join("local/db/rows"), "rows").unwrap();
		Tree::open(&here).unwrap()
	}

	#[test]
	fn a_snapshot_is_whole_and_replaces_a_finished_one() {
		let tree = tree_at("take");
		let plan1 = plan(&tree, "1.0", true).unwrap();
		assert!(matches!(plan1, Plan::Take(_)));
		let snap = take(&tree, "1.0", &plan1).unwrap().unwrap();
		assert_eq!(fs::read_to_string(snap.join("rows")).unwrap(), "rows");
		assert!(is_pending(&snap));
		// The same upgrade tried again: the pending snapshot is kept.
		fs::write(tree.local.look().join("db/rows"), "migrated").unwrap();
		let plan2 = plan(&tree, "1.0", true).unwrap();
		assert_eq!(plan2, Plan::Keep(snap.clone()));
		assert_eq!(
			fs::read_to_string(take(&tree, "1.0", &plan2).unwrap().unwrap().join("rows")).unwrap(),
			"rows"
		);
		// Once committed, the next upgrade takes a fresh copy.
		commit(&tree);
		let plan3 = plan(&tree, "1.0", true).unwrap();
		assert!(matches!(plan3, Plan::Take(_)));
		let snap3 = take(&tree, "1.0", &plan3).unwrap().unwrap();
		assert_eq!(fs::read_to_string(snap3.join("rows")).unwrap(), "migrated");
		assert!(!tree.local.look().join(".db.previous-1.0.partial").exists());
	}

	#[test]
	fn restore_moves_the_newer_database_aside() {
		let tree = tree_at("restore");
		let p = plan(&tree, "1.0", true).unwrap();
		let snap = take(&tree, "1.0", &p).unwrap().unwrap();
		fs::write(tree.local.look().join("db/rows"), "migrated").unwrap();
		let aside = restore(&tree, &snap, "2.0").unwrap();
		assert_eq!(
			fs::read_to_string(tree.local.look().join("db/rows")).unwrap(),
			"rows"
		);
		assert_eq!(fs::read_to_string(aside.join("rows")).unwrap(), "migrated");
		assert!(!snap.exists());
	}
}
