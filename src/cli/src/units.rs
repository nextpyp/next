//! The files an install writes outside its release directory: config.toml, install.env, the
//! systemd units, the sudoers rule, the log rotation snippet. Every one is rendered from the
//! install plan by a pure function, so the text can be tested without a machine.

use std::path::{Path, PathBuf};

use crate::rootsteps::{Action, Step, Unless};
use crate::settings::{self, Settings};

/// What the renderers need to know about an install.
#[derive(Debug, Clone)]
pub struct Facts {
	pub here: PathBuf,
	pub version: String,
	/// The account that owns the program files and runs downloads.
	pub owner: String,
	/// The account the website runs as.
	pub service: String,
	pub group: String,
	pub local: PathBuf,
	pub shared: PathBuf,
	pub shared_exec: PathBuf,
	pub scratch: PathBuf,
	/// Home of the service account, when it has one.
	pub service_home: Option<PathBuf>,
	/// /usr/bin/nextpyp, or its stand-in where /usr/bin is read-only.
	pub launcher: PathBuf,
}

impl Facts {
	/// The service account's home as it is now. The plan is made before the installer
	/// creates the account, so for a new account the home is only known when asked here.
	pub fn home(&self) -> Option<PathBuf> {
		self.service_home
			.clone()
			.or_else(|| crate::accounts::passwd(&self.service).map(|a| a.home))
	}
}

fn toml_quote(value: &str) -> String {
	// A literal string: no escapes. A value with a single quote uses a basic string.
	if !value.contains('\'') {
		format!("'{value}'")
	} else {
		format!("\"{}\"", value.replace('\\', "\\\\").replace('"', "\\\""))
	}
}

fn toml_list(items: &[String]) -> String {
	format!(
		"[{}]",
		items.iter().map(|i| toml_quote(i)).collect::<Vec<_>>().join(", ")
	)
}

/// Whether a trusted-proxies list names only this machine (or nothing).
pub fn proxies_are_loopback(list: &str) -> bool {
	list.split([',', ' '])
		.filter(|p| !p.is_empty())
		.all(|p| matches!(p, "127.0.0.1" | "::1" | "localhost" | "127.0.0.1/32" | "::1/128"))
}

/// The address the website listens on, and why a combination is refused.
pub fn web_host(s: &Settings) -> Result<Option<String>, (String, String, String)> {
	let remote = s.is_true("PYP_REMOTE");
	let auth = s.or("PYP_AUTH", "none");
	if s.is_false("PYP_REMOTE") && s.has("PYP_SLURM_HOST") {
		return Err((
			"PYP_REMOTE=false with a SLURM login host.".to_string(),
			format!(
				"Compute nodes on {} must reach this website, and 127.0.0.1 is this machine only.",
				s.get("PYP_SLURM_HOST")
			),
			"Set PYP_REMOTE=true with PYP_AUTH=login, or drop PYP_SLURM_HOST for a workstation install."
				.to_string(),
		));
	}
	if remote && auth == "none" && !s.is_true("PYP_REMOTE_UNAUTHENTICATED_OK") {
		return Err((
			"Remote access without a login is refused.".to_string(),
			"PYP_REMOTE=true would publish an unauthenticated website on the network.".to_string(),
			"Set PYP_AUTH=login, or set PYP_REMOTE_UNAUTHENTICATED_OK=true if you mean to.".to_string(),
		));
	}
	if auth == "reverse-proxy" && proxies_are_loopback(s.get("PYP_TRUSTED_PROXIES")) {
		if remote {
			return Err((
				"Remote access is refused while reverse-proxy login trusts only this machine.".to_string(),
				"PYP_REMOTE=true would expose the website, and the user header is trusted from loopback only."
					.to_string(),
				"Set PYP_TRUSTED_PROXIES to the proxy address, or do not set PYP_REMOTE.".to_string(),
			));
		}
		return Ok(Some("127.0.0.1".to_string()));
	}
	if remote {
		return Ok(Some(s.or("PYP_HOST", "0.0.0.0").to_string()));
	}
	if s.has("PYP_HOST") {
		return Ok(Some(s.get("PYP_HOST").to_string()));
	}
	Ok(None)
}

/// The key the website uses to reach the SLURM login host: the ed25519 key the installer
/// creates, unless only an RSA key exists (that one is the website's own default).
pub fn slurm_key(home: &Path) -> Option<PathBuf> {
	let ed = home.join(".ssh/id_ed25519");
	if ed.is_file() || !home.join(".ssh/id_rsa").is_file() {
		Some(ed)
	} else {
		None
	}
}

/// A fresh config.toml.
pub fn config_toml(f: &Facts, s: &Settings, binds: &[PathBuf], host: Option<&str>) -> String {
	let binds: Vec<String> = binds.iter().map(|b| b.display().to_string()).collect();
	let mut t = String::new();
	t.push_str("[pyp]\n\n");
	t.push_str("# fast storage for temporary files, ideally local to the compute node\n");
	t.push_str(&format!(
		"scratch = {}\n\n",
		toml_quote(&f.scratch.display().to_string())
	));
	t.push_str("# add folder paths into this list to make your data visible to nextPYP\n");
	t.push_str(&format!("binds = {}\n\n\n", toml_list(&binds)));
	t.push_str("[web]\n\n");
	if let Some(host) = host {
		t.push_str(&format!("host = {}\n\n", toml_quote(host)));
	}
	t.push_str("# Storage space for website files, database, etc.\n");
	t.push_str("# For best performance, this should be on a filesystem local to the web server.\n");
	t.push_str(&format!(
		"localDir = {}\n\n",
		toml_quote(&f.local.display().to_string())
	));
	t.push_str("# Storage space for files shared between the web server and the data processing jobs.\n");
	t.push_str("# This area should have a lot of available space for large files\n");
	t.push_str("# and should be writable by the account running nextpyp.\n");
	t.push_str(&format!(
		"sharedDir = {}\n\n",
		toml_quote(&f.shared.display().to_string())
	));
	t.push_str("# Storage space for the executables needed by data processing jobs,\n");
	t.push_str("# and the configuration (like this file) shared between the web server and the data processing jobs.\n");
	t.push_str("# This area should be read-only to the account running nextpyp.\n");
	t.push_str(&format!(
		"sharedExecDir = {}\n\n",
		toml_quote(&f.shared_exec.display().to_string())
	));
	t.push_str("# directories for workflow files\n");
	t.push_str(&format!(
		"workflowDirs = {}\n\n",
		toml_list(&[f.here.join("workflows").display().to_string()])
	));
	let webhost = if s.has("PYP_WEBHOST") {
		Some(s.get("PYP_WEBHOST").to_string())
	} else if s.has("PYP_SLURM_HOST") || s.is_true("PYP_SLURM_LOCAL") {
		Some(format!("http://{}:8080", crate::lock::hostname()))
	} else {
		None
	};
	if let Some(webhost) = webhost {
		t.push_str(&format!("webhost = {}\n\n", toml_quote(&webhost)));
	}
	t.push_str("# authentication mode: how to log into the website\n");
	t.push_str("# disable authentication entirely in single-user mode\n");
	t.push_str(&format!("auth = \"{}\"\n\n", s.or("PYP_AUTH", "none")));
	t.push_str("# How the website becomes the linked operating-system user.\n");
	t.push_str("# setuid keeps a per-user helper on the shared filesystem.\n");
	t.push_str("# sudo is the default for a new install.\n");
	t.push_str(&format!(
		"userSwitch = \"{}\"\n\n",
		s.or("PYP_USER_SWITCH", "sudo")
	));
	t.push_str("# PATH for commands the sudo helper runs. secure_path omits /usr/local/bin.\n");
	t.push_str(&format!(
		"jobPath = \"{}\"\n\n",
		s.or(
			"PYP_JOB_PATH",
			"/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
		)
	));
	t.push_str(&format!(
		"usersGroup = \"{}\"\n",
		s.or("PYP_USERS_GROUP", "nextpyp-users")
	));
	if s.has("PYP_TRUSTED_PROXIES") {
		let list: Vec<String> = s
			.get("PYP_TRUSTED_PROXIES")
			.split([',', ' '])
			.filter(|p| !p.is_empty())
			.map(str::to_string)
			.collect();
		t.push_str(&format!("\ntrustedProxies = {}\n", toml_list(&list)));
	}
	if s.has("PYP_SLURM_HOST") || s.is_true("PYP_SLURM_LOCAL") {
		t.push_str("\n[slurm]\n\n");
		t.push_str(&format!(
			"templatesDir = {}\n",
			toml_quote(&f.here.join("templates").display().to_string())
		));
		if s.is_true("PYP_SLURM_LOCAL") {
			t.push_str("# This machine submits with local sbatch. No login host is set.\n");
		} else {
			t.push_str(&format!("host = {}\n", toml_quote(s.get("PYP_SLURM_HOST"))));
			if let Some(key) = f.home().as_deref().and_then(slurm_key) {
				t.push_str("# SSH key the website uses to reach the login host.\n");
				t.push_str(&format!("key = {}\n", toml_quote(&key.display().to_string())));
			}
		}
		if s.has("PYP_SLURM_PATH") {
			t.push_str(&format!("path = {}\n", toml_quote(s.get("PYP_SLURM_PATH"))));
		}
	}
	t
}

/// A proxy address that carries user:password@ is a secret.
pub fn proxy_is_secret(value: &str) -> bool {
	value
		.split_once("://")
		.map(|(_, rest)| {
			rest.split('/')
				.next()
				.is_some_and(|a| a.contains('@') && a.contains(':'))
		})
		.unwrap_or(false)
}

/// install.env: what the service and later commands need to know about this install. Read as
/// `KEY=value` data by systemd (EnvironmentFile) and by nextpyp; never executed.
/// Returns the text and whether it holds a secret (then the file is not world-readable).
pub fn install_env(
	f: &Facts,
	s: &Settings,
	gpu: (bool, bool),
	proxies: &[(String, String)],
) -> (String, bool) {
	let mut t = String::new();
	let mut secret = false;
	t.push_str(&format!("PYP_USER={}\n", f.service));
	t.push_str(&format!("PYP_GROUP={}\n", f.group));
	t.push_str(&format!("PYP_LOCAL={}\n", f.local.display()));
	t.push_str(&format!("PYP_SHARED_DATA={}\n", f.shared.display()));
	t.push_str(&format!("PYP_SHARED_EXEC={}\n", f.shared_exec.display()));
	for key in settings::RECORDED {
		let mut value = s.get(key).to_string();
		if *key == "PYP_NV" && value.is_empty() && gpu.0 {
			value = "true".to_string();
		}
		if *key == "PYP_ROCM" && value.is_empty() && gpu.1 {
			value = "true".to_string();
		}
		if *key == "PYP_SCRATCH" && value.is_empty() {
			value = f.scratch.display().to_string();
		}
		if value.is_empty() || !settings::plain_value(&value) {
			continue;
		}
		t.push_str(&format!("{key}={value}\n"));
	}
	for (key, value) in proxies {
		if value.is_empty() || !settings::plain_value(value) {
			continue;
		}
		if proxy_is_secret(value) {
			secret = true;
		}
		t.push_str(&format!("{key}={value}\n"));
	}
	(t, secret)
}

/// The unit of the website. `%t` is /run for the system manager, so the condition is the
/// inhibit file an upgrade holds while it switches releases: a start that arrives then is
/// skipped, not failed.
pub fn service_unit(f: &Facts) -> String {
	format!(
		"[Unit]\n\
		Description=nextPYP\n\
		ConditionPathExists=!/run/nextpyp/inhibit\n\
		StartLimitIntervalSec=60\n\
		StartLimitBurst=3\n\
		\n\
		[Service]\n\
		Type=forking\n\
		TimeoutStartSec=300\n\
		TimeoutStopSec=180\n\
		Restart=always\n\
		RestartSec=1\n\
		User={}\n\
		EnvironmentFile=-{}/install.env\n\
		ExecStart={} start\n\
		ExecStop={} stop\n\
		\n\
		[Install]\n\
		WantedBy=multi-user.target\n",
		f.service,
		f.here.display(),
		f.launcher.display(),
		f.launcher.display()
	)
}

/// The per-user unit of an install without root.
pub fn user_unit(here: &Path) -> String {
	format!(
		"[Unit]\n\
		Description=nextPYP\n\
		ConditionPathExists=!%t/nextpyp/inhibit\n\
		\n\
		[Service]\n\
		Type=forking\n\
		TimeoutStartSec=300\n\
		TimeoutStopSec=180\n\
		ExecStart={0}/nextpyp start\n\
		ExecStop={0}/nextpyp stop\n\
		\n\
		[Install]\n\
		WantedBy=default.target\n",
		here.display()
	)
}

/// The unit that downloads the compute container. Not enabled: it is started once. When the
/// container of the installed release is already there, the command it runs sees that and
/// ends at once. Type=simple, because systemd
/// before 244 (EL8) refuses a oneshot unit that has Restart=.
pub fn fetch_unit(f: &Facts) -> String {
	let mut t = String::from(
		"[Unit]\nDescription=Download the nextPYP compute container\nAfter=network-online.target\nWants=network-online.target\n",
	);
	t.push_str("\n[Service]\nType=simple\nRestart=on-failure\nRestartSec=60\nTimeoutStartSec=infinity\n");
	t.push_str(&format!("EnvironmentFile=-{}/install.env\n", f.here.display()));
	if !f.owner.is_empty() && f.owner != "root" {
		t.push_str(&format!("User={}\n", f.owner));
	}
	t.push_str(&format!("ExecStart={} fetch-containers\n", f.launcher.display()));
	t.push_str("# Watch the same progress with: nextpyp fetch-status\n");
	t
}

/// The HTTPS reverse proxy for a public domain name. It runs the proxy container of the
/// release in use, straight from `current`, so an upgrade brings its proxy along.
pub fn rprox_unit(here: &Path, domain: &str) -> String {
	format!(
		"[Unit]\n\
		Description=nextPYP-rprox\n\
		After=network-online.target\n\
		Wants=network-online.target\n\
		\n\
		[Service]\n\
		Type=forking\n\
		TimeoutStartSec=300\n\
		Restart=always\n\
		RestartSec=1\n\
		SuccessExitStatus=SIGKILL\n\
		WorkingDirectory={0}/current\n\
		ExecStart={0}/current/startrprox {domain}\n\
		ExecStop={0}/current/stoprprox\n\
		\n\
		[Install]\n\
		WantedBy=multi-user.target\n",
		here.display()
	)
}

pub fn prune_units(f: &Facts) -> (String, String) {
	let mut service = String::from(
		"[Unit]\nDescription=Remove the previous nextPYP container when no job holds it\n\n[Service]\nType=oneshot\n",
	);
	if !f.owner.is_empty() && f.owner != "root" {
		service.push_str(&format!("User={}\n", f.owner));
	}
	service.push_str(&format!("ExecStart={} prune --when-idle\n", f.launcher.display()));
	let timer = "[Unit]\nDescription=Hourly removal of an idle previous nextPYP container\n\n[Timer]\nOnCalendar=hourly\nPersistent=true\n\n[Install]\nWantedBy=timers.target\n".to_string();
	(service, timer)
}

pub fn logrotate(local: &Path) -> String {
	let l = local.display();
	format!(
		"{l}/logs/*.log {l}/logs/micromon {l}/logs/superd {l}/logs/mongod {{\n    weekly\n    rotate 8\n    compress\n    missingok\n    notifempty\n    copytruncate\n}}\n"
	)
}

/// The rule that lets the website run the user-processor helper as members of the users group.
/// Every name in it has passed `accounts::valid_name`, and the helper path comes from the
/// path table, so nothing in the rule was typed by a person.
pub fn sudoers(service: &str, users_group: &str, helper: &Path) -> String {
	format!(
		"Defaults!{0} !requiretty, !use_pty, env_reset\n{service} ALL=(%{users_group}) NOPASSWD: {0}\n",
		helper.display()
	)
}

/// System paths the root steps write to.
#[derive(Debug, Clone)]
pub struct SystemPaths {
	pub launcher: PathBuf,
	pub host_processor: PathBuf,
	pub unit_dir: PathBuf,
	pub sudoers: PathBuf,
	pub helper: PathBuf,
	pub logrotate: PathBuf,
	pub install_link: PathBuf,
}

/// Accounts and folders: before anything is downloaded.
pub fn early_steps(f: &Facts, s: &Settings, storage: Option<&Path>) -> Vec<Step> {
	let mut steps = Vec::new();
	let admin_group = s.get("PYP_ADMIN_GROUP");
	if f.group != f.service {
		steps.push(Step::run(
			format!("Create the service group {}.", f.group),
			"groupadd",
			&["--system", &f.group],
			Unless::GroupExists(f.group.clone()),
		));
		steps.push(Step::run(
			format!("Create the service account {} when it does not exist.", f.service),
			"useradd",
			&[
				"--system",
				"--gid",
				&f.group,
				"--shell",
				"/usr/sbin/nologin",
				&f.service,
			],
			Unless::AccountExists(f.service.clone()),
		));
	} else {
		steps.push(Step::run(
			format!("Create the service account {} when it does not exist.", f.service),
			"useradd",
			&[
				"--system",
				"--user-group",
				"--shell",
				"/usr/sbin/nologin",
				&f.service,
			],
			Unless::AccountExists(f.service.clone()),
		));
	}
	let owned = |path: &Path, what: &str| -> Step {
		Step::new(
			format!("Create the {what} and give it to {}.", f.owner),
			Action::Dir {
				path: path.to_path_buf(),
				owner: f.owner.clone(),
				group: admin_group.to_string(),
				mode: if admin_group.is_empty() {
					None
				} else {
					Some(0o2775)
				},
			},
		)
	};
	steps.push(owned(&f.here, "install directory"));
	if let Some(storage) = storage {
		if storage != f.here {
			steps.push(owned(storage, "storage folder"));
		}
	}
	steps
}

/// What lets the website run jobs as a linked user through sudo: the helper in a root-owned
/// place, the group whose members it may act as, and the rule that says so. Also used on a
/// SLURM login node, which has no socket folder.
pub fn helper_steps(
	service: &str,
	service_group: &str,
	users_group: &str,
	helper_source: &Path,
	sock: Option<&Path>,
	p: &SystemPaths,
) -> Vec<Step> {
	let mut steps = vec![
		Step::new(
			"Create the directory for the user-processor helper.",
			Action::Dir {
				path: crate::fsx::parent(&p.helper).to_path_buf(),
				owner: "root".to_string(),
				group: "root".to_string(),
				mode: Some(0o755),
			},
		),
		Step::new(
			"Install the user-processor helper. It is not setuid.",
			Action::Copy {
				from: helper_source.to_path_buf(),
				to: p.helper.clone(),
				mode: 0o755,
			},
		),
		Step::run(
			format!("Create the group {users_group}. Membership is who the website may act as."),
			"groupadd",
			&["--system", users_group],
			Unless::GroupExists(users_group.to_string()),
		),
		Step::new(
			format!("Allow {service} to run the helper as members of %{users_group}."),
			Action::Write {
				path: p.sudoers.clone(),
				mode: 0o440,
				content: sudoers(service, users_group, &p.helper),
				check: Some(vec!["visudo".to_string(), "-cf".to_string()]),
			},
		),
	];
	if let Some(sock) = sock {
		steps.push(Step::new(
			format!(
				"Give {} to the service group, setgid, so a helper's socket stays in that group.",
				sock.display()
			),
			Action::Access {
				path: sock.to_path_buf(),
				group: service_group.to_string(),
				add_mode: 0o2000,
			},
		));
	}
	steps
}

/// The integration with the operating system: after the release is in place.
pub fn late_steps(f: &Facts, s: &Settings, p: &SystemPaths) -> Vec<Step> {
	let mut steps = Vec::new();
	steps.push(Step::new(
		"Install the nextpyp command: a launcher that runs the installed release.",
		Action::Write {
			path: p.launcher.clone(),
			mode: 0o755,
			content: crate::actor::launcher_text(&f.here),
			check: None,
		},
	));
	steps.push(Step::new(
		"Point the host processor command at the installed release.",
		Action::Link {
			target: f.here.join("host-processor"),
			link: p.host_processor.clone(),
		},
	));
	if s.or("PYP_USER_SWITCH", "sudo") != "setuid" {
		steps.extend(helper_steps(
			&f.service,
			&f.group,
			s.or("PYP_USERS_GROUP", "nextpyp-users"),
			&f.here.join("user-processor"),
			Some(&f.local.join("sock")),
			p,
		));
	}
	steps.push(Step::new(
		"Install the systemd unit of the website.",
		Action::Write {
			path: p.unit_dir.join("nextPYP.service"),
			mode: 0o644,
			content: service_unit(f),
			check: None,
		},
	));
	steps.push(Step::new(
		"Install the unit that downloads the compute container. It is not enabled.",
		Action::Write {
			path: p.unit_dir.join("nextPYP-fetch.service"),
			mode: 0o644,
			content: fetch_unit(f),
			check: None,
		},
	));
	// On unless turned off: where the website runs as another account than the install owner,
	// this timer is the only thing that removes the previous container (the website may not).
	if !s.is_false("PYP_PRUNE_TIMER") {
		let (service, timer) = prune_units(f);
		steps.push(Step::new(
			"Install the hourly prune service.",
			Action::Write {
				path: p.unit_dir.join("nextPYP-prune.service"),
				mode: 0o644,
				content: service,
				check: None,
			},
		));
		steps.push(Step::new(
			"Install the hourly prune timer.",
			Action::Write {
				path: p.unit_dir.join("nextPYP-prune.timer"),
				mode: 0o644,
				content: timer,
				check: None,
			},
		));
	}
	if s.has("PYP_DOMAIN") {
		steps.push(Step::new(
			format!(
				"Install the unit of the HTTPS reverse proxy for {}.",
				s.get("PYP_DOMAIN")
			),
			Action::Write {
				path: p.unit_dir.join("nextPYP-rprox.service"),
				mode: 0o644,
				content: rprox_unit(&f.here, s.get("PYP_DOMAIN")),
				check: None,
			},
		));
	}
	steps.push(Step::run(
		"Reload systemd.",
		"systemctl",
		&["daemon-reload"],
		Unless::Never,
	));
	if s.has("PYP_DOMAIN") {
		steps.push(
			Step::run(
				"Start the HTTPS reverse proxy now and at boot.",
				"systemctl",
				&["enable", "--now", "nextPYP-rprox"],
				Unless::Never,
			)
			.optional(),
		);
	}
	if !s.is_false("PYP_USER_SERVICE") {
		steps.push(Step::run(
			"Enable nextPYP at boot.",
			"systemctl",
			&["enable", "nextPYP"],
			Unless::UnitEnabled("nextPYP".to_string()),
		));
	}
	if !s.is_false("PYP_PRUNE_TIMER") {
		steps.push(
			Step::run(
				"Enable the hourly prune timer.",
				"systemctl",
				&["enable", "--now", "nextPYP-prune.timer"],
				Unless::UnitEnabled("nextPYP-prune.timer".to_string()),
			)
			.optional(),
		);
	}
	if crate::fsx::parent(&p.logrotate).is_dir() {
		steps.push(Step::new(
			"Rotate the website logs weekly.",
			Action::Write {
				path: p.logrotate.clone(),
				mode: 0o644,
				content: logrotate(&f.local),
				check: None,
			},
		));
	}
	// Last: this link is how the machine finds its install, so it only ever points at one
	// that is complete.
	if f.here != p.install_link {
		steps.push(Step::new(
			format!("Record the install directory as {}.", p.install_link.display()),
			Action::Link {
				target: f.here.clone(),
				link: p.install_link.clone(),
			},
		));
	}
	steps
}

/// Apptainer and a downloader, from the distribution's signed packages. Nothing is fetched
/// from a web page and run as root.
pub fn deps_steps(
	os_release: &str,
	need_apptainer: bool,
	need_downloader: bool,
) -> Result<Vec<Step>, String> {
	let field = |key: &str| -> String {
		os_release
			.lines()
			.find_map(|l| l.strip_prefix(&format!("{key}=")))
			.map(|v| v.trim_matches('"').to_string())
			.unwrap_or_default()
	};
	let id = field("ID");
	let like = field("ID_LIKE");
	let family = |name: &str| id == name || like.split_whitespace().any(|l| l == name);
	let mut steps = Vec::new();
	if !need_apptainer && !need_downloader {
		return Ok(steps);
	}
	if family("rhel") || family("fedora") || family("centos") {
		if need_apptainer && id != "fedora" {
			steps.push(Step::run(
				"Enable the EPEL repository, which provides Apptainer.",
				"dnf",
				&["install", "-y", "epel-release"],
				Unless::ProgramExists("apptainer".to_string()),
			));
		}
		if need_apptainer {
			steps.push(Step::run(
				"Install Apptainer.",
				"dnf",
				&["install", "-y", "apptainer"],
				Unless::ProgramExists("apptainer".to_string()),
			));
		}
		if need_downloader {
			steps.push(Step::run(
				"Install wget.",
				"dnf",
				&["install", "-y", "wget"],
				Unless::ProgramExists("wget".to_string()),
			));
		}
		return Ok(steps);
	}
	if id == "ubuntu" {
		if need_downloader {
			steps.push(Step::run(
				"Install wget.",
				"apt-get",
				&["install", "-y", "wget"],
				Unless::ProgramExists("wget".to_string()),
			));
		}
		if need_apptainer {
			steps.push(Step::run(
				"Install the tool that adds a package archive.",
				"apt-get",
				&["install", "-y", "software-properties-common"],
				Unless::ProgramExists("add-apt-repository".to_string()),
			));
			steps.push(Step::run(
				"Add the Apptainer project's signed package archive.",
				"add-apt-repository",
				&["-y", "ppa:apptainer/ppa"],
				Unless::ProgramExists("apptainer".to_string()),
			));
			steps.push(Step::run(
				"Read the package lists.",
				"apt-get",
				&["update"],
				Unless::ProgramExists("apptainer".to_string()),
			));
			steps.push(Step::run(
				"Install Apptainer.",
				"apt-get",
				&["install", "-y", "apptainer"],
				Unless::ProgramExists("apptainer".to_string()),
			));
		}
		return Ok(steps);
	}
	if family("debian") && !need_apptainer {
		steps.push(Step::run(
			"Install wget.",
			"apt-get",
			&["install", "-y", "wget"],
			Unless::ProgramExists("wget".to_string()),
		));
		return Ok(steps);
	}
	Err(format!(
		"PYP_INSTALL_DEPS=true does not know a signed package source for Apptainer on {}",
		if id.is_empty() {
			"this operating system"
		} else {
			&id
		}
	))
}

#[cfg(test)]
mod tests {
	use super::*;

	fn facts() -> Facts {
		Facts {
			here: PathBuf::from("/opt/nextpyp"),
			version: "1.2.3".to_string(),
			owner: "alice".to_string(),
			service: "nextpyp".to_string(),
			group: "nextpyp".to_string(),
			local: PathBuf::from("/data/local"),
			shared: PathBuf::from("/data/shared"),
			shared_exec: PathBuf::from("/data/sharedExec"),
			scratch: PathBuf::from("/data/scratch"),
			service_home: Some(PathBuf::from("/nonexistent/home")),
			launcher: PathBuf::from("/usr/bin/nextpyp"),
		}
	}

	#[test]
	fn the_default_config_is_the_historical_one() {
		let s = Settings::default();
		let text = config_toml(&facts(), &s, &[], None);
		assert!(text.starts_with("[pyp]\n\n# fast storage"));
		assert!(text.contains("scratch = '/data/scratch'\n"));
		assert!(text.contains("binds = []\n"));
		assert!(text.contains("workflowDirs = ['/opt/nextpyp/workflows']\n"));
		assert!(text.contains("auth = \"none\"\n"));
		assert!(text.contains("userSwitch = \"sudo\"\n"));
		assert!(text.contains("usersGroup = \"nextpyp-users\"\n"));
		assert!(!text.contains("[slurm]"));
		assert!(!text.contains("host ="));
		// Every value can be read back by the reader the rest of the program uses.
		assert_eq!(
			crate::tree::web_get(&text, "localDir").as_deref(),
			Some("/data/local")
		);
	}

	#[test]
	fn a_cluster_config_names_the_login_host_and_the_key() {
		let s = Settings::from_pairs(&[
			("PYP_SLURM_HOST", "login01"),
			("PYP_SLURM_PATH", "/opt/slurm/bin"),
			("PYP_REMOTE", "true"),
			("PYP_AUTH", "login"),
			("PYP_BINDS", "/data/a:/data/b"),
		]);
		let host = web_host(&s).unwrap();
		assert_eq!(host.as_deref(), Some("0.0.0.0"));
		let binds = vec![PathBuf::from("/data/a"), PathBuf::from("/data/it's")];
		let text = config_toml(&facts(), &s, &binds, host.as_deref());
		assert!(text.contains("binds = ['/data/a', \"/data/it's\"]\n"), "{text}");
		assert!(text.contains("host = '0.0.0.0'\n"));
		assert!(text.contains("\n[slurm]\n\ntemplatesDir = '/opt/nextpyp/templates'\nhost = 'login01'\n"));
		assert!(text.contains("key = '/nonexistent/home/.ssh/id_ed25519'\n"));
		assert!(text.contains("path = '/opt/slurm/bin'\n"));
		assert!(text.contains("webhost = 'http://"));
	}

	#[test]
	fn unsafe_network_combinations_are_refused() {
		let open = Settings::from_pairs(&[("PYP_REMOTE", "true")]);
		assert!(web_host(&open).unwrap_err().0.contains("without a login"));
		let meant =
			Settings::from_pairs(&[("PYP_REMOTE", "true"), ("PYP_REMOTE_UNAUTHENTICATED_OK", "true")]);
		assert!(web_host(&meant).is_ok());
		let cluster_local = Settings::from_pairs(&[("PYP_REMOTE", "false"), ("PYP_SLURM_HOST", "login01")]);
		assert!(web_host(&cluster_local)
			.unwrap_err()
			.0
			.contains("SLURM login host"));
		let proxy = Settings::from_pairs(&[("PYP_AUTH", "reverse-proxy")]);
		assert_eq!(web_host(&proxy).unwrap().as_deref(), Some("127.0.0.1"));
		let proxy_remote = Settings::from_pairs(&[("PYP_AUTH", "reverse-proxy"), ("PYP_REMOTE", "true")]);
		assert!(web_host(&proxy_remote).is_err());
		let proxy_named = Settings::from_pairs(&[
			("PYP_AUTH", "reverse-proxy"),
			("PYP_REMOTE", "true"),
			("PYP_TRUSTED_PROXIES", "10.0.0.5"),
		]);
		assert_eq!(web_host(&proxy_named).unwrap().as_deref(), Some("0.0.0.0"));
		assert_eq!(web_host(&Settings::default()).unwrap(), None);
	}

	#[test]
	fn install_env_is_plain_data_and_knows_a_secret() {
		let s = Settings::from_pairs(&[("PYP_STORAGE", "/data"), ("PYP_BINDS", "bad\nPYP_USER=root")]);
		let (text, secret) = install_env(
			&facts(),
			&s,
			(true, false),
			&[("https_proxy".to_string(), "http://proxy:3128".to_string())],
		);
		assert!(text.starts_with("PYP_USER=nextpyp\nPYP_GROUP=nextpyp\nPYP_LOCAL=/data/local\n"));
		assert!(text.contains("PYP_STORAGE=/data\n"));
		assert!(text.contains("PYP_NV=true\n"));
		assert!(text.contains("PYP_SCRATCH=/data/scratch\n"));
		assert!(!text.contains("PYP_ROCM"));
		assert!(!text.contains("PYP_BINDS"));
		assert_eq!(text.matches("PYP_USER=").count(), 1);
		assert!(!secret);
		let (_, secret) = install_env(
			&facts(),
			&s,
			(false, false),
			&[("https_proxy".to_string(), "http://me:pw@proxy:3128".to_string())],
		);
		assert!(secret);
		assert!(!proxy_is_secret("http://proxy:3128/a@b:c"));
	}

	#[test]
	fn the_units_run_the_launcher_and_hold_off_during_a_switch() {
		let unit = service_unit(&facts());
		assert!(unit.contains("ConditionPathExists=!/run/nextpyp/inhibit\n"));
		assert!(unit.contains("User=nextpyp\n"));
		assert!(unit.contains("ExecStart=/usr/bin/nextpyp start\n"));
		assert!(unit.contains("EnvironmentFile=-/opt/nextpyp/install.env\n"));
		let fetch = fetch_unit(&facts());
		assert!(fetch.contains("Type=simple\n"));
		assert!(!fetch.contains("ConditionPathExists"));
		assert!(fetch.contains("User=alice\n"));
		assert!(user_unit(Path::new("/home/a/nextpyp")).contains("ExecStart=/home/a/nextpyp/nextpyp start\n"));
		let rule = sudoers(
			"nextpyp",
			"nextpyp-users",
			Path::new("/usr/libexec/nextpyp/user-processor"),
		);
		assert_eq!(
			rule,
			"Defaults!/usr/libexec/nextpyp/user-processor !requiretty, !use_pty, env_reset\nnextpyp ALL=(%nextpyp-users) NOPASSWD: /usr/libexec/nextpyp/user-processor\n"
		);
	}

	#[test]
	fn a_domain_gets_a_reverse_proxy_that_follows_the_release_in_use() {
		let unit = rprox_unit(Path::new("/opt/nextpyp"), "nextpyp.example.org");
		assert!(unit.contains("WorkingDirectory=/opt/nextpyp/current\n"));
		assert!(unit.contains("ExecStart=/opt/nextpyp/current/startrprox nextpyp.example.org\n"));
		assert!(unit.contains("ExecStop=/opt/nextpyp/current/stoprprox\n"));
		let s = Settings::from_pairs(&[("PYP_DOMAIN", "nextpyp.example.org")]);
		let p = SystemPaths {
			launcher: PathBuf::from("/usr/bin/nextpyp"),
			host_processor: PathBuf::from("/usr/bin/nextpyp-host-processor"),
			unit_dir: PathBuf::from("/etc/systemd/system"),
			sudoers: PathBuf::from("/etc/sudoers.d/nextpyp"),
			helper: PathBuf::from("/usr/libexec/nextpyp/user-processor"),
			logrotate: PathBuf::from("/nonexistent/logrotate.d/nextpyp"),
			install_link: PathBuf::from("/opt/nextpyp"),
		};
		let shells: Vec<String> = late_steps(&facts(), &s, &p)
			.iter()
			.map(|s| s.action.shell())
			.collect();
		let unit_at = shells
			.iter()
			.position(|s| s.contains("nextPYP-rprox.service"))
			.unwrap();
		let reload_at = shells
			.iter()
			.position(|s| s == "systemctl daemon-reload")
			.unwrap();
		let start_at = shells
			.iter()
			.position(|s| s == "systemctl enable --now nextPYP-rprox")
			.unwrap();
		assert!(unit_at < reload_at && reload_at < start_at);
		assert!(!late_steps(&facts(), &Settings::default(), &p)
			.iter()
			.any(|s| s.action.shell().contains("rprox")));
	}

	#[test]
	fn dependencies_come_from_signed_packages_or_not_at_all() {
		let el = "NAME=\"Rocky Linux\"\nID=\"rocky\"\nID_LIKE=\"rhel centos fedora\"\n";
		let steps = deps_steps(el, true, true).unwrap();
		let shells: Vec<String> = steps.iter().map(|s| s.action.shell()).collect();
		assert_eq!(
			shells,
			vec![
				"dnf install -y epel-release",
				"dnf install -y apptainer",
				"dnf install -y wget"
			]
		);
		let ubuntu = "ID=ubuntu\nID_LIKE=debian\n";
		let shells: Vec<String> = deps_steps(ubuntu, true, false)
			.unwrap()
			.iter()
			.map(|s| s.action.shell())
			.collect();
		assert!(shells.contains(&"add-apt-repository -y ppa:apptainer/ppa".to_string()));
		assert!(!shells.iter().any(|s| s.contains("http")));
		assert!(deps_steps("ID=debian\n", true, false).is_err());
		assert!(deps_steps("ID=debian\n", false, true).is_ok());
		assert!(deps_steps("ID=weird\n", false, false).unwrap().is_empty());
	}

	#[test]
	fn the_root_steps_end_with_the_install_link() {
		let s = Settings::default();
		let p = SystemPaths {
			launcher: PathBuf::from("/usr/bin/nextpyp"),
			host_processor: PathBuf::from("/usr/bin/nextpyp-host-processor"),
			unit_dir: PathBuf::from("/etc/systemd/system"),
			sudoers: PathBuf::from("/etc/sudoers.d/nextpyp"),
			helper: PathBuf::from("/usr/libexec/nextpyp/user-processor"),
			logrotate: PathBuf::from("/nonexistent/logrotate.d/nextpyp"),
			install_link: PathBuf::from("/opt/nextpyp-link"),
		};
		let steps = late_steps(&facts(), &s, &p);
		assert!(matches!(steps.last().unwrap().action, Action::Link { .. }));
		assert!(steps
			.iter()
			.any(|s| matches!(&s.action, Action::Write { check: Some(c), .. } if c[0] == "visudo")));
		// The prune timer is on unless turned off.
		let has_timer = |s: &Settings| {
			late_steps(&facts(), s, &p)
				.iter()
				.any(|step| step.what.contains("prune timer"))
		};
		assert!(has_timer(&Settings::default()));
		assert!(!has_timer(&Settings::from_pairs(&[("PYP_PRUNE_TIMER", "false")])));
		let setuid = Settings::from_pairs(&[("PYP_USER_SWITCH", "setuid")]);
		assert!(!late_steps(&facts(), &setuid, &p)
			.iter()
			.any(|s| s.what.contains("helper")));
		let early = early_steps(&facts(), &s, Some(Path::new("/data")));
		assert!(early[0]
			.action
			.shell()
			.starts_with("useradd --system --user-group"));
		assert_eq!(early.len(), 3);
	}
}
