//! The work that needs root, as a list of steps.
//!
//! One list serves three uses: the installer applies it, `--print-root-steps` prints it as
//! shell for a site whose IT department runs root work, and uninstall undoes what was
//! recorded. A step is one of a few fixed kinds, so root never runs an arbitrary command line
//! built from text, and what is printed is what is done.

use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{anyhow, Context as _, Result};

use crate::accounts;
use crate::fsx;
use crate::proc;
use crate::site::shell_quote;
use crate::ui;

/// When a step that runs a program is already done.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Unless {
	/// Always run it.
	Never,
	AccountExists(String),
	GroupExists(String),
	ProgramExists(String),
	/// `systemctl is-enabled <unit>` succeeds.
	UnitEnabled(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Action {
	Run {
		program: String,
		args: Vec<String>,
		unless: Unless,
		/// A failure is a warning, not the end of the install.
		optional: bool,
	},
	/// Write a file. With `check`, the new text is validated by that program (which gets the
	/// path of a staged copy as its last argument) before it replaces anything.
	Write {
		path: PathBuf,
		mode: u32,
		content: String,
		check: Option<Vec<String>>,
	},
	Link {
		target: PathBuf,
		link: PathBuf,
	},
	/// A directory with an owner. Empty owner or group: leave as created.
	Dir {
		path: PathBuf,
		owner: String,
		group: String,
		mode: Option<u32>,
	},
	Copy {
		from: PathBuf,
		to: PathBuf,
		mode: u32,
	},
	/// Group and mode bits of something that exists.
	Access {
		path: PathBuf,
		group: String,
		add_mode: u32,
	},
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Step {
	pub what: String,
	pub action: Action,
}

impl Step {
	pub fn new(what: impl Into<String>, action: Action) -> Step {
		Step {
			what: what.into(),
			action,
		}
	}

	pub fn run(what: impl Into<String>, program: &str, args: &[&str], unless: Unless) -> Step {
		Step::new(
			what,
			Action::Run {
				program: program.to_string(),
				args: args.iter().map(|a| a.to_string()).collect(),
				unless,
				optional: false,
			},
		)
	}

	pub fn optional(mut self) -> Step {
		if let Action::Run { optional, .. } = &mut self.action {
			*optional = true;
		}
		self
	}
}

const LIMIT: Duration = Duration::from_secs(1800);
const QUICK: Duration = Duration::from_secs(30);

fn unless_holds(unless: &Unless) -> bool {
	match unless {
		Unless::Never => false,
		Unless::AccountExists(name) => accounts::passwd(name).is_some(),
		Unless::GroupExists(name) => accounts::group(name).is_some(),
		Unless::ProgramExists(name) => proc::available(name),
		Unless::UnitEnabled(unit) => proc::run("systemctl", &["is-enabled", "--quiet", unit], QUICK)
			.map(|o| o.success())
			.unwrap_or(false),
	}
}

fn same_content(path: &Path, content: &[u8]) -> bool {
	fs::read(path).map(|have| have == content).unwrap_or(false)
}

fn mode_of(path: &Path) -> Option<u32> {
	fs::metadata(path).ok().map(|m| m.mode() & 0o7777)
}

/// On the test machine ownership is not modelled: the process only acts as root.
fn pretending() -> bool {
	crate::hooks::real_euid() != 0 && crate::hooks::euid() == 0
}

fn chown(path: &Path, owner: &str, group: &str) -> Result<()> {
	if pretending() {
		return Ok(());
	}
	let uid = if owner.is_empty() {
		u32::MAX
	} else {
		accounts::passwd(owner)
			.ok_or_else(|| anyhow!("{owner} is not an account on this machine"))?
			.uid
	};
	let gid = if group.is_empty() {
		u32::MAX
	} else {
		accounts::group(group)
			.ok_or_else(|| anyhow!("{group} is not a group on this machine"))?
			.gid
	};
	std::os::unix::fs::chown(
		path,
		(uid != u32::MAX).then_some(uid),
		(gid != u32::MAX).then_some(gid),
	)
	.with_context(|| format!("could not give {} to {owner}:{group}", path.display()))
}

fn owner_matches(path: &Path, owner: &str, group: &str) -> bool {
	let Ok(meta) = fs::metadata(path) else {
		return false;
	};
	if pretending() {
		return true;
	}
	let owner_ok = owner.is_empty() || accounts::passwd(owner).is_some_and(|a| a.uid == meta.uid());
	let group_ok = group.is_empty() || accounts::group(group).is_some_and(|g| g.gid == meta.gid());
	owner_ok && group_ok
}

impl Action {
	/// Whether there is anything left to do.
	pub fn needed(&self) -> bool {
		match self {
			Action::Run { unless, .. } => !unless_holds(unless),
			Action::Write {
				path, mode, content, ..
			} => !same_content(path, content.as_bytes()) || mode_of(path) != Some(*mode),
			Action::Link { target, link } => fs::read_link(link).map(|t| t != *target).unwrap_or(true),
			Action::Dir {
				path,
				owner,
				group,
				mode,
			} => {
				!path.is_dir()
					|| !owner_matches(path, owner, group)
					|| mode.is_some_and(|m| mode_of(path) != Some(m))
			}
			Action::Copy { from, to, mode } => {
				let same = match (fs::read(from), fs::read(to)) {
					(Ok(a), Ok(b)) => a == b,
					_ => false,
				};
				!same || mode_of(to) != Some(*mode)
			}
			Action::Access {
				path,
				group,
				add_mode,
			} => !owner_matches(path, "", group) || mode_of(path).is_none_or(|m| m & add_mode != *add_mode),
		}
	}

	/// The same step as shell, for a person to read and run.
	pub fn shell(&self) -> String {
		match self {
			Action::Run { program, args, .. } => std::iter::once(program.as_str())
				.chain(args.iter().map(String::as_str))
				.map(shell_quote)
				.collect::<Vec<_>>()
				.join(" "),
			Action::Write {
				path,
				mode,
				content,
				check,
			} => {
				let staged = staged_name(path);
				let mut text = format!(
					"cat > {} <<'NEXTPYP_EOF'\n{}NEXTPYP_EOF\n",
					shell_quote(&staged.to_string_lossy()),
					if content.ends_with('\n') {
						content.clone()
					} else {
						format!("{content}\n")
					}
				);
				text.push_str(&format!(
					"chmod {:o} {}\n",
					mode,
					shell_quote(&staged.to_string_lossy())
				));
				if let Some(check) = check {
					text.push_str(&format!(
						"{} {} || {{ rm -f {}; exit 1; }}\n",
						check.iter().map(|a| shell_quote(a)).collect::<Vec<_>>().join(" "),
						shell_quote(&staged.to_string_lossy()),
						shell_quote(&staged.to_string_lossy())
					));
				}
				text.push_str(&format!(
					"mv -f {} {}",
					shell_quote(&staged.to_string_lossy()),
					shell_quote(&path.to_string_lossy())
				));
				text
			}
			Action::Link { target, link } => format!(
				"ln -sfn {} {}",
				shell_quote(&target.to_string_lossy()),
				shell_quote(&link.to_string_lossy())
			),
			Action::Dir {
				path,
				owner,
				group,
				mode,
			} => {
				let mut text = String::from("install -d");
				if !owner.is_empty() {
					text.push_str(&format!(" -o {}", shell_quote(owner)));
				}
				if !group.is_empty() {
					text.push_str(&format!(" -g {}", shell_quote(group)));
				}
				if let Some(mode) = mode {
					text.push_str(&format!(" -m {mode:o}"));
				}
				format!("{text} -- {}", shell_quote(&path.to_string_lossy()))
			}
			Action::Copy { from, to, mode } => format!(
				"install -m {mode:o} {} {}",
				shell_quote(&from.to_string_lossy()),
				shell_quote(&to.to_string_lossy())
			),
			Action::Access {
				path,
				group,
				add_mode,
			} => {
				let p = shell_quote(&path.to_string_lossy());
				let mut parts = Vec::new();
				if !group.is_empty() {
					parts.push(format!("chgrp {} {p}", shell_quote(group)));
				}
				if *add_mode & 0o2000 != 0 {
					parts.push(format!("chmod g+s {p}"));
				}
				parts.join(" && ")
			}
		}
	}

	pub fn apply(&self) -> Result<()> {
		match self {
			Action::Run {
				program,
				args,
				optional,
				..
			} => {
				let argv: Vec<&str> = args.iter().map(String::as_str).collect();
				let out = proc::run(program, &argv, LIMIT);
				let said = match out {
					Ok(out) if out.success() => return Ok(()),
					Ok(out) => {
						let tail = out.tail(3);
						if tail.is_empty() {
							"it exited with an error and printed nothing".to_string()
						} else {
							tail
						}
					}
					Err(err) => err.to_string(),
				};
				if *optional {
					ui::warn(&format!("{program} failed: {said}"));
					return Ok(());
				}
				Err(anyhow!("{program} failed: {said}"))
			}
			Action::Write {
				path,
				mode,
				content,
				check,
			} => {
				fsx::ensure_dir(fsx::parent(path))?;
				let Some(check) = check else {
					return fsx::write_atomic(path, content.as_bytes(), *mode);
				};
				// The staged name contains a dot. sudo skips such names in sudoers.d, so a
				// rule that fails the check is never live, not even for a moment.
				let staged = staged_name(path);
				fsx::write_atomic(&staged, content.as_bytes(), *mode)?;
				let staged_text = staged.to_string_lossy().into_owned();
				let mut argv: Vec<&str> = check[1..].iter().map(String::as_str).collect();
				argv.push(&staged_text);
				let verdict = proc::run(&check[0], &argv, QUICK);
				match verdict {
					Ok(out) if out.success() => fsx::rename_durable(&staged, path),
					Ok(out) => {
						let _ = fs::remove_file(&staged);
						Err(anyhow!(
							"{} refused the new {}: {}",
							check[0],
							path.display(),
							out.tail(3)
						))
					}
					Err(err) => {
						let _ = fs::remove_file(&staged);
						Err(anyhow!(
							"{} could not be run to check {}: {err}",
							check[0],
							path.display()
						))
					}
				}
			}
			Action::Link { target, link } => {
				if let Ok(meta) = fs::symlink_metadata(link) {
					if !meta.file_type().is_symlink() {
						return Err(anyhow!(
							"{} exists and is not a symbolic link; it was left alone",
							link.display()
						));
					}
				}
				fsx::ensure_dir(fsx::parent(link))?;
				fsx::symlink_atomic(target, link)
			}
			Action::Dir {
				path,
				owner,
				group,
				mode,
			} => {
				let existed = path.exists();
				let made = fs::create_dir_all(path)
					.with_context(|| format!("could not create {}", path.display()))
					.and_then(|()| {
						if owner_matches(path, owner, group) {
							Ok(())
						} else {
							chown(path, owner, group)
						}
					});
				if let Err(err) = made {
					// On a network filesystem that squashes root, root is nobody: it may not
					// give a folder away, or not create it at all. There the owner makes it.
					if owner.is_empty() || owner == "root" || pretending() {
						return Err(err);
					}
					if !existed {
						let _ = fs::remove_dir(path);
					}
					let (p, g, m) = (path.clone(), group.clone(), *mode);
					crate::actor::run_as_answer(owner, fsx::parent(path), || {
						fs::create_dir_all(&p)
							.with_context(|| format!("could not create {}", p.display()))?;
						// The group is the owner's to set only when it is in that group.
						if !g.is_empty() {
							let _ = chown(&p, "", &g);
						}
						if let Some(m) = m {
							fsx::set_mode(&p, m)?;
						}
						Ok(String::new())
					})
					.map_err(|again| anyhow!("{err:#}; and as {owner}: {again:#}"))?;
					if !owner_matches(path, owner, "") {
						return Err(anyhow!(
							"{} was made, but it does not belong to {owner}",
							path.display()
						));
					}
					return Ok(());
				}
				if let Some(mode) = mode {
					fsx::set_mode(path, *mode)?;
				}
				Ok(())
			}
			Action::Copy { from, to, mode } => {
				let bytes = fs::read(from).with_context(|| format!("could not read {}", from.display()))?;
				fsx::ensure_dir(fsx::parent(to))?;
				fsx::write_atomic(to, &bytes, *mode)
			}
			Action::Access {
				path,
				group,
				add_mode,
			} => {
				let (p, g, add) = (path.clone(), group.clone(), *add_mode);
				let give = move || -> Result<()> {
					if !g.is_empty() && !owner_matches(&p, "", &g) {
						chown(&p, "", &g)?;
					}
					let have = mode_of(&p).ok_or_else(|| anyhow!("{} does not exist", p.display()))?;
					if have & add != add {
						fsx::set_mode(&p, have | add)?;
					}
					Ok(())
				};
				let Err(err) = give.clone()() else {
					return Ok(());
				};
				// Root that is nobody on a root-squashed export may not change another
				// account's folder; its owner may (the group: when it is in that group).
				let owner = crate::tree::owner_name(path).unwrap_or_default();
				if owner.is_empty() || owner == "root" || pretending() {
					return Err(err);
				}
				crate::actor::run_as_answer(&owner, fsx::parent(path), || give().map(|()| String::new()))
					.map(|_| ())
					.map_err(|again| anyhow!("{err:#}; and as {owner}: {again:#}"))
			}
		}
	}
}

fn staged_name(path: &Path) -> PathBuf {
	PathBuf::from(format!("{}.np-new", path.display()))
}

/// Print the steps as shell, each with its reason.
pub fn print(steps: &[Step]) {
	for step in steps {
		println!("# {}", step.what);
		println!("{}", step.action.shell());
		println!();
	}
}

/// Apply the steps in order. A step with nothing left to do is skipped, so a second run of the
/// same list changes nothing.
pub fn apply(steps: &[Step]) -> Result<()> {
	for step in steps {
		if !step.action.needed() {
			continue;
		}
		ui::detail(&format!("[root] {}", step.what), true);
		step.action
			.apply()
			.with_context(|| format!("root step failed: {}", step.what))?;
	}
	Ok(())
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("np-rootsteps-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn a_file_that_fails_its_check_never_replaces_the_good_one() {
		let dir = scratch("check");
		let path = dir.join("nextpyp");
		fs::write(&path, "good rule\n").unwrap();
		let bad = Action::Write {
			path: path.clone(),
			mode: 0o440,
			content: "bad rule\n".to_string(),
			check: Some(vec!["false".to_string()]),
		};
		assert!(bad.needed());
		let err = bad.apply().unwrap_err().to_string();
		assert!(err.contains("refused the new"), "{err}");
		assert_eq!(fs::read_to_string(&path).unwrap(), "good rule\n");
		assert!(!staged_name(&path).exists());
		// A check program that is not there is a refusal too.
		let missing = Action::Write {
			path: path.clone(),
			mode: 0o440,
			content: "other\n".to_string(),
			check: Some(vec!["np-no-such-checker".to_string()]),
		};
		assert!(missing.apply().is_err());
		assert_eq!(fs::read_to_string(&path).unwrap(), "good rule\n");
		let good = Action::Write {
			path: path.clone(),
			mode: 0o440,
			content: "new rule\n".to_string(),
			check: Some(vec!["true".to_string()]),
		};
		good.apply().unwrap();
		assert_eq!(fs::read_to_string(&path).unwrap(), "new rule\n");
		assert_eq!(mode_of(&path), Some(0o440));
		assert!(!good.needed());
		// The staged name is one sudo ignores.
		assert!(staged_name(&path)
			.file_name()
			.unwrap()
			.to_string_lossy()
			.contains('.'));
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn steps_are_idempotent_and_print_as_shell() {
		let dir = scratch("idem");
		let link = Action::Link {
			target: dir.join("install"),
			link: dir.join("opt-nextpyp"),
		};
		assert!(link.needed());
		link.apply().unwrap();
		assert!(!link.needed());
		assert!(link.shell().starts_with("ln -sfn "));
		fs::write(dir.join("plain"), "x").unwrap();
		let over_file = Action::Link {
			target: dir.join("install"),
			link: dir.join("plain"),
		};
		assert!(over_file.apply().is_err());
		assert_eq!(fs::read_to_string(dir.join("plain")).unwrap(), "x");

		fs::write(dir.join("helper"), "binary").unwrap();
		let copy = Action::Copy {
			from: dir.join("helper"),
			to: dir.join("libexec/user-processor"),
			mode: 0o755,
		};
		assert!(copy.needed());
		copy.apply().unwrap();
		assert!(!copy.needed());

		let run = Step::run(
			"Create the group.",
			"groupadd",
			&["--system", "my group"],
			Unless::Never,
		);
		assert_eq!(run.action.shell(), "groupadd --system my\\ group");
		let write = Action::Write {
			path: PathBuf::from("/etc/sudoers.d/nextpyp"),
			mode: 0o440,
			content: "rule".to_string(),
			check: Some(vec!["visudo".to_string(), "-cf".to_string()]),
		};
		let shell = write.shell();
		assert!(
			shell.contains("visudo -cf /etc/sudoers.d/nextpyp.np-new ||"),
			"{shell}"
		);
		assert!(shell.ends_with("mv -f /etc/sudoers.d/nextpyp.np-new /etc/sudoers.d/nextpyp"));
		let access = Action::Access {
			path: dir.clone(),
			group: String::new(),
			add_mode: 0o2000,
		};
		access.apply().unwrap();
		assert!(!access.needed());
		fs::remove_dir_all(dir).unwrap();
	}
}
