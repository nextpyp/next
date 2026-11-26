//! The rule every test hook goes through.
//!
//! The harness steers this program with a few files named by environment
//! variables (a system-path prefix, a fault plan, shorter waits). Production
//! never sets them. A hook is honoured only when the thing it names belongs to
//! the calling account (or to root) and nobody else can write it, so a stray or
//! hostile environment cannot redirect a run, least of all a root one. Root's
//! files count because nobody but root can make them, and because a command root
//! splits (actor.rs) reads its hooks both as root and as the install owner. A hook
//! that is set but fails that rule stops the program: it is never silently ignored.

use std::env;
use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};

use anyhow::Result;

use crate::failure::{exit, Failure};

/// The uid the kernel knows this process by.
pub fn real_euid() -> u32 {
	// SAFETY: geteuid has no preconditions and cannot fail.
	unsafe { libc::geteuid() }
}

/// On the test machine, who this process acts as (the harness's NPT_PERSONA). Honoured only
/// under a trusted test sysroot, and never for a process that really is root.
pub fn persona() -> Option<String> {
	static TRUSTED: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
	if real_euid() == 0 {
		return None;
	}
	let trusted = *TRUSTED.get_or_init(|| {
		crate::paths::SysPaths::load()
			.map(|p| p.sysroot().is_some())
			.unwrap_or(false)
	});
	if !trusted {
		return None;
	}
	env::var("NPT_PERSONA").ok().filter(|p| !p.is_empty())
}

/// The calling account's effective uid. On the test machine a process acting as root answers
/// 0 here: the code under test takes its root paths, and the fake system tools take the calls.
pub fn euid() -> u32 {
	let real = real_euid();
	if real != 0 && persona().as_deref() == Some("root") {
		return 0;
	}
	real
}

/// The path a hook variable names, or `None` when it is unset or empty.
pub fn named(var: &str) -> Option<PathBuf> {
	match env::var_os(var) {
		Some(value) if !value.is_empty() => Some(PathBuf::from(value)),
		_ => None,
	}
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Kind {
	File,
	Dir,
}

/// Check that `path` is of the expected kind, owned by the caller, and not
/// writable by group or others. `var` is only used in the message.
pub fn require_owned(var: &str, path: &Path, kind: Kind) -> Result<()> {
	let refuse = |why: String| {
		Failure::new(
			exit::REFUSED,
			format!("{var} names a path this program will not trust."),
			why,
			format!("Unset {var}. It is a test hook and is not used in a real install."),
		)
	};
	// symlink_metadata: a link is judged as a link, never followed.
	let meta = fs::symlink_metadata(path).map_err(|err| refuse(format!("{}: {err}", path.display())))?;
	let kind_ok = match kind {
		Kind::File => meta.file_type().is_file(),
		Kind::Dir => meta.file_type().is_dir(),
	};
	if !kind_ok {
		let wanted = if kind == Kind::File {
			"a regular file"
		} else {
			"a directory"
		};
		return Err(refuse(format!("{} is not {wanted}.", path.display())).into());
	}
	if meta.uid() != real_euid() && meta.uid() != 0 {
		return Err(refuse(format!(
			"{} belongs to uid {}, and this program is running as uid {}.",
			path.display(),
			meta.uid(),
			real_euid()
		))
		.into());
	}
	if meta.mode() & 0o022 != 0 {
		return Err(refuse(format!(
			"{} can be written by other accounts (mode {:o}).",
			path.display(),
			meta.mode() & 0o7777
		))
		.into());
	}
	Ok(())
}

/// A hook file: `None` when the variable is unset, the path when it passes the
/// rule, an error when it is set and does not.
pub fn trusted_file(var: &str) -> Result<Option<PathBuf>> {
	match named(var) {
		None => Ok(None),
		Some(path) => {
			require_owned(var, &path, Kind::File)?;
			Ok(Some(path))
		}
	}
}

#[cfg(test)]
mod tests {
	use super::*;
	use std::os::unix::fs::PermissionsExt;

	fn scratch(name: &str) -> PathBuf {
		let dir = env::temp_dir().join(format!("np-hooks-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn an_owned_private_file_is_trusted() {
		let dir = scratch("ok");
		let file = dir.join("plan");
		fs::write(&file, "x").unwrap();
		fs::set_permissions(&file, fs::Permissions::from_mode(0o600)).unwrap();
		assert!(require_owned("NP_TEST", &file, Kind::File).is_ok());
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_file_others_can_write_is_refused() {
		let dir = scratch("loose");
		let file = dir.join("plan");
		fs::write(&file, "x").unwrap();
		fs::set_permissions(&file, fs::Permissions::from_mode(0o666)).unwrap();
		let err = require_owned("NP_TEST", &file, Kind::File).unwrap_err();
		let failure = err.downcast_ref::<Failure>().unwrap();
		assert_eq!(failure.code, exit::REFUSED);
		assert!(
			failure.why.contains("written by other accounts"),
			"{}",
			failure.why
		);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_missing_path_and_the_wrong_kind_are_refused() {
		let dir = scratch("kind");
		assert!(require_owned("NP_TEST", &dir.join("absent"), Kind::File).is_err());
		assert!(require_owned("NP_TEST", &dir, Kind::File).is_err());
		let file = dir.join("f");
		fs::write(&file, "x").unwrap();
		assert!(require_owned("NP_TEST", &file, Kind::Dir).is_err());
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_symlink_is_not_followed() {
		let dir = scratch("link");
		let target = dir.join("real");
		fs::write(&target, "x").unwrap();
		fs::set_permissions(&target, fs::Permissions::from_mode(0o600)).unwrap();
		let link = dir.join("link");
		std::os::unix::fs::symlink(&target, &link).unwrap();
		assert!(require_owned("NP_TEST", &link, Kind::File).is_err());
		fs::remove_dir_all(dir).unwrap();
	}
}
