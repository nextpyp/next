//! The setup questions.
//!
//! Every answer is checked where it is given, with the same validator a `PYP_*` setting gets.
//! On a bad answer the question says what is wrong with the value entered and is asked again;
//! the answers before it are kept. A run that cannot ask again (`--yes`, or no terminal)
//! fails once and names the setting. Nothing on disk changes until the last question is
//! answered, and then only the answers file is written.

use std::io::{BufRead, IsTerminal};
use std::path::{Path, PathBuf};

use anyhow::Result;

use crate::accounts::{self, Kind, Passwd};
use crate::check::{self, Context, Role};
use crate::failure::{exit, Failure};
use crate::hooks;
use crate::proc;
use crate::settings::Settings;
use crate::ui;

pub struct Prompter {
	/// --yes: every question takes its default.
	pub yes: bool,
	pub tty: bool,
	input: Box<dyn BufRead>,
}

impl Prompter {
	pub fn new(yes: bool) -> Prompter {
		Prompter {
			yes,
			tty: std::io::stdin().is_terminal(),
			input: Box::new(std::io::BufReader::new(std::io::stdin())),
		}
	}

	#[cfg(test)]
	pub fn scripted(answers: &str) -> Prompter {
		Prompter {
			yes: false,
			tty: true,
			input: Box::new(std::io::Cursor::new(answers.to_string().into_bytes())),
		}
	}

	/// One question. Enter, --yes, no terminal and the end of the input all mean the default.
	pub fn ask(&mut self, prompt: &str, default: &str, shown: &str) -> String {
		if self.yes || !self.tty {
			return default.to_string();
		}
		// The whole prompt is one finished line, so it is never held back in a buffer while
		// this command waits for the answer.
		ui::say(&format!("{prompt} [{shown}]:"));
		let mut line = String::new();
		if self.input.read_line(&mut line).unwrap_or(0) == 0 {
			// The terminal went away: no more answers will come.
			self.tty = false;
			return default.to_string();
		}
		let answer = line.trim();
		if answer.is_empty() {
			default.to_string()
		} else {
			answer.to_string()
		}
	}

	/// Whether another answer can be had: not with --yes, and not when the terminal is gone.
	fn can_ask_again(&self) -> bool {
		!self.yes && self.tty
	}

	fn give_up(&self, setting: &str, value: &str, why: &str) -> anyhow::Error {
		let why = sentence(why);
		if setting.is_empty() {
			return Failure::new(
				exit::USAGE,
				why,
				"This run accepted the default and cannot ask again.",
				"Set the value with a PYP_ setting, or re-run without --yes at a terminal.",
			)
			.into();
		}
		Failure::new(
			exit::USAGE,
			why,
			format!("{setting} was \"{value}\", and this run cannot ask for another value."),
			format!("Set {setting} to a valid value and re-run the same command, or re-run without --yes at a terminal."),
		)
		.into()
	}

	/// Ask until the answer passes `check`. The reason for a refusal is said each time.
	pub fn ask_valid<T>(
		&mut self,
		setting: &str,
		prompt: &str,
		default: &str,
		mut check: impl FnMut(&str) -> std::result::Result<T, String>,
	) -> Result<T> {
		loop {
			let answer = self.ask(prompt, default, default);
			match check(&answer) {
				Ok(value) => return Ok(value),
				Err(why) => {
					if !self.can_ask_again() {
						return Err(self.give_up(setting, &answer, &why));
					}
					ui::warn(&sentence(&why));
				}
			}
		}
	}

	/// Y or N. Anything else is asked again.
	pub fn yes_no(&mut self, prompt: &str, default: bool) -> Result<bool> {
		let (letter, shown) = if default { ("Y", "Y/n") } else { ("N", "y/N") };
		loop {
			let answer = self.ask(prompt, letter, shown);
			match answer.to_ascii_lowercase().as_str() {
				"y" | "yes" => return Ok(true),
				"n" | "no" => return Ok(false),
				_ => {
					if !self.can_ask_again() {
						return Err(self.give_up("", &answer, "The answer was not y or n"));
					}
					ui::warn("Answer y or n.");
				}
			}
		}
	}
}

/// "the path is not absolute" -> "The path is not absolute."
pub fn sentence(text: &str) -> String {
	let mut chars = text.chars();
	let mut out: String = match chars.next() {
		Some(first) => first.to_uppercase().chain(chars).collect(),
		None => String::new(),
	};
	if !out.ends_with(['.', '?', '!']) {
		out.push('.');
	}
	out
}

/// The validation context for the account that will run the website. An account that does
/// not exist yet is judged as "somebody else": it will have to get through on the permissions
/// that everyone has.
pub fn context_for(service: &str, create: bool) -> Context {
	let root = hooks::euid() == 0;
	let account = accounts::passwd(service);
	let stranger = Passwd {
		name: service.to_string(),
		uid: u32::MAX - 1,
		gid: u32::MAX - 1,
		home: PathBuf::from("/"),
		shell: String::new(),
	};
	let groups = account
		.as_ref()
		.and_then(|a| proc::run("id", &["-G", &a.name], std::time::Duration::from_secs(20)).ok())
		.map(|o| {
			o.stdout_text()
				.split_whitespace()
				.filter_map(|g| g.parse().ok())
				.collect()
		})
		.unwrap_or_default();
	Context {
		service: if service.is_empty() || !root {
			// Without root the website runs as this account, which reaches what it creates.
			None
		} else {
			Some(account.unwrap_or(stranger))
		},
		service_groups: groups,
		create,
		root,
	}
}

/// Whether a login account may be the service account: a cluster needs a directory account
/// that exists on the login node and the shared filesystem too.
pub fn login_service_allowed(settings: &Settings) -> bool {
	settings.is_true("PYP_ALLOW_LOGIN_SERVICE") || settings.get("PYP_PROFILE") == "cluster"
}

/// Whether this is a cluster install, when the person has not said.
pub fn is_cluster(settings: &Settings) -> bool {
	if settings.has("PYP_SLURM_HOST") || settings.has("PYP_SLURM_PATH") || settings.has("PYP_SLURM_LOCAL") {
		return true;
	}
	match settings.get("PYP_PROFILE") {
		"cluster" => true,
		"workstation" => false,
		_ => proc::available("sbatch"),
	}
}

/// The largest local filesystem with at least 1 TiB, as a suggestion for the storage folder.
/// Network filesystems are not offered (the database lives under the storage folder on a
/// workstation) and are not even measured: asking a server that has gone away can hang.
pub fn pick_storage(here: &Path) -> (PathBuf, bool) {
	let mut seen = std::collections::BTreeSet::new();
	let mut local: Vec<(PathBuf, u64, u64, String)> = Vec::new();
	for mount in check::mounts() {
		let disk = mount.source.starts_with("/dev/")
			&& !matches!(
				mount.fstype.as_str(),
				"squashfs" | "iso9660" | "vfat" | "efivarfs"
			);
		if !disk || check::network_fs(&mount.fstype) {
			continue;
		}
		if ["/boot", "/snap", "/var/lib/docker", "/var/lib/containers", "/run"]
			.iter()
			.any(|skip| mount.point.starts_with(skip))
		{
			continue;
		}
		if !seen.insert(mount.source.clone()) {
			continue;
		}
		let Some((total, free)) = check::space_kib(&mount.point) else {
			continue;
		};
		if total > 0 {
			local.push((mount.point.clone(), total, free, mount.source.clone()));
		}
	}
	local.sort_by_key(|a| std::cmp::Reverse(a.1));
	let mut best: Option<PathBuf> = None;
	for (point, total, free, source) in local.iter().take(8) {
		ui::say(&format!(
			"  {}  {} in total, {} free ({source})",
			point.display(),
			ui::human_bytes(total * 1024),
			ui::human_bytes(free * 1024),
		));
		if point == Path::new("/") && *total < (200 << 20) {
			ui::say("  / is a system disk under 200 GiB. nextPYP will not suggest it for data.");
			continue;
		}
		if *total >= (1 << 30) && best.is_none() {
			best = Some(point.clone());
		}
	}
	match best {
		Some(mount) => (mount.join("nextpyp"), false),
		None => {
			ui::warn(&format!(
				"No local disk has one terabyte to recommend. The default is {}.",
				here.display()
			));
			(here.to_path_buf(), true)
		}
	}
}

/// Ask for a directory of a role. A filesystem smaller than recommended is a question.
fn ask_directory(
	p: &mut Prompter,
	settings: &mut Settings,
	setting: &str,
	role: Role,
	prompt: &str,
	default: &str,
	ctx: &Context,
) -> Result<PathBuf> {
	loop {
		let path = p.ask_valid(setting, prompt, default, |a| check::directory(role, a, ctx))?;
		if let Some((_, _, accept)) = check::wanted_capacity(role) {
			if !settings.is_true(accept) {
				if let Some(small) = check::too_small(role, &path) {
					ui::warn(&sentence(&small));
					if !p.can_ask_again() {
						return Err(p.give_up(
							setting,
							&path.display().to_string(),
							&format!("{small}. Set {accept}=true to use it anyway"),
						));
					}
					if !p.yes_no("Use it anyway?", false)? {
						continue;
					}
					settings.set(accept, "true");
				}
			}
		}
		return Ok(path);
	}
}

/// Run the questions. On return the settings hold every answer. Err(REFUSED-style Failure)
/// when the person cancels at the end.
pub fn run(p: &mut Prompter, settings: &mut Settings, here: &Path) -> Result<()> {
	let root = hooks::euid() == 0;
	ui::say("nextPYP setup. Press Enter to accept a default. --yes accepts every default.");

	// ---- what is missing on this machine -----------------------------------------------------
	let need_apptainer = !proc::available("apptainer");
	let need_downloader = !proc::available("curl") && !proc::available("wget");
	if need_apptainer || need_downloader {
		if !root {
			ui::say("Installing these needs root. If this account cannot use sudo, answer n and ask your administrator to install Apptainer first.");
		}
		let what = match (need_apptainer, need_downloader) {
			(true, true) => "Apptainer and wget",
			(true, false) => "Apptainer",
			_ => "wget",
		};
		let install = p.yes_no(
			&format!("Install {what} now?"),
			!settings.is_false("PYP_INSTALL_DEPS"),
		)?;
		settings.set("PYP_INSTALL_DEPS", if install { "true" } else { "false" });
	}

	// ---- where ---------------------------------------------------------------------------------
	let opt = Path::new("/opt/nextpyp");
	let install_ctx = Context {
		root,
		create: true,
		..Context::default()
	};
	let default_dir = if settings.has("PYP_INSTALL_DIR") {
		settings.get("PYP_INSTALL_DIR").to_string()
	} else if check::directory(Role::Install, "/opt/nextpyp", &install_ctx).is_ok() {
		opt.display().to_string()
	} else {
		here.display().to_string()
	};
	let dir = loop {
		let dir = p.ask_valid("PYP_INSTALL_DIR", "Install directory", &default_dir, |a| {
			check::directory(Role::Install, a, &install_ctx)
		})?;
		if check::ephemeral(&dir) {
			ui::warn(&format!(
				"{} is not permanent (Downloads, /tmp, or a temporary filesystem).",
				dir.display()
			));
			if !p.can_ask_again() {
				if dir != opt && check::directory(Role::Install, "/opt/nextpyp", &install_ctx).is_ok() {
					ui::say("Using /opt/nextpyp instead.");
					break opt.to_path_buf();
				}
				return Err(Failure::new(
					exit::USAGE,
					format!("{} is not a permanent install directory.", dir.display()),
					"Downloads and /tmp are cleared.",
					"Set PYP_INSTALL_DIR to another directory, or create /opt/nextpyp.",
				)
				.into());
			}
			if !p.yes_no("Use it anyway?", false)? {
				continue;
			}
		}
		break dir;
	};
	settings.set("PYP_INSTALL_DIR", &dir.display().to_string());
	settings.set("PYP_CREATE", "true");

	// ---- what kind of install ------------------------------------------------------------------
	let cluster = is_cluster(settings);
	if cluster {
		settings.set("PYP_PROFILE", "cluster");
		ui::say("This machine has sbatch, so this is a cluster install. SLURM and shared folders follow.");
	} else {
		settings.set("PYP_PROFILE", "workstation");
		ui::say("This is a workstation install. Cluster questions are skipped.");
	}

	// ---- who -----------------------------------------------------------------------------------
	if root {
		let default_user = settings.or("PYP_USER", "nextpyp").to_string();
		loop {
			let name = p.ask_valid("PYP_USER", "Service account", &default_user, |a| {
				check::account_name(a, "an account")
			})?;
			settings.set("PYP_USER", &name);
			let account = accounts::passwd(&name);
			let allowed = login_service_allowed(settings);
			match accounts::kind(&name) {
				Kind::Missing | Kind::Service => break,
				kind => {
					let uid = account.as_ref().map(|a| a.uid).unwrap_or(0);
					if kind == Kind::SystemLogin {
						ui::warn(&format!(
							"{name} is a system account (uid {uid}) but its shell is {}, so it can log in.",
							account.as_ref().map(|a| a.shell.as_str()).unwrap_or("unknown")
						));
					} else {
						ui::warn(&format!("{name} is a normal login (uid {uid})."));
					}
					if allowed {
						ui::say("A cluster install expects a directory account like this, with the same UID on the web server, login node, and shared filesystem.");
						break;
					}
					ui::warn("On a workstation, prefer a system account that cannot log in.");
					if !p.can_ask_again() {
						return Err(p.give_up(
							"PYP_USER",
							&name,
							&format!("{name} can log in, and a workstation service account should not. Set PYP_ALLOW_LOGIN_SERVICE=true to use it anyway"),
						));
					}
					if p.yes_no(&format!("Use {name} anyway?"), false)? {
						settings.set("PYP_ALLOW_LOGIN_SERVICE", "true");
						break;
					}
				}
			}
		}
		let user = settings.get("PYP_USER").to_string();
		if !settings.has("PYP_GROUP") && accounts::group(&user).is_some() {
			settings.set("PYP_GROUP", &user);
		} else {
			let default_group = if settings.has("PYP_GROUP") {
				settings.get("PYP_GROUP").to_string()
			} else {
				accounts::passwd(&user)
					.and_then(|a| accounts::primary_group(&a))
					.unwrap_or_else(|| user.clone())
			};
			loop {
				let group = p.ask_valid("PYP_GROUP", "Service group", &default_group, |a| {
					check::account_name(a, "a group")
				})?;
				if accounts::group(&group).is_some() || group == user {
					settings.set("PYP_GROUP", &group);
					break;
				}
				ui::warn(&format!("Group {group} does not exist."));
				if !p.can_ask_again() {
					// A scripted run named the group: creating it is what was asked for.
					settings.set("PYP_GROUP", &group);
					break;
				}
				if p.yes_no(&format!("Create the group {group}?"), false)? {
					settings.set("PYP_GROUP", &group);
					break;
				}
			}
		}
	}
	let ctx = context_for(settings.get("PYP_USER"), true);

	// ---- data ------------------------------------------------------------------------------------
	if !cluster {
		let (default_storage, small_ok) = if settings.has("PYP_STORAGE") {
			(PathBuf::from(settings.get("PYP_STORAGE")), false)
		} else {
			ui::say("Local filesystems:");
			pick_storage(&dir)
		};
		if small_ok {
			settings.set("PYP_STORAGE_OK", "true");
		}
		let storage = ask_directory(
			p,
			settings,
			"PYP_STORAGE",
			Role::Storage,
			"Storage folder",
			&default_storage.display().to_string(),
			&ctx,
		)?;
		settings.set("PYP_STORAGE", &storage.display().to_string());
	} else {
		for (setting, role, prompt, default) in [
			(
				"PYP_SHARED_DATA",
				Role::SharedData,
				"Shared data folder",
				"/opt/nextpyp/shared",
			),
			(
				"PYP_SHARED_EXEC",
				Role::SharedExec,
				"Shared programs folder",
				"/opt/nextpyp/sharedExec",
			),
			(
				"PYP_LOCAL",
				Role::Local,
				"Local website folder",
				"/opt/nextpyp/local",
			),
		] {
			let default = settings.or(setting, default).to_string();
			let path = ask_directory(p, settings, setting, role, prompt, &default, &ctx)?;
			settings.set(setting, &path.display().to_string());
		}
		ui::say("Scratch must exist on every compute node. The installer creates it only on this machine.");
		let default = settings.or("PYP_SCRATCH", "/scratch/nextpyp").to_string();
		loop {
			let scratch = ask_directory(
				p,
				settings,
				"PYP_SCRATCH",
				Role::Scratch,
				"Scratch folder (must exist on every node)",
				&default,
				&ctx,
			)?;
			settings.set("PYP_SCRATCH", &scratch.display().to_string());
			if p.yes_no("Confirm that path exists on every compute node?", true)? {
				break;
			}
			// Not confirmed: the same question again. Every answer so far is kept.
			ui::say("Enter a scratch folder that exists on every compute node.");
			if !p.can_ask_again() {
				return Err(p.give_up(
					"PYP_SCRATCH",
					&scratch.display().to_string(),
					"Scratch was not confirmed",
				));
			}
		}
	}
	let default_binds = settings.get("PYP_BINDS").to_string();
	let binds = p.ask_valid(
		"PYP_BINDS",
		"Data folders, separated by colons (blank for none)",
		&default_binds,
		|a| {
			check::binds(a).map(|list| {
				list.iter()
					.map(|b| b.display().to_string())
					.collect::<Vec<_>>()
					.join(":")
			})
		},
	)?;
	settings.set("PYP_BINDS", &binds);

	// ---- who can reach the website ------------------------------------------------------------
	let local_only = if cluster {
		ui::say("This is a cluster install, so the website listens on the network for the compute nodes.");
		false
	} else {
		ui::say("Answer Y if you will open nextPYP only in a browser on this computer.");
		ui::say("Answer N if other computers should reach it; a login page is then required.");
		p.yes_no(
			"Will people use nextPYP only from this computer?",
			!settings.is_true("PYP_REMOTE"),
		)?
	};
	if local_only {
		settings.set("PYP_REMOTE", "false");
		settings.set("PYP_AUTH", "login");
	} else {
		settings.set("PYP_REMOTE", "true");
		let default = settings.get("PYP_DOMAIN").to_string();
		let name = p.ask_valid(
			"PYP_DOMAIN",
			"Public domain name for HTTPS (blank for none)",
			&default,
			|a| {
				if a.trim().is_empty() {
					Ok(String::new())
				} else {
					check::domain(a)
				}
			},
		)?;
		settings.set("PYP_DOMAIN", &name);
		if !settings.has("PYP_AUTH") {
			settings.set("PYP_AUTH", "login");
		}
	}

	// ---- the cluster -----------------------------------------------------------------------------
	if cluster {
		let default = if settings.has("PYP_SLURM_HOST") {
			settings.get("PYP_SLURM_HOST").to_string()
		} else {
			"local".to_string()
		};
		let slurm = p.ask_valid(
			"PYP_SLURM_HOST",
			"SLURM login host, or 'local' if this machine is the controller",
			&default,
			check::host,
		)?;
		if slurm == "local" {
			settings.set("PYP_SLURM_LOCAL", "true");
			settings.set("PYP_SLURM_HOST", "");
		} else {
			settings.set("PYP_SLURM_HOST", &slurm);
			settings.set("PYP_SLURM_LOCAL", "");
			let default = settings.or("PYP_SLURM_PATH", "/usr/bin").to_string();
			let path = p.ask_valid("PYP_SLURM_PATH", "Folder containing sbatch", &default, |a| {
				check::directory(Role::Remote, a, &ctx)
			})?;
			settings.set("PYP_SLURM_PATH", &path.display().to_string());
		}
		let default = if settings.has("PYP_WEBHOST") {
			settings.get("PYP_WEBHOST").to_string()
		} else {
			format!("http://{}:8080", crate::lock::hostname())
		};
		let webhost = p.ask_valid("PYP_WEBHOST", "URL the cluster will use", &default, check::url)?;
		settings.set("PYP_WEBHOST", &webhost);
	}

	// ---- starting ---------------------------------------------------------------------------------
	let start = p.yes_no(
		if root {
			"Start nextPYP now and at boot?"
		} else {
			"Start nextPYP when you log in?"
		},
		!settings.is_false("PYP_USER_SERVICE"),
	)?;
	settings.set("PYP_USER_SERVICE", if start { "true" } else { "false" });
	settings.set("PYP_FETCH", "background");

	// ---- the plan, and the last question ------------------------------------------------------
	for line in summary(settings, root, cluster) {
		ui::say(&line);
	}
	ui::say("First login: open that address and create the administrator account.");
	if !p.yes_no("Proceed?", true)? {
		let saved = crate::settings::save_answers(here, settings, false)
			.map(|f| f.display().to_string())
			.unwrap_or_else(|_| "nowhere (the answers file could not be written)".to_string());
		return Err(Failure::new(
			exit::USAGE,
			"Setup was cancelled.",
			format!("Your answers were saved in {saved}."),
			"Re-run ./install when you are ready. Those answers are the defaults.",
		)
		.into());
	}
	Ok(())
}

/// "The installer will:" and what follows, from the answers.
pub fn summary(settings: &Settings, root: bool, cluster: bool) -> Vec<String> {
	let mut out = vec!["The installer will:".to_string()];
	if settings.is_true("PYP_INSTALL_DEPS") {
		if !proc::available("apptainer") {
			out.push("- Install Apptainer".to_string());
		}
		if !proc::available("curl") && !proc::available("wget") {
			out.push("- Install wget".to_string());
		}
	}
	if root {
		let user = settings.get("PYP_USER");
		out.push(match accounts::kind(user) {
			Kind::Service => format!("- Use the existing service account {user}"),
			Kind::Missing => format!("- Create the service account {user}"),
			_ if login_service_allowed(settings) => {
				format!("- Use the existing directory account {user} as the service account")
			}
			_ => format!("- Use the existing account {user}. It is not a local service account."),
		});
		let group = settings.get("PYP_GROUP");
		if !group.is_empty() {
			out.push(if accounts::group(group).is_some() {
				format!("- Use the service group {group}")
			} else {
				format!("- Create the service group {group}")
			});
		}
	} else {
		out.push(format!("- Run as the current account {}", accounts::me()));
	}
	out.push(format!(
		"- Install nextPYP in {}",
		settings.get("PYP_INSTALL_DIR")
	));
	if cluster {
		out.push(format!("- Shared data: {}", settings.get("PYP_SHARED_DATA")));
		out.push(format!("- Shared programs: {}", settings.get("PYP_SHARED_EXEC")));
		out.push(format!("- Website files: {}", settings.get("PYP_LOCAL")));
		out.push(format!("- Scratch: {}", settings.get("PYP_SCRATCH")));
		out.push(if settings.is_true("PYP_SLURM_LOCAL") {
			"- Submit jobs to SLURM on this machine".to_string()
		} else {
			format!("- Submit jobs to SLURM on {}", settings.get("PYP_SLURM_HOST"))
		});
	} else {
		out.push(format!(
			"- Store data in {} (local, shared, and scratch under it)",
			settings.get("PYP_STORAGE")
		));
	}
	out.push(if settings.has("PYP_BINDS") {
		format!(
			"- Open these data folders in the container: {}",
			settings.get("PYP_BINDS")
		)
	} else {
		"- Add data folders later with: nextpyp config add pyp.binds <folder>".to_string()
	});
	out.push(format!(
		"- Open the website at {}",
		settings.or("PYP_WEBHOST", "http://localhost:8080/")
	));
	out.push(format!(
		"- Listen on {}. Authentication: {}",
		if settings.is_true("PYP_REMOTE") {
			"the network"
		} else {
			"this computer only"
		},
		settings.or("PYP_AUTH", "login")
	));
	out.push("- Download the containers in the background".to_string());
	if settings.is_true("PYP_USER_SERVICE") {
		out.push(if root {
			"- Start nextPYP now and at boot".to_string()
		} else {
			"- Start nextPYP when you log in".to_string()
		});
	}
	out
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn a_bad_answer_is_asked_again_with_the_reason() {
		let mut p = Prompter::scripted("relative/path\n/etc\n/data/lab\n");
		let ctx = Context {
			create: true,
			root: true,
			..Context::default()
		};
		let got = p
			.ask_valid("PYP_STORAGE", "Storage folder", "/data/default", |a| {
				check::directory(Role::Storage, a, &ctx)
			})
			.unwrap();
		assert_eq!(got, PathBuf::from("/data/lab"));
	}

	#[test]
	fn enter_takes_the_default_and_the_end_of_input_stops_the_loop() {
		let mut p = Prompter::scripted("\n");
		assert_eq!(
			p.ask("Install directory", "/opt/nextpyp", "/opt/nextpyp"),
			"/opt/nextpyp"
		);
		// The input is over. A bad default must fail once, not loop.
		let err = p
			.ask_valid("PYP_STORAGE", "Storage folder", "not/absolute", |a| {
				check::directory(Role::Storage, a, &Context::default())
			})
			.unwrap_err();
		let f = err.downcast_ref::<Failure>().unwrap();
		assert_eq!(f.code, exit::USAGE);
		assert!(f.why.contains("PYP_STORAGE was \"not/absolute\""), "{}", f.why);
	}

	#[test]
	fn yes_fails_once_on_a_bad_setting() {
		let mut p = Prompter::scripted("");
		p.yes = true;
		let err = p
			.ask_valid("PYP_STORAGE", "Storage folder", "/", |a| {
				check::directory(Role::Storage, a, &Context::default())
			})
			.unwrap_err();
		let f = err.downcast_ref::<Failure>().unwrap();
		assert!(f.what.contains("system directory"), "{}", f.what);
		assert!(f.fix.contains("Set PYP_STORAGE"), "{}", f.fix);
	}

	#[test]
	fn yes_and_no() {
		let mut p = Prompter::scripted("maybe\nNO\n\ny\n");
		assert!(!p.yes_no("Proceed?", true).unwrap());
		assert!(p.yes_no("Proceed?", true).unwrap());
		assert!(p.yes_no("Proceed?", false).unwrap());
		assert_eq!(sentence("the path is bad"), "The path is bad.");
		assert_eq!(sentence("Done."), "Done.");
	}
}
