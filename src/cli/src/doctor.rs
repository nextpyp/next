//! `nextpyp doctor`: look at an install and say what is wrong with it.
//!
//! The doctor only looks. It never repairs, undoes or completes anything: a check that runs
//! while an upgrade is switching releases must not be able to disturb it. The verdict comes
//! first; lines that start with PROBLEM are always shown, the rest with -v.

use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::Result;

use crate::accounts;
use crate::check;
use crate::config;
use crate::container::{self, State, Store};
use crate::failure::exit;
use crate::fsx;
use crate::install;
use crate::layout;
use crate::paths::SysPaths;
use crate::proc;
use crate::site;
use crate::svc::{self, Backend, Service};
use crate::tree::{self, Tree};
use crate::txn;
use crate::ui;

#[derive(Debug, Default)]
pub struct Report {
	pub lines: Vec<(bool, String)>,
	/// Checks that could not run as this account. Never a silent pass: always shown.
	pub skipped: Vec<String>,
}

impl Report {
	fn note(&mut self, text: impl Into<String>) {
		self.lines.push((false, text.into()));
	}

	fn problem(&mut self, text: impl Into<String>) {
		self.lines.push((true, text.into()));
	}

	fn skipped(&mut self, text: impl Into<String>) {
		self.skipped.push(text.into());
	}

	pub fn problems(&self) -> usize {
		self.lines.iter().filter(|(p, _)| *p).count()
	}

	pub fn text(&self, everything: bool) -> String {
		let mut out = String::new();
		for (problem, text) in &self.lines {
			if *problem {
				out.push_str(&format!("PROBLEM: {text}\n"));
			} else if everything {
				out.push_str(&format!("{text}\n"));
			}
		}
		for text in &self.skipped {
			out.push_str(&format!("NOT CHECKED: {text}\n"));
		}
		out
	}
}

const QUICK: Duration = Duration::from_secs(30);

fn mode_of(path: &Path) -> Option<u32> {
	fs::metadata(path).ok().map(|m| m.mode() & 0o7777)
}

fn config_text(tree: &Tree) -> String {
	fs::read_to_string(&tree.config).unwrap_or_default()
}

/// A file a check reads. Missing is None; unreadable is None and said, so the check does not
/// pass on an empty text.
fn read_or_skip(path: &Path, what: &str, r: &mut Report) -> Option<String> {
	match fs::read_to_string(path) {
		Ok(text) => Some(text),
		Err(err) if err.kind() == std::io::ErrorKind::NotFound => None,
		Err(err) => {
			r.skipped(format!(
				"{what}: {} could not be read as {} ({err})",
				path.display(),
				tree::current_user()
			));
			None
		}
	}
}

fn web(tree: &Tree, key: &str) -> String {
	tree::web_get(&config_text(tree), key).unwrap_or_default()
}

pub fn user_switch(tree: &Tree) -> String {
	let v = tree::toml_get(&config_text(tree), Some("web"), "userSwitch").unwrap_or_default();
	if v.is_empty() {
		// Absent means the older per-user setuid helpers, so an existing install is unchanged.
		"setuid".to_string()
	} else {
		v
	}
}

fn record(tree: &Tree, r: &mut Report) {
	let path = tree.here.join("installed.toml");
	match fs::read_to_string(&path) {
		Err(_) => r.problem("No installed.toml. This install has not recorded a version."),
		Ok(text) => match tree::Installed::parse(&text) {
			Err(_) => {
				r.problem("installed.toml could not be read or parsed. This install is treated as unknown.")
			}
			Ok(i) if i.get("version").is_empty() => {
				r.problem("installed.toml has no version. This install is treated as unknown.")
			}
			Ok(i) => {
				r.note(format!("version: {}", i.get("version")));
				if !i.get("previousVersion").is_empty() {
					r.note(format!("previous version: {}", i.get("previousVersion")));
				}
			}
		},
	}
	match txn::read_active(&tree.here) {
		Ok(Some(t)) => {
			if t.owner.is_gone() {
				r.problem(format!(
					"An {} to {} did not finish (it stopped at {}). Run: nextpyp recover",
					t.kind,
					t.to_version,
					t.phase.as_str()
				));
			} else {
				r.note(format!(
					"An {} to {} is running now (pid {}).",
					t.kind, t.to_version, t.owner.pid
				));
			}
		}
		Ok(None) => {}
		Err(_) => r.problem("The record of an unfinished upgrade could not be read. Run: nextpyp recover"),
	}
	if install::existing(&tree.here) == install::Existing::Unfinished {
		r.problem(
			"./install did not finish in this directory. Run ./install again: it continues where it stopped.",
		);
	}
	if tree.here.join(".swap-in-progress").exists() {
		r.problem("An upgrade by an older nextpyp was interrupted (.swap-in-progress). Run ./install --replace to bring this install to a known state.");
	}
}

fn release(tree: &Tree, r: &mut Report) {
	match layout::current(&tree.here) {
		None => {
			if tree.here.join("nextPYP.sif").is_file() {
				r.note("layout: program files beside each other (from before releases/). The next upgrade converts it.");
			} else {
				r.problem("No release is in use: `current` is missing. Run ./install --replace.");
			}
		}
		Some(relid) => {
			let dir = layout::release_dir(&tree.here, &relid);
			if !dir.join(".sealed").is_file() {
				r.problem(format!(
					"`current` points at {relid}, which is not a complete, verified release."
				));
			} else {
				r.note(format!("release: {relid}"));
			}
			for name in layout::LINKED_FILES.iter().chain(layout::LAUNCHED) {
				let path = tree.here.join(name);
				if dir.join(name).exists() && !path.exists() {
					r.problem(format!(
						"{} is missing or does not resolve. Run ./install --replace.",
						path.display()
					));
				}
			}
			let others: Vec<String> = layout::list_releases(&tree.here)
				.into_iter()
				.filter(|x| *x != relid)
				.collect();
			if !others.is_empty() {
				r.note(format!("other releases kept: {}", others.join(", ")));
			}
		}
	}
}

fn maintenance(tree: &Tree, r: &mut Report) {
	let path = tree.here.join("maintenance");
	let Ok(meta) = fs::metadata(&path) else {
		return;
	};
	let age = meta
		.modified()
		.ok()
		.and_then(|m| m.elapsed().ok())
		.unwrap_or_default();
	let why = fs::read_to_string(&path).unwrap_or_default();
	let why = why.lines().next().unwrap_or("").to_string();
	if age > Duration::from_secs(24 * 3600) && txn::read_active(&tree.here).ok().flatten().is_none() {
		r.problem(format!(
			"Maintenance has been on for {} ({why}). New jobs are refused. Clear it with: nextpyp maintenance off",
			ui::human_duration(age)
		));
	} else {
		r.note(format!("maintenance: on for {} ({why})", ui::human_duration(age)));
	}
}

fn compute_container(tree: &Tree, r: &mut Report) {
	let live = tree.containers.join(container::FILE);
	let store = Store::new(&tree.containers, tree.version());
	match fs::read_link(&live) {
		Ok(target) => {
			if live.exists() {
				r.note(format!("compute container: {}", target.display()));
			} else {
				r.problem(format!(
					"{} points at {}, which does not exist. Run: nextpyp fetch-containers",
					live.display(),
					target.display()
				));
			}
		}
		Err(_) if live.is_file() => r.note(format!(
			"compute container: {} (a regular file, from an older install)",
			live.display()
		)),
		Err(_) => {
			let downloading = container::holder(&store).is_some_and(|h| !h.is_gone());
			if downloading {
				r.note("compute container: downloading. Watch it with: nextpyp fetch-status");
			} else {
				r.problem("The compute container is not installed, so jobs cannot run. Run: nextpyp fetch-containers");
			}
		}
	}
	if let Some(status) = store.read_status() {
		if status.state == State::Failed {
			r.problem(format!(
				"The last download of the compute container failed: {}. Run: nextpyp fetch-containers",
				status.error
			));
		}
	}
	let previous = tree.installed.get("previousContainer");
	if !previous.is_empty()
		&& tree.containers.join(previous).is_file()
		&& !container::same_file(&tree.containers.join(previous), &live)
	{
		r.note(format!(
			"previous container kept: {previous} (remove it with nextpyp prune --when-idle)"
		));
	}
	if let Some((_, free)) = check::space_kib(&tree.containers) {
		r.note(format!(
			"free space for containers: {}",
			ui::human_bytes(free * 1024)
		));
	}
}

fn database(tree: &Tree, r: &mut Report) {
	let db = tree.local.look().join("db");
	match fsx::look(&db) {
		fsx::Seen::Missing => return,
		fsx::Seen::Denied => {
			r.skipped(format!(
				"the database size: {} cannot be seen as {}",
				db.display(),
				tree::current_user()
			));
			return;
		}
		fsx::Seen::Here(meta) if !meta.is_dir() => return,
		fsx::Seen::Here(_) => {}
	}
	// One account must own every database file, or MongoDB stops on the first one it opens.
	if let Some(account) = site::service_account(tree).and_then(|name| accounts::passwd(&name)) {
		if let Some((path, owner)) = check::foreign_database_file(&db, account.uid) {
			r.problem(site::database_owner_text(&path, &owner, &account.name, &db));
		}
	}
	if let Some(text) = site::network_local_text(tree.local.look()) {
		r.note(text);
	}
	let out = match proc::run("du", &["-sk", &db.to_string_lossy()], Duration::from_secs(120)) {
		Ok(out) if out.success() => out,
		_ => {
			// A partial size would pass the space check wrongly.
			r.skipped(format!(
				"the database size: du could not read all of {} as {}",
				db.display(),
				tree::current_user()
			));
			return;
		}
	};
	if let Some(kib) = out
		.stdout_text()
		.split_whitespace()
		.next()
		.and_then(|n| n.parse::<u64>().ok())
	{
		r.note(format!("database: {}", ui::human_bytes(kib * 1024)));
		if let Some((_, free)) = check::space_kib(tree.local.look()) {
			if free < kib {
				r.problem(format!(
					"{} has {} free, less than the database ({}). An upgrade cannot snapshot it; free space or set PYP_BACKUP_DB=false.",
					tree.local.look().display(),
					ui::human_bytes(free * 1024),
					ui::human_bytes(kib * 1024)
				));
			}
		}
	}
}

fn switching_users(tree: &Tree, sys: &SysPaths, system_install: bool, r: &mut Report) {
	let mode = user_switch(tree);
	r.note(format!("user switch: {mode}"));
	let processors = tree.shared.look().join("user-processors");
	if mode == "sudo" && !system_install {
		// An install without root has no helper and no sudo rule: every job runs as the
		// account that runs the website.
		r.note("Linked users are not set up: this is a user-mode install, and jobs run as the account that starts nextPYP.");
		return;
	}
	if mode == "sudo" {
		let helper = sys.get("user-switch-helper");
		let ours = tree.here.join("user-processor");
		let me = tree::current_user();
		match fsx::look(&helper) {
			fsx::Seen::Missing => r.problem(format!(
				"{} is missing, so the website cannot run jobs as a linked user. Run: sudo ./install --replace",
				helper.display()
			)),
			fsx::Seen::Denied => r.skipped(format!(
				"the user-switch helper: {} cannot be seen as {me}",
				helper.display()
			)),
			fsx::Seen::Here(_) => match (fs::read(&helper), fs::read(&ours)) {
				(Ok(a), Ok(b)) if a != b => r.problem(format!(
					"{} is not the helper of the installed release. Run: sudo ./install --replace",
					helper.display()
				)),
				(Err(_), _) => r.skipped(format!(
					"the user-switch helper: {} cannot be read as {me}",
					helper.display()
				)),
				_ => {}
			},
		}
		// /etc/sudoers.d is root's alone: an ordinary account cannot tell "missing" from "there".
		let sudoers = sys.get("sudoers");
		match fsx::look(&sudoers) {
			fsx::Seen::Missing => r.problem(format!(
				"{} is missing, so the website may not use the helper. Run: sudo ./install --replace",
				sudoers.display()
			)),
			fsx::Seen::Denied => r.skipped(format!(
				"the sudo rule: {} cannot be seen as {me}",
				sudoers.display()
			)),
			fsx::Seen::Here(_) => {}
		}
		let group = {
			let g = web(tree, "usersGroup");
			if g.is_empty() {
				"nextpyp-users".to_string()
			} else {
				g
			}
		};
		if accounts::group(&group).is_none() {
			r.problem(format!(
				"The group {group} does not exist. Linked users are its members."
			));
		}
		return;
	}
	if !processors.is_dir() {
		return;
	}
	let all = check::mounts();
	let canonical = fs::canonicalize(&processors).unwrap_or(processors.clone());
	if check::mount_of(&all, &canonical).is_some_and(|m| m.options.split(',').any(|o| o == "nosuid")) {
		r.problem(format!(
			"{} is on a filesystem mounted nosuid, so per-user helpers there cannot switch users. Run: nextpyp migrate-user-switch",
			processors.display()
		));
	}
	let Ok(entries) = fs::read_dir(&processors) else {
		return;
	};
	let folder_gid = fs::metadata(&processors).map(|m| m.gid()).unwrap_or(0);
	for entry in entries.flatten() {
		let name = entry.file_name().to_string_lossy().into_owned();
		let Some(user) = name.strip_prefix("user-processor-") else {
			continue;
		};
		let Ok(meta) = entry.metadata() else {
			continue;
		};
		let owner = tree::user_name(meta.uid()).unwrap_or_default();
		if owner != user {
			r.problem(format!(
				"{} belongs to {owner}, not to {user}. Run: sudo nextpyp user-add {user}",
				entry.path().display()
			));
		} else if meta.mode() & 0o4000 == 0 {
			r.problem(format!(
				"{} is not setuid, so it runs as the website's account. Run: sudo nextpyp upgrade-users",
				entry.path().display()
			));
		} else if meta.gid() != folder_gid {
			r.problem(format!(
				"{} is not in the group of its folder. Run: sudo nextpyp upgrade-users",
				entry.path().display()
			));
		}
	}
}

fn units(tree: &Tree, sys: &SysPaths, service: &Service, r: &mut Report) {
	r.note(format!("service: {}", service.backend.as_str()));
	match service.backend {
		Backend::Systemd => {
			let new = sys.get("unit-dir").join("nextPYP.service");
			let old = [sys.get("legacy-unit-dir"), sys.get("legacy-unit-dir-usr")]
				.into_iter()
				.map(|d| d.join("nextPYP.service"))
				.find(|p| p.is_file());
			let unit = if new.is_file() {
				Some(new.clone())
			} else {
				old.clone()
			};
			if let (true, Some(old)) = (new.is_file(), &old) {
				r.note(format!(
					"{} is shadowed by the unit in {} and can be removed.",
					old.display(),
					sys.get("unit-dir").display()
				));
			}
			if let Some(text) = unit.as_ref().and_then(|u| fs::read_to_string(u).ok()) {
				let start = text
					.lines()
					.find_map(|l| l.strip_prefix("ExecStart="))
					.unwrap_or("");
				let program = PathBuf::from(start.split_whitespace().next().unwrap_or(""));
				if !program.exists() {
					r.problem(format!(
						"The unit starts {}, which does not exist. Run: sudo ./install --replace",
						program.display()
					));
				}
			}
			let enabled = proc::run("systemctl", &["is-enabled", "--quiet", svc::UNIT], QUICK)
				.map(|o| o.success())
				.unwrap_or(false);
			if !enabled {
				r.note("The unit is not enabled: nextPYP will not start at boot. Enable it with: sudo systemctl enable nextPYP");
			}
			// The HTTPS proxy, when there is one: the name it was set up for must still be
			// one a public certificate can be had for.
			if let Ok(text) = fs::read_to_string(sys.get("unit-dir").join("nextPYP-rprox.service")) {
				let domain = text
					.lines()
					.find_map(|l| l.strip_prefix("ExecStart="))
					.and_then(|l| l.split_whitespace().nth(1))
					.unwrap_or("");
				if !domain.is_empty() {
					r.note(format!("https proxy: {domain}"));
					if let Some(problem) = install::domain_problem(domain) {
						r.problem(problem);
					}
				}
			}
			let launcher = sys.get("launcher");
			if launcher.is_file() && !crate::actor::launchers_current(&tree.here, &launcher) {
				let fallback = sys.get("launcher-fallback");
				if !crate::actor::launchers_current(&tree.here, &fallback) {
					r.problem(format!(
						"{} is not the launcher of this install. Run: sudo ./install --replace",
						launcher.display()
					));
				}
			}
		}
		Backend::User => {
			r.note("The website runs as a systemd user service (systemctl --user status nextpyp).")
		}
		Backend::Direct => r.note("No service manages the website: it is started with nextpyp start."),
	}
	match service.running_because() {
		Some(why) => r.note(format!("website: running ({why})")),
		None => r.note("website: not running"),
	}
}

fn reach(tree: &Tree, r: &mut Report) {
	let Some(name) = site::service_account(tree) else {
		return;
	};
	let Some(account) = accounts::passwd(&name) else {
		r.problem(format!(
			"The service account {name} does not exist on this machine."
		));
		return;
	};
	let groups: Vec<u32> = proc::run("id", &["-G", &name], QUICK)
		.map(|o| {
			o.stdout_text()
				.split_whitespace()
				.filter_map(|g| g.parse().ok())
				.collect()
		})
		.unwrap_or_default();
	for (what, path) in [
		("local folder", tree.local.look()),
		("shared folder", tree.shared.look()),
		("configuration", tree.config.as_path()),
	] {
		match check::blocked_for(crate::fsx::parent(path), &account, &groups) {
			Some(blocked) if blocked.certain => r.problem(format!(
				"{name} cannot reach the {what} {}: it may not pass through {}. To let it through, {}.",
				path.display(),
				blocked.at.display(),
				check::let_through_hint(&name, &blocked.at)
			)),
			// Read from the permission bits, without root, on storage where an
			// access-control list or the file server can still let the account in: not a
			// finding until the system has been asked.
			Some(blocked) => r.skipped(format!(
				"whether {name} can reach the {what} {}: the permission bits of {} say no, but an access-control list or the file server may allow it. sudo nextpyp doctor asks the system",
				path.display(),
				blocked.at.display()
			)),
			None => {}
		}
	}
	for dir in [tree.here.join("logs"), tree.local.look().join("logs")] {
		if let Some(mode) = mode_of(&dir) {
			if mode & 0o007 != 0 {
				r.problem(format!(
					"{} is readable by everyone (mode {mode:o}). Restrict it with: chmod 0750 {}",
					dir.display(),
					dir.display()
				));
			}
		}
	}
}

fn website_settings(tree: &Tree, r: &mut Report) {
	if !tree.config.is_file() {
		r.problem(format!(
			"The configuration file {} is missing.",
			tree.config.display()
		));
		return;
	}
	let text = config_text(tree);
	let doc = config::Doc::parse(&text);
	for finding in doc.validate() {
		if finding.starts_with("unknown key") {
			r.note(format!("config.toml: {finding}"));
		} else {
			r.problem(format!("config.toml: {finding}"));
		}
	}
	for finding in config::mode_problems(&tree.config) {
		r.problem(finding);
	}
	let auth = web(tree, "auth");
	let host = web(tree, "host");
	let open = matches!(host.as_str(), "0.0.0.0" | "::");
	if open && (auth.is_empty() || auth == "none") {
		r.problem("The website listens on the network with no login (web.host with auth = \"none\"). Set a login with: nextpyp config set web.auth login");
	}
	if auth == "reverse-proxy" && doc.get("web.trustedProxies").ok().flatten().is_none() {
		r.problem("Reverse-proxy login has no web.trustedProxies, so every login is refused. Add the proxy's address: nextpyp config add web.trustedProxies <address>");
	}
	let slurm = tree::toml_get(&text, Some("slurm"), "host").unwrap_or_default();
	let webhost = web(tree, "webhost");
	if !slurm.is_empty() {
		if webhost.is_empty() {
			r.problem("Jobs go to SLURM but web.webhost is not set, so compute nodes cannot report back. Set it with: nextpyp config set web.webhost http://<this host>:8080");
		} else if webhost.contains("localhost") || webhost.contains("127.0.0.1") {
			r.problem(format!(
				"web.webhost is {webhost}, which compute nodes cannot reach. Set it to this machine's name."
			));
		}
		if !open && !host.is_empty() {
			r.problem(format!(
				"Jobs go to SLURM but the website listens on {host} only. Set web.host to 0.0.0.0."
			));
		}
	}
	let env = read_or_skip(&tree.here.join("install.env"), "the driver settings", r).unwrap_or_default();
	let pinned = |key: &str| env.lines().any(|l| l == format!("{key}=true"));
	if pinned("PYP_NV") && !proc::available("nvidia-smi") && !Path::new("/proc/driver/nvidia").exists() {
		r.problem("install.env has PYP_NV=true, but no NVIDIA driver is loaded on this machine. Containers will fail to start with --nv; remove the line or load the driver.");
	}
	if pinned("PYP_ROCM") && !Path::new("/dev/kfd").exists() {
		r.problem("install.env has PYP_ROCM=true, but /dev/kfd is not there. Remove the line or load the AMD driver.");
	}
}

fn ownership(tree: &Tree, r: &mut Report) {
	let recorded = tree.owner();
	if recorded.is_empty() {
		return;
	}
	if accounts::passwd(recorded).is_none() {
		r.problem(format!(
			"installed.toml names {recorded} as the owner, and that account does not exist here."
		));
		return;
	}
	for name in ["installed.toml", layout::RELEASES, layout::CURRENT] {
		let path = tree.here.join(name);
		let Ok(meta) = fs::symlink_metadata(&path) else {
			continue;
		};
		let have = tree::user_name(meta.uid()).unwrap_or_default();
		if have != recorded {
			r.problem(format!(
				"{} belongs to {have}, but this install is recorded as {recorded}'s. An upgrade run as {recorded} will fail; fix it with: sudo chown -R {recorded} {}",
				path.display(),
				tree.here.display()
			));
			break;
		}
	}
}

/// On a machine that runs jobs itself: the website counted the GPUs when it started. A
/// machine with a GPU and a count of zero means jobs that ask for one wait forever.
fn gpu_count(tree: &Tree, r: &mut Report) {
	let text = config_text(tree);
	if text.lines().any(|l| l.trim() == "[slurm]") {
		return;
	}
	let (nv, amd) = (site::want_nv(), site::want_rocm());
	if !nv && !amd {
		return;
	}
	let Some(log) = read_or_skip(&tree.local.look().join("logs/micromon"), "the GPU count", r) else {
		return;
	};
	let Some(count) = log
		.lines()
		.rev()
		.find_map(|l| l.split("available gpus:").nth(1))
		.and_then(|rest| {
			rest.trim()
				.chars()
				.take_while(|c| c.is_ascii_digit())
				.collect::<String>()
				.parse::<u32>()
				.ok()
		})
	else {
		return;
	};
	if count > 0 {
		r.note(format!("standalone GPUs: {count}"));
		return;
	}
	if tree::toml_get(&text, Some("standalone"), "availableGpus").is_some() {
		r.note("standalone GPUs: 0 (set by [standalone] availableGpus)");
		return;
	}
	let setting = match (nv, amd) {
		(true, true) => "PYP_NV=true and PYP_ROCM=true",
		(false, true) => "PYP_ROCM=true",
		_ => "PYP_NV=true",
	};
	r.problem(format!(
		"This machine has a GPU, but the website counted 0 GPUs, so jobs that ask for one will wait forever. Add {setting} to {}/install.env and run nextpyp restart, or set availableGpus under [standalone] in config.toml.",
		tree.here.display()
	));
}

/// What the website itself makes of config.toml (listen address, login, folders; no
/// secrets). It runs the website container once, so it is only asked when that can work.
fn config_summary(tree: &Tree, r: &mut Report) {
	let container = tree.here.join("nextPYP.sif");
	if !container.exists() || !tree.config.is_file() || !proc::available("apptainer") {
		r.note("config summary: skipped");
		return;
	}
	match site::cli(&container, &tree.config, "summary") {
		Ok(out) if out.success() => {
			for line in crate::tools::redact(&out.stdout_text()).lines() {
				if !line.trim().is_empty() {
					r.note(format!("config: {line}"));
				}
			}
		}
		Ok(out) => r.problem(format!(
			"The website container could not read config.toml: {}",
			crate::tools::redact(&out.tail(2)).replace('\n', " | ")
		)),
		Err(err) => r.problem(format!("The configuration summary could not be run: {err}")),
	}
}

/// Everything the doctor can see about an install.
pub fn report(tree: &Tree) -> Report {
	let mut r = Report::default();
	let sys = match SysPaths::load() {
		Ok(sys) => sys,
		Err(err) => {
			r.problem(err.to_string());
			return r;
		}
	};
	r.note(format!("install: {}", tree.here.display()));
	read_or_skip(
		&tree.config,
		"the settings checks (they ran on an empty config.toml)",
		&mut r,
	);
	record(tree, &mut r);
	release(tree, &mut r);
	maintenance(tree, &mut r);
	if proc::available("apptainer") {
		if let Ok(out) = proc::run("apptainer", &["--version"], QUICK) {
			if out.success() {
				r.note(out.stdout_text().lines().next().unwrap_or("").trim().to_string());
			} else {
				r.problem("Apptainer is installed, but apptainer --version fails.");
			}
		}
	} else {
		r.problem("Apptainer is not installed, so nextPYP cannot start.");
	}
	compute_container(tree, &mut r);
	database(tree, &mut r);
	let service = Service::detect(tree);
	let system_install = service.backend == Backend::Systemd || tree.installed.get("backend") == "systemd";
	switching_users(tree, &sys, system_install, &mut r);
	units(tree, &sys, &service, &mut r);
	reach(tree, &mut r);
	website_settings(tree, &mut r);
	if tree.local.look().join("pending/config.toml").is_file() {
		r.note("A configuration change is waiting. See it with nextpyp config diff; apply it with nextpyp config apply.");
	}
	gpu_count(tree, &mut r);
	config_summary(tree, &mut r);
	ownership(tree, &mut r);
	r
}

pub enum Extra {
	None,
	/// Run each container once.
	Smoke,
	/// Whether a data folder is open to the containers and to the website's account.
	DataFolder(PathBuf),
}

/// Why a container that is there may still not start, when the reason is one of the usual.
fn start_hint(tree: &Tree, r: &mut Report) {
	let restricted = fs::read_to_string("/proc/sys/kernel/apparmor_restrict_unprivileged_userns")
		.map(|t| t.trim() == "1")
		.unwrap_or(false);
	if restricted && !Path::new("/etc/apparmor.d/apptainer").is_file() {
		r.note("AppArmor restricts unprivileged user namespaces, and /etc/apparmor.d/apptainer is missing. Install that profile and run: systemctl reload apparmor");
		return;
	}
	let enforcing = proc::available("getenforce")
		&& proc::run("getenforce", &[], QUICK)
			.map(|o| o.stdout_text().trim() == "Enforcing")
			.unwrap_or(false);
	if enforcing {
		r.note(format!(
			"SELinux is Enforcing. A container that does not start often needs its label restored: restorecon -v {}",
			fs::canonicalize(tree.here.join("nextPYP.sif"))
				.unwrap_or_else(|_| tree.here.join("nextPYP.sif"))
				.display()
		));
		return;
	}
	if !Path::new("/usr/libexec/apptainer/bin/starter-suid").exists() {
		r.note("Apptainer's setuid starter is not installed (/usr/libexec/apptainer/bin/starter-suid). Where unprivileged user namespaces are off, install the apptainer-suid package.");
	}
}

fn smoke(tree: &Tree, r: &mut Report) {
	if !proc::available("apptainer") {
		r.problem("Apptainer is not available, so the containers were not run.");
		return;
	}
	let limit = Duration::from_secs(300);
	let mut failed = false;
	let web = tree.here.join("nextPYP.sif");
	if web.exists() {
		match proc::run(
			"apptainer",
			&["exec", "--no-home", &web.to_string_lossy(), "java", "-version"],
			limit,
		) {
			Ok(out) if out.success() => r.note("website container: runs"),
			Ok(out) => {
				failed = true;
				r.problem(format!(
					"The website container does not run: {}{}",
					out.tail(2).replace('\n', " | "),
					site::apptainer_trouble(&out.stderr_text())
						.map(|fix| format!(". {fix}"))
						.unwrap_or_default()
				))
			}
			Err(err) => {
				failed = true;
				r.problem(format!("The website container could not be started: {err}"))
			}
		}
	} else {
		r.problem(format!("Website container not found: {}", web.display()));
	}
	let pyp = tree.containers.join(container::FILE);
	if !pyp.exists() {
		r.problem(format!(
			"Compute container not found: {}. Wait for the download (nextpyp fetch-status), then run nextpyp doctor --smoke again.",
			pyp.display()
		));
		return;
	}
	let pyp_text = pyp.to_string_lossy().into_owned();
	match proc::run(
		"apptainer",
		&[
			"exec",
			"--no-home",
			"--pwd",
			"/tmp",
			&pyp_text,
			"pyp",
			"--version",
		],
		limit,
	) {
		Ok(out) if out.success() => r.note("compute container: runs"),
		Ok(out) => {
			failed = true;
			r.problem(format!(
				"The compute container does not run: {}",
				out.tail(2).replace('\n', " | ")
			))
		}
		Err(err) => {
			failed = true;
			r.problem(format!("The compute container could not be started: {err}"))
		}
	}
	if failed {
		start_hint(tree, r);
		return;
	}
	// The GPU, as a job will see it: through the container, with the flag the website uses.
	if site::want_nv() {
		match proc::run(
			"apptainer",
			&["exec", "--no-home", "--nv", &pyp_text, "nvidia-smi"],
			limit,
		) {
			Ok(out) if out.success() => {
				let text = out.stdout_text();
				let field = |label: &str| {
					text.split(label)
						.nth(1)
						.and_then(|rest| rest.split_whitespace().next())
						.unwrap_or("unknown")
						.to_string()
				};
				r.note(format!(
					"GPU driver: {}. CUDA: {}.",
					field("Driver Version:"),
					field("CUDA Version:")
				));
			}
			_ => r.problem("The compute container did not see the GPU. The driver libraries inside the container must match the host driver: run nvidia-smi on the host and compare the driver and CUDA versions. PYP_NV=false in install.env turns --nv off."),
		}
	}
	if site::want_rocm() {
		match proc::run(
			"apptainer",
			&["exec", "--no-home", "--rocm", &pyp_text, "test", "-e", "/dev/kfd"],
			limit,
		) {
			Ok(out) if out.success() => r.note("AMD GPU: /dev/kfd is visible in the compute container."),
			_ => r.problem("The compute container did not see the AMD GPU (/dev/kfd inside the container). PYP_ROCM=true forces --rocm; PYP_ROCM=false leaves it off."),
		}
	}
}

fn data_folder(tree: &Tree, dir: &Path, r: &mut Report) {
	let shown = dir.display();
	let Ok(real) = fs::canonicalize(dir) else {
		r.problem(format!("{shown} does not exist on this machine."));
		return;
	};
	if !real.is_dir() {
		r.problem(format!("{shown} is not a folder."));
		return;
	}
	let binds = config::Doc::parse(&config_text(tree))
		.get("pyp.binds")
		.ok()
		.flatten()
		.map(|raw| config::parse_array(&raw))
		.unwrap_or_default();
	match binds.iter().find(|b| real.starts_with(b) || dir.starts_with(b)) {
		Some(bind) => r.note(format!("{shown} is open to the containers through {bind}.")),
		None => r.problem(format!(
			"{shown} is not in pyp.binds, so jobs cannot see it. Add it with: nextpyp config add pyp.binds {shown}"
		)),
	}
	if let Some(name) = site::service_account(tree) {
		if let Some(account) = accounts::passwd(&name) {
			let groups: Vec<u32> = proc::run("id", &["-G", &name], QUICK)
				.map(|o| {
					o.stdout_text()
						.split_whitespace()
						.filter_map(|g| g.parse().ok())
						.collect()
				})
				.unwrap_or_default();
			match check::blocked_for(&real, &account, &groups) {
				Some(blocked) if blocked.certain => r.problem(format!(
					"The website's account {name} cannot open {shown}: it may not pass through {}. To let it through, {}.",
					blocked.at.display(),
					check::let_through_hint(&name, &blocked.at)
				)),
				Some(blocked) => r.skipped(format!(
					"whether {name} can open {shown}: the permission bits of {} say no, but an access-control list or the file server may allow it. sudo nextpyp doctor asks the system",
					blocked.at.display()
				)),
				None => r.note(format!("{name} can reach {shown}.")),
			}
		}
	}
}

pub fn doctor(here: &Path, verbose: bool, extra: Extra) -> Result<u8> {
	let tree = match Tree::open(here) {
		Ok(tree) => tree,
		Err(err) => {
			// A version record that cannot be read is a finding, not a reason to say nothing.
			ui::bad("doctor: problems found");
			ui::problem("installed.toml could not be read or parsed. This install is treated as unknown.");
			ui::say(&format!("  {err:#}"));
			ui::say("  Bring it to a known state with: ./install --replace");
			return Ok(exit::PREFLIGHT);
		}
	};
	let mut r = report(&tree);
	match &extra {
		Extra::None => {}
		Extra::Smoke => smoke(&tree, &mut r),
		Extra::DataFolder(dir) => data_folder(&tree, dir, &mut r),
	}
	let problems = r.problems();
	if problems == 0 && r.skipped.is_empty() {
		ui::ok("doctor: ok");
	} else if problems == 0 {
		ui::caution("doctor: no problems found, but not everything could be checked");
	} else {
		ui::bad("doctor: problems found");
	}
	for (problem, text) in &r.lines {
		if *problem {
			ui::problem(text);
		} else if verbose {
			ui::say(text);
		}
	}
	if !r.skipped.is_empty() {
		ui::caution(&format!(
			"Not checked as {} (run sudo nextpyp doctor for these):",
			tree::current_user()
		));
		for text in &r.skipped {
			ui::say(&format!("  {text}"));
		}
	}
	if problems > 0 && !verbose {
		ui::say("Run nextpyp doctor -v for everything that was checked.");
	}
	Ok(if problems == 0 { exit::OK } else { exit::PREFLIGHT })
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn problems_are_always_shown_and_notes_only_when_asked() {
		let mut r = Report::default();
		r.note("version: 1.0");
		r.problem("something is wrong");
		assert_eq!(r.problems(), 1);
		assert_eq!(r.text(false), "PROBLEM: something is wrong\n");
		assert_eq!(r.text(true), "version: 1.0\nPROBLEM: something is wrong\n");
	}
}
