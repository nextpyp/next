//! `nextpyp install --cli`: the command-line tools (pyp, psp, csp ...) without the website.
//!
//! The same machinery as the web installer, in a smaller shape: the release is fetched and
//! checked against the signed manifest into `releases/<relid>`, `current` points at it, and
//! the commands in the install directory are links through `current`, so a later run for a
//! newer version switches in one step and the previous release stays to go back to. The
//! compute container is this install's own (downloaded with progress, resumed, verified), or
//! a web install's, used by reference. Nothing here needs root.

use std::fs;
use std::io::IsTerminal;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{Context as _, Result};

use crate::code;
use crate::container::{self, Store};
use crate::failure::{exit, Failure};
use crate::fsx;
use crate::layout;
use crate::paths::SysPaths;
use crate::proc;
use crate::release::Source;
use crate::svc;
use crate::tree::{Installed, Tree};
use crate::ui;
use crate::upgrade::{self, InstallLock};

pub struct Options {
	pub here: PathBuf,
	pub version: String,
	pub rollback: bool,
	/// The commands are already on PATH (they came in a Python wheel): only the container
	/// and config.toml are set up.
	pub container_only: bool,
	/// The SHA-256 the container must have, when the caller knows it (the wheel carries it).
	pub container_sha256: Option<String>,
}

/// Command name in the install directory, and the file of `cli/` it runs.
const COMMANDS: &[(&str, &str)] = &[
	("pyp", "launcher"),
	("streampyp", "launcher"),
	("psp", "launcher"),
	("fyp", "launcher"),
	("byp", "launcher"),
	("pcl", "pyp_clean.sh"),
	("csp", "pyp_csp.sh"),
	("pex", "pyp_export.sh"),
	("gyp", "pyp_gain.sh"),
	("pmk", "pyp_mask.sh"),
	("prl", "pyp_prl.sh"),
	("rlp", "pyp_rlp.sh"),
];

fn fail(code: u8, what: impl Into<String>, why: impl Into<String>, fix: impl Into<String>) -> anyhow::Error {
	Failure::new(code, what, why, fix).into()
}

/// A directory that holds the website: the command-line tools must not be installed over it.
pub fn is_web_install(here: &Path) -> bool {
	if ["nextPYP.sif", "nextpyp", "host-processor"]
		.iter()
		.any(|n| fs::symlink_metadata(here.join(n)).is_ok())
	{
		return true;
	}
	match fs::read_to_string(here.join("installed.toml")) {
		Ok(text) => {
			let cli = text
				.lines()
				.any(|l| l.starts_with("profile = \"cli\"") || l.starts_with("container = "));
			!cli
		}
		Err(_) => false,
	}
}

/// The compute container of a web install on this machine, to use by reference.
fn web_container(given: Option<&str>) -> Option<(PathBuf, PathBuf)> {
	let mut candidates: Vec<PathBuf> = Vec::new();
	if let Some(path) = given.filter(|p| !p.is_empty()) {
		candidates.push(PathBuf::from(path));
	}
	if let Ok(paths) = SysPaths::load() {
		candidates.push(paths.get("install-link"));
	}
	for root in candidates {
		if !root.join("installed.toml").is_file() && !root.join("sharedExec").is_dir() {
			continue;
		}
		let Ok(tree) = Tree::open(&root) else {
			continue;
		};
		let container = tree.containers.join(container::FILE);
		if container.exists() {
			return Some((root, container));
		}
	}
	None
}

fn link(target: &Path, at: &Path) -> Result<()> {
	if let Ok(meta) = fs::symlink_metadata(at) {
		if meta.is_dir() && !meta.file_type().is_symlink() {
			// A real directory from an installer before releases: kept beside, not deleted.
			let aside = at.with_file_name(format!(
				".{}.before-releases",
				at.file_name().unwrap_or_default().to_string_lossy()
			));
			let _ = fs::remove_dir_all(&aside);
			fs::rename(at, &aside).with_context(|| format!("could not move {} aside", at.display()))?;
		}
	}
	if fs::read_link(at).ok().as_deref() == Some(target) {
		return Ok(());
	}
	fsx::symlink_atomic(target, at)
}

fn write_record(
	here: &Path,
	version: &str,
	relid: &str,
	container: &str,
	previous: (&str, &str),
) -> Result<()> {
	let mut installed = Installed::default();
	installed.set("version", version);
	installed.set("installedAt", &svc::utc_now());
	installed.set("previousVersion", previous.0);
	installed.set("profile", "cli");
	installed.set("container", container);
	installed.set("release", relid);
	installed.set("previousRelease", previous.1);
	fsx::write_atomic(&here.join("installed.toml"), installed.render().as_bytes(), 0o644)
}

fn rollback(here: &Path) -> Result<u8> {
	let text = fs::read_to_string(here.join("installed.toml")).unwrap_or_default();
	let installed = Installed::parse(&text)?;
	let previous = installed.get("previousRelease").to_string();
	if previous.is_empty() || !layout::release_dir(here, &previous).join("cli").is_dir() {
		return Err(fail(
			exit::REFUSED,
			"No previous version is recorded.",
			"This install has only been installed once, or its previous release was removed.",
			"Install the version you want with its own install-cli.",
		));
	}
	let _lock = InstallLock::take(here)?;
	let old_version = installed.get("previousVersion").to_string();
	layout::set_current(here, &previous)?;
	code_step(here, &previous, installed.get("container"))?;
	if installed.get("container") == "owned" {
		let store = Store::new(&here.join("containers"), &old_version);
		let old = container::name_in_release(&layout::release_dir(here, &previous), &old_version)
			.filter(|name| store.dir.join(name).is_file());
		if let Some(name) = old {
			fsx::symlink_atomic(Path::new(&name), &store.live_link())?;
		} else {
			ui::warn(&format!(
				"The compute container of {old_version} is no longer here; the commands of {old_version} will run on the container of {}.",
				installed.get("version")
			));
		}
	}
	write_record(
		here,
		&old_version,
		&previous,
		installed.get("container"),
		("", ""),
	)?;
	ui::ok(&format!("Rolled back to PYP {old_version}."));
	Ok(exit::OK)
}

/// Where this install's compute container comes from: one named with PYP_CONTAINER_SOURCE, the
/// one of a web install on this machine (both used by reference), or a download of its own,
/// verified. Returns what pyp.sif should point at, and how that is recorded.
fn container_step(here: &Path, version: &str, pin: Option<&str>) -> Result<(PathBuf, String)> {
	let source_setting = std::env::var("PYP_CONTAINER_SOURCE").unwrap_or_default();
	let web = web_container(std::env::var("PYP_WEB_INSTALL").ok().as_deref());
	if !source_setting.is_empty() {
		let path = PathBuf::from(&source_setting);
		if !path.is_absolute() || !path.is_file() {
			return Err(fail(
				exit::USAGE,
				"PYP_CONTAINER_SOURCE does not name a container file.",
				format!("Got: {source_setting}"),
				"Set it to the absolute path of an existing pyp.sif, or leave it unset to download one.",
			));
		}
		ui::say(&format!("Using the container at {}", path.display()));
		return Ok((path.clone(), format!("shared:{}", path.display())));
	}
	if let Some((root, container)) = web {
		ui::say(&format!(
			"Sharing the container of the web install at {}",
			root.display()
		));
		return Ok((container, format!("shared:{}", root.display())));
	}
	ui::say("No web install was found on this machine: this install gets a container of its own.");
	ui::say("To reuse one you already have, run again with PYP_CONTAINER_SOURCE=/path/to/pyp.sif");
	let store = Store::new(&here.join("containers"), version);
	let source = Source::for_version(version);
	let client = match &source {
		Source::Http { .. } => Some(crate::net::Client::detect()?),
		Source::Dist { .. } => None,
	};
	ui::nested(true);
	let fetched = store.fetch(client.as_ref(), source, true, pin);
	ui::nested(false);
	fetched?;
	Ok((
		PathBuf::from("containers").join(container::FILE),
		"owned".to_string(),
	))
}

/// pyp's code for the container pyp.sif points at, behind `here/pyp-code`: this release's own
/// code with a container of its own, the code of the web install whose container is shared,
/// or none (the container's own code runs) for a container named with PYP_CONTAINER_SOURCE.
fn code_step(here: &Path, relid: &str, container_mode: &str) -> Result<()> {
	let at = here.join(code::LINK);
	let target = if container_mode == "owned" {
		let containers = here.join("containers");
		code::converge(here, &containers, relid)?;
		Some(PathBuf::from("containers").join(code::LINK))
	} else {
		container_mode
			.strip_prefix("shared:")
			.map(PathBuf::from)
			.filter(|root| root.is_dir())
			.and_then(|root| Tree::open(&root).ok())
			.map(|tree| tree.containers.join(code::LINK))
			.filter(|link| link.exists())
	};
	match target {
		Some(target) => link(&target, &at),
		None => {
			if fs::symlink_metadata(&at)
				.map(|m| m.file_type().is_symlink())
				.unwrap_or(false)
			{
				fs::remove_file(&at).with_context(|| format!("could not remove {}", at.display()))?;
			}
			Ok(())
		}
	}
}

fn write_config(here: &Path) -> Result<PathBuf> {
	let config = here.join("config.toml");
	if config.is_file() {
		ui::say(&format!(
			"Using the existing configuration file: {}",
			config.display()
		));
	} else {
		let text = fresh_config(
			&here.join(container::FILE),
			&here.join(code::LINK),
			&std::env::var("PYP_BINDS").unwrap_or_default(),
			&std::env::var("PYP_SLURM_HOST").unwrap_or_default(),
		)?;
		fsx::write_atomic(&config, text.as_bytes(), 0o644)?;
		ui::say(&format!("Created the configuration file: {}", config.display()));
		if !text.contains("\nbinds = ") {
			ui::say("The commands see your home directory and the folders listed as pyp.binds in that file. Add the folders that hold your data and your projects before the first run.");
		}
	}
	if let Some(home) = std::env::var_os("HOME").filter(|h| !h.is_empty()) {
		// The pyp launcher binds these three into the container, and Apptainer stops when
		// one of them is missing.
		home_folders(Path::new(&home));
	}
	Ok(config)
}

/// A first config.toml for the command-line tools. The two things people ran into are said
/// in the file itself: a folder that is not in `binds` is not there inside the container
/// (pyp then stops at ".pyp_history: Read-only file system"), and without `slurm.host` the
/// commands run on this machine and submit nothing.
fn fresh_config(container: &Path, code: &Path, binds: &str, slurm_host: &str) -> Result<String> {
	let quote = |v: &str| format!("'{v}'");
	let mut text = format!(
		"[pyp]\ncontainer = {}\n# pyp's code of this release, bound over the container's (skipped when absent)\ncode = {}\nscratch = '/tmp/pyp'\n",
		quote(&container.display().to_string()),
		quote(&code.display().to_string())
	);
	text.push_str("# Folders the commands may read and write, besides your home directory. A command\n");
	text.push_str("# started in a folder that is not listed cannot write there.\n");
	let folders = crate::check::binds(binds).map_err(|why| {
		fail(
			exit::USAGE,
			"PYP_BINDS names a folder that cannot be a data folder.",
			crate::wizard::sentence(&why),
			"Set PYP_BINDS to the folders that hold your data, separated by colons.",
		)
	})?;
	if folders.is_empty() {
		text.push_str("# binds = ['/data']\n");
	} else {
		let list: Vec<String> = folders.iter().map(|f| quote(&f.display().to_string())).collect();
		text.push_str(&format!("binds = [{}]\n", list.join(", ")));
	}
	text.push('\n');
	if slurm_host.trim().is_empty() {
		text.push_str(
			"# Without a [slurm] section the commands run on this machine. To submit to SLURM, name\n",
		);
		text.push_str("# the login host:\n# [slurm]\n# host = 'login.example.org'\n");
	} else {
		let host = crate::check::host(slurm_host).map_err(|why| {
			fail(
				exit::USAGE,
				"PYP_SLURM_HOST is not a host name.",
				crate::wizard::sentence(&why),
				"Set PYP_SLURM_HOST to the name of the SLURM login host.",
			)
		})?;
		text.push_str(&format!("[slurm]\nhost = {}\n", quote(&host)));
	}
	Ok(text)
}

/// The folders of the home directory that the pyp launcher binds into the container. A new
/// account may lack them; `.ssh` is made private, as ssh itself would make it.
fn home_folders(home: &Path) {
	use std::os::unix::fs::DirBuilderExt as _;
	for (name, mode) in [(".config", 0o755), (".cache", 0o755), (".ssh", 0o700)] {
		let folder = home.join(name);
		if !folder.exists() {
			let _ = fs::DirBuilder::new().mode(mode).create(&folder);
		}
	}
}

/// For the commands that pip installed: the container and config.toml, in `here`.
fn container_only(opts: &Options) -> Result<u8> {
	let here = &opts.here;
	if let Some(hash) = &opts.container_sha256 {
		if hash.len() != 64 || !hash.chars().all(|c| c.is_ascii_hexdigit()) {
			return Err(fail(
				exit::USAGE,
				"--container-sha256 is not a SHA-256.",
				format!("Got: {hash}"),
				"Run pyp-setup as it was installed; it carries the right value.",
			));
		}
	}
	fsx::ensure_dir(here)?;
	let _lock = InstallLock::take(here)?;
	ui::say(&format!(
		"Setting up the PYP {} compute container in {}",
		opts.version,
		here.display()
	));
	if !proc::available("apptainer") {
		ui::warn(
			"Apptainer is not installed on this machine. The commands need it on every machine they run on.",
		);
	}
	let (target, mode) = container_step(here, &opts.version, opts.container_sha256.as_deref())?;
	link(&target, &here.join(container::FILE))?;
	let config = write_config(here)?;
	write_record(here, &opts.version, "", &mode, ("", ""))?;
	ui::ok(&format!("PYP {} is ready.", opts.version));
	ui::say("Point PYP_CONFIG at the configuration file:");
	ui::command(&format!("export PYP_CONFIG={}", config.display()));
	Ok(exit::OK)
}

pub fn install(opts: &Options) -> Result<u8> {
	let here = &opts.here;
	if is_web_install(here) {
		return Err(fail(
			exit::REFUSED,
			"This directory holds a nextPYP web install.",
			"install-cli installs the command-line tools into the directory it is run for, and would damage it.",
			"Run it from an empty directory, for example: mkdir ~/nextpyp-cli && cd ~/nextpyp-cli",
		));
	}
	if opts.rollback {
		return rollback(here);
	}
	if opts.container_only {
		return container_only(opts);
	}
	if std::env::var_os("PYP_DIST").is_none_or(|v| v.is_empty())
		&& !proc::available("curl")
		&& !proc::available("wget")
	{
		return Err(fail(
			exit::PREFLIGHT,
			"Neither curl nor wget is installed.",
			"The installer downloads the release with one of them.",
			"Install curl or wget, or set PYP_DIST to a local copy of a release.",
		));
	}
	crate::install::verify_self(&opts.version)?;
	fsx::ensure_dir(here)?;
	let _lock = InstallLock::take(here)?;
	crate::transcript_for(here, "install-cli");
	let before = fs::read_to_string(here.join("installed.toml"))
		.ok()
		.and_then(|t| Installed::parse(&t).ok())
		.unwrap_or_default();
	ui::say(&format!(
		"Installing the PYP command-line tools {} in {}",
		opts.version,
		here.display()
	));
	if !proc::available("apptainer") {
		ui::warn(
			"Apptainer is not installed on this machine. The commands need it on every machine they run on.",
		);
	}
	ui::steps(4);

	// ---- the release ---------------------------------------------------------------------------
	ui::step("Download and verify the release");
	ui::nested(true);
	let relid = upgrade::prefetch_at(here, None, &opts.version);
	ui::nested(false);
	let relid = relid?;
	let release = layout::release_dir(here, &relid);
	if !release.join("cli/launcher").is_file() {
		return Err(fail(
			exit::VERIFY,
			format!("Release {} has no command-line tools.", opts.version),
			"Its manifest does not list cli/launcher.",
			"Choose a release that publishes the command-line tools, or report this to the nextPYP team.",
		));
	}
	ui::step_done();

	// ---- the compute container -------------------------------------------------------------------
	ui::step("Compute container");
	let pin = container::hash_in_release(&release);
	let (container_target, container_mode) = container_step(here, &opts.version, pin.as_deref())?;
	ui::step_done();

	// ---- the switch ---------------------------------------------------------------------------------
	ui::step("Commands");
	let live = here.join(container::FILE);
	if fs::symlink_metadata(&live).map(|m| m.is_file()).unwrap_or(false) {
		// A regular pyp.sif of an older install-cli: kept under a name of its own.
		let aside = here.join(format!("pyp-before-{}.sif", opts.version));
		fs::rename(&live, &aside)?;
		ui::say(&format!("The existing pyp.sif is kept as {}", aside.display()));
	}
	layout::set_current(here, &relid)?;
	link(Path::new("current/cli"), &here.join("cli"))?;
	link(&container_target, &live)?;
	code_step(here, &relid, &container_mode)?;
	for (command, file) in COMMANDS {
		if release.join("cli").join(file).is_file() {
			link(&PathBuf::from("cli").join(file), &here.join(command))?;
		}
	}
	// A script of this name that older installers wrote only printed advice.
	if fs::read_to_string(here.join("rollback"))
		.map(|t| t.contains("This install follows the web install"))
		.unwrap_or(false)
	{
		let _ = fs::remove_file(here.join("rollback"));
	}
	let config = write_config(here)?;
	let (old_version, old_release) = (before.get("version"), before.get("release"));
	let previous = if !old_release.is_empty() && old_release != relid {
		(old_version, old_release)
	} else {
		(before.get("previousVersion"), before.get("previousRelease"))
	};
	write_record(here, &opts.version, &relid, &container_mode, previous)?;
	ui::step_done();

	// ---- the SSH key: only when submitting over SSH is wanted ----------------------------------------
	ui::step("SSH key for SLURM");
	ssh_key()?;
	ui::step_done();

	ui::say("");
	ui::ok(&format!("Finished installing PYP {}.", opts.version));
	ui::say("To use the commands, add the install directory to your PATH:");
	ui::command(&format!("export PATH=$PATH:{}", here.display()));
	ui::say("and point PYP_CONFIG at the configuration file:");
	ui::command(&format!("export PYP_CONFIG={}", config.display()));
	if !previous.1.is_empty() {
		ui::say(&format!(
			"To go back to PYP {}, run: ./install-cli --rollback",
			previous.0
		));
	}
	Ok(exit::OK)
}

/// A key is made when SLURM over SSH is configured (PYP_SLURM_HOST), asked for
/// (PYP_SSH_KEY=true), or confirmed at the terminal. It is never made silently, and never
/// added to authorized_keys without saying so.
fn ssh_key() -> Result<()> {
	let Some(home) = std::env::var_os("HOME").filter(|h| !h.is_empty()) else {
		ui::say("HOME is not set, so no SSH key was looked for.");
		return Ok(());
	};
	let ssh = PathBuf::from(home).join(".ssh");
	for name in ["id_ed25519", "id_rsa"] {
		if ssh.join(name).is_file() {
			ui::say(&format!(
				"Using the existing SSH key {}.",
				ssh.join(name).display()
			));
			return Ok(());
		}
	}
	let setting = std::env::var("PYP_SSH_KEY").unwrap_or_default();
	let slurm_over_ssh = std::env::var("PYP_SLURM_HOST").is_ok_and(|h| !h.is_empty());
	let wanted = match setting.as_str() {
		"true" | "yes" | "1" => true,
		"false" | "no" | "0" => false,
		_ if slurm_over_ssh => true,
		_ if std::io::stdin().is_terminal() => {
			ui::say("Submitting jobs to SLURM on another host needs an SSH key without a passphrase, allowed to log in to this account.");
			ui::say("Create one now? [y/N]:");
			let mut line = String::new();
			let _ = std::io::stdin().read_line(&mut line);
			matches!(line.trim(), "y" | "Y" | "yes")
		}
		_ => false,
	};
	if !wanted {
		ui::say("No SSH key was made. If jobs are submitted to SLURM over SSH, run again with PYP_SSH_KEY=true, or make one with ssh-keygen.");
		return Ok(());
	}
	if !proc::available("ssh-keygen") {
		ui::warn("ssh-keygen is not installed, so no SSH key was made.");
		return Ok(());
	}
	fsx::ensure_dir(&ssh)?;
	fsx::set_mode(&ssh, 0o700)?;
	let key = ssh.join("id_ed25519");
	let out = proc::run(
		"ssh-keygen",
		&["-q", "-t", "ed25519", "-N", "", "-f", &key.to_string_lossy()],
		Duration::from_secs(60),
	)?;
	if !out.success() {
		ui::warn(&format!("ssh-keygen failed: {}", out.tail(1)));
		return Ok(());
	}
	let public = fs::read_to_string(format!("{}.pub", key.display())).unwrap_or_default();
	let auth = ssh.join("authorized_keys");
	let mut have = fs::read_to_string(&auth).unwrap_or_default();
	if !public.trim().is_empty() && !have.lines().any(|l| l.trim() == public.trim()) {
		if !have.is_empty() && !have.ends_with('\n') {
			have.push('\n');
		}
		have.push_str(public.trim());
		have.push('\n');
		fsx::write_atomic(&auth, have.as_bytes(), 0o600)?;
	}
	ui::say(&format!(
		"Created the SSH key {} (no passphrase) and allowed it to log in to this account ({}).",
		key.display(),
		auth.display()
	));
	Ok(())
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("nextpyp-cliprofile-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn the_first_configuration_says_what_people_ran_into() {
		let plain = fresh_config(
			Path::new("/apps/pyp/pyp.sif"),
			Path::new("/apps/pyp/pyp-code"),
			"",
			"",
		)
		.unwrap();
		assert!(
			plain.starts_with("[pyp]\ncontainer = '/apps/pyp/pyp.sif'\n# pyp's code of this release, bound over the container's (skipped when absent)\ncode = '/apps/pyp/pyp-code'\nscratch = '/tmp/pyp'\n"),
			"{plain}"
		);
		// Nothing is switched on that was not asked for: both are comments.
		assert!(plain.contains("\n# binds = ['/data']\n"), "{plain}");
		assert!(plain.contains("\n# [slurm]\n# host = "), "{plain}");
		assert!(!plain.contains("\n[slurm]"), "{plain}");
		let set = fresh_config(
			Path::new("/apps/pyp/pyp.sif"),
			Path::new("/apps/pyp/pyp-code"),
			"/data:/scratch/lab",
			"login01",
		)
		.unwrap();
		assert!(set.contains("\nbinds = ['/data', '/scratch/lab']\n"), "{set}");
		assert!(set.ends_with("[slurm]\nhost = 'login01'\n"), "{set}");
		assert!(fresh_config(Path::new("/a/pyp.sif"), Path::new("/a/pyp-code"), "/etc", "").is_err());
		assert!(fresh_config(Path::new("/a/pyp.sif"), Path::new("/a/pyp-code"), "", "bad host").is_err());
	}
	#[test]
	fn a_web_install_is_recognised() {
		let dir = scratch("web");
		assert!(!is_web_install(&dir));
		fs::write(dir.join("installed.toml"), "version = \"1\"\nprofile = \"cli\"\n").unwrap();
		assert!(!is_web_install(&dir));
		fs::write(
			dir.join("installed.toml"),
			"version = \"1\"\ncontainer = \"owned\"\n",
		)
		.unwrap();
		assert!(!is_web_install(&dir), "a CLI install of an older installer");
		fs::write(dir.join("installed.toml"), "version = \"1\"\nmode = \"script\"\n").unwrap();
		assert!(is_web_install(&dir));
		fs::remove_file(dir.join("installed.toml")).unwrap();
		std::os::unix::fs::symlink("current/nextPYP.sif", dir.join("nextPYP.sif")).unwrap();
		assert!(is_web_install(&dir), "even through a dangling link");
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn links_replace_what_an_older_installer_left() {
		let dir = scratch("links");
		fs::create_dir_all(dir.join("cli")).unwrap();
		fs::write(dir.join("cli/launcher"), "old").unwrap();
		link(Path::new("current/cli"), &dir.join("cli")).unwrap();
		assert_eq!(
			fs::read_link(dir.join("cli")).unwrap(),
			PathBuf::from("current/cli")
		);
		assert_eq!(
			fs::read_to_string(dir.join(".cli.before-releases/launcher")).unwrap(),
			"old"
		);
		link(Path::new("current/cli"), &dir.join("cli")).unwrap();
		link(Path::new("cli/launcher"), &dir.join("pyp")).unwrap();
		link(Path::new("cli/other"), &dir.join("pyp")).unwrap();
		assert_eq!(
			fs::read_link(dir.join("pyp")).unwrap(),
			PathBuf::from("cli/other")
		);
		fs::remove_dir_all(dir).unwrap();
	}
}
