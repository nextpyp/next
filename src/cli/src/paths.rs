//! The one table of paths outside the install directory.
//!
//! No other module spells out `/usr/bin`, `/etc` or `/opt`. Tests point the
//! whole table at a scratch directory with `NP_SYSROOT`, so the real entry
//! points can be exercised without touching the machine.

use std::path::{Path, PathBuf};

use anyhow::Result;

use crate::failure::{exit, Failure};
use crate::hooks::{self, Kind};

/// Names the harness directory that may stand in for `/`.
pub const SYSROOT_VAR: &str = "NP_SYSROOT";
/// A sysroot is honoured only when it holds this file, owned by the caller.
pub const SYSROOT_MARKER: &str = ".np-sysroot";

/// Every system path this program reads or writes, by role.
const TABLE: &[(&str, &str)] = &[
	("launcher", "/usr/bin/nextpyp"),
	("launcher-fallback", "/usr/local/bin/nextpyp"),
	("install-link", "/opt/nextpyp"),
	("unit-dir", "/etc/systemd/system"),
	("legacy-unit-dir", "/lib/systemd/system"),
	("legacy-unit-dir-usr", "/usr/lib/systemd/system"),
	("env-dir", "/etc/nextpyp"),
	("sudoers", "/etc/sudoers.d/nextpyp"),
	("user-switch-helper", "/usr/libexec/nextpyp/user-processor"),
	("logrotate", "/etc/logrotate.d/nextpyp"),
	("run-dir", "/run/nextpyp"),
	("os-release", "/etc/os-release"),
	("proc", "/proc"),
];

/// The system paths, under `/` or under a test sysroot.
#[derive(Debug, Clone)]
pub struct SysPaths {
	root: Option<PathBuf>,
}

impl SysPaths {
	/// The real system, or the sysroot named by `NP_SYSROOT` when it passes
	/// the hook rule. A sysroot that is set and not trusted is an error.
	pub fn load() -> Result<Self> {
		match hooks::named(SYSROOT_VAR) {
			None => Ok(Self { root: None }),
			Some(root) => Self::with_sysroot(root),
		}
	}

	fn with_sysroot(root: PathBuf) -> Result<Self> {
		if !root.is_absolute() {
			return Err(Failure::new(
				exit::REFUSED,
				format!("{SYSROOT_VAR} must be an absolute path."),
				format!("Got: {}", root.display()),
				format!("Unset {SYSROOT_VAR}. It is a test hook and is not used in a real install."),
			)
			.into());
		}
		hooks::require_owned(SYSROOT_VAR, &root, Kind::Dir)?;
		hooks::require_owned(SYSROOT_VAR, &root.join(SYSROOT_MARKER), Kind::File)?;
		Ok(Self { root: Some(root) })
	}

	/// The sysroot in use, if any.
	pub fn sysroot(&self) -> Option<&Path> {
		self.root.as_deref()
	}

	/// Place an absolute system path under the sysroot.
	fn place(&self, absolute: &str) -> PathBuf {
		debug_assert!(absolute.starts_with('/'));
		match &self.root {
			None => PathBuf::from(absolute),
			Some(root) => root.join(absolute.trim_start_matches('/')),
		}
	}

	/// The path for a role in the table. Panics on a role that is not in the
	/// table: that is a programming error, caught by the test below.
	// First called outside tests by the install phases; until then only
	// `table` is used, by `__introspect`.
	#[allow(dead_code)]
	pub fn get(&self, role: &str) -> PathBuf {
		let absolute = TABLE
			.iter()
			.find(|(name, _)| *name == role)
			.map(|(_, path)| *path)
			.unwrap_or_else(|| panic!("no system path is defined for role {role:?}"));
		self.place(absolute)
	}

	/// Every role with its resolved path, in table order.
	pub fn table(&self) -> Vec<(&'static str, PathBuf)> {
		TABLE
			.iter()
			.map(|(name, path)| (*name, self.place(path)))
			.collect()
	}
}

#[cfg(test)]
mod tests {
	use super::*;
	use std::fs;
	use std::os::unix::fs::PermissionsExt;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("np-paths-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		fs::set_permissions(&dir, fs::Permissions::from_mode(0o755)).unwrap();
		dir
	}

	#[test]
	fn the_real_system_uses_the_paths_as_written() {
		let paths = SysPaths { root: None };
		assert_eq!(paths.get("launcher"), PathBuf::from("/usr/bin/nextpyp"));
		assert_eq!(paths.get("install-link"), PathBuf::from("/opt/nextpyp"));
		assert!(paths.sysroot().is_none());
	}

	#[test]
	fn a_marked_sysroot_relocates_every_path() {
		let root = scratch("marked");
		fs::write(root.join(SYSROOT_MARKER), "").unwrap();
		fs::set_permissions(root.join(SYSROOT_MARKER), fs::Permissions::from_mode(0o644)).unwrap();
		let paths = SysPaths::with_sysroot(root.clone()).unwrap();
		assert_eq!(paths.get("launcher"), root.join("usr/bin/nextpyp"));
		for (role, path) in paths.table() {
			assert!(
				path.starts_with(&root),
				"{role} escaped the sysroot: {}",
				path.display()
			);
		}
		fs::remove_dir_all(root).unwrap();
	}

	#[test]
	fn a_sysroot_without_the_marker_is_refused() {
		let root = scratch("unmarked");
		let err = SysPaths::with_sysroot(root.clone()).unwrap_err();
		assert_eq!(err.downcast_ref::<Failure>().unwrap().code, exit::REFUSED);
		fs::remove_dir_all(root).unwrap();
	}

	#[test]
	fn a_relative_sysroot_is_refused() {
		assert!(SysPaths::with_sysroot(PathBuf::from("relative/dir")).is_err());
	}

	#[test]
	fn roles_are_unique_and_absolute() {
		for (i, (role, path)) in TABLE.iter().enumerate() {
			assert!(path.starts_with('/'), "{role} is not absolute");
			assert!(
				!TABLE[..i].iter().any(|(other, _)| other == role),
				"role {role} appears twice"
			);
		}
	}
}
