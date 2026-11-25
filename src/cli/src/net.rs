//! Downloads. The transfer itself is done by curl or wget as a child process (they already
//! handle each site's proxy and CA setup); this module owns everything around it: the retry
//! loop, resume into a partial file, a watchdog on the partial's size, the size check, and the
//! classification of what went wrong.

use std::fs;
use std::path::Path;
use std::time::{Duration, Instant};

use anyhow::{anyhow, Context, Result};

use crate::failure::{exit, Failure};
use crate::proc::{self, Tracked};
use crate::timings::{self, Timing};
use crate::ui;

/// Why a download did not finish.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Trouble {
	/// Worth another try: a dropped connection, a stall, a 5xx, a timeout.
	Transient(String),
	/// The server answered and said no: 404, 403. Trying again changes nothing.
	Remote(String),
	/// This machine: no space, no permission, a quota.
	LocalDisk(String),
	/// Neither curl nor wget, or an address that is not allowed.
	Setup(String),
}

impl std::fmt::Display for Trouble {
	fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
		match self {
			Trouble::Transient(s) | Trouble::Remote(s) | Trouble::LocalDisk(s) | Trouble::Setup(s) => {
				write!(f, "{s}")
			}
		}
	}
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Tool {
	Curl,
	Wget,
}

pub struct Client {
	tool: Tool,
	/// A rate limit for the transfer, as curl/wget accept it (for example 10M).
	pub limit: Option<String>,
	/// How many connections to attempt for one file.
	pub attempts: u32,
}

impl Client {
	/// Pick curl or wget, whichever is installed (curl first).
	pub fn detect() -> Result<Client> {
		let tool = if proc::available("curl") {
			Tool::Curl
		} else if proc::available("wget") {
			Tool::Wget
		} else {
			return Err(Failure::new(
				exit::PREFLIGHT,
				"Neither curl nor wget is installed.",
				"Release files are downloaded with one of them.",
				"Install curl (or wget), then re-run the same command.",
			)
			.into());
		};
		Ok(Client {
			tool,
			limit: std::env::var("PYP_DOWNLOAD_LIMIT").ok().filter(|s| !s.is_empty()),
			attempts: 10,
		})
	}

	#[allow(dead_code)]
	pub fn tool(&self) -> Tool {
		self.tool
	}

	/// Downloads are HTTPS only, except from this machine itself (a local mirror, the tests).
	pub fn check_url(url: &str) -> Result<()> {
		if url.starts_with("https://") {
			return Ok(());
		}
		if let Some(rest) = url.strip_prefix("http://") {
			let host = rest.split(['/', ':']).next().unwrap_or("");
			if host == "127.0.0.1" || host == "localhost" || host == "[::1]" {
				return Ok(());
			}
		}
		Err(Failure::new(
			exit::REFUSED,
			"Refusing to download over a connection that is not HTTPS.",
			format!("The address is {url}"),
			"Use an https:// address, or install from a local copy with PYP_DIST.",
		)
		.into())
	}

	/// Fetch a small file into memory (a manifest, a signature). None for 404.
	pub fn get_small(&self, url: &str) -> Result<Option<Vec<u8>>> {
		Self::check_url(url)?;
		let tmp = std::env::temp_dir().join(format!(".nextpyp-get.{}.{}", std::process::id(), rand_suffix()));
		let result = self.get_small_to(url, &tmp);
		let bytes = match &result {
			Ok(true) => fs::read(&tmp).ok(),
			_ => None,
		};
		let _ = fs::remove_file(&tmp);
		match result? {
			true => Ok(bytes),
			false => Ok(None),
		}
	}

	/// True when fetched, false for 404. Other failures are errors after retries.
	fn get_small_to(&self, url: &str, dest: &Path) -> Result<bool> {
		let mut last = String::new();
		for attempt in 1..=3u32 {
			let out = match self.tool {
				Tool::Curl => proc::run(
					"curl",
					&[
						"-fsSL",
						"--connect-timeout",
						"30",
						"--max-time",
						"120",
						"-o",
						&dest.to_string_lossy(),
						url,
					],
					Duration::from_secs(150),
				)?,
				Tool::Wget => proc::run(
					"wget",
					&[
						"-q",
						"--timeout=30",
						"--tries=1",
						"-O",
						&dest.to_string_lossy(),
						url,
					],
					Duration::from_secs(150),
				)?,
			};
			if out.success() {
				return Ok(true);
			}
			let trouble = self.classify(&out, url);
			if let Trouble::Remote(ref s) = trouble {
				if s.contains("404") {
					return Ok(false);
				}
				return Err(download_failed(url, &trouble));
			}
			last = trouble.to_string();
			if attempt < 3 {
				std::thread::sleep(Duration::from_secs(2 * attempt as u64));
			}
		}
		Err(download_failed(url, &Trouble::Transient(last)))
	}

	/// The size the server reports for `url`, when it does.
	pub fn remote_size(&self, url: &str) -> Result<Option<u64>> {
		Self::check_url(url)?;
		let out = match self.tool {
			Tool::Curl => proc::run(
				"curl",
				&["-fsSLI", "--connect-timeout", "30", "--max-time", "60", url],
				Duration::from_secs(90),
			)?,
			Tool::Wget => proc::run(
				"wget",
				&["--spider", "-S", "--timeout=30", "--tries=1", url],
				Duration::from_secs(90),
			)?,
		};
		let text = format!("{}\n{}", out.stdout_text(), out.stderr_text());
		// The last Content-Length wins: a redirect's headers come first.
		let mut size = None;
		for line in text.lines() {
			let line = line.trim();
			if let Some(v) = line
				.strip_prefix("Content-Length:")
				.or_else(|| line.strip_prefix("content-length:"))
			{
				size = v.trim().parse::<u64>().ok();
			}
		}
		Ok(size)
	}

	/// Download `url` into `partial`, resuming what is there, until it is complete. `expected`
	/// is the size the server (or the manifest) promised; the result must have exactly that
	/// size when it is known. `progress(bytes)` is called as the file grows, and
	/// `before_attempt()` before every connection: it returns an error to stop (the release was
	/// republished, for example).
	pub fn download(
		&self,
		url: &str,
		partial: &Path,
		expected: Option<u64>,
		mut progress: impl FnMut(u64),
		mut before_attempt: impl FnMut() -> Result<()>,
	) -> Result<u64> {
		Self::check_url(url)?;
		if let Some(dir) = partial.parent() {
			fs::create_dir_all(dir).with_context(|| format!("could not create {}", dir.display()))?;
		}
		let stall = timings::get(Timing::DownloadStall);
		let retry = timings::get(Timing::DownloadRetry);
		let mut attempt = 0u32;
		loop {
			attempt += 1;
			before_attempt()?;
			let have = fs::metadata(partial).map(|m| m.len()).unwrap_or(0);
			if let Some(total) = expected {
				if have == total {
					progress(have);
					return Ok(have);
				}
				if have > total {
					// More bytes than the file has: the partial is from something else.
					fs::remove_file(partial).ok();
					return Err(Failure::new(
						exit::DOWNLOAD,
						format!("The partial download of {url} is larger than the file."),
						format!("It had {have} bytes; the file has {total}. It was removed."),
						"Re-run the same command to download the file again.",
					)
					.into());
				}
			}
			let mut child = self.spawn_transfer(url, partial)?;
			let mut last_size = have;
			let mut last_growth = Instant::now();
			let stalled = loop {
				if child.try_wait()? {
					break false;
				}
				let size = fs::metadata(partial).map(|m| m.len()).unwrap_or(0);
				if size != last_size {
					last_size = size;
					last_growth = Instant::now();
					progress(size);
				} else if last_growth.elapsed() > stall {
					break true;
				}
				std::thread::sleep(Duration::from_millis(200));
			};
			if stalled {
				child.signal(libc::SIGTERM);
			}
			let out = child.finish(Duration::from_secs(5))?;
			let size = fs::metadata(partial).map(|m| m.len()).unwrap_or(0);
			progress(size);
			if out.success() && !stalled {
				match expected {
					Some(total) if size != total => {
						// The server closed early but reported success: treat as a cut.
						let trouble =
							Trouble::Transient(format!("the connection ended at {size} of {total} bytes"));
						if attempt >= self.attempts {
							return Err(download_failed(url, &trouble));
						}
						ui::detail(
							&format!("{trouble}; trying again in {}", ui::human_duration(retry)),
							false,
						);
						std::thread::sleep(retry);
						continue;
					}
					_ => return Ok(size),
				}
			}
			let trouble = if stalled {
				Trouble::Transient(format!("no data arrived for {}", ui::human_duration(stall)))
			} else {
				self.classify(&out, url)
			};
			match &trouble {
				Trouble::Transient(_) if attempt < self.attempts => {
					ui::detail(
						&format!("{trouble}; trying again in {}", ui::human_duration(retry)),
						false,
					);
					std::thread::sleep(retry);
				}
				_ => return Err(download_failed(url, &trouble)),
			}
		}
	}

	fn spawn_transfer(&self, url: &str, partial: &Path) -> Result<Tracked> {
		let dest = partial.to_string_lossy().into_owned();
		let mut args: Vec<String> = match self.tool {
			Tool::Curl => vec![
				"-fL".into(),
				"-sS".into(),
				"--connect-timeout".into(),
				"60".into(),
				"--retry".into(),
				"0".into(),
				"-C".into(),
				"-".into(),
				"-o".into(),
				dest,
				url.into(),
			],
			Tool::Wget => vec![
				"-q".into(),
				"-c".into(),
				"--timeout=60".into(),
				"--tries=1".into(),
				"-O".into(),
				dest,
				url.into(),
			],
		};
		if let Some(limit) = &self.limit {
			match self.tool {
				Tool::Curl => {
					args.insert(0, "--limit-rate".into());
					args.insert(1, limit.clone());
				}
				Tool::Wget => args.insert(0, format!("--limit-rate={limit}")),
			}
		}
		let refs: Vec<&str> = args.iter().map(String::as_str).collect();
		Tracked::spawn(if self.tool == Tool::Curl { "curl" } else { "wget" }, &refs, true)
	}

	/// What a failed transfer means, from the exit status and the tool's message.
	fn classify(&self, out: &proc::Output, url: &str) -> Trouble {
		let text = out.stderr_text();
		let lower = text.to_ascii_lowercase();
		if lower.contains("no space left")
			|| lower.contains("disk quota exceeded")
			|| lower.contains("permission denied")
			|| lower.contains("read-only file system")
		{
			return Trouble::LocalDisk(format!(
				"could not write the file on this machine: {}",
				first_line(&text)
			));
		}
		if out.timed_out {
			return Trouble::Transient("the transfer did not finish in time".to_string());
		}
		match self.tool {
			Tool::Curl => match out.status {
				// 22: HTTP error; the status is in the message.
				Some(22) => {
					let code = text
						.split("error: ")
						.nth(1)
						.and_then(|s| s.split_whitespace().next())
						.unwrap_or("");
					if code.starts_with('5') || code == "429" || code == "408" {
						Trouble::Transient(format!("the server answered {code} for {url}"))
					} else {
						Trouble::Remote(format!(
							"the server answered {} for {url}",
							if code.is_empty() { "an error" } else { code }
						))
					}
				}
				Some(6) => Trouble::Transient(format!(
					"the server name could not be resolved: {}",
					first_line(&text)
				)),
				Some(60) | Some(77) | Some(35) => {
					Trouble::Remote(format!("the TLS connection failed: {}", first_line(&text)))
				}
				Some(23) => Trouble::LocalDisk(format!("could not write the file: {}", first_line(&text))),
				Some(33) => Trouble::Remote("the server does not support resuming a download".to_string()),
				_ => Trouble::Transient(first_line(&text)),
			},
			Tool::Wget => match out.status {
				Some(8) => {
					if lower.contains(" 404") || lower.contains("404 not found") {
						Trouble::Remote(format!("the server answered 404 for {url}"))
					} else if lower.contains(" 403") {
						Trouble::Remote(format!("the server answered 403 for {url}"))
					} else {
						Trouble::Transient(first_line(&text))
					}
				}
				Some(3) => Trouble::LocalDisk(format!("could not write the file: {}", first_line(&text))),
				Some(5) => Trouble::Remote(format!("the TLS connection failed: {}", first_line(&text))),
				_ => Trouble::Transient(first_line(&text)),
			},
		}
	}
}

fn first_line(text: &str) -> String {
	text.lines()
		.map(str::trim)
		.find(|l| !l.is_empty())
		.unwrap_or("no message")
		.to_string()
}

fn download_failed(url: &str, trouble: &Trouble) -> anyhow::Error {
	let (why, fix) = match trouble {
		Trouble::Transient(s) => (
			format!("{s}. Every attempt failed."),
			"Check the network and the proxy settings, then re-run the same command; it resumes where it stopped.",
		),
		Trouble::Remote(s) => (s.clone(), "Check the version name and the mirror address (PYP_MIRROR)."),
		Trouble::LocalDisk(s) => (s.clone(), "Free space or fix the permissions, then re-run the same command."),
		Trouble::Setup(s) => (s.clone(), "Fix the setting named above and re-run the same command."),
	};
	Failure::new(exit::DOWNLOAD, format!("Download failed: {url}"), why, fix).into()
}

fn rand_suffix() -> String {
	let nanos = std::time::SystemTime::now()
		.duration_since(std::time::UNIX_EPOCH)
		.map(|d| d.subsec_nanos())
		.unwrap_or(0);
	format!("{nanos:x}")
}

#[allow(dead_code)]
pub fn describe_tool(tool: Tool) -> &'static str {
	match tool {
		Tool::Curl => "curl",
		Tool::Wget => "wget",
	}
}

pub fn not_in_dist(dist: &Path, name: &str) -> anyhow::Error {
	Failure::new(
		exit::DOWNLOAD,
		format!("{name} is not in the local distribution."),
		format!("PYP_DIST is {}", dist.display()),
		"Place the file there, or unset PYP_DIST to download it.",
	)
	.into()
}

#[allow(dead_code)]
pub fn is_loopback(url: &str) -> bool {
	Client::check_url(url).is_ok() && !url.starts_with("https://")
}

impl From<Trouble> for anyhow::Error {
	fn from(t: Trouble) -> Self {
		anyhow!("{t}")
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn only_https_or_this_machine_is_allowed() {
		assert!(Client::check_url("https://nextpyp.app/files/pyp/test").is_ok());
		assert!(Client::check_url("http://127.0.0.1:8080/x").is_ok());
		assert!(Client::check_url("http://localhost/x").is_ok());
		assert!(Client::check_url("http://nextpyp.app/files").is_err());
		assert!(Client::check_url("http://127.0.0.1.evil.example/").is_err());
		assert!(Client::check_url("ftp://x").is_err());
	}
}
