//! The transaction record: the complete description of an upgrade or rollback in flight.
//!
//! `H/.np/txn/active` is written (temporary file, fsync, rename) before each phase begins, so
//! after a crash the record is never behind the files: it names the phase that was being
//! attempted. `decide` turns a record plus what is observed on disk into the recovery to
//! perform. It is a pure function, tested over every combination; the same routine serves a
//! failure in a live run and `nextpyp recover` after a crash.

use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::fsx;
use crate::layout;
use crate::lock;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub enum Phase {
	/// Everything is fetched and checked; nothing of the site has been touched.
	Prepared,
	/// The website is being stopped.
	Stopping,
	/// The database is being copied.
	Snapshotting,
	/// `current` and what hangs off it are being switched. The new version has not run.
	Switching,
	/// The new version is being started, and may have changed the database.
	Starting,
	/// The new version answered. Only cleanup is left.
	Committed,
}

impl Phase {
	pub fn as_str(self) -> &'static str {
		match self {
			Phase::Prepared => "PREPARED",
			Phase::Stopping => "STOPPING",
			Phase::Snapshotting => "SNAPSHOTTING",
			Phase::Switching => "SWITCHING",
			Phase::Starting => "STARTING",
			Phase::Committed => "COMMITTED",
		}
	}

	pub fn parse(s: &str) -> Option<Phase> {
		Some(match s {
			"PREPARED" => Phase::Prepared,
			"STOPPING" => Phase::Stopping,
			"SNAPSHOTTING" => Phase::Snapshotting,
			"SWITCHING" => Phase::Switching,
			"STARTING" => Phase::Starting,
			"COMMITTED" => Phase::Committed,
			_ => return None,
		})
	}
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Record {
	pub id: String,
	pub kind: String,
	/// The release whose program wrote this record, and must finish or undo it.
	pub engine: String,
	pub owner: lock::Holder,
	pub from: String,
	pub to: String,
	pub from_version: String,
	pub to_version: String,
	/// What pyp.sif pointed at before, and what it points at after.
	pub ctr_from: String,
	pub ctr_to: String,
	pub phase: Phase,
	pub backend: String,
	pub service_was_running: bool,
	pub maint_by_txn: bool,
	pub snapshot: String,
}

pub fn dir(here: &Path) -> PathBuf {
	layout::state_dir(here).join("txn")
}

pub fn active_path(here: &Path) -> PathBuf {
	dir(here).join("active")
}

impl Record {
	pub fn render(&self) -> String {
		format!(
			"format=1\nid={}\nkind={}\nengine={}\nowner_pid={}\nowner_host={}\nowner_boot={}\nowner_start={}\nfrom={}\nto={}\nfrom_version={}\nto_version={}\nctr_from={}\nctr_to={}\nphase={}\nbackend={}\nservice_was_running={}\nmaint_by_txn={}\nsnapshot={}\n",
			self.id,
			self.kind,
			self.engine,
			self.owner.pid,
			self.owner.host,
			self.owner.boot,
			self.owner.start,
			self.from,
			self.to,
			self.from_version,
			self.to_version,
			self.ctr_from,
			self.ctr_to,
			self.phase.as_str(),
			self.backend,
			self.service_was_running,
			self.maint_by_txn,
			self.snapshot,
		)
	}

	pub fn parse(text: &str) -> Option<Record> {
		let get = |key: &str| -> Option<String> {
			text.lines()
				.find_map(|l| l.strip_prefix(&format!("{key}=")).map(str::to_string))
		};
		if get("format")? != "1" {
			return None;
		}
		Some(Record {
			id: get("id")?,
			kind: get("kind")?,
			engine: get("engine").unwrap_or_default(),
			owner: lock::Holder {
				pid: get("owner_pid")?.parse().ok()?,
				host: get("owner_host").unwrap_or_default(),
				boot: get("owner_boot").unwrap_or_default(),
				start: get("owner_start").unwrap_or_default(),
			},
			from: get("from")?,
			to: get("to")?,
			from_version: get("from_version").unwrap_or_default(),
			to_version: get("to_version").unwrap_or_default(),
			ctr_from: get("ctr_from").unwrap_or_default(),
			ctr_to: get("ctr_to").unwrap_or_default(),
			phase: Phase::parse(&get("phase")?)?,
			backend: get("backend").unwrap_or_default(),
			service_was_running: get("service_was_running").as_deref() == Some("true"),
			maint_by_txn: get("maint_by_txn").as_deref() == Some("true"),
			snapshot: get("snapshot").unwrap_or_default(),
		})
	}

	/// Make this record durable as the active transaction.
	pub fn write(&self, here: &Path) -> Result<()> {
		fsx::ensure_dir(&dir(here))?;
		fsx::write_atomic(&active_path(here), self.render().as_bytes(), 0o644)
	}

	/// Record the phase about to be attempted, before attempting it.
	pub fn enter(&mut self, here: &Path, phase: Phase) -> Result<()> {
		self.phase = phase;
		self.write(here)
	}

	/// The transaction is over: keep its record in the history and clear the active one.
	pub fn close(&self, here: &Path, outcome: &str) -> Result<()> {
		let history = dir(here).join("history");
		fsx::ensure_dir(&history)?;
		let text = format!(
			"{}outcome={outcome}\nclosed={}\n",
			self.render(),
			crate::svc::utc_now()
		);
		fsx::write_atomic(&history.join(&self.id), text.as_bytes(), 0o644)?;
		fs::remove_file(active_path(here))
			.with_context(|| format!("could not clear {}", active_path(here).display()))?;
		// However the transaction ended, the unit is free again.
		if let Some(backend) = crate::svc::Backend::parse(&self.backend) {
			crate::svc::inhibit(backend, false);
		}
		let _ = fsx::sync_dir(&dir(here));
		Ok(())
	}
}

/// The active transaction of an install, if one is recorded.
pub fn read_active(here: &Path) -> Result<Option<Record>> {
	let path = active_path(here);
	let text = match fs::read_to_string(&path) {
		Ok(t) => t,
		Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(None),
		Err(e) => return Err(e).with_context(|| format!("could not read {}", path.display())),
	};
	match Record::parse(&text) {
		Some(r) => Ok(Some(r)),
		None => Err(Failure::new(
			exit::REFUSED,
			format!("The transaction record {} cannot be read.", path.display()),
			"It was written by a newer nextPYP, or it is damaged.",
			"Do not start the website. Run nextpyp recover with the newest release's program, or ask for help with this file at hand.",
		)
		.into()),
	}
}

pub fn new_id() -> String {
	let stamp = crate::svc::utc_now().replace([':', '-'], "");
	format!("{stamp}-{}", std::process::id())
}

// ---- recovery ---------------------------------------------------------------------------------

/// What is true on disk and in the process table when recovery looks.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Observed {
	/// The process that wrote the record is still alive (or cannot be ruled out).
	pub owner_alive: bool,
	/// What `current` points at now.
	pub current: Option<String>,
	/// The website answers.
	pub site_healthy: bool,
	/// Something of the website runs.
	pub site_running: bool,
	/// The snapshot named in the record is there and complete.
	pub snapshot_valid: bool,
}

/// What recovery does. Every step is an idempotent "ensure".
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Decision {
	/// Another process is still working on it.
	Busy,
	/// Nothing of the site changed: put the maintenance flag and the service back as they were.
	RestoreService,
	/// As RestoreService, and this transaction's snapshot is removed.
	RestoreServiceDropSnapshot,
	/// The switch may be half done and the new version never ran: converge to `from`, then
	/// restore the service. The database is untouched.
	BackToFrom,
	/// The new version runs and answers: finish the upgrade.
	RollForward,
	/// The new version started and is not healthy; a snapshot exists: stop, restore the
	/// database, converge to `from`, start.
	BackWithDatabase,
	/// The new version started, is not healthy, and there is no snapshot: only a person can
	/// choose between the migrated database and losing work.
	NeedsOperator(String),
	/// Only cleanup was left.
	FinishCleanup,
}

pub fn decide(record: &Record, seen: &Observed) -> Decision {
	if seen.owner_alive {
		return Decision::Busy;
	}
	let current_is_known = match &seen.current {
		Some(c) => *c == record.from || *c == record.to,
		// A tree that had no `current` yet (first conversion) is "from".
		None => record.from.is_empty() || record.phase <= Phase::Switching,
	};
	if !current_is_known {
		return Decision::NeedsOperator(format!(
			"current points at {}, which is neither {} nor {}",
			seen.current.clone().unwrap_or_else(|| "nothing".to_string()),
			record.from,
			record.to
		));
	}
	match record.phase {
		Phase::Prepared | Phase::Stopping => Decision::RestoreService,
		Phase::Snapshotting => Decision::RestoreServiceDropSnapshot,
		Phase::Switching => Decision::BackToFrom,
		Phase::Starting => {
			let on_to = seen.current.as_deref() == Some(record.to.as_str());
			if on_to && seen.site_healthy {
				Decision::RollForward
			} else if record.snapshot.is_empty() {
				// No snapshot was planned (PYP_BACKUP_DB=false or no database): going back
				// keeps the database as the new version left it.
				Decision::NeedsOperator(
					"the new version did not come up, and this upgrade took no database snapshot".to_string(),
				)
			} else if seen.snapshot_valid {
				Decision::BackWithDatabase
			} else {
				Decision::NeedsOperator(format!(
					"the new version did not come up, and the snapshot {} is missing",
					record.snapshot
				))
			}
		}
		Phase::Committed => Decision::FinishCleanup,
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	fn record(phase: Phase, snapshot: &str) -> Record {
		Record {
			id: "20261125T000000Z-1".into(),
			kind: "upgrade".into(),
			engine: "2.0-bbbbbbbbbbbb".into(),
			owner: lock::Holder {
				pid: 1,
				host: "h".into(),
				boot: "b".into(),
				start: "1".into(),
			},
			from: "1.0-aaaaaaaaaaaa".into(),
			to: "2.0-bbbbbbbbbbbb".into(),
			from_version: "1.0".into(),
			to_version: "2.0".into(),
			ctr_from: "pyp-1.0.sif".into(),
			ctr_to: "pyp-2.0.sif".into(),
			phase,
			backend: "systemd".into(),
			service_was_running: true,
			maint_by_txn: true,
			snapshot: snapshot.into(),
		}
	}

	fn seen(current: &str, healthy: bool, snapshot_valid: bool) -> Observed {
		Observed {
			owner_alive: false,
			current: Some(current.to_string()),
			site_healthy: healthy,
			site_running: healthy,
			snapshot_valid,
		}
	}

	#[test]
	fn the_record_round_trips() {
		let r = record(Phase::Switching, "/x/local/db.previous-1.0");
		assert_eq!(Record::parse(&r.render()).unwrap(), r);
		assert!(Record::parse("format=2\nid=x\n").is_none());
		assert!(Record::parse("garbage").is_none());
	}

	#[test]
	fn a_live_owner_is_never_recovered_under() {
		for phase in [
			Phase::Prepared,
			Phase::Stopping,
			Phase::Snapshotting,
			Phase::Switching,
			Phase::Starting,
			Phase::Committed,
		] {
			let mut o = seen("1.0-aaaaaaaaaaaa", false, true);
			o.owner_alive = true;
			assert_eq!(decide(&record(phase, "/s"), &o), Decision::Busy);
		}
	}

	#[test]
	fn every_phase_has_its_recovery() {
		let from = "1.0-aaaaaaaaaaaa";
		let to = "2.0-bbbbbbbbbbbb";
		assert_eq!(
			decide(&record(Phase::Prepared, ""), &seen(from, true, false)),
			Decision::RestoreService
		);
		assert_eq!(
			decide(&record(Phase::Stopping, ""), &seen(from, false, false)),
			Decision::RestoreService
		);
		assert_eq!(
			decide(&record(Phase::Snapshotting, "/s"), &seen(from, false, false)),
			Decision::RestoreServiceDropSnapshot
		);
		// The switch: wherever current points, the new version never ran, so back to from.
		for current in [from, to] {
			assert_eq!(
				decide(&record(Phase::Switching, "/s"), &seen(current, false, true)),
				Decision::BackToFrom
			);
		}
		// Starting, healthy on the new release: finish.
		assert_eq!(
			decide(&record(Phase::Starting, "/s"), &seen(to, true, true)),
			Decision::RollForward
		);
		// Starting, not healthy, snapshot there: back, with the database.
		assert_eq!(
			decide(&record(Phase::Starting, "/s"), &seen(to, false, true)),
			Decision::BackWithDatabase
		);
		// Healthy but on the wrong release is not a success.
		assert_eq!(
			decide(&record(Phase::Starting, "/s"), &seen(from, true, true)),
			Decision::BackWithDatabase
		);
		// Starting, not healthy, snapshot gone or never taken: a person decides.
		assert!(matches!(
			decide(&record(Phase::Starting, "/s"), &seen(to, false, false)),
			Decision::NeedsOperator(_)
		));
		assert!(matches!(
			decide(&record(Phase::Starting, ""), &seen(to, false, false)),
			Decision::NeedsOperator(_)
		));
		assert_eq!(
			decide(&record(Phase::Committed, "/s"), &seen(to, true, true)),
			Decision::FinishCleanup
		);
	}

	#[test]
	fn a_current_that_is_neither_release_needs_a_person() {
		let d = decide(
			&record(Phase::Switching, "/s"),
			&seen("3.0-cccccccccccc", false, true),
		);
		assert!(matches!(d, Decision::NeedsOperator(_)), "{d:?}");
	}
}
