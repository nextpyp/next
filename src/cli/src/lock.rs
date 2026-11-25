//! One command at a time on one thing: a directory lock whose holder can be identified.
//!
//! The lock is a directory (mkdir is atomic on local and network filesystems alike) holding a
//! `pid` file. Line one is the pid, so the shell installer can still read it; the lines after
//! it identify the holder exactly: host, boot id, process start time. A lock is stale only when
//! its holder is on this host, this boot, and that exact process is gone. It is reclaimed with
//! an atomic rename, so two commands that find it stale at once cannot both win. A holder on
//! another host is never broken: a shared filesystem cannot tell whether it is alive.

use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};

#[derive(Debug)]
pub struct Lock {
	dir: PathBuf,
	held: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Holder {
	pub pid: u32,
	pub host: String,
	pub boot: String,
	pub start: String,
}

impl Holder {
	fn this_process() -> Self {
		let pid = std::process::id();
		Self {
			pid,
			host: hostname(),
			boot: boot_id(),
			start: start_time(pid).unwrap_or_default(),
		}
	}

	fn to_text(&self) -> String {
		format!(
			"{}\nhost={}\nboot={}\nstart={}\n",
			self.pid, self.host, self.boot, self.start
		)
	}

	fn parse(text: &str) -> Option<Self> {
		let mut lines = text.lines();
		let pid = lines.next()?.trim().parse().ok()?;
		let mut holder = Self {
			pid,
			host: String::new(),
			boot: String::new(),
			start: String::new(),
		};
		for line in lines {
			if let Some(v) = line.strip_prefix("host=") {
				holder.host = v.to_string();
			} else if let Some(v) = line.strip_prefix("boot=") {
				holder.boot = v.to_string();
			} else if let Some(v) = line.strip_prefix("start=") {
				holder.start = v.to_string();
			}
		}
		Some(holder)
	}

	/// Whether the holder is certainly gone. Unknown (another host, no boot id) is "alive".
	/// A holder from before this machine's last restart is gone.
	pub fn is_gone(&self) -> bool {
		if self.host.is_empty() || self.boot.is_empty() {
			// Written by the shell installer: only the pid is known. A pid that is not in
			// /proc at all is gone; anything else (alive, or another account's) is not.
			return !Path::new("/proc").join(self.pid.to_string()).exists();
		}
		if self.host != hostname() {
			return false;
		}
		let now = boot_id();
		if now.is_empty() {
			return false;
		}
		if self.boot != now {
			// This machine has been restarted since: nothing from before is running.
			return true;
		}
		match start_time(self.pid) {
			None => true,
			Some(start) => !self.start.is_empty() && start != self.start,
		}
	}
}

impl Lock {
	/// Take the lock at `dir` (created as a directory). Refuses, with the holder named, when
	/// another live process holds it.
	pub fn take(dir: &Path, what: &str) -> Result<Lock> {
		if let Some(parent) = dir.parent() {
			fs::create_dir_all(parent).with_context(|| format!("could not create {}", parent.display()))?;
		}
		let me = Holder::this_process();
		for attempt in 0..2 {
			match fs::create_dir(dir) {
				Ok(()) => {
					fs::write(dir.join("pid"), me.to_text())
						.with_context(|| format!("could not write {}", dir.join("pid").display()))?;
					return Ok(Lock {
						dir: dir.to_path_buf(),
						held: true,
					});
				}
				Err(err) if err.kind() == io::ErrorKind::AlreadyExists => {}
				Err(err) => {
					return Err(err).with_context(|| format!("could not create the lock {}", dir.display()))
				}
			}
			let holder = fs::read_to_string(dir.join("pid"))
				.ok()
				.and_then(|t| Holder::parse(&t));
			match &holder {
				// A lock directory with no pid yet: its maker is between mkdir and write.
				None if attempt == 0 => {
					std::thread::sleep(std::time::Duration::from_millis(200));
					continue;
				}
				Some(h) if h.is_gone() && attempt == 0 => {
					// Reclaim by rename: of two commands that both see it stale, one rename
					// succeeds and the other finds the directory gone and retries mkdir.
					let aside = dir.with_extension(format!("stale.{}", std::process::id()));
					if fs::rename(dir, &aside).is_ok() {
						let _ = fs::remove_dir_all(&aside);
					}
					continue;
				}
				_ => {}
			}
			return Err(busy(holder, dir, what).into());
		}
		Err(busy(None, dir, what).into())
	}

	#[allow(dead_code)]
	pub fn dir(&self) -> &Path {
		&self.dir
	}

	/// Release now. Dropping the lock does the same.
	pub fn release(mut self) {
		self.release_inner();
	}

	fn release_inner(&mut self) {
		if self.held {
			self.held = false;
			let _ = fs::remove_dir_all(&self.dir);
		}
	}
}

impl Drop for Lock {
	fn drop(&mut self) {
		self.release_inner();
	}
}

/// Who holds the lock at `dir`, when somebody does.
pub fn holder(dir: &Path) -> Option<Holder> {
	fs::read_to_string(dir.join("pid"))
		.ok()
		.and_then(|t| Holder::parse(&t))
}

fn busy(holder: Option<Holder>, dir: &Path, what: &str) -> Failure {
	let who = match &holder {
		Some(h) if !h.host.is_empty() => format!("pid {} on {}", h.pid, h.host),
		Some(h) => format!("pid {}", h.pid),
		None => "an unknown process".to_string(),
	};
	Failure::new(
		exit::REFUSED,
		format!("Another {what} is in progress ({who})."),
		format!("It holds {}.", dir.display()),
		format!(
			"Wait for it to finish. If that process is gone and the lock is still there, remove {} and retry.",
			dir.display()
		),
	)
}

pub fn hostname() -> String {
	fs::read_to_string("/proc/sys/kernel/hostname")
		.map(|s| s.trim().to_string())
		.unwrap_or_else(|_| "unknown".to_string())
}

pub fn boot_id() -> String {
	fs::read_to_string("/proc/sys/kernel/random/boot_id")
		.map(|s| s.trim().to_string())
		.unwrap_or_default()
}

/// The process start time in clock ticks, from /proc. None when the process is not there.
pub fn start_time(pid: u32) -> Option<String> {
	let stat = fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
	// The command name (field 2) may hold spaces and parentheses; fields follow the last ')'.
	let rest = &stat[stat.rfind(')')? + 2..];
	rest.split_whitespace().nth(19).map(|s| s.to_string())
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		let dir = std::env::temp_dir().join(format!("nextpyp-lock-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn a_lock_is_taken_once_and_released_on_drop() {
		let dir = scratch("once").join("lock.d");
		let lock = Lock::take(&dir, "install").unwrap();
		let err = Lock::take(&dir, "install").unwrap_err();
		assert!(
			err.to_string().contains("Another install is in progress"),
			"{err}"
		);
		drop(lock);
		assert!(!dir.exists());
		Lock::take(&dir, "install").unwrap();
	}

	#[test]
	fn a_dead_holder_on_this_boot_is_reclaimed() {
		let dir = scratch("dead").join("lock.d");
		fs::create_dir(&dir).unwrap();
		// A pid of a process that cannot exist, with this host and boot.
		let holder = Holder {
			pid: 4_000_000,
			host: hostname(),
			boot: boot_id(),
			start: "1".to_string(),
		};
		fs::write(dir.join("pid"), holder.to_text()).unwrap();
		let lock = Lock::take(&dir, "download").unwrap();
		assert_eq!(super::holder(&dir).unwrap().pid, std::process::id());
		drop(lock);
	}

	#[test]
	fn a_holder_from_before_a_restart_is_gone() {
		// The same machine, another boot: even a pid that is alive now is a different process.
		let holder = Holder {
			pid: std::process::id(),
			host: hostname(),
			boot: "00000000-0000-0000-0000-000000000000".to_string(),
			start: "1".to_string(),
		};
		assert!(holder.is_gone());
	}

	#[test]
	fn a_holder_on_another_host_is_never_broken() {
		let dir = scratch("remote").join("lock.d");
		fs::create_dir(&dir).unwrap();
		let holder = Holder {
			pid: 4_000_000,
			host: "another-host.example".to_string(),
			boot: "0000".to_string(),
			start: "1".to_string(),
		};
		fs::write(dir.join("pid"), holder.to_text()).unwrap();
		let err = Lock::take(&dir, "download").unwrap_err();
		assert!(err.to_string().contains("on another-host.example"), "{err}");
	}

	#[test]
	fn a_shell_lock_with_a_live_pid_is_respected_and_a_gone_one_is_not() {
		let dir = scratch("shell").join("lock.d");
		fs::create_dir(&dir).unwrap();
		fs::write(dir.join("pid"), "1\n").unwrap();
		assert!(Lock::take(&dir, "install").is_err());
		fs::write(dir.join("pid"), "4000000\n").unwrap();
		Lock::take(&dir, "install").unwrap();
	}
}
