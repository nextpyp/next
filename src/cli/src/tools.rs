//! The smaller commands: linked operating-system users, logs, the support bundle, and the
//! quick `check`.

use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{anyhow, Context as _, Result};

use crate::accounts;
use crate::actor;
use crate::check;
use crate::doctor;
use crate::failure::{exit, Failure};
use crate::fsx;
use crate::hooks;
use crate::paths::SysPaths;
use crate::proc;
use crate::site;
use crate::svc;
use crate::tree::{self, Tree};
use crate::ui;

fn fail(code: u8, what: impl Into<String>, why: impl Into<String>, fix: impl Into<String>) -> anyhow::Error {
	Failure::new(code, what, why, fix).into()
}

const QUICK: Duration = Duration::from_secs(60);

// ---- linked users -----------------------------------------------------------------------------------

fn require_root(what: &str) -> Result<()> {
	if crate::who::is_root() {
		return Ok(());
	}
	Err(fail(
		exit::REFUSED,
		format!("nextpyp {what} must be run as root."),
		"It changes who the website may act as.",
		format!("Run: sudo nextpyp {what}"),
	))
}

fn linked_user(name: &str) -> Result<accounts::Passwd> {
	if name.is_empty() {
		return Err(fail(
			exit::USAGE,
			"No user was named.",
			"The command takes the login name of an operating-system user.",
			"Run: sudo nextpyp user-add <login>",
		));
	}
	if name == "root" {
		return Err(fail(
			exit::REFUSED,
			"root cannot be a linked user.",
			"Jobs never run as root.",
			"Name the person's own login.",
		));
	}
	if !accounts::valid_name(name) {
		return Err(fail(
			exit::USAGE,
			format!("\"{name}\" is not a login name."),
			"A login is a letter or underscore, then letters, digits, _ or -.",
			"Name the person's own login.",
		));
	}
	accounts::passwd(name).ok_or_else(|| {
		fail(
			exit::USAGE,
			format!("{name} is not an account on this machine."),
			"A linked user must exist here and on the compute nodes with the same uid.",
			"Check the name with: getent passwd <login>",
		)
	})
}

fn users_group(tree: &Tree) -> String {
	let text = fs::read_to_string(&tree.config).unwrap_or_default();
	tree::toml_get(&text, Some("web"), "usersGroup")
		.filter(|g| !g.is_empty())
		.unwrap_or_else(|| "nextpyp-users".to_string())
}

/// Whether a group is defined in this machine's own files, where gpasswd can change it.
fn local_group(group: &str) -> bool {
	fs::read_to_string("/etc/group")
		.map(|t| t.lines().any(|l| l.split(':').next() == Some(group)))
		.unwrap_or(false)
		|| hooks::persona().is_some()
}

fn helper_check(service: &str, user: &accounts::Passwd, helper: &Path) -> std::result::Result<(), String> {
	let uid = user.uid.to_string();
	let helper = helper.to_string_lossy();
	// As the website's account, the way the website itself will do it.
	let out = proc::run(
		"runuser",
		&[
			"-u",
			service,
			"--",
			"sudo",
			"-n",
			"-u",
			&user.name,
			"--",
			&helper,
			"--expect-uid",
			&uid,
			"--quiet",
			"check",
		],
		QUICK,
	)
	.map_err(|e| e.to_string())?;
	if out.success() {
		Ok(())
	} else {
		Err(out.tail(3))
	}
}

pub fn user_add(here: &Path, name: &str) -> Result<u8> {
	require_root("user-add")?;
	let tree = Tree::open(here)?;
	let user = linked_user(name)?;
	let service = site::service_account(&tree).unwrap_or_default();
	let groups: Vec<u32> = proc::run("id", &["-G", name], QUICK)
		.map(|o| {
			o.stdout_text()
				.split_whitespace()
				.filter_map(|g| g.parse().ok())
				.collect()
		})
		.unwrap_or_default();
	if let Some(blocked) = check::blocked_for(tree.shared.look(), &user, &groups) {
		return Err(fail(
			exit::PREFLIGHT,
			format!("{name} cannot open {}.", tree.shared.look().display()),
			format!("That account may not pass through {}.", blocked.at.display()),
			format!(
				"To let it through, {}. Then run the command again.",
				check::let_through_hint(name, &blocked.at)
			),
		));
	}
	if doctor::user_switch(&tree) == "sudo" {
		let group = users_group(&tree);
		if local_group(&group) {
			let out = proc::run("gpasswd", &["-a", name, &group], QUICK)?;
			if !out.success() {
				return Err(fail(
					exit::FAILED,
					format!("Could not add {name} to the group {group}."),
					out.tail(2),
					"Check that the group exists: getent group <group>. ./install --replace creates it.",
				));
			}
		} else {
			ui::say(&format!(
				"{group} is a directory group. Add {name} to it there; this command does not change directory groups."
			));
		}
		let helper = SysPaths::load()?.get("user-switch-helper");
		if let Err(said) = helper_check(&service, &user, &helper) {
			return Err(fail(
				exit::FAILED,
				format!("{name} could not be run as uid {} through the helper.", user.uid),
				said,
				"Check /etc/sudoers.d/nextpyp and the group membership (a new membership needs no login of the website's account, but a directory group can take minutes to show).",
			));
		}
		ui::ok(&format!("Added user: {name}"));
	} else {
		setuid_helper(&tree, &user, &service)?;
		ui::ok(&format!("Added user: {name}"));
	}
	ui::say("This link applies to projects created from now on.");
	ui::say("A web account is not a Linux account. A linked operating-system user is needed when that person runs jobs.");
	Ok(exit::OK)
}

/// A copy of user-processor that belongs to the user and is setuid, in a folder whose group
/// only the website's account is in.
fn setuid_helper(tree: &Tree, user: &accounts::Passwd, service: &str) -> Result<()> {
	let dir = tree.shared.look().join("user-processors");
	let dest = dir.join(format!("user-processor-{}", user.name));
	let source = tree.here.join("user-processor");
	let folder = fs::metadata(&dir).with_context(|| format!("{} is missing", dir.display()))?;
	let real = fs::canonicalize(&dir).unwrap_or(dir.clone());
	if check::mount_of(&check::mounts(), &real).is_some_and(|m| m.options.split(',').any(|o| o == "nosuid")) {
		return Err(fail(
			exit::PREFLIGHT,
			format!("{} is mounted nosuid.", dir.display()),
			"A setuid helper there would not switch users.",
			"Put the shared folder on a filesystem mounted suid, or run: sudo nextpyp migrate-user-switch",
		));
	}
	if user.name != service {
		let in_group = user.gid == folder.gid()
			|| proc::run("id", &["-G", &user.name], QUICK)
				.map(|o| {
					o.stdout_text()
						.split_whitespace()
						.any(|g| g.parse() == Ok(folder.gid()))
				})
				.unwrap_or(false);
		if in_group {
			let group = accounts::group(&folder.gid().to_string())
				.map(|g| g.name)
				.unwrap_or_else(|| folder.gid().to_string());
			return Err(fail(
				exit::REFUSED,
				format!(
					"{} is a member of {group}, the group of the helper folder.",
					user.name
				),
				"Every member of that group could run every helper, and so act as any linked user.",
				format!(
					"Give {} a group that only the website's account is in, then run the command again.",
					dir.display()
				),
			));
		}
	}
	let (src, dst) = (source.clone(), dest.clone());
	let code = actor::run_as(&user.name, &tree.here, move || {
		let bytes = fs::read(&src).with_context(|| format!("could not read {}", src.display()))?;
		// Permissions first, setuid last: the file is never setuid with looser modes.
		fsx::write_atomic(&dst, &bytes, 0o750)?;
		fsx::set_mode(&dst, 0o4750)?;
		Ok(exit::OK)
	})?;
	if code != exit::OK {
		return Err(fail(
			exit::FAILED,
			format!("Could not create {}.", dest.display()),
			format!("{} could not write there.", user.name),
			format!("Check the mode of {} (it should be 1777).", dir.display()),
		));
	}
	let made = fs::metadata(&dest)?;
	if made.gid() != folder.gid() {
		let _ = fs::remove_file(&dest);
		return Err(fail(
			exit::FAILED,
			"The helper did not inherit the group of its folder.",
			format!("{} needs the setgid bit.", dir.display()),
			format!("chmod g+s {}, then run the command again.", dir.display()),
		));
	}
	// Proof, not hope: run it as the website's account and see which uid it becomes.
	let uid = user.uid.to_string();
	let dest_text = dest.to_string_lossy().into_owned();
	let proof = proc::run(
		"runuser",
		&[
			"-u",
			service,
			"--",
			&dest_text,
			"--expect-uid",
			&uid,
			"--quiet",
			"run",
			"/tmp",
			"/bin/true",
		],
		QUICK,
	);
	match proof {
		Ok(out) if out.success() => Ok(()),
		other => {
			let _ = fs::remove_file(&dest);
			Err(fail(
				exit::FAILED,
				format!("{} did not switch to uid {uid}.", dest.display()),
				match other {
					Ok(out) => out.tail(2),
					Err(err) => err.to_string(),
				},
				"A nosuid or root-squashed filesystem is the usual reason. Run: sudo nextpyp migrate-user-switch",
			))
		}
	}
}

pub fn user_remove(here: &Path, name: &str) -> Result<u8> {
	require_root("user-remove")?;
	let tree = Tree::open(here)?;
	if name.is_empty() || !accounts::valid_name(name) {
		return Err(fail(
			exit::USAGE,
			"No user was named.",
			"The command takes the login name of a linked user.",
			"Run: sudo nextpyp user-remove <login>",
		));
	}
	if doctor::user_switch(&tree) == "sudo" {
		let group = users_group(&tree);
		if local_group(&group) {
			let out = proc::run("gpasswd", &["-d", name, &group], QUICK)?;
			if !out.success() {
				return Err(fail(
					exit::FAILED,
					format!("Could not remove {name} from the group {group}."),
					out.tail(2),
					"Check the membership with: getent group <group>",
				));
			}
		} else {
			ui::say(&format!(
				"{group} is a directory group. Remove {name} from it there."
			));
		}
	} else {
		let helper = tree
			.shared
			.look()
			.join("user-processors")
			.join(format!("user-processor-{name}"));
		if !helper.is_file() {
			return Err(fail(
				exit::USAGE,
				format!("No user-processor was found for {name}."),
				format!("Looked for {}.", helper.display()),
				"Check the name; linked users are the files in that folder.",
			));
		}
		if fs::remove_file(&helper).is_err() {
			let target = helper.clone();
			let _ = actor::run_as(name, &tree.here, move || {
				fs::remove_file(&target)?;
				Ok(exit::OK)
			});
		}
		if helper.exists() {
			return Err(fail(
				exit::FAILED,
				format!("Could not remove {}.", helper.display()),
				"Neither root nor its owner could delete it.",
				"Delete it as its owner.",
			));
		}
	}
	ui::ok(&format!("Removed user: {name}"));
	Ok(exit::OK)
}

/// After an upgrade: the per-user setuid copies are replaced by the new release's helper.
pub fn upgrade_users(here: &Path) -> Result<u8> {
	require_root("upgrade-users")?;
	let tree = Tree::open(here)?;
	if doctor::user_switch(&tree) == "sudo" {
		ui::say("upgrade-users does nothing when web.userSwitch is sudo. There are no per-user copies.");
		return Ok(exit::OK);
	}
	let dir = tree.shared.look().join("user-processors");
	let source = tree.here.join("user-processor");
	let mut users: Vec<String> = fs::read_dir(&dir)
		.map(|d| {
			d.flatten()
				.filter_map(|e| {
					e.file_name()
						.to_string_lossy()
						.strip_prefix("user-processor-")
						.map(str::to_string)
				})
				.collect()
		})
		.unwrap_or_default();
	users.sort();
	if users.is_empty() {
		ui::say("No per-user processors to refresh.");
		return Ok(exit::OK);
	}
	if !source.is_file() {
		ui::warn("user-processor is missing, so per-user processors were not refreshed.");
		return Ok(exit::OK);
	}
	// One account that cannot be refreshed is reported and does not stop the rest.
	for user in users {
		if !accounts::valid_name(&user) || accounts::passwd(&user).is_none() {
			ui::warn(&format!(
				"Could not refresh the user processor for {user}: no such account."
			));
			continue;
		}
		let (src, dst) = (source.clone(), dir.join(format!("user-processor-{user}")));
		let done = actor::run_as(&user, &tree.here, move || {
			let bytes = fs::read(&src)?;
			fsx::write_atomic(&dst, &bytes, 0o750)?;
			fsx::set_mode(&dst, 0o4750)?;
			Ok(exit::OK)
		});
		match done {
			Ok(code) if code == exit::OK => ui::say(&format!("Refreshed user processor for {user}.")),
			_ => ui::warn(&format!("Could not refresh the user processor for {user}.")),
		}
	}
	Ok(exit::OK)
}

fn system_paths() -> Result<crate::units::SystemPaths> {
	let p = SysPaths::load()?;
	let launcher = p.get("launcher");
	Ok(crate::units::SystemPaths {
		host_processor: launcher.with_file_name("nextpyp-host-processor"),
		launcher,
		unit_dir: p.get("unit-dir"),
		sudoers: p.get("sudoers"),
		helper: p.get("user-switch-helper"),
		logrotate: p.get("logrotate"),
		install_link: p.get("install-link"),
	})
}

/// On a SLURM login node: the helper, the users group and the sudo rule, from a helper file
/// whose SHA-256 the administrator states. Never from the shared programs folder, which the
/// website's account can write.
pub fn install_login_node(helper: Option<&str>, sha256: Option<&str>) -> Result<u8> {
	let (Some(helper), Some(expected)) = (helper, sha256) else {
		return Err(fail(
			exit::USAGE,
			"install-login-node needs --helper <file> and --sha256 <hex>.",
			"The helper is checked against a hash you give, so that it is the one of the release.",
			"The hash is the user-processor line of the release's SHA256SUMS. Do not install the helper from the shared programs folder.",
		));
	};
	let helper = PathBuf::from(helper);
	let got = crate::verify::sha256_file(&helper, |_| {})
		.with_context(|| format!("could not read {}", helper.display()))?;
	if !got.eq_ignore_ascii_case(expected) {
		return Err(fail(
			exit::VERIFY,
			format!("{} is not the helper that was named.", helper.display()),
			format!("Its SHA-256 is {got}, not {expected}."),
			"Copy user-processor from the release again and compare with its SHA256SUMS.",
		));
	}
	ui::say("Helper sha256 matches.");
	require_root("install-login-node")?;
	let service = std::env::var("PYP_USER")
		.ok()
		.filter(|v| !v.is_empty())
		.unwrap_or_else(|| "nextpyp".to_string());
	let group = std::env::var("PYP_USERS_GROUP")
		.ok()
		.filter(|v| !v.is_empty())
		.unwrap_or_else(|| "nextpyp-users".to_string());
	for (what, name) in [("PYP_USER", &service), ("PYP_USERS_GROUP", &group)] {
		if !accounts::valid_name(name) {
			return Err(fail(
				exit::USAGE,
				format!("{what} is not a valid name."),
				format!("Got: {name}"),
				"Use the names the web server's install uses.",
			));
		}
	}
	let steps = crate::units::helper_steps(&service, "", &group, &helper, None, &system_paths()?);
	crate::rootsteps::apply(&steps)?;
	ui::ok(&format!(
		"Installed the user-switch helper for {service} on this login node."
	));
	ui::say(&format!(
		"Add each person with: gpasswd -a <user> {group}    (or in the directory, when {group} is a directory group)"
	));
	Ok(exit::OK)
}

pub enum Migrate {
	/// Say what would be done.
	Plan,
	Apply {
		/// Also delete the per-user setuid helpers.
		delete: bool,
	},
	Revert,
}

/// From per-user setuid helpers to the sudo helper. Planned first; applied when asked; the
/// old helpers stay until told otherwise, so the change can be taken back.
pub fn migrate_user_switch(here: &Path, mode: Migrate) -> Result<u8> {
	let tree = Tree::open(here)?;
	let dir = tree.shared.look().join("user-processors");
	let mut users: Vec<String> = fs::read_dir(&dir)
		.map(|d| {
			d.flatten()
				.filter_map(|e| {
					e.file_name()
						.to_string_lossy()
						.strip_prefix("user-processor-")
						.map(str::to_string)
				})
				.collect()
		})
		.unwrap_or_default();
	users.sort();
	let set_switch = |value: &str| {
		crate::config::run(
			&tree.here,
			crate::config::Command::Set {
				key: "web.userSwitch".to_string(),
				value: value.to_string(),
				restart: false,
			},
		)
	};
	match mode {
		Migrate::Revert => {
			if users.is_empty() {
				return Err(fail(
					exit::REFUSED,
					"The setuid helpers are already gone, so the old way cannot be restored.",
					format!("{} holds no user-processor files.", dir.display()),
					"Add each user again with sudo nextpyp user-add after setting web.userSwitch.",
				));
			}
			require_root("migrate-user-switch --revert")?;
			set_switch("setuid")?;
			ui::ok("web.userSwitch is setuid again.");
			Ok(exit::OK)
		}
		Migrate::Plan => {
			ui::say(&format!(
				"Would install the sudo helper and add each linked user to {}:",
				users_group(&tree)
			));
			for user in &users {
				ui::say(&format!("  {user}"));
			}
			let service = site::service_account(&tree).unwrap_or_default();
			let steps = crate::units::helper_steps(
				&service,
				&accounts::passwd(&service)
					.and_then(|a| accounts::primary_group(&a))
					.unwrap_or_default(),
				&users_group(&tree),
				&tree.here.join("user-processor"),
				Some(&tree.local.look().join("sock")),
				&system_paths()?,
			);
			ui::say("Root steps:");
			crate::rootsteps::print(&steps);
			ui::say("Nothing was changed. Run: sudo nextpyp migrate-user-switch --apply");
			Ok(exit::OK)
		}
		Migrate::Apply { delete } => {
			require_root("migrate-user-switch --apply")?;
			let service = site::service_account(&tree).unwrap_or_default();
			let steps = crate::units::helper_steps(
				&service,
				&accounts::passwd(&service)
					.and_then(|a| accounts::primary_group(&a))
					.unwrap_or_default(),
				&users_group(&tree),
				&tree.here.join("user-processor"),
				Some(&tree.local.look().join("sock")),
				&system_paths()?,
			);
			crate::rootsteps::apply(&steps)?;
			set_switch("sudo")?;
			for user in &users {
				user_add(&tree.here, user)?;
			}
			ui::ok("web.userSwitch is sudo. Restart nextPYP for it to take effect.");
			if delete {
				fs::remove_dir_all(&dir).with_context(|| format!("could not remove {}", dir.display()))?;
				fs::create_dir_all(&dir)?;
				ui::say(&format!("Removed the per-user helpers in {}.", dir.display()));
			} else {
				ui::say("The old helpers are still in place. Once jobs run as expected, remove them with: sudo nextpyp migrate-user-switch --apply --delete");
			}
			Ok(exit::OK)
		}
	}
}

/// `nextpyp rprox <domain>` and `nextpyp rprox --remove`: the HTTPS reverse proxy, after the
/// install. It runs the proxy container of the release in use; nothing is downloaded.
pub fn rprox(here: &Path, domain: Option<&str>) -> Result<u8> {
	require_root(if domain.is_some() {
		"rprox <domain>"
	} else {
		"rprox --remove"
	})?;
	let tree = Tree::open(here)?;
	let sys = system_paths()?;
	let unit = sys.unit_dir.join("nextPYP-rprox.service");
	let Some(domain) = domain else {
		let _ = proc::run("systemctl", &["disable", "--now", "nextPYP-rprox"], QUICK);
		let paths = SysPaths::load()?;
		let mut removed = false;
		for dir in [
			paths.get("unit-dir"),
			paths.get("legacy-unit-dir"),
			paths.get("legacy-unit-dir-usr"),
		] {
			removed |= fs::remove_file(dir.join("nextPYP-rprox.service")).is_ok();
		}
		// Copies an older installer put beside the nextpyp command.
		for name in ["nextpyp-startrprox", "nextpyp-stoprprox"] {
			let _ = fs::remove_file(sys.launcher.with_file_name(name));
		}
		let _ = proc::run("systemctl", &["daemon-reload"], QUICK);
		if removed {
			ui::ok("The HTTPS reverse proxy was removed.");
		} else {
			ui::say("No HTTPS reverse proxy was installed.");
		}
		return Ok(exit::OK);
	};
	let domain = check::domain(domain).map_err(|why| {
		fail(
			exit::USAGE,
			crate::wizard::sentence(&why),
			"The proxy needs the public name people will type, such as nextpyp.example.org.",
			"Run: sudo nextpyp rprox <domain>",
		)
	})?;
	let release = tree.here.join(crate::layout::CURRENT);
	for file in ["startrprox", "stoprprox", "reverse-proxy.sif"] {
		if !release.join(file).is_file() {
			return Err(fail(
				exit::PREFLIGHT,
				"The installed release has no reverse proxy.",
				format!("{} is missing.", release.join(file).display()),
				"Upgrade to a release that includes it (nextpyp upgrade <version>), or bring this install to the current layout with ./install --replace.",
			));
		}
	}
	crate::install::domain_note(&domain);
	let mut settings = crate::settings::Settings::default();
	settings.set("PYP_DOMAIN", &domain);
	let mut steps = vec![
		crate::rootsteps::Step::new(
			format!("Install the unit of the HTTPS reverse proxy for {domain}."),
			crate::rootsteps::Action::Write {
				path: unit,
				mode: 0o644,
				content: crate::units::rprox_unit(&tree.here, &domain),
				check: None,
			},
		),
		crate::rootsteps::Step::run(
			"Reload systemd.",
			"systemctl",
			&["daemon-reload"],
			crate::rootsteps::Unless::Never,
		),
		crate::rootsteps::Step::run(
			"Start the HTTPS reverse proxy now and at boot.",
			"systemctl",
			&["enable", "--now", "nextPYP-rprox"],
			crate::rootsteps::Unless::Never,
		),
	];
	steps.extend(crate::install::firewall_steps(&settings));
	crate::rootsteps::apply(&steps)?;
	ui::ok(&format!(
		"The HTTPS reverse proxy is set up for https://{domain}/"
	));
	ui::say("Check it with: sudo systemctl status nextPYP-rprox");
	ui::say("Remove it with: sudo nextpyp rprox --remove");
	Ok(exit::OK)
}

// ---- check, activejobs ----------------------------------------------------------------------------------

/// The checks of `nextpyp check`, without its report: used before a restart.
pub(crate) fn check_quietly(tree: &Tree) -> Result<()> {
	for (what, path) in [
		("Local folder", tree.local.look()),
		("Shared data folder", tree.shared.look()),
		("Config file", tree.config.as_path()),
	] {
		if !path.exists() {
			return Err(fail(
				exit::PREFLIGHT,
				format!("{what} not found: {}", path.display()),
				"The install is not complete, or the path in config.toml is wrong.",
				"Run nextpyp doctor for the details.",
			));
		}
	}
	let problems = crate::config::Doc::parse(&fs::read_to_string(&tree.config)?).validate();
	let serious: Vec<&String> = problems
		.iter()
		.filter(|p| !p.starts_with("unknown key"))
		.collect();
	if !serious.is_empty() {
		for p in &serious {
			ui::warn(p);
		}
		return Err(fail(
			exit::VERIFY,
			"config.toml is not valid.",
			format!("{} problem(s) are listed above.", serious.len()),
			"Fix them with nextpyp config set, or nextpyp config edit.",
		));
	}
	Ok(())
}

pub fn check_install(here: &Path) -> Result<u8> {
	let tree = Tree::open(here)?;
	check_quietly(&tree)?;
	println!("{}", ui::tone(ui::Tone::Good, "nextPYP seems to be fine"));
	println!("  Installation folder: {}", tree.here.display());
	println!("  Local folder: {}", tree.local.look().display());
	println!("  Shared data folder: {}", tree.shared.look().display());
	println!("  Shared exec folder: {}", tree.shared_exec.display());
	println!("  Config file: {}", tree.config.display());
	Ok(exit::OK)
}

pub fn active_jobs(here: &Path) -> Result<u8> {
	let tree = Tree::open(here)?;
	let out = site::cli(&tree.here.join("nextPYP.sif"), &tree.config, "activejobs")?;
	print!("{}", out.stdout_text());
	if !out.success() {
		eprint!("{}", out.stderr_text());
		return Ok(exit::FAILED);
	}
	Ok(exit::OK)
}

// ---- logs -------------------------------------------------------------------------------------------------

pub fn logs(here: &Path, name: &str, follow: bool) -> Result<u8> {
	let tree = Tree::open(here)?;
	let dir = tree.local.look().join("logs");
	if !dir.is_dir() {
		return Err(fail(
			exit::FAILED,
			format!("No log directory at {}", dir.display()),
			"The website has not started here yet, or this account may not read it.",
			"Start nextPYP, or run this as the install owner or with sudo.",
		));
	}
	let path = if name == "init" {
		dir.join("init.log")
	} else {
		dir.join(name)
	};
	ui::say(&format!("Logs: {}", path.display()));
	let journal = || {
		if crate::who::is_root() && proc::available("journalctl") {
			ui::say("systemd:");
			if let Ok(out) = proc::run("journalctl", &["-u", svc::UNIT, "-n", "20", "--no-pager"], QUICK) {
				print!("{}", out.stdout_text());
			}
		}
	};
	if matches!(fsx::look(&path), fsx::Seen::Denied) {
		return Err(fail(
			exit::FAILED,
			format!("Could not read {}", path.display()),
			format!(
				"{} belongs to {}, and this command runs as {}.",
				dir.display(),
				tree::owner_name(&dir).unwrap_or_else(|| "another account".to_string()),
				tree::current_user()
			),
			"Run it with sudo: sudo nextpyp logs",
		));
	}
	if !path.is_file() {
		ui::warn(&format!("No log at {}", path.display()));
		if !follow {
			journal();
		}
		// The default log is simply not there before the first start.
		return Ok(if name == "micromon" && !follow {
			exit::OK
		} else {
			exit::FAILED
		});
	}
	let text = path.to_string_lossy().into_owned();
	if follow {
		use std::os::unix::process::CommandExt;
		let err = std::process::Command::new("tail")
			.args(["-n", "200", "-f", "--", &text])
			.exec();
		return Err(anyhow!("could not run tail: {err}"));
	}
	let out = proc::run("tail", &["-n", "200", "--", &text], QUICK)?;
	print!("{}", redact(&out.stdout_text()));
	journal();
	Ok(exit::OK)
}

// ---- support bundle ---------------------------------------------------------------------------------------

/// Remove what must not leave the machine: passwords in addresses, and the value of any
/// setting whose name says it is a secret.
pub fn redact(text: &str) -> String {
	let mut out = String::with_capacity(text.len());
	for line in text.split_inclusive('\n') {
		let (body, end) = match line.strip_suffix('\n') {
			Some(b) => (b, "\n"),
			None => (line, ""),
		};
		out.push_str(&redact_line(body));
		out.push_str(end);
	}
	out
}

fn redact_line(line: &str) -> String {
	// scheme://user:password@host
	let mut text = String::new();
	let mut rest = line;
	while let Some(at) = rest.find("://") {
		let after = &rest[at + 3..];
		let stop = after
			.find(|c: char| c == '/' || c.is_whitespace())
			.unwrap_or(after.len());
		let authority = &after[..stop];
		text.push_str(&rest[..at + 3]);
		match authority.rfind('@') {
			Some(split) if authority[..split].contains(':') => {
				text.push_str("(redacted)@");
				text.push_str(&authority[split + 1..]);
			}
			_ => text.push_str(authority),
		}
		rest = &after[stop..];
	}
	text.push_str(rest);
	// key = value, where the key names a secret.
	if let Some((key, _)) = text.split_once('=') {
		let name = key
			.trim()
			.rsplit(|c: char| !(c.is_ascii_alphanumeric() || c == '_' || c == '.' || c == '-'))
			.next()
			.unwrap_or("")
			.to_ascii_lowercase();
		let secret = !name.ends_with("length")
			&& (["password", "secret", "token"].iter().any(|p| name.contains(p))
				|| matches!(name.as_str(), "sendmail" | "http_proxy" | "https_proxy"));
		if secret && !name.is_empty() {
			return format!("{}= \"(redacted)\"", key);
		}
	}
	text
}

fn tail_of(path: &Path, lines: usize) -> String {
	let text = String::from_utf8_lossy(&fs::read(path).unwrap_or_default()).into_owned();
	let all: Vec<&str> = text.lines().collect();
	let from = all.len().saturating_sub(lines);
	let mut out = all[from..].join("\n");
	out.push('\n');
	redact(&out)
}

pub fn support_bundle(here: &Path) -> Result<u8> {
	let tree = Tree::open(here)?;
	let stamp = svc::utc_now().replace([':', '-'], "");
	let work = tree.here.join(format!(".support.{}", std::process::id()));
	let bundle = work.join("bundle");
	fs::create_dir_all(bundle.join("logs")).with_context(|| {
		format!(
			"could not write in {}; run this as the install owner",
			tree.here.display()
		)
	})?;
	fsx::set_mode(&work, 0o700)?;
	let result = (|| -> Result<PathBuf> {
		let put = |name: &str, text: String| fsx::write_atomic(&bundle.join(name), text.as_bytes(), 0o600);
		if let Ok(text) = fs::read_to_string(tree.here.join("installed.toml")) {
			put("installed.toml", text)?;
		}
		put("doctor.txt", doctor::report(&tree).text(true))?;
		if let Ok(text) = fs::read_to_string(&tree.config) {
			put("config.toml", redact(&text))?;
		}
		if let Ok(text) = fs::read_to_string(tree.here.join("install.env")) {
			put("install.env", redact(&text))?;
		}
		let mut host = String::from("os-release:\n");
		host.push_str(
			&fs::read_to_string(SysPaths::load()?.get("os-release"))
				.unwrap_or_else(|_| "(unavailable)\n".to_string()),
		);
		host.push_str("\napptainer:\n");
		host.push_str(
			&proc::run("apptainer", &["--version"], QUICK)
				.map(|o| o.stdout_text())
				.unwrap_or_else(|_| "(not installed)\n".to_string()),
		);
		host.push_str("\ndisk:\n");
		for path in [&tree.here, tree.local.look(), &tree.containers] {
			if let Some((total, free)) = check::space_kib(path) {
				host.push_str(&format!(
					"{}  {} in total, {} free\n",
					path.display(),
					ui::human_bytes(total * 1024),
					ui::human_bytes(free * 1024)
				));
			}
		}
		put("host.txt", host)?;
		let mut backups = String::new();
		for dir in [tree.local.look(), &tree.shared_exec] {
			if let Ok(entries) = fs::read_dir(dir) {
				for entry in entries.flatten() {
					let name = entry.file_name().to_string_lossy().into_owned();
					if name.starts_with("db.previous-")
						|| name.starts_with("db.failed-")
						|| name.starts_with("db.manual-")
						|| name.starts_with("config.toml.bak-")
					{
						backups.push_str(&format!("{name}\n"));
					}
				}
			}
		}
		put("backups.txt", backups)?;
		// The three newest transcripts of install and upgrade, and the tail of every log of
		// the website.
		let mut transcripts: Vec<PathBuf> = fs::read_dir(tree.here.join("logs"))
			.map(|d| d.flatten().map(|e| e.path()).filter(|p| p.is_file()).collect())
			.unwrap_or_default();
		transcripts.sort();
		for path in transcripts.iter().rev().take(3) {
			let name = format!(
				"logs/install-{}",
				path.file_name().unwrap_or_default().to_string_lossy()
			);
			put(&name, tail_of(path, 2000))?;
		}
		let website_logs = tree.local.look().join("logs");
		match fs::read_dir(&website_logs) {
			Err(err) if err.kind() != std::io::ErrorKind::NotFound => {
				let note = format!(
					"The website logs in {} could not be read as {} ({err}). Make the bundle with sudo to include them.\n",
					website_logs.display(),
					tree::current_user()
				);
				ui::warn(note.trim_end());
				put("logs/website-NOT-INCLUDED.txt", note)?;
			}
			_ => {}
		}
		if let Ok(entries) = fs::read_dir(&website_logs) {
			for entry in entries.flatten() {
				if entry.path().is_file() {
					let name = format!("logs/website-{}", entry.file_name().to_string_lossy());
					put(&name, tail_of(&entry.path(), 2000))?;
				}
			}
		}
		if proc::available("systemctl") {
			let mut units = String::new();
			for unit in ["nextPYP", "nextPYP-fetch", "nextPYP-rprox"] {
				units.push_str(&format!("===== {unit} =====\n"));
				if let Ok(out) = proc::run("systemctl", &["status", "--no-pager", unit], QUICK) {
					units.push_str(&redact(&out.stdout_text()));
				}
				units.push('\n');
			}
			put("units.txt", units)?;
		}
		if crate::who::is_root() && proc::available("journalctl") {
			if let Ok(out) = proc::run("journalctl", &["-u", svc::UNIT, "-n", "200", "--no-pager"], QUICK) {
				put("journal.txt", redact(&out.stdout_text()))?;
			}
		}
		ui::say("The bundle will contain:");
		let mut names = crate::layout::list_files(&bundle)?;
		names.sort();
		for name in names {
			ui::say(&format!("  {name}"));
		}
		ui::say("Database backups and previous config files are listed in backups.txt and are not included.");
		let out = tree.here.join(format!("support-{stamp}.tar.gz"));
		let tar = proc::run(
			"tar",
			&[
				"-C",
				&work.to_string_lossy(),
				"-czf",
				&out.to_string_lossy(),
				"bundle",
			],
			Duration::from_secs(600),
		)?;
		if !tar.success() {
			return Err(anyhow!("tar failed: {}", tar.tail(2)));
		}
		fsx::set_mode(&out, 0o600)?;
		Ok(out)
	})();
	let _ = fs::remove_dir_all(&work);
	let out = result?;
	ui::say("Review the archive before you send it. It is not uploaded.");
	ui::ok(&format!("Wrote {}", out.display()));
	Ok(exit::OK)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn secrets_do_not_leave_the_machine() {
		let text = "https_proxy=http://me:hunter2@proxy.example.org:3128/\nsmtpPassword = 'hunter2'\n  sendmail = \"/usr/sbin/sendmail -t\"\nminPasswordLength = 12\nauth = \"login\"\nGET http://user:pw@host/path and https://plain.example.org/x\n";
		let out = redact(text);
		assert!(!out.contains("hunter2"), "{out}");
		assert!(!out.contains("user:pw"), "{out}");
		assert!(out.contains("https_proxy= \"(redacted)\"\n"), "{out}");
		assert!(out.contains("smtpPassword = \"(redacted)\"\n"), "{out}");
		assert!(out.contains("  sendmail = \"(redacted)\"\n"), "{out}");
		assert!(out.contains("minPasswordLength = 12\n"));
		assert!(out.contains("auth = \"login\"\n"));
		assert!(
			out.contains("http://(redacted)@host/path and https://plain.example.org/x\n"),
			"{out}"
		);
		assert_eq!(redact("no newline at the end"), "no newline at the end");
		assert_eq!(
			redact("url http://host:8080/ has a port, not a password"),
			"url http://host:8080/ has a port, not a password"
		);
	}

	#[test]
	fn a_linked_user_must_be_a_plain_login() {
		assert!(linked_user("").is_err());
		assert!(linked_user("root").is_err());
		assert!(linked_user("a b").is_err());
		assert!(linked_user("-u").is_err());
	}
}
