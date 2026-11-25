//! The installer's settings: `PYP_*` values from the environment, and answers saved by an
//! earlier run.
//!
//! Saved answers are data. They are read line by line as `KEY=value`, never executed, and
//! they only fill in what this run did not set: a setting given on the command line or in the
//! environment always wins.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::Path;

use anyhow::Result;

use crate::fsx;

/// Every setting the installer reads.
pub const KEYS: &[&str] = &[
	"PYP_INSTALL_DIR",
	"PYP_PROFILE",
	"PYP_CREATE",
	"PYP_USER",
	"PYP_GROUP",
	"PYP_ADMIN",
	"PYP_ADMIN_GROUP",
	"PYP_ALLOW_ROOT_OWNER",
	"PYP_ALLOW_LOGIN_SERVICE",
	"PYP_STORAGE",
	"PYP_STORAGE_OK",
	"PYP_HERE_OK",
	"PYP_LOCAL",
	"PYP_SHARED_DATA",
	"PYP_SHARED_EXEC",
	"PYP_SCRATCH",
	"PYP_BINDS",
	"PYP_REMOTE",
	"PYP_REMOTE_UNAUTHENTICATED_OK",
	"PYP_HOST",
	"PYP_AUTH",
	"PYP_WEBHOST",
	"PYP_DOMAIN",
	"PYP_TRUSTED_PROXIES",
	"PYP_SLURM_LOCAL",
	"PYP_SLURM_HOST",
	"PYP_SLURM_PATH",
	"PYP_FETCH",
	"PYP_USER_SERVICE",
	"PYP_INSTALL_DEPS",
	"PYP_NEW_INSTALL",
	"PYP_CONTAINER_SOURCE",
	"PYP_USER_SWITCH",
	"PYP_USERS_GROUP",
	"PYP_JOB_PATH",
	"PYP_PRUNE_TIMER",
	"PYP_NV",
	"PYP_ROCM",
	"PYP_BACKUP_DB",
	"PYP_BACKUP_DB_MAX_GB",
	"PYP_KEEP_PREVIOUS",
	"PYP_WWW",
	"PYP_MIRROR",
	"PYP_DOWNLOAD_LIMIT",
	"PYP_SSH_KEY",
];

/// The answers the wizard saves for the next run.
pub const SAVED: &[&str] = &[
	"PYP_INSTALL_DIR",
	"PYP_PROFILE",
	"PYP_CREATE",
	"PYP_USER",
	"PYP_GROUP",
	"PYP_STORAGE",
	"PYP_STORAGE_OK",
	"PYP_HERE_OK",
	"PYP_LOCAL",
	"PYP_SHARED_DATA",
	"PYP_SHARED_EXEC",
	"PYP_SCRATCH",
	"PYP_BINDS",
	"PYP_REMOTE",
	"PYP_AUTH",
	"PYP_WEBHOST",
	"PYP_DOMAIN",
	"PYP_SLURM_LOCAL",
	"PYP_SLURM_HOST",
	"PYP_SLURM_PATH",
	"PYP_FETCH",
	"PYP_USER_SERVICE",
	"PYP_INSTALL_DEPS",
	"PYP_CONTAINER_SOURCE",
];

/// Settings that are recorded in install.env so a later upgrade or start reuses them.
pub const RECORDED: &[&str] = &[
	"PYP_STORAGE",
	"PYP_SCRATCH",
	"PYP_ADMIN",
	"PYP_ADMIN_GROUP",
	"PYP_BACKUP_DB",
	"PYP_BACKUP_DB_MAX_GB",
	"PYP_KEEP_PREVIOUS",
	"PYP_NV",
	"PYP_ROCM",
	"PYP_WWW",
	"PYP_PRUNE_TIMER",
	"PYP_BINDS",
	"PYP_REMOTE",
	"PYP_WEBHOST",
	"PYP_AUTH",
	"PYP_SLURM_HOST",
	"PYP_SLURM_PATH",
	"PYP_SLURM_LOCAL",
	"PYP_FETCH",
	"PYP_PROFILE",
	"PYP_DOMAIN",
	"PYP_USER_SERVICE",
	"PYP_MIRROR",
	"PYP_DOWNLOAD_LIMIT",
	"PYP_CONTAINER_SOURCE",
	"PYP_TRUSTED_PROXIES",
];

#[derive(Debug, Clone, Default)]
pub struct Settings {
	values: BTreeMap<String, String>,
	/// Set by the person for this run (environment or command line), not by a saved answer
	/// or a default.
	given: BTreeSet<String>,
}

impl Settings {
	pub fn from_env() -> Settings {
		let mut s = Settings::default();
		for key in KEYS {
			if let Ok(value) = std::env::var(key) {
				if !value.is_empty() {
					s.values.insert(key.to_string(), value);
					s.given.insert(key.to_string());
				}
			}
		}
		if std::env::var_os("PYP_DIST").is_some_and(|v| !v.is_empty()) {
			s.given.insert("PYP_DIST".to_string());
		}
		s
	}

	#[cfg(test)]
	pub fn from_pairs(pairs: &[(&str, &str)]) -> Settings {
		let mut s = Settings::default();
		for (k, v) in pairs {
			s.values.insert(k.to_string(), v.to_string());
			s.given.insert(k.to_string());
		}
		s
	}

	pub fn get(&self, key: &str) -> &str {
		self.values.get(key).map(String::as_str).unwrap_or("")
	}

	pub fn has(&self, key: &str) -> bool {
		!self.get(key).is_empty()
	}

	pub fn is_true(&self, key: &str) -> bool {
		matches!(self.get(key), "true" | "TRUE" | "yes" | "YES" | "1")
	}

	pub fn is_false(&self, key: &str) -> bool {
		matches!(self.get(key), "false" | "FALSE" | "no" | "NO" | "0")
	}

	pub fn or<'a>(&'a self, key: &str, default: &'a str) -> &'a str {
		let v = self.get(key);
		if v.is_empty() {
			default
		} else {
			v
		}
	}

	/// A value chosen by this program (a default, a wizard answer).
	pub fn set(&mut self, key: &str, value: &str) {
		if value.is_empty() {
			self.values.remove(key);
		} else {
			self.values.insert(key.to_string(), value.to_string());
		}
	}

	pub fn was_given(&self, key: &str) -> bool {
		self.given.contains(key)
	}

	/// Whether the person gave any setting: that makes it a scripted install, and the
	/// questions are not asked unless --interactive says so.
	pub fn any_given(&self) -> bool {
		!self.given.is_empty()
	}

	/// Saved answers fill in what this run did not set.
	pub fn fill_missing(&mut self, saved: &BTreeMap<String, String>) {
		for (key, value) in saved {
			if !self.values.contains_key(key) && !value.is_empty() {
				self.values.insert(key.clone(), value.clone());
			}
		}
	}
}

/// A value that can be written on one `KEY=value` line and read back unchanged.
pub fn plain_value(value: &str) -> bool {
	!value.chars().any(|c| c.is_control())
}

/// Undo the quoting of bash's `printf %q`, as older installers wrote `.wizard.env`: a
/// backslash before a character means that character. `$'...'` values are not read.
fn unquote_q(value: &str) -> Option<String> {
	if value.starts_with("$'") {
		return None;
	}
	if value.len() >= 2 && value.starts_with('\'') && value.ends_with('\'') {
		return Some(value[1..value.len() - 1].to_string());
	}
	let mut out = String::new();
	let mut chars = value.chars();
	while let Some(c) = chars.next() {
		if c == '\\' {
			out.push(chars.next()?);
		} else {
			out.push(c);
		}
	}
	Some(out)
}

/// Read saved answers: `KEY=value` lines for known keys. Anything else is skipped.
pub fn parse_answers(text: &str, quoted: bool) -> (BTreeMap<String, String>, bool) {
	let mut map = BTreeMap::new();
	let mut done = false;
	for line in text.lines() {
		let Some((key, value)) = line.split_once('=') else {
			continue;
		};
		let value = if quoted {
			match unquote_q(value) {
				Some(v) => v,
				None => continue,
			}
		} else {
			value.to_string()
		};
		if key == "PYP_WIZARD_DONE" {
			done = value == "1";
			continue;
		}
		if SAVED.contains(&key) && plain_value(&value) {
			map.insert(key.to_string(), value);
		}
	}
	(map, done)
}

/// Every setting an install was begun with, so that the same command run again after a
/// failure continues the same install, whatever its environment holds by then.
pub fn render_all(settings: &Settings) -> String {
	let mut text = String::from("# The settings this install was begun with. Read as data.\n");
	for key in KEYS {
		let value = settings.get(key);
		if !value.is_empty() && plain_value(value) {
			text.push_str(&format!("{key}={value}\n"));
		}
	}
	text
}

pub fn parse_all(text: &str) -> BTreeMap<String, String> {
	let mut map = BTreeMap::new();
	for line in text.lines() {
		if let Some((key, value)) = line.split_once('=') {
			if KEYS.contains(&key) && plain_value(value) && !value.is_empty() {
				map.insert(key.to_string(), value.to_string());
			}
		}
	}
	map
}

pub struct Answers {
	pub values: BTreeMap<String, String>,
	/// The questionnaire was answered to the end and accepted.
	pub done: bool,
}

/// The answers file of this install directory, or the one an older installer left.
pub fn load_answers(here: &Path) -> Answers {
	let new = crate::layout::state_dir(here).join("answers");
	if let Ok(text) = fs::read_to_string(&new) {
		let (values, done) = parse_answers(&text, false);
		return Answers { values, done };
	}
	if let Ok(text) = fs::read_to_string(here.join(".wizard.env")) {
		let (values, done) = parse_answers(&text, true);
		return Answers { values, done };
	}
	Answers {
		values: BTreeMap::new(),
		done: false,
	}
}

pub fn render_answers(settings: &Settings, done: bool) -> String {
	let mut text = String::from("# Answers to the nextPYP setup questions. Read as data by ./install.\n");
	if done {
		text.push_str("PYP_WIZARD_DONE=1\n");
	}
	for key in SAVED {
		let value = settings.get(key);
		if !value.is_empty() && plain_value(value) {
			text.push_str(&format!("{key}={value}\n"));
		}
	}
	text
}

pub fn save_answers(here: &Path, settings: &Settings, done: bool) -> Result<std::path::PathBuf> {
	let dir = crate::layout::state_dir(here);
	fsx::ensure_dir(&dir)?;
	let path = dir.join("answers");
	fsx::write_atomic(&path, render_answers(settings, done).as_bytes(), 0o600)?;
	Ok(path)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn a_setting_given_now_wins_over_a_saved_answer() {
		let mut s = Settings::from_pairs(&[("PYP_STORAGE", "/data/now")]);
		let (saved, done) = parse_answers(
			"PYP_WIZARD_DONE=1\nPYP_STORAGE=/data/before\nPYP_AUTH=login\nPATH=/evil\nnot a line\n",
			false,
		);
		assert!(done);
		assert!(!saved.contains_key("PATH"));
		s.fill_missing(&saved);
		assert_eq!(s.get("PYP_STORAGE"), "/data/now");
		assert_eq!(s.get("PYP_AUTH"), "login");
		assert!(s.was_given("PYP_STORAGE"));
		assert!(!s.was_given("PYP_AUTH"));
		assert!(s.any_given());
	}

	#[test]
	fn answers_round_trip_and_are_never_code() {
		let mut s = Settings::default();
		s.set("PYP_STORAGE", "/data/my lab $(reboot)");
		s.set("PYP_BINDS", "/a:/b");
		s.set("PYP_USER", "bad\nPYP_AUTH=none");
		let text = render_answers(&s, true);
		let (back, done) = parse_answers(&text, false);
		assert!(done);
		assert_eq!(back["PYP_STORAGE"], "/data/my lab $(reboot)");
		assert_eq!(back["PYP_BINDS"], "/a:/b");
		assert!(!back.contains_key("PYP_USER"));
		assert!(!back.contains_key("PYP_AUTH"));
	}

	#[test]
	fn the_settings_of_a_begun_install_round_trip() {
		let s = Settings::from_pairs(&[
			("PYP_STORAGE", "/data"),
			("PYP_HERE_OK", "true"),
			("PYP_SSH_KEY", "a\nb"),
		]);
		let back = parse_all(&render_all(&s));
		assert_eq!(back["PYP_STORAGE"], "/data");
		assert_eq!(back["PYP_HERE_OK"], "true");
		assert!(!back.contains_key("PYP_SSH_KEY"));
		assert!(parse_all("PATH=/evil\nPYP_STORAGE=\n").is_empty());
	}

	#[test]
	fn the_older_quoted_file_is_read() {
		let (map, done) = parse_answers(
			"PYP_WIZARD_DONE=1\nPYP_STORAGE=/data/my\\ lab\nPYP_BINDS=$'/a\\n'\nPYP_AUTH='login'\n",
			true,
		);
		assert!(done);
		assert_eq!(map["PYP_STORAGE"], "/data/my lab");
		assert_eq!(map["PYP_AUTH"], "login");
		assert!(!map.contains_key("PYP_BINDS"));
	}
}
