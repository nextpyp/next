//! A published release: where it comes from, its verified manifest, and its files.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::net::{self, Client};
use crate::ui;
use crate::verify::{self, Manifest, Signer};

pub const DEFAULT_WWW: &str = "https://nextpyp.app/files/pyp";

/// Where release files are read from.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Source {
	/// A web address, the directory of one version: https://nextpyp.app/files/pyp/0.7.4
	Http { base: String },
	/// A local copy of that directory (PYP_DIST).
	Dist { dir: PathBuf },
}

impl Source {
	/// The source for a version, from the environment: PYP_DIST first, then PYP_MIRROR or
	/// PYP_WWW (the directory of this version), else the nextPYP server.
	pub fn for_version(version: &str) -> Source {
		if let Some(dist) = std::env::var_os("PYP_DIST").filter(|v| !v.is_empty()) {
			return Source::Dist {
				dir: PathBuf::from(dist),
			};
		}
		let base = std::env::var("PYP_MIRROR")
			.ok()
			.filter(|v| !v.is_empty())
			.or_else(|| std::env::var("PYP_WWW").ok().filter(|v| !v.is_empty()))
			.unwrap_or_else(|| format!("{DEFAULT_WWW}/{version}"));
		Source::Http {
			base: base.trim_end_matches('/').to_string(),
		}
	}

	pub fn describe(&self) -> String {
		match self {
			Source::Http { base } => base.clone(),
			Source::Dist { dir } => dir.display().to_string(),
		}
	}

	#[allow(dead_code)] // the release fetch of M4 names every file by it
	pub fn url(&self, name: &str) -> String {
		match self {
			Source::Http { base } => format!("{base}/{name}"),
			Source::Dist { dir } => dir.join(name).display().to_string(),
		}
	}

	/// A small file of the release, or None when the source does not have it.
	fn small(&self, client: Option<&Client>, name: &str) -> Result<Option<Vec<u8>>> {
		match self {
			Source::Dist { dir } => {
				let path = dir.join(name);
				if path.is_file() {
					Ok(Some(
						fs::read(&path).with_context(|| format!("could not read {}", path.display()))?,
					))
				} else {
					Ok(None)
				}
			}
			Source::Http { base } => client
				.ok_or_else(|| anyhow::anyhow!("no download client for {base}"))?
				.get_small(&format!("{base}/{name}")),
		}
	}
}

/// A release whose manifest has been verified. Every file taken from it is checked against
/// that manifest.
pub struct Release {
	pub version: String,
	pub source: Source,
	pub manifest: Manifest,
	pub manifest_bytes: Vec<u8>,
	/// Who signed the manifest. None only when the release is unsigned and that was allowed.
	pub signer: Option<Signer>,
}

impl Release {
	/// Read and verify the manifest of `version` from its source. Fails closed: a missing
	/// signature needs PYP_ALLOW_UNSIGNED=true; an invalid one is never accepted.
	pub fn load(version: &str, source: Source, client: Option<&Client>) -> Result<Release> {
		let what = format!("Release {version} at {}", source.describe());
		let manifest_bytes = source.small(client, "SHA256SUMS")?.ok_or_else(|| {
			Failure::new(
				exit::DOWNLOAD,
				format!("{what} has no manifest (SHA256SUMS)."),
				"Every release publishes one; without it the files cannot be checked.",
				"Check the version name and the mirror or PYP_DIST setting.",
			)
		})?;
		let manifest = Manifest::parse(&String::from_utf8_lossy(&manifest_bytes))?;
		let signer = match source.small(client, "SHA256SUMS.asc")? {
			Some(asc) => Some(verify::verify_signature(
				&manifest_bytes,
				&String::from_utf8_lossy(&asc),
			)?),
			None if verify::unsigned_allowed() => {
				ui::warn(&format!(
					"{what} is not signed. It is accepted because PYP_ALLOW_UNSIGNED=true."
				));
				None
			}
			None => return Err(verify::unsigned_refused(&what)),
		};
		Ok(Release {
			version: version.to_string(),
			source,
			manifest,
			manifest_bytes,
			signer,
		})
	}

	/// Whether the published manifest is still the one this release was loaded from.
	pub fn still_current(&self, client: Option<&Client>) -> Result<bool> {
		match self.source.small(client, "SHA256SUMS")? {
			Some(bytes) => Ok(bytes == self.manifest_bytes),
			None => Ok(false),
		}
	}

	pub fn republished(&self) -> anyhow::Error {
		Failure::new(
			exit::DOWNLOAD,
			format!("Release {} was republished while it was being downloaded.", self.version),
			"Its manifest changed, so the files already fetched may not belong together.",
			format!("Run the same command again to fetch the new release: nextpyp fetch-containers (or nextpyp upgrade {}).", self.version),
		)
		.into()
	}

	pub fn expected_hash(&self, name: &str) -> Result<String> {
		self.manifest.hash_of(name).map(str::to_string).ok_or_else(|| {
			Failure::new(
				exit::VERIFY,
				format!("Release {} does not list {name}.", self.version),
				"The manifest names every file of a release; a file it does not name is not part of it.",
				"Check the version name, or report this to the nextPYP team.",
			)
			.into()
		})
	}

	/// The size of `name` at the source, when it can be known without downloading it.
	pub fn remote_size(&self, client: Option<&Client>, name: &str) -> Result<Option<u64>> {
		match &self.source {
			Source::Dist { dir } => Ok(fs::metadata(dir.join(name)).ok().map(|m| m.len())),
			Source::Http { base } => match client {
				Some(c) => c.remote_size(&format!("{base}/{name}")),
				None => Ok(None),
			},
		}
	}

	/// Bring `name` into `partial`, whole: downloaded (resuming what is there) or copied from
	/// the local distribution. `progress(bytes, total)` reports the transfer. The manifest is
	/// re-read before each connection; a change means the release was republished.
	pub fn fetch_into(
		&self,
		client: Option<&Client>,
		name: &str,
		partial: &Path,
		mut progress: impl FnMut(u64, Option<u64>),
	) -> Result<u64> {
		match &self.source {
			Source::Dist { dir } => {
				let src = dir.join(name);
				if !src.is_file() {
					return Err(net::not_in_dist(dir, name));
				}
				let total = fs::metadata(&src)?.len();
				copy_with_progress(&src, partial, |done| progress(done, Some(total)))?;
				Ok(total)
			}
			Source::Http { base } => {
				let client = client.ok_or_else(|| anyhow::anyhow!("no download client for {base}"))?;
				let url = format!("{base}/{name}");
				let total = client.remote_size(&url)?;
				client.download(
					&url,
					partial,
					total,
					|done| progress(done, total),
					|| {
						if self.still_current(Some(client))? {
							Ok(())
						} else {
							Err(self.republished())
						}
					},
				)
			}
		}
	}

	/// Check a complete file against the manifest. Returns its hash.
	pub fn check_file(&self, name: &str, path: &Path, progress: impl FnMut(u64)) -> Result<String> {
		let expected = self.expected_hash(name)?;
		let actual = verify::sha256_file(path, progress)?;
		if actual != expected {
			return Err(Failure::new(
				exit::VERIFY,
				format!("{name} does not match the release manifest."),
				format!("Expected {expected}, got {actual}."),
				"The download was damaged or the release was republished. The file was discarded; re-run the same command.",
			)
			.into());
		}
		Ok(actual)
	}
}

/// Copy a file, resuming into `dest` when a prefix of it is already there, with progress.
fn copy_with_progress(src: &Path, dest: &Path, mut progress: impl FnMut(u64)) -> Result<()> {
	use std::io::{Read, Seek, SeekFrom, Write};
	if let Some(dir) = dest.parent() {
		fs::create_dir_all(dir)?;
	}
	let total = fs::metadata(src)?.len();
	let have = fs::metadata(dest).map(|m| m.len()).unwrap_or(0);
	let have = if have > total { 0 } else { have };
	let mut from = fs::File::open(src).with_context(|| format!("could not open {}", src.display()))?;
	let mut to = fs::OpenOptions::new()
		.create(true)
		.append(true)
		.open(dest)
		.with_context(|| format!("could not write {}", dest.display()))?;
	if have < to.metadata()?.len() {
		to.set_len(have)?;
	}
	from.seek(SeekFrom::Start(have))?;
	let mut done = have;
	let mut buf = vec![0u8; 1 << 20];
	loop {
		let n = from.read(&mut buf)?;
		if n == 0 {
			break;
		}
		to.write_all(&buf[..n])
			.with_context(|| format!("could not write {}", dest.display()))?;
		done += n as u64;
		progress(done);
	}
	to.sync_all()?;
	Ok(())
}

/// The newest numbered version the server publishes, from version-info.js.
pub fn latest(client: &Client) -> Result<String> {
	let root = std::env::var("PYP_WWW_ROOT")
		.ok()
		.filter(|v| !v.is_empty())
		.unwrap_or_else(|| DEFAULT_WWW.to_string());
	let url = format!("{}/version-info.js", root.trim_end_matches('/'));
	let bytes = client.get_small(&url)?.ok_or_else(|| {
		Failure::new(
			exit::DOWNLOAD,
			"The list of versions could not be fetched.",
			format!("{url} was not found."),
			"Check the network, or see https://nextpyp.app/docs for the current version.",
		)
	})?;
	let text = String::from_utf8_lossy(&bytes);
	let versions = parse_version_info(&text).ok_or_else(|| {
		Failure::new(
			exit::VERIFY,
			"The list of versions could not be read.",
			format!("{url} is not a plain list of version names."),
			"Report this to the nextPYP team.",
		)
	})?;
	versions
		.iter()
		.filter(|v| v.chars().next().map(|c| c.is_ascii_digit()).unwrap_or(false))
		.max_by(|a, b| version_key(a).cmp(&version_key(b)))
		.cloned()
		.ok_or_else(|| anyhow::anyhow!("the version list names no numbered version"))
}

/// The quoted strings of a JavaScript array of version names. None when the text is anything
/// else: it is never executed, only read.
pub fn parse_version_info(text: &str) -> Option<Vec<String>> {
	if text
		.chars()
		.any(|c| !(c.is_ascii_graphic() || c.is_ascii_whitespace()))
	{
		return None;
	}
	let start = text.find('[')?;
	let end = text[start..].find(']')? + start;
	let body = &text[start + 1..end];
	let mut versions = Vec::new();
	for item in body.split(',') {
		let item = item.trim();
		if item.is_empty() {
			continue;
		}
		let inner = item
			.strip_prefix('"')
			.and_then(|s| s.strip_suffix('"'))
			.or_else(|| item.strip_prefix('\'').and_then(|s| s.strip_suffix('\'')))?;
		if !inner
			.chars()
			.all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-' | '+'))
		{
			return None;
		}
		versions.push(inner.to_string());
	}
	// Nothing but whitespace and a terminator may follow the list.
	let rest = text[end + 1..].trim();
	if !rest.is_empty() && rest != ";" {
		return None;
	}
	Some(versions)
}

fn version_key(v: &str) -> Vec<u64> {
	v.split(['.', '-', '+'])
		.map(|p| p.parse::<u64>().unwrap_or(0))
		.collect()
}

/// Check a local copy of a release: manifest, signature, every listed file, and nothing extra.
pub fn verify_dist(dir: &Path) -> Result<()> {
	let release = Release::load(
		"local",
		Source::Dist {
			dir: dir.to_path_buf(),
		},
		None,
	)?;
	match &release.signer {
		Some(s) => ui::say(&format!(
			"signature: good, by subkey {} of {}",
			s.fingerprint, s.primary
		)),
		None => ui::say("signature: none (accepted by PYP_ALLOW_UNSIGNED)"),
	}
	let names: Vec<String> = release.manifest.names().map(str::to_string).collect();
	ui::steps(names.len());
	let mut problems = 0;
	for name in &names {
		ui::step(&format!("Check {name}"));
		let path = dir.join(name);
		if !path.is_file() {
			ui::warn(&format!("{name} is missing"));
			problems += 1;
			continue;
		}
		let size = fs::metadata(&path)?.len();
		let mut bar = ui::Progress::new(name, size);
		match release.check_file(name, &path, |done| bar.update(done)) {
			Ok(_) => {
				bar.finish();
				ui::step_done();
			}
			Err(err) => {
				bar.finish();
				ui::warn(&format!("{name}: {err}"));
				problems += 1;
			}
		}
	}
	for entry in fs::read_dir(dir)? {
		let entry = entry?;
		let name = entry.file_name().to_string_lossy().into_owned();
		if name == "SHA256SUMS" || name == "SHA256SUMS.asc" || name.starts_with('.') || entry.path().is_dir()
		{
			continue;
		}
		if !release.manifest.entries.contains_key(&name) {
			ui::warn(&format!("{name} is not part of the release (not in SHA256SUMS)"));
		}
	}
	if problems > 0 {
		return Err(Failure::new(
			exit::VERIFY,
			format!(
				"{problems} file(s) of the release in {} failed verification.",
				dir.display()
			),
			"The warnings above name them.",
			"Download the release again, or compare it with the published SHA256SUMS.",
		)
		.into());
	}
	ui::ok(&format!("verified: {} files in {}", names.len(), dir.display()));
	Ok(())
}

#[allow(dead_code)]
pub fn small_timeout() -> Duration {
	Duration::from_secs(120)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn the_version_list_is_read_not_run() {
		let text = "window.nextpypVersions = [\n 'latest',\n '0.7.3',\n '0.7.2',\n];\n";
		assert_eq!(
			parse_version_info(text).unwrap(),
			vec!["latest", "0.7.3", "0.7.2"]
		);
		assert_eq!(
			parse_version_info("var versions = [\"0.7.6\", \"latest\"];").unwrap(),
			vec!["0.7.6", "latest"]
		);
		assert!(parse_version_info(
			"var versions = [\"0.7.0\"];\nrequire(\"child_process\").execSync(\"touch x\")"
		)
		.is_none());
		assert!(parse_version_info("[\"0.7.0\", bad]").is_none());
		assert!(parse_version_info("[\"0.7\u{e9}\"]").is_none());
	}

	#[test]
	fn versions_compare_numerically() {
		assert!(version_key("0.10.0") > version_key("0.9.9"));
		assert!(version_key("1.0.0") > version_key("0.10.0"));
	}

	#[test]
	fn the_source_follows_the_environment() {
		std::env::remove_var("PYP_DIST");
		std::env::remove_var("PYP_MIRROR");
		std::env::remove_var("PYP_WWW");
		assert_eq!(
			Source::for_version("0.7.4"),
			Source::Http {
				base: "https://nextpyp.app/files/pyp/0.7.4".into()
			}
		);
	}
}
