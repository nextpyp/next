//! Named points where the test harness can stop, fail or hold this program.
//!
//! Every step boundary calls `faults::point("name")`. In a real install that
//! is a single check of a variable that is not set. Under the harness,
//! `NP_FAULT_PLAN` names a caller-owned file of lines:
//!
//! ```text
//! # point            action   argument
//! txn.switching      kill9
//! worker:txn.start#2 fail
//! txn.stopping       pause    /scratch/world/gate/stop
//! fetch.before-hash  exec     /scratch/world/bin/republish
//! ```
//!
//! A point may be prefixed with a role (`NP_ROLE`) and suffixed with the hit
//! number it applies to (default: the first). `NP_FAULT_TRACE` names a
//! caller-owned file that receives one `role:name#hit` line per point reached,
//! which is how the harness enumerates the points of a scenario.

use std::collections::HashMap;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::{Mutex, OnceLock};
use std::thread;

use anyhow::{anyhow, bail, Context, Result};

use crate::failure::{exit, Failure};
use crate::hooks;
use crate::timings::{self, Timing};

pub const PLAN_VAR: &str = "NP_FAULT_PLAN";
pub const TRACE_VAR: &str = "NP_FAULT_TRACE";
pub const ROLE_VAR: &str = "NP_ROLE";

#[derive(Debug, Clone, PartialEq, Eq)]
enum Action {
	/// Die at once, as `kill -9` or a power cut would.
	Kill9,
	/// Make the step return an error.
	Fail,
	/// Announce arrival in `<base>.reached` and wait for `<base>.go`.
	Pause(PathBuf),
	/// Run a program, then continue.
	Exec(Vec<String>),
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Rule {
	role: Option<String>,
	point: String,
	hit: u32,
	action: Action,
}

struct State {
	role: String,
	rules: Vec<Rule>,
	trace: Option<PathBuf>,
	hits: Mutex<HashMap<String, u32>>,
}

static STATE: OnceLock<Option<State>> = OnceLock::new();

/// The role this process plays (`front` unless `NP_ROLE` says otherwise).
pub fn role() -> String {
	std::env::var(ROLE_VAR)
		.ok()
		.filter(|role| !role.is_empty())
		.unwrap_or_else(|| "front".to_string())
}

/// Read the plan once. Call this at start-up, so a bad plan stops the program
/// before it does anything.
pub fn load() -> Result<()> {
	let plan = hooks::trusted_file(PLAN_VAR)?;
	let trace = hooks::trusted_file(TRACE_VAR)?;
	let state = if plan.is_none() && trace.is_none() {
		None
	} else {
		let rules = match &plan {
			None => Vec::new(),
			Some(path) => {
				let text = fs::read_to_string(path).with_context(|| format!("reading {}", path.display()))?;
				parse(&text)?
			}
		};
		Some(State {
			role: role(),
			rules,
			trace,
			hits: Mutex::new(HashMap::new()),
		})
	};
	// A second call keeps the first result.
	let _ = STATE.set(state);
	Ok(())
}

/// True when a plan or a trace is active.
pub fn active() -> bool {
	matches!(STATE.get(), Some(Some(_)))
}

fn parse(text: &str) -> Result<Vec<Rule>> {
	let mut rules = Vec::new();
	for (number, line) in text.lines().enumerate() {
		let line = line.trim();
		if line.is_empty() || line.starts_with('#') {
			continue;
		}
		let bad = |why: &str| {
			Failure::new(
				exit::USAGE,
				format!("{PLAN_VAR}: line {} is not valid.", number + 1),
				format!("{why}: {line}"),
				"Each line is: [role:]point[#hit] kill9 | fail | pause <base> | exec <program> [args]",
			)
		};
		let mut words = line.split_whitespace();
		let target = words.next().ok_or_else(|| bad("No point name"))?;
		let action = words.next().ok_or_else(|| bad("No action"))?;
		let args: Vec<String> = words.map(str::to_string).collect();

		let (target, hit) = match target.rsplit_once('#') {
			None => (target, 1),
			Some((name, hit)) => {
				let hit: u32 = hit
					.parse()
					.map_err(|_| bad("The hit number is not a whole number"))?;
				if hit == 0 {
					return Err(bad("Hit numbers start at 1").into());
				}
				(name, hit)
			}
		};
		let (role, point) = match target.split_once(':') {
			None => (None, target),
			Some((role, point)) => (Some(role.to_string()), point),
		};
		if point.is_empty() {
			return Err(bad("No point name").into());
		}
		let action = match (action, args.as_slice()) {
			("kill9", []) => Action::Kill9,
			("fail", []) => Action::Fail,
			("pause", [base]) => Action::Pause(PathBuf::from(base)),
			("exec", [_, ..]) => Action::Exec(args),
			("kill9" | "fail", _) => return Err(bad("This action takes no argument").into()),
			("pause", _) => return Err(bad("pause takes one argument, the base path").into()),
			("exec", _) => return Err(bad("exec needs a program").into()),
			_ => return Err(bad("Unknown action").into()),
		};
		rules.push(Rule {
			role,
			point: point.to_string(),
			hit,
			action,
		});
	}
	Ok(rules)
}

fn matching<'a>(rules: &'a [Rule], role: &str, point: &str, hit: u32) -> Option<&'a Rule> {
	rules
		.iter()
		.find(|rule| rule.point == point && rule.hit == hit && rule.role.as_deref().is_none_or(|r| r == role))
}

/// A step boundary. Returns an error only when the plan says this step fails.
pub fn point(name: &'static str) -> Result<()> {
	let Some(Some(state)) = STATE.get() else {
		return Ok(());
	};
	let hit = {
		let mut hits = state.hits.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
		let count = hits.entry(name.to_string()).or_insert(0);
		*count += 1;
		*count
	};
	if let Some(trace) = &state.trace {
		append_line(trace, &format!("{}:{name}#{hit}", state.role))
			.with_context(|| format!("writing the fault trace {}", trace.display()))?;
	}
	match matching(&state.rules, &state.role, name, hit).map(|rule| rule.action.clone()) {
		None => Ok(()),
		Some(Action::Kill9) => kill9(),
		Some(Action::Fail) => Err(anyhow!("injected failure at {name} (hit {hit})")),
		Some(Action::Pause(base)) => pause(&base),
		Some(Action::Exec(argv)) => exec(&argv),
	}
}

fn append_line(path: &Path, line: &str) -> Result<()> {
	// O_APPEND: lines from the front end, the worker and phase processes interleave whole.
	let mut file = OpenOptions::new().append(true).open(path)?;
	file.write_all(format!("{line}\n").as_bytes())?;
	Ok(())
}

fn kill9() -> ! {
	// SAFETY: signalling our own pid with a valid signal number.
	unsafe {
		libc::kill(libc::getpid(), libc::SIGKILL);
	}
	// SIGKILL cannot be handled, so this is only reached if delivery lags.
	loop {
		thread::park();
	}
}

fn with_suffix(base: &Path, suffix: &str) -> PathBuf {
	let mut name = base.as_os_str().to_os_string();
	name.push(suffix);
	PathBuf::from(name)
}

fn pause(base: &Path) -> Result<()> {
	let reached = with_suffix(base, ".reached");
	let go = with_suffix(base, ".go");
	fs::write(&reached, format!("{}\n", std::process::id()))
		.with_context(|| format!("writing {}", reached.display()))?;
	while !go.exists() {
		thread::sleep(timings::get(Timing::FaultPausePoll));
	}
	Ok(())
}

fn exec(argv: &[String]) -> Result<()> {
	let status = Command::new(&argv[0])
		.args(&argv[1..])
		.status()
		.with_context(|| format!("running the fault-plan program {}", argv[0]))?;
	if !status.success() {
		bail!("the fault-plan program {} ended with {status}", argv[0]);
	}
	Ok(())
}

#[cfg(test)]
mod tests {
	use super::*;

	fn rule(role: Option<&str>, point: &str, hit: u32, action: Action) -> Rule {
		Rule {
			role: role.map(str::to_string),
			point: point.to_string(),
			hit,
			action,
		}
	}

	#[test]
	fn a_plan_parses_every_action() {
		let text = "\
# comment
txn.switching kill9

worker:txn.start#2 fail
txn.stopping pause /tmp/gate/stop
fetch.before-hash exec /bin/echo one two
";
		assert_eq!(
			parse(text).unwrap(),
			vec![
				rule(None, "txn.switching", 1, Action::Kill9),
				rule(Some("worker"), "txn.start", 2, Action::Fail),
				rule(
					None,
					"txn.stopping",
					1,
					Action::Pause(PathBuf::from("/tmp/gate/stop"))
				),
				rule(
					None,
					"fetch.before-hash",
					1,
					Action::Exec(vec!["/bin/echo".into(), "one".into(), "two".into()])
				),
			]
		);
	}

	#[test]
	fn malformed_lines_are_errors() {
		for text in [
			"txn.switching",
			"txn.switching explode",
			"txn.switching kill9 now",
			"txn.switching#0 kill9",
			"txn.switching#x kill9",
			"txn.stopping pause",
			"txn.stopping pause a b",
			"fetch exec",
			"worker: kill9",
		] {
			let err = parse(text).unwrap_err();
			assert_eq!(err.downcast_ref::<Failure>().unwrap().code, exit::USAGE, "{text}");
		}
	}

	#[test]
	fn a_rule_matches_its_point_hit_and_role() {
		let rules = vec![
			rule(None, "a", 1, Action::Fail),
			rule(Some("worker"), "b", 2, Action::Kill9),
		];
		assert!(matching(&rules, "front", "a", 1).is_some());
		assert!(matching(&rules, "front", "a", 2).is_none());
		assert!(matching(&rules, "worker", "b", 2).is_some());
		assert!(matching(&rules, "front", "b", 2).is_none());
		assert!(matching(&rules, "worker", "b", 1).is_none());
		assert!(matching(&rules, "worker", "c", 1).is_none());
	}

	#[test]
	fn pause_file_names_keep_the_base() {
		assert_eq!(
			with_suffix(Path::new("/w/gate/stop"), ".go"),
			PathBuf::from("/w/gate/stop.go")
		);
		assert_eq!(
			with_suffix(Path::new("/w/gate/a.b"), ".reached"),
			PathBuf::from("/w/gate/a.b.reached")
		);
	}
}
