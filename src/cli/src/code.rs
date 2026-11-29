//! pyp's code, shipped beside the compute container. A release carries it as
//! `pyp-code.tar.gz` (made by pyp's `apptainer/bundle.sh`), checked against the signed manifest
//! with the other files of the release. In the containers directory:
//!
//!   pyp-code -> pyp-code-<relid>     the code jobs bind, of the release `current` names
//!   pyp-code-<relid>/                one release's code, read-only, never changed
//!     BUNDLE  src/  bin/  config/  nextpyp.toml
//!   .pyp-code-<relid>.partial/       an unpack in progress
//!
//! The website and pyp's launchers bind `src`, `bin`, `config` and `nextpyp.toml` of the link
//! over the same paths under /opt/pyp, so the container's own /opt/pyp/external stays. A
//! release without a bundle (from before bundles) removes the link, and jobs run the code
//! built into its container.

use std::fs;
use std::path::{Path, PathBuf};
use std::time::Duration;

use anyhow::{bail, Context, Result};

use crate::{container, fsx, layout, proc};

/// The file of a release that holds its code.
pub const BUNDLE: &str = "pyp-code.tar.gz";
/// The link in the containers directory that jobs bind.
pub const LINK: &str = "pyp-code";
/// What a bundle holds, each bound over the same path under /opt/pyp.
pub const PARTS: [&str; 4] = ["src", "bin", "config", "nextpyp.toml"];
/// The folder at the top of a bundle.
const TOP: &str = "pyp-code";

pub fn dir_name(relid: &str) -> String {
	format!("{LINK}-{relid}")
}

/// The release id in a code folder's name. None for any other name.
fn relid_of(name: &str) -> Option<&str> {
	name.strip_prefix(LINK)?
		.strip_prefix('-')
		.filter(|r| !r.is_empty())
}

/// The `key = value` lines of a bundle's BUNDLE file.
fn bundle_value<'a>(text: &'a str, key: &str) -> Option<&'a str> {
	text.lines().find_map(|line| {
		let (k, v) = line.split_once('=')?;
		(k.trim() == key).then(|| v.trim())
	})
}

/// Point the code link at the code of release `relid`, unpacking that release's bundle first
/// when it is not there yet. A release without a bundle removes the link. Code folders of
/// releases that are no longer installed are removed afterwards.
pub fn converge(here: &Path, containers: &Path, relid: &str) -> Result<()> {
	let release = layout::release_dir(here, relid);
	let link = containers.join(LINK);
	if !release.join(BUNDLE).is_file() {
		if fs::symlink_metadata(&link).is_ok() {
			fs::remove_file(&link).with_context(|| format!("could not remove {}", link.display()))?;
		}
		prune(here, containers, relid);
		return Ok(());
	}
	let name = dir_name(relid);
	let dir = containers.join(&name);
	if !dir.join("BUNDLE").is_file() {
		unpack(&release, containers, relid)?;
	}
	if fs::read_link(&link)
		.map(|t| t != Path::new(&name))
		.unwrap_or(true)
	{
		fsx::symlink_atomic(Path::new(&name), &link)?;
	}
	prune(here, containers, relid);
	Ok(())
}

/// Unpack the bundle of a sealed release into `pyp-code-<relid>`, and check it is the code for
/// that release's container.
fn unpack(release: &Path, containers: &Path, relid: &str) -> Result<PathBuf> {
	let bundle = release.join(BUNDLE);
	let partial = containers.join(format!(".{}.partial", dir_name(relid)));
	let dir = containers.join(dir_name(relid));
	remove_tree(&partial)?;
	fsx::ensure_dir(&partial)?;
	let out = proc::run(
		"tar",
		&[
			"-xzf",
			&bundle.to_string_lossy(),
			"-C",
			&partial.to_string_lossy(),
			"--no-same-owner",
			"--no-same-permissions",
		],
		Duration::from_secs(600),
	)?;
	if !out.success() {
		let _ = remove_tree(&partial);
		bail!(
			"could not unpack {}: {}",
			bundle.display(),
			out.stderr_text().trim()
		);
	}
	let result = check_unpacked(&partial, release);
	if let Err(err) = result {
		let _ = remove_tree(&partial);
		return Err(err);
	}
	// Everything inside is made read-only first. The folder itself last, once it has its
	// name: renaming a folder needs write permission on it.
	let top = partial.join(TOP);
	seal_tree(&top)?;
	fsx::set_mode(&top, 0o755)?;
	remove_tree(&dir)?;
	fsx::rename_durable(&top, &dir)?;
	fsx::set_mode(&dir, 0o555)?;
	let _ = fs::remove_dir(&partial);
	Ok(dir)
}

/// A bundle holds one folder, with BUNDLE and every part, made for the release's container.
fn check_unpacked(partial: &Path, release: &Path) -> Result<()> {
	let names: Vec<String> = fs::read_dir(partial)?
		.filter_map(|e| e.ok())
		.map(|e| e.file_name().to_string_lossy().into_owned())
		.collect();
	if names != [TOP] {
		bail!(
			"{} holds {:?}, not one folder {TOP}",
			release.join(BUNDLE).display(),
			names
		);
	}
	let top = partial.join(TOP);
	let text = fs::read_to_string(top.join("BUNDLE"))
		.with_context(|| format!("{} has no BUNDLE file", release.join(BUNDLE).display()))?;
	for part in PARTS {
		if fs::symlink_metadata(top.join(part)).is_err() {
			bail!("{} has no {part}", release.join(BUNDLE).display());
		}
	}
	if let Some(want) = container::hash_in_release(release) {
		let made_for = bundle_value(&text, "image_sha256").unwrap_or("");
		if made_for != want {
			bail!(
				"{} was made for container {made_for:.12}, but this release's container is {want:.12}",
				release.join(BUNDLE).display()
			);
		}
	}
	Ok(())
}

/// Make a tree read-only: nothing may change a release's code once it is unpacked.
fn seal_tree(dir: &Path) -> Result<()> {
	use std::os::unix::fs::PermissionsExt;
	for entry in fs::read_dir(dir)? {
		let entry = entry?;
		let path = entry.path();
		let meta = fs::symlink_metadata(&path)?;
		if meta.file_type().is_symlink() {
			continue;
		}
		if meta.is_dir() {
			seal_tree(&path)?;
		} else {
			let exec = meta.permissions().mode() & 0o111 != 0;
			fsx::set_mode(&path, if exec { 0o555 } else { 0o444 })?;
		}
	}
	fsx::set_mode(dir, 0o555)?;
	Ok(())
}

/// Remove a tree that may be read-only.
fn remove_tree(dir: &Path) -> Result<()> {
	use std::os::unix::fs::PermissionsExt;
	fn open_up(dir: &Path) -> std::io::Result<()> {
		fs::set_permissions(dir, fs::Permissions::from_mode(0o755))?;
		for entry in fs::read_dir(dir)? {
			let entry = entry?;
			if entry.file_type()?.is_dir() {
				open_up(&entry.path())?;
			}
		}
		Ok(())
	}
	match fs::symlink_metadata(dir) {
		Err(_) => return Ok(()),
		Ok(meta) if !meta.is_dir() => {
			return fs::remove_file(dir).with_context(|| format!("could not remove {}", dir.display()))
		}
		Ok(_) => {}
	}
	let _ = open_up(dir);
	fs::remove_dir_all(dir).with_context(|| format!("could not remove {}", dir.display()))
}

/// Remove the code of releases that are no longer installed. Never the one `keep` names, and
/// never on error: a folder left behind costs a few MB.
pub(crate) fn prune(here: &Path, containers: &Path, keep: &str) {
	let installed = layout::list_releases(here);
	let Ok(entries) = fs::read_dir(containers) else {
		return;
	};
	for entry in entries.filter_map(|e| e.ok()) {
		let name = entry.file_name().to_string_lossy().into_owned();
		let Some(relid) = relid_of(&name) else {
			continue;
		};
		if relid != keep && !installed.iter().any(|r| r == relid) {
			let _ = remove_tree(&entry.path());
		}
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn names_carry_the_release() {
		assert_eq!(dir_name("0.7.4-0123456789ab"), "pyp-code-0.7.4-0123456789ab");
		assert_eq!(
			relid_of("pyp-code-0.7.4-0123456789ab"),
			Some("0.7.4-0123456789ab")
		);
		assert_eq!(relid_of("pyp-code"), None);
		assert_eq!(relid_of("pyp-code-"), None);
		assert_eq!(relid_of("pyp-0.7.4-0123456789ab.sif"), None);
	}

	#[test]
	fn the_bundle_file_is_read_by_key() {
		let text = "format = 1\nversion = 0.7.4\nimage_sha256 = abc\n";
		assert_eq!(bundle_value(text, "image_sha256"), Some("abc"));
		assert_eq!(bundle_value(text, "version"), Some("0.7.4"));
		assert_eq!(bundle_value(text, "commit"), None);
	}

	#[test]
	fn a_read_only_tree_is_removed() {
		let dir = std::env::temp_dir().join(format!("nextpyp-code-{}", std::process::id()));
		let _ = remove_tree(&dir);
		fs::create_dir_all(dir.join("src/pyp")).unwrap();
		fs::write(dir.join("src/pyp/x.py"), "x").unwrap();
		seal_tree(&dir).unwrap();
		use std::os::unix::fs::PermissionsExt;
		let mode = |p: &str| fs::metadata(dir.join(p)).unwrap().permissions().mode() & 0o777;
		assert_eq!(mode("src/pyp"), 0o555);
		assert_eq!(mode("src/pyp/x.py"), 0o444);
		remove_tree(&dir).unwrap();
		assert!(!dir.exists());
	}
}
