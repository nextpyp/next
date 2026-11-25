//! Files that are whole or absent: atomic writes, durable renames, small helpers.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

/// Write `bytes` to `path` so a reader sees the old file or the new one, never half of
/// either: a temporary file beside it, fsync, rename, fsync of the directory.
pub fn write_atomic(path: &Path, bytes: &[u8], mode: u32) -> Result<()> {
	let dir = parent(path);
	let tmp = temp_name(path);
	let result = (|| -> io::Result<()> {
		let mut file = OpenOptions::new()
			.write(true)
			.create(true)
			.truncate(true)
			.open(&tmp)?;
		set_mode(&tmp, mode)?;
		file.write_all(bytes)?;
		file.sync_all()?;
		drop(file);
		fs::rename(&tmp, path)?;
		sync_dir(dir)
	})();
	if result.is_err() {
		let _ = fs::remove_file(&tmp);
	}
	result.with_context(|| format!("could not write {}", path.display()))
}

/// Replace the symlink at `link` with one pointing at `target`, in one rename.
pub fn symlink_atomic(target: &Path, link: &Path) -> Result<()> {
	let tmp = temp_name(link);
	let _ = fs::remove_file(&tmp);
	std::os::unix::fs::symlink(target, &tmp)
		.with_context(|| format!("could not create a link in {}", parent(link).display()))?;
	if let Err(err) = fs::rename(&tmp, link) {
		let _ = fs::remove_file(&tmp);
		return Err(err).with_context(|| format!("could not replace {}", link.display()));
	}
	sync_dir(parent(link)).ok();
	Ok(())
}

/// Rename and make the rename durable.
pub fn rename_durable(from: &Path, to: &Path) -> Result<()> {
	fs::rename(from, to).with_context(|| format!("could not move {} to {}", from.display(), to.display()))?;
	sync_dir(parent(to)).ok();
	Ok(())
}

pub fn sync_dir(dir: &Path) -> io::Result<()> {
	File::open(dir)?.sync_all()
}

pub fn set_mode(path: &Path, mode: u32) -> io::Result<()> {
	use std::os::unix::fs::PermissionsExt;
	fs::set_permissions(path, fs::Permissions::from_mode(mode))
}

pub fn parent(path: &Path) -> &Path {
	path.parent()
		.filter(|p| !p.as_os_str().is_empty())
		.unwrap_or(Path::new("."))
}

/// A name for a temporary file beside `path`, private to this process.
pub fn temp_name(path: &Path) -> PathBuf {
	let name = path
		.file_name()
		.map(|n| n.to_string_lossy().into_owned())
		.unwrap_or_default();
	parent(path).join(format!(".{}.{}.new", name, std::process::id()))
}

/// Size of a file, or 0 when it is not there.
pub fn size_or_zero(path: &Path) -> u64 {
	fs::metadata(path).map(|m| m.len()).unwrap_or(0)
}

pub fn ensure_dir(dir: &Path) -> Result<()> {
	fs::create_dir_all(dir).with_context(|| format!("could not create {}", dir.display()))
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("nextpyp-fsx-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn an_atomic_write_leaves_no_temporary_file() {
		let dir = scratch("write");
		let file = dir.join("status.json");
		write_atomic(&file, b"one", 0o644).unwrap();
		write_atomic(&file, b"two", 0o644).unwrap();
		assert_eq!(fs::read(&file).unwrap(), b"two");
		let names: Vec<_> = fs::read_dir(&dir)
			.unwrap()
			.map(|e| e.unwrap().file_name())
			.collect();
		assert_eq!(names.len(), 1, "{names:?}");
	}

	#[test]
	fn a_symlink_is_replaced_in_place() {
		let dir = scratch("link");
		let link = dir.join("pyp.sif");
		symlink_atomic(Path::new("pyp-1.sif"), &link).unwrap();
		symlink_atomic(Path::new("pyp-2.sif"), &link).unwrap();
		assert_eq!(fs::read_link(&link).unwrap(), Path::new("pyp-2.sif"));
	}
}
