//! `nextpyp config`: read and change config.toml without dropping comments or lines this
//! program does not know.
//!
//! The file is edited as lines. A change is made on a copy, checked, and only then put in
//! place, under a lock, with a backup of the file it replaces (same owner and mode; the five
//! newest are kept). A value is checked against the kind of its key before anything is
//! written, and secrets are never printed.

use std::fs;
use std::io::IsTerminal;
use std::os::unix::fs::MetadataExt;
use std::os::unix::io::AsRawFd;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result};

use crate::failure::{exit, Failure};
use crate::fsx;
use crate::tree::Tree;
use crate::ui;

/// The kind of value a key takes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
	Text,
	Int,
	Bool,
	Path,
	Array,
	Secret,
	Enum(&'static [&'static str]),
}

impl Kind {
	fn name(self) -> String {
		match self {
			Kind::Text => "string".to_string(),
			Kind::Int => "int".to_string(),
			Kind::Bool => "bool".to_string(),
			Kind::Path => "path".to_string(),
			Kind::Array => "array".to_string(),
			Kind::Secret => "secret".to_string(),
			Kind::Enum(values) => format!("enum:{}", values.join(",")),
		}
	}
}

pub const SCHEMA: &[(&str, Kind, &str)] = &[
	("pyp.scratch", Kind::Path, "Fast storage for temporary files."),
	("pyp.binds", Kind::Array, "Folders the compute container can see."),
	(
		"pyp.container",
		Kind::Path,
		"Compute container. Leave the live symlink unless you mean to.",
	),
	(
		"web.host",
		Kind::Text,
		"Address the website binds. 127.0.0.1 is this machine only.",
	),
	("web.port", Kind::Int, "Website port."),
	(
		"web.auth",
		Kind::Enum(&["none", "login", "reverse-proxy"]),
		"How people log in.",
	),
	(
		"web.webhost",
		Kind::Text,
		"URL the cluster uses to reach the website.",
	),
	(
		"web.publicUrl",
		Kind::Text,
		"Browser URL for alarm links. Leave unset to use web.webhost.",
	),
	(
		"web.trustedProxies",
		Kind::Array,
		"Addresses allowed to send the user header.",
	),
	(
		"web.authHeader",
		Kind::Text,
		"Header that carries an already-authenticated user.",
	),
	(
		"web.updateCheck",
		Kind::Bool,
		"Daily check for a newer nextPYP. false skips it.",
	),
	(
		"web.sendmail",
		Kind::Secret,
		"Mail command. Set it from the shell, not the website.",
	),
	(
		"web.userSwitch",
		Kind::Enum(&["setuid", "sudo"]),
		"How the website becomes a linked operating-system user.",
	),
	(
		"web.jobPath",
		Kind::Text,
		"PATH for commands the sudo helper runs.",
	),
	(
		"web.usersGroup",
		Kind::Text,
		"Group allowed to be the target of the helper.",
	),
	(
		"web.maxProjectsPerUser",
		Kind::Int,
		"Most projects one user may own. Leave unset for no limit.",
	),
	(
		"web.allowParallelJobRuns",
		Kind::Bool,
		"false runs one block per project at a time.",
	),
	(
		"web.maxCpusPerJob",
		Kind::Int,
		"Most threads one job may hold at once. Admins are not limited.",
	),
	(
		"web.maxGpusPerJob",
		Kind::Int,
		"Most GPUs one job may hold at once. 0 refuses GPU jobs.",
	),
	(
		"web.maxCpusPerGpu",
		Kind::Int,
		"Most threads a GPU job may ask for, per GPU.",
	),
	(
		"web.maxMemoryGiBPerCpu",
		Kind::Int,
		"Most memory a job may ask for, in GiB per thread.",
	),
	("slurm.templatesDir", Kind::Path, "Folder of SLURM job templates."),
	(
		"slurm.host",
		Kind::Text,
		"SLURM login host. Omit it when this machine submits jobs.",
	),
	("slurm.path", Kind::Path, "Folder that contains sbatch."),
	(
		"slurm.queues",
		Kind::Array,
		"CLI default CPU partitions; website uses templates instead.",
	),
	(
		"slurm.gpuQueues",
		Kind::Array,
		"CLI default GPU partitions; website uses templates instead.",
	),
	("slurm.user", Kind::Text, "Account used on the SLURM login host."),
	(
		"slurm.key",
		Kind::Path,
		"SSH private key for slurm.host. The installer creates ~service/.ssh/id_ed25519.",
	),
	("slurm.port", Kind::Int, "SSH port on the SLURM login host."),
	(
		"slurm.userSwitch",
		Kind::Enum(&["setuid", "sudo", "sshkey"]),
		"How jobs become the linked user on the login host. Omit it to follow web.userSwitch.",
	),
	(
		"slurm.helperPath",
		Kind::Path,
		"user-processor helper on the login host.",
	),
];

/// Keys the website reads that this command does not set, so validate does not call them
/// unknown.
const KNOWN_EXTRA: &[&str] = &[
	"pyp.sources",
	"pyp.cudaLibs",
	"pyp.mock",
	"web.localDir",
	"web.sharedDir",
	"web.sharedExecDir",
	"web.workflowDirs",
	"web.debug",
	"web.heapMiB",
	"web.databaseGB",
	"web.jmx",
	"web.oomdump",
	"web.demo",
	"web.minPasswordLength",
	"slurm.mpirun",
	"slurm.defaultLogin",
	"standalone.availableCpus",
	"standalone.availableMemoryGiB",
	"standalone.availableGpus",
];

fn problem(
	code: u8,
	what: impl Into<String>,
	why: impl Into<String>,
	fix: impl Into<String>,
) -> anyhow::Error {
	Failure::new(code, what, why, fix).into()
}

fn kind_of(key: &str) -> Option<Kind> {
	SCHEMA
		.iter()
		.find(|(k, _, _)| *k == key)
		.map(|(_, kind, _)| *kind)
}

pub fn is_secret(key: &str) -> bool {
	let leaf = key.rsplit('.').next().unwrap_or(key).to_ascii_lowercase();
	if leaf.ends_with("length") {
		return false;
	}
	kind_of(key) == Some(Kind::Secret)
		|| ["password", "secret", "token", "sendmail"]
			.iter()
			.any(|part| leaf.contains(part))
}

fn distance(a: &str, b: &str) -> usize {
	let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
	if a.len().abs_diff(b.len()) > 2 {
		return 9;
	}
	let mut prev: Vec<usize> = (0..=b.len()).collect();
	for (i, ca) in a.iter().enumerate() {
		let mut cur = vec![i + 1];
		for (j, cb) in b.iter().enumerate() {
			cur.push(
				(prev[j + 1] + 1)
					.min(cur[j] + 1)
					.min(prev[j] + usize::from(ca != cb)),
			);
		}
		prev = cur;
	}
	prev[b.len()]
}

fn nearest(word: &str) -> Option<&'static str> {
	SCHEMA
		.iter()
		.map(|(k, _, _)| (*k, distance(word, k)))
		.filter(|(_, d)| *d < 3)
		.min_by_key(|(_, d)| *d)
		.map(|(k, _)| k)
}

fn unquote(text: &str) -> String {
	let t = text.trim();
	let b = t.as_bytes();
	if t.len() >= 2 && b[0] == b[t.len() - 1] && (b[0] == b'\'' || b[0] == b'"') {
		t[1..t.len() - 1].to_string()
	} else {
		t.to_string()
	}
}

fn quote(value: &str, double: bool) -> String {
	if !double && !value.contains('\'') {
		format!("'{value}'")
	} else {
		format!("\"{}\"", value.replace('\\', "\\\\").replace('"', "\\\""))
	}
}

pub fn parse_array(text: &str) -> Vec<String> {
	let text = text.trim();
	if text == "[]" {
		return Vec::new();
	}
	if !(text.starts_with('[') && text.ends_with(']')) {
		return vec![unquote(text)];
	}
	let mut out = Vec::new();
	let mut cur = String::new();
	let mut quoted: Option<char> = None;
	for ch in text[1..text.len() - 1].chars() {
		if let Some(q) = quoted {
			if ch == q {
				quoted = None;
			} else {
				cur.push(ch);
			}
			continue;
		}
		match ch {
			'\'' | '"' => quoted = Some(ch),
			',' => {
				if !cur.trim().is_empty() {
					out.push(cur.trim().to_string());
				}
				cur.clear();
			}
			_ => cur.push(ch),
		}
	}
	if !cur.trim().is_empty() {
		out.push(cur.trim().to_string());
	}
	out
}

/// A list given on the command line: `[ 'a', 'b' ]`, or `a:b`.
fn split_list(value: &str) -> Vec<String> {
	if value.trim_start().starts_with('[') {
		parse_array(value)
	} else {
		value
			.split(':')
			.filter(|p| !p.is_empty())
			.map(str::to_string)
			.collect()
	}
}

fn render_array(items: &[String]) -> String {
	if items.is_empty() {
		"[]".to_string()
	} else {
		format!(
			"[ {} ]",
			items
				.iter()
				.map(|i| quote(i, false))
				.collect::<Vec<_>>()
				.join(", ")
		)
	}
}

/// Smallest value the website accepts for a limit. It refuses to start below it.
fn int_minimum(key: &str) -> Option<i64> {
	match key {
		"web.maxProjectsPerUser" | "web.maxCpusPerJob" | "web.maxCpusPerGpu" | "web.maxMemoryGiBPerCpu" => {
			Some(1)
		}
		"web.maxGpusPerJob" => Some(0),
		_ => None,
	}
}

fn check_value(key: &str, value: &str, kind: Kind) -> Result<()> {
	let bad = |what: String| {
		problem(
			exit::USAGE,
			what,
			format!("Got: {value}"),
			"Run: nextpyp config show",
		)
	};
	match kind {
		Kind::Secret | Kind::Text => Ok(()),
		Kind::Int => {
			let Ok(n) = value.parse::<i64>() else {
				return Err(bad(format!("{key} must be an integer.")));
			};
			if let Some(min) = int_minimum(key) {
				if n < min {
					return Err(bad(format!("{key} must be at least {min}.")));
				}
			}
			Ok(())
		}
		Kind::Bool => {
			if value != "true" && value != "false" {
				return Err(bad(format!("{key} must be true or false.")));
			}
			Ok(())
		}
		Kind::Path => {
			if !value.starts_with('/') {
				return Err(bad(format!("{key} must be an absolute path.")));
			}
			Ok(())
		}
		Kind::Array => {
			if key == "pyp.binds" {
				for item in split_list(value) {
					check_bind(&item)?;
				}
			}
			Ok(())
		}
		Kind::Enum(allowed) => {
			if !allowed.contains(&value) {
				return Err(bad(format!("{key} must be one of: {}.", allowed.join(", "))));
			}
			Ok(())
		}
	}
}

fn check_bind(path: &str) -> Result<()> {
	crate::check::directory(crate::check::Role::Bind, path, &crate::check::Context::default())
		.map(|_| ())
		.map_err(|why| {
			problem(
				if why.contains("system directory") {
					exit::REFUSED
				} else {
					exit::USAGE
				},
				format!("{path} is not allowed as a data folder."),
				crate::wizard::sentence(&why),
				"Choose the folder that holds the microscopy data.",
			)
		})
}

fn render(key: &str, value: &str) -> String {
	match kind_of(key).unwrap_or(Kind::Text) {
		Kind::Int | Kind::Bool => value.to_string(),
		Kind::Enum(_) => quote(value, true),
		Kind::Array => render_array(&split_list(value)),
		_ => quote(value, false),
	}
}

// ---- the file as lines ----------------------------------------------------------------------------

/// The text of a config file, edited in place line by line.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Doc {
	lines: Vec<String>,
}

fn line_key(line: &str) -> Option<&str> {
	let s = line.trim();
	if s.is_empty() || s.starts_with('#') || s.starts_with('[') {
		return None;
	}
	s.split_once('=').map(|(k, _)| k.trim())
}

fn split_key(key: &str) -> Result<(&str, &str)> {
	key.split_once('.').ok_or_else(|| {
		problem(
			exit::USAGE,
			format!("{key} needs a section, for example web.auth."),
			"Settings are named section.key.",
			"Run: nextpyp config show",
		)
	})
}

impl Doc {
	pub fn parse(text: &str) -> Doc {
		Doc {
			lines: text.lines().map(str::to_string).collect(),
		}
	}

	pub fn render(&self) -> String {
		let mut text = self.lines.join("\n");
		if !text.is_empty() {
			text.push('\n');
		}
		text
	}

	/// Sections as (header line or None for the top, name, end exclusive).
	fn sections(&self) -> Vec<(Option<usize>, String, usize)> {
		let marks: Vec<usize> = self
			.lines
			.iter()
			.enumerate()
			.filter(|(_, l)| {
				let s = l.trim();
				s.starts_with('[') && s.ends_with(']') && !s.starts_with("[[")
			})
			.map(|(i, _)| i)
			.collect();
		let mut spans = Vec::new();
		if marks.first() != Some(&0) {
			spans.push((
				None,
				String::new(),
				marks.first().copied().unwrap_or(self.lines.len()),
			));
		}
		for (n, start) in marks.iter().enumerate() {
			let name = self.lines[*start]
				.trim()
				.trim_matches(['[', ']'])
				.trim()
				.to_string();
			let end = marks.get(n + 1).copied().unwrap_or(self.lines.len());
			spans.push((Some(*start), name, end));
		}
		spans
	}

	fn span(&self, section: &str) -> Option<(usize, usize)> {
		self.sections()
			.into_iter()
			.find(|(_, name, _)| name == section)
			.map(|(start, _, end)| (start.map(|s| s + 1).unwrap_or(0), end))
	}

	fn line_of(&self, key: &str) -> Result<Option<usize>> {
		let (section, name) = split_key(key)?;
		Ok(self
			.span(section)
			.and_then(|(from, to)| (from..to).find(|i| line_key(&self.lines[*i]) == Some(name))))
	}

	/// The value as written, without a trailing comment.
	pub fn get(&self, key: &str) -> Result<Option<String>> {
		Ok(self.line_of(key)?.map(|i| {
			let raw = self.lines[i].split_once('=').map(|(_, v)| v).unwrap_or("");
			strip_comment(raw).trim().to_string()
		}))
	}

	pub fn set(&mut self, key: &str, value: &str) -> Result<()> {
		let Some(kind) = kind_of(key) else {
			return Err(problem(
				exit::USAGE,
				format!("Unknown setting {key}."),
				match nearest(key) {
					Some(guess) => format!("Did you mean: {guess}"),
					None => "It is not a setting this command knows.".to_string(),
				},
				"Run: nextpyp config show",
			));
		};
		check_value(key, value, kind)?;
		self.put(key, &render(key, value))
	}

	/// Write a folder the installer decides. web.localDir and its like are not settings of
	/// `nextpyp config set`, because changing one there moves nothing.
	pub fn put_path(&mut self, key: &str, path: &Path) -> Result<()> {
		self.put(key, &quote(&path.display().to_string(), false))
	}

	/// Write an already rendered value for a key, known or not.
	fn put(&mut self, key: &str, rendered: &str) -> Result<()> {
		let (section, name) = split_key(key)?;
		if let Some(i) = self.line_of(key)? {
			let line = &self.lines[i];
			let (left, right) = line.split_once('=').unwrap_or((line, ""));
			let comment = right[strip_comment(right).len()..].trim_end().to_string();
			let pad = if comment.is_empty() { "" } else { " " };
			self.lines[i] = format!("{}= {rendered}{pad}{}", left, comment.trim_start());
			return Ok(());
		}
		match self.span(section) {
			Some((_, end)) => {
				// After the last line of the section that is not blank.
				let mut at = end;
				while at > 0 && self.lines[at - 1].trim().is_empty() {
					at -= 1;
				}
				self.lines.insert(at, format!("{name} = {rendered}"));
			}
			None => {
				if self.lines.last().is_some_and(|l| !l.trim().is_empty()) {
					self.lines.push(String::new());
				}
				self.lines.push(format!("[{section}]"));
				self.lines.push(format!("{name} = {rendered}"));
			}
		}
		Ok(())
	}

	pub fn unset(&mut self, key: &str) -> Result<()> {
		match self.line_of(key)? {
			Some(i) => {
				self.lines.remove(i);
				Ok(())
			}
			None => Err(problem(
				exit::USAGE,
				format!("{key} is not set."),
				"Nothing was changed.",
				"Run: nextpyp config show",
			)),
		}
	}

	pub fn array_edit(&mut self, key: &str, value: &str, remove: bool) -> Result<()> {
		if kind_of(key) != Some(Kind::Array) {
			return Err(problem(
				exit::USAGE,
				format!("{key} is not a list."),
				"add and remove work on lists such as pyp.binds.",
				"Use nextpyp config set for a single value.",
			));
		}
		let mut items = self.get(key)?.map(|raw| parse_array(&raw)).unwrap_or_default();
		if remove {
			if !items.iter().any(|i| i == value) {
				return Err(problem(
					exit::USAGE,
					format!("{value} is not in {key}."),
					"Nothing was changed.",
					format!("Run: nextpyp config get {key}"),
				));
			}
			items.retain(|i| i != value);
		} else {
			if key == "pyp.binds" {
				if !value.starts_with('/') {
					return Err(problem(
						exit::USAGE,
						format!("{key} must be an absolute path."),
						format!("Got: {value}"),
						"Give the folder that holds the microscopy data.",
					));
				}
				check_bind(value)?;
			}
			if !items.iter().any(|i| i == value) {
				items.push(value.to_string());
			}
		}
		self.put(key, &render_array(&items))
	}

	/// Combinations that would expose the website.
	pub fn enforce_rules(&self) -> Result<()> {
		let auth = self.get("web.auth")?.map(|v| unquote(&v)).unwrap_or_default();
		let host = self
			.get("web.host")?
			.map(|v| unquote(&v))
			.unwrap_or_else(|| "127.0.0.1".to_string());
		let proxies = self
			.get("web.trustedProxies")?
			.map(|v| parse_array(&v))
			.unwrap_or_default();
		let loopback = proxies
			.iter()
			.all(|p| matches!(p.as_str(), "127.0.0.1" | "::1" | "localhost"));
		if auth == "reverse-proxy" && loopback && !matches!(host.as_str(), "127.0.0.1" | "::1" | "localhost")
		{
			return Err(problem(
				exit::REFUSED,
				"Reverse-proxy login with the default trusted list must bind 127.0.0.1.",
				format!("web.host is {host}."),
				"Set web.trustedProxies to the proxy, or set web.host to 127.0.0.1.",
			));
		}
		Ok(())
	}

	/// Every problem of the file, as sentences. Empty when it is valid.
	pub fn validate(&self) -> Vec<String> {
		let mut problems = Vec::new();
		for (start, name, end) in self.sections() {
			if name.is_empty() || name.starts_with("slurm.login") {
				continue;
			}
			for line in &self.lines[start.map(|s| s + 1).unwrap_or(0)..end] {
				let Some(leaf) = line_key(line) else {
					continue;
				};
				let full = format!("{name}.{leaf}");
				let raw = strip_comment(line.split_once('=').map(|(_, v)| v).unwrap_or(""))
					.trim()
					.to_string();
				match kind_of(&full) {
					None => {
						if !KNOWN_EXTRA.contains(&full.as_str()) && !full.starts_with("web.filesystem") {
							problems.push(format!(
								"unknown key {full}.{}",
								nearest(&full)
									.map(|g| format!(" Did you mean: {g}"))
									.unwrap_or_default()
							));
						}
					}
					Some(Kind::Secret) => {}
					Some(Kind::Array) => {
						if full == "pyp.binds" {
							for item in parse_array(&raw) {
								if let Err(err) = check_bind(&item) {
									problems.push(describe(&err));
								}
							}
						}
					}
					Some(kind) => {
						if let Err(err) = check_value(&full, &unquote(&raw), kind) {
							problems.push(describe(&err));
						}
					}
				}
			}
		}
		if let Err(err) = self.enforce_rules() {
			problems.push(describe(&err));
		}
		problems
	}

	fn has_secret(&self) -> bool {
		self.sections().iter().any(|(start, name, end)| {
			(start.map(|s| s + 1).unwrap_or(0)..*end)
				.filter_map(|i| line_key(&self.lines[i]))
				.any(|leaf| is_secret(&format!("{name}.{leaf}")))
		})
	}
}

fn describe(err: &anyhow::Error) -> String {
	match err.downcast_ref::<Failure>() {
		Some(f) => format!("{} {}", f.what, f.why),
		None => err.to_string(),
	}
}

/// The part of a value before a trailing comment (a `#` outside quotes).
fn strip_comment(raw: &str) -> &str {
	let mut quoted: Option<char> = None;
	for (i, ch) in raw.char_indices() {
		match (quoted, ch) {
			(Some(q), c) if c == q => quoted = None,
			(None, '\'' | '"') => quoted = Some(ch),
			(None, '#') => return &raw[..i],
			_ => {}
		}
	}
	raw
}

// ---- the commands -----------------------------------------------------------------------------------

pub enum Command {
	Show,
	Get(String),
	Set {
		key: String,
		value: String,
		restart: bool,
	},
	Add(String, String),
	Remove(String, String),
	Unset(String),
	Validate,
	Edit,
	/// What the pending file would change.
	Diff,
	Apply,
	/// Ask the post-install questions again and write the pending file.
	Configure,
	Migrate(Option<PathBuf>),
}

fn target(tree: &Tree) -> Result<PathBuf> {
	if tree.config.is_file() {
		return Ok(tree.config.clone());
	}
	Err(problem(
		exit::USAGE,
		"Configuration file not found.",
		format!("Looked for {}.", tree.config.display()),
		"Run this for an installed nextPYP (--here <directory>).",
	))
}

struct ConfigLock {
	_file: fs::File,
}

fn lock(config: &Path) -> Result<ConfigLock> {
	let path = fsx::parent(config).join(".config.lock");
	let file = open_lock(&path).with_context(|| {
		format!(
			"could not open {}; run this as the account that owns the configuration",
			path.display()
		)
	})?;
	// SAFETY: flock on a descriptor we own.
	if unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) } != 0
		&& std::io::Error::last_os_error().raw_os_error() == Some(libc::EWOULDBLOCK)
	{
		return Err(problem(
			exit::REFUSED,
			"Another config edit is in progress.",
			format!("It holds {}.", path.display()),
			"Wait for it to finish, then run the same command again.",
		));
	}
	Ok(ConfigLock { _file: file })
}

/// The lock file, open for flock (which a read-only descriptor is enough for). It is a file of
/// the owner of the configuration's folder: run as root, the owner creates it (root's would be
/// left behind in that folder, and on a root-squashed export root may not create it at all).
fn open_lock(path: &Path) -> std::io::Result<fs::File> {
	let dir = fsx::parent(path);
	if crate::who::is_root() && !path.exists() {
		if let Some(owner) = crate::tree::owner_name(dir).filter(|o| o != "root") {
			let p = path.to_path_buf();
			let _ = crate::actor::run_as_answer(&owner, dir, || {
				fs::OpenOptions::new().create(true).append(true).open(&p)?;
				Ok(String::new())
			});
		}
	}
	match fs::OpenOptions::new().create(true).append(true).open(path) {
		Err(err) if err.kind() == std::io::ErrorKind::PermissionDenied => fs::File::open(path),
		other => other,
	}
}

/// Keep a copy of the file that is about to be replaced: same mode, five newest kept.
fn backup(config: &Path) -> Result<PathBuf> {
	let dir = fsx::parent(config);
	let stamp = crate::svc::utc_now().replace([':', '-'], "");
	let dest = dir.join(format!("config.toml.bak-{stamp}-{}", std::process::id()));
	let bytes = fs::read(config)?;
	let mode = fs::metadata(config)?.mode() & 0o7777;
	fsx::write_atomic(&dest, &bytes, mode)?;
	let mut old: Vec<PathBuf> = fs::read_dir(dir)?
		.flatten()
		.map(|e| e.path())
		.filter(|p| {
			p.file_name()
				.is_some_and(|n| n.to_string_lossy().starts_with("config.toml.bak-"))
		})
		.collect();
	old.sort();
	while old.len() > 5 {
		let _ = fs::remove_file(old.remove(0));
	}
	Ok(dest)
}

/// Put a changed document in place: checked, backed up, written whole.
/// Run as root, the backup and the new file are written as the owner of the folder that holds
/// config.toml: written by root they would become root's (and the website could no longer read
/// a 640 config.toml), and on a root-squashed export root could not write them at all.
fn commit(tree: &Tree, doc: &Doc) -> Result<()> {
	let config = target(tree)?;
	doc.enforce_rules()?;
	let mode = fs::metadata(&config)?.mode() & 0o7777;
	let text = doc.render();
	let saved = crate::who::as_owner(tree, || {
		let saved = backup(&config)?;
		fsx::write_atomic(&config, text.as_bytes(), mode)
			.with_context(|| format!("could not write {}", config.display()))?;
		Ok(saved.to_string_lossy().into_owned())
	})?;
	ui::detail(&format!("Saved a config backup at {saved}"), false);
	if doc.has_secret() && mode & 0o004 != 0 {
		ui::warn(&format!(
			"{} contains a secret and is readable by everyone. Restrict it with: chmod 640 {}",
			config.display(),
			config.display()
		));
	}
	Ok(())
}

fn restart_note(restart: bool, here: &Path) -> Result<u8> {
	if restart {
		ui::say("Restarting nextPYP.");
		return crate::site::restart(here);
	}
	ui::say("restart required: nextpyp restart");
	Ok(exit::OK)
}

pub fn run(here: &Path, command: Command) -> Result<u8> {
	let tree = Tree::open(here)?;
	let config = target(&tree)?;
	let read = || -> Result<Doc> {
		Ok(Doc::parse(&fs::read_to_string(&config).with_context(|| {
			format!("could not read {}", config.display())
		})?))
	};
	match command {
		Command::Show => {
			let doc = read()?;
			println!("{}", config.display());
			println!("# Settings that are not set use the website's default.");
			for (key, kind, about) in SCHEMA {
				let raw = doc.get(key)?;
				let shown = match &raw {
					None => "(default)".to_string(),
					Some(_) if is_secret(key) => "(secret)".to_string(),
					Some(v) => v.clone(),
				};
				println!(
					"{key}\t{}\t{}\t{shown}\t{about}",
					kind.name(),
					if raw.is_some() { "set" } else { "" }
				);
			}
			Ok(exit::OK)
		}
		Command::Get(key) => {
			let doc = read()?;
			match doc.get(&key)? {
				None => Err(problem(
					exit::USAGE,
					format!("{key} is not set."),
					"The website uses its default for it.",
					"Run: nextpyp config show",
				)),
				Some(_) if is_secret(&key) => {
					println!("(secret)");
					Ok(exit::OK)
				}
				Some(raw) => {
					println!("{raw}");
					Ok(exit::OK)
				}
			}
		}
		Command::Set { key, value, restart } => {
			let _lock = lock(&config)?;
			let mut doc = read()?;
			doc.set(&key, &value)?;
			commit(&tree, &doc)?;
			restart_note(restart, &tree.here)
		}
		Command::Add(key, value) => {
			let _lock = lock(&config)?;
			let mut doc = read()?;
			doc.array_edit(&key, &value, false)?;
			commit(&tree, &doc)?;
			restart_note(false, &tree.here)
		}
		Command::Remove(key, value) => {
			let _lock = lock(&config)?;
			let mut doc = read()?;
			doc.array_edit(&key, &value, true)?;
			commit(&tree, &doc)?;
			restart_note(false, &tree.here)
		}
		Command::Unset(key) => {
			let _lock = lock(&config)?;
			let mut doc = read()?;
			doc.unset(&key)?;
			commit(&tree, &doc)?;
			restart_note(false, &tree.here)
		}
		Command::Validate => {
			let problems = read()?.validate();
			if problems.is_empty() {
				println!("configuration is valid");
				return Ok(exit::OK);
			}
			for p in &problems {
				ui::warn(p);
			}
			Ok(exit::USAGE)
		}
		Command::Edit => edit(&tree, &config),
		Command::Diff => {
			let pending = tree.local.look().join("pending/config.toml");
			let Ok(text) = fs::read_to_string(&pending) else {
				println!("No pending configuration.");
				return Ok(exit::OK);
			};
			let changes = pending_changes(&read()?, &text)?;
			if changes.is_empty() {
				println!("The pending configuration changes nothing.");
			}
			for (key, before, after) in changes {
				println!("{key}: {before} -> {after}");
			}
			Ok(exit::OK)
		}
		Command::Configure => configure(&tree),
		Command::Apply => apply(&tree, &config),
		Command::Migrate(rules) => migrate(&tree, &config, rules),
	}
}

fn edit(tree: &Tree, config: &Path) -> Result<u8> {
	let _lock = lock(config)?;
	let editor = std::env::var("EDITOR")
		.ok()
		.filter(|e| !e.is_empty())
		.unwrap_or_else(|| "vi".to_string());
	let copy = fsx::parent(config).join(format!(".config.edit.{}", std::process::id()));
	fs::copy(config, &copy)?;
	let result = (|| -> Result<u8> {
		loop {
			let status = std::process::Command::new("sh")
				.arg("-c")
				.arg(format!("{editor} \"$1\""))
				.arg("sh")
				.arg(&copy)
				.status()
				.with_context(|| format!("could not start the editor {editor}"))?;
			if !status.success() {
				return Err(problem(
					exit::USAGE,
					"The editor did not finish.",
					"Nothing was installed.",
					"Run nextpyp config edit again.",
				));
			}
			let doc = Doc::parse(&fs::read_to_string(&copy)?);
			let problems = doc.validate();
			if problems.is_empty() {
				commit(tree, &doc)?;
				ui::say("restart required: nextpyp restart");
				return Ok(exit::OK);
			}
			for p in &problems {
				ui::warn(p);
			}
			if !std::io::stdin().is_terminal() {
				return Ok(exit::USAGE);
			}
			ui::warn("That edit is not valid. The editor will reopen.");
		}
	})();
	let _ = fs::remove_file(&copy);
	result
}

/// One line of a pending file. The Setup tab saves an empty limit to mean no limit, which
/// removes the key.
fn set_pending(doc: &mut Doc, key: &str, value: &str) -> Result<()> {
	if value.trim().is_empty() && int_minimum(key).is_some() {
		if doc.get(key)?.is_some() {
			doc.unset(key)?;
		}
		return Ok(());
	}
	doc.set(key, value)
}

/// What a pending file would change: (key, value now, value after). Secrets are named, and
/// their values hidden.
fn pending_changes(live: &Doc, pending: &str) -> Result<Vec<(String, String, String)>> {
	let mut after = live.clone();
	let mut out = Vec::new();
	for line in pending.lines() {
		let Some(key) = line_key(line) else {
			continue;
		};
		let value = unquote(strip_comment(line.split_once('=').map(|(_, v)| v).unwrap_or("")));
		let before = live.get(key)?.unwrap_or_else(|| "(default)".to_string());
		set_pending(&mut after, key, &value)?;
		let now = after.get(key)?.unwrap_or_else(|| "(default)".to_string());
		if before == now {
			continue;
		}
		if is_secret(key) {
			out.push((
				key.to_string(),
				"(secret)".to_string(),
				"(secret, changed)".to_string(),
			));
		} else {
			out.push((key.to_string(), before, now));
		}
	}
	Ok(out)
}

/// `nextpyp configure`: the three questions people most often want to answer again. The
/// answers go to the pending file, to be looked at with `config diff` and applied with
/// `config apply`; nothing is reinstalled.
fn configure(tree: &Tree) -> Result<u8> {
	let live = Doc::parse(&fs::read_to_string(target(tree)?)?);
	let mut p = crate::wizard::Prompter::new(false);
	ui::say("This updates the pending configuration. It does not reinstall nextPYP.");
	let current_binds = live
		.get("pyp.binds")?
		.map(|raw| parse_array(&raw).join(":"))
		.unwrap_or_default();
	let binds = p.ask_valid(
		"pyp.binds",
		"Data folders, separated by colons (blank for none)",
		&current_binds,
		|a| {
			crate::check::binds(a).map(|list| {
				list.iter()
					.map(|b| b.display().to_string())
					.collect::<Vec<_>>()
					.join(":")
			})
		},
	)?;
	let open_now = live
		.get("web.host")?
		.is_some_and(|h| matches!(unquote(&h).as_str(), "0.0.0.0" | "::"));
	let remote = p.yes_no("Let other computers on this network connect?", open_now)?;
	let current_auth = live
		.get("web.auth")?
		.map(|a| unquote(&a))
		.unwrap_or_else(|| "login".to_string());
	let auth = p.ask_valid(
		"web.auth",
		"Authentication (none, login, reverse-proxy)",
		&current_auth,
		|a| crate::check::one_of(a, &["none", "login", "reverse-proxy"], "web.auth"),
	)?;
	if remote && auth == "none" {
		return Err(problem(
			exit::REFUSED,
			"Remote access without a login is refused.",
			"The website would be open to the whole network with nobody asked who they are.",
			"Choose login, or keep the website on this computer.",
		));
	}
	let mut text = format!(
		"# user = {}\n# time = {}\n",
		crate::accounts::me(),
		crate::svc::utc_now()
	);
	text.push_str(&format!("pyp.binds = \"{binds}\"\n"));
	text.push_str(&format!(
		"web.host = \"{}\"\n",
		if remote { "0.0.0.0" } else { "127.0.0.1" }
	));
	text.push_str(&format!("web.auth = \"{auth}\"\n"));
	let pending = tree.local.look().join("pending/config.toml");
	// The website rewrites this file from its Setup tab, so it is written as the website's.
	crate::who::as_service_here(tree, |side| {
		let pending = side.local.join("pending/config.toml");
		fsx::ensure_dir(fsx::parent(&pending))?;
		fsx::write_atomic(&pending, text.as_bytes(), 0o640)?;
		Ok(String::new())
	})?;
	ui::say(&format!("Wrote {}.", pending.display()));
	ui::say("Look at it with: nextpyp config diff");
	ui::say("Apply it with: nextpyp config apply");
	Ok(exit::OK)
}

/// Settings saved on the website's Setup tab wait in local/pending/config.toml until an
/// administrator applies them here.
fn apply(tree: &Tree, config: &Path) -> Result<u8> {
	let pending = tree.local.look().join("pending/config.toml");
	let Ok(text) = fs::read_to_string(&pending) else {
		return Err(problem(
			exit::USAGE,
			"No pending configuration.",
			format!("Nothing is waiting in {}.", pending.display()),
			"Change a setting on the Setup tab, or run nextpyp config set.",
		));
	};
	let note = |name: &str| {
		text.lines()
			.find_map(|l| l.strip_prefix(&format!("# {name} = ")))
			.unwrap_or("unknown")
			.to_string()
	};
	ui::say(&format!(
		"Pending configuration from {} at {}.",
		note("user"),
		note("time")
	));
	let _lock = lock(config)?;
	let mut doc = Doc::parse(&fs::read_to_string(config)?);
	let mut changes = Vec::new();
	for line in text.lines() {
		let Some(key) = line_key(line) else {
			continue;
		};
		let value = unquote(strip_comment(line.split_once('=').map(|(_, v)| v).unwrap_or("")));
		if is_secret(key) {
			return Err(problem(
				exit::REFUSED,
				"A secret cannot come from the pending configuration.",
				format!("{key} is a secret."),
				format!("Set it with: nextpyp config set {key} <value>"),
			));
		}
		let before = doc.get(key)?.unwrap_or_else(|| "(default)".to_string());
		set_pending(&mut doc, key, &value)?;
		changes.push(format!(
			"  {key}: {before} -> {}",
			doc.get(key)?.unwrap_or_else(|| "(default)".to_string())
		));
	}
	if changes.is_empty() {
		ui::say("The pending file holds no settings.");
	}
	for change in &changes {
		ui::say(change);
	}
	// The pending file must go once applied: left behind, the next Setup save merges its old
	// lines back in. It is the website's file, so find out before changing anything.
	let pending_dir = fsx::parent(&pending).to_path_buf();
	if !crate::who::is_root() && !crate::check::writable(&pending_dir) {
		let owner =
			crate::tree::owner_name(&pending_dir).unwrap_or_else(|| "the website's account".to_string());
		return Err(problem(
			exit::REFUSED,
			"Nothing applied: the pending file could not be removed afterwards.",
			format!(
				"{} belongs to {owner}, and this command runs as {}.",
				pending_dir.display(),
				crate::tree::current_user()
			),
			"Run it with sudo: sudo nextpyp config apply",
		));
	}
	let yes = std::env::var("PYP_YES").is_ok_and(|v| v == "1" || v == "true");
	if std::io::stdin().is_terminal() && !yes {
		ui::say("Apply these changes? [y/N]:");
		let mut line = String::new();
		let _ = std::io::stdin().read_line(&mut line);
		if !matches!(line.trim(), "y" | "Y" | "yes" | "YES") {
			ui::say("Nothing applied.");
			return Ok(exit::OK);
		}
	}
	commit(tree, &doc)?;
	crate::who::as_service_here(tree, |side| {
		let pending = side.local.join("pending/config.toml");
		fsx::remove_file_gone(&pending).with_context(|| format!("could not remove {}", pending.display()))?;
		Ok(String::new())
	})
	.map_err(|err| {
		problem(
			exit::FAILED,
			"The configuration was applied, but the pending file is still there.",
			format!("{err:#}"),
			format!("Remove it as the website's account: {}", pending.display()),
		)
	})?;
	ui::say(&format!(
		"Applied the pending configuration and removed {}.",
		pending.display()
	));
	ui::say("restart required: nextpyp restart");
	Ok(exit::OK)
}

/// Key renames a release declares (`[[config_migrations]]` with `from` and `to` in
/// releases.toml). A migration renames; it never sets a value.
fn migrate(tree: &Tree, config: &Path, rules: Option<PathBuf>) -> Result<u8> {
	let rules = rules.unwrap_or_else(|| tree.here.join("releases.toml"));
	let Ok(text) = fs::read_to_string(&rules) else {
		println!("No config migrations.");
		return Ok(exit::OK);
	};
	if text.lines().any(|l| l.trim_start().starts_with("value")) && text.contains("config_migrations") {
		return Err(problem(
			exit::REFUSED,
			"A config migration can rename a key, not set a value.",
			format!("{} has a value line.", rules.display()),
			"Remove the value line.",
		));
	}
	let mut pairs: Vec<(String, String)> = Vec::new();
	let mut current: (Option<String>, Option<String>) = (None, None);
	let mut inside = false;
	for line in text.lines() {
		let s = line.trim();
		if s.starts_with("[[") {
			if let (Some(from), Some(to)) = current.clone() {
				pairs.push((from, to));
			}
			current = (None, None);
			inside = s.contains("config_migrations");
			continue;
		}
		if !inside {
			continue;
		}
		if let Some((k, v)) = s.split_once('=') {
			match k.trim() {
				"from" => current.0 = Some(unquote(v)),
				"to" => current.1 = Some(unquote(v)),
				_ => {}
			}
		}
	}
	if let (Some(from), Some(to)) = current {
		pairs.push((from, to));
	}
	if pairs.is_empty() {
		println!("No config migrations.");
		return Ok(exit::OK);
	}
	let _lock = lock(config)?;
	let mut doc = Doc::parse(&fs::read_to_string(config)?);
	let mut changed = false;
	for (from, to) in pairs {
		let Some(raw) = doc.get(&from)? else {
			println!("{from} is absent");
			continue;
		};
		if doc.get(&to)?.is_some() {
			return Err(problem(
				exit::REFUSED,
				format!("{to} is already set, so {from} was not renamed."),
				"Both the old and the new name are in the file.",
				format!("Remove one with: nextpyp config unset {from}"),
			));
		}
		doc.unset(&from)?;
		doc.put(&to, &raw)?;
		println!("renamed {from} -> {to}");
		changed = true;
	}
	if changed {
		commit(tree, &doc)?;
	}
	Ok(exit::OK)
}

/// For the doctor: a file with a secret that everyone may read, and backups more open than
/// the file they are a backup of.
pub fn mode_problems(config: &Path) -> Vec<String> {
	let mut problems = Vec::new();
	let Ok(meta) = fs::metadata(config) else {
		return problems;
	};
	let mode = meta.mode() & 0o7777;
	if let Ok(text) = fs::read_to_string(config) {
		if Doc::parse(&text).has_secret() && mode & 0o004 != 0 {
			problems.push(format!(
				"{} contains a secret and is readable by everyone. Restrict it with: chmod 640 {}",
				config.display(),
				config.display()
			));
		}
	}
	if let Ok(entries) = fs::read_dir(fsx::parent(config)) {
		for entry in entries.flatten() {
			let name = entry.file_name().to_string_lossy().into_owned();
			if !name.starts_with("config.toml.bak-") {
				continue;
			}
			if let Ok(m) = entry.metadata() {
				let bmode = m.mode() & 0o7777;
				if bmode & !mode != 0 {
					problems.push(format!(
						"{} is mode {bmode:o}, but {} is mode {mode:o}. Match it with: chmod {mode:o} {}",
						entry.path().display(),
						config.display(),
						entry.path().display()
					));
				}
			}
		}
	}
	problems
}

#[cfg(test)]
mod tests {
	use super::*;

	const SAMPLE: &str = "[pyp]\n\n# fast storage\nscratch = '/scratch'  # on every node\nbinds = []\n\n\n[web]\n\nlocalDir = '/data/local'\nauth = \"none\"\n";

	#[test]
	fn a_value_is_replaced_in_place_and_comments_stay() {
		let mut doc = Doc::parse(SAMPLE);
		doc.set("pyp.scratch", "/fast/scratch").unwrap();
		doc.set("web.auth", "login").unwrap();
		let text = doc.render();
		assert!(
			text.contains("scratch = '/fast/scratch' # on every node\n"),
			"{text}"
		);
		assert!(text.contains("# fast storage\n"));
		assert!(text.contains("auth = \"login\"\n"));
		assert!(text.contains("localDir = '/data/local'\n"));
		assert_eq!(doc.get("pyp.scratch").unwrap().unwrap(), "'/fast/scratch'");
	}

	#[test]
	fn a_folder_the_installer_decides_is_written_without_being_a_setting() {
		let mut doc = Doc::parse("[web]\nport = 8080\n\n[pyp]\nscratch = '/s'\n");
		assert!(doc.set("web.sharedExecDir", "/x").is_err());
		doc.put_path("web.sharedExecDir", Path::new("/data/sharedExec"))
			.unwrap();
		let text = doc.render();
		assert!(
			text.contains("port = 8080\nsharedExecDir = '/data/sharedExec'\n"),
			"{text}"
		);
		assert_eq!(
			doc.get("web.sharedExecDir").unwrap().unwrap(),
			"'/data/sharedExec'"
		);
	}

	#[test]
	fn a_new_key_joins_its_section_and_a_new_section_is_appended() {
		let mut doc = Doc::parse(SAMPLE);
		doc.set("web.port", "9090").unwrap();
		doc.set("slurm.host", "login01").unwrap();
		let text = doc.render();
		let web = text.find("[web]").unwrap();
		let port = text.find("port = 9090").unwrap();
		let slurm = text.find("[slurm]").unwrap();
		assert!(web < port && port < slurm, "{text}");
		assert!(text.ends_with("[slurm]\nhost = 'login01'\n"));
		// The [pyp] section was not touched by a key of [web].
		assert!(
			text.starts_with("[pyp]\n\n# fast storage\nscratch = '/scratch'  # on every node\nbinds = []\n")
		);
	}

	#[test]
	fn values_are_checked_before_anything_changes() {
		let mut doc = Doc::parse(SAMPLE);
		let before = doc.clone();
		for (key, value) in [
			("web.port", "eighty"),
			("web.auth", "maybe"),
			("web.updateCheck", "yes"),
			("pyp.scratch", "relative"),
			("pyp.binds", "/data:/etc"),
			("web.auht", "login"),
			("nosection", "x"),
		] {
			assert!(doc.set(key, value).is_err(), "{key}={value}");
		}
		assert_eq!(doc, before);
		let err = doc.set("web.auht", "login").unwrap_err();
		assert!(
			err.downcast_ref::<Failure>().unwrap().why.contains("web.auth"),
			"a near miss is suggested"
		);
	}

	#[test]
	fn resource_limits_are_settable_and_checked() {
		let mut doc = Doc::parse(SAMPLE);
		doc.set("web.maxProjectsPerUser", "1").unwrap();
		doc.set("web.allowParallelJobRuns", "false").unwrap();
		doc.set("web.maxCpusPerJob", "64").unwrap();
		doc.set("web.maxGpusPerJob", "0").unwrap();
		doc.set("web.maxCpusPerGpu", "12").unwrap();
		doc.set("web.maxMemoryGiBPerCpu", "8").unwrap();
		let text = doc.render();
		assert!(text.contains("maxCpusPerJob = 64\n"), "{text}");
		assert!(text.contains("maxGpusPerJob = 0\n"), "{text}");
		assert!(text.contains("allowParallelJobRuns = false\n"), "{text}");

		let before = doc.clone();
		for (key, value) in [
			("web.maxCpusPerJob", "lots"),
			("web.maxCpusPerJob", "0"),
			("web.maxGpusPerJob", "-1"),
			("web.maxCpusPerGpu", "0"),
			("web.maxMemoryGiBPerCpu", "0"),
			("web.maxProjectsPerUser", "0"),
			("web.allowParallelJobRuns", "no"),
		] {
			assert!(doc.set(key, value).is_err(), "{key}={value}");
		}
		assert_eq!(doc, before);
		let err = doc.set("web.maxCpusPerJob", "0").unwrap_err();
		assert!(
			err.downcast_ref::<Failure>().unwrap().what.contains("at least 1"),
			"the minimum is named"
		);
	}

	#[test]
	fn a_pending_empty_limit_removes_it() {
		let mut live = Doc::parse(SAMPLE);
		live.set("web.maxCpusPerJob", "64").unwrap();
		let pending =
			"# user = admin\nweb.maxCpusPerJob = \"\"\nweb.maxGpusPerJob = \"2\"\nweb.maxCpusPerGpu = \"\"\n";
		let changes = pending_changes(&live, pending).unwrap();
		assert_eq!(
			changes,
			vec![
				(
					"web.maxCpusPerJob".to_string(),
					"64".to_string(),
					"(default)".to_string()
				),
				(
					"web.maxGpusPerJob".to_string(),
					"(default)".to_string(),
					"2".to_string()
				),
			],
			"an empty limit that is already unset changes nothing"
		);
		let mut doc = live.clone();
		set_pending(&mut doc, "web.maxCpusPerJob", "").unwrap();
		assert_eq!(doc.get("web.maxCpusPerJob").unwrap(), None);
		assert!(set_pending(&mut doc, "web.maxGpusPerJob", "lots").is_err());
	}

	#[test]
	fn lists_are_added_to_and_removed_from() {
		let mut doc = Doc::parse(SAMPLE);
		doc.array_edit("pyp.binds", "/data/a", false).unwrap();
		doc.array_edit("pyp.binds", "/data/b", false).unwrap();
		doc.array_edit("pyp.binds", "/data/a", false).unwrap();
		assert_eq!(doc.get("pyp.binds").unwrap().unwrap(), "[ '/data/a', '/data/b' ]");
		doc.array_edit("pyp.binds", "/data/a", true).unwrap();
		assert_eq!(doc.get("pyp.binds").unwrap().unwrap(), "[ '/data/b' ]");
		assert!(doc.array_edit("pyp.binds", "/data/zz", true).is_err());
		assert!(doc.array_edit("pyp.binds", "/etc", false).is_err());
		assert!(doc.array_edit("pyp.binds", "relative", false).is_err());
		assert!(doc.array_edit("web.auth", "x", false).is_err());
		doc.set("pyp.binds", "/data/x:/data/y").unwrap();
		assert_eq!(
			parse_array(&doc.get("pyp.binds").unwrap().unwrap()),
			vec!["/data/x", "/data/y"]
		);
		assert_eq!(parse_array("[ \"a,b\", 'c' ]"), vec!["a,b", "c"]);
	}

	#[test]
	fn a_file_is_validated_as_a_whole() {
		assert!(Doc::parse(SAMPLE).validate().is_empty());
		let bad = "[web]\nauth = \"reverse-proxy\"\nhost = '0.0.0.0'\nprot = 8080\nport = 'x'\n[pyp]\nbinds = ['/etc']\n[slurm.login.a]\nanything = 1\n";
		let problems = Doc::parse(bad).validate();
		let all = problems.join("\n");
		assert!(
			all.contains("unknown key web.prot. Did you mean: web.port"),
			"{all}"
		);
		assert!(all.contains("web.port must be an integer"), "{all}");
		assert!(all.contains("/etc is not allowed as a data folder"), "{all}");
		assert!(all.contains("must bind 127.0.0.1"), "{all}");
		assert!(!all.contains("anything"));
	}

	#[test]
	fn secrets_are_recognised_and_comments_are_split_outside_quotes() {
		assert!(is_secret("web.sendmail"));
		assert!(is_secret("web.smtpPassword"));
		assert!(!is_secret("web.minPasswordLength"));
		assert!(!is_secret("web.auth"));
		assert_eq!(strip_comment(" 'a # b' # c").trim(), "'a # b'");
		assert!(Doc::parse("[web]\nsendmail = 'x'\n").has_secret());
		assert!(!Doc::parse(SAMPLE).has_secret());
		let mut doc = Doc::parse(SAMPLE);
		assert!(doc.unset("web.port").is_err());
		doc.unset("web.auth").unwrap();
		assert!(doc.get("web.auth").unwrap().is_none());
	}
}
