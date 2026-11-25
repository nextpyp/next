//! The install layout: sealed release directories and the `current` link.
//!
//!   H/releases/<relid>/   one complete, verified release, never modified
//!   H/current -> releases/<relid>
//!   H/nextpyp, H/uninstall        launchers: export NP_HERE, exec current/<name>
//!   H/nextPYP.sif, H/host-processor, H/user-processor, H/nextpyp-config, H/install-rprox,
//!   H/lib                        links into current/
//!   H/workflows, H/templates, H/cli   real, editable directories, synced against the
//!                                 pristine copies in the old and new release
//!   H/.np/                        installer state: txn/, lock
//!
//! `relid` is `<version>-<first 12 hex of sha256(SHA256SUMS)>`: a republished channel is a
//! different release. A tree from before this layout is converted once: its files become
//! `releases/legacy-<sha12>` and the top-level names become links to it, so nothing a running
//! site has open changes.

use std::collections::BTreeSet;
use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::fsx;
use crate::ui;
use crate::verify;

/// In a release imported from a flat tree: the shipped hashes of its editable files.
pub const PRISTINE_SUMS: &str = ".pristine-sums";
pub const RELEASES: &str = "releases";
pub const CURRENT: &str = "current";
pub const STATE: &str = ".np";

/// The program files of a release that the install exposes at its top level.
pub const LINKED_FILES: &[&str] = &[
	"nextPYP.sif",
	"host-processor",
	"user-processor",
	"nextpyp-config",
	"install-rprox",
];
/// Scripts that get a launcher at the top level (so `realpath $0` stays in H).
pub const LAUNCHED: &[&str] = &["nextpyp", "uninstall"];
/// Directories a person edits; synced, never replaced wholesale.
pub const EDITABLE: &[&str] = &["workflows", "templates", "cli"];

pub fn relid(version: &str, manifest_bytes: &[u8]) -> String {
	format!("{version}-{}", &verify::sha256_bytes(manifest_bytes)[..12])
}

pub fn releases_dir(here: &Path) -> PathBuf {
	here.join(RELEASES)
}

pub fn release_dir(here: &Path, relid: &str) -> PathBuf {
	here.join(RELEASES).join(relid)
}

pub fn state_dir(here: &Path) -> PathBuf {
	here.join(STATE)
}

/// The relid `current` points at, when the tree has the layout.
pub fn current(here: &Path) -> Option<String> {
	let target = fs::read_link(here.join(CURRENT)).ok()?;
	let target = target.to_string_lossy();
	target
		.strip_prefix(&format!("{RELEASES}/"))
		.map(|s| s.trim_end_matches('/').to_string())
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
	/// No program files at all.
	Fresh,
	/// Program files beside each other, as every release before this layout installed them.
	Flat,
	/// releases/ and current.
	Releases,
}

pub fn detect(here: &Path) -> Kind {
	if current(here).is_some() {
		return Kind::Releases;
	}
	if here.join("nextPYP.sif").exists()
		|| here.join("nextpyp").exists()
		|| here.join("installed.toml").exists()
	{
		return Kind::Flat;
	}
	Kind::Fresh
}

/// Point `current` at a release, in one rename.
pub fn set_current(here: &Path, relid: &str) -> Result<()> {
	let dir = release_dir(here, relid);
	if !dir.is_dir() {
		return Err(Failure::new(
			exit::ACTIVATE,
			format!("Release {relid} is not in {}.", releases_dir(here).display()),
			"current can only point at a release that is there.",
			"Fetch the release again: nextpyp upgrade <version>",
		)
		.into());
	}
	fsx::symlink_atomic(&PathBuf::from(format!("{RELEASES}/{relid}")), &here.join(CURRENT))
}

/// The two-line launcher: the shell script of the current release, told where the install is.
pub fn launcher_text(here: &Path, name: &str) -> String {
	format!(
		"#!/bin/sh\n# nextPYP launcher. The program is in the current release; the install is here.\n# installdir is what the script of releases before this layout reads.\nNP_HERE='{0}'\ninstalldir=$NP_HERE\nexport NP_HERE installdir\nexec \"$NP_HERE/{CURRENT}/{name}\" \"$@\"\n",
		here.display().to_string().replace('\'', "'\\''")
	)
}

pub fn write_launcher(path: &Path, here: &Path, name: &str) -> Result<()> {
	fsx::write_atomic(path, launcher_text(here, name).as_bytes(), 0o755)
}

/// Make every top-level program name resolve into `current`: links for the files and the
/// library, launchers for the scripts. Idempotent; each replacement is one rename.
pub fn converge_links(here: &Path) -> Result<()> {
	for name in LINKED_FILES {
		let link = here.join(name);
		let target = PathBuf::from(format!("{CURRENT}/{name}"));
		if !here.join(CURRENT).join(name).exists() {
			// A release without this file (older ones have no install-rprox, say): leave what
			// is there, which the old layout may still need.
			continue;
		}
		if fs::read_link(&link).ok().as_deref() != Some(target.as_path()) {
			replace_with_link(&link, &target)?;
		}
	}
	let lib = here.join("lib");
	let lib_target = PathBuf::from(format!("{CURRENT}/lib"));
	if fs::read_link(&lib).ok().as_deref() != Some(lib_target.as_path()) {
		if lib.is_dir() && !lib.symlink_metadata()?.file_type().is_symlink() {
			// The old library directory: moved aside, not deleted, then linked.
			let aside = here.join(format!(".lib.before-releases.{}", std::process::id()));
			fs::rename(&lib, &aside).with_context(|| format!("could not move {} aside", lib.display()))?;
			fsx::symlink_atomic(&lib_target, &lib)?;
			let _ = fs::remove_dir_all(&aside);
		} else {
			fsx::symlink_atomic(&lib_target, &lib)?;
		}
	}
	for name in LAUNCHED {
		let path = here.join(name);
		if !here.join(CURRENT).join(name).exists() {
			continue;
		}
		let wanted = launcher_text(here, name);
		if fs::read_to_string(&path).ok().as_deref() != Some(wanted.as_str()) {
			write_launcher(&path, here, name)?;
		}
	}
	Ok(())
}

fn replace_with_link(path: &Path, target: &Path) -> Result<()> {
	// A regular file that is replaced by a link to the same bytes: a process that has the old
	// file open keeps it. Nothing is deleted here; the release directory holds the content.
	fsx::symlink_atomic(target, path)
}

/// Import a flat tree into `releases/legacy-<sha12>`: hard links to the files that are
/// there, copies of the editable directories as the pristine set, and a manifest of them.
/// Returns the relid. Re-runnable: an existing legacy release with the same content is reused.
///
/// A flat tree has no pristine copies of its editable files: what is in `workflows/` may
/// have been edited. `recorded` holds the hashes installed.toml wrote for the files as they
/// were shipped; they go into `.pristine-sums` in the release, and the sync trusts only those.
pub fn convert_flat(here: &Path, version: &str, recorded: &[(String, String)]) -> Result<String> {
	let incoming = releases_dir(here)
		.join(".incoming")
		.join(format!("legacy-{}", std::process::id()));
	let _ = fs::remove_dir_all(&incoming);
	fsx::ensure_dir(&incoming)?;
	let mut names: Vec<String> = Vec::new();
	let mut files: Vec<&str> = LINKED_FILES.to_vec();
	files.extend_from_slice(LAUNCHED);
	files.extend_from_slice(&["lib/nextpyp-ops.sh", "lib/nextpyp-phase2.sh", "lib/nextpyp-core"]);
	for name in files {
		let src = here.join(name);
		let meta = match fs::symlink_metadata(&src) {
			Ok(m) if m.is_file() => m,
			_ => continue,
		};
		let dest = incoming.join(name);
		fsx::ensure_dir(fsx::parent(&dest))?;
		if fs::hard_link(&src, &dest).is_err() {
			fs::copy(&src, &dest).with_context(|| format!("could not copy {}", src.display()))?;
		}
		let _ = fs::set_permissions(
			&dest,
			fs::Permissions::from_mode(meta.permissions().mode() & 0o555 | 0o444),
		);
		names.push(name.to_string());
	}
	if names.is_empty() {
		return Err(Failure::new(
			exit::PREFLIGHT,
			format!("{} holds no nextPYP program files to convert.", here.display()),
			"A release directory needs at least the website container and the nextpyp script.",
			"Run ./install in this directory instead.",
		)
		.into());
	}
	for dir in EDITABLE {
		let src = here.join(dir);
		if !src.is_dir() {
			continue;
		}
		for rel in list_files(&src)? {
			let dest = incoming.join(dir).join(&rel);
			fsx::ensure_dir(fsx::parent(&dest))?;
			fs::copy(src.join(&rel), &dest)
				.with_context(|| format!("could not copy {}", src.join(&rel).display()))?;
			names.push(format!("{dir}/{rel}"));
		}
	}
	names.sort();
	let mut manifest = String::new();
	for name in &names {
		let hash = verify::sha256_file(&incoming.join(name), |_| {})?;
		manifest.push_str(&format!("{hash}  {name}\n"));
	}
	fsx::write_atomic(&incoming.join("SHA256SUMS"), manifest.as_bytes(), 0o444)?;
	let pristine: String = recorded
		.iter()
		.map(|(path, hash)| format!("{hash}  {path}\n"))
		.collect();
	fsx::write_atomic(&incoming.join(PRISTINE_SUMS), pristine.as_bytes(), 0o444)?;
	let version = if version.is_empty() { "legacy" } else { version };
	let id = relid(version, manifest.as_bytes());
	let final_dir = release_dir(here, &id);
	if final_dir.exists() {
		let _ = fs::remove_dir_all(&incoming);
	} else {
		fsx::rename_durable(&incoming, &final_dir)?;
	}
	let _ = fs::remove_dir(releases_dir(here).join(".incoming"));
	ui::say(&format!("Imported the installed files as release {id}."));
	Ok(id)
}

/// Relative paths of every regular file under `dir`, skipping `.new` files.
pub fn list_files(dir: &Path) -> Result<Vec<String>> {
	let mut out = Vec::new();
	let mut stack = vec![PathBuf::new()];
	while let Some(rel) = stack.pop() {
		let full = if rel.as_os_str().is_empty() {
			dir.to_path_buf()
		} else {
			dir.join(&rel)
		};
		for entry in fs::read_dir(&full).with_context(|| format!("could not list {}", full.display()))? {
			let entry = entry?;
			let name = entry.file_name().to_string_lossy().into_owned();
			let child = if rel.as_os_str().is_empty() {
				PathBuf::from(&name)
			} else {
				rel.join(&name)
			};
			let ft = entry.file_type()?;
			if ft.is_dir() {
				stack.push(child);
			} else if ft.is_file() && !name.ends_with(".new") {
				out.push(child.to_string_lossy().into_owned());
			}
		}
	}
	out.sort();
	Ok(out)
}

/// What the three-way sync did to one file.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Synced {
	Replaced(String),
	Added(String),
	KeptEdited(String),
	Unchanged(String),
}

/// Bring `H/<dir>` in line with the new release: a file the person never edited (equal to the
/// old release's pristine copy) is replaced by the new one; an edited file is kept and the new
/// one is written beside it as `<name>.new`; a file new in the release is added; a file the
/// person added is left alone. `old` is the previous release directory, when there is one.
pub fn sync_editable(here: &Path, dir: &str, old: Option<&Path>, new: &Path) -> Result<Vec<Synced>> {
	let live = here.join(dir);
	let new_dir = new.join(dir);
	if !new_dir.is_dir() {
		return Ok(Vec::new());
	}
	fsx::ensure_dir(&live)?;
	let pristine: Option<std::collections::BTreeMap<String, String>> = old.and_then(|o| {
		let text = fs::read_to_string(o.join(PRISTINE_SUMS)).ok()?;
		Some(
			text.lines()
				.filter_map(|l| {
					l.split_once("  ")
						.map(|(hash, path)| (path.to_string(), hash.to_string()))
				})
				.collect(),
		)
	});
	let mut out = Vec::new();
	for rel in list_files(&new_dir)? {
		let new_file = new_dir.join(&rel);
		let live_file = live.join(&rel);
		let label = format!("{dir}/{rel}");
		if !live_file.exists() {
			fsx::ensure_dir(fsx::parent(&live_file))?;
			fs::copy(&new_file, &live_file)?;
			out.push(Synced::Added(label));
			continue;
		}
		let new_hash = verify::sha256_file(&new_file, |_| {})?;
		let live_hash = verify::sha256_file(&live_file, |_| {})?;
		if live_hash == new_hash {
			out.push(Synced::Unchanged(label));
			continue;
		}
		let old_hash = match (old, &pristine) {
			// An imported flat tree: its copies are as found, possibly edited. Only a hash
			// recorded when the file was shipped says what "unedited" is.
			(Some(_), Some(known)) => known.get(&label).cloned(),
			(Some(o), None) if o.join(dir).join(&rel).is_file() => {
				Some(verify::sha256_file(&o.join(dir).join(&rel), |_| {})?)
			}
			_ => None,
		};
		if old_hash.as_deref() == Some(live_hash.as_str()) {
			// Never edited: take the new one, through a temporary name.
			let tmp = fsx::temp_name(&live_file);
			fs::copy(&new_file, &tmp)?;
			fsx::rename_durable(&tmp, &live_file)?;
			out.push(Synced::Replaced(label));
		} else {
			let beside = PathBuf::from(format!("{}.new", live_file.display()));
			let tmp = fsx::temp_name(&beside);
			fs::copy(&new_file, &tmp)?;
			fsx::rename_durable(&tmp, &beside)?;
			out.push(Synced::KeptEdited(label));
		}
	}
	Ok(out)
}

/// Every release directory present, newest first by modification time.
pub fn list_releases(here: &Path) -> Vec<String> {
	let mut found: Vec<(std::time::SystemTime, String)> = Vec::new();
	if let Ok(entries) = fs::read_dir(releases_dir(here)) {
		for entry in entries.flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			if name.starts_with('.') || !entry.path().is_dir() {
				continue;
			}
			let when = entry
				.metadata()
				.and_then(|m| m.modified())
				.unwrap_or(std::time::UNIX_EPOCH);
			found.push((when, name));
		}
	}
	found.sort_by_key(|entry| std::cmp::Reverse(entry.0));
	found.into_iter().map(|(_, n)| n).collect()
}

/// The version a relid names: everything before the last `-<12 hex>`.
pub fn version_of(relid: &str) -> &str {
	match relid.rsplit_once('-') {
		Some((v, suffix)) if suffix.len() == 12 && suffix.chars().all(|c| c.is_ascii_hexdigit()) => v,
		_ => relid,
	}
}

#[allow(dead_code)]
pub fn release_names(here: &Path) -> BTreeSet<String> {
	list_releases(here).into_iter().collect()
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("nextpyp-layout-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn relid_names_the_version_and_the_manifest() {
		let id = relid("0.7.4", b"abc");
		assert_eq!(id, "0.7.4-ba7816bf8f01");
		assert_eq!(version_of(&id), "0.7.4");
		assert_eq!(version_of("test-ba7816bf8f01"), "test");
		assert_eq!(version_of("legacy"), "legacy");
	}

	#[test]
	fn a_flat_tree_is_imported_and_linked() {
		let here = scratch("convert");
		fs::create_dir_all(here.join("lib")).unwrap();
		fs::create_dir_all(here.join("workflows")).unwrap();
		fs::write(here.join("nextPYP.sif"), "website").unwrap();
		fs::write(here.join("nextpyp"), "#!/bin/bash\necho old script\n").unwrap();
		fs::write(here.join("lib/nextpyp-ops.sh"), "ops").unwrap();
		fs::write(here.join("workflows/a.toml"), "a").unwrap();
		assert_eq!(detect(&here), Kind::Flat);
		let id = convert_flat(&here, "0.7.3", &[]).unwrap();
		assert!(id.starts_with("0.7.3-"));
		set_current(&here, &id).unwrap();
		converge_links(&here).unwrap();
		assert_eq!(detect(&here), Kind::Releases);
		assert_eq!(current(&here).unwrap(), id);
		assert_eq!(fs::read_to_string(here.join("nextPYP.sif")).unwrap(), "website");
		assert_eq!(
			fs::read_link(here.join("nextPYP.sif")).unwrap(),
			PathBuf::from("current/nextPYP.sif")
		);
		assert_eq!(
			fs::read_link(here.join("lib")).unwrap(),
			PathBuf::from("current/lib")
		);
		assert!(fs::read_to_string(here.join("nextpyp"))
			.unwrap()
			.contains("exec \"$NP_HERE/current/nextpyp\""));
		assert_eq!(
			fs::read_to_string(here.join("releases").join(&id).join("workflows/a.toml")).unwrap(),
			"a"
		);
		// A converted tree is never converted again: detect() says Releases from now on.
	}

	#[test]
	fn a_file_of_an_imported_tree_is_unedited_only_when_its_shipped_hash_says_so() {
		let here = scratch("pristine");
		fs::create_dir_all(here.join("workflows")).unwrap();
		fs::write(here.join("nextpyp"), "script").unwrap();
		fs::write(here.join("workflows/shipped.toml"), "v1").unwrap();
		fs::write(here.join("workflows/edited.toml"), "v1 with my change").unwrap();
		fs::write(here.join("workflows/unknown.toml"), "v1").unwrap();
		let recorded = vec![
			("workflows/shipped.toml".to_string(), verify::sha256_bytes(b"v1")),
			("workflows/edited.toml".to_string(), verify::sha256_bytes(b"v1")),
		];
		let legacy = convert_flat(&here, "1.0", &recorded).unwrap();
		let new = here.join("releases/new");
		fs::create_dir_all(new.join("workflows")).unwrap();
		for name in ["shipped.toml", "edited.toml", "unknown.toml"] {
			fs::write(new.join("workflows").join(name), "v2").unwrap();
		}
		let done = sync_editable(&here, "workflows", Some(&release_dir(&here, &legacy)), &new).unwrap();
		assert!(
			done.contains(&Synced::Replaced("workflows/shipped.toml".into())),
			"{done:?}"
		);
		assert!(
			done.contains(&Synced::KeptEdited("workflows/edited.toml".into())),
			"{done:?}"
		);
		// Nothing says how this one was shipped: it is kept, never overwritten.
		assert!(
			done.contains(&Synced::KeptEdited("workflows/unknown.toml".into())),
			"{done:?}"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/unknown.toml")).unwrap(),
			"v1"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/unknown.toml.new")).unwrap(),
			"v2"
		);
	}

	#[test]
	fn editable_files_follow_the_three_way_rule() {
		let here = scratch("sync");
		let old = here.join("releases/old");
		let new = here.join("releases/new");
		for (base, files) in [
			(
				&old,
				vec![
					("unchanged.toml", "v1"),
					("edited.toml", "v1"),
					("gone.toml", "v1"),
				],
			),
			(
				&new,
				vec![
					("unchanged.toml", "v2"),
					("edited.toml", "v2"),
					("fresh.toml", "v2"),
				],
			),
		] {
			fs::create_dir_all(base.join("workflows")).unwrap();
			for (name, text) in files {
				fs::write(base.join("workflows").join(name), text).unwrap();
			}
		}
		fs::create_dir_all(here.join("workflows")).unwrap();
		fs::write(here.join("workflows/unchanged.toml"), "v1").unwrap();
		fs::write(here.join("workflows/edited.toml"), "mine").unwrap();
		fs::write(here.join("workflows/gone.toml"), "v1").unwrap();
		fs::write(here.join("workflows/own.toml"), "own").unwrap();
		let done = sync_editable(&here, "workflows", Some(&old), &new).unwrap();
		assert!(done.contains(&Synced::Replaced("workflows/unchanged.toml".into())));
		assert!(done.contains(&Synced::KeptEdited("workflows/edited.toml".into())));
		assert!(done.contains(&Synced::Added("workflows/fresh.toml".into())));
		assert_eq!(
			fs::read_to_string(here.join("workflows/unchanged.toml")).unwrap(),
			"v2"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/edited.toml")).unwrap(),
			"mine"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/edited.toml.new")).unwrap(),
			"v2"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/gone.toml")).unwrap(),
			"v1"
		);
		assert_eq!(
			fs::read_to_string(here.join("workflows/own.toml")).unwrap(),
			"own"
		);
	}
}
