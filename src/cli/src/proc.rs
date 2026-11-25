//! Every external command goes through here: argument arrays, a time limit, captured output,
//! a line in the transcript, and the child is killed when this program gives up on it.

use std::io::Read;
use std::process::{Child, Command, Stdio};
use std::time::{Duration, Instant};

use anyhow::{Context, Result};

use crate::ui;

pub struct Output {
	pub status: Option<i32>,
	pub signal: Option<i32>,
	pub stdout: Vec<u8>,
	pub stderr: Vec<u8>,
	pub timed_out: bool,
}

impl Output {
	pub fn success(&self) -> bool {
		self.status == Some(0)
	}

	pub fn stdout_text(&self) -> String {
		String::from_utf8_lossy(&self.stdout).into_owned()
	}

	pub fn stderr_text(&self) -> String {
		String::from_utf8_lossy(&self.stderr).into_owned()
	}

	/// The last lines of what the command wrote, for an error message.
	#[allow(dead_code)] // shown dim when a child command fails (M4)
	pub fn tail(&self, lines: usize) -> String {
		let text = if self.stderr.is_empty() {
			self.stdout_text()
		} else {
			self.stderr_text()
		};
		let all: Vec<&str> = text.lines().collect();
		let start = all.len().saturating_sub(lines);
		all[start..].join("\n")
	}
}

/// A child that is killed when dropped, so Ctrl-C or an error never leaves it running.
pub struct Tracked {
	child: Child,
	name: String,
	done: bool,
}

impl Tracked {
	pub fn spawn(program: &str, args: &[&str], stdin_null: bool) -> Result<Tracked> {
		let mut cmd = Command::new(program);
		cmd.args(args).stdout(Stdio::piped()).stderr(Stdio::piped());
		if stdin_null {
			cmd.stdin(Stdio::null());
		}
		ui::detail(&format!("run: {} {}", program, args.join(" ")), false);
		let child = cmd
			.spawn()
			.with_context(|| format!("could not start {program}"))?;
		Ok(Tracked {
			child,
			name: program.to_string(),
			done: false,
		})
	}

	/// Start a program that outlives this one: its own session, no terminal, output to a
	/// log file. Returns its pid.
	pub fn spawn_detached(program: &str, args: &[&str], log: &std::path::Path) -> Result<u32> {
		use std::os::unix::process::CommandExt;
		if let Some(dir) = log.parent() {
			let _ = std::fs::create_dir_all(dir);
		}
		let out = std::fs::OpenOptions::new()
			.create(true)
			.append(true)
			.open(log)
			.with_context(|| format!("could not open {}", log.display()))?;
		let err = out.try_clone()?;
		let mut cmd = Command::new(program);
		cmd.args(args).stdin(Stdio::null()).stdout(out).stderr(err);
		// SAFETY: setsid is async-signal-safe and takes no arguments.
		unsafe {
			cmd.pre_exec(|| {
				libc::setsid();
				Ok(())
			});
		}
		let child = cmd
			.spawn()
			.with_context(|| format!("could not start {program}"))?;
		Ok(child.id())
	}

	#[allow(dead_code)]
	pub fn id(&self) -> u32 {
		self.child.id()
	}

	/// Whether the child has exited.
	pub fn try_wait(&mut self) -> Result<bool> {
		Ok(self
			.child
			.try_wait()
			.with_context(|| format!("could not wait for {}", self.name))?
			.is_some())
	}

	/// Send a signal to the child.
	pub fn signal(&self, sig: i32) {
		// SAFETY: kill with a pid we own and a signal number from libc.
		unsafe {
			libc::kill(self.child.id() as i32, sig);
		}
	}

	/// Wait for the end, or kill the child when the limit passes.
	pub fn finish(mut self, limit: Duration) -> Result<Output> {
		let started = Instant::now();
		let mut stdout = self.child.stdout.take();
		let mut stderr = self.child.stderr.take();
		// Drain both pipes in threads so a chatty child cannot block on a full pipe.
		let out_thread = std::thread::spawn(move || {
			let mut buf = Vec::new();
			if let Some(mut s) = stdout.take() {
				let _ = s.read_to_end(&mut buf);
			}
			buf
		});
		let err_thread = std::thread::spawn(move || {
			let mut buf = Vec::new();
			if let Some(mut s) = stderr.take() {
				let _ = s.read_to_end(&mut buf);
			}
			buf
		});
		let mut timed_out = false;
		let status = loop {
			if let Some(status) = self.child.try_wait()? {
				break status;
			}
			if started.elapsed() > limit {
				timed_out = true;
				self.signal(libc::SIGTERM);
				std::thread::sleep(Duration::from_millis(500));
				let _ = self.child.kill();
				break self.child.wait()?;
			}
			std::thread::sleep(Duration::from_millis(20));
		};
		self.done = true;
		let out = Output {
			status: status.code(),
			signal: std::os::unix::process::ExitStatusExt::signal(&status),
			stdout: out_thread.join().unwrap_or_default(),
			stderr: err_thread.join().unwrap_or_default(),
			timed_out,
		};
		ui::detail(
			&format!(
				"{}: {} after {}",
				self.name,
				match (out.status, out.signal, timed_out) {
					(_, _, true) => "killed after the time limit".to_string(),
					(Some(code), _, _) => format!("exit {code}"),
					(None, Some(sig), _) => format!("signal {sig}"),
					_ => "ended".to_string(),
				},
				ui::human_duration(started.elapsed())
			),
			false,
		);
		Ok(out)
	}
}

impl Drop for Tracked {
	fn drop(&mut self) {
		if !self.done {
			let _ = self.child.kill();
			let _ = self.child.wait();
		}
	}
}

/// Run a command to completion within `limit`.
pub fn run(program: &str, args: &[&str], limit: Duration) -> Result<Output> {
	Tracked::spawn(program, args, true)?.finish(limit)
}

/// As `run`, with variables added to the child's environment.
pub fn run_with_env(
	program: &str,
	args: &[&str],
	env: &[(String, String)],
	limit: Duration,
) -> Result<Output> {
	let mut cmd = Command::new(program);
	cmd.args(args)
		.stdin(Stdio::null())
		.stdout(Stdio::piped())
		.stderr(Stdio::piped());
	for (name, value) in env {
		cmd.env(name, value);
	}
	ui::detail(&format!("run: {} {}", program, args.join(" ")), false);
	let child = cmd
		.spawn()
		.with_context(|| format!("could not start {program}"))?;
	Tracked {
		child,
		name: program.to_string(),
		done: false,
	}
	.finish(limit)
}

/// Whether a program can be found on PATH.
pub fn available(program: &str) -> bool {
	std::env::var_os("PATH")
		.map(|path| {
			std::env::split_paths(&path).any(|dir| {
				let candidate = dir.join(program);
				candidate.is_file() && is_executable(&candidate)
			})
		})
		.unwrap_or(false)
}

fn is_executable(path: &std::path::Path) -> bool {
	use std::os::unix::fs::PermissionsExt;
	std::fs::metadata(path)
		.map(|m| m.permissions().mode() & 0o111 != 0)
		.unwrap_or(false)
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn output_and_status_are_captured() {
		let out = run(
			"sh",
			&["-c", "echo out; echo err >&2; exit 3"],
			Duration::from_secs(5),
		)
		.unwrap();
		assert_eq!(out.status, Some(3));
		assert_eq!(out.stdout_text(), "out\n");
		assert_eq!(out.stderr_text(), "err\n");
		assert_eq!(out.tail(1), "err");
	}

	#[test]
	fn a_command_over_its_limit_is_killed() {
		let started = Instant::now();
		let out = run("sleep", &["30"], Duration::from_millis(200)).unwrap();
		assert!(out.timed_out);
		assert!(started.elapsed() < Duration::from_secs(5));
	}

	#[test]
	fn a_missing_program_is_an_error_not_a_panic() {
		assert!(run("/nonexistent/program", &[], Duration::from_secs(1)).is_err());
		assert!(available("sh"));
		assert!(!available("no-such-program-anywhere"));
	}
}
