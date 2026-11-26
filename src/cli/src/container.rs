//! The compute container: fetched, verified, installed behind `pyp.sif`, and its status for
//! the website.
//!
//! Layout in the containers directory:
//!
//!   pyp.sif -> pyp-<version>-<sha12>.sif   the link jobs run
//!   pyp-<version>-<sha12>.sif              one verified container, mode 0444. <sha12> is the
//!                                          start of its SHA-256, and a file gets this name
//!                                          only after that hash was checked: present means
//!                                          verified. A rolling channel that is republished
//!                                          gives a different name, so two builds of one
//!                                          version never fight over a file.
//!   .staging/<version>/pyp.sif.partial     a download in progress
//!   fetch-status.json                      what the website shows: downloading, verifying,
//!                                          verified, failed
//!   .fetch.lock.d/                         one download at a time
//!
//! From installs before this naming: `pyp-<version>.sif` with a `.sha256` sidecar, or a plain
//! `pyp.sif` file. One that matches the release is given the new name too (a hard link, so
//! the old name keeps working for jobs that were started with it).

use std::fs;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::faults;
use crate::fsx;
use crate::lock::{self, Lock};
use crate::net::Client;
use crate::release::{Release, Source};
use crate::timings::{self, Timing};
use crate::ui;
use crate::verify;

pub const FILE: &str = "pyp.sif";

/// The four states the website understands.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum State {
	Downloading,
	Verifying,
	Verified,
	Failed,
}

impl State {
	pub fn as_str(self) -> &'static str {
		match self {
			State::Downloading => "downloading",
			State::Verifying => "verifying",
			State::Verified => "verified",
			State::Failed => "failed",
		}
	}

	pub fn parse(s: &str) -> Option<State> {
		match s {
			"downloading" => Some(State::Downloading),
			"verifying" => Some(State::Verifying),
			"verified" => Some(State::Verified),
			"failed" => Some(State::Failed),
			_ => None,
		}
	}
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Status {
	pub state: State,
	pub bytes: u64,
	pub total: u64,
	pub error: String,
}

pub struct Store {
	pub dir: PathBuf,
	pub version: String,
}

/// The file name of the container of `version` whose SHA-256 is `hash`.
pub fn name_for(version: &str, hash: &str) -> String {
	format!("pyp-{version}-{}.sif", &hash[..hash.len().min(12)])
}

/// The version a container file name belongs to: `pyp-<version>-<sha12>.sif`, or the older
/// `pyp-<version>.sif`. None for any other name.
pub fn version_of_name(name: &str) -> Option<&str> {
	let middle = name.strip_prefix("pyp-")?.strip_suffix(".sif")?;
	if let Some((version, tail)) = middle.rsplit_once('-') {
		if tail.len() == 12 && tail.chars().all(|c| c.is_ascii_hexdigit()) && !version.is_empty() {
			return Some(version);
		}
	}
	(!middle.is_empty()).then_some(middle)
}

/// The name of the container a sealed release was published with, from the manifest kept in
/// the release directory. None when the release lists no compute container.
pub fn name_in_release(release_dir: &Path, version: &str) -> Option<String> {
	hash_in_release(release_dir).map(|hash| name_for(version, &hash))
}

/// The SHA-256 of the compute container in the manifest a sealed release keeps.
pub fn hash_in_release(release_dir: &Path) -> Option<String> {
	let text = fs::read_to_string(release_dir.join("SHA256SUMS")).ok()?;
	let manifest = verify::Manifest::parse(&text).ok()?;
	manifest.hash_of(FILE).map(str::to_string)
}

impl Store {
	pub fn new(dir: &Path, version: &str) -> Store {
		Store {
			dir: dir.to_path_buf(),
			version: version.to_string(),
		}
	}

	pub fn live_link(&self) -> PathBuf {
		self.dir.join(FILE)
	}

	/// What the live link points at, as a file name in this directory.
	pub fn live_name(&self) -> Option<String> {
		let target = fs::read_link(self.live_link()).ok()?;
		target.file_name().map(|n| n.to_string_lossy().into_owned())
	}

	/// Where the verified container with this hash lives.
	pub fn addressed(&self, hash: &str) -> PathBuf {
		self.dir.join(name_for(&self.version, hash))
	}

	/// The name this version's container had before names carried a hash.
	fn legacy(&self) -> PathBuf {
		self.dir.join(format!("pyp-{}.sif", self.version))
	}

	pub fn staging(&self) -> PathBuf {
		self.dir.join(".staging").join(&self.version)
	}

	pub fn partial(&self) -> PathBuf {
		self.staging().join(format!("{FILE}.partial"))
	}

	pub fn status_path(&self) -> PathBuf {
		self.dir.join("fetch-status.json")
	}

	pub fn lock_dir(&self) -> PathBuf {
		self.dir.join(".fetch.lock.d")
	}

	/// A container of this version that the live link points at. None when there is no
	/// live container, or it belongs to another version.
	pub fn live_of_this_version(&self) -> Option<PathBuf> {
		let name = self.live_name()?;
		let path = self.dir.join(&name);
		(version_of_name(&name) == Some(self.version.as_str()) && path.is_file()).then_some(path)
	}

	// ---- status ------------------------------------------------------------------------------

	pub fn write_status(&self, state: State, bytes: u64, total: u64, error: &str) -> Result<()> {
		let error: String = error
			.chars()
			.filter(|c| !matches!(c, '"' | '\\' | '\n' | '\r'))
			.collect();
		let json = format!(
			"{{\n  \"state\": \"{}\",\n  \"bytes\": {bytes},\n  \"total\": {total},\n  \"error\": \"{error}\"\n}}\n",
			state.as_str()
		);
		fsx::ensure_dir(&self.dir)?;
		// 0444: the website binds it read-only, and nothing else edits it.
		let path = self.status_path();
		if path.exists() {
			let _ = fsx::set_mode(&path, 0o644);
		}
		fsx::write_atomic(&path, json.as_bytes(), 0o444)
	}

	pub fn read_status(&self) -> Option<Status> {
		let text = fs::read_to_string(self.status_path()).ok()?;
		parse_status(&text)
	}

	/// The hash an older install's sidecar recorded for `path`, if the file has not changed
	/// since.
	fn recorded_hash(&self, path: &Path) -> Option<String> {
		let sidecar = PathBuf::from(format!("{}.sha256", path.display()));
		let text = fs::read_to_string(sidecar).ok()?;
		let mut parts = text.split_whitespace();
		if parts.next()? != "match" {
			return None;
		}
		let hash = parts.next()?.to_string();
		let size: u64 = parts.next()?.parse().ok()?;
		let mtime: i64 = parts.next()?.parse().ok()?;
		if file_identity(path) == (size, mtime) {
			Some(hash)
		} else {
			None
		}
	}

	/// Mismatches seen for one manifest, so a bad publish is not downloaded twenty times by a
	/// unit that restarts on failure.
	fn mismatch_count(&self, manifest_hash: &str) -> u32 {
		let path = self.staging().join("mismatches");
		let text = fs::read_to_string(path).unwrap_or_default();
		let mut parts = text.split_whitespace();
		match (parts.next(), parts.next()) {
			(Some(h), Some(n)) if h == manifest_hash => n.parse().unwrap_or(0),
			_ => 0,
		}
	}

	fn note_mismatch(&self, manifest_hash: &str) {
		let n = self.mismatch_count(manifest_hash) + 1;
		let _ = fsx::ensure_dir(&self.staging());
		let _ = fsx::write_atomic(
			&self.staging().join("mismatches"),
			format!("{manifest_hash} {n}\n").as_bytes(),
			0o644,
		);
	}

	// ---- the work ------------------------------------------------------------------------------

	/// Fetch, verify and install the compute container of this version, and return where it
	/// is. Idempotent: a container that is already there under its verified name is left
	/// alone; a partial download is resumed.
	///
	/// `link` says whether pyp.sif may be pointed at the result. It is true when the container
	/// of the installed release is fetched, and false when an upgrade fetches the next
	/// release's container ahead of time: jobs keep running the installed one until the
	/// upgrade switches the link.
	///
	/// `pin` is the hash the caller needs (that of a release it has already verified). When the
	/// source now publishes other bytes under this version, the channel was republished, and
	/// that is said rather than a different container installed.
	pub fn fetch(
		&self,
		client: Option<&Client>,
		source: Source,
		link: bool,
		pin: Option<&str>,
	) -> Result<PathBuf> {
		fsx::ensure_dir(&self.dir)?;
		let lock = Lock::take(&self.lock_dir(), "compute container download")?;
		ui::steps(5);

		ui::step(&format!("Check release {}", self.version));
		let release = Release::load(&self.version, source, client)?;
		let expected = release.expected_hash(FILE)?;
		if pin.is_some_and(|wanted| wanted != expected) {
			return Err(Failure::new(
				exit::DOWNLOAD,
				format!(
					"Release {} was republished since this copy of it was fetched.",
					self.version
				),
				"The server now has another build under that name, with another compute container.",
				format!("Fetch the new build: nextpyp upgrade {}", self.version),
			)
			.into());
		}
		let manifest_hash = verify::sha256_bytes(&release.manifest_bytes);
		let target = self.addressed(&expected);
		ui::detail(&format!("{FILE} must have SHA-256 {expected}"), false);
		if let Some(s) = &release.signer {
			ui::detail(
				&format!("manifest signed by subkey {} of the release key", s.fingerprint),
				false,
			);
		}
		ui::step_done();

		ui::step("Check the installed container");
		if fs::metadata(&target).map(|m| m.len() > 0).unwrap_or(false) {
			// The name says it: this file was checked against this hash when it was installed.
			return self.finish(&target, link, lock, true);
		}
		if let Some(old) = self.adopt_older(&expected, &target)? {
			ui::say(&format!(
				"{} is this release's container; it is now also {}.",
				old.display(),
				target.display()
			));
			return self.finish(&target, link, lock, true);
		}
		if self.mismatch_count(&manifest_hash) >= 2 {
			return Err(Failure::new(
				exit::VERIFY,
				format!(
					"The published {FILE} for {} has failed its checksum twice.",
					self.version
				),
				"Downloading it again would give the same bytes. The release is damaged on the server.",
				"Report this to the nextPYP team. The check runs again when the release is republished.",
			)
			.into());
		}
		ui::step_done();

		ui::step(&format!("Download {FILE}"));
		let partial = self.partial();
		fsx::ensure_dir(&self.staging())?;
		let have = fsx::size_or_zero(&partial);
		if have > 0 {
			ui::say(&format!("Resuming from {}", ui::human_bytes(have)));
		}
		let total_hint = release.remote_size(client, FILE)?;
		// Room for it, before an hour of download finds out that there is none.
		if let (Some(total), Some((_, free_kib))) = (total_hint, crate::check::space_kib(&self.dir)) {
			let needed = total.saturating_sub(have);
			if free_kib.saturating_mul(1024) < needed {
				let why = format!(
					"{} has {} free, and the container needs {} more.",
					self.dir.display(),
					ui::human_bytes(free_kib.saturating_mul(1024)),
					ui::human_bytes(needed)
				);
				self.write_status(State::Failed, have, total, "not enough disk space")?;
				return Err(Failure::new(
					exit::PREFLIGHT,
					"There is not enough disk space for the compute container.",
					why,
					"Free space there (nextpyp prune --when-idle removes the previous version's container once no job uses it), then run the same command again. A disk quota can be full while df still shows free space.",
				)
				.into());
			}
		}
		self.write_status(State::Downloading, have, total_hint.unwrap_or(0), "")?;
		let mut bar = ui::Progress::new(FILE, total_hint.unwrap_or(0));
		let mut writer = StatusWriter::new(self, State::Downloading, total_hint.unwrap_or(0));
		let fetched = release.fetch_into(client, FILE, &partial, |done, total| {
			if let Some(t) = total {
				writer.total = t;
			}
			bar.update(done);
			writer.update(done);
		});
		bar.finish();
		let size = match fetched {
			Ok(size) => size,
			Err(err) => {
				self.write_status(
					State::Failed,
					fsx::size_or_zero(&partial),
					total_hint.unwrap_or(0),
					&short(&err),
				)?;
				return Err(err);
			}
		};
		faults::point("fetch-after-download")?;
		ui::step_done();

		ui::step(&format!("Verify {FILE}"));
		self.write_status(State::Verifying, 0, size, "")?;
		let mut bar = ui::Progress::new(&format!("checksum {FILE}"), size);
		let mut writer = StatusWriter::new(self, State::Verifying, size);
		let checked = release.check_file(FILE, &partial, |done| {
			bar.update(done);
			writer.update(done);
		});
		bar.finish();
		if let Err(err) = checked {
			// The bytes are wrong: keeping them would make every later run fail the same way.
			let _ = fs::remove_file(&partial);
			self.note_mismatch(&manifest_hash);
			self.write_status(State::Failed, size, size, "checksum mismatch")?;
			return Err(err);
		}
		faults::point("fetch-after-verify")?;
		ui::step_done();

		ui::step("Install");
		faults::point("fetch-before-publish")?;
		// Only now does the file get the name that says "verified".
		let _ = fsx::set_mode(&partial, 0o444);
		fsx::rename_durable(&partial, &target)?;
		self.finish(&target, link, lock, false)
	}

	/// The last part of every fetch: the link (when asked for), the status, the housekeeping.
	fn finish(&self, target: &Path, link: bool, lock: Lock, already: bool) -> Result<PathBuf> {
		let mut linked = false;
		if link {
			match self.live_of_this_version() {
				// The website is running this version on another build's container (the
				// channel was republished since). The switch is the upgrade's to make.
				Some(live) if live != target && !same_file(&live, target) => {
					ui::say(&format!(
						"Jobs keep using {} until the upgrade switches to this release's container:",
						live.display()
					));
					ui::command(&format!("nextpyp upgrade {}", self.version));
				}
				_ => {
					self.retire_regular_live()?;
					self.retarget_live(target)?;
					linked = true;
				}
			}
		}
		let size = fsx::size_or_zero(target);
		// Status before the last housekeeping, so a crash here cannot leave "verifying" at 100%.
		self.write_status(State::Verified, size, size, "")?;
		let _ = fs::remove_file(self.staging().join("mismatches"));
		let _ = fs::remove_dir(self.staging());
		ui::step_done();
		if already {
			ui::ok(&format!(
				"The compute container for {} is installed and matches the release.",
				self.version
			));
		} else {
			ui::ok(&format!("The compute container is {}", target.display()));
		}
		let _ = linked;
		lock.release();
		Ok(target.to_path_buf())
	}

	/// A container from before names carried a hash (`pyp-<version>.sif`, or a plain `pyp.sif`
	/// file) that is this release's: it gets the verified name as well, by a hard link, so
	/// the old name keeps working for jobs that hold it. Returns the old path when adopted.
	fn adopt_older(&self, expected: &str, target: &Path) -> Result<Option<PathBuf>> {
		let live = self.live_link();
		let mut candidates = vec![self.legacy()];
		if fs::symlink_metadata(&live).map(|m| m.is_file()).unwrap_or(false) {
			candidates.push(live);
		}
		for old in candidates {
			if !fs::metadata(&old)
				.map(|m| m.is_file() && m.len() > 0)
				.unwrap_or(false)
			{
				continue;
			}
			let hash = match self.recorded_hash(&old) {
				Some(h) => h,
				None => {
					let size = fsx::size_or_zero(&old);
					self.write_status(State::Verifying, 0, size, "")?;
					let mut bar = ui::Progress::new(
						&format!(
							"checksum {}",
							old.file_name().unwrap_or_default().to_string_lossy()
						),
						size,
					);
					let mut writer = StatusWriter::new(self, State::Verifying, size);
					let h = verify::sha256_file(&old, |done| {
						bar.update(done);
						writer.update(done);
					})?;
					bar.finish();
					h
				}
			};
			if hash != expected {
				continue;
			}
			if fs::hard_link(&old, target).is_err() {
				// A filesystem without hard links: the file takes the new name, and the old
				// name becomes a link to it.
				fsx::rename_durable(&old, target)?;
				let name = target.file_name().map(PathBuf::from).unwrap_or_default();
				let _ = fsx::symlink_atomic(&name, &old);
			}
			let _ = fsx::set_mode(target, 0o444);
			return Ok(Some(old));
		}
		Ok(None)
	}

	/// Take a container file a person already has (PYP_CONTAINER_SOURCE) instead of
	/// downloading one. It must be the release's: its hash is checked first, and a file that
	/// is not is refused, never installed.
	pub fn adopt(&self, file: &Path, expected: &str, link: bool) -> Result<PathBuf> {
		fsx::ensure_dir(&self.dir)?;
		let lock = Lock::take(&self.lock_dir(), "compute container download")?;
		let target = self.addressed(expected);
		if !fs::metadata(&target).map(|m| m.len() > 0).unwrap_or(false) {
			let size = fsx::size_or_zero(file);
			self.write_status(State::Verifying, 0, size, "")?;
			let mut bar = ui::Progress::new(
				&format!(
					"checksum {}",
					file.file_name().unwrap_or_default().to_string_lossy()
				),
				size,
			);
			let mut writer = StatusWriter::new(self, State::Verifying, size);
			let hash = verify::sha256_file(file, |done| {
				bar.update(done);
				writer.update(done);
			})?;
			bar.finish();
			if hash != expected {
				self.write_status(State::Failed, size, size, "checksum mismatch")?;
				return Err(Failure::new(
					exit::VERIFY,
					format!("{} is not the compute container of this release.", file.display()),
					format!("Its SHA-256 is {hash}; the release's manifest says {expected}."),
					"Unset PYP_CONTAINER_SOURCE to download the right one, or point it at the pyp.sif of this exact release.",
				)
				.into());
			}
			if fs::hard_link(file, &target).is_err() {
				// Another filesystem: a copy, under a temporary name until it is whole.
				fsx::ensure_dir(&self.staging())?;
				let partial = self.partial();
				fs::copy(file, &partial)
					.with_context(|| format!("could not copy {} to {}", file.display(), partial.display()))?;
				fsx::rename_durable(&partial, &target)?;
			}
			let _ = fsx::set_mode(&target, 0o444);
		}
		ui::steps(1);
		ui::step("Install");
		self.finish(&target, link, lock, false)
	}

	/// A regular pyp.sif that is not this release's container is moved aside, never deleted.
	fn retire_regular_live(&self) -> Result<()> {
		let live = self.live_link();
		if let Ok(m) = fs::symlink_metadata(&live) {
			if m.is_file() {
				let stamp = chrono_like_stamp();
				let aside = self.dir.join(format!("pyp-unknown-{stamp}.sif"));
				ui::say(&format!(
					"Moving the existing {FILE} aside to {}",
					aside.display()
				));
				fsx::rename_durable(&live, &aside)?;
			}
		}
		Ok(())
	}

	/// Point pyp.sif at a container of this directory, in one rename.
	fn retarget_live(&self, target: &Path) -> Result<()> {
		let live = self.live_link();
		let name = target.file_name().map(PathBuf::from).unwrap_or_default();
		if fs::read_link(&live).ok().as_deref() == Some(name.as_path()) {
			return Ok(());
		}
		fsx::symlink_atomic(&name, &live)
			.with_context(|| format!("could not point {} at {}", live.display(), name.display()))
	}
}

/// Whether two names are the same file (hard links of one another).
pub fn same_file(a: &Path, b: &Path) -> bool {
	use std::os::unix::fs::MetadataExt;
	match (fs::metadata(a), fs::metadata(b)) {
		(Ok(x), Ok(y)) => x.dev() == y.dev() && x.ino() == y.ino(),
		_ => false,
	}
}

/// Writes the status file as a transfer progresses, at most every two seconds.
struct StatusWriter<'a> {
	store: &'a Store,
	state: State,
	total: u64,
	last: Instant,
}

impl<'a> StatusWriter<'a> {
	fn new(store: &'a Store, state: State, total: u64) -> Self {
		Self {
			store,
			state,
			total,
			last: Instant::now() - Duration::from_secs(10),
		}
	}

	fn update(&mut self, bytes: u64) {
		if self.last.elapsed() >= Duration::from_secs(2) {
			self.last = Instant::now();
			// A status that cannot be written must not stop a download of tens of GiB.
			let _ = self.store.write_status(self.state, bytes, self.total, "");
		}
	}
}

pub fn parse_status(text: &str) -> Option<Status> {
	let field = |key: &str| -> Option<String> {
		let marker = format!("\"{key}\"");
		let at = text.find(&marker)? + marker.len();
		let rest = text[at..].trim_start().strip_prefix(':')?.trim_start();
		if let Some(quoted) = rest.strip_prefix('"') {
			Some(quoted.split('"').next().unwrap_or("").to_string())
		} else {
			Some(
				rest.split([',', '\n', '}'])
					.next()
					.unwrap_or("")
					.trim()
					.to_string(),
			)
		}
	};
	Some(Status {
		state: State::parse(&field("state")?)?,
		bytes: field("bytes")?.parse().unwrap_or(0),
		total: field("total")?.parse().unwrap_or(0),
		error: field("error").unwrap_or_default(),
	})
}

fn file_identity(path: &Path) -> (u64, i64) {
	use std::os::unix::fs::MetadataExt;
	fs::metadata(path).map(|m| (m.len(), m.mtime())).unwrap_or((0, 0))
}

fn chrono_like_stamp() -> String {
	let secs = std::time::SystemTime::now()
		.duration_since(std::time::UNIX_EPOCH)
		.map(|d| d.as_secs())
		.unwrap_or(0);
	// Days since the epoch to a calendar date (proleptic Gregorian), then the time.
	let days = secs / 86400;
	let (y, m, d) = civil_from_days(days as i64);
	format!(
		"{y:04}{m:02}{d:02}T{:02}{:02}{:02}Z",
		(secs / 3600) % 24,
		(secs / 60) % 60,
		secs % 60
	)
}

fn civil_from_days(z: i64) -> (i64, u32, u32) {
	let z = z + 719_468;
	let era = z.div_euclid(146_097);
	let doe = z.rem_euclid(146_097);
	let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
	let y = yoe + era * 400;
	let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
	let mp = (5 * doy + 2) / 153;
	let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
	let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
	(if m <= 2 { y + 1 } else { y }, m, d)
}

fn short(err: &anyhow::Error) -> String {
	err.to_string().chars().take(200).collect()
}

/// `nextpyp fetch-status [--watch]`: what the website would show, from the status file.
pub fn show_status(store: &Store, watch: bool) -> Result<u8> {
	let mut spinner: Option<ui::Progress> = None;
	loop {
		let status = store.read_status();
		let line = match &status {
			None => "No container download is recorded.".to_string(),
			Some(s) => {
				let word = match s.state {
					State::Verifying => "container checksum",
					_ => "container download",
				};
				let mut line = format!(
					"{word}: {} {} {}",
					s.state.as_str(),
					ui::bar(s.bytes, s.total, 20),
					ui::amounts(s.bytes, s.total)
				);
				if !s.error.is_empty() {
					line.push_str(&format!("  error: {}", s.error));
				}
				line
			}
		};
		let finished = matches!(
			status.as_ref().map(|s| s.state),
			None | Some(State::Verified) | Some(State::Failed)
		);
		if !watch || finished || !ui::is_terminal() {
			if let Some(bar) = spinner.take() {
				bar.finish();
			}
			ui::say(&line);
			if !watch || finished {
				return Ok(match status.as_ref().map(|s| s.state) {
					Some(State::Failed) => exit::DOWNLOAD,
					_ => exit::OK,
				});
			}
		} else if let Some(s) = &status {
			let bar = spinner.get_or_insert_with(|| {
				ui::Progress::new(
					if s.state == State::Verifying {
						"checksum"
					} else {
						FILE
					},
					s.total,
				)
			});
			bar.update(s.bytes);
		}
		std::thread::sleep(timings::get(Timing::JobPoll).min(Duration::from_secs(2)));
	}
}

#[allow(dead_code)]
pub fn holder(store: &Store) -> Option<lock::Holder> {
	lock::holder(&store.lock_dir())
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn the_status_file_round_trips_and_matches_the_shell_format() {
		let dir = std::env::temp_dir().join(format!("nextpyp-container-{}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		let store = Store::new(&dir, "test");
		store
			.write_status(State::Downloading, 10, 100, "a \"quoted\" error\nwith a newline")
			.unwrap();
		let text = fs::read_to_string(store.status_path()).unwrap();
		assert_eq!(text, "{\n  \"state\": \"downloading\",\n  \"bytes\": 10,\n  \"total\": 100,\n  \"error\": \"a quoted errorwith a newline\"\n}\n");
		let status = store.read_status().unwrap();
		assert_eq!(status.state, State::Downloading);
		assert_eq!((status.bytes, status.total), (10, 100));
		store.write_status(State::Verified, 100, 100, "").unwrap();
		assert_eq!(store.read_status().unwrap().state, State::Verified);
	}

	#[test]
	fn the_shells_own_status_file_is_read() {
		let s = parse_status("{\n  \"state\": \"verifying\",\n  \"bytes\": 12478251008,\n  \"total\": 46942507008,\n  \"error\": \"\"\n}\n").unwrap();
		assert_eq!(s.state, State::Verifying);
		assert_eq!(s.bytes, 12478251008);
		assert!(parse_status("{\"state\": \"odd\"}").is_none());
	}

	#[test]
	fn names_carry_the_version_and_the_start_of_the_hash() {
		let hash = "512f11fd053efb0bf9add764e8e9d3e70b0cc07c26db1d870669e0ff8a4f3879";
		assert_eq!(name_for("0.7.4", hash), "pyp-0.7.4-512f11fd053e.sif");
		assert_eq!(version_of_name("pyp-0.7.4-512f11fd053e.sif"), Some("0.7.4"));
		assert_eq!(version_of_name("pyp-test-512f11fd053e.sif"), Some("test"));
		// The older name, and a version that itself contains a dash.
		assert_eq!(version_of_name("pyp-0.7.4.sif"), Some("0.7.4"));
		assert_eq!(version_of_name("pyp-0.7.4-rc1.sif"), Some("0.7.4-rc1"));
		assert_eq!(
			version_of_name("pyp-0.7.4-rc1-512f11fd053e.sif"),
			Some("0.7.4-rc1")
		);
		assert_eq!(version_of_name("pyp.sif"), None);
		assert_eq!(version_of_name("nextPYP.sif"), None);
	}

	#[test]
	fn an_older_container_that_matches_gets_the_verified_name_too() {
		let dir = std::env::temp_dir().join(format!("nextpyp-adopt-{}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		let store = Store::new(&dir, "1.0");
		fs::write(dir.join("pyp-1.0.sif"), "container bytes").unwrap();
		let hash = verify::sha256_bytes(b"container bytes");
		let target = store.addressed(&hash);
		let adopted = store.adopt_older(&hash, &target).unwrap();
		assert_eq!(adopted, Some(dir.join("pyp-1.0.sif")));
		assert!(same_file(&dir.join("pyp-1.0.sif"), &target));
		// Another release's bytes under the old name are not adopted.
		let other = verify::sha256_bytes(b"other bytes");
		assert_eq!(store.adopt_older(&other, &store.addressed(&other)).unwrap(), None);
		assert!(!store.addressed(&other).exists());
		// The link follows the verified name; a job that holds the old name still has its file.
		store.retarget_live(&target).unwrap();
		assert_eq!(
			store.live_name().as_deref(),
			target.file_name().and_then(|n| n.to_str())
		);
		assert_eq!(store.live_of_this_version(), Some(target.clone()));
		assert_eq!(Store::new(&dir, "2.0").live_of_this_version(), None);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn dates_are_right() {
		assert_eq!(civil_from_days(0), (1970, 1, 1));
		assert_eq!(civil_from_days(20_782), (2026, 11, 25));
	}
}
