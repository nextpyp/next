//! What a person sees: messages by meaning, numbered steps, progress, and a plain copy of
//! all of it in a transcript file.
//!
//! The terminal is only a display. Every line is written plain to the transcript and styled
//! to the terminal by the same call, so nothing gets out of order. A status line (progress)
//! is redrawn in place on a terminal and printed as an ordinary line now and then without
//! one, so a log never holds escape codes or carriage returns.

use std::env;
use std::fs::{File, OpenOptions};
use std::io::{self, IsTerminal, Write};
use std::path::Path;
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use crate::timings::{self, Timing};

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Color {
	Auto,
	Always,
	Never,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Verbosity {
	Quiet,
	Normal,
	Verbose,
}

struct State {
	terminal: bool,
	color: bool,
	/// The choice as given (flag, NP_COLOR), for output that goes to stdout.
	color_mode: Color,
	verbosity: Verbosity,
	transcript: Option<File>,
	/// The status line now on the terminal, if any.
	status: Option<String>,
	status_drawn: Instant,
	plain_progress_at: Instant,
	plain_progress_percent: i64,
	warnings: Vec<String>,
	steps_total: usize,
	steps_done: usize,
	step_started: Option<Instant>,
	/// Inside a step of a larger command: steps of the sub-operation are plain indented lines.
	nested: bool,
}

static UI: OnceLock<Mutex<State>> = OnceLock::new();

fn state() -> std::sync::MutexGuard<'static, State> {
	UI.get_or_init(|| {
		Mutex::new(State {
			terminal: io::stderr().is_terminal(),
			color: false,
			color_mode: Color::Auto,
			verbosity: Verbosity::Normal,
			transcript: None,
			status: None,
			status_drawn: Instant::now() - Duration::from_secs(1),
			plain_progress_at: Instant::now(),
			plain_progress_percent: -1,
			warnings: Vec::new(),
			steps_total: 0,
			steps_done: 0,
			step_started: None,
			nested: false,
		})
	})
	.lock()
	.unwrap_or_else(|poisoned| poisoned.into_inner())
}

/// Decide once how to display: colour and whether a terminal is attached.
/// `NO_COLOR`, `TERM=dumb` and no terminal mean plain; `NP_COLOR=1|0` is an alias of the flag.
pub fn init(color: Color, verbosity: Verbosity) {
	let mut s = state();
	let alias = env::var("NP_COLOR").ok();
	let color = match (color, alias.as_deref()) {
		(Color::Auto, Some("1")) => Color::Always,
		(Color::Auto, Some("0")) => Color::Never,
		(c, _) => c,
	};
	s.color_mode = color;
	s.color = match color {
		Color::Always => true,
		Color::Never => false,
		Color::Auto => {
			s.terminal
				&& env::var_os("NO_COLOR").is_none()
				&& env::var("TERM").map(|t| t != "dumb").unwrap_or(true)
		}
	};
	s.verbosity = verbosity;
}

/// Also write every line, plain and timestamped, to this file.
pub fn transcript(path: &Path) -> io::Result<()> {
	let file = OpenOptions::new().append(true).create(true).open(path)?;
	state().transcript = Some(file);
	Ok(())
}

/// How a value in a report on stdout reads: fine, worth a look, or wrong.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Tone {
	Good,
	Caution,
	Bad,
}

/// `text` coloured by `tone` when stdout shows colour: the same rules as stderr, but asked
/// of stdout, so `status > file` or `| grep` stays plain while stderr is a terminal.
pub fn tone(tone: Tone, text: &str) -> String {
	let s = state();
	let on = match s.color_mode {
		Color::Always => true,
		Color::Never => false,
		Color::Auto => s.color && io::stdout().is_terminal() && env::var_os("NO_COLOR").is_none(),
	};
	if !on {
		return text.to_string();
	}
	let code = match tone {
		Tone::Good => GREEN,
		Tone::Caution => YELLOW,
		Tone::Bad => BOLD_RED,
	};
	format!("{code}{text}{RESET}")
}

pub fn is_terminal() -> bool {
	state().terminal
}

#[allow(dead_code)] // the upgrade of M4 reads it to decide what a child command may print
pub fn verbosity() -> Verbosity {
	state().verbosity
}

// ---- messages -----------------------------------------------------------------------------

const BOLD_RED: &str = "\x1b[1;31m";
const YELLOW: &str = "\x1b[33m";
const GREEN: &str = "\x1b[32m";
const BOLD: &str = "\x1b[1m";
const CYAN: &str = "\x1b[36m";
const DIM: &str = "\x1b[2m";
const RESET: &str = "\x1b[0m";

fn timestamp() -> String {
	let secs = SystemTime::now()
		.duration_since(UNIX_EPOCH)
		.map(|d| d.as_secs())
		.unwrap_or(0);
	let (h, m, s) = ((secs / 3600) % 24, (secs / 60) % 60, secs % 60);
	format!("{h:02}:{m:02}:{s:02}")
}

/// Write one line: plain to the transcript, styled to the terminal. `style` wraps the whole
/// line, or only the `head` when one is given (as in "ERROR: ...").
fn emit(s: &mut State, plain: &str, styled: &str) {
	if let Some(file) = s.transcript.as_mut() {
		// A transcript that cannot be written never stops the work.
		let _ = writeln!(file, "{} {}", timestamp(), plain);
	}
	let mut err = io::stderr().lock();
	if s.status.is_some() {
		let _ = write!(err, "\r\x1b[K");
	}
	let _ = writeln!(err, "{}", if s.color { styled } else { plain });
	if let Some(status) = s.status.clone() {
		let _ = write!(err, "{}", fit(&status));
		let _ = err.flush();
	}
}

fn with_head(s: &State, head: &str, color: &str, rest: &str) -> String {
	if s.color {
		format!("{color}{head}{RESET}{rest}")
	} else {
		format!("{head}{rest}")
	}
}

pub fn say(text: &str) {
	let mut s = state();
	if s.verbosity == Verbosity::Quiet {
		if let Some(file) = s.transcript.as_mut() {
			let _ = writeln!(file, "{} {}", timestamp(), text);
		}
		return;
	}
	emit(&mut s, text, text);
}

/// A detail: a path, a command's output. Dim on a terminal; shown only with --verbose unless
/// `always` is set (the last lines of a failed command).
pub fn detail(text: &str, always: bool) {
	let mut s = state();
	if s.verbosity != Verbosity::Verbose && !always {
		if let Some(file) = s.transcript.as_mut() {
			let _ = writeln!(file, "{} {}", timestamp(), text);
		}
		return;
	}
	let styled = format!("{DIM}{text}{RESET}");
	emit(&mut s, text, &styled);
}

pub fn warn(text: &str) {
	let mut s = state();
	s.warnings.push(text.to_string());
	let plain = format!("WARN: {text}");
	let styled = with_head(&s, "WARN:", YELLOW, &format!(" {text}"));
	emit(&mut s, &plain, &styled);
}

pub fn ok(text: &str) {
	let mut s = state();
	if s.verbosity == Verbosity::Quiet {
		return;
	}
	let styled = format!("{GREEN}{text}{RESET}");
	emit(&mut s, text, &styled);
}

/// Something found wrong, as the doctor reports it: "PROBLEM: ..." with a red head.
pub fn problem(text: &str) {
	let mut s = state();
	let plain = format!("PROBLEM: {text}");
	let styled = with_head(&s, "PROBLEM:", BOLD_RED, &format!(" {text}"));
	emit(&mut s, &plain, &styled);
}

/// A verdict that something is wrong ("doctor: problems found"): bold red on a terminal.
pub fn bad(text: &str) {
	let mut s = state();
	if s.verbosity == Verbosity::Quiet {
		return;
	}
	let styled = format!("{BOLD_RED}{text}{RESET}");
	emit(&mut s, text, &styled);
}

/// A line that needs attention but is not itself an error: yellow on a terminal.
pub fn caution(text: &str) {
	let mut s = state();
	if s.verbosity == Verbosity::Quiet {
		return;
	}
	let styled = format!("{YELLOW}{text}{RESET}");
	emit(&mut s, text, &styled);
}

/// The command a person should run next.
pub fn command(text: &str) {
	let mut s = state();
	let plain = format!("  {text}");
	let styled = format!("  {CYAN}{text}{RESET}");
	emit(&mut s, &plain, &styled);
}

/// The three-line error. The status line is cleared first, so the error is the last thing
/// on the screen.
pub fn error(what: &str, why: &str, fix: &str, docs: &str) {
	let mut s = state();
	clear_status(&mut s);
	let lines = [
		(
			format!("ERROR: {what}"),
			with_head(&s, "ERROR:", BOLD_RED, &format!(" {what}")),
		),
		(format!("       {why}"), format!("       {why}")),
		(format!("       {fix}"), format!("       {fix}")),
		(format!("       {docs}"), format!("       {DIM}{docs}{RESET}")),
	];
	for (plain, styled) in &lines {
		emit(&mut s, plain, styled);
	}
}

/// An error that was not foreseen: the head line, every cause, and the docs link, in the
/// same form and colours as `error`.
pub fn internal_error(what: &str, causes: &[String], docs: &str) {
	let mut s = state();
	clear_status(&mut s);
	let head = (
		format!("ERROR: {what}"),
		with_head(&s, "ERROR:", BOLD_RED, &format!(" {what}")),
	);
	emit(&mut s, &head.0, &head.1);
	for cause in causes {
		let line = format!("       caused by: {cause}");
		emit(&mut s, &line, &line);
	}
	let note = "       This is an internal error. Nothing else was changed by this step.";
	emit(&mut s, note, note);
	let plain = format!("       {docs}");
	let styled = format!("       {DIM}{docs}{RESET}");
	emit(&mut s, &plain, &styled);
}

/// A question that waits for an answer on stdin. Always shown, even with --quiet; yellow
/// when `serious` (accepting it cannot be taken back).
pub fn prompt(text: &str, serious: bool) {
	let mut s = state();
	clear_status(&mut s);
	let styled = if serious {
		format!("{YELLOW}{text}{RESET}")
	} else {
		text.to_string()
	};
	emit(&mut s, text, &styled);
}

#[allow(dead_code)] // repeated in the final summary of the upgrade (M4)
pub fn warnings() -> Vec<String> {
	state().warnings.clone()
}

// ---- steps --------------------------------------------------------------------------------

/// Declare how many steps this command has, so the counter is stable from the start.
pub fn steps(total: usize) {
	let mut s = state();
	if s.nested {
		return;
	}
	s.steps_total = total;
	s.steps_done = 0;
}

/// While on, `steps`, `step` and `step_done` of a sub-operation print plain indented lines and
/// leave the caller's numbering alone.
pub fn nested(on: bool) {
	state().nested = on;
}

/// Begin the next step: "[2/5] Download the compute container".
pub fn step(title: &str) {
	let mut s = state();
	if s.nested {
		let plain = format!("  {title}");
		if s.verbosity != Verbosity::Quiet {
			emit(&mut s, &plain, &plain);
		}
		return;
	}
	s.steps_done += 1;
	s.step_started = Some(Instant::now());
	let plain = if s.steps_total > 0 {
		format!("[{}/{}] {title}", s.steps_done, s.steps_total)
	} else {
		title.to_string()
	};
	let styled = format!("{BOLD}{plain}{RESET}");
	if s.verbosity == Verbosity::Quiet {
		if let Some(file) = s.transcript.as_mut() {
			let _ = writeln!(file, "{} {}", timestamp(), plain);
		}
		return;
	}
	emit(&mut s, &plain, &styled);
}

/// End the current step: "  ok (12s)".
pub fn step_done() {
	let mut s = state();
	clear_status(&mut s);
	if s.nested {
		return;
	}
	let took = s.step_started.take().map(|t| t.elapsed()).unwrap_or_default();
	let plain = format!("  ok ({})", human_duration(took));
	let styled = format!("  {GREEN}ok{RESET} ({})", human_duration(took));
	if s.verbosity == Verbosity::Quiet {
		return;
	}
	emit(&mut s, &plain, &styled);
}

// ---- progress -----------------------------------------------------------------------------

/// Progress with a known total: a bar, percent, amounts, rate and ETA.
pub struct Progress {
	label: String,
	total: u64,
	started: Instant,
	last_bytes: u64,
	last_at: Instant,
	rate: f64,
}

impl Progress {
	pub fn new(label: &str, total: u64) -> Self {
		Self {
			label: label.to_string(),
			total,
			started: Instant::now(),
			last_bytes: 0,
			last_at: Instant::now(),
			rate: 0.0,
		}
	}

	/// Report the amount done so far. Cheap to call often: the display is rate limited.
	pub fn update(&mut self, done: u64) {
		let now = Instant::now();
		let dt = now.duration_since(self.last_at).as_secs_f64();
		if dt >= 1.0 {
			let delta = done.saturating_sub(self.last_bytes) as f64 / dt;
			self.rate = if self.rate == 0.0 {
				delta
			} else {
				0.7 * self.rate + 0.3 * delta
			};
			self.last_bytes = done;
			self.last_at = now;
		}
		let percent = if self.total > 0 {
			(done as f64 * 100.0 / self.total as f64) as i64
		} else {
			0
		};
		let mut line = format!(
			"{}  {}  {:3}%  {}",
			self.label,
			bar(done, self.total, 20),
			percent,
			amounts(done, self.total)
		);
		if self.rate > 0.0 {
			line.push_str(&format!("  {}/s", human_bytes(self.rate as u64)));
			if self.total > done {
				let left = (self.total - done) as f64 / self.rate;
				line.push_str(&format!(
					"  ETA {}",
					human_duration(Duration::from_secs_f64(left))
				));
			}
		}
		let plain = format!(
			"{}: {}% ({}) after {}",
			self.label,
			percent,
			amounts(done, self.total),
			human_duration(self.started.elapsed())
		);
		status(&line, &plain, percent);
	}

	pub fn finish(self) {
		let mut s = state();
		clear_status(&mut s);
	}
}

/// A wait with a known limit: "Waiting for the website  /  41s of up to 10m".
#[allow(dead_code)] // the waits of M4: stop, start, health, job drain
pub struct Spinner {
	label: String,
	limit: Duration,
	started: Instant,
	tick: usize,
}

#[allow(dead_code)]
impl Spinner {
	pub fn new(label: &str, limit: Duration) -> Self {
		Self {
			label: label.to_string(),
			limit,
			started: Instant::now(),
			tick: 0,
		}
	}

	pub fn tick(&mut self) {
		self.tick += 1;
		let marks = ['|', '/', '-', '\\'];
		let elapsed = self.started.elapsed();
		let line = format!(
			"{}  {}  {} of up to {}",
			self.label,
			marks[self.tick % 4],
			human_duration(elapsed),
			human_duration(self.limit)
		);
		let plain = format!(
			"{}: {} of up to {}",
			self.label,
			human_duration(elapsed),
			human_duration(self.limit)
		);
		status(&line, &plain, -1);
	}

	pub fn finish(self) {
		let mut s = state();
		clear_status(&mut s);
	}
}

/// Show a status line. On a terminal it is redrawn in place, at most a few times a second.
/// Without one, the plain form is printed every PlainProgress interval or every 10 percent.
fn status(line: &str, plain: &str, percent: i64) {
	let mut s = state();
	if s.verbosity == Verbosity::Quiet {
		return;
	}
	let now = Instant::now();
	if s.terminal {
		if now.duration_since(s.status_drawn) < timings::get(Timing::StatusRedraw) && s.status.is_some() {
			s.status = Some(line.to_string());
			return;
		}
		s.status = Some(line.to_string());
		s.status_drawn = now;
		let mut err = io::stderr().lock();
		let _ = write!(err, "\r\x1b[K{}", fit(line));
		let _ = err.flush();
		return;
	}
	let due_by_time = now.duration_since(s.plain_progress_at) >= timings::get(Timing::PlainProgress);
	let due_by_amount = percent >= 0 && percent / 10 > s.plain_progress_percent / 10;
	if due_by_time || due_by_amount {
		s.plain_progress_at = now;
		s.plain_progress_percent = percent;
		emit(&mut s, plain, plain);
	}
}

fn clear_status(s: &mut State) {
	if s.status.take().is_some() {
		let mut err = io::stderr().lock();
		let _ = write!(err, "\r\x1b[K");
		let _ = err.flush();
	}
}

/// Cut a status line to the terminal width. Fields drop from the right (ETA, rate, bar).
fn fit(line: &str) -> String {
	let width = terminal_width();
	if line.chars().count() < width {
		return line.to_string();
	}
	let mut parts: Vec<&str> = line.split("  ").collect();
	while parts.len() > 1 && parts.join("  ").chars().count() >= width {
		parts.pop();
	}
	let joined = parts.join("  ");
	joined.chars().take(width.saturating_sub(1)).collect()
}

fn terminal_width() -> usize {
	let mut size = libc::winsize {
		ws_row: 0,
		ws_col: 0,
		ws_xpixel: 0,
		ws_ypixel: 0,
	};
	// SAFETY: ioctl with TIOCGWINSZ writes a winsize into the struct we own.
	let rc = unsafe { libc::ioctl(libc::STDERR_FILENO, libc::TIOCGWINSZ, &mut size) };
	if rc == 0 && size.ws_col > 0 {
		size.ws_col as usize
	} else {
		80
	}
}

// ---- formatting ---------------------------------------------------------------------------

pub fn bar(done: u64, total: u64, width: usize) -> String {
	let filled = if total == 0 {
		0
	} else {
		((done as f64 / total as f64) * width as f64) as usize
	}
	.min(width);
	let mut s = String::from("[");
	for i in 0..width {
		s.push(if i < filled {
			'='
		} else if i == filled && filled < width {
			'>'
		} else {
			' '
		});
	}
	s.push(']');
	s
}

pub fn amounts(done: u64, total: u64) -> String {
	if total > 0 {
		let unit = unit_for(total);
		format!("{}/{} {}", in_unit(done, unit), in_unit(total, unit), unit.1)
	} else {
		human_bytes(done)
	}
}

const UNITS: [(u64, &str); 5] = [
	(1, "B"),
	(1 << 10, "KiB"),
	(1 << 20, "MiB"),
	(1 << 30, "GiB"),
	(1 << 40, "TiB"),
];

fn unit_for(bytes: u64) -> (u64, &'static str) {
	let mut unit = UNITS[0];
	for u in UNITS {
		if bytes >= u.0 {
			unit = u;
		}
	}
	unit
}

fn in_unit(bytes: u64, unit: (u64, &str)) -> String {
	if unit.0 == 1 {
		format!("{bytes}")
	} else {
		format!("{:.1}", bytes as f64 / unit.0 as f64)
	}
}

pub fn human_bytes(bytes: u64) -> String {
	let unit = unit_for(bytes);
	format!("{} {}", in_unit(bytes, unit), unit.1)
}

pub fn human_duration(d: Duration) -> String {
	let secs = d.as_secs();
	if secs < 60 {
		format!("{secs}s")
	} else if secs < 3600 {
		format!("{}m{:02}s", secs / 60, secs % 60)
	} else {
		format!("{}h{:02}m", secs / 3600, (secs % 3600) / 60)
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn the_bar_fills_with_the_amount() {
		assert_eq!(bar(0, 100, 10), "[>         ]");
		assert_eq!(bar(50, 100, 10), "[=====>    ]");
		assert_eq!(bar(100, 100, 10), "[==========]");
		assert_eq!(bar(5, 0, 4), "[>   ]");
	}

	#[test]
	fn amounts_share_one_unit() {
		assert_eq!(amounts(26 << 30, 57 << 30), "26.0/57.0 GiB");
		assert_eq!(amounts(512, 2048), "0.5/2.0 KiB");
		assert_eq!(human_bytes(1536), "1.5 KiB");
		assert_eq!(human_duration(Duration::from_secs(61)), "1m01s");
		assert_eq!(human_duration(Duration::from_secs(3700)), "1h01m");
	}

	#[test]
	fn a_long_status_line_drops_fields_from_the_right() {
		let line = "pyp.sif  [=========>          ]   46%  26.4/57.7 GiB  38 MiB/s  ETA 13m";
		let kept: Vec<&str> = {
			let mut parts: Vec<&str> = line.split("  ").collect();
			while parts.len() > 1 && parts.join("  ").chars().count() >= 50 {
				parts.pop();
			}
			parts
		};
		assert_eq!(kept.last().copied(), Some(" 46%"));
	}
}
