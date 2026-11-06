use std::env;
use std::path::{Path, PathBuf};

use anyhow::{bail, Context, Result};
use gumdrop::Options;

use super::check;
use super::run;
use crate::identity::{self, HELPER_INTERFACE};


#[derive(Options)]
pub struct Args {
	/// Directory that a forced `run` program must live under. Absolute.
	#[options(meta = "DIR")]
	pub allow_dir: Option<String>,
}


/// The command sshd was asked to run, parsed with the same quoting `toShellSafeString` emits.
pub fn parse_original(raw: &str) -> Result<Vec<String>> {
	let mut out = Vec::new();
	let mut chars = raw.chars().peekable();
	while chars.peek().is_some() {
		while matches!(chars.peek(), Some(c) if c.is_whitespace()) {
			chars.next();
		}
		if chars.peek().is_none() {
			break;
		}
		let mut word = String::new();
		loop {
			match chars.peek().copied() {
				None => break,
				Some(c) if c.is_whitespace() => break,
				Some('\'') => {
					chars.next();
					loop {
						match chars.next() {
							None => bail!("unclosed quote in SSH_ORIGINAL_COMMAND"),
							Some('\'') => {
								// '"'"' inside single quotes, the shlex encoding of one quote
								if chars.peek() == Some(&'"') {
									let mut look = chars.clone();
									look.next();
									if look.next() == Some('\'') && look.next() == Some('"') && look.next() == Some('\'') {
										chars.next();
										chars.next();
										chars.next();
										chars.next();
										chars.next();
										word.push('\'');
										continue;
									}
								}
								break;
							}
							Some(c) => word.push(c),
						}
					}
				}
				Some(';') | Some('|') | Some('&') | Some('$') | Some('`') | Some('>') | Some('<') | Some('\\') => {
					bail!("SSH_ORIGINAL_COMMAND contains a shell metacharacter");
				}
				Some(c) => {
					chars.next();
					word.push(c);
				}
			}
		}
		out.push(word);
	}
	Ok(out)
}


pub fn run_forced(args: Args) -> Result<()> {
	let allow = args.allow_dir.context("--allow-dir is required")?;
	let allow_path = PathBuf::from(&allow);
	if !allow_path.is_absolute() {
		bail!("--allow-dir must be absolute");
	}
	let original = env::var("SSH_ORIGINAL_COMMAND").unwrap_or_default();
	let words = parse_original(&original)?;
	dispatch(&words, &allow_path)
}


fn dispatch(words: &[String], allow_dir: &Path) -> Result<()> {
	let words = strip_helper_prefix(words);
	if words.is_empty() {
		bail!("SSH_ORIGINAL_COMMAND is empty");
	}
	match words[0].as_str() {
		"--version" if words.len() == 1 => {
			println!("user-processor {HELPER_INTERFACE}");
			Ok(())
		}
		"check" => {
			if words.len() != 1 {
				bail!("check takes no arguments through the forced command");
			}
			check::run(true, check::Args {})
		}
		"run" => run_allowed(&words[1..], allow_dir),
		other => bail!("forced command {other} is not allowed"),
	}
}


fn strip_helper_prefix(words: &[String]) -> Vec<String> {
	let mut i = 0;
	if words.first().map(|w| w.ends_with("user-processor")).unwrap_or(false) {
		i = 1;
	}
	let mut out = Vec::new();
	while i < words.len() {
		if words[i] == "--expect-uid" {
			i += 2;
			continue;
		}
		if words[i] == "--quiet" && out.is_empty() {
			i += 1;
			continue;
		}
		out.push(words[i].clone());
		i += 1;
	}
	out
}

fn run_allowed(words: &[String], allow_dir: &Path) -> Result<()> {
	let mut env = Vec::new();
	let mut i = 0;
	while i < words.len() && words[i] == "--env" {
		let value = words.get(i + 1).context("--env needs NAME=VALUE")?;
		identity::parse_env_assignment(value)?;
		env.push(value.clone());
		i += 2;
	}
	if words.get(i) == Some(&"--quiet".to_string()) {
		i += 1;
	}
	let cwd = words.get(i).context("run needs a directory")?.clone();
	i += 1;
	// The website ends helper options with `--` so the program's flags stay with the program.
	if words.get(i) == Some(&"--".to_string()) {
		i += 1;
	}
	let exe = words.get(i).context("run needs a program")?.clone();
	let rest = if i + 1 <= words.len() { words[i + 1..].to_vec() } else { Vec::new() };
	let exe_path = Path::new(&exe);
	if !exe_path.is_absolute() {
		bail!("forced run refuses a relative program");
	}
	if !exe_path.starts_with(allow_dir) {
		bail!("forced run refuses a program outside --allow-dir");
	}
	run::run(true, run::Args { env, cwd, exe, args: rest })
}


#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn splits_quoted_words() {
		let words = parse_original("run --env PATH=/bin '/tmp' '/usr/bin/sbatch'").unwrap();
		assert_eq!(words, vec!["run", "--env", "PATH=/bin", "/tmp", "/usr/bin/sbatch"]);
	}

	#[test]
	fn rejects_metacharacters() {
		assert!(parse_original("run /tmp /bin/true; id").is_err());
	}

	#[test]
	fn allow_list() {
		let dir = Path::new("/usr/bin");
		assert!(dispatch(&["--version".into()], dir).is_ok());
		assert!(dispatch(&["id".into()], dir).is_err());
		assert!(dispatch(&["run".into(), "/tmp".into(), "sbatch".into()], dir).unwrap_err().to_string().contains("relative"));
		assert!(dispatch(&["run".into(), "/tmp".into(), "/opt/other".into()], dir).unwrap_err().to_string().contains("outside"));
	}

	#[test]
	fn option_separator_is_not_the_program() {
		let dir = Path::new("/usr/bin");
		let err = dispatch(&[
			"run".into(),
			"/tmp".into(),
			"--".into(),
			"/opt/other".into(),
		], dir).unwrap_err().to_string();
		assert!(err.contains("outside"), "{err}");
	}
}
