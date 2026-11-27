//! Who acts on which part of an install.
//!
//! An install has two sides, owned by two accounts that may differ:
//!
//! - the owner side: the install directory, releases, sharedExec and the compute containers,
//!   which belong to the install owner;
//! - the service side: local/ and shared/, which belong to the account the website runs as.
//!
//! Every change on a side is made as the account that owns it, and only through this module:
//! `as_owner` for the owner side, `as_service` (named work that can cross to the root side of
//! a split command) or `as_service_here` (a closure, where no split is involved) for the service
//! side. `Tree::local` and `Tree::shared` are `ServiceDir`s: their paths are for looking and
//! naming; the writable paths are handed out only here, in `ServiceSide`.
//!
//! How each case is routed:
//!
//! | this process                      | owner side             | service side                   |
//! |-----------------------------------|------------------------|--------------------------------|
//! | root, not split                   | as the owner (fork)    | as the service account (fork)  |
//! | the owner half of a split command | here                   | asked of the root side         |
//! | the account that owns that side   | here                   | here                           |
//! | anyone else                       | here (fails loudly)    | refused: "run it with sudo"    |
//!
//! The owner half of a split command never does service-side work itself, even where the two
//! accounts are the same: that keeps one path for every machine, and it is the path the tests
//! run.

use std::path::{Path, PathBuf};

use anyhow::{anyhow, Result};

use crate::actor::{self, Verb};
use crate::failure::{exit, Failure};
use crate::hooks;
use crate::tree::{self, Tree};

/// Whether this process is root (on the test machine: acts as root).
pub fn is_root() -> bool {
	hooks::euid() == 0
}

/// Whether this process is the owner half of a command that root split.
pub fn is_split() -> bool {
	!is_root() && actor::has_root_side()
}

/// A folder that belongs to the website's account. Its path is for looking at and naming
/// things; work that changes something in it goes through `as_service`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServiceDir(PathBuf);

impl ServiceDir {
	pub fn new(path: PathBuf) -> ServiceDir {
		ServiceDir(path)
	}

	/// For reading, stat and naming only.
	pub fn look(&self) -> &Path {
		&self.0
	}
}

/// The service side's folders, writable: given to work that runs as the service account.
pub struct ServiceSide {
	pub local: PathBuf,
}

impl ServiceSide {
	fn of(tree: &Tree) -> ServiceSide {
		ServiceSide {
			local: tree.local.look().to_path_buf(),
		}
	}
}

/// The account the website runs as: the owner of local/. When a nextPYP system unit is
/// installed, its User= must agree: where local/ is comes from config.toml, which the install
/// owner can write, and root acts there as this account.
pub fn service_account(tree: &Tree) -> Result<String> {
	let local = tree.local.look();
	let owner = tree::owner_name(local)
		.ok_or_else(|| anyhow!("{} has no owner that is an account here", local.display()))?;
	// The check bounds what root does; for anyone else the kernel already does.
	if !is_root() {
		return Ok(owner);
	}
	if let Ok(sys) = crate::paths::SysPaths::load() {
		if let Ok(text) =
			std::fs::read_to_string(sys.get("unit-dir").join(format!("{}.service", crate::svc::UNIT)))
		{
			if let Some(user) = text.lines().find_map(|l| l.trim().strip_prefix("User=")) {
				if user.trim() != owner {
					return Err(anyhow!(
						"{} belongs to {owner}, but the nextPYP unit runs as {}",
						local.display(),
						user.trim()
					));
				}
			}
		}
	}
	Ok(owner)
}

fn not_yours(tree: &Tree, account: &str) -> anyhow::Error {
	Failure::new(
		exit::REFUSED,
		format!("This needs to change files in {}.", tree.local.look().display()),
		format!(
			"They belong to {account}, and this command runs as {}.",
			tree::current_user()
		),
		"Run the same command with sudo.",
	)
	.into()
}

/// Refuse early, before anything is changed, when service-side work will not be possible.
pub fn can_act_as_service(tree: &Tree) -> Result<()> {
	if is_root() || is_split() {
		return Ok(());
	}
	let account = service_account(tree)?;
	if account == tree::current_user() {
		Ok(())
	} else {
		Err(not_yours(tree, &account))
	}
}

/// Owner-side work, as the install owner.
pub fn as_owner(tree: &Tree, work: impl FnOnce() -> Result<String>) -> Result<String> {
	if !is_root() {
		return work();
	}
	let owner = tree.owner_or_dir_owner();
	if owner.is_empty() || owner == "root" {
		work()
	} else {
		actor::run_as_answer(&owner, &tree.here, work)
	}
}

/// Service-side work, by name: it can be asked of the root side of a split command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ServiceOp {
	/// Look at the database before a snapshot is planned (snap.rs).
	SnapMeasure {
		from_version: String,
	},
	SnapTake {
		from_version: String,
	},
	/// Put back the snapshot named `name` (a folder of local/) as the database.
	SnapRestore {
		name: String,
		failed_version: String,
	},
	SnapCommit,
	/// Remove the unfinished copy of an interrupted snapshot.
	SnapDropPartial {
		from_version: String,
	},
	/// Stop the website's Apptainer instance, which only its account may (svc.rs: a website
	/// started outside its unit is not stopped by stopping the unit).
	StopInstance,
	/// Stop the website's processors that run outside its unit (svc.rs).
	StopProcessors,
}

impl ServiceOp {
	pub fn encode(&self) -> Vec<String> {
		match self {
			ServiceOp::SnapMeasure { from_version } => vec!["snap-measure".into(), from_version.clone()],
			ServiceOp::SnapTake { from_version } => vec!["snap-take".into(), from_version.clone()],
			ServiceOp::SnapRestore { name, failed_version } => {
				vec!["snap-restore".into(), name.clone(), failed_version.clone()]
			}
			ServiceOp::SnapCommit => vec!["snap-commit".into()],
			ServiceOp::SnapDropPartial { from_version } => {
				vec!["snap-drop-partial".into(), from_version.clone()]
			}
			ServiceOp::StopInstance => vec!["stop-instance".into()],
			ServiceOp::StopProcessors => vec!["stop-processors".into()],
		}
	}

	pub fn decode(args: &[String]) -> Option<ServiceOp> {
		let words: Vec<&str> = args.iter().map(String::as_str).collect();
		Some(match words.as_slice() {
			["snap-measure", v] => ServiceOp::SnapMeasure {
				from_version: v.to_string(),
			},
			["snap-take", v] => ServiceOp::SnapTake {
				from_version: v.to_string(),
			},
			["snap-restore", name, v] => ServiceOp::SnapRestore {
				name: name.to_string(),
				failed_version: v.to_string(),
			},
			["snap-commit"] => ServiceOp::SnapCommit,
			["snap-drop-partial", v] => ServiceOp::SnapDropPartial {
				from_version: v.to_string(),
			},
			["stop-instance"] => ServiceOp::StopInstance,
			["stop-processors"] => ServiceOp::StopProcessors,
			_ => return None,
		})
	}

	/// Do it, as the service account.
	fn run(&self, side: &ServiceSide) -> Result<String> {
		match self {
			ServiceOp::StopInstance => crate::svc::stop_instance_as_me(),
			ServiceOp::StopProcessors => crate::svc::stop_processors_as_me(&side.local.join("sock")),
			_ => crate::snap::run_op(self, side),
		}
	}
}

/// Service-side work that may run in a split command.
pub fn as_service(tree: &Tree, op: ServiceOp) -> Result<String> {
	if is_split() {
		let words = op.encode();
		let args: Vec<&str> = words.iter().map(String::as_str).collect();
		return actor::ask_with(Verb::AsService, &args);
	}
	let side = ServiceSide::of(tree);
	if is_root() {
		let account = service_account(tree)?;
		if account == "root" {
			return op.run(&side);
		}
		return actor::run_as_answer(&account, &tree.here, || op.run(&side));
	}
	can_act_as_service(tree)?;
	op.run(&side)
}

/// Service-side work as a closure, for commands that root does not split. In the owner half of a
/// split command it is refused: a closure cannot cross to the root side, and done here it would
/// run as the wrong account. Use `as_service` with a `ServiceOp` there.
pub fn as_service_here(tree: &Tree, work: impl FnOnce(&ServiceSide) -> Result<String>) -> Result<String> {
	if is_split() {
		return Err(anyhow!(
			"internal: service-side work by closure in a command root split; it needs a ServiceOp"
		));
	}
	let side = ServiceSide::of(tree);
	if is_root() {
		let account = service_account(tree)?;
		if account == "root" {
			return work(&side);
		}
		return actor::run_as_answer(&account, &tree.here, || work(&side));
	}
	can_act_as_service(tree)?;
	work(&side)
}

/// The root side of a split command: service-side work asked by the owner half. Done as the
/// service account and never as root, so the owner half cannot get root to act anywhere.
pub fn for_root_side(args: &[String], here: &Path) -> Result<String> {
	let op = ServiceOp::decode(args).ok_or_else(|| anyhow!("that is not service-side work"))?;
	let tree = Tree::open(here)?;
	let account = service_account(&tree)?;
	if account == "root" {
		return Err(anyhow!(
			"{} belongs to root; the root side works there only as the website's account",
			tree.local.look().display()
		));
	}
	let side = ServiceSide::of(&tree);
	actor::run_as_answer(&account, here, || op.run(&side))
}

#[cfg(test)]
mod tests {
	use super::*;

	/// The non-test part of every source file of this crate, by name.
	fn sources() -> Vec<(String, String)> {
		let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
		let mut out = Vec::new();
		for entry in std::fs::read_dir(&dir).unwrap().flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			if !name.ends_with(".rs") {
				continue;
			}
			let text = std::fs::read_to_string(entry.path()).unwrap();
			let code = text.split("#[cfg(test)]").next().unwrap_or("").to_string();
			out.push((name, code));
		}
		assert!(out.len() > 30, "the sources were not found in {}", dir.display());
		out
	}

	/// Who acts is decided here (and in actor.rs and hooks.rs), not by each function guessing
	/// from its uid. The few other places below must ask about the real uid, and say why.
	#[test]
	fn identity_is_decided_in_one_place() {
		let allowed: &[(&str, &str)] = &[
			// Test-machine detection: acting as root without being root.
			(
				"rootsteps.rs",
				"crate::hooks::real_euid() != 0 && crate::hooks::euid() == 0",
			),
			// The `__introspect` diagnostic prints it.
			("main.rs", "println!(\"euid={}\", hooks::euid());"),
		];
		let mut found = Vec::new();
		for (name, code) in sources() {
			if matches!(name.as_str(), "who.rs" | "actor.rs" | "hooks.rs") {
				continue;
			}
			for (i, line) in code.lines().enumerate() {
				let raw =
					line.contains("euid()") && !line.contains("real_euid()") || line.contains("geteuid");
				let raw = raw || line.contains("hooks::euid()");
				if raw && !allowed.iter().any(|(f, l)| *f == name && line.contains(l)) {
					found.push(format!("{name}:{}: {}", i + 1, line.trim()));
				}
			}
		}
		assert!(
			found.is_empty(),
			"decide with who::is_root()/is_split(), or as_owner/as_service:\n{}",
			found.join("\n")
		);
	}

	/// Switching accounts is who.rs's work. Elsewhere only where root checks something as
	/// another account and changes nothing in the install.
	#[test]
	fn accounts_are_switched_in_one_place() {
		let allowed = [
			// Proof runs of a user's helper as the website's account (root-only commands).
			"tools.rs", // Starting and stopping the website as its account without systemd.
			"svc.rs",
		];
		let mut found = Vec::new();
		for (name, code) in sources() {
			if matches!(name.as_str(), "who.rs" | "actor.rs") || allowed.contains(&name.as_str()) {
				continue;
			}
			for (i, line) in code.lines().enumerate() {
				if line.contains("\"runuser\"") || line.contains("setuid(") {
					found.push(format!("{name}:{}: {}", i + 1, line.trim()));
				}
			}
		}
		assert!(
			found.is_empty(),
			"do it through who::as_owner or who::as_service:\n{}",
			found.join("\n")
		);
	}

	/// A path from `ServiceDir::look` is for reading and naming. A change in local/ or shared/
	/// goes through who::as_service, with the paths of `ServiceSide`.
	#[test]
	fn nothing_is_changed_through_a_look() {
		let changes = [
			"fs::write",
			"fs::remove",
			"fs::rename",
			"fs::create_dir",
			"fs::copy",
			"fs::set_permissions",
			"write_atomic",
			"ensure_dir",
			"remove_file_gone",
			"rename_durable",
			"set_mode",
			"symlink_atomic",
			"OpenOptions",
		];
		let mut found = Vec::new();
		for (name, code) in sources() {
			// Statements, not lines: rustfmt splits a call over several.
			for (i, statement) in code.split(';').enumerate() {
				if statement.contains(".look()") && changes.iter().any(|c| statement.contains(c)) {
					found.push(format!("{name} (statement {i}): {}", statement.trim()));
				}
			}
		}
		assert!(
			found.is_empty(),
			"a change through ServiceDir::look:\n{}",
			found.join("\n\n")
		);
	}

	#[test]
	fn service_ops_round_trip_as_safe_words() {
		for op in [
			ServiceOp::SnapMeasure {
				from_version: "2.0.0".into(),
			},
			ServiceOp::SnapTake {
				from_version: "test-3fb83a7943be".into(),
			},
			ServiceOp::SnapRestore {
				name: "db.previous-2.0.0".into(),
				failed_version: "3.0.0".into(),
			},
			ServiceOp::SnapCommit,
			ServiceOp::SnapDropPartial {
				from_version: "legacy".into(),
			},
			ServiceOp::StopInstance,
			ServiceOp::StopProcessors,
		] {
			let words = op.encode();
			assert!(words.iter().all(|w| actor::safe_arg(w)), "{words:?}");
			assert_eq!(ServiceOp::decode(&words), Some(op));
		}
		assert_eq!(ServiceOp::decode(&["snap-take".into()]), None);
		assert_eq!(ServiceOp::decode(&["rm".into(), "x".into()]), None);
	}
}
