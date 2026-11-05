use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::Path;

use anyhow::{bail, Context, Result};

/// Login-node helper interface. A root-installed helper is reused until this changes.
pub const HELPER_INTERFACE: &str = "1";

pub const CONF_PATH: &str = "/etc/nextpyp/user-processor.conf";
pub const LOGIN_DEFS: &str = "/etc/login.defs";

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Identity {
	pub ruid: u32,
	pub euid: u32,
	pub saved_uid: u32,
	pub sudo_uid: Option<u32>,
	pub min_uid: u32,
}

/// A switch happened when sudo recorded the invoker, or the real or saved uid
/// is not the effective uid (the setuid-bit path).
pub fn switched(id: &Identity) -> bool {
	id.sudo_uid.is_some() || id.ruid != id.euid || id.saved_uid != id.euid
}

/// Refuse uid 0 always. After a switch, also refuse uids below the floor and
/// the account that invoked sudo. A direct exec of the helper skips the floor.
pub fn enforce(id: &Identity, expected: Option<u32>) -> Result<()> {
	if id.euid == 0 {
		bail!("user-processor refuses to run as uid 0.");
	}
	if switched(id) {
		if id.euid < id.min_uid {
			bail!(
				"effective uid {} is below the minimum uid {}. A switched helper will not run as a system account.",
				id.euid, id.min_uid
			);
		}
		if let Some(invoker) = id.sudo_uid {
			if id.euid == invoker {
				bail!(
					"effective uid {invoker} is the account that invoked sudo. The switch did not happen."
				);
			}
		}
	}
	if let Some(expected) = expected {
		if id.euid != expected {
			bail!(
				"expected uid {expected}, but the effective uid is {}. The setuid bit did not change the user, so this command was not run.",
				id.euid
			);
		}
	}
	Ok(())
}

pub fn parse_sudo_uid(raw: Option<&str>) -> Option<u32> {
	let raw = raw?;
	if raw.is_empty() {
		return None;
	}
	raw.parse().ok()
}

pub fn uid_min_from_login_defs(text: &str) -> u32 {
	for line in text.lines() {
		let line = line.trim();
		if line.is_empty() || line.starts_with('#') {
			continue;
		}
		let mut parts = line.split_whitespace();
		if parts.next() == Some("UID_MIN") {
			if let Some(value) = parts.next() {
				if let Ok(n) = value.parse() {
					return n;
				}
			}
		}
	}
	1000
}

/// `min_uid` is honoured only when the file is owned by root and not group- or world-writable.
pub fn min_uid_from_conf(text: &str, root_owned: bool, group_or_world_writable: bool, fallback: u32) -> u32 {
	if !root_owned || group_or_world_writable {
		return fallback;
	}
	for line in text.lines() {
		let line = line.trim();
		if line.is_empty() || line.starts_with('#') {
			continue;
		}
		let Some((key, value)) = line.split_once('=') else { continue; };
		if key.trim() == "min_uid" {
			if let Ok(n) = value.trim().parse() {
				return n;
			}
		}
	}
	fallback
}

pub fn read_min_uid(conf_path: &Path, login_defs: &Path) -> u32 {
	let fallback = fs::read_to_string(login_defs)
		.map(|text| uid_min_from_login_defs(&text))
		.unwrap_or(1000);
	let Ok(meta) = fs::metadata(conf_path) else {
		return fallback;
	};
	let text = fs::read_to_string(conf_path).unwrap_or_default();
	let mode = meta.mode();
	min_uid_from_conf(&text, meta.uid() == 0, mode & 0o022 != 0, fallback)
}

pub fn parse_env_assignment(raw: &str) -> Result<(String, String)> {
	let (name, value) = raw.split_once('=')
		.with_context(|| format!("--env {raw} is not NAME=VALUE"))?;
	if !env_name_ok(name) {
		bail!("--env name {name} is not a valid environment variable name");
	}
	Ok((name.to_string(), value.to_string()))
}

pub fn env_name_ok(name: &str) -> bool {
	let mut chars = name.chars();
	match chars.next() {
		Some(c) if c.is_ascii_alphabetic() || c == '_' => {}
		_ => return false,
	}
	chars.all(|c| c.is_ascii_alphanumeric() || c == '_')
}

/// The daemon accepts the effective user, the account that invoked sudo, and the saved uid.
pub fn peer_allowed(peer: u32, euid: u32, sudo_uid: Option<u32>, saved_uid: u32) -> bool {
	peer == euid || sudo_uid == Some(peer) || peer == saved_uid
}

pub fn socket_file_name(nonce: &str, user: &str) -> Result<String> {
	if nonce.is_empty() || !nonce.chars().all(|c| c.is_ascii_alphanumeric()) {
		bail!("socket nonce must be letters and digits");
	}
	if user.is_empty() || user.contains('/') {
		bail!("socket user is not a single path component");
	}
	Ok(format!("user-processor-{nonce}-{user}"))
}

#[cfg(test)]
mod tests {
	use super::*;

	fn id(ruid: u32, euid: u32, saved: u32, sudo_uid: Option<u32>, min_uid: u32) -> Identity {
		Identity { ruid, euid, saved_uid: saved, sudo_uid, min_uid }
	}

	#[test]
	fn direct_exec_skips_the_floor() {
		enforce(&id(500, 500, 500, None, 1000), None).unwrap();
	}

	#[test]
	fn uid_zero_is_always_refused() {
		let err = enforce(&id(0, 0, 0, None, 1000), None).unwrap_err();
		assert!(format!("{err:#}").contains("uid 0"));
	}

	#[test]
	fn switched_uid_below_the_floor_is_refused() {
		let err = enforce(&id(1000, 42, 42, Some(1000), 1000), None).unwrap_err();
		assert!(format!("{err:#}").contains("below the minimum uid"));
	}

	#[test]
	fn sudo_back_to_the_invoker_is_refused() {
		let err = enforce(&id(1000, 1000, 1000, Some(1000), 1000), None).unwrap_err();
		assert!(format!("{err:#}").contains("invoked sudo"));
	}

	#[test]
	fn setuid_mismatch_is_refused() {
		let err = enforce(&id(2000, 1000, 1000, None, 1000), Some(1000)).unwrap_err();
		// euid is 1000, expected 1000, this one matches. Mismatch:
		let err = enforce(&id(2000, 1000, 1000, None, 1000), Some(7)).unwrap_err();
		let text = format!("{err:#}");
		assert!(text.contains("expected uid 7"));
		assert!(text.contains("setuid bit did not change the user"));
	}

	#[test]
	fn min_uid_requires_a_root_owned_file() {
		assert_eq!(min_uid_from_conf("min_uid=200\n", false, false, 1000), 1000);
		assert_eq!(min_uid_from_conf("min_uid=200\n", true, true, 1000), 1000);
		assert_eq!(min_uid_from_conf("min_uid = 200\n", true, false, 1000), 200);
	}

	#[test]
	fn login_defs_uid_min() {
		assert_eq!(uid_min_from_login_defs("# comment\nUID_MIN 500\n"), 500);
		assert_eq!(uid_min_from_login_defs(""), 1000);
	}

	#[test]
	fn env_names() {
		assert!(parse_env_assignment("PATH=/bin").is_ok());
		assert!(parse_env_assignment("1BAD=x").is_err());
		assert!(parse_env_assignment("HAS SPACE=x").is_err());
		assert!(parse_env_assignment("NOEQUALS").is_err());
	}

	#[test]
	fn peer_allow_list() {
		assert!(peer_allowed(1000, 1000, Some(50), 1000));
		assert!(peer_allowed(50, 1000, Some(50), 1000));
		assert!(peer_allowed(50, 1000, None, 50));
		assert!(!peer_allowed(7, 1000, Some(50), 50));
	}

	#[test]
	fn socket_name() {
		assert_eq!(socket_file_name("abc", "alice").unwrap(), "user-processor-abc-alice");
		assert!(socket_file_name("../x", "alice").is_err());
	}
}
