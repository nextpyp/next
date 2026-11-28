//! `nextpyp install`: a fresh install, or the replacement of the program files of an old one.
//!
//! The order is fixed and each phase is an "ensure": it looks at what is there and does what
//! is missing, so the same command can be run again after any failure.
//!
//!   entry         what is in this directory already; the setup questions
//!   preflight     every setting checked, every problem reported in one pass; nothing changed
//!   begin         accounts and the install directory (root), the lock, the transcript, the
//!                 intent record that says "this half-built tree is this installer's"
//!   directories   local, shared, sharedExec, scratch, with their owners
//!   release       program files, verified against the signed manifest, sealed
//!   configuration config.toml (only when there is none), install.env
//!   activate      `current`, launchers, the version record; then units, sudoers, and last
//!                 the /opt/nextpyp link
//!   start         the service, and separately whether the website answers
//!   container     the compute container, now or in the background
//!
//! Root work goes through the root side of the process (see actor.rs) as fixed verbs; the
//! files of the install are written by the account that owns them.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{anyhow, Context as _, Result};

use crate::accounts::{self, Kind};
use crate::actor::{self, Verb};
use crate::check::{self, Role};
use crate::config;
use crate::container::{self, Store};
use crate::failure::{exit, Failure};
use crate::fsx;
use crate::hooks;
use crate::jobs;
use crate::layout;
use crate::lock;
use crate::paths::SysPaths;
use crate::proc;
use crate::release::Source;
use crate::rootsteps::{self, Action, Step, Unless};
use crate::settings::{self, Settings};
use crate::svc::{self, Backend, Service};
use crate::timings::{self, Timing};
use crate::tree::{self, Tree};
use crate::txn::{self, Phase, Record};
use crate::ui;
use crate::units::{self, Facts, SystemPaths};
use crate::upgrade::{self, InstallLock};
use crate::wizard::{self, Prompter};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
	Install,
	Check,
	DryRun,
	PrintRootSteps,
}

pub struct Options {
	pub here: Option<PathBuf>,
	pub version: String,
	pub mode: Mode,
	pub replace: bool,
	pub interactive: bool,
	pub non_interactive: bool,
	pub yes: bool,
}

/// A directory the install needs, with who must own it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DirSpec {
	pub path: PathBuf,
	pub owner: String,
	pub group: String,
	pub mode: Option<u32>,
}

pub struct Plan {
	pub facts: Facts,
	pub settings: Settings,
	pub root: bool,
	pub cluster: bool,
	pub storage: Option<PathBuf>,
	pub binds: Vec<PathBuf>,
	pub host: Option<String>,
	/// No config.toml yet: this install writes one.
	pub fresh_config: bool,
	pub config: PathBuf,
	pub backend: Backend,
	/// Start the website at the end.
	pub start: bool,
	pub background: bool,
	pub dirs: Vec<DirSpec>,
	pub sys: SystemPaths,
	/// A tree that already has program files: they are replaced through an upgrade.
	pub replace: bool,
}

fn fail(code: u8, what: impl Into<String>, why: impl Into<String>, fix: impl Into<String>) -> anyhow::Error {
	Failure::new(code, what, why, fix).into()
}

// ---- what is here already -----------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Existing {
	/// Nothing of nextPYP, or only data folders (which a new install adopts).
	Fresh,
	/// An install this program began and did not finish.
	Unfinished,
	/// A complete install with a version record.
	Installed,
	/// Program files from before the version record existed.
	Older,
}

fn intent_path(here: &Path) -> PathBuf {
	layout::state_dir(here).join("intent")
}

pub fn existing(here: &Path) -> Existing {
	if intent_path(here).is_file() {
		return Existing::Unfinished;
	}
	if here.join("installed.toml").is_file() {
		return Existing::Installed;
	}
	let program = ["nextPYP.sif", "nextpyp", "host-processor", "user-processor"]
		.iter()
		.any(|n| fs::symlink_metadata(here.join(n)).is_ok());
	if program {
		Existing::Older
	} else {
		Existing::Fresh
	}
}

/// A package owns /usr/bin/nextpyp on this machine: the script installer must not replace it.
fn refuse_package_host() -> Result<()> {
	let limit = Duration::from_secs(20);
	let owned = |tool: &str, args: &[&str]| {
		proc::available(tool) && proc::run(tool, args, limit).map(|o| o.success()).unwrap_or(false)
	};
	let by = if owned("rpm", &["-q", "nextpyp"]) {
		"dnf upgrade nextpyp"
	} else if owned("dpkg", &["-s", "nextpyp"]) {
		"apt install nextpyp"
	} else {
		return Ok(());
	};
	Err(fail(
		exit::REFUSED,
		"This host installed nextPYP from a package.",
		"The package owns the nextpyp command and the systemd units.",
		format!("Use: {by}"),
	))
}

// ---- --check ------------------------------------------------------------------------------------

fn apparmor_hint() {
	let restricted = fs::read_to_string("/proc/sys/kernel/apparmor_restrict_unprivileged_userns")
		.map(|t| t.trim() == "1")
		.unwrap_or(false);
	if restricted && !Path::new("/etc/apparmor.d/apptainer").is_file() {
		ui::warn(
			"AppArmor restricts unprivileged user namespaces, and /etc/apparmor.d/apptainer is missing.",
		);
		ui::say("Apptainer can fail with 'Permission denied' until that profile exists.");
		ui::say("Create /etc/apparmor.d/apptainer, then run: systemctl reload apparmor");
		ui::say("https://nextpyp.app/docs/help/troubleshooting.html");
	}
}

fn require_arch() -> Result<()> {
	let arch = proc::run("uname", &["-m"], Duration::from_secs(10))
		.map(|o| o.stdout_text().trim().to_string())
		.unwrap_or_default();
	if arch.is_empty() || arch == "x86_64" {
		return Ok(());
	}
	Err(fail(
		exit::PREFLIGHT,
		format!("This machine is {arch}."),
		"nextPYP's containers are built for x86_64 only.",
		"Install on an x86_64 machine.",
	))
}

fn require_apptainer() -> Result<()> {
	if !proc::available("apptainer") {
		return Err(fail(
			exit::PREFLIGHT,
			"Apptainer is not installed.",
			"nextPYP runs inside an Apptainer container.",
			"Re-run ./install with PYP_INSTALL_DEPS=true, or install Apptainer first.",
		));
	}
	let out = proc::run("apptainer", &["--version"], Duration::from_secs(30))?;
	if !out.success() {
		return Err(fail(
			exit::PREFLIGHT,
			"Apptainer is installed, but it does not run.",
			{
				let tail = out.tail(2);
				if tail.is_empty() {
					"apptainer --version failed and printed nothing.".to_string()
				} else {
					tail
				}
			},
			"Reinstall Apptainer, then run apptainer --version as the account that will use nextPYP.",
		));
	}
	// The website does not run as root: its account must be able to read Apptainer's
	// configuration too.
	if hooks::real_euid() == 0 {
		use std::os::unix::fs::MetadataExt;
		let conf = Path::new("/etc/apptainer/apptainer.conf");
		let dir_open = fs::metadata("/etc/apptainer")
			.map(|m| m.mode() & 0o001 != 0)
			.unwrap_or(true);
		let conf_open = fs::metadata(conf).map(|m| m.mode() & 0o004 != 0).unwrap_or(true);
		if !dir_open || !conf_open {
			return Err(fail(
				exit::PREFLIGHT,
				"Apptainer runs as root, but its configuration is not readable by other accounts.",
				"/etc/apptainer must be searchable and /etc/apptainer/apptainer.conf readable by the account that runs nextPYP.",
				"chmod 755 /etc/apptainer && chmod 644 /etc/apptainer/apptainer.conf, then run ./install again.",
			));
		}
	}
	ui::say(&format!(
		"Apptainer: {}",
		out.stdout_text().lines().next().unwrap_or("").trim()
	));
	Ok(())
}

fn require_downloader() -> Result<()> {
	if std::env::var_os("PYP_DIST").is_some_and(|v| !v.is_empty())
		|| proc::available("curl")
		|| proc::available("wget")
	{
		return Ok(());
	}
	Err(fail(
		exit::PREFLIGHT,
		"Neither curl nor wget is installed.",
		"The installer downloads the release with one of them.",
		"Install wget, or re-run ./install with PYP_INSTALL_DEPS=true.",
	))
}

fn check_machine() -> Result<u8> {
	apparmor_hint();
	if crate::who::is_root() {
		ui::say("sudo: not required (this command is already root).");
	} else if !proc::available("sudo") {
		ui::warn("sudo is not installed. A system install needs root; log in as root with su -, or install in user mode.");
	} else if proc::run("sudo", &["-n", "true"], Duration::from_secs(20))
		.map(|o| o.success())
		.unwrap_or(false)
	{
		ui::say("sudo: ready");
	} else {
		ui::warn("sudo needs a password, or this account is not allowed to use it.");
		ui::say("A system install is started with: sudo ./install. Without root, ./install makes a user-mode install.");
	}
	require_arch()?;
	require_apptainer()?;
	require_downloader()?;
	if !proc::available("systemctl") {
		ui::warn("systemctl was not found. nextPYP can still be started by hand.");
	}
	ui::ok("Preflight passed. Nothing was changed.");
	Ok(exit::OK)
}

/// The program that is running must be the one the release's signed manifest lists. The
/// bootstrap checked it against a hash stamped into the bootstrap; this ties both to the
/// release key, before anything is changed.
pub(crate) fn verify_self(version: &str) -> Result<()> {
	let source = Source::for_version(version);
	let client = match &source {
		Source::Http { .. } => Some(crate::net::Client::detect()?),
		Source::Dist { .. } => None,
	};
	let release = crate::release::Release::load(version, source, client.as_ref())?;
	let Some(expected) = release.manifest.hash_of(CORE_NAME) else {
		return Ok(());
	};
	let exe = std::env::current_exe().context("could not find this program's own file")?;
	let mine = crate::verify::sha256_file(&exe, |_| {})?;
	if mine != expected {
		return Err(fail(
			exit::VERIFY,
			format!("This installer program is not the one of release {version}."),
			format!(
				"The signed manifest lists {CORE_NAME} with SHA-256 {expected}; the program running has {mine}."
			),
			"Download ./install again from the release, and do not mix the files of two releases.",
		));
	}
	Ok(())
}

/// The name of this program inside a release.
pub const CORE_NAME: &str = "lib/nextpyp-core";

// ---- the plan -----------------------------------------------------------------------------------

/// A folder a previous run left a name for in the install directory: a link, or the folder.
fn previous(here: &Path, name: &str) -> Option<PathBuf> {
	let path = here.join(name);
	if let Ok(target) = fs::read_link(&path) {
		return Some(if target.is_absolute() {
			target
		} else {
			here.join(target)
		});
	}
	path.is_dir().then_some(path)
}

fn system_paths() -> Result<SystemPaths> {
	let p = SysPaths::load()?;
	let mut launcher = p.get("launcher");
	// /usr/bin is read-only on image-based systems; /usr/local/bin is the place then.
	let bin = fsx::parent(&launcher).to_path_buf();
	let read_only = check::mount_of(&check::mounts(), &bin)
		.is_some_and(|m| m.options.split(',').any(|o| o == "ro"))
		&& p.sysroot().is_none();
	if read_only {
		launcher = p.get("launcher-fallback");
	}
	Ok(SystemPaths {
		host_processor: launcher.with_file_name("nextpyp-host-processor"),
		launcher,
		unit_dir: p.get("unit-dir"),
		sudoers: p.get("sudoers"),
		helper: p.get("user-switch-helper"),
		logrotate: p.get("logrotate"),
		install_link: p.get("install-link"),
	})
}

/// Work the settings out into a plan. Every problem is collected, so one run reports them all.
pub fn plan(
	settings: &Settings,
	here: &Path,
	version: &str,
	kind: Existing,
) -> std::result::Result<Plan, Vec<String>> {
	let mut problems: Vec<String> = Vec::new();
	let mut s = settings.clone();
	let root = crate::who::is_root();
	let me = accounts::me();
	let sys = match system_paths() {
		Ok(sys) => sys,
		Err(err) => return Err(vec![err.to_string()]),
	};
	let replace = matches!(kind, Existing::Installed | Existing::Older);
	let old = if replace { Tree::open(here).ok() } else { None };

	// ---- accounts ------------------------------------------------------------------------
	let owner = if !root {
		me.clone()
	} else if let Some(admin) = std::env::var("SUDO_USER")
		.ok()
		.filter(|u| !u.is_empty() && u != "root")
		.or_else(|| Some(s.get("PYP_ADMIN").to_string()).filter(|u| !u.is_empty()))
	{
		match check::account_name(&admin, "an account") {
			Ok(name) if accounts::passwd(&name).is_some() => name,
			Ok(name) => {
				problems.push(format!(
					"PYP_ADMIN: {name} is not an account on this machine. Name the everyday login that should own the program files."
				));
				name
			}
			Err(why) => {
				problems.push(format!("PYP_ADMIN: {why}."));
				admin
			}
		}
	} else if s.is_true("PYP_ALLOW_ROOT_OWNER") {
		"root".to_string()
	} else {
		problems.push(
			"This install is running as root, and no everyday login was named. Program files should belong to an administrator, not to root. Re-run with PYP_ADMIN=<login>, or with PYP_ALLOW_ROOT_OWNER=true to keep root ownership."
				.to_string(),
		);
		"root".to_string()
	};
	let existing_shared = previous(here, "shared").or_else(|| {
		old.as_ref()
			.map(|t| t.shared.look().to_path_buf())
			.filter(|p| p.is_dir())
	});
	let service = if !root {
		me.clone()
	} else if s.has("PYP_USER") {
		match check::account_name(s.get("PYP_USER"), "an account") {
			Ok(name) => name,
			Err(why) => {
				problems.push(format!("PYP_USER: {why}."));
				s.get("PYP_USER").to_string()
			}
		}
	} else if let Some(found) = existing_shared.as_deref().and_then(tree::owner_name) {
		ui::say(&format!("Found existing nextPYP service account {found}"));
		found
	} else if s.is_true("PYP_CREATE") {
		"nextpyp".to_string()
	} else {
		problems.push(
			"PYP_USER: no service account was named. Re-run with PYP_USER=nextpyp, or with PYP_CREATE=true to create that account."
				.to_string(),
		);
		"nextpyp".to_string()
	};
	if root && accounts::valid_name(&service) && !replace {
		let account = accounts::passwd(&service);
		match accounts::kind(&service) {
			Kind::Missing | Kind::Service => {}
			_ if wizard::login_service_allowed(&s) => {}
			Kind::SystemLogin => problems.push(format!(
				"PYP_USER: {service} is a system account (uid {}) but it can log in. A local service account uses nologin or false. Choose another name, or set PYP_ALLOW_LOGIN_SERVICE=true (or PYP_PROFILE=cluster for a directory account).",
				account.map(|a| a.uid).unwrap_or(0)
			)),
			_ => problems.push(format!(
				"PYP_USER: {service} is a normal login (uid {}). A workstation service account should be a system account that cannot log in. On a cluster set PYP_PROFILE=cluster, or set PYP_ALLOW_LOGIN_SERVICE=true.",
				account.map(|a| a.uid).unwrap_or(0)
			)),
		}
	}
	let group = if s.has("PYP_GROUP") {
		match check::account_name(s.get("PYP_GROUP"), "a group") {
			Ok(name) => name,
			Err(why) => {
				problems.push(format!("PYP_GROUP: {why}."));
				s.get("PYP_GROUP").to_string()
			}
		}
	} else {
		accounts::passwd(&service)
			.and_then(|a| accounts::primary_group(&a))
			.unwrap_or_else(|| service.clone())
	};
	for (key, what) in [("PYP_ADMIN_GROUP", "a group"), ("PYP_USERS_GROUP", "a group")] {
		if s.has(key) {
			if let Err(why) = check::account_name(s.get(key), what) {
				problems.push(format!("{key}: {why}."));
			}
		}
	}

	// ---- folders -------------------------------------------------------------------------
	let ctx = wizard::context_for(if root { &service } else { "" }, s.is_true("PYP_CREATE"));
	let dir = |key: &str, role: Role, raw: &str, problems: &mut Vec<String>| -> PathBuf {
		match check::directory(role, raw, &ctx) {
			Ok(path) => path,
			Err(why) => {
				problems.push(format!("{key}: {}", wizard::sentence(&why)));
				PathBuf::from(raw)
			}
		}
	};
	if !root
		&& !s.has("PYP_STORAGE")
		&& kind == Existing::Fresh
		&& previous(here, "local").is_none()
		&& !s.has("PYP_LOCAL")
	{
		// A fresh install without root keeps everything in its own directory.
		s.set("PYP_STORAGE", &here.display().to_string());
		s.set("PYP_CREATE", "true");
	}
	let storage = if s.has("PYP_STORAGE") && !replace {
		let raw = s.get("PYP_STORAGE").to_string();
		let before = problems.len();
		let path = if Path::new(&raw) == here {
			here.to_path_buf()
		} else {
			dir("PYP_STORAGE", Role::Storage, &raw, &mut problems)
		};
		// A path that is wrong in itself is not also measured.
		if !s.is_true("PYP_STORAGE_OK") && path != here && problems.len() == before {
			if let Some(small) = check::too_small(Role::Storage, &path) {
				problems.push(format!(
					"PYP_STORAGE: {small}. Choose a larger filesystem, or set PYP_STORAGE_OK=true to install there anyway."
				));
			}
		}
		Some(path)
	} else {
		None
	};
	let under = |name: &str| storage.as_ref().map(|s| s.join(name));
	let pick = |key: &str,
	            role: Role,
	            name: &str,
	            link: &str,
	            required: &str,
	            problems: &mut Vec<String>|
	 -> PathBuf {
		if let Some(t) = &old {
			return match name {
				"local" => t.local.look().to_path_buf(),
				"shared" => t.shared.look().to_path_buf(),
				_ => t.shared_exec.clone(),
			};
		}
		if s.has(key) && s.was_given(key) || (s.has(key) && storage.is_none()) {
			return dir(key, role, s.get(key), problems);
		}
		if let Some(path) = under(name) {
			return path;
		}
		if let Some(path) = previous(here, link) {
			ui::say(&format!(
				"Found the previous {} at {}",
				role.label(),
				path.display()
			));
			return path;
		}
		if !required.is_empty() {
			problems.push(required.to_string());
		}
		here.join(link)
	};
	let local = pick("PYP_LOCAL", Role::Local, "local", "local", "", &mut problems);
	let shared = pick(
		"PYP_SHARED_DATA",
		Role::SharedData,
		"shared",
		"shared",
		"PYP_STORAGE (for a workstation) or PYP_SHARED_DATA (for a cluster) is required: the installer needs to know where the data goes.",
		&mut problems,
	);
	let shared_exec = pick(
		"PYP_SHARED_EXEC",
		Role::SharedExec,
		"sharedExec",
		"sharedExec",
		if root {
			"PYP_SHARED_EXEC is required on a cluster: the folder for programs shared with the compute nodes."
		} else {
			""
		},
		&mut problems,
	);
	if old.is_none()
		&& storage.is_none()
		&& local == here.join("local")
		&& !local.exists()
		&& !s.is_true("PYP_HERE_OK")
	{
		if let Some(small) = check::too_small(Role::Install, here) {
			problems.push(format!(
				"PYP_LOCAL: {small}. Set PYP_LOCAL to a folder with more room, or PYP_HERE_OK=true to install here anyway."
			));
		}
	}
	let config = shared_exec.join("config.toml");
	let fresh_config = !config.is_file() && !here.join("config.toml").is_file();
	// A configuration that is already there (data moved from another machine, an install
	// being repeated) must name the folders this install is being set up with: the website
	// reads them from config.toml, and the commands from the record this installer writes.
	if !fresh_config && old.is_none() {
		let text = fs::read_to_string(&config)
			.or_else(|_| fs::read_to_string(here.join("config.toml")))
			.unwrap_or_default();
		for (key, setting, planned) in [
			("localDir", "PYP_LOCAL", &local),
			("sharedDir", "PYP_SHARED_DATA", &shared),
			("sharedExecDir", "PYP_SHARED_EXEC", &shared_exec),
		] {
			if let Some(named) = tree::web_get(&text, key).filter(|v| !v.is_empty()) {
				let same = Path::new(&named) == planned.as_path()
					|| fs::canonicalize(&named).ok() == fs::canonicalize(planned).ok();
				if !same {
					problems.push(format!(
						"{setting}: the existing config.toml names {named} as web.{key}, but this install is being set up with {}. Edit config.toml, or give the folder it names.",
						planned.display()
					));
				}
			}
		}
	}
	let scratch = if s.has("PYP_SCRATCH") && (s.was_given("PYP_SCRATCH") || storage.is_none()) {
		dir("PYP_SCRATCH", Role::Scratch, s.get("PYP_SCRATCH"), &mut problems)
	} else if let Some(path) = under("scratch") {
		path
	} else {
		if fresh_config {
			problems.push(
				"PYP_SCRATCH is required: fast temporary storage that exists on every compute node."
					.to_string(),
			);
		}
		PathBuf::from("/scratch/nextpyp")
	};

	// ---- the website ---------------------------------------------------------------------
	let binds = match check::binds(s.get("PYP_BINDS")) {
		Ok(list) => list,
		Err(why) => {
			problems.push(format!("PYP_BINDS: {}", wizard::sentence(&why)));
			Vec::new()
		}
	};
	for (key, allowed) in [
		("PYP_AUTH", &["none", "login", "reverse-proxy"][..]),
		("PYP_FETCH", &["wait", "background"][..]),
		("PYP_PROFILE", &["workstation", "cluster"][..]),
		("PYP_USER_SWITCH", &["sudo", "setuid"][..]),
	] {
		if s.has(key) {
			if let Err(why) = check::one_of(s.get(key), allowed, key) {
				problems.push(format!("{key}: {}", wizard::sentence(&why)));
			}
		}
	}
	for (key, checker) in [
		(
			"PYP_WEBHOST",
			check::url as fn(&str) -> std::result::Result<String, String>,
		),
		("PYP_DOMAIN", check::domain),
		("PYP_SLURM_HOST", check::host),
		("PYP_HOST", check::host),
	] {
		if s.has(key) {
			if let Err(why) = checker(s.get(key)) {
				problems.push(format!("{key}: {}", wizard::sentence(&why)));
			}
		}
	}
	if s.has("PYP_SLURM_PATH") {
		if let Err(why) = check::directory(Role::Remote, s.get("PYP_SLURM_PATH"), &ctx) {
			problems.push(format!("PYP_SLURM_PATH: {}", wizard::sentence(&why)));
		}
	}
	let host = if fresh_config {
		match units::web_host(&s) {
			Ok(host) => host,
			Err((what, why, fix)) => {
				problems.push(format!("{what} {why} {fix}"));
				None
			}
		}
	} else {
		None
	};

	// ---- how it runs -----------------------------------------------------------------------
	let cluster = wizard::is_cluster(&s);
	let (backend, start) = if root {
		(Backend::Systemd, !s.is_false("PYP_USER_SERVICE"))
	} else if s.is_true("PYP_USER_SERVICE") {
		(Backend::User, true)
	} else {
		(Backend::Direct, false)
	};
	let from_local_copy = std::env::var_os("PYP_DIST").is_some_and(|v| !v.is_empty());
	let background = match s.get("PYP_FETCH") {
		// A local copy of the release is copied now: a service started later would not
		// know where that folder is, and PYP_DIST is not recorded.
		_ if from_local_copy => false,
		"background" => true,
		"wait" => false,
		// An existing tree already has a website to keep answering; a scripted fresh
		// install expects the container to be there when the installer exits.
		_ => kind != Existing::Fresh || local.is_dir(),
	};
	if root {
		if let Some(owner_of_here) = tree::owner_name(here) {
			if owner_of_here != "root" && owner_of_here != owner && here.is_dir() {
				problems.push(format!(
					"The install directory {} is owned by {owner_of_here}, but it should be owned by root or the administrator {owner}.",
					here.display()
				));
			}
		}
	}

	// ---- the folders to make ---------------------------------------------------------------
	let private_group = if accounts::group(&service).is_some() {
		service.clone()
	} else {
		group.clone()
	};
	let d = |path: PathBuf, owner: &str, group: &str, mode: Option<u32>| DirSpec {
		path,
		owner: owner.to_string(),
		group: group.to_string(),
		mode,
	};
	let mut dirs = Vec::new();
	if !replace {
		if storage.is_some() || !local.exists() {
			dirs.push(d(local.clone(), &service, &group, Some(0o2755)));
		}
		if storage.is_some() || !shared.exists() {
			dirs.push(d(shared.clone(), &service, &group, Some(0o2755)));
		}
		if storage.is_some() || !shared_exec.exists() {
			dirs.push(d(shared_exec.clone(), &owner, "", Some(0o2755)));
		}
		if storage.is_some() {
			dirs.push(d(scratch.clone(), &service, &group, Some(0o2755)));
		}
		dirs.push(d(local.join("containers"), &service, &group, None));
		dirs.push(d(local.join("logs"), &service, &group, Some(0o750)));
		dirs.push(d(local.join("db"), &service, &group, None));
		dirs.push(d(local.join("sock"), &service, &group, Some(0o1777)));
		dirs.push(d(shared.join("batch"), &service, &group, Some(0o1777)));
		dirs.push(d(shared.join("log"), &service, &group, Some(0o1777)));
		dirs.push(d(shared.join("users"), &service, &group, None));
		dirs.push(d(shared.join("os-users"), &service, &group, Some(0o1777)));
		dirs.push(d(shared.join("sessions"), &service, &group, None));
		dirs.push(d(shared.join("groups"), &service, &group, None));
		// Per-user helpers inherit this folder's group. It must be the website's private
		// group, never a lab group that ordinary users are in.
		dirs.push(d(
			shared.join("user-processors"),
			&service,
			&private_group,
			Some(0o1777),
		));
		dirs.push(d(shared_exec.join("containers"), &owner, "", None));
	}
	let service_home = accounts::passwd(&service).map(|a| a.home);

	if !problems.is_empty() {
		return Err(problems);
	}
	Ok(Plan {
		facts: Facts {
			here: here.to_path_buf(),
			version: version.to_string(),
			owner,
			service,
			group,
			local,
			shared,
			shared_exec,
			scratch,
			service_home,
			launcher: if root {
				sys.launcher.clone()
			} else {
				here.join("nextpyp")
			},
		},
		settings: s,
		root,
		cluster,
		storage,
		binds,
		host,
		fresh_config,
		config,
		backend,
		start,
		background,
		dirs,
		sys,
		replace,
	})
}

fn describe(plan: &Plan) {
	let f = &plan.facts;
	if plan.root {
		ui::say(&format!(
			"System install: program files belong to {}, the website runs as {} (group {}).",
			f.owner, f.service, f.group
		));
	} else {
		ui::say(&format!(
			"User-mode install: everything belongs to {}, and nothing outside this directory is changed.",
			f.owner
		));
	}
	if plan.cluster {
		ui::say("Cluster install: jobs are submitted to SLURM.");
	}
	if check::fstype(&f.local).is_some_and(|t| check::network_fs(&t)) {
		ui::warn(&format!(
			"{} is on a network filesystem. The database and the sockets in it work best on a local disk; set PYP_LOCAL to one if the website is slow or loses its database connection.",
			f.local.display()
		));
	}
	if plan.root && plan.settings.has("PYP_DOMAIN") {
		domain_note(plan.settings.get("PYP_DOMAIN"));
	}
	ui::detail(&format!("local: {}", f.local.display()), true);
	ui::detail(&format!("shared: {}", f.shared.display()), true);
	ui::detail(&format!("shared programs: {}", f.shared_exec.display()), true);
	if plan.fresh_config {
		ui::detail(&format!("scratch: {}", f.scratch.display()), true);
	}
}

/// The proxy gets its certificate from a public authority, which must reach this machine by
/// that name on port 80. A name that does not resolve, or resolves to a private address,
/// cannot work; said now, not found in the proxy's log later.
pub(crate) fn domain_note(domain: &str) {
	if let Some(problem) = domain_problem(domain) {
		ui::warn(&problem);
	}
}

/// What is wrong with a domain name for a public certificate, if anything.
pub(crate) fn domain_problem(domain: &str) -> Option<String> {
	let out = proc::run("getent", &["hosts", domain], Duration::from_secs(20)).ok()?;
	let address = out
		.stdout_text()
		.split_whitespace()
		.next()
		.unwrap_or("")
		.to_string();
	if !out.success() || address.is_empty() {
		return Some(format!(
			"{domain} does not resolve. The HTTPS proxy cannot get a certificate until it does; create the DNS record, then run: sudo systemctl restart nextPYP-rprox"
		));
	}
	let private = address.starts_with("10.")
		|| address.starts_with("192.168.")
		|| address.starts_with("127.")
		|| address.starts_with("169.254.")
		|| address
			.strip_prefix("172.")
			.and_then(|rest| rest.split('.').next())
			.and_then(|n| n.parse::<u8>().ok())
			.is_some_and(|n| (16..=31).contains(&n))
		|| address == "::1"
		|| address.starts_with("fc")
		|| address.starts_with("fd")
		|| address.starts_with("fe80");
	private.then(|| {
		format!(
			"{domain} resolves to {address}, a private address. A public certificate authority cannot reach it, so the HTTPS proxy will not get a certificate; use a name with a public address, or put your own proxy in front (PYP_AUTH=reverse-proxy)."
		)
	})
}

/// The size of this version's compute container, as the server (or PYP_DIST) reports it. Only
/// for messages: the download itself checks the free space against the same number.
fn container_size(version: &str) -> Option<u64> {
	match Source::for_version(version) {
		Source::Dist { dir } => fs::metadata(dir.join(container::FILE)).ok().map(|m| m.len()),
		Source::Http { base } => crate::net::Client::detect()
			.ok()?
			.remote_size(&format!("{base}/{}", container::FILE))
			.ok()
			.flatten(),
	}
}

/// Defaults of a command-line install that differ from the wizard's: said, so a scripted
/// install is not surprised.
fn defaults_note(s: &Settings) {
	let mut lines = Vec::new();
	if !s.has("PYP_AUTH") {
		lines.push("PYP_AUTH is not set: the website has no login page (auth = \"none\"). The wizard uses login. Set PYP_AUTH=login to match.");
	}
	if !s.has("PYP_FETCH") {
		lines.push("PYP_FETCH is not set: this run waits for the compute container (tens of GiB). The wizard uses PYP_FETCH=background.");
	}
	if !s.has("PYP_CREATE") {
		lines.push("PYP_CREATE is not set: a folder that does not exist stops the install. The wizard uses PYP_CREATE=true.");
	}
	if lines.is_empty() {
		return;
	}
	ui::say("Command-line install. These defaults differ from the wizard's:");
	for line in lines {
		ui::say(&format!("- {line}"));
	}
	ui::say("Run ./install with no settings in front of it for the wizard. https://nextpyp.app/docs/start/install-wizard.html");
}

// ---- root work ----------------------------------------------------------------------------------

fn deps(plan: &Plan) -> Result<Vec<Step>> {
	if !plan.settings.is_true("PYP_INSTALL_DEPS") {
		return Ok(Vec::new());
	}
	let need_apptainer = !proc::available("apptainer");
	let need_downloader = !proc::available("curl") && !proc::available("wget");
	let os = fs::read_to_string(SysPaths::load()?.get("os-release")).unwrap_or_default();
	units::deps_steps(&os, need_apptainer, need_downloader).map_err(|why| {
		fail(
			exit::PREFLIGHT,
			"Apptainer cannot be installed by this installer here.",
			format!("{why}."),
			"Install Apptainer by hand (https://apptainer.org/docs/admin/main/installation.html), then re-run ./install.",
		)
	})
}

pub(crate) fn firewall_steps(s: &Settings) -> Vec<Step> {
	let active = |args: &[&str]| {
		proc::run(args[0], &args[1..], Duration::from_secs(20))
			.map(|o| o.success())
			.unwrap_or(false)
	};
	let firewalld =
		proc::available("firewall-cmd") && active(&["systemctl", "is-active", "--quiet", "firewalld"]);
	let ufw = !firewalld
		&& proc::available("ufw")
		&& proc::run("ufw", &["status"], Duration::from_secs(20))
			.map(|o| o.stdout_text().contains("Status: active"))
			.unwrap_or(false);
	let open_site = s.is_true("PYP_REMOTE")
		&& (s.or("PYP_AUTH", "none") != "none" || s.is_true("PYP_REMOTE_UNAUTHENTICATED_OK"));
	let mut ports: Vec<(&str, &str)> = Vec::new();
	if open_site {
		ports.push(("8080/tcp", "nextPYP"));
	}
	if s.has("PYP_DOMAIN") {
		ports.push(("80/tcp", "the certificate check"));
		ports.push(("443/tcp", "HTTPS"));
	}
	let mut steps = Vec::new();
	for (port, what) in &ports {
		if firewalld {
			steps.push(
				Step::run(
					format!("Open port {port} for {what}."),
					"firewall-cmd",
					&["--permanent", &format!("--add-port={port}")],
					Unless::Never,
				)
				.optional(),
			);
		} else if ufw {
			steps.push(
				Step::run(
					format!("Open port {port} for {what}."),
					"ufw",
					&["allow", port],
					Unless::Never,
				)
				.optional(),
			);
		}
	}
	if firewalld && !ports.is_empty() {
		steps.push(
			Step::run(
				"Apply the firewall change.",
				"firewall-cmd",
				&["--reload"],
				Unless::Never,
			)
			.optional(),
		);
	}
	if !ports.is_empty() && !firewalld && !ufw {
		ui::say(&format!(
			"No firewalld or ufw is active. If this machine filters traffic, open {} yourself.",
			ports.iter().map(|(p, _)| *p).collect::<Vec<_>>().join(", ")
		));
	}
	steps
}

fn early(plan: &Plan) -> Result<Vec<Step>> {
	let mut steps = deps(plan)?;
	steps.extend(units::early_steps(
		&plan.facts,
		&plan.settings,
		plan.storage.as_deref(),
	));
	Ok(steps)
}

fn late(plan: &Plan) -> Vec<Step> {
	let mut steps = units::late_steps(&plan.facts, &plan.settings, &plan.sys);
	// The link goes last: keep it there.
	let link = steps
		.iter()
		.position(|s| matches!(&s.action, Action::Link { link, .. } if *link == plan.sys.install_link))
		.map(|i| steps.remove(i));
	steps.extend(firewall_steps(&plan.settings));
	steps.extend(link);
	steps
}

/// Make one folder exist with its owner. An existing folder is used when it has that owner.
fn ensure_dir(spec: &DirSpec, root: bool) -> Result<()> {
	let path = &spec.path;
	let shown = path.display();
	if let Ok(meta) = fs::symlink_metadata(path) {
		if meta.file_type().is_symlink() && !path.is_dir() {
			if path.exists() {
				return Err(fail(
					exit::PREFLIGHT,
					format!("{shown} is a link to something that is not a directory."),
					"The installer will not replace it.",
					"Remove that link, then re-run ./install.",
				));
			}
			ui::say(&format!("Replacing the broken link {shown}"));
			fs::remove_file(path)?;
		} else if !path.is_dir() {
			return Err(fail(
				exit::PREFLIGHT,
				format!("{shown} exists and is not a directory."),
				"The installer needs a folder there.",
				"Remove it, then re-run ./install.",
			));
		}
	}
	if path.is_dir() {
		let have = tree::owner_name(path).unwrap_or_default();
		if !spec.owner.is_empty() && have != spec.owner {
			return Err(fail(
				exit::PREFLIGHT,
				format!("The existing folder {shown} is owned by {have}."),
				format!("It should be owned by {}.", spec.owner),
				"Fix the ownership, or choose a different path, then re-run ./install.",
			));
		}
		if root && !spec.group.is_empty() {
			let action = Action::Access {
				path: path.clone(),
				group: spec.group.clone(),
				add_mode: 0,
			};
			if action.needed() {
				// A helper folder left on a shared lab group is a security problem; say so
				// when it cannot be corrected.
				if let Err(err) = action.apply() {
					if path.ends_with("user-processors") {
						return Err(fail(
							exit::PREFLIGHT,
							format!("Could not give {shown} to the group {}.", spec.group),
							format!("{err:#}"),
							format!("Change its group as {}, then re-run ./install.", spec.owner),
						));
					}
				}
			}
		}
		return Ok(());
	}
	let action = Action::Dir {
		path: path.clone(),
		owner: if root { spec.owner.clone() } else { String::new() },
		group: spec.group.clone(),
		mode: spec.mode,
	};
	let first = if root {
		action.apply()
	} else {
		// Without root the group is set when this account is in it; a setgid parent has
		// already chosen one otherwise.
		fs::create_dir_all(path)
			.with_context(|| format!("could not create {shown}"))
			.map(|()| {
				let _ = Action::Access {
					path: path.clone(),
					group: spec.group.clone(),
					add_mode: 0,
				}
				.apply();
				if let Some(mode) = spec.mode {
					let _ = fsx::set_mode(path, mode);
				}
			})
	};
	let Err(err) = first else {
		ui::detail(&format!("created {shown}"), false);
		return Ok(());
	};
	if !root || spec.owner == "root" {
		return Err(err);
	}
	// Root could not do it: a network filesystem that squashes root. The folder's owner
	// creates it; when the parent belongs to somebody else, that account opens the parent for
	// the moment it takes, and closes it again whatever happens.
	let _ = fs::remove_dir(path);
	let parent = fsx::parent(path).to_path_buf();
	let parent_owner = tree::owner_name(&parent).unwrap_or_default();
	let spec2 = spec.clone();
	let make = move || -> Result<u8> {
		fs::create_dir_all(&spec2.path)
			.with_context(|| format!("could not create {}", spec2.path.display()))?;
		if let Some(mode) = spec2.mode {
			fsx::set_mode(&spec2.path, mode)?;
		}
		Ok(exit::OK)
	};
	let code = if parent_owner == spec.owner || parent_owner.is_empty() || parent_owner == "root" {
		actor::run_as(&spec.owner, &parent, make)?
	} else {
		use std::os::unix::fs::MetadataExt;
		let before = fs::metadata(&parent).map(|m| m.mode() & 0o7777)?;
		let p1 = parent.clone();
		let opened = actor::run_as(&parent_owner, &parent, move || {
			fsx::set_mode(&p1, before | 0o033)?;
			Ok(exit::OK)
		})?;
		let code = if opened == exit::OK {
			actor::run_as(&spec.owner, &parent, make).unwrap_or(exit::FAILED)
		} else {
			opened
		};
		let p2 = parent.clone();
		let closed = actor::run_as(&parent_owner, &parent, move || {
			fsx::set_mode(&p2, before)?;
			Ok(exit::OK)
		})
		.unwrap_or(exit::FAILED);
		if closed != exit::OK {
			ui::warn(&format!(
				"{} was left group- and world-writable. Restore it with: chmod {before:o} {}",
				parent.display(),
				parent.display()
			));
		}
		code
	};
	if code == exit::OK && path.is_dir() {
		return Ok(());
	}
	Err(fail(
		exit::PREFLIGHT,
		format!("Could not create {shown} for {}.", spec.owner),
		format!("Root said: {err:#}. This is usual on a network filesystem that squashes root."),
		format!(
			"Create {shown} as an account that can, give it to {}, then re-run ./install.",
			spec.owner
		),
	))
}

/// The SSH key the website uses to submit to SLURM on another host. Announced, and only made
/// when a login host is configured.
fn slurm_key(plan: &Plan) -> Result<u8> {
	let s = &plan.settings;
	let Some(home) = plan.facts.home() else {
		return Ok(exit::OK);
	};
	let host = s.get("PYP_SLURM_HOST").to_string();
	let ssh = home.join(".ssh");
	let key = ssh.join("id_ed25519");
	let limit = Duration::from_secs(60);
	if !key.is_file() && !ssh.join("id_rsa").is_file() {
		ui::say(&format!(
			"Creating an SSH key for {} so the website can reach {host}: {}",
			plan.facts.service,
			key.display()
		));
		fsx::ensure_dir(&ssh)?;
		fsx::set_mode(&ssh, 0o700)?;
		let out = proc::run(
			"ssh-keygen",
			&["-q", "-t", "ed25519", "-N", "", "-f", &key.to_string_lossy()],
			limit,
		)?;
		if !out.success() {
			ui::warn(&format!(
				"Could not create {}. The website will not reach {host} until that key exists.",
				key.display()
			));
			return Ok(exit::OK);
		}
	} else {
		ui::say(&format!("Using the existing SSH key of {}.", plan.facts.service));
	}
	let public = if key.is_file() {
		PathBuf::from(format!("{}.pub", key.display()))
	} else {
		ssh.join("id_rsa.pub")
	};
	if let Ok(text) = fs::read_to_string(&public) {
		let auth = ssh.join("authorized_keys");
		let have = fs::read_to_string(&auth).unwrap_or_default();
		if !have.lines().any(|l| l.trim() == text.trim()) {
			let mut new = have;
			if !new.is_empty() && !new.ends_with('\n') {
				new.push('\n');
			}
			new.push_str(text.trim());
			new.push('\n');
			fsx::write_atomic(&auth, new.as_bytes(), 0o600)?;
		}
		ui::say(&format!(
			"Add this public key to {}@{host} if that is another machine: {}",
			plan.facts.service,
			public.display()
		));
	}
	if proc::available("ssh-keyscan") {
		let known = ssh.join("known_hosts");
		let have = fs::read_to_string(&known).unwrap_or_default();
		if !have
			.lines()
			.any(|l| l.split_whitespace().next() == Some(host.as_str()))
		{
			match proc::run("ssh-keyscan", &["-t", "ed25519", &host], limit) {
				Ok(out) if out.success() && !out.stdout_text().trim().is_empty() => {
					let mut new = have;
					new.push_str(&out.stdout_text());
					fsx::write_atomic(&known, new.as_bytes(), 0o644)?;
					ui::say(&format!(
						"Recorded the host key of {host} in {}.",
						known.display()
					));
				}
				_ => ui::warn(&format!(
					"ssh-keyscan did not reach {host}. Record its host key before submitting jobs."
				)),
			}
		}
	}
	Ok(exit::OK)
}

fn wants_slurm_key(plan: &Plan) -> bool {
	plan.settings.has("PYP_SLURM_HOST") && !plan.settings.is_true("PYP_SLURM_LOCAL")
}

/// What the root side does for each verb. `plan` was made before the process split.
fn root_work(verb: Verb, plan: &Plan) -> Result<String> {
	match verb {
		Verb::InstallEarly => rootsteps::apply(&early(plan)?)?,
		Verb::InstallDirs => {
			for spec in &plan.dirs {
				ensure_dir(spec, true)?;
			}
			if let Some(home) = &plan.facts.home() {
				// Apptainer needs a home with a .config in it.
				if home.is_absolute() && home != Path::new("/") && !home.starts_with("/nonexistent") {
					for path in [home.clone(), home.join(".config")] {
						if !path.is_dir() {
							ensure_dir(
								&DirSpec {
									path,
									owner: plan.facts.service.clone(),
									group: plan.facts.group.clone(),
									mode: Some(0o2755),
								},
								true,
							)?;
						}
					}
				}
			}
		}
		Verb::InstallConfig => write_config(plan)?,
		Verb::InstallLate => {
			if wants_slurm_key(plan) {
				// The child says what went wrong; here only whether it did.
				let code = actor::run_as(&plan.facts.service, &plan.facts.here, || slurm_key(plan))?;
				if code != exit::OK {
					return Err(anyhow!(
						"the SSH key for SLURM could not be set up as {} (see above); the website could not reach SLURM",
						plan.facts.service
					));
				}
			}
			rootsteps::apply(&late(plan))?;
		}
		Verb::InstallStart => {
			svc::clear_start_limit(&[], &[], svc::UNIT);
			let out = proc::run(
				"systemctl",
				&["start", svc::UNIT],
				timings::get(Timing::HealthLimit),
			)?;
			if !out.success() {
				// What nextpyp start said inside the unit is the reason; systemctl only
				// says that there is one.
				svc::show_unit_log(&[], svc::UNIT);
				return Err(anyhow!("{}", out.tail(2)));
			}
		}
		Verb::InstallFetch => {
			let out = proc::run(
				"systemctl",
				// The unit is Type=simple: start returns as soon as the download runs.
				&["start", "nextPYP-fetch"],
				Duration::from_secs(60),
			)?;
			if !out.success() {
				return Err(anyhow!("{}", out.tail(2)));
			}
		}
		_ => return Err(anyhow!("{} is not part of an install", verb.as_str())),
	}
	Ok(String::new())
}

/// Have root do one thing: through the root side, or here when this process is root itself.
/// Without root there is nothing of the kind to do.
fn root_do(verb: Verb, plan: &Plan, what: &str) -> Result<()> {
	let done = if actor::has_root_side() {
		actor::ask(verb).map(|_| ())
	} else if crate::who::is_root() {
		root_work(verb, plan).map(|_| ())
	} else {
		Ok(())
	};
	done.map_err(|err| {
		if err.downcast_ref::<Failure>().is_some() {
			return err;
		}
		fail(
			exit::PREFLIGHT,
			format!("A step that needs root failed: {what}."),
			format!("{err:#}"),
			"Fix what it names, then run ./install again. Finished steps are not repeated.",
		)
	})
}

// ---- the phases ---------------------------------------------------------------------------------

fn write_intent(plan: &Plan, phase: &str) -> Result<()> {
	let dir = layout::state_dir(&plan.facts.here);
	fsx::ensure_dir(&dir)?;
	let begun = dir.join("intent.settings");
	if !begun.is_file() {
		fsx::write_atomic(&begun, settings::render_all(&plan.settings).as_bytes(), 0o600)?;
	}
	fsx::write_atomic(
		&intent_path(&plan.facts.here),
		format!(
			"format=1\nversion={}\nstarted={}\npid={}\nphase={phase}\n",
			plan.facts.version,
			svc::utc_now(),
			std::process::id()
		)
		.as_bytes(),
		0o644,
	)
}

/// What this install put outside its own directory, for uninstall. One `kind<TAB>path` a line.
fn record_created(plan: &Plan) -> Result<()> {
	let mut lines: Vec<String> = Vec::new();
	let mut add = |kind: &str, path: &Path| lines.push(format!("{kind}\t{}", path.display()));
	if plan.root {
		for step in late(plan) {
			match &step.action {
				Action::Write { path, .. } if *path == plan.sys.launcher => add("launcher", path),
				Action::Write { path, .. } if *path == plan.sys.sudoers => add("sudoers", path),
				Action::Write { path, .. } if *path == plan.sys.logrotate => add("logrotate", path),
				Action::Write { path, .. } if path.starts_with(&plan.sys.unit_dir) => add("unit", path),
				Action::Copy { to, .. } if *to == plan.sys.helper => add("helper", to),
				Action::Link { link, .. } if *link == plan.sys.install_link => add("install-link", link),
				Action::Link { link, .. } if *link == plan.sys.host_processor => add("launcher", link),
				_ => {}
			}
		}
	} else if plan.backend == Backend::User {
		if let Some(unit) = user_unit_path() {
			add("user-unit", &unit);
		}
	}
	for spec in &plan.dirs {
		add("dir", &spec.path);
	}
	let path = layout::state_dir(&plan.facts.here).join("created.list");
	let mut have: Vec<String> = fs::read_to_string(&path)
		.unwrap_or_default()
		.lines()
		.map(str::to_string)
		.collect();
	for line in lines {
		if !have.contains(&line) {
			have.push(line);
		}
	}
	fsx::write_atomic(&path, format!("{}\n", have.join("\n")).as_bytes(), 0o644)
}

fn user_unit_path() -> Option<PathBuf> {
	let home = std::env::var_os("HOME").filter(|h| !h.is_empty())?;
	Some(
		PathBuf::from(home)
			.join(".config/systemd/user")
			.join(format!("{}.service", svc::USER_UNIT)),
	)
}

/// A name in the install directory for a folder that lives elsewhere.
fn link_into(here: &Path, name: &str, target: &Path) -> Result<()> {
	let link = here.join(name);
	if link == target {
		return Ok(());
	}
	match fs::symlink_metadata(&link) {
		Ok(meta) if meta.file_type().is_symlink() => fsx::symlink_atomic(target, &link),
		Ok(meta) if meta.is_dir() => Ok(()),
		Ok(_) => Err(fail(
			exit::PREFLIGHT,
			format!("{} exists and is not a link or a folder.", link.display()),
			format!("The installer wants to link it to {}.", target.display()),
			"Remove it, then re-run ./install.",
		)),
		Err(_) => fsx::symlink_atomic(target, &link),
	}
}

fn rendered_config(plan: &Plan) -> String {
	units::config_toml(&plan.facts, &plan.settings, &plan.binds, plan.host.as_deref())
}

fn write_config(plan: &Plan) -> Result<()> {
	fsx::write_atomic(&plan.config, rendered_config(plan).as_bytes(), 0o664)?;
	if hooks::real_euid() == 0 {
		// Written by root for a folder somebody else owns: the file follows the folder.
		use std::os::unix::fs::MetadataExt;
		if let Ok(meta) = fs::metadata(&plan.facts.shared_exec) {
			let _ = std::os::unix::fs::chown(&plan.config, Some(meta.uid()), Some(meta.gid()));
		}
	}
	Ok(())
}

/// An existing config.toml is kept as it is, with one exception: the three folders the
/// website cannot start without. A file written by hand, or by a version from before
/// web.sharedExecDir, may lack one, and the website then stops at "missing key". A folder
/// the file does name is never changed here (a difference was refused when the plan was made).
fn fill_missing_folders(plan: &Plan) {
	let f = &plan.facts;
	let Ok(text) = fs::read_to_string(&plan.config) else {
		return;
	};
	let mut doc = config::Doc::parse(&text);
	let mut added: Vec<String> = Vec::new();
	for (key, folder) in [
		("web.localDir", &f.local),
		("web.sharedDir", &f.shared),
		("web.sharedExecDir", &f.shared_exec),
	] {
		if matches!(doc.get(key), Ok(None)) && doc.put_path(key, folder).is_ok() {
			added.push(format!("{key} = {}", folder.display()));
		}
	}
	if added.is_empty() {
		return;
	}
	use std::os::unix::fs::PermissionsExt;
	let mode = fs::metadata(&plan.config)
		.map(|m| m.permissions().mode() & 0o777)
		.unwrap_or(0o664);
	match fsx::write_atomic(&plan.config, doc.render().as_bytes(), mode) {
		Ok(()) => {
			if hooks::real_euid() == 0 {
				use std::os::unix::fs::MetadataExt;
				if let Ok(meta) = fs::metadata(&f.shared_exec) {
					let _ = std::os::unix::fs::chown(&plan.config, Some(meta.uid()), Some(meta.gid()));
				}
			}
			for line in &added {
				ui::say(&format!(
					"Added to the configuration, which did not have it: {line}"
				));
			}
		}
		Err(_) => {
			ui::warn(&format!(
				"{} lacks folders the website needs, and it could not be written. Add them as its owner: {}",
				plan.config.display(),
				added.join("; ")
			));
		}
	}
}

fn configuration(plan: &Plan) -> Result<()> {
	let f = &plan.facts;
	let here_config = f.here.join("config.toml");
	// A config file in the install directory itself is from before sharedExec: it moves.
	if here_config.is_file()
		&& !fs::symlink_metadata(&here_config)?.file_type().is_symlink()
		&& here_config != plan.config
	{
		if !plan.config.exists() {
			fs::copy(&here_config, &plan.config).with_context(|| {
				format!(
					"could not copy {} to {}",
					here_config.display(),
					plan.config.display()
				)
			})?;
			ui::say(&format!("Moved the configuration to {}", plan.config.display()));
		}
		fs::remove_file(&here_config)?;
	}
	if plan.config.is_file() {
		ui::say(&format!(
			"Using the existing configuration file: {}",
			plan.config.display()
		));
		fill_missing_folders(plan);
		let s = &plan.settings;
		if [
			"PYP_BINDS",
			"PYP_REMOTE",
			"PYP_AUTH",
			"PYP_SLURM_HOST",
			"PYP_WEBHOST",
			"PYP_DOMAIN",
		]
		.iter()
		.any(|k| s.was_given(k))
		{
			ui::say("These install settings are not applied to an existing configuration.");
			ui::say("Change them with: nextpyp config set <key> <value>");
			ui::say("Then run: nextpyp restart");
		}
	} else {
		match write_config(plan) {
			Ok(()) => {}
			Err(err) if actor::has_root_side() => {
				ui::detail(&format!("writing the configuration as root ({err:#})"), false);
				root_do(Verb::InstallConfig, plan, "write config.toml")?;
			}
			Err(err) => return Err(err),
		}
		ui::say(&format!(
			"Created the configuration file: {}",
			plan.config.display()
		));
	}
	// For a site that rotates logs itself; a root install also puts it in /etc/logrotate.d.
	let _ = fsx::write_atomic(
		&f.here.join("nextpyp.logrotate"),
		units::logrotate(&f.local).as_bytes(),
		0o644,
	);
	link_into(&f.here, "config.toml", &plan.config)?;
	link_into(&f.here, "local", &f.local)?;
	link_into(&f.here, "shared", &f.shared)?;
	link_into(&f.here, "sharedExec", &f.shared_exec)?;

	// install.env: read by the unit and by later commands.
	let gpu = (
		!plan.settings.has("PYP_NV") && crate::site::has_nvidia(),
		!plan.settings.has("PYP_ROCM") && crate::site::has_amd(),
	);
	if gpu.0 {
		ui::say("GPU detected: the containers will start with --nv (PYP_NV=true in install.env)");
	}
	if gpu.1 {
		ui::say("AMD GPU detected: the containers will start with --rocm (PYP_ROCM=true in install.env)");
	}
	let proxies: Vec<(String, String)> = [
		"http_proxy",
		"https_proxy",
		"HTTP_PROXY",
		"HTTPS_PROXY",
		"no_proxy",
		"NO_PROXY",
	]
	.iter()
	.filter_map(|k| std::env::var(k).ok().map(|v| (k.to_string(), v)))
	.collect();
	let (text, secret) = units::install_env(f, &plan.settings, gpu, &proxies);
	let env_path = f.here.join("install.env");
	let admin_group = plan.settings.get("PYP_ADMIN_GROUP");
	let shared_with_group = !admin_group.is_empty()
		&& Action::Access {
			path: env_path.clone(),
			group: admin_group.to_string(),
			add_mode: 0,
		}
		.apply()
		.is_ok();
	let mode = match (secret, shared_with_group) {
		(true, _) => 0o640,
		(false, true) => 0o664,
		(false, false) => 0o644,
	};
	fsx::write_atomic(&env_path, text.as_bytes(), mode)?;
	if !admin_group.is_empty() {
		let _ = Action::Access {
			path: env_path,
			group: admin_group.to_string(),
			add_mode: 0,
		}
		.apply();
	}
	Ok(())
}

/// `current`, the launchers, the editable folders and the version record.
fn activate(plan: &Plan, relid: &str) -> Result<()> {
	let f = &plan.facts;
	let mut tree = Tree::open(&f.here)?;
	tree.local = crate::who::ServiceDir::new(f.local.clone());
	tree.shared = crate::who::ServiceDir::new(f.shared.clone());
	tree.shared_exec = f.shared_exec.clone();
	tree.containers = f.shared_exec.join("containers");
	tree.installed.set("owner", &f.owner);
	tree.installed.set("mode", "script");
	tree.installed.set("backend", plan.backend.as_str());
	tree.installed.set("localDir", &f.local.display().to_string());
	tree.installed.set("sharedDir", &f.shared.display().to_string());
	tree.installed
		.set("sharedExecDir", &f.shared_exec.display().to_string());
	if plan.settings.has("PYP_ADMIN_GROUP") {
		tree.installed
			.set("adminGroup", plan.settings.get("PYP_ADMIN_GROUP"));
	}
	let ctr_to = container::name_in_release(&layout::release_dir(&f.here, relid), &f.version)
		.filter(|name| tree.containers.join(name).is_file())
		.unwrap_or_default();
	let record = Record {
		id: txn::new_id(),
		kind: "install".to_string(),
		engine: relid.to_string(),
		owner: upgrade::this_process(),
		from: String::new(),
		to: relid.to_string(),
		from_version: String::new(),
		to_version: f.version.clone(),
		ctr_from: String::new(),
		ctr_to,
		phase: Phase::Committed,
		backend: plan.backend.as_str().to_string(),
		service_was_running: false,
		maint_by_txn: false,
		snapshot: String::new(),
	};
	upgrade::converge(&tree, &record, true)
}

fn start_user_unit(plan: &Plan) -> Result<bool> {
	let Some(path) = user_unit_path() else {
		ui::warn("HOME is not set, so no user service was written.");
		return Ok(false);
	};
	fsx::ensure_dir(fsx::parent(&path))?;
	fsx::write_atomic(&path, units::user_unit(&plan.facts.here).as_bytes(), 0o644)?;
	ui::say(&format!("Wrote {}", path.display()));
	if !proc::available("systemctl") {
		ui::say("systemd --user is not available here.");
		return Ok(false);
	}
	let limit = timings::get(Timing::HealthLimit);
	let _ = proc::run("systemctl", &["--user", "daemon-reload"], Duration::from_secs(60));
	let out = proc::run("systemctl", &["--user", "enable", "--now", svc::USER_UNIT], limit)?;
	if !out.success() {
		ui::warn(&format!("Could not enable the user service: {}", out.tail(2)));
		return Ok(false);
	}
	if proc::available("loginctl") {
		// So the website keeps running after this login ends.
		let _ = proc::run(
			"loginctl",
			&["enable-linger", &accounts::me()],
			Duration::from_secs(30),
		);
	}
	Ok(true)
}

/// Start the website, then see whether it answers. The two are reported apart: "it would not
/// start" and "it started and does not answer yet" call for different things.
fn start(plan: &Plan) -> Result<()> {
	let f = &plan.facts;
	let started = match plan.backend {
		Backend::Systemd if plan.start => {
			root_do(Verb::InstallStart, plan, "start the nextPYP service").map_err(|err| {
				let why = err
					.downcast_ref::<Failure>()
					.map(|f| f.why.clone())
					.unwrap_or_else(|| err.to_string());
				fail(
					exit::HEALTH,
					"nextPYP is installed, but the service did not start.",
					why,
					"Read: journalctl -u nextPYP -n 50. Then run ./install again, or: sudo systemctl start nextPYP",
				)
			})?;
			true
		}
		Backend::User => start_user_unit(plan)?,
		_ => false,
	};
	if !started {
		ui::say(if plan.backend == Backend::Systemd {
			"The unit is installed. It was not enabled or started (PYP_USER_SERVICE=false)."
		} else {
			"Not started: without a service, nextPYP is started by hand."
		});
		return Ok(());
	}
	let tree = Tree::open(&f.here)?;
	let service = Service::with_backend(&tree, plan.backend);
	if service.wait_healthy() {
		ui::ok("Website is answering.");
		ui::say(&format!("Open: {}", tree.open_url()));
		return Ok(());
	}
	Err(fail(
		exit::HEALTH,
		"nextPYP is installed and was started, but the website does not answer yet.",
		format!(
			"Nothing answered at {} within {}.",
			tree.listen_url(),
			ui::human_duration(timings::get(Timing::HealthLimit))
		),
		format!(
			"A first start can take longer on a slow disk. Watch {}/logs/micromon, then run ./install again: it continues from here.",
			f.local.display()
		),
	))
}

fn compute_container(plan: &Plan) -> Result<()> {
	let f = &plan.facts;
	let store = Store::new(&f.shared_exec.join("containers"), &f.version);
	// The container of the release that was just installed, by the hash in its manifest.
	let Some(pin) = container::hash_in_release(&f.here.join(layout::CURRENT)) else {
		ui::say("This release lists no compute container.");
		return Ok(());
	};
	if container::same_file(&store.addressed(&pin), &store.live_link()) {
		ui::say("The compute container is already installed.");
		return Ok(());
	}
	let watch = if plan.root {
		"nextpyp fetch-status".to_string()
	} else {
		format!("\"{}/nextpyp\" fetch-status", f.here.display())
	};
	// A container the administrator already has, when it is this release's.
	let given = plan.settings.get("PYP_CONTAINER_SOURCE");
	if !given.is_empty() {
		let file = Path::new(given);
		if !file.is_absolute() || !file.is_file() {
			return Err(fail(
				exit::USAGE,
				"PYP_CONTAINER_SOURCE does not name a container file.",
				format!("Got: {given}"),
				"Set it to the absolute path of an existing pyp.sif, or leave it unset to download one.",
			));
		}
		ui::say(&format!("Taking the compute container from {given}"));
		ui::nested(true);
		let result = store.adopt(file, &pin, true);
		ui::nested(false);
		return result.map(|_| ());
	}
	if !plan.background {
		let source = Source::for_version(&f.version);
		let client = match &source {
			Source::Http { .. } => Some(crate::net::Client::detect()?),
			Source::Dist { .. } => None,
		};
		ui::nested(true);
		let result = store.fetch(client.as_ref(), source, true, Some(&pin));
		ui::nested(false);
		return result.map(|_| ());
	}
	ui::say(&match container_size(&f.version) {
		Some(bytes) => format!(
			"The compute container is {}. This installer will not wait for it.",
			ui::human_bytes(bytes)
		),
		None => "The compute container is tens of GiB. This installer will not wait for it.".to_string(),
	});
	ui::say(&format!("Watch the download with: {watch}"));
	if container::holder(&store).is_some_and(|h| !h.is_gone()) {
		ui::say("A download of the compute container is already running.");
		return Ok(());
	}
	if plan.root {
		if let Err(err) = root_do(Verb::InstallFetch, plan, "start the container download") {
			ui::warn(&format!(
				"The background download did not start ({}). Run: nextpyp fetch-containers",
				err.downcast_ref::<Failure>()
					.map(|f| f.why.clone())
					.unwrap_or_else(|| err.to_string())
			));
		}
		return Ok(());
	}
	let nextpyp = f.here.join("nextpyp").to_string_lossy().into_owned();
	let limit = Duration::from_secs(60);
	let user_manager = proc::available("systemd-run")
		&& proc::run("systemctl", &["--user", "show-environment"], limit)
			.map(|o| o.success())
			.unwrap_or(false);
	if user_manager {
		// A failed transient unit stays loaded, and systemd-run then refuses the name.
		let _ = proc::run("systemctl", &["--user", "stop", "nextpyp-fetch"], limit);
		let _ = proc::run("systemctl", &["--user", "reset-failed", "nextpyp-fetch"], limit);
		let out = proc::run(
			"systemd-run",
			&["--user", "--unit", "nextpyp-fetch", &nextpyp, "fetch-containers"],
			limit,
		)?;
		if out.success() {
			return Ok(());
		}
		ui::warn(&format!("Could not start a user download: {}", out.tail(1)));
	}
	// No service manager for this account: a detached process, which a logout may end.
	match proc::Tracked::spawn_detached(
		&nextpyp,
		&["fetch-containers"],
		&f.here.join("logs/fetch-containers.log"),
	) {
		Ok(pid) => ui::say(&format!(
			"The download runs in the background (pid {pid}). If it stops, run: \"{nextpyp}\" fetch-containers"
		)),
		Err(err) => ui::warn(&format!(
			"Could not start the download ({err}). Run: \"{nextpyp}\" fetch-containers"
		)),
	}
	Ok(())
}

fn boxed(rows: &[String]) {
	let width = rows.iter().map(|r| r.chars().count()).max().unwrap_or(0).max(8);
	let dashes = "-".repeat(width + 2);
	ui::say(&format!("+{dashes}+"));
	for row in rows {
		ui::say(&format!("| {row}{} |", " ".repeat(width - row.chars().count())));
	}
	ui::say(&format!("+{dashes}+"));
}

fn summary(plan: &Plan) {
	let f = &plan.facts;
	let tree = Tree::open(&f.here).ok();
	let cmd = |verb: &str| -> String {
		if plan.root {
			format!("sudo systemctl {verb} nextPYP")
		} else {
			format!("\"{}/nextpyp\" {verb}", f.here.display())
		}
	};
	let mut rows = vec![
		format!("nextPYP {} is installed.", f.version),
		format!("install: {}", f.here.display()),
		format!("local: {}", f.local.display()),
		format!("shared: {}", f.shared.display()),
		format!("shared programs: {}", f.shared_exec.display()),
		format!("config: {}", plan.config.display()),
	];
	if let Some(tree) = &tree {
		rows.push(format!("url: {}", tree.open_url()));
	}
	rows.push(format!("start: {}", cmd("start")));
	rows.push(format!("stop: {}", cmd("stop")));
	rows.push(format!("restart: {}", cmd("restart")));
	if plan.root {
		if !plan.start {
			rows.push("enable: sudo systemctl enable --now nextPYP".to_string());
		}
		rows.push("disable: sudo systemctl disable nextPYP".to_string());
		if plan.settings.has("PYP_DOMAIN") {
			rows.push(format!(
				"https proxy: https://{}/ (sudo systemctl status nextPYP-rprox)",
				plan.settings.get("PYP_DOMAIN")
			));
		}
		rows.push(format!("uninstall: sudo \"{}/uninstall\"", f.here.display()));
	} else {
		rows.push(format!("uninstall: \"{}/uninstall\"", f.here.display()));
	}
	if !f.shared_exec.join("containers").join(container::FILE).exists() {
		rows.push("pending: the compute container is not installed yet".to_string());
		rows.push(if plan.root {
			"watch: nextpyp fetch-status".to_string()
		} else {
			format!("watch: \"{}/nextpyp\" fetch-status", f.here.display())
		});
	}
	boxed(&rows);
	if plan.backend == Backend::Direct {
		ui::say("This is a user-mode install. nextPYP is not started for you. Start it with:");
		ui::command(&format!("\"{}/nextpyp\" start", f.here.display()));
	}
	let warnings = ui::warnings();
	if !warnings.is_empty() {
		ui::say(&format!("{} warning(s) above:", warnings.len()));
		for w in warnings {
			ui::say(&format!("  {w}"));
		}
	}
}

// ---- entry --------------------------------------------------------------------------------------

fn entry_checks(here: &Path, replace: bool) -> Result<Option<Existing>> {
	let kind = existing(here);
	match kind {
		Existing::Installed if !replace => {
			ui::say("nextPYP is already installed. Nothing to do.");
			ui::say(&format!(
				"The version record is {}.",
				here.join("installed.toml").display()
			));
			ui::say(
				"Run nextpyp doctor for a full check, or ./install --replace to replace the program files.",
			);
			ui::say("To upgrade, run: nextpyp upgrade <version>");
			return Ok(None);
		}
		Existing::Older if !replace => {
			return Err(fail(
				exit::REFUSED,
				"This folder already has an older nextPYP installation.",
				format!(
					"{} has program files and no version record, so nextpyp upgrade cannot replace them.",
					here.display()
				),
				"Run ./install --replace to replace the program files. The existing config.toml is kept.",
			));
		}
		Existing::Unfinished => {
			ui::say("An earlier ./install in this directory did not finish. Continuing it.");
		}
		_ => {}
	}
	// A second tree on a machine that already has /opt/nextpyp is a different install.
	let link = SysPaths::load()?.get("install-link");
	if let Ok(target) = fs::read_link(&link) {
		let same = target == here || fs::canonicalize(&target).ok() == fs::canonicalize(here).ok();
		if !same && std::env::var("PYP_NEW_INSTALL").as_deref() != Ok("true") {
			return Err(fail(
				exit::REFUSED,
				format!("This host already has nextPYP at {}.", target.display()),
				format!("This installer is running for {}.", here.display()),
				"Upgrade the existing install with nextpyp upgrade, or set PYP_NEW_INSTALL=true to install a second copy.",
			));
		}
	}
	Ok(Some(kind))
}

fn absolute(path: &Path) -> Result<PathBuf> {
	let joined = if path.is_absolute() {
		path.to_path_buf()
	} else {
		std::env::current_dir()
			.context("the current directory is gone; run ./install from a directory that exists")?
			.join(path)
	};
	// Without "." and doubled slashes: this path is written into units and config.toml.
	Ok(joined
		.components()
		.filter(|c| !matches!(c, std::path::Component::CurDir))
		.collect())
}

pub fn install(opts: &Options) -> Result<u8> {
	if opts.mode == Mode::Check {
		return check_machine();
	}
	refuse_package_host()?;
	require_arch()?;
	let start_dir = absolute(opts.here.as_deref().unwrap_or(Path::new(".")))?;
	let mut settings = Settings::from_env();
	if opts.yes {
		settings.set(
			"PYP_CREATE",
			settings.or("PYP_CREATE", "true").to_string().as_str(),
		);
	}
	let mut here = if settings.has("PYP_INSTALL_DIR") {
		match check::normalise(settings.get("PYP_INSTALL_DIR")) {
			Ok(path) => path,
			Err(why) => {
				return Err(fail(
					exit::USAGE,
					wizard::sentence(&why),
					"PYP_INSTALL_DIR must name the install directory.",
					"Set PYP_INSTALL_DIR to an absolute path.",
				))
			}
		}
	} else {
		start_dir.clone()
	};
	let planning_only = matches!(opts.mode, Mode::DryRun | Mode::PrintRootSteps);

	// ---- entry -------------------------------------------------------------------------------
	let mut kind = if planning_only {
		existing(&here)
	} else {
		match entry_checks(&here, opts.replace)? {
			Some(kind) => kind,
			None => return Ok(exit::OK),
		}
	};
	let answers = {
		let a = settings::load_answers(&here);
		if a.values.is_empty() && here != start_dir {
			settings::load_answers(&start_dir)
		} else {
			a
		}
	};
	let preset = settings.any_given();
	if kind == Existing::Unfinished {
		// The install that was begun continues with what it was begun with.
		let begun = fs::read_to_string(layout::state_dir(&here).join("intent.settings")).unwrap_or_default();
		settings.fill_missing(&settings::parse_all(&begun));
	}
	let adopting = previous(&here, "local").is_some()
		|| previous(&here, "shared").is_some()
		|| here.join("config.toml").exists();
	let mut asked = false;
	if adopting && kind == Existing::Fresh && !planning_only {
		ui::say("Adopting the existing local and shared folders.");
	}
	if planning_only || opts.non_interactive {
		if !planning_only && check::ephemeral(&here) {
			ui::warn(&format!(
				"{} is not a permanent location. A wizard install would offer /opt/nextpyp.",
				here.display()
			));
		}
		settings.fill_missing(&answers.values);
	} else if !opts.interactive && answers.done {
		ui::say("Using the answers saved by an earlier run.");
		ui::say("Run ./install --interactive to change them.");
		settings.fill_missing(&answers.values);
	} else if (adopting || kind == Existing::Unfinished) && !opts.interactive {
		if kind != Existing::Unfinished {
			ui::say("The fresh-install questions are skipped.");
		}
		settings.fill_missing(&answers.values);
	} else {
		let mut prompter = Prompter::new(opts.yes);
		let explicit = opts.interactive || opts.yes;
		if explicit || (prompter.tty && !preset) {
			// Saved answers are the defaults of the questions; a setting given now is too,
			// and wins.
			settings.fill_missing(&answers.values);
			if crate::who::is_root()
				&& std::env::var("SUDO_USER")
					.map(|u| u.is_empty() || u == "root")
					.unwrap_or(true)
				&& !settings.has("PYP_ADMIN")
				&& !settings.is_true("PYP_ALLOW_ROOT_OWNER")
			{
				let default = tree::owner_name(&here)
					.filter(|o| o != "root")
					.unwrap_or_default();
				let admin = prompter.ask_valid(
					"PYP_ADMIN",
					"Everyday login that will own the program files (root to keep them root's)",
					&default,
					|a| {
						let name = check::account_name(a, "an account")?;
						if accounts::passwd(&name).is_none() {
							return Err(format!("{name} is not an account on this machine"));
						}
						Ok(name)
					},
				)?;
				if admin == "root" {
					settings.set("PYP_ALLOW_ROOT_OWNER", "true");
				} else {
					settings.set("PYP_ADMIN", &admin);
				}
			}
			wizard::run(&mut prompter, &mut settings, &start_dir)?;
			asked = true;
			let chosen = PathBuf::from(settings.get("PYP_INSTALL_DIR"));
			if chosen != here {
				here = chosen;
				kind = match entry_checks(&here, opts.replace)? {
					Some(kind) => kind,
					None => return Ok(exit::OK),
				};
			}
		} else {
			settings.fill_missing(&answers.values);
			if kind == Existing::Fresh {
				defaults_note(&settings);
			}
		}
	}

	// ---- preflight: the whole plan, and every problem at once ----------------------------------
	let plan = match plan(&settings, &here, &opts.version, kind) {
		Ok(plan) => plan,
		Err(problems) => {
			for problem in &problems {
				ui::warn(problem);
			}
			return Err(fail(
				exit::USAGE,
				if problems.len() == 1 {
					"One setting has to be corrected before anything is installed.".to_string()
				} else {
					format!(
						"{} settings have to be corrected before anything is installed.",
						problems.len()
					)
				},
				"Nothing was changed on this machine.",
				"Correct what is listed above, then run the same command again.",
			));
		}
	};
	if planning_only {
		let mut steps = early(&plan).unwrap_or_default();
		steps.extend(late(&plan));
		if opts.mode == Mode::PrintRootSteps {
			rootsteps::print(&steps);
			return Ok(exit::OK);
		}
		ui::say("Dry run. Nothing will be changed.");
		describe(&plan);
		ui::say("Root steps:");
		rootsteps::print(&steps);
		ui::say("Would download and verify the release, write config.toml when there is none, installed.toml and install.env.");
		ui::say("Nothing was changed.");
		return Ok(exit::OK);
	}
	if !plan.root && plan.settings.is_true("PYP_INSTALL_DEPS") && !proc::available("apptainer") {
		let steps = deps(&plan)?;
		ui::say("Installing Apptainer needs root. Run these, then run ./install again:");
		for step in &steps {
			ui::command(&format!("sudo {}", step.action.shell()));
		}
		return Err(fail(
			exit::PREFLIGHT,
			"Apptainer is not installed.",
			"This is a user-mode install, which cannot install system packages.",
			"Run the commands above as root, or ask your administrator to install Apptainer.",
		));
	}
	if !plan.settings.is_true("PYP_INSTALL_DEPS") {
		require_apptainer()?;
		require_downloader()?;
	}
	apparmor_hint();
	verify_self(&plan.facts.version)?;
	ui::say(&format!(
		"Installing nextPYP {} at: {}",
		plan.facts.version,
		plan.facts.here.display()
	));

	// ---- begin ---------------------------------------------------------------------------------
	// From here on, root work is done by the root side, with this plan; everything in the
	// install directory is done as its owner.
	let f = &plan.facts;
	{
		let plan_ref = &plan;
		actor::split_if_root_with(&f.here, &f.owner, &plan.sys.launcher, |verb| match verb {
			Verb::InstallEarly
			| Verb::InstallDirs
			| Verb::InstallConfig
			| Verb::InstallLate
			| Verb::InstallStart
			| Verb::InstallFetch => Some(root_work(verb, plan_ref)),
			_ => None,
		})?;
	}
	if plan.root {
		root_do(
			Verb::InstallEarly,
			&plan,
			"create the accounts and the install directory",
		)?;
	} else {
		fsx::ensure_dir(&f.here)?;
		if let Some(storage) = &plan.storage {
			fsx::ensure_dir(storage)?;
		}
	}
	if plan.settings.is_true("PYP_INSTALL_DEPS") {
		require_apptainer()?;
		require_downloader()?;
	}
	let _lock = InstallLock::take(&f.here)?;
	crate::transcript_for(&f.here, "install");
	describe(&plan);
	if asked {
		match settings::save_answers(&f.here, &plan.settings, true) {
			Ok(path) => {
				ui::say(&format!("Saved answers to {}.", path.display()));
				ui::say("The next ./install uses them. Run ./install --interactive to change them.");
			}
			Err(err) => ui::warn(&format!("could not save the answers: {err:#}")),
		}
	}

	if plan.replace {
		return replace_program_files(&plan, opts);
	}
	ui::steps(6);
	write_intent(&plan, "begin")?;

	// ---- directories ---------------------------------------------------------------------------
	ui::step("Folders");
	if plan.root {
		root_do(Verb::InstallDirs, &plan, "create the data folders")?;
	} else {
		for spec in &plan.dirs {
			ensure_dir(spec, false)?;
		}
	}
	record_created(&plan)?;
	ui::step_done();

	// ---- release -------------------------------------------------------------------------------
	ui::step("Download and verify the release");
	write_intent(&plan, "release")?;
	ui::nested(true);
	let relid = upgrade::prefetch_at(&f.here, None, &f.version);
	ui::nested(false);
	let relid = relid?;
	ui::step_done();

	// ---- configuration and activation ------------------------------------------------------------
	ui::step("Configuration");
	write_intent(&plan, "configuration")?;
	configuration(&plan)?;
	ui::step_done();

	ui::step("Activate");
	write_intent(&plan, "activate")?;
	activate(&plan, &relid)?;
	if plan.root {
		root_do(
			Verb::InstallLate,
			&plan,
			"install the command, the units and the sudo rule",
		)?;
	} else if wants_slurm_key(&plan) {
		slurm_key(&plan)?;
	}
	record_created(&plan)?;
	ui::step_done();

	// ---- start, then health ----------------------------------------------------------------------
	ui::step("Start nextPYP");
	write_intent(&plan, "start")?;
	// The download starts first: a website that is slow to answer must not hold it up.
	let container_first = plan.background;
	if container_first {
		compute_container(&plan)?;
	}
	start(&plan)?;
	ui::step_done();

	// ---- container -------------------------------------------------------------------------------
	ui::step("Compute container");
	if !container_first {
		write_intent(&plan, "container")?;
		compute_container(&plan)?;
	}
	ui::step_done();

	let _ = fs::remove_file(intent_path(&f.here));
	let _ = fs::remove_file(layout::state_dir(&f.here).join("intent.settings"));
	ui::say("");
	ui::ok(&format!("Finished installing nextPYP {}.", f.version));
	summary(&plan);
	Ok(exit::OK)
}

/// `--replace`: the program files of an existing tree are replaced the way an upgrade does it
/// (verified release, database snapshot, the old files kept as a release to go back to), and
/// the integration with the operating system is written again.
fn replace_program_files(plan: &Plan, opts: &Options) -> Result<u8> {
	let f = &plan.facts;
	ui::say("Replacing the program files of the existing install. config.toml and the data are kept.");
	let code = upgrade::upgrade_locked(&upgrade::Options {
		here: f.here.clone(),
		version: f.version.clone(),
		mode: upgrade::Mode::All,
		yes: true,
		jobs: if opts.yes {
			jobs::Choice::NoWait
		} else {
			jobs::Choice::Ask
		},
		timeout: None,
	})?;
	if code != exit::OK {
		return Ok(code);
	}
	if plan.root {
		root_do(
			Verb::InstallLate,
			plan,
			"install the command, the units and the sudo rule",
		)?;
		record_created(plan)?;
	}
	// The record of who owns and runs this install, for the commands that follow.
	if let Ok(tree) = Tree::open(&f.here) {
		let mut installed = tree.installed.clone();
		if installed.get("owner").is_empty() {
			installed.set("owner", &f.owner);
		}
		// What manages the website is a fact of the machine, not a choice of this run.
		installed.set("backend", Service::detect(&tree).backend.as_str());
		let _ = tree.write_installed(&installed);
	}
	if !f.here.join("install.env").is_file() {
		let (text, _) = units::install_env(f, &plan.settings, (false, false), &[]);
		let _ = fsx::write_atomic(&f.here.join("install.env"), text.as_bytes(), 0o644);
	}
	ui::ok(&format!(
		"nextPYP {} replaced the program files in {}.",
		f.version,
		f.here.display()
	));
	ui::say("To go back to the files that were here:");
	ui::command(if plan.root {
		"sudo nextpyp rollback"
	} else {
		"nextpyp rollback"
	});
	let _ = lock::hostname;
	Ok(exit::OK)
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let base = std::env::var_os("CARGO_TARGET_DIR")
			.map(PathBuf::from)
			.unwrap_or_else(|| std::env::current_dir().unwrap().join("target"));
		let dir = base.join(format!("np-install-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn a_tree_is_recognised_for_what_it_is() {
		let dir = scratch("existing");
		assert_eq!(existing(&dir), Existing::Fresh);
		fs::create_dir_all(dir.join("local")).unwrap();
		assert_eq!(existing(&dir), Existing::Fresh);
		fs::write(dir.join("nextPYP.sif"), "x").unwrap();
		assert_eq!(existing(&dir), Existing::Older);
		fs::write(dir.join("installed.toml"), "version = \"1\"\n").unwrap();
		assert_eq!(existing(&dir), Existing::Installed);
		fs::create_dir_all(dir.join(".np")).unwrap();
		fs::write(dir.join(".np/intent"), "format=1\n").unwrap();
		assert_eq!(existing(&dir), Existing::Unfinished);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn every_problem_is_reported_in_one_pass() {
		let dir = scratch("problems");
		let s = Settings::from_pairs(&[
			("PYP_STORAGE", "relative/path"),
			("PYP_BINDS", "/etc:/data/ok"),
			("PYP_AUTH", "maybe"),
			("PYP_WEBHOST", "not a url"),
			("PYP_REMOTE", "true"),
		]);
		let problems = match plan(&s, &dir, "1.0.0", Existing::Fresh) {
			Err(problems) => problems,
			Ok(_) => panic!("a plan was made from bad settings"),
		};
		let all = problems.join("\n");
		for needle in ["PYP_STORAGE:", "PYP_BINDS:", "PYP_AUTH:", "PYP_WEBHOST:"] {
			assert!(all.contains(needle), "{needle} missing from:\n{all}");
		}
		assert!(problems.len() >= 4);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_user_mode_plan_keeps_everything_in_the_install_directory() {
		if crate::who::is_root() {
			return;
		}
		let dir = scratch("usermode");
		let s = Settings::from_pairs(&[("PYP_HERE_OK", "true"), ("PYP_STORAGE_OK", "true")]);
		let plan = match plan(&s, &dir, "1.0.0", Existing::Fresh) {
			Ok(plan) => plan,
			Err(problems) => panic!("{problems:?}"),
		};
		assert!(!plan.root);
		assert_eq!(plan.facts.local, dir.join("local"));
		assert_eq!(plan.facts.shared_exec, dir.join("sharedExec"));
		assert_eq!(plan.facts.scratch, dir.join("scratch"));
		assert_eq!(plan.backend, Backend::Direct);
		assert!(!plan.start);
		assert!(plan.fresh_config);
		assert!(
			!plan.background,
			"a scripted fresh install waits for the container"
		);
		assert!(plan
			.dirs
			.iter()
			.any(|d| d.path == dir.join("local/sock") && d.mode == Some(0o1777)));
		assert_eq!(plan.facts.launcher, dir.join("nextpyp"));
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn folders_are_made_once_and_wrong_things_are_refused() {
		if crate::who::is_root() {
			return;
		}
		let dir = scratch("dirs");
		let me = accounts::me();
		let spec = DirSpec {
			path: dir.join("a/b"),
			owner: me.clone(),
			group: String::new(),
			mode: Some(0o750),
		};
		ensure_dir(&spec, false).unwrap();
		ensure_dir(&spec, false).unwrap();
		use std::os::unix::fs::MetadataExt;
		assert_eq!(fs::metadata(dir.join("a/b")).unwrap().mode() & 0o7777, 0o750);
		fs::write(dir.join("file"), "x").unwrap();
		let on_file = DirSpec {
			path: dir.join("file"),
			..spec.clone()
		};
		assert!(ensure_dir(&on_file, false).is_err());
		std::os::unix::fs::symlink(dir.join("gone"), dir.join("dangling")).unwrap();
		let on_link = DirSpec {
			path: dir.join("dangling"),
			..spec.clone()
		};
		ensure_dir(&on_link, false).unwrap();
		assert!(dir.join("dangling").is_dir());
		let wrong_owner = DirSpec {
			path: dir.join("a/b"),
			owner: "somebody-else".to_string(),
			..spec
		};
		let err = ensure_dir(&wrong_owner, false).unwrap_err();
		assert!(err.to_string().contains("is owned by"), "{err}");
		fs::remove_dir_all(dir).unwrap();
	}
}
