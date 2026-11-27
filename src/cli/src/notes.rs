//! Release notes, shown before an upgrade asks to go ahead, and version ordering.
//!
//! `releases.toml` is a list of `[[release]]` blocks with `version`, `summary`, `breaking` and
//! `before_upgrade`. It is only text from a server: control characters are removed and each
//! line is cut to 500 characters before it is printed.

use std::cmp::Ordering;
use std::fs;
use std::io::IsTerminal;
use std::path::Path;

use anyhow::Result;

use crate::failure::{exit, Failure};
use crate::tree::Tree;
use crate::ui;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Note {
	pub version: String,
	pub summary: String,
	pub breaking: bool,
	pub before: String,
}

fn clean(text: &str) -> String {
	text.chars().filter(|c| !c.is_control()).take(500).collect()
}

pub fn parse(text: &str) -> Vec<Note> {
	let mut notes = Vec::new();
	let mut current: Option<Note> = None;
	for raw in text.lines() {
		let line = raw.trim();
		if line == "[[release]]" {
			if let Some(note) = current.take() {
				notes.push(note);
			}
			current = Some(Note::default());
			continue;
		}
		if line.is_empty() || line.starts_with('#') {
			continue;
		}
		let (Some(note), Some((key, value))) = (current.as_mut(), line.split_once('=')) else {
			continue;
		};
		let value = clean(&crate::tree::unquote(value.trim()));
		match key.trim() {
			"version" => note.version = value,
			"summary" => note.summary = value,
			"breaking" => note.breaking = matches!(value.as_str(), "true" | "True" | "TRUE"),
			"before_upgrade" => note.before = value,
			_ => {}
		}
	}
	if let Some(note) = current {
		notes.push(note);
	}
	notes.retain(|n| !n.version.is_empty());
	notes
}

/// Order versions the way `sort -V` does: runs of digits compare as numbers. An unknown or
/// empty version is older than any known one.
pub fn version_cmp(a: &str, b: &str) -> Ordering {
	let known = |v: &str| !(v.is_empty() || v.starts_with("unknown-"));
	match (known(a), known(b)) {
		(false, true) => return Ordering::Less,
		(true, false) => return Ordering::Greater,
		_ => {}
	}
	fn chunks(v: &str) -> Vec<(bool, &str)> {
		let mut out = Vec::new();
		let mut start = 0;
		let bytes = v.as_bytes();
		while start < bytes.len() {
			let digit = bytes[start].is_ascii_digit();
			let mut end = start;
			while end < bytes.len() && bytes[end].is_ascii_digit() == digit {
				end += 1;
			}
			out.push((digit, &v[start..end]));
			start = end;
		}
		out
	}
	let (ca, cb) = (chunks(a), chunks(b));
	for (x, y) in ca.iter().zip(cb.iter()) {
		let ord = match (x.0, y.0) {
			(true, true) => {
				let (nx, ny) = (x.1.trim_start_matches('0'), y.1.trim_start_matches('0'));
				nx.len().cmp(&ny.len()).then_with(|| nx.cmp(ny))
			}
			_ => x.1.cmp(y.1),
		};
		if ord != Ordering::Equal {
			return ord;
		}
	}
	ca.len().cmp(&cb.len())
}

/// The notes between the installed version (exclusive) and the target (inclusive).
pub fn in_range<'a>(notes: &'a [Note], current: &str, target: &str) -> Vec<&'a Note> {
	notes
		.iter()
		.filter(|n| {
			if version_cmp(&n.version, target) == Ordering::Greater {
				return false;
			}
			if current.is_empty() {
				n.version == target
			} else {
				version_cmp(&n.version, current) == Ordering::Greater
			}
		})
		.collect()
}

/// The notes list: beside an offline release, else from the server, else the copy an earlier
/// install left. Notes are information; failing to get them never stops an upgrade.
fn find(tree: &Tree) -> Option<String> {
	if let Some(dist) = std::env::var_os("PYP_DIST") {
		if let Ok(text) = fs::read_to_string(Path::new(&dist).join("releases.toml")) {
			return Some(text);
		}
	} else {
		let url = std::env::var("PYP_NOTES_URL").unwrap_or_else(|_| {
			let base = std::env::var("PYP_MIRROR")
				.or_else(|_| std::env::var("PYP_WWW"))
				.unwrap_or_else(|_| crate::release::DEFAULT_WWW.to_string());
			format!("{}/releases.toml", base.trim_end_matches('/'))
		});
		if let Ok(client) = crate::net::Client::detect() {
			if let Ok(Some(bytes)) = client.get_small(&url) {
				if let Ok(text) = String::from_utf8(bytes) {
					return Some(text);
				}
			}
		}
	}
	fs::read_to_string(tree.here.join("releases.toml")).ok()
}

/// Print the notes for this upgrade. A breaking change must be accepted: with --yes, or by a
/// person at the terminal.
pub fn show(tree: &Tree, target: &str, yes: bool) -> Result<()> {
	let Some(text) = find(tree) else {
		ui::say("No release notes were found for this upgrade.");
		return Ok(());
	};
	let notes = parse(&text);
	let shown = in_range(&notes, tree.version(), target);
	if shown.is_empty() {
		ui::say(&format!(
			"No release notes for the versions between {} and {target}.",
			if tree.version().is_empty() {
				"nothing"
			} else {
				tree.version()
			}
		));
		return Ok(());
	}
	let mut breaking = false;
	for note in &shown {
		ui::say(&format!("Release {}: {}", note.version, note.summary));
		if note.breaking {
			ui::say("  Breaking change.");
			breaking = true;
		}
		if !note.before.is_empty() {
			ui::say(&format!("  Before upgrading: {}", note.before));
		}
	}
	if !breaking {
		return Ok(());
	}
	if yes {
		ui::say("Continuing past a breaking change because --yes was given.");
		return Ok(());
	}
	if !std::io::stdin().is_terminal() {
		return Err(Failure::new(
			exit::REFUSED,
			"This upgrade includes a breaking change.",
			"There is no terminal to confirm it.",
			"Read the note above, then re-run with --yes.",
		)
		.into());
	}
	ui::prompt("This upgrade includes a breaking change. Continue? [y/N]", true);
	let mut line = String::new();
	let _ = std::io::stdin().read_line(&mut line);
	if !matches!(line.trim(), "y" | "Y") {
		return Err(Failure::new(
			exit::REFUSED,
			"The upgrade was cancelled.",
			"A breaking change was not accepted.",
			"Re-run when you are ready to continue.",
		)
		.into());
	}
	Ok(())
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn versions_order_like_sort_v() {
		use Ordering::*;
		assert_eq!(version_cmp("0.7.4", "0.7.10"), Less);
		assert_eq!(version_cmp("0.10.0", "0.9.9"), Greater);
		assert_eq!(version_cmp("1.0.0", "1.0.0"), Equal);
		assert_eq!(version_cmp("1.0", "1.0.1"), Less);
		assert_eq!(version_cmp("", "0.1"), Less);
		assert_eq!(version_cmp("unknown-20260101", "0.1"), Less);
		assert_eq!(version_cmp("test", "test"), Equal);
	}

	#[test]
	fn notes_are_parsed_cleaned_and_filtered() {
		let text = "# notes\n[[release]]\nversion = \"1.1.0\"\nsummary = \"Needs a manual step\"\nbreaking = true\nbefore_upgrade = \"Read the page\"\n\n[[release]]\nversion = \"1.2.0\"\nsummary = \"The target \\u001b[31m\x1b[31mred\"\n[[release]]\nversion = \"2.0.0\"\nsummary = \"Later\"\n";
		let notes = parse(text);
		assert_eq!(notes.len(), 3);
		assert!(notes[0].breaking);
		assert!(!notes[1].summary.contains('\x1b'));
		let shown = in_range(&notes, "1.0.0", "1.2.0");
		assert_eq!(
			shown.iter().map(|n| n.version.as_str()).collect::<Vec<_>>(),
			vec!["1.1.0", "1.2.0"]
		);
		// With nothing installed, only the target's own note is shown.
		assert_eq!(in_range(&notes, "", "1.2.0").len(), 1);
		assert_eq!(in_range(&notes, "1.2.0", "1.2.0").len(), 0);
	}
}
