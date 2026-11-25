//! Every wait and retry interval in one place.
//!
//! No other module holds a literal duration. Tests shorten them through a
//! caller-owned file named by `NP_TIMINGS` (lines of `name=milliseconds`), so
//! a stalled download or a slow start can be exercised in milliseconds.

use std::collections::HashMap;
use std::fs;
use std::sync::OnceLock;
use std::time::Duration;

use anyhow::{Context, Result};

use crate::failure::{exit, Failure};
use crate::hooks;

pub const TIMINGS_VAR: &str = "NP_TIMINGS";

/// A named interval. The name is what a timings file and `__introspect` use.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Timing {
	/// Between redraws of the status line on a terminal.
	StatusRedraw,
	/// Between progress lines when there is no terminal.
	PlainProgress,
	/// Between polls of a fault-plan pause file.
	FaultPausePoll,
	/// How long a download may make no progress before it is restarted.
	DownloadStall,
	/// Base delay between download attempts.
	DownloadRetry,
	/// Between health probes of the website.
	HealthPoll,
	/// How long the website may take to answer after a start.
	HealthLimit,
	/// How long a stop may take before the site is declared stuck.
	StopLimit,
	/// Between checks for running jobs while draining.
	JobPoll,
}

const TABLE: &[(Timing, &str, u64)] = &[
	(Timing::StatusRedraw, "status-redraw", 200),
	(Timing::PlainProgress, "plain-progress", 30_000),
	(Timing::FaultPausePoll, "fault-pause-poll", 20),
	(Timing::DownloadStall, "download-stall", 120_000),
	(Timing::DownloadRetry, "download-retry", 15_000),
	(Timing::HealthPoll, "health-poll", 1_000),
	(Timing::HealthLimit, "health-limit", 600_000),
	(Timing::StopLimit, "stop-limit", 180_000),
	(Timing::JobPoll, "job-poll", 60_000),
];

/// Overrides from the timings file. Empty until `load` has run.
static LOADED: OnceLock<HashMap<String, u64>> = OnceLock::new();

/// Read the timings file once. Call this at start-up, so a bad file stops the
/// program before it does anything.
pub fn load() -> Result<()> {
	let table = match hooks::trusted_file(TIMINGS_VAR)? {
		None => HashMap::new(),
		Some(path) => {
			let text = fs::read_to_string(&path).with_context(|| format!("reading {}", path.display()))?;
			parse(&text)?
		}
	};
	// A second call keeps the first result.
	let _ = LOADED.set(table);
	Ok(())
}

fn parse(text: &str) -> Result<HashMap<String, u64>> {
	let mut table = HashMap::new();
	for (number, line) in text.lines().enumerate() {
		let line = line.trim();
		if line.is_empty() || line.starts_with('#') {
			continue;
		}
		let bad = |why: &str| {
			Failure::new(
				exit::USAGE,
				format!("{TIMINGS_VAR}: line {} is not valid.", number + 1),
				format!("{why}: {line}"),
				"Each line is name=milliseconds, with a name from nextpyp __introspect.",
			)
		};
		let (name, value) = line.split_once('=').ok_or_else(|| bad("No '=' in the line"))?;
		let name = name.trim();
		if !TABLE.iter().any(|(_, known, _)| *known == name) {
			return Err(bad("Unknown timing name").into());
		}
		let millis: u64 = value
			.trim()
			.parse()
			.map_err(|_| bad("The value is not a whole number"))?;
		table.insert(name.to_string(), millis);
	}
	Ok(table)
}

fn entry(timing: Timing) -> (&'static str, u64) {
	let (_, name, default) = TABLE
		.iter()
		.find(|(known, _, _)| *known == timing)
		.expect("every Timing has a table entry");
	(name, *default)
}

/// The interval to use: the override when the timings file has one.
pub fn get(timing: Timing) -> Duration {
	let (name, default) = entry(timing);
	let millis = LOADED
		.get()
		.and_then(|table| table.get(name).copied())
		.unwrap_or(default);
	Duration::from_millis(millis)
}

/// Every interval with the value in effect, in table order.
pub fn table() -> Vec<(&'static str, Duration)> {
	TABLE
		.iter()
		.map(|(timing, name, _)| (*name, get(*timing)))
		.collect()
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn defaults_apply_when_nothing_is_loaded() {
		assert_eq!(get(Timing::HealthPoll), Duration::from_millis(1_000));
		assert_eq!(table().len(), TABLE.len());
	}

	#[test]
	fn a_file_overrides_named_timings() {
		let table = parse("# faster\nhealth-poll = 5\n\ndownload-stall=40\n").unwrap();
		assert_eq!(table.get("health-poll"), Some(&5));
		assert_eq!(table.get("download-stall"), Some(&40));
		assert_eq!(table.len(), 2);
	}

	#[test]
	fn unknown_names_and_bad_values_are_errors() {
		for text in [
			"no-such-timing=5",
			"health-poll=fast",
			"health-poll",
			"health-poll=-1",
		] {
			let err = parse(text).unwrap_err();
			assert_eq!(err.downcast_ref::<Failure>().unwrap().code, exit::USAGE, "{text}");
		}
	}

	#[test]
	fn names_are_unique_and_every_timing_is_listed() {
		for (i, (_, name, _)) in TABLE.iter().enumerate() {
			assert!(
				!TABLE[..i].iter().any(|(_, other, _)| other == name),
				"{name} appears twice"
			);
		}
		for timing in [
			Timing::StatusRedraw,
			Timing::PlainProgress,
			Timing::FaultPausePoll,
			Timing::DownloadStall,
			Timing::DownloadRetry,
			Timing::HealthPoll,
			Timing::HealthLimit,
			Timing::StopLimit,
			Timing::JobPoll,
		] {
			let _ = entry(timing);
		}
	}
}
