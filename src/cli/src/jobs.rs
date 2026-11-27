//! Running jobs, and what an upgrade does about them.
//!
//! The website knows its own jobs (and which container each is pinned to); when it does not
//! answer, squeue is asked for what it can see. A count that could not be obtained is
//! "unknown", never zero: zero lets an upgrade stop the website under running jobs and lets
//! prune delete a container they still use.

use std::io::IsTerminal;
use std::path::Path;
use std::time::{Duration, Instant};

use anyhow::Result;

use crate::failure::{exit, Failure};
use crate::proc;
use crate::site;
use crate::svc;
use crate::timings::{self, Timing};
use crate::tree::Tree;
use crate::ui;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Row {
	pub status: String,
	pub name: String,
	pub owner: String,
	pub container: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Seen {
	/// The website listed its jobs.
	Website(Vec<Row>),
	/// squeue counted running and pending jobs of this machine's cluster.
	Slurm(u64),
	/// Neither could be asked.
	Unknown,
}

impl Seen {
	pub fn count(&self) -> Option<u64> {
		match self {
			Seen::Website(rows) => Some(rows.len() as u64),
			Seen::Slurm(n) => Some(*n),
			Seen::Unknown => None,
		}
	}
}

/// What the website's `activejobs` printed, as rows. None when the text is not that report.
pub fn parse_active_jobs(text: &str) -> Option<Vec<Row>> {
	if text
		.lines()
		.any(|l| l.starts_with("No nextPYP jobs are running."))
	{
		return Some(Vec::new());
	}
	let summary = text.lines().find(|l| {
		let mut words = l.split_whitespace();
		words
			.next()
			.map(|w| w.chars().all(|c| c.is_ascii_digit()))
			.unwrap_or(false)
			&& words.next() == Some("nextPYP")
	})?;
	let expected: usize = summary.split_whitespace().next()?.parse().ok()?;
	let mut rows = Vec::new();
	for line in text.lines() {
		if !line.starts_with("  ") || line.trim_start().starts_with("status ") {
			continue;
		}
		let cells: Vec<&str> = line.split(" | ").map(str::trim).collect();
		if cells.len() < 4 {
			continue;
		}
		let blank = |s: &str| if s == "-" { String::new() } else { s.to_string() };
		rows.push(Row {
			status: cells[0].to_string(),
			name: blank(cells[1]),
			owner: blank(cells[2]),
			container: blank(cells[3]),
		});
	}
	// A summary whose rows did not parse still counts: the count is what matters.
	while rows.len() < expected {
		rows.push(Row {
			status: "running".to_string(),
			name: String::new(),
			owner: String::new(),
			container: String::new(),
		});
	}
	Some(rows)
}

/// Ask the website, then squeue.
pub fn look(tree: &Tree) -> Seen {
	let container = tree.here.join("nextPYP.sif");
	if container.exists() && proc::available("apptainer") && svc::answers(&tree.listen_url()) {
		if let Ok(out) = site::cli(&container, &tree.config, "activejobs") {
			if out.success() {
				if let Some(rows) = parse_active_jobs(&out.stdout_text()) {
					return Seen::Website(rows);
				}
			}
		}
	}
	if proc::available("squeue") {
		if let Ok(out) = proc::run("squeue", &["-h", "-t", "R,PD"], Duration::from_secs(20)) {
			// squeue can report an error and still exit 0; a message on stderr with nothing
			// on stdout is not "no jobs".
			if out.success() && !(out.stdout_text().trim().is_empty() && out.stderr_text().contains("error"))
			{
				return Seen::Slurm(out.stdout_text().lines().filter(|l| !l.trim().is_empty()).count() as u64);
			}
		}
	}
	Seen::Unknown
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Choice {
	Ask,
	NoWait,
	Drain,
	Wait,
}

/// "30m", "2h", "90s" or plain seconds.
pub fn parse_timeout(text: &str) -> Option<Duration> {
	let (digits, unit) = match text.chars().last()? {
		'h' => (&text[..text.len() - 1], 3600),
		'm' => (&text[..text.len() - 1], 60),
		's' => (&text[..text.len() - 1], 1),
		_ => (text, 1),
	};
	digits.parse::<u64>().ok().map(|n| Duration::from_secs(n * unit))
}

/// Containers that do not retry website calls: a job pinned to one fails when the website
/// stops under it. PYP_NO_RETRY_CONTAINERS lists their file names, comma separated.
fn lacks_retry(container: &str) -> bool {
	if container.is_empty() {
		// No pinned container: the job follows the live link.
		return true;
	}
	let base = Path::new(container)
		.file_name()
		.map(|n| n.to_string_lossy().into_owned())
		.unwrap_or_default();
	std::env::var("PYP_NO_RETRY_CONTAINERS")
		.unwrap_or_default()
		.split(',')
		.any(|item| item.trim() == base)
}

fn read_answer() -> String {
	let mut line = String::new();
	let _ = std::io::stdin().read_line(&mut line);
	line.trim().to_string()
}

fn interactive() -> bool {
	std::io::stdin().is_terminal()
}

/// Before the website is stopped: say what is running and settle what to do about it.
/// Returns true when maintenance was turned on here (so the caller turns it off again).
pub fn confirm(tree: &Tree, version: &str, choice: Choice, timeout: Option<Duration>) -> Result<bool> {
	let seen = look(tree);
	match &seen {
		Seen::Website(rows) if rows.is_empty() => {
			ui::say("No running or queued nextPYP jobs.");
			return Ok(false);
		}
		Seen::Slurm(0) => {
			ui::say("No running or queued SLURM jobs on this machine.");
			return Ok(false);
		}
		Seen::Unknown => {
			ui::say("Cannot see whether nextPYP jobs are running (the website did not answer, and squeue is not available).");
		}
		Seen::Website(rows) => {
			ui::say(&format!(
				"{} nextPYP jobs are still running or queued. They will finish on the container they started with.",
				rows.len()
			));
			for row in rows {
				ui::say(&format!(
					"  {}  {}  {}",
					row.status,
					if row.container.is_empty() {
						"the live container"
					} else {
						&row.container
					},
					row.name
				));
			}
			ui::say("The website stops for the database copy and the switch.");
		}
		Seen::Slurm(n) => {
			ui::say(&format!("{n} running or queued SLURM jobs on this machine."));
			ui::say("The website did not report its own jobs, so this is everything squeue can see.");
			ui::say("Jobs already running keep their current container. The website stops for the database copy and the switch.");
		}
	}
	let drain = |tree: &Tree| -> Result<bool> {
		let already = svc::maintenance_is_on(tree);
		if !already {
			svc::maintenance_on(tree, &format!("upgrade to {version}"))?;
			ui::say("Maintenance is on: new jobs are refused until the upgrade ends.");
		}
		Ok(!already)
	};
	match choice {
		Choice::NoWait => {
			ui::say("Continuing without waiting (--no-wait).");
			return Ok(false);
		}
		Choice::Drain => {
			let ours = drain(tree)?;
			if let Err(err) = wait(tree, timeout) {
				if ours {
					svc::maintenance_off_or_warn(tree);
				}
				return Err(err);
			}
			return Ok(ours);
		}
		Choice::Wait => {
			wait(tree, timeout)?;
			return Ok(false);
		}
		Choice::Ask => {}
	}
	if !interactive() {
		return Err(Failure::new(
			exit::REFUSED,
			"Refusing to stop the website while jobs may be running.",
			"This is not an interactive terminal, and no job choice was given.",
			"Re-run with --drain --timeout 2h, or --no-wait to upgrade now.",
		)
		.into());
	}
	let need_drain = match &seen {
		Seen::Website(rows) => rows.iter().any(|r| lacks_retry(&r.container)),
		_ => true,
	};
	let default = if need_drain { "d" } else { "p" };
	if need_drain {
		ui::say("Drain is the default: a running job uses a container that does not retry website calls, or cannot be seen.");
		ui::say("Pause new jobs and wait for running ones to finish (recommended) [d]");
		ui::say("Wait without pausing [w]");
		ui::say("Upgrade now; running jobs finish on the old version [p]");
	} else {
		ui::say("These jobs use containers that retry website calls. Upgrading now is the default.");
		ui::say("Upgrade now; running jobs finish on the old version [p]");
		ui::say("Pause new jobs and wait for running ones to finish [d]");
		ui::say("Wait without pausing [w]");
	}
	ui::prompt(&format!("Choice [{default}]:"), false);
	let answer = read_answer();
	match if answer.is_empty() {
		default
	} else {
		answer.as_str()
	} {
		"d" | "D" => {
			let ours = drain(tree)?;
			if let Err(err) = wait(tree, timeout) {
				if ours {
					svc::maintenance_off_or_warn(tree);
				}
				return Err(err);
			}
			Ok(ours)
		}
		"w" | "W" => {
			wait(tree, timeout)?;
			Ok(false)
		}
		"p" | "P" => {
			if need_drain {
				ui::say(&format!("Type {version} to upgrade now."));
				ui::prompt("Version:", false);
				if read_answer() != version {
					return Err(Failure::new(
						exit::REFUSED,
						"The version did not match.",
						"Proceed was not confirmed.",
						format!("Re-run and choose drain, or type {version} exactly."),
					)
					.into());
				}
			}
			Ok(false)
		}
		_ => Err(Failure::new(
			exit::USAGE,
			"Unrecognized choice.",
			"Expected d, w, or p.",
			"Re-run nextpyp upgrade.",
		)
		.into()),
	}
}

/// Wait until no job is left, or the time is up, or a person says to go on.
fn wait(tree: &Tree, timeout: Option<Duration>) -> Result<()> {
	let started = Instant::now();
	let mut window = started;
	let mut last_question = started;
	if timeout.is_none() && !interactive() {
		return Err(Failure::new(
			exit::REFUSED,
			"Refusing to wait for jobs with no timeout.",
			"A non-interactive upgrade must say how long it may wait.",
			"Re-run with --drain --timeout 2h, or --no-wait.",
		)
		.into());
	}
	let mut spinner = ui::Spinner::new(
		"Waiting for running jobs",
		timeout.unwrap_or(Duration::from_secs(24 * 3600)),
	);
	loop {
		let seen = look(tree);
		let count = match seen.count() {
			Some(0) => {
				spinner.finish();
				ui::say("No running or queued jobs remain.");
				return Ok(());
			}
			Some(n) => n,
			None => {
				spinner.finish();
				if let Some(limit) = timeout {
					ui::warn(&format!(
						"Jobs cannot be seen. Waiting {}, then continuing.",
						ui::human_duration(limit)
					));
					std::thread::sleep(limit.saturating_sub(started.elapsed()));
					return Ok(());
				}
				ui::say("Jobs cannot be seen, so this command cannot tell when they finish.");
				ui::say("Press enter when running jobs have finished, or Ctrl-C to abort.");
				read_answer();
				return Ok(());
			}
		};
		let ask = |heading: String| -> Result<bool> {
			ui::say(&heading);
			ui::say("Keep waiting [w] or upgrade now [p]?");
			ui::prompt("Choice [w]:", false);
			match read_answer().as_str() {
				"" | "w" | "W" => Ok(true),
				"p" | "P" => Ok(false),
				_ => Err(Failure::new(
					exit::USAGE,
					"Unrecognized choice.",
					"Expected w or p.",
					"Re-run nextpyp upgrade.",
				)
				.into()),
			}
		};
		if let Some(limit) = timeout {
			if window.elapsed() >= limit {
				spinner.finish();
				if !interactive() {
					return Err(Failure::new(
						exit::REFUSED,
						format!(
							"{count} jobs were still running after {}.",
							ui::human_duration(limit)
						),
						"The upgrade did not stop the website under them.",
						"Re-run with a longer --timeout, or --no-wait to upgrade now.",
					)
					.into());
				}
				if !ask(format!("Timeout reached with {count} jobs left."))? {
					return Ok(());
				}
				window = Instant::now();
				last_question = window;
				spinner = ui::Spinner::new("Waiting for running jobs", limit);
			}
		}
		if interactive() && last_question.elapsed() >= Duration::from_secs(600) {
			spinner.finish();
			if !ask(format!("Still waiting on {count} jobs."))? {
				return Ok(());
			}
			last_question = Instant::now();
			spinner = ui::Spinner::new(
				"Waiting for running jobs",
				timeout.unwrap_or(Duration::from_secs(24 * 3600)),
			);
		}
		// Poll at the job interval, with the status line kept alive in between.
		let poll = timings::get(Timing::JobPoll);
		let tick = Instant::now();
		while tick.elapsed() < poll {
			spinner.tick();
			std::thread::sleep(Duration::from_millis(250).min(poll));
		}
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn the_websites_report_is_read() {
		let text = "2 nextPYP jobs: 1 started, 1 submitted\nListed from the database, not from SLURM. A job stays here until an end is recorded.\n\n  status    | name   | owner | container                 | events\n  started   | align  | alice | /x/containers/pyp-1.sif   | started 2026-11-25 10:00 (5m ago)\n  submitted | refine | -     | -                         | submitted 2026-11-25 10:01\n";
		let rows = parse_active_jobs(text).unwrap();
		assert_eq!(rows.len(), 2);
		assert_eq!(rows[0].status, "started");
		assert_eq!(rows[0].container, "/x/containers/pyp-1.sif");
		assert_eq!(rows[1].owner, "");
		assert_eq!(rows[1].container, "");
		assert_eq!(
			parse_active_jobs("No nextPYP jobs are running.\n").unwrap().len(),
			0
		);
		assert!(parse_active_jobs("something else entirely").is_none());
		// A count with rows this program cannot read is still that count.
		assert_eq!(parse_active_jobs("3 nextPYP jobs: 3 started\n").unwrap().len(), 3);
	}

	#[test]
	fn timeouts_have_units() {
		assert_eq!(parse_timeout("30m"), Some(Duration::from_secs(1800)));
		assert_eq!(parse_timeout("2h"), Some(Duration::from_secs(7200)));
		assert_eq!(parse_timeout("90s"), Some(Duration::from_secs(90)));
		assert_eq!(parse_timeout("45"), Some(Duration::from_secs(45)));
		assert_eq!(parse_timeout("soon"), None);
	}

	#[test]
	fn a_job_with_no_pinned_container_needs_a_drain() {
		assert!(lacks_retry(""));
		assert!(!lacks_retry("/x/containers/pyp-9.sif"));
	}
}
