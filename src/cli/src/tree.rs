//! An install tree: where it is, what `installed.toml` and `config.toml` say, and the
//! directories that follow from them (the same resolution as the shell's np_load_paths).

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::fsx;
use crate::who::ServiceDir;

/// `installed.toml`: `key = "value"` lines and `sha256 <hex> <path>` lines.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Installed {
	pub values: BTreeMap<String, String>,
	pub sums: Vec<(String, String)>,
}

impl Installed {
	pub fn parse(text: &str) -> Result<Installed> {
		let mut out = Installed::default();
		for (n, raw) in text.lines().enumerate() {
			let line = raw.trim();
			if line.is_empty() || line.starts_with('#') {
				continue;
			}
			if let Some(rest) = line.strip_prefix("sha256 ") {
				let mut parts = rest.split_whitespace();
				let (Some(hex), Some(path)) = (parts.next(), parts.next()) else {
					return Err(bad_record(n + 1, line));
				};
				out.sums.push((path.to_string(), hex.to_ascii_lowercase()));
				continue;
			}
			let Some((key, value)) = line.split_once('=') else {
				return Err(bad_record(n + 1, line));
			};
			out.values.insert(key.trim().to_string(), unquote(value.trim()));
		}
		Ok(out)
	}

	pub fn get(&self, key: &str) -> &str {
		self.values.get(key).map(String::as_str).unwrap_or("")
	}

	pub fn set(&mut self, key: &str, value: &str) {
		self.values.insert(key.to_string(), value.to_string());
	}

	/// Render in the order the shell wrote: the known keys first, then the rest, then sums.
	pub fn render(&self) -> String {
		let order = [
			"version",
			"installedAt",
			"previousVersion",
			"localDir",
			"sharedDir",
			"sharedExecDir",
			"owner",
			"mode",
			"adminGroup",
			"release",
			"previousRelease",
		];
		let mut text = String::new();
		for key in order {
			if let Some(v) = self.values.get(key) {
				text.push_str(&format!("{key} = \"{v}\"\n"));
			}
		}
		for (key, v) in &self.values {
			if !order.contains(&key.as_str()) {
				text.push_str(&format!("{key} = \"{v}\"\n"));
			}
		}
		for (path, hex) in &self.sums {
			text.push_str(&format!("sha256 {hex} {path}\n"));
		}
		text
	}
}

fn bad_record(line_no: usize, line: &str) -> anyhow::Error {
	Failure::new(
		exit::PREFLIGHT,
		format!("installed.toml could not be read: line {line_no} is not a setting."),
		format!("The line is: {}", line.chars().take(100).collect::<String>()),
		"Repair the file (it holds key = \"value\" lines), or re-run ./install --replace.",
	)
	.into()
}

pub fn unquote(value: &str) -> String {
	let v = value.trim();
	let v = v
		.strip_prefix('"')
		.and_then(|s| s.strip_suffix('"'))
		.or_else(|| v.strip_prefix('\'').and_then(|s| s.strip_suffix('\'')))
		.unwrap_or(v);
	v.to_string()
}

/// The value of `key` in a TOML file, the way the shell reads it: the last top-level
/// `key = value` line, or inside `[section]` when one is named. Good enough for the flat
/// settings nextPYP uses; not a TOML parser.
pub fn toml_get(text: &str, section: Option<&str>, key: &str) -> Option<String> {
	let mut current = String::new();
	let mut found = None;
	for raw in text.lines() {
		let line = raw.trim();
		if line.starts_with('[') {
			current = line.trim_matches(['[', ']']).trim().to_string();
			continue;
		}
		let in_section = match section {
			None => current.is_empty(),
			Some(s) => current == s,
		};
		if !in_section {
			continue;
		}
		if let Some((k, v)) = line.split_once('=') {
			if k.trim() == key {
				let v = v.split('#').next().unwrap_or("").trim();
				found = Some(unquote(v));
			}
		}
	}
	found
}

/// A setting of the website: in `[web]`, where config.toml keeps it, or at the top of a file
/// that has no sections. Never from another section: `[slurm]` has a `host` of its own.
pub fn web_get(text: &str, key: &str) -> Option<String> {
	toml_get(text, Some("web"), key).or_else(|| toml_get(text, None, key))
}

/// The install directory, from `--here`, `NP_HERE`, or the usual places.
pub fn find_here(given: Option<&str>) -> Result<PathBuf> {
	if let Some(h) = given {
		return Ok(PathBuf::from(h));
	}
	if let Some(h) = std::env::var_os("NP_HERE").filter(|v| !v.is_empty()) {
		return Ok(PathBuf::from(h));
	}
	// Run as <install>/releases/<relid>/...: the install is three levels up from the release.
	if let Ok(exe) = std::env::current_exe() {
		for dir in exe.ancestors().skip(1) {
			if dir.parent().and_then(Path::file_name) == Some(std::ffi::OsStr::new("releases")) {
				if let Some(here) = dir.parent().and_then(Path::parent) {
					if here.join("current").exists() {
						return Ok(here.to_path_buf());
					}
				}
			}
		}
	}
	let canon = PathBuf::from("/opt/nextpyp");
	if canon.is_dir() && (canon.join("installed.toml").exists() || canon.join("config.toml").exists()) {
		return Ok(fs::canonicalize(&canon).unwrap_or(canon));
	}
	Err(Failure::new(
		exit::USAGE,
		"The install directory was not given.",
		"Pass --here <directory>, or set NP_HERE.",
		"Run the command through the nextpyp script in the install directory, which sets it.",
	)
	.into())
}

#[derive(Debug, Clone)]
pub struct Tree {
	pub here: PathBuf,
	pub installed: Installed,
	pub config: PathBuf,
	/// The service side (who.rs): for looking and naming. Changes go through who::as_service.
	pub local: ServiceDir,
	pub shared: ServiceDir,
	pub shared_exec: PathBuf,
	pub containers: PathBuf,
}

impl Tree {
	pub fn open(here: &Path) -> Result<Tree> {
		let here = if here.is_absolute() {
			here.to_path_buf()
		} else {
			std::env::current_dir()?.join(here)
		};
		let installed_path = here.join("installed.toml");
		let installed = if installed_path.is_file() {
			let text = fs::read_to_string(&installed_path)
				.with_context(|| format!("could not read {}", installed_path.display()))?;
			Installed::parse(&text)?
		} else {
			Installed::default()
		};
		let config = {
			let p = here.join("config.toml");
			fs::read_link(&p)
				.map(|t| if t.is_absolute() { t } else { here.join(t) })
				.unwrap_or(p)
		};
		let config_text = fs::read_to_string(&config).unwrap_or_default();
		let pick = |key: &str| -> Option<PathBuf> {
			let v = installed.get(key);
			if !v.is_empty() {
				return Some(PathBuf::from(v));
			}
			web_get(&config_text, key)
				.filter(|v| !v.is_empty())
				.map(PathBuf::from)
		};
		let local = pick("localDir").unwrap_or_else(|| here.join("local"));
		let shared = pick("sharedDir").unwrap_or_else(|| here.join("shared"));
		let shared_exec = pick("sharedExecDir").unwrap_or_else(|| here.clone());
		let containers = toml_get(&config_text, Some("pyp"), "container")
			.filter(|c| c.starts_with('/'))
			.map(|c| {
				PathBuf::from(c)
					.parent()
					.map(Path::to_path_buf)
					.unwrap_or_else(|| shared_exec.join("containers"))
			})
			.unwrap_or_else(|| shared_exec.join("containers"));
		Ok(Tree {
			here,
			installed,
			config,
			local: ServiceDir::new(local),
			shared: ServiceDir::new(shared),
			shared_exec,
			containers,
		})
	}

	pub fn version(&self) -> &str {
		self.installed.get("version")
	}

	pub fn previous_version(&self) -> &str {
		self.installed.get("previousVersion")
	}

	pub fn owner(&self) -> &str {
		self.installed.get("owner")
	}

	/// A setting of the website: `[web]` of config.toml.
	pub fn config_get(&self, key: &str) -> Option<String> {
		let text = fs::read_to_string(&self.config).ok()?;
		web_get(&text, key)
	}

	/// The address to probe for the website, following web.host as the shell does.
	pub fn listen_url(&self) -> String {
		let port = self
			.config_get("port")
			.filter(|p| !p.is_empty())
			.unwrap_or_else(|| "8080".to_string());
		let host = self.config_get("host").unwrap_or_default();
		match host.as_str() {
			"" | "0.0.0.0" | "::" | "127.0.0.1" | "localhost" | "::1" => format!("http://127.0.0.1:{port}/"),
			h => format!("http://{h}:{port}/"),
		}
	}

	/// The address a person opens.
	pub fn open_url(&self) -> String {
		if let Some(w) = self.config_get("webhost").filter(|w| !w.is_empty()) {
			return w;
		}
		let port = self
			.config_get("port")
			.filter(|p| !p.is_empty())
			.unwrap_or_else(|| "8080".to_string());
		let host = self.config_get("host").unwrap_or_default();
		match host.as_str() {
			"0.0.0.0" | "::" => format!("http://{}:{port}/", crate::lock::hostname()),
			"" | "127.0.0.1" | "localhost" | "::1" => format!("http://127.0.0.1:{port}/"),
			h => format!("http://{h}:{port}/"),
		}
	}

	/// Write installed.toml (and its copy in sharedExec) atomically.
	pub fn write_installed(&self, installed: &Installed) -> Result<()> {
		let path = self.here.join("installed.toml");
		fsx::write_atomic(&path, installed.render().as_bytes(), 0o644)?;
		if self.shared_exec != self.here && self.shared_exec.is_dir() {
			// Where the website reads its own version. A failure here is not fatal to the
			// upgrade, but it is said.
			if let Err(err) = fsx::write_atomic(
				&self.shared_exec.join("installed.toml"),
				installed.render().as_bytes(),
				0o644,
			) {
				crate::ui::warn(&format!(
					"could not publish installed.toml to {}: {err}",
					self.shared_exec.display()
				));
			}
		}
		Ok(())
	}

	/// The account that owns the install, for "run it as" messages. Empty when unknown.
	pub fn owner_or_dir_owner(&self) -> String {
		let o = self.owner();
		if !o.is_empty() {
			return o.to_string();
		}
		owner_name(&self.here).unwrap_or_default()
	}

	/// The account the website runs as: the owner of the local directory.
	pub fn service_account(&self) -> Option<String> {
		owner_name(self.local.look())
	}
}

/// The login name of the owner of a path.
pub fn owner_name(path: &Path) -> Option<String> {
	use std::os::unix::fs::MetadataExt;
	let uid = fs::metadata(path).ok()?.uid();
	user_name(uid)
}

pub fn user_name(uid: u32) -> Option<String> {
	// getpwuid_r: a 16 KiB buffer covers directory accounts with long shells and homes.
	let mut buf = vec![0u8; 16384];
	let mut pwd: libc::passwd = unsafe { std::mem::zeroed() };
	let mut result: *mut libc::passwd = std::ptr::null_mut();
	// SAFETY: all pointers are to memory we own and the buffer length is passed.
	let rc = unsafe {
		libc::getpwuid_r(
			uid,
			&mut pwd,
			buf.as_mut_ptr() as *mut libc::c_char,
			buf.len(),
			&mut result,
		)
	};
	if rc != 0 || result.is_null() {
		return None;
	}
	// SAFETY: pw_name points into buf, which outlives this call.
	let name = unsafe { std::ffi::CStr::from_ptr(pwd.pw_name) };
	Some(name.to_string_lossy().into_owned())
}

pub fn current_user() -> String {
	crate::accounts::me()
}

#[allow(dead_code)] // the account switch of the installer (M5) looks accounts up by name
pub fn uid_of(name: &str) -> Option<u32> {
	let cname = std::ffi::CString::new(name).ok()?;
	let mut buf = vec![0u8; 16384];
	let mut pwd: libc::passwd = unsafe { std::mem::zeroed() };
	let mut result: *mut libc::passwd = std::ptr::null_mut();
	// SAFETY: as in user_name.
	let rc = unsafe {
		libc::getpwnam_r(
			cname.as_ptr(),
			&mut pwd,
			buf.as_mut_ptr() as *mut libc::c_char,
			buf.len(),
			&mut result,
		)
	};
	if rc != 0 || result.is_null() {
		return None;
	}
	Some(pwd.pw_uid)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn installed_toml_round_trips() {
		let text = "version = \"0.7.4\"\ninstalledAt = \"2026-11-25T00:00:00Z\"\npreviousVersion = \"\"\nlocalDir = \"/opt/x/local\"\nowner = \"alice\"\nmode = \"script\"\nsha256 abcd workflows/a.toml\n";
		let i = Installed::parse(text).unwrap();
		assert_eq!(i.get("version"), "0.7.4");
		assert_eq!(i.get("previousVersion"), "");
		assert_eq!(i.sums, vec![("workflows/a.toml".to_string(), "abcd".to_string())]);
		let again = Installed::parse(&i.render()).unwrap();
		assert_eq!(again, i);
	}

	#[test]
	fn toml_values_are_read_by_section() {
		let text = "host = \"0.0.0.0\"\nport = 8080 # the port\n[pyp]\ncontainer = '/data/containers/pyp.sif'\n[web]\nport = \"9090\"\n";
		assert_eq!(toml_get(text, None, "host").unwrap(), "0.0.0.0");
		assert_eq!(toml_get(text, None, "port").unwrap(), "8080");
		assert_eq!(
			toml_get(text, Some("pyp"), "container").unwrap(),
			"/data/containers/pyp.sif"
		);
		assert_eq!(toml_get(text, Some("web"), "port").unwrap(), "9090");
		assert!(toml_get(text, Some("web"), "host").is_none());
		// The website's settings: [web] first, then a file without sections; never [slurm].
		assert_eq!(web_get(text, "port").unwrap(), "9090");
		assert_eq!(web_get(text, "host").unwrap(), "0.0.0.0");
		let real = "[web]\nhost = '127.0.0.1'\n[slurm]\nhost = 'login01'\n";
		assert_eq!(web_get(real, "host").unwrap(), "127.0.0.1");
		assert!(web_get("[slurm]\nhost = 'login01'\n", "host").is_none());
	}

	#[test]
	fn a_broken_record_is_an_error() {
		assert!(Installed::parse("version 0.7.4").is_err());
	}
}
