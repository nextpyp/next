//! Errors a person is meant to read, and the exit codes scripts rely on.

use std::fmt;

/// Exit codes. They match the shell installer (run/lib/nextpyp-ops.sh), so a
/// script that checks one keeps working.
// The whole contract is written down here. The skeleton uses a few of them and
// the commands of later milestones use the rest.
#[allow(dead_code)]
pub mod exit {
	pub const OK: u8 = 0;
	pub const FAILED: u8 = 1;
	pub const USAGE: u8 = 2;
	pub const PREFLIGHT: u8 = 3;
	pub const DOWNLOAD: u8 = 4;
	pub const VERIFY: u8 = 5;
	pub const ACTIVATE: u8 = 6;
	pub const HEALTH: u8 = 7;
	pub const REFUSED: u8 = 8;
	pub const INTERRUPTED: u8 = 130;
}

pub const DOCS: &str = "https://nextpyp.app/docs/start/upgrade.html";
pub const INSTALL_DOCS: &str = "https://nextpyp.app/docs/start/install-web.html";

static PAGE: std::sync::OnceLock<&'static str> = std::sync::OnceLock::new();

/// The documentation page printed under an error of this command (set once, at its start).
pub fn set_docs(url: &'static str) {
	let _ = PAGE.set(url);
}

pub fn docs() -> &'static str {
	PAGE.get().copied().unwrap_or(DOCS)
}

/// What happened, why, and what to do about it.
#[derive(Debug)]
pub struct Failure {
	pub code: u8,
	pub what: String,
	pub why: String,
	pub fix: String,
}

impl Failure {
	pub fn new(code: u8, what: impl Into<String>, why: impl Into<String>, fix: impl Into<String>) -> Self {
		Self {
			code,
			what: what.into(),
			why: why.into(),
			fix: fix.into(),
		}
	}
}

impl fmt::Display for Failure {
	fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
		write!(f, "{}", self.what)
	}
}

impl std::error::Error for Failure {}

/// Print an error in the three-line form and return the exit code for it.
/// An error that is not a `Failure` is an internal one: every cause is shown.
pub fn report(err: &anyhow::Error) -> u8 {
	if let Some(failure) = err.downcast_ref::<Failure>() {
		eprintln!("ERROR: {}", failure.what);
		eprintln!("       {}", failure.why);
		eprintln!("       {}", failure.fix);
		eprintln!("       {}", docs());
		return failure.code;
	}
	eprintln!("ERROR: {err}");
	for cause in err.chain().skip(1) {
		eprintln!("       caused by: {cause}");
	}
	eprintln!("       This is an internal error. Nothing else was changed by this step.");
	eprintln!("       {}", docs());
	exit::FAILED
}
