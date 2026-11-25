//! Accounts and groups, looked up through `getent` so directory (LDAP, AD) accounts resolve
//! the same way local ones do.

use std::path::PathBuf;
use std::time::Duration;

use crate::hooks;
use crate::proc;

const LIMIT: Duration = Duration::from_secs(20);

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Passwd {
	pub name: String,
	pub uid: u32,
	pub gid: u32,
	pub home: PathBuf,
	pub shell: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Group {
	pub name: String,
	pub gid: u32,
	pub members: Vec<String>,
}

pub fn parse_passwd(line: &str) -> Option<Passwd> {
	let f: Vec<&str> = line.trim_end().split(':').collect();
	if f.len() < 7 {
		return None;
	}
	Some(Passwd {
		name: f[0].to_string(),
		uid: f[2].parse().ok()?,
		gid: f[3].parse().ok()?,
		home: PathBuf::from(f[5]),
		shell: f[6].to_string(),
	})
}

pub fn parse_group(line: &str) -> Option<Group> {
	let f: Vec<&str> = line.trim_end().split(':').collect();
	if f.len() < 3 {
		return None;
	}
	Some(Group {
		name: f[0].to_string(),
		gid: f[2].parse().ok()?,
		members: f
			.get(3)
			.map(|m| {
				m.split(',')
					.filter(|x| !x.is_empty())
					.map(str::to_string)
					.collect()
			})
			.unwrap_or_default(),
	})
}

/// What `getent <database> <key>` printed, remembered once found. A miss is asked again: the
/// installer creates accounts while it runs.
fn getent(database: &str, key: &str) -> Option<String> {
	use std::collections::HashMap;
	use std::sync::{Mutex, OnceLock};
	static FOUND: OnceLock<Mutex<HashMap<(String, String), String>>> = OnceLock::new();
	if !valid_name(key) && key.parse::<u32>().is_err() {
		return None;
	}
	let cache = FOUND.get_or_init(|| Mutex::new(HashMap::new()));
	let slot = (database.to_string(), key.to_string());
	if let Some(line) = cache.lock().unwrap_or_else(|p| p.into_inner()).get(&slot) {
		return Some(line.clone());
	}
	let out = proc::run("getent", &[database, key], LIMIT).ok()?;
	if !out.success() {
		return None;
	}
	let line = out.stdout_text().lines().next()?.to_string();
	cache
		.lock()
		.unwrap_or_else(|p| p.into_inner())
		.insert(slot, line.clone());
	Some(line)
}

/// An account by name or number. None when there is none, or it could not be looked up.
pub fn passwd(key: &str) -> Option<Passwd> {
	getent("passwd", key).as_deref().and_then(parse_passwd)
}

pub fn group(key: &str) -> Option<Group> {
	getent("group", key).as_deref().and_then(parse_group)
}

/// The name of an account's primary group.
pub fn primary_group(account: &Passwd) -> Option<String> {
	group(&account.gid.to_string()).map(|g| g.name)
}

/// A name `useradd` and a sudoers file both accept: a letter or underscore, then letters,
/// digits, `_`, `-` or `.`, at most 32 characters. Nothing a shell or sudoers would read as
/// syntax.
pub fn valid_name(name: &str) -> bool {
	let mut chars = name.chars();
	match chars.next() {
		Some(c) if c.is_ascii_alphabetic() || c == '_' => {}
		_ => return false,
	}
	name.len() <= 32 && chars.all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.'))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
	Missing,
	/// A system uid whose shell is nologin or false.
	Service,
	/// A system uid that can log in.
	SystemLogin,
	/// An ordinary login.
	Login,
}

/// UID_MIN of login.defs: accounts at or above it are ordinary logins.
pub fn login_uid_min(login_defs: &str) -> u32 {
	login_defs
		.lines()
		.filter_map(|l| {
			let mut w = l.split_whitespace();
			(w.next() == Some("UID_MIN")).then(|| w.next()).flatten()
		})
		.find_map(|v| v.parse().ok())
		.unwrap_or(1000)
}

pub fn kind_of(account: Option<&Passwd>, uid_min: u32) -> Kind {
	let Some(a) = account else {
		return Kind::Missing;
	};
	if a.uid > 0 && a.uid < uid_min {
		let base = a.shell.rsplit('/').next().unwrap_or("");
		if matches!(base, "nologin" | "false") {
			return Kind::Service;
		}
		return Kind::SystemLogin;
	}
	Kind::Login
}

pub fn kind(name: &str) -> Kind {
	let defs = std::fs::read_to_string("/etc/login.defs").unwrap_or_default();
	kind_of(passwd(name).as_ref(), login_uid_min(&defs))
}

/// The name this process acts as.
pub fn me() -> String {
	if let Some(p) = hooks::persona() {
		return p;
	}
	crate::tree::user_name(hooks::real_euid()).unwrap_or_else(|| hooks::real_euid().to_string())
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn records_are_parsed() {
		let p = parse_passwd("nextpyp:x:985:980::/home/nextpyp:/usr/sbin/nologin\n").unwrap();
		assert_eq!((p.uid, p.gid), (985, 980));
		assert_eq!(p.home, PathBuf::from("/home/nextpyp"));
		assert!(parse_passwd("broken:x").is_none());
		let g = parse_group("lab:x:5000:alice,bob").unwrap();
		assert_eq!(g.members, vec!["alice", "bob"]);
		assert!(parse_group("solo:x:7:").unwrap().members.is_empty());
	}

	#[test]
	fn names_that_are_syntax_elsewhere_are_refused() {
		assert!(valid_name("nextpyp"));
		assert!(valid_name("_svc-1.a"));
		for bad in [
			"",
			"1abc",
			"a b",
			"a;b",
			"ALL=(ALL)",
			"a\nb",
			"%wheel",
			"-x",
			"a/b",
		] {
			assert!(!valid_name(bad), "{bad:?}");
		}
		assert!(!valid_name(&"a".repeat(33)));
	}

	#[test]
	fn account_kinds() {
		let svc = parse_passwd("nextpyp:x:985:980::/h:/usr/sbin/nologin").unwrap();
		let sys = parse_passwd("ops:x:400:400::/h:/bin/bash").unwrap();
		let login = parse_passwd("alice:x:5000:5000::/h:/bin/bash").unwrap();
		assert_eq!(kind_of(None, 1000), Kind::Missing);
		assert_eq!(kind_of(Some(&svc), 1000), Kind::Service);
		assert_eq!(kind_of(Some(&sys), 1000), Kind::SystemLogin);
		assert_eq!(kind_of(Some(&login), 1000), Kind::Login);
		assert_eq!(login_uid_min("# c\nUID_MIN   500\nUID_MAX 60000\n"), 500);
		assert_eq!(login_uid_min(""), 1000);
	}
}
