//! Upgrade, rollback and recover: one transaction each.
//!
//! An upgrade is two halves. Prefetch brings a complete, verified release into
//! `H/releases/<relid>` and the compute container beside the live one, while the website keeps
//! running. Activation is the transaction: everything that can refuse is checked first, then
//! the record is written before each phase (stop, snapshot, switch, start), and the upgrade is
//! committed only when the new version answers. Whatever fails after the stop, the same
//! recovery that `nextpyp recover` runs after a crash puts the install back on one release.

use std::fs;
use std::os::unix::io::AsRawFd;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{Context, Result};

use crate::actor;
use crate::code;
use crate::container::{self, Store};
use crate::failure::{exit, Failure};
use crate::faults;
use crate::fsx;
use crate::jobs;
use crate::layout::{self, Kind, Synced};
use crate::lock::{self, Lock};
use crate::net::Client;
use crate::notes;
use crate::paths::SysPaths;
use crate::proc;
use crate::release::{Release, Source};
use crate::snap;
use crate::svc::{self, Backend, Service};
use crate::tree::{self, Tree};
use crate::txn::{self, Decision, Observed, Phase, Record};
use crate::ui;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Mode {
	All,
	Prefetch,
	Activate,
	Check,
	DryRun,
}

pub struct Options {
	pub here: PathBuf,
	pub version: String,
	pub mode: Mode,
	pub yes: bool,
	/// What to do about running jobs, and how long a wait for them may take.
	pub jobs: jobs::Choice,
	pub timeout: Option<Duration>,
}

// ---- the install lock -----------------------------------------------------------------------

/// The lock every state-changing command of an install takes. It is the shell installer's
/// lock in both of its forms, so the two programs exclude each other: the directory
/// `.install.lock.d` (its form on NFS) and an flock on `.install.lock` (its form elsewhere).
pub struct InstallLock {
	_dir: Lock,
	_file: fs::File,
}

impl InstallLock {
	pub fn take(here: &Path) -> Result<InstallLock> {
		let dir = Lock::take(&here.join(".install.lock.d"), "install or upgrade")?;
		let path = here.join(".install.lock");
		let file = fs::OpenOptions::new()
			.create(true)
			.read(true)
			.append(true)
			.open(&path)
			.with_context(|| format!("could not open {}", path.display()))?;
		// SAFETY: flock on a descriptor we own.
		let rc = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) };
		if rc != 0 {
			let err = std::io::Error::last_os_error();
			// A filesystem without flock support is not "busy": the directory lock is held.
			if err.raw_os_error() == Some(libc::EWOULDBLOCK) {
				let pid = fs::read_to_string(&path)
					.ok()
					.and_then(|t| t.lines().next().map(str::to_string))
					.unwrap_or_default();
				return Err(Failure::new(
					exit::REFUSED,
					format!(
						"Another install or upgrade is in progress (pid {}).",
						if pid.is_empty() { "unknown" } else { &pid }
					),
					format!("It holds {}.", path.display()),
					"Wait for it to finish, then run the same command again.",
				)
				.into());
			}
		} else {
			let _ = fs::write(&path, format!("{}\n", std::process::id()));
		}
		Ok(InstallLock {
			_dir: dir,
			_file: file,
		})
	}
}

// ---- who may do this ----------------------------------------------------------------------------

/// Root on an install somebody else owns: from here on this process is that owner, and a root
/// side stays behind for the few steps that need it (see actor.rs).
fn split_if_root(tree: &Tree) -> Result<()> {
	let launcher = SysPaths::load()?.get("launcher");
	actor::split_if_root(&tree.here, &tree.owner_or_dir_owner(), &launcher)
}

fn require_owner(tree: &Tree) -> Result<()> {
	let owner = tree.owner();
	if owner.is_empty() || crate::who::is_root() {
		return Ok(());
	}
	let me = tree::current_user();
	if me == owner {
		return Ok(());
	}
	let group = tree.installed.get("adminGroup");
	if !group.is_empty() {
		if let Ok(out) = proc::run("id", &["-Gn"], Duration::from_secs(10)) {
			if out.stdout_text().split_whitespace().any(|g| g == group) {
				return Ok(());
			}
		}
	}
	Err(Failure::new(
		exit::REFUSED,
		format!("This install is owned by {owner}."),
		format!("It is being run as {me}."),
		format!("Run it as {owner}, or with sudo."),
	)
	.into())
}

// ---- prefetch ---------------------------------------------------------------------------------

const SEALED: &str = ".sealed";

fn file_mode(name: &str) -> u32 {
	let base = name.rsplit('/').next().unwrap_or(name);
	let executable = matches!(
		base,
		"nextpyp"
			| "uninstall"
			| "install"
			| "install-cli"
			| "install-rprox"
			| "startrprox"
			| "stoprprox"
			| "uninstall-rprox"
			| "host-processor"
			| "user-processor"
			| "nextpyp-config"
			| "nextpyp-core"
			| "launcher"
	) || name.ends_with(".sif")
		|| name.starts_with("cli/");
	if executable {
		0o555
	} else {
		0o444
	}
}

/// Bring release `version` into `H/releases/<relid>`, every file checked against the signed
/// manifest, and the compute container into the containers directory. The website is not
/// touched. Returns the relid.
pub fn prefetch(tree: &Tree, version: &str) -> Result<String> {
	prefetch_at(&tree.here, Some(&tree.containers), version)
}

/// As `prefetch`, for a directory that is not an install yet. Without a containers directory
/// only the program files are fetched.
pub(crate) fn prefetch_at(here: &Path, containers: Option<&Path>, version: &str) -> Result<String> {
	let source = Source::for_version(version);
	let client = match &source {
		Source::Http { .. } => Some(Client::detect()?),
		Source::Dist { .. } => None,
	};
	ui::step(&format!("Check release {version}"));
	let release = Release::load(version, source.clone(), client.as_ref())?;
	let relid = layout::relid(version, &release.manifest_bytes);
	let dir = layout::release_dir(here, &relid);
	ui::detail(&format!("release id {relid}"), false);
	ui::step_done();

	ui::step("Download the release");
	if dir.join(SEALED).is_file() {
		ui::say(&format!("Release {relid} is already here and verified."));
	} else {
		let incoming = layout::releases_dir(here).join(".incoming").join(&relid);
		fsx::ensure_dir(&incoming)?;
		let names: Vec<String> = release
			.manifest
			.names()
			.filter(|n| *n != container::FILE)
			.map(str::to_string)
			.collect();
		for name in &names {
			let dest = incoming.join(name);
			if dest.is_file() {
				// Left complete by an interrupted run; it is checked again below.
				continue;
			}
			fsx::ensure_dir(fsx::parent(&dest))?;
			let partial = PathBuf::from(format!("{}.partial", dest.display()));
			let mut bar: Option<ui::Progress> = None;
			release.fetch_into(client.as_ref(), name, &partial, |done, total| {
				// Only a file worth watching gets a bar.
				if total.unwrap_or(0) >= 16 << 20 {
					bar.get_or_insert_with(|| ui::Progress::new(name, total.unwrap_or(0)))
						.update(done);
				}
			})?;
			if let Some(bar) = bar {
				bar.finish();
			}
			release.check_file(name, &partial, |_| {}).inspect_err(|_| {
				let _ = fs::remove_file(&partial);
			})?;
			fs::rename(&partial, &dest)?;
		}
		faults::point("prefetch-before-seal")?;
		// Every file is here and matched the manifest: check once more as a whole, set the
		// modes, write the manifest, and only then give the directory its name.
		for name in &names {
			let path = incoming.join(name);
			release.check_file(name, &path, |_| {})?;
			fsx::set_mode(&path, file_mode(name))?;
		}
		fsx::write_atomic(&incoming.join("SHA256SUMS"), &release.manifest_bytes, 0o444)?;
		fsx::write_atomic(
			&incoming.join(SEALED),
			format!("{}\n", svc::utc_now()).as_bytes(),
			0o444,
		)?;
		if dir.exists() {
			// An unsealed directory of that name is debris from an older run.
			fs::remove_dir_all(&dir).with_context(|| format!("could not clear {}", dir.display()))?;
		}
		fsx::rename_durable(&incoming, &dir)?;
		let _ = fs::remove_dir(layout::releases_dir(here).join(".incoming"));
		ui::say(&format!("Release {relid}: {} files verified.", names.len()));
	}
	ui::step_done();

	// The release notes the shell prints before it asks to go ahead. Optional, and only text.
	// With a mirror they come from PYP_NOTES_URL when that is set; a mirror alone means
	// "do not contact the nextPYP server".
	if let (Source::Http { .. }, Some(c)) = (&source, client.as_ref()) {
		let named = std::env::var("PYP_NOTES_URL").ok().filter(|v| !v.is_empty());
		let mirrored = std::env::var("PYP_MIRROR")
			.map(|v| !v.is_empty())
			.unwrap_or(false);
		let url = match (named, mirrored) {
			(Some(url), _) => Some(url),
			(None, false) => Some(format!("{}/releases.toml", crate::release::DEFAULT_WWW)),
			(None, true) => None,
		};
		if let Some(url) = url {
			if let Ok(Some(notes)) = c.get_small(&url) {
				let _ = fsx::write_atomic(&here.join("releases.toml"), &notes, 0o644);
			}
		}
	}

	let Some(containers) = containers else {
		return Ok(relid);
	};
	ui::step("Compute container");
	if release.manifest.hash_of(container::FILE).is_some() {
		ui::nested(true);
		// The link is not touched here: jobs keep the installed container until the switch.
		// The container must be the one of the release that was just sealed, not of a
		// build published a moment later.
		let pin = release.expected_hash(container::FILE)?;
		let result = Store::new(containers, version).fetch(client.as_ref(), source, false, Some(&pin));
		ui::nested(false);
		result?;
	} else {
		ui::say("This release lists no compute container.");
	}
	ui::step_done();
	Ok(relid)
}

/// The file name of the compute container a release was published with. None when the release
/// lists none (or is an older tree taken over as it was, which has no manifest).
fn release_container(tree: &Tree, relid: &str, version: &str) -> Option<String> {
	container::name_in_release(&layout::release_dir(&tree.here, relid), version)
}

/// Whether pyp.sif already is the container of this release (by content: an older install
/// may reach the same file through its older name).
fn container_in_place(tree: &Tree, relid: &str, version: &str) -> bool {
	match release_container(tree, relid, version) {
		None => true,
		Some(name) => container::same_file(
			&tree.containers.join(container::FILE),
			&tree.containers.join(name),
		),
	}
}

/// The newest sealed release of a version already in releases/.
fn find_release(tree: &Tree, version: &str) -> Option<String> {
	layout::list_releases(&tree.here).into_iter().find(|r| {
		layout::version_of(r) == version && layout::release_dir(&tree.here, r).join(SEALED).is_file()
	})
}

// ---- upgrade ------------------------------------------------------------------------------------

pub fn upgrade(opts: &Options) -> Result<u8> {
	let tree = Tree::open(&opts.here)?;
	match opts.mode {
		Mode::Check => {
			println!("installed: {}", tree.version());
			println!("previous: {}", tree.previous_version());
			println!("release: {}", layout::current(&tree.here).unwrap_or_default());
			println!(
				"staged: {}",
				find_release(&tree, &opts.version).unwrap_or_default()
			);
			if let Some(record) = txn::read_active(&tree.here)? {
				println!(
					"transaction: {} {} at {}",
					record.kind,
					record.id,
					record.phase.as_str()
				);
			}
			return Ok(exit::OK);
		}
		Mode::DryRun => {
			ui::say(&format!("nextpyp upgrade {} would:", opts.version));
			ui::say(&format!(
				"  download and verify the release from {}",
				Source::for_version(&opts.version).describe()
			));
			ui::say(&format!("  into {}", layout::releases_dir(&tree.here).display()));
			ui::say(&format!(
				"  and the compute container into {}",
				tree.containers.display()
			));
			ui::say("  then stop the website, snapshot the database, switch to the new release, start it and wait for it to answer.");
			ui::say("Nothing was changed.");
			return Ok(exit::OK);
		}
		_ => {}
	}
	split_if_root(&tree)?;
	// After the split: the transcript is the install owner's file, not root's.
	crate::transcript_for(&tree.here, "upgrade");
	require_owner(&tree)?;
	let _lock = InstallLock::take(&tree.here)?;
	upgrade_locked(opts)
}

/// The upgrade itself, for a caller that already holds the install lock (and, when root
/// started it, has already become the install owner).
pub(crate) fn upgrade_locked(opts: &Options) -> Result<u8> {
	let tree = Tree::open(&opts.here)?;
	refuse_active_transaction(&tree)?;
	let total = match opts.mode {
		Mode::Prefetch => 3,
		Mode::Activate => 6,
		_ => 9,
	};
	ui::steps(total);
	let relid = if opts.mode == Mode::Activate {
		find_release(&tree, &opts.version).ok_or_else(|| {
			Failure::new(
				exit::PREFLIGHT,
				format!("Release {} has not been fetched.", opts.version),
				format!(
					"No verified release of that version is in {}.",
					layout::releases_dir(&tree.here).display()
				),
				format!("Run: nextpyp upgrade {} --prefetch", opts.version),
			)
		})?
	} else {
		prefetch(&tree, &opts.version)?
	};
	if opts.mode == Mode::Prefetch {
		ui::ok(&format!(
			"Release {} is fetched and verified. The website was not touched.",
			opts.version
		));
		ui::say("Install it with:");
		ui::command(&format!("nextpyp upgrade {} --activate", opts.version));
		return Ok(exit::OK);
	}
	// Nothing to switch: say so before any question is asked.
	if layout::current(&tree.here).as_deref() == Some(relid.as_str())
		&& container_in_place(&tree, &relid, &opts.version)
	{
		// The code is put in place even so: a program from before code shipped beside the
		// container switched this release without it.
		code::converge(&tree.here, &tree.containers, &relid)?;
		ui::ok(&format!(
			"nextPYP {} ({relid}) is already installed and verified; nothing to do.",
			opts.version
		));
		return Ok(exit::OK);
	}
	// The release notes, then the question about running jobs: both before anything stops.
	notes::show(&tree, &opts.version, opts.yes)?;
	let drained = jobs::confirm(&tree, &opts.version, opts.jobs, opts.timeout)?;
	let result = activate(&tree, &relid, &opts.version, opts.yes, drained);
	if drained && svc::maintenance_is_on(&tree) && txn::read_active(&tree.here).ok().flatten().is_none() {
		// The drain turned maintenance on and no transaction is left to turn it off.
		svc::maintenance_off_or_warn(&tree);
	}
	result
}

fn refuse_active_transaction(tree: &Tree) -> Result<()> {
	if let Some(record) = txn::read_active(&tree.here)? {
		return Err(Failure::new(
			exit::REFUSED,
			format!(
				"An earlier {} did not finish (it stopped at {}).",
				record.kind,
				record.phase.as_str()
			),
			"The install may be between two releases. Nothing else should change it until that is resolved.",
			"Run: nextpyp recover",
		)
		.into());
	}
	Ok(())
}

fn version_key(v: &str) -> Option<Vec<u64>> {
	v.split('.').map(|p| p.parse::<u64>().ok()).collect()
}

/// What pyp.sif points at now: a link target name, or empty.
fn container_target(tree: &Tree) -> String {
	fs::read_link(tree.containers.join(container::FILE))
		.map(|t| t.to_string_lossy().into_owned())
		.unwrap_or_default()
}

fn ignore_signals() {
	// From the stop to the commit, Ctrl-C or a dropped session must not interrupt the switch.
	// Children inherit the ignored signals.
	// SAFETY: setting a disposition to SIG_IGN is always sound.
	unsafe {
		libc::signal(libc::SIGINT, libc::SIG_IGN);
		libc::signal(libc::SIGTERM, libc::SIG_IGN);
		libc::signal(libc::SIGHUP, libc::SIG_IGN);
	}
}

fn smoke(tree: &Tree, relid: &str, version: &str) -> Result<()> {
	if std::env::var("PYP_SMOKE").map(|v| v == "false").unwrap_or(false) {
		ui::warn("The containers were not test-run (PYP_SMOKE=false).");
		return Ok(());
	}
	if !proc::available("apptainer") {
		return Err(Failure::new(
			exit::PREFLIGHT,
			"Apptainer is not available, so the new containers cannot be test-run.",
			"The upgrade runs each container once before it stops the website.",
			"Install Apptainer, or set PYP_SMOKE=false to skip the test run.",
		)
		.into());
	}
	let web = layout::release_dir(&tree.here, relid).join("nextPYP.sif");
	let web = web.to_string_lossy();
	let out = proc::run(
		"apptainer",
		&["exec", "--no-home", &web, "java", "-version"],
		Duration::from_secs(300),
	)?;
	if !out.success() {
		return Err(Failure::new(
			exit::ACTIVATE,
			"The new website container did not run.",
			format!(
				"java -version in {web} said: {}",
				out.tail(2).replace('\n', " | ")
			),
			format!(
				"Nothing was changed: the website is still running the installed version. {}",
				crate::site::apptainer_trouble(&out.stderr_text())
					.unwrap_or("Fix the problem above, or report it.")
			),
		)
		.into());
	}
	// The new version reads the configuration this install has, while the website is still
	// up. A release that needs a setting the file lacks (0.7.0 and slurm.templatesDir) used
	// to show only after the switch, as a website that did not start.
	if fs::read_to_string(&tree.config).is_ok() {
		let out = crate::site::cli(Path::new(web.as_ref()), &tree.config, "start-settings")?;
		if !out.success() && !out.stderr_text().contains("unrecognized command") {
			return Err(Failure::new(
				exit::ACTIVATE,
				format!("Version {} cannot read this install's config.toml.", shown(version)),
				format!("It said: {}", out.tail(3).replace('\n', " | ")),
				format!(
					"Nothing was changed: the website is still running the installed version. Read the release notes for settings that changed, correct {} (nextpyp config edit), then run the upgrade again.",
					tree.config.display()
				),
			)
			.into());
		}
	}
	let pyp = release_container(tree, relid, version)
		.map(|name| tree.containers.join(name))
		.unwrap_or_default();
	if pyp.is_file() {
		let p = pyp.to_string_lossy();
		let out = proc::run(
			"apptainer",
			&["exec", "--no-home", "--pwd", "/tmp", &p, "pyp", "--version"],
			Duration::from_secs(300),
		)?;
		if !out.success() {
			return Err(Failure::new(
				exit::ACTIVATE,
				"The new compute container did not run.",
				format!("pyp --version in {p} said: {}", out.tail(2).replace('\n', " | ")),
				"Nothing was changed: the website is still running the installed version. Fix the problem above, or report it.",
			)
			.into());
		}
	}
	Ok(())
}

/// The transaction: switch the install from what it runs now to `relid`.
fn activate(tree: &Tree, relid: &str, version: &str, yes: bool, drained: bool) -> Result<u8> {
	// ---- preflight: everything that can refuse, while the website still runs -------------
	ui::step("Check before the switch");
	let new_dir = layout::release_dir(&tree.here, relid);
	for needed in ["nextPYP.sif", "nextpyp"] {
		if !new_dir.join(needed).is_file() {
			return Err(Failure::new(
				exit::PREFLIGHT,
				format!("Release {relid} has no {needed}."),
				"It is not a complete nextPYP release.",
				"Check the version name, or report this to the nextPYP team.",
			)
			.into());
		}
	}
	let old_version = tree.version().to_string();
	if !old_version.is_empty() {
		if let (Some(new), Some(old)) = (version_key(version), version_key(&old_version)) {
			if new < old
				&& std::env::var("PYP_ALLOW_DOWNGRADE")
					.map(|v| v != "true")
					.unwrap_or(true)
			{
				return Err(Failure::new(
					exit::REFUSED,
					format!("Refusing to downgrade from {old_version} to {version}."),
					"A downgrade can face a database migrated by the newer version.",
					"Re-run with PYP_ALLOW_DOWNGRADE=true if you have a database snapshot.",
				)
				.into());
			}
		}
	}
	// A tree from before this layout: its files become a release of their own first. Nothing
	// the running website has open changes.
	let from = match layout::detect(&tree.here) {
		Kind::Releases => layout::current(&tree.here).unwrap_or_default(),
		Kind::Flat => {
			let legacy = layout::convert_flat(&tree.here, &old_version, &tree.installed.sums)?;
			layout::set_current(&tree.here, &legacy)?;
			layout::converge_links(&tree.here)?;
			legacy
		}
		Kind::Fresh => {
			return Err(Failure::new(
				exit::PREFLIGHT,
				format!("{} holds no nextPYP install.", tree.here.display()),
				"An upgrade replaces an installed release.",
				"Install first with ./install.",
			)
			.into())
		}
	};
	let new_container = release_container(tree, relid, version);
	if from == relid && container_in_place(tree, relid, version) {
		code::converge(&tree.here, &tree.containers, relid)?;
		ui::step_done();
		ui::ok(&format!(
			"nextPYP {version} ({relid}) is already installed and verified; nothing to do."
		));
		return Ok(exit::OK);
	}
	if let Some(name) = &new_container {
		if !tree.containers.join(name).is_file() {
			return Err(Failure::new(
				exit::PREFLIGHT,
				format!("The compute container of {version} has not been fetched."),
				format!("Expected {}.", tree.containers.join(name).display()),
				format!("Run: nextpyp upgrade {version} --prefetch"),
			)
			.into());
		}
	}
	let service = Service::detect(tree);
	let was_running = service.is_running();
	let plan = snap::plan(tree, &old_version, yes)?;
	smoke(tree, relid, version)?;
	ui::detail(
		&format!(
			"from {from} to {relid}; service: {} ({})",
			service.backend.as_str(),
			if was_running { "running" } else { "stopped" }
		),
		false,
	);
	ui::step_done();

	// ---- the record, then the phases --------------------------------------------------------
	let state = txn::dir(&tree.here);
	fsx::ensure_dir(&state)?;
	if tree.here.join("installed.toml").is_file() {
		fs::copy(
			tree.here.join("installed.toml"),
			state.join("installed.toml.before"),
		)?;
	} else {
		let _ = fs::remove_file(state.join("installed.toml.before"));
	}
	let mut record = Record {
		id: txn::new_id(),
		kind: "upgrade".to_string(),
		engine: relid.to_string(),
		owner: this_process(),
		from: from.clone(),
		to: relid.to_string(),
		from_version: old_version.clone(),
		to_version: version.to_string(),
		ctr_from: container_target(tree),
		ctr_to: new_container.clone().unwrap_or_default(),
		phase: Phase::Prepared,
		backend: service.backend.as_str().to_string(),
		service_was_running: was_running,
		maint_by_txn: drained,
		snapshot: String::new(),
	};
	record.write(&tree.here)?;
	faults::point("txn-prepared")?;
	ignore_signals();

	let outcome = run_phases(tree, &service, &mut record, &plan);
	match outcome {
		Ok(()) => {
			commit(tree, &mut record)?;
			summary(tree, &record);
			Ok(exit::OK)
		}
		Err(err) => {
			// The same recovery a crash would get, with the failure shown first.
			let code = crate::report(&err);
			ui::say("Putting the install back on one release.");
			let seen = observe(tree, &record, &service, false);
			let decision = txn::decide(&record, &seen);
			match execute(tree, &service, &mut record, decision, None) {
				Ok(_) => Ok(if code == exit::OK { exit::ACTIVATE } else { code }),
				Err(second) => Err(second),
			}
		}
	}
}

pub(crate) fn this_process() -> lock::Holder {
	let pid = std::process::id();
	lock::Holder {
		pid,
		host: lock::hostname(),
		boot: lock::boot_id(),
		start: lock::start_time(pid).unwrap_or_default(),
	}
}

fn run_phases(tree: &Tree, service: &Service, record: &mut Record, plan: &snap::Plan) -> Result<()> {
	// STOPPING
	ui::step("Stop the website");
	record.enter(&tree.here, Phase::Stopping)?;
	faults::point("txn-stopping")?;
	if record.service_was_running {
		if !svc::maintenance_is_on(tree) {
			svc::maintenance_on(tree, &format!("upgrade to {}", record.to_version))?;
			record.maint_by_txn = true;
			record.write(&tree.here)?;
		}
		svc::inhibit(service.backend, true);
		service.stop()?;
	} else {
		ui::say("The website was not running.");
	}
	ui::step_done();

	// SNAPSHOTTING
	ui::step("Database snapshot");
	record.enter(&tree.here, Phase::Snapshotting)?;
	faults::point("txn-snapshotting")?;
	if let Some(path) = snap::take(tree, &record.from_version, plan)? {
		record.snapshot = path.to_string_lossy().into_owned();
		record.write(&tree.here)?;
	}
	ui::step_done();

	// SWITCHING
	ui::step(&format!("Switch to {}", record.to_version));
	record.enter(&tree.here, Phase::Switching)?;
	faults::point("txn-switching")?;
	converge(tree, record, true)?;
	faults::point("txn-switched")?;
	ui::step_done();

	// STARTING
	ui::step("Start the website");
	record.enter(&tree.here, Phase::Starting)?;
	faults::point("txn-starting")?;
	if record.service_was_running {
		service.start()?;
		ui::step_done();
		ui::step("Wait for the website to answer");
		if !service.wait_healthy() {
			return Err(Failure::new(
				exit::HEALTH,
				format!("nextPYP {} started, but the website did not answer.", record.to_version),
				format!("Nothing answered at {} in time.", tree.listen_url()),
				"The previous version is being restored. Read the website log (nextpyp logs) before trying again.",
			)
			.into());
		}
		// Something answering on the port is not enough: it must be the new release. The
		// start resolves `current` before it runs anything, so the instance names the image.
		let wanted = layout::release_dir(&tree.here, &record.to).join("nextPYP.sif");
		if !service.can_list_instances() {
			ui::warn(&format!(
				"Could not check that the website runs {}: only root sees the instances of the account it runs as. Run upgrades with sudo for this check.",
				record.to_version
			));
		}
		if let Some(image) = service.instance_image() {
			let image = fs::canonicalize(&image).unwrap_or(image);
			if image != wanted {
				return Err(Failure::new(
					exit::HEALTH,
					format!("A website answers, but it is not running nextPYP {}.", record.to_version),
					format!("The instance runs {}, not {}.", image.display(), wanted.display()),
					"The previous version is being restored. Something else restarted the website during the switch.",
				)
				.into());
			}
		}
		ui::say(&format!("Website is answering: {}", tree.open_url()));
	} else {
		ui::say("The website was not running before, so it was not started.");
		ui::step_done();
		ui::step("Wait for the website to answer");
		ui::say("Skipped: start it with nextpyp start.");
	}
	faults::point("txn-healthy")?;
	ui::step_done();
	Ok(())
}

/// Make everything outside the release directories match one release: `to` when `forward`,
/// `from` otherwise. Every step is an idempotent "ensure".
pub(crate) fn converge(tree: &Tree, record: &Record, forward: bool) -> Result<()> {
	let (target, other, ctr, version, previous) = if forward {
		(
			&record.to,
			&record.from,
			&record.ctr_to,
			&record.to_version,
			&record.from_version,
		)
	} else {
		(
			&record.from,
			&record.to,
			&record.ctr_from,
			&record.from_version,
			&String::new(),
		)
	};
	// The compute container behind pyp.sif. Each build's container has a name of its own, so
	// the switch is only the link.
	if !ctr.is_empty() {
		let live = tree.containers.join(container::FILE);
		if let Ok(meta) = fs::symlink_metadata(&live) {
			if meta.is_file() {
				// A regular pyp.sif of an older install: kept under a name of its own.
				let aside = tree.containers.join(format!("pyp-legacy-{}.sif", record.id));
				fs::rename(&live, &aside)?;
				ui::say(&format!("The existing pyp.sif is kept as {}", aside.display()));
			}
		}
		if tree.containers.join(ctr).exists()
			&& fs::read_link(&live)
				.map(|t| t.to_string_lossy() != *ctr)
				.unwrap_or(true)
		{
			fsx::symlink_atomic(Path::new(ctr), &live)?;
		}
	}
	// current, the top-level names, the editable directories.
	if !target.is_empty() {
		layout::set_current(&tree.here, target)?;
		layout::converge_links(&tree.here)?;
		// pyp's code follows current, back and forth: jobs started from now on bind the
		// code of this release over its container's.
		code::converge(&tree.here, &tree.containers, target)?;
		let old_dir = if other.is_empty() {
			None
		} else {
			Some(layout::release_dir(&tree.here, other))
		};
		let new_dir = layout::release_dir(&tree.here, target);
		for dir in layout::EDITABLE {
			for synced in layout::sync_editable(&tree.here, dir, old_dir.as_deref(), &new_dir)? {
				if let Synced::KeptEdited(name) = synced {
					ui::say(&format!(
						"Kept your edits in {name}. The release's file is {name}.new."
					));
				}
			}
		}
	}
	// The version record, in the install and where the website reads it.
	if forward {
		let mut installed = tree.installed.clone();
		installed.set("version", version);
		installed.set("previousVersion", previous);
		installed.set("release", target);
		installed.set("previousRelease", other);
		if !ctr.is_empty() {
			installed.set("container", ctr);
		}
		installed.set("previousContainer", &record.ctr_from);
		installed.set("installedAt", &svc::utc_now());
		for (key, value) in [
			("localDir", tree.local.look().display().to_string()),
			("sharedDir", tree.shared.look().display().to_string()),
			("sharedExecDir", tree.shared_exec.display().to_string()),
		] {
			if installed.get(key).is_empty() {
				installed.set(key, &value);
			}
		}
		if installed.get("owner").is_empty() {
			installed.set("owner", &tree.owner_or_dir_owner());
		}
		if installed.get("mode").is_empty() {
			installed.set("mode", "script");
		}
		installed.sums = editable_sums(tree, target)?;
		tree.write_installed(&installed)?;
	} else {
		let before = txn::dir(&tree.here).join("installed.toml.before");
		if before.is_file() {
			let text = fs::read(&before)?;
			fsx::write_atomic(&tree.here.join("installed.toml"), &text, 0o644)?;
			if tree.shared_exec != tree.here && tree.shared_exec.is_dir() {
				let _ = fsx::write_atomic(&tree.shared_exec.join("installed.toml"), &text, 0o644);
			}
		}
	}
	system_launchers(tree);
	Ok(())
}

/// The pristine hash of every editable file of a release, as installed.toml records them.
fn editable_sums(tree: &Tree, relid: &str) -> Result<Vec<(String, String)>> {
	let dir = layout::release_dir(&tree.here, relid);
	let mut sums = Vec::new();
	for sub in layout::EDITABLE {
		if !dir.join(sub).is_dir() {
			continue;
		}
		for rel in layout::list_files(&dir.join(sub))? {
			let name = format!("{sub}/{rel}");
			if name.contains(char::is_whitespace) {
				continue;
			}
			sums.push((
				name.clone(),
				crate::verify::sha256_file(&dir.join(&name), |_| {})?,
			));
		}
	}
	Ok(sums)
}

/// /usr/bin/nextpyp and /usr/bin/nextpyp-host-processor of a root install: a launcher and a
/// link, written once, so they never need replacing again. Root does it, or the root side of
/// this command; anybody else is told.
fn system_launchers(tree: &Tree) {
	let Ok(paths) = SysPaths::load() else { return };
	let launcher = paths.get("launcher");
	if !launcher.exists() || actor::launchers_current(&tree.here, &launcher) {
		return;
	}
	let done = if crate::who::is_root() {
		actor::write_launchers(&tree.here, &launcher).map_err(|e| e.to_string())
	} else if actor::has_root_side() {
		actor::ask(actor::Verb::Launchers)
			.map(|_| ())
			.map_err(|e| e.to_string())
	} else {
		Err(String::new())
	};
	match done {
		Ok(()) => {}
		Err(why) if why.is_empty() => ui::warn(&format!(
			"{} is a copy of the program from an older release. Run this command once with sudo to replace it with a launcher.",
			launcher.display()
		)),
		Err(why) => ui::warn(&format!("could not write {}: {why}", launcher.display())),
	}
}

fn commit(tree: &Tree, record: &mut Record) -> Result<()> {
	record.enter(&tree.here, Phase::Committed)?;
	faults::point("txn-committed")?;
	if record.maint_by_txn {
		svc::maintenance_off_or_warn(tree);
	}
	snap::commit(tree);
	let _ = fs::remove_file(txn::dir(&tree.here).join("installed.toml.before"));
	record.close(&tree.here, "committed")?;
	refresh_user_processors(tree);
	if record.kind == "upgrade" && record.from_version != record.to_version {
		crate::admin::drop_previous_if_unkept(tree);
	}
	Ok(())
}

/// Per-user processors are copies of user-processor; the shell command that refreshes them
/// needs root.
fn refresh_user_processors(tree: &Tree) {
	let dir = tree.shared.look().join("user-processors");
	let any = fs::read_dir(&dir)
		.map(|mut d| {
			d.any(|e| {
				e.map(|e| e.file_name().to_string_lossy().starts_with("user-processor-"))
					.unwrap_or(false)
			})
		})
		.unwrap_or(false);
	if !any {
		return;
	}
	let script = tree.here.join("nextpyp");
	let script = script.to_string_lossy();
	let done = if crate::who::is_root() {
		proc::run(&script, &["upgrade-users"], Duration::from_secs(300))
			.map(|o| o.success())
			.unwrap_or(false)
	} else if actor::has_root_side() {
		actor::ask(actor::Verb::UserProcessors).is_ok()
	} else if proc::available("sudo") {
		proc::run(
			"sudo",
			&["-n", "--", &script, "upgrade-users"],
			Duration::from_secs(300),
		)
		.map(|o| o.success())
		.unwrap_or(false)
	} else {
		false
	};
	if !done {
		ui::warn("Per-user processors were not refreshed. Run: sudo nextpyp upgrade-users");
	}
}

fn summary(tree: &Tree, record: &Record) {
	ui::ok(&format!(
		"nextPYP {} is installed (previous: {}).",
		record.to_version,
		if record.from_version.is_empty() {
			"none"
		} else {
			&record.from_version
		}
	));
	if !record.snapshot.is_empty() {
		ui::say(&format!(
			"Database snapshot from before the upgrade: {}",
			record.snapshot
		));
	}
	ui::say("To go back to the previous version:");
	ui::command("nextpyp rollback");
	let warnings = ui::warnings();
	if !warnings.is_empty() {
		ui::say(&format!("{} warning(s) above:", warnings.len()));
		for w in warnings {
			ui::say(&format!("  {w}"));
		}
	}
	let _ = tree;
}

// ---- recovery -----------------------------------------------------------------------------------

fn observe(tree: &Tree, record: &Record, service: &Service, check_owner: bool) -> Observed {
	let owner_alive = check_owner && record.owner.pid != std::process::id() && !record.owner.is_gone();
	Observed {
		owner_alive,
		current: layout::current(&tree.here),
		site_healthy: svc::answers(&tree.listen_url()),
		site_running: service.is_running(),
		snapshot_valid: !record.snapshot.is_empty() && Path::new(&record.snapshot).is_dir(),
	}
}

/// What a person chose when recovery could not decide.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Choice {
	Forward,
	BackAcceptMigratedDb,
	BackWithDbFrom(PathBuf),
}

fn restore_service(tree: &Tree, service: &Service, record: &Record) {
	if record.maint_by_txn {
		svc::maintenance_off_or_warn(tree);
	}
	if record.service_was_running && !service.is_running() {
		ui::say("Starting the website again.");
		match service.start() {
			Ok(()) => {
				if !service.wait_healthy() {
					ui::warn("The website was started but did not answer yet. Check it with: nextpyp status");
				}
			}
			Err(err) => ui::warn(&format!("Could not start the website: {err}. Run: nextpyp start")),
		}
	}
}

fn back_to_from(tree: &Tree, record: &Record) -> Result<()> {
	converge(tree, record, false)
}

/// Carry out a recovery decision. Returns the exit code for the command.
fn execute(
	tree: &Tree,
	service: &Service,
	record: &mut Record,
	decision: Decision,
	choice: Option<Choice>,
) -> Result<u8> {
	match decision {
		Decision::Busy => Err(Failure::new(
			exit::REFUSED,
			format!(
				"The {} is still running (pid {} on {}).",
				record.kind, record.owner.pid, record.owner.host
			),
			"Recovery only acts on a transaction whose process is gone.",
			"Wait for it to finish.",
		)
		.into()),
		Decision::RestoreService | Decision::RestoreServiceDropSnapshot => {
			if decision == Decision::RestoreServiceDropSnapshot {
				snap::drop_partial(tree, &record.from_version);
			}
			restore_service(tree, service, record);
			record.close(&tree.here, "aborted")?;
			ui::ok(&format!(
				"Nothing was replaced. nextPYP {} is installed as before.",
				shown(&record.from_version)
			));
			Ok(exit::OK)
		}
		Decision::BackToFrom => {
			back_to_from(tree, record)?;
			restore_service(tree, service, record);
			record.close(&tree.here, "rolled-back")?;
			ui::ok(&format!(
				"The switch was undone. nextPYP {} is installed as before; the database was not touched.",
				shown(&record.from_version)
			));
			Ok(exit::OK)
		}
		Decision::RollForward => {
			commit(tree, record)?;
			ui::ok(&format!(
				"The upgrade to nextPYP {} had finished; it is now recorded as such.",
				record.to_version
			));
			Ok(exit::OK)
		}
		Decision::FinishCleanup => {
			commit(tree, record)?;
			ui::ok(&format!("nextPYP {} is installed.", record.to_version));
			Ok(exit::OK)
		}
		Decision::BackWithDatabase => {
			if service.is_running() {
				svc::inhibit(service.backend, true);
				service.stop()?;
			}
			let aside = snap::restore(tree, Path::new(&record.snapshot), &record.to_version)?;
			ui::say(&format!(
				"The database from before the upgrade was restored. What {} wrote is kept in {}",
				record.to_version,
				aside.display()
			));
			back_to_from(tree, record)?;
			restore_service(tree, service, record);
			record.close(&tree.here, "rolled-back")?;
			ui::ok(&format!(
				"nextPYP {} and its database are back as they were before the upgrade.",
				shown(&record.from_version)
			));
			Ok(exit::OK)
		}
		Decision::NeedsOperator(reason) => match choice {
			None => {
				ui::error(
					&format!(
						"The {} to {} cannot be finished or undone automatically.",
						record.kind, record.to_version
					),
					&format!("It stopped at {}: {reason}.", record.phase.as_str()),
					"The website was left as it is. Choose one of the commands below.",
					crate::failure::DOCS,
				);
				ui::say("Keep the new version and the database as it is now:");
				ui::command("nextpyp recover --forward");
				ui::say("Go back to the previous version and keep the database as it is now (it may have been migrated):");
				ui::command("nextpyp recover --back --accept-migrated-db");
				ui::say("Go back to the previous version with a database copy you name:");
				ui::command("nextpyp recover --back --db-from <directory>");
				Ok(exit::REFUSED)
			}
			Some(Choice::Forward) => {
				if record.service_was_running && !service.is_running() {
					service.start()?;
				}
				commit(tree, record)?;
				ui::ok(&format!(
					"nextPYP {} is kept, with the database as it is.",
					record.to_version
				));
				Ok(exit::OK)
			}
			Some(Choice::BackAcceptMigratedDb) => {
				if service.is_running() {
					svc::inhibit(service.backend, true);
					service.stop()?;
				}
				back_to_from(tree, record)?;
				restore_service(tree, service, record);
				record.close(&tree.here, "rolled-back")?;
				ui::ok(&format!(
					"nextPYP {} is back. The database was kept as {} left it.",
					shown(&record.from_version),
					record.to_version
				));
				Ok(exit::OK)
			}
			Some(Choice::BackWithDbFrom(dir)) => {
				if !dir.is_dir() {
					return Err(Failure::new(
						exit::USAGE,
						format!("{} is not a directory.", dir.display()),
						"--db-from names a copy of the database directory.",
						"Give the directory of a database copy, for example one made by nextpyp backup-db.",
					)
					.into());
				}
				if service.is_running() {
					svc::inhibit(service.backend, true);
					service.stop()?;
				}
				let aside = snap::restore(tree, &dir, &record.to_version)?;
				ui::say(&format!(
					"The database was restored from {}. What {} wrote is kept in {}",
					dir.display(),
					record.to_version,
					aside.display()
				));
				back_to_from(tree, record)?;
				restore_service(tree, service, record);
				record.close(&tree.here, "rolled-back")?;
				ui::ok(&format!(
					"nextPYP {} is back with the database you named.",
					shown(&record.from_version)
				));
				Ok(exit::OK)
			}
		},
	}
}

fn shown(version: &str) -> &str {
	if version.is_empty() {
		"(the previous version)"
	} else {
		version
	}
}

/// `nextpyp recover [--forward | --back --accept-migrated-db | --back --db-from DIR]`
pub fn recover(here: &Path, choice: Option<Choice>) -> Result<u8> {
	let tree = Tree::open(here)?;
	split_if_root(&tree)?;
	crate::transcript_for(&tree.here, "recover");
	require_owner(&tree)?;
	let _lock = InstallLock::take(&tree.here)?;
	let Some(mut record) = txn::read_active(&tree.here)? else {
		ui::ok("Nothing to recover: no upgrade or rollback is unfinished.");
		return Ok(exit::OK);
	};
	let backend = Backend::parse(&record.backend).unwrap_or(Service::detect(&tree).backend);
	let service = Service::with_backend(&tree, backend);
	let seen = observe(&tree, &record, &service, true);
	ui::say(&format!(
		"An unfinished {} from {} to {} stopped at {}.",
		record.kind,
		shown(&record.from_version),
		record.to_version,
		record.phase.as_str()
	));
	ui::detail(&format!("observed: {seen:?}"), false);
	let mut decision = txn::decide(&record, &seen);
	// A person's choice applies where the automatic decision would touch the database or
	// could not be made.
	if choice.is_some()
		&& matches!(decision, Decision::BackWithDatabase | Decision::RollForward)
		&& record.phase == Phase::Starting
	{
		decision = Decision::NeedsOperator("a choice was given".to_string());
	}
	if decision != Decision::Busy {
		// From here this process is the transaction's owner: the website's own start
		// command refuses to run under a record whose owner is gone.
		record.owner = this_process();
		record.write(&tree.here)?;
	}
	ignore_signals();
	execute(&tree, &service, &mut record, decision, choice)
}

// ---- rollback -----------------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RollbackDb {
	/// Program only; refused when no snapshot exists (the database may have been migrated).
	Default,
	WithDb,
	AcceptMigratedDb,
}

/// Go back to the release that was installed before the last upgrade.
pub fn rollback(here: &Path, db: RollbackDb) -> Result<u8> {
	let tree = Tree::open(here)?;
	split_if_root(&tree)?;
	crate::transcript_for(&tree.here, "rollback");
	require_owner(&tree)?;
	let _lock = InstallLock::take(&tree.here)?;
	refuse_active_transaction(&tree)?;
	let current = layout::current(&tree.here).ok_or_else(|| {
		Failure::new(
			exit::REFUSED,
			"This install has no previous release to go back to.",
			"It was not upgraded with this program yet.",
			"Install the older version with PYP_ALLOW_DOWNGRADE=true nextpyp upgrade <version>.",
		)
	})?;
	let previous = tree.installed.get("previousRelease").to_string();
	if previous.is_empty() || !layout::release_dir(&tree.here, &previous).is_dir() {
		return Err(Failure::new(
			exit::REFUSED,
			"No previous version is recorded, or its files are gone.",
			format!("installed.toml names previousRelease = \"{previous}\"."),
			"Install the older version with PYP_ALLOW_DOWNGRADE=true nextpyp upgrade <version>.",
		)
		.into());
	}
	let cur_version = tree.version().to_string();
	let old_version = layout::version_of(&previous).to_string();
	let snapshot = snap::dest(&tree, &old_version);
	match db {
		RollbackDb::Default if !snapshot.is_dir() => {
			return Err(Failure::new(
				exit::REFUSED,
				format!("The database may have been migrated by {cur_version}."),
				format!("No snapshot at {}.", snapshot.display()),
				"Re-run with --accept-migrated-db to keep the current database.",
			)
			.into())
		}
		RollbackDb::WithDb if !snapshot.is_dir() => {
			return Err(Failure::new(
				exit::REFUSED,
				"No database snapshot to restore.",
				format!("Expected {}.", snapshot.display()),
				"Re-run with --accept-migrated-db to roll back the program only.",
			)
			.into())
		}
		_ => {}
	}
	ui::steps(4);
	ui::step("Check before the switch");
	let service = Service::detect(&tree);
	let was_running = service.is_running();
	let state = txn::dir(&tree.here);
	fsx::ensure_dir(&state)?;
	fs::copy(
		tree.here.join("installed.toml"),
		state.join("installed.toml.before"),
	)?;
	// The container the previous release ran on: as recorded when it was replaced, else the
	// one its manifest names, else the name an older install gave it.
	let old_container = [
		Some(tree.installed.get("previousContainer").to_string()),
		release_container(&tree, &previous, &old_version),
		Some(format!("pyp-{old_version}.sif")),
	]
	.into_iter()
	.flatten()
	.find(|name| !name.is_empty() && tree.containers.join(name).exists())
	.unwrap_or_default();
	let mut record = Record {
		id: txn::new_id(),
		kind: "rollback".to_string(),
		engine: current.clone(),
		owner: this_process(),
		from: current.clone(),
		to: previous.clone(),
		from_version: cur_version.clone(),
		to_version: old_version.clone(),
		ctr_from: container_target(&tree),
		ctr_to: old_container,
		phase: Phase::Prepared,
		backend: service.backend.as_str().to_string(),
		service_was_running: was_running,
		maint_by_txn: false,
		snapshot: String::new(),
	};
	record.write(&tree.here)?;
	ignore_signals();
	ui::step_done();

	let result = (|| -> Result<()> {
		ui::step("Stop the website");
		record.enter(&tree.here, Phase::Stopping)?;
		if was_running {
			if !svc::maintenance_is_on(&tree) {
				svc::maintenance_on(&tree, &format!("rollback to {old_version}"))?;
				record.maint_by_txn = true;
				record.write(&tree.here)?;
			}
			svc::inhibit(service.backend, true);
			service.stop()?;
		} else {
			ui::say("The website was not running.");
		}
		ui::step_done();
		ui::step(&format!("Switch back to {old_version}"));
		record.enter(&tree.here, Phase::Switching)?;
		faults::point("rollback-switching")?;
		if db == RollbackDb::WithDb {
			let aside = snap::restore(&tree, &snapshot, &cur_version)?;
			ui::say(&format!(
				"Database restored from {}. Work done since the upgrade is kept in {}",
				snapshot.display(),
				aside.display()
			));
		}
		// Forward, to the previous release: the same converge an upgrade uses.
		converge(&tree, &record, true)?;
		// A rollback leaves nothing to roll back to.
		let mut installed = Tree::open(&tree.here)?.installed;
		installed.set("previousVersion", "");
		installed.set("previousRelease", "");
		installed.set("previousContainer", "");
		installed.set("container", &container_target(&tree));
		tree.write_installed(&installed)?;
		ui::step_done();
		ui::step("Start the website");
		record.enter(&tree.here, Phase::Starting)?;
		if was_running {
			service.start()?;
			if !service.wait_healthy() {
				return Err(Failure::new(
					exit::HEALTH,
					format!("nextPYP {old_version} started, but the website did not answer."),
					format!("Nothing answered at {} in time.", tree.listen_url()),
					"The files of the previous version are in place. Read the website log (nextpyp logs), then run nextpyp recover.",
				)
				.into());
			}
		}
		ui::step_done();
		Ok(())
	})();
	match result {
		Ok(()) => {
			commit(&tree, &mut record)?;
			ui::ok(&format!(
				"Rolled back to nextPYP {old_version}. The files of {cur_version} stay in {}.",
				layout::release_dir(&tree.here, &current).display()
			));
			Ok(exit::OK)
		}
		Err(err) => {
			let code = crate::report(&err);
			if record.phase < Phase::Starting {
				// Nothing of the old version ran: undo the switch.
				let seen = observe(&tree, &record, &service, false);
				let decision = txn::decide(&record, &seen);
				execute(&tree, &service, &mut record, decision, None)?;
			} else {
				ui::say(
					"The rollback is recorded as unfinished. When the problem is fixed, run: nextpyp recover",
				);
			}
			Ok(if code == exit::OK { exit::ACTIVATE } else { code })
		}
	}
}
