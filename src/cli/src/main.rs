//! nextPYP command-line front end: installer, upgrader and operations.
//!
//! Milestone M3 of the installer redesign: verified downloads of the compute container with
//! live progress, the status the website reads, and checks of a local release copy. The
//! commands that install and upgrade still belong to the shell program of the same name,
//! which calls this one for the work below.

mod accounts;
mod actor;
mod admin;
mod check;
mod cliprofile;
mod config;
mod container;
mod doctor;
mod failure;
mod faults;
mod fsx;
mod hooks;
mod install;
mod jobs;
mod layout;
mod lock;
mod net;
mod notes;
mod paths;
mod proc;
mod release;
mod rootsteps;
mod settings;
mod site;
mod snap;
mod svc;
mod timings;
mod tools;
mod tree;
mod txn;
mod ui;
mod uninstall;
mod units;
mod upgrade;
mod verify;
mod who;
mod wizard;

use std::env;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::Result;

use container::Store;
use failure::{exit, Failure};
use paths::SysPaths;
use ui::{Color, Verbosity};

/// The nextPYP version this program was built for: `scripts/build-cli.sh` reads it from
/// nextpyp.toml in the pyp repository, the file the website and pyp take theirs from. A
/// build made some other way reports the crate's own version.
const VERSION: &str = match option_env!("NEXTPYP_VERSION") {
	Some(version) => version,
	None => env!("CARGO_PKG_VERSION"),
};

const USAGE: &str = "\
Usage: nextpyp [--color=auto|always|never] [--verbose | --quiet] <command> [options]

Running the website
  start | stop | restart      Start or stop the website. Where systemd manages it, the unit
                              is asked to do it.
  status [--json]             What is installed, whether the website runs and answers.
  logs [NAME] [-f]            The website log (init, superd, micromon, hostprocessor, slurm).
  activejobs                  The jobs the website has running or queued.
  maintenance [on [reason] | off | status]
                              Refuse new jobs, or accept them again.

Upgrading
  latest                      Print the newest released version.
  upgrade V [--prefetch | --activate | --check | --dry-run] [--yes]
            [--drain | --wait-for-jobs | --no-wait] [--timeout 30m]
                              Fetch and verify release V, then stop the website, snapshot
                              the database, switch to V, start it and wait for it to answer.
                              If V does not come up, the previous version is restored.
  rollback [--with-db | --accept-migrated-db]
                              Go back to the release installed before the last upgrade.
  recover [--forward | --back --accept-migrated-db | --back --db-from DIR]
                              Finish or undo an upgrade that was interrupted.
  prune [--force | --when-idle]
                              Remove the previous compute container and older releases.
  backup-db [DIR]             Copy the database (to local/db.manual-<time> by default).
  fetch-containers            Download, verify and install the compute container.
  fetch-status [--watch]      Show that download; --watch follows it.

Looking after an install
  doctor [-v] [--smoke | --path DIR]
                              Check the install and say what is wrong. Changes nothing.
  check                       A quick look: folders and config.toml.
  config show | get KEY | set KEY VALUE [--restart] | add KEY VALUE | remove KEY VALUE
         | unset KEY | validate | edit | diff | apply | migrate
                              Read and change config.toml. Comments are kept, values are
                              checked, and a backup is made.
  configure                   Ask the data-folder, network and login questions again; the
                              answers wait in the pending file for config apply.
  user-add LOGIN | user-remove LOGIN | upgrade-users          (root)
                              The operating-system users the website may run jobs as.
  migrate-user-switch [--apply [--delete] | --revert]         (root)
                              Move from per-user setuid helpers to the sudo helper.
  install-login-node --helper FILE --sha256 HEX               (root)
                              Install the helper on a SLURM login node.
  rprox DOMAIN | rprox --remove                               (root)
                              Set up, or remove, the HTTPS reverse proxy for a public name.
  support-bundle              Collect logs and settings, with secrets removed, in one file.
  version                     The installed version.
  uninstall [--purge]         Remove nextPYP; --purge also deletes its data.

Installing (run by ./install and ./install-cli of a release)
  install [--check | --dry-run | --print-root-steps] [--replace] [--interactive]
          [--non-interactive] [--yes] [--cli [--rollback]]
  verify-dist DIR             Check a local copy of a release: manifest, signature, files.

Every command takes --here DIR to name the install; the nextpyp command of an install sets it.
Downloads are verified against the release's signed manifest. A release without a signature
is accepted only with PYP_ALLOW_UNSIGNED=true; an invalid signature never is.
https://nextpyp.app/docs/start/operate.html";

/// The commands a person may type, for "did you mean".
const COMMANDS: &[&str] = &[
	"start",
	"stop",
	"restart",
	"status",
	"logs",
	"activejobs",
	"maintenance",
	"latest",
	"upgrade",
	"rollback",
	"recover",
	"prune",
	"backup-db",
	"fetch-containers",
	"fetch-status",
	"doctor",
	"check",
	"config",
	"configure",
	"user-add",
	"user-remove",
	"upgrade-users",
	"migrate-user-switch",
	"install-login-node",
	"rprox",
	"support-bundle",
	"version",
	"uninstall",
	"install",
	"verify-dist",
	"help",
];

fn nearest_command(word: &str) -> Option<&'static str> {
	fn distance(a: &str, b: &str) -> usize {
		let (a, b): (Vec<char>, Vec<char>) = (a.chars().collect(), b.chars().collect());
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
	COMMANDS
		.iter()
		.map(|c| (*c, distance(word, c)))
		.filter(|(_, d)| *d <= 2)
		.min_by_key(|(_, d)| *d)
		.map(|(c, _)| c)
}

fn main() -> ExitCode {
	limit_umask();
	let args: Vec<String> = env::args().skip(1).collect();
	match run(&args) {
		Ok(code) => ExitCode::from(code),
		Err(err) => ExitCode::from(report(&err)),
	}
}

/// What this program makes is read by other accounts: the website's account runs the releases
/// and reads config.toml, users read the compute container. A caller's stricter umask (sudo
/// keeps a 077) would make those unreadable to them, so it is loosened to at most 022. A looser
/// one, such as 002 for an admin group, is kept. Private files are given their mode explicitly.
fn limit_umask() {
	// SAFETY: umask has no preconditions and cannot fail; read it, then set the limited value.
	unsafe {
		let old = libc::umask(0o022);
		libc::umask(old & 0o022);
	}
}

/// The three-line error, through the output module so a status line is cleared first.
pub(crate) fn report(err: &anyhow::Error) -> u8 {
	if let Some(f) = err.downcast_ref::<Failure>() {
		ui::error(&f.what, &f.why, &f.fix, failure::docs());
		f.code
	} else {
		failure::report(err)
	}
}

struct Options {
	color: Color,
	verbosity: Verbosity,
	rest: Vec<String>,
}

fn parse_global(args: &[String]) -> Result<Options> {
	let mut o = Options {
		color: Color::Auto,
		verbosity: Verbosity::Normal,
		rest: Vec::new(),
	};
	let mut i = 0;
	while i < args.len() {
		match args[i].as_str() {
			"--color=auto" => o.color = Color::Auto,
			"--color=always" => o.color = Color::Always,
			"--color=never" => o.color = Color::Never,
			"--color" => {
				i += 1;
				o.color = match args.get(i).map(String::as_str) {
					Some("auto") => Color::Auto,
					Some("always") => Color::Always,
					Some("never") => Color::Never,
					other => {
						return Err(usage(format!(
							"--color wants auto, always or never, not {}",
							other.unwrap_or("nothing")
						)))
					}
				};
			}
			"--verbose" | "-v" => o.verbosity = Verbosity::Verbose,
			"--quiet" | "-q" => o.verbosity = Verbosity::Quiet,
			_ => {
				o.rest = args[i..].to_vec();
				break;
			}
		}
		i += 1;
	}
	Ok(o)
}

fn usage(what: impl Into<String>) -> anyhow::Error {
	Failure::new(
		exit::USAGE,
		what,
		"The arguments were not understood.",
		"Run: nextpyp help",
	)
	.into()
}

/// Options of the form --name VALUE or --name=VALUE, plus flags and positional words.
struct Args {
	values: Vec<(String, String)>,
	flags: Vec<String>,
	words: Vec<String>,
}

impl Args {
	fn parse(args: &[String], with_value: &[&str], flags: &[&str]) -> Result<Args> {
		let mut out = Args {
			values: Vec::new(),
			flags: Vec::new(),
			words: Vec::new(),
		};
		let mut i = 0;
		while i < args.len() {
			let a = &args[i];
			if let Some(name) = a.strip_prefix("--") {
				let (name, inline) = match name.split_once('=') {
					Some((n, v)) => (n, Some(v.to_string())),
					None => (name, None),
				};
				if with_value.contains(&name) {
					let value = match inline {
						Some(v) => v,
						None => {
							i += 1;
							args.get(i)
								.cloned()
								.ok_or_else(|| usage(format!("--{name} needs a value")))?
						}
					};
					out.values.push((name.to_string(), value));
				} else if flags.contains(&name) && inline.is_none() {
					out.flags.push(name.to_string());
				} else {
					return Err(usage(format!("Unknown option: {a}")));
				}
			} else {
				out.words.push(a.clone());
			}
			i += 1;
		}
		Ok(out)
	}

	fn value(&self, name: &str) -> Option<&str> {
		self.values
			.iter()
			.rev()
			.find(|(n, _)| n == name)
			.map(|(_, v)| v.as_str())
	}

	fn flag(&self, name: &str) -> bool {
		self.flags.iter().any(|f| f == name)
	}
}

fn run(args: &[String]) -> Result<u8> {
	// Hooks are checked before anything else, so a hook that is set and not
	// trusted stops the program whatever the command is.
	let paths = SysPaths::load()?;
	timings::load()?;
	faults::load()?;
	let options = parse_global(args)?;
	ui::init(options.color, options.verbosity);

	let command = options.rest.first().map(String::as_str);
	let rest = options.rest.get(1..).unwrap_or(&[]);
	match command {
		None | Some("help" | "--help" | "-h") => {
			println!("{USAGE}");
			Ok(if command.is_none() { exit::USAGE } else { exit::OK })
		}
		Some("--version" | "-V") => {
			println!("nextpyp {VERSION}");
			Ok(exit::OK)
		}
		Some("version") => {
			let args = Args::parse(rest, &["here"], &[])?;
			// The installed version, as a script reads it; without an install, this program's.
			match tree::find_here(args.value("here"))
				.ok()
				.and_then(|here| tree::Tree::open(&here).ok())
			{
				Some(tree) if !tree.version().is_empty() => println!("{}", tree.version()),
				Some(tree)
					if tree.here.join("installed.toml").exists()
						|| tree.here.join("config.toml").exists() =>
				{
					println!("unknown (no version is recorded in installed.toml)")
				}
				_ => println!("nextpyp {VERSION} (no install found)"),
			}
			Ok(exit::OK)
		}
		Some("fetch-containers") => fetch_containers(rest),
		Some("fetch-status") => fetch_status(rest),
		Some("start" | "stop" | "restart" | "status") => site_command(command.unwrap_or(""), rest),
		Some("install") => install_command(rest),
		Some("config") => config_command(rest),
		Some("doctor") => doctor_command(rest),
		Some("user-add") => user_command("user-add", rest),
		Some("user-remove") => user_command("user-remove", rest),
		Some("upgrade-users") => user_command("upgrade-users", rest),
		Some("check") => {
			let args = Args::parse(rest, &["here"], &[])?;
			tools::check_install(&tree::find_here(args.value("here"))?)
		}
		Some("activejobs") => {
			let args = Args::parse(rest, &["here"], &[])?;
			tools::active_jobs(&tree::find_here(args.value("here"))?)
		}
		Some("logs") => logs_command(rest),
		Some("rprox") => {
			failure::set_docs("https://nextpyp.app/docs/start/enable-remote-access.html");
			let args = Args::parse(rest, &["here"], &["remove"])?;
			let here = tree::find_here(args.value("here"))?;
			match (args.flag("remove"), args.words.as_slice()) {
				(true, []) => tools::rprox(&here, None),
				(false, [domain]) => tools::rprox(&here, Some(domain)),
				_ => Err(usage("Usage: nextpyp rprox <domain> | nextpyp rprox --remove")),
			}
		}
		Some("install-login-node") => {
			let args = Args::parse(rest, &["helper", "sha256"], &[])?;
			tools::install_login_node(args.value("helper"), args.value("sha256"))
		}
		Some("migrate-user-switch") => {
			let args = Args::parse(rest, &["here"], &["apply", "delete", "revert"])?;
			let env_on = |name: &str| env::var(name).as_deref() == Ok("1");
			let mode = if args.flag("revert") {
				tools::Migrate::Revert
			} else if args.flag("apply") || env_on("NP_MIGRATE_APPLY") {
				tools::Migrate::Apply {
					delete: args.flag("delete") || env_on("NP_MIGRATE_DELETE"),
				}
			} else {
				tools::Migrate::Plan
			};
			tools::migrate_user_switch(&tree::find_here(args.value("here"))?, mode)
		}
		Some("configure") => {
			let args = Args::parse(rest, &["here"], &[])?;
			config::run(&tree::find_here(args.value("here"))?, config::Command::Configure)
		}
		Some("support-bundle") => {
			let args = Args::parse(rest, &["here"], &[])?;
			tools::support_bundle(&tree::find_here(args.value("here"))?)
		}
		Some("uninstall") => uninstall_command(rest),
		Some("upgrade") => upgrade_command(rest),
		Some("maintenance") => maintenance_command(rest),
		Some("backup-db") => backup_db_command(rest),
		Some("prune") => prune_command(rest),
		Some("rollback") => rollback_command(rest),
		Some("recover") => recover_command(rest),
		Some("verify-dist") => verify_dist(rest),
		Some("latest") => latest(rest),
		Some("__introspect") => introspect(&paths),
		Some("__fault-probe") => fault_probe(rest),
		Some(other) => Err(Failure::new(
			exit::USAGE,
			format!("Unknown command: {other}"),
			match nearest_command(other) {
				Some(guess) => format!("Did you mean: nextpyp {guess}"),
				None => "It is not a command of nextpyp.".to_string(),
			},
			"Run: nextpyp help",
		)
		.into()),
	}
}

/// The container store: named outright with --containers and --version, or that of the
/// install (--here, NP_HERE, /opt/nextpyp) with the version it has installed.
fn store_from(args: &Args) -> Result<Store> {
	if let Some(dir) = args.value("containers") {
		let version = args.value("version").unwrap_or("").to_string();
		return Ok(Store::new(Path::new(dir), &version));
	}
	let tree = tree::Tree::open(&tree::find_here(args.value("here"))?)?;
	let version = match args.value("version") {
		Some(v) => v.to_string(),
		None => tree.version().to_string(),
	};
	Ok(Store::new(&tree.containers, &version))
}

fn fetch_containers(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["containers", "version", "transcript", "here"], &[])?;
	if !args.words.is_empty() {
		return Err(usage(format!(
			"fetch-containers takes no plain arguments, got {}",
			args.words.join(" ")
		)));
	}
	let store = store_from(&args)?;
	// The containers are the install owner's files (who.rs: the owner side). Run by root, the
	// whole fetch is done as the owner of their folder, so nothing in it is left root's.
	if who::is_root() {
		if let Some(owner) = tree::owner_name(&store.dir).filter(|o| o != "root") {
			actor::become_account(&owner, &store.dir)?;
		}
	}
	if store.version.is_empty() {
		return Err(Failure::new(
			exit::USAGE,
			"Which version's compute container to fetch is not known.",
			"No --version was given, and this install has no version record.",
			"Pass --version <version>, or run ./install first.",
		)
		.into());
	}
	if let Some(path) = args.value("transcript") {
		if let Err(err) = ui::transcript(Path::new(path)) {
			ui::warn(&format!("could not open the transcript {path}: {err}"));
		}
	}
	let source = release::Source::for_version(&store.version);
	let client = match &source {
		release::Source::Http { .. } => Some(net::Client::detect()?),
		release::Source::Dist { .. } => None,
	};
	ui::say(&format!(
		"Compute container for nextPYP {} from {}",
		store.version,
		source.describe()
	));
	// For an install, the container is the one of the release it runs: its hash is in the
	// manifest that release keeps. A channel republished since then is said, not installed.
	let pin = if args.value("containers").is_none() && args.value("version").is_none() {
		tree::find_here(args.value("here"))
			.ok()
			.and_then(|here| container::hash_in_release(&here.join(layout::CURRENT)))
	} else {
		None
	};
	store.fetch(client.as_ref(), source, true, pin.as_deref())?;
	Ok(exit::OK)
}

fn fetch_status(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["containers", "version", "here"], &["watch"])?;
	let store = store_from(&args)?;
	container::show_status(&store, args.flag("watch"))
}

pub(crate) fn transcript_for(here: &Path, command: &str) {
	let dir = here.join("logs");
	if fsx::ensure_dir(&dir).is_err() {
		return;
	}
	let _ = fsx::set_mode(&dir, 0o750);
	let stamp = svc::utc_now().replace([':', '-'], "");
	let path = dir.join(format!("{command}-{stamp}.log"));
	// Only the 20 newest transcripts are kept (the stamp in the name sorts them by time).
	let mut old: Vec<(String, PathBuf)> = std::fs::read_dir(&dir)
		.map(|d| {
			d.flatten()
				.filter_map(|e| {
					let name = e.file_name().to_string_lossy().into_owned();
					let stamp = name.strip_suffix(".log")?.rsplit('-').next()?.to_string();
					(stamp.len() == 16 && stamp.ends_with('Z')).then(|| (stamp, e.path()))
				})
				.collect()
		})
		.unwrap_or_default();
	old.sort();
	while old.len() >= 20 {
		let _ = std::fs::remove_file(old.remove(0).1);
	}
	match ui::transcript(&path) {
		Ok(()) => ui::say(&format!("Transcript: {}", path.display())),
		Err(err) => ui::warn(&format!(
			"could not open the transcript {}: {err}",
			path.display()
		)),
	}
}

fn site_command(command: &str, rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &["json"])?;
	if command == "start" && args.words.len() == 3 {
		return site::start_dev(&site::Dev {
			source: PathBuf::from(&args.words[0]),
			gradle_cache: PathBuf::from(&args.words[1]),
			main: args.words[2].clone(),
		});
	}
	if command == "stop" && args.words.len() == 3 {
		// A developer run is stopped where it was started: <source>/run.
		return site::stop(&PathBuf::from(&args.words[0]).join("run"));
	}
	if !args.words.is_empty() {
		return Err(usage(format!("{command} takes no plain arguments")));
	}
	let here = tree::find_here(args.value("here"))?;
	match command {
		"start" => site::start(&here),
		"stop" => site::stop(&here),
		"restart" => site::restart(&here),
		_ => site::status(&here, args.flag("json")),
	}
}

fn upgrade_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(
		rest,
		&["here", "timeout"],
		&[
			"prefetch",
			"activate",
			"check",
			"dry-run",
			"yes",
			"drain",
			"wait-for-jobs",
			"no-wait",
		],
	)?;
	let version = match args.words.as_slice() {
		[v] => v.clone(),
		[] => {
			return Err(Failure::new(
				exit::USAGE,
				"No version given.",
				"nextpyp upgrade needs the release version.",
				"Run: nextpyp upgrade <version>",
			)
			.into())
		}
		_ => return Err(usage("upgrade takes one version")),
	};
	let modes: Vec<&str> = ["prefetch", "activate", "check", "dry-run"]
		.into_iter()
		.filter(|m| args.flag(m))
		.collect();
	let mode = match modes.as_slice() {
		[] => upgrade::Mode::All,
		["prefetch"] => upgrade::Mode::Prefetch,
		["activate"] => upgrade::Mode::Activate,
		["check"] => upgrade::Mode::Check,
		["dry-run"] => upgrade::Mode::DryRun,
		_ => return Err(usage("choose one of --prefetch, --activate, --check, --dry-run")),
	};
	let here = tree::find_here(args.value("here"))?;
	upgrade::upgrade(&upgrade::Options {
		here,
		version,
		mode,
		yes: args.flag("yes")
			|| env::var("PYP_YES")
				.map(|v| v == "1" || v == "true")
				.unwrap_or(false),
		jobs: match (
			args.flag("drain"),
			args.flag("wait-for-jobs"),
			args.flag("no-wait"),
		) {
			(false, false, false) => jobs::Choice::Ask,
			(true, false, false) => jobs::Choice::Drain,
			(false, true, false) => jobs::Choice::Wait,
			(false, false, true) => jobs::Choice::NoWait,
			_ => return Err(usage("choose one of --drain, --wait-for-jobs, --no-wait")),
		},
		timeout: match args.value("timeout") {
			None => None,
			Some(text) => Some(
				jobs::parse_timeout(text)
					.ok_or_else(|| usage(format!("--timeout wants a time such as 30m or 2h, not {text}")))?,
			),
		},
	})
}

fn install_command(rest: &[String]) -> Result<u8> {
	failure::set_docs(failure::INSTALL_DOCS);
	let args = Args::parse(
		rest,
		&["here", "version", "container-sha256"],
		&[
			"check",
			"print-root-steps",
			"dry-run",
			"replace",
			"force",
			"interactive",
			"non-interactive",
			"yes",
			"cli",
			"rollback",
			"container-only",
		],
	)?;
	if !args.words.is_empty() {
		return Err(usage("install takes options only"));
	}
	if args.flag("cli") {
		failure::set_docs("https://nextpyp.app/docs/cli/installation.html");
	}
	let mode = match (
		args.flag("check"),
		args.flag("print-root-steps"),
		args.flag("dry-run"),
	) {
		(false, false, false) => install::Mode::Install,
		(true, false, false) => install::Mode::Check,
		(false, true, false) => install::Mode::PrintRootSteps,
		(false, false, true) => install::Mode::DryRun,
		_ => return Err(usage("choose one of --check, --print-root-steps, --dry-run")),
	};
	let version = match args.value("version") {
		Some(v) if !v.is_empty() && !v.starts_with("__") => v.to_string(),
		// A copy of the installer that no release stamped: only usable with PYP_DIST.
		_ if env::var_os("PYP_DIST").is_some_and(|v| !v.is_empty()) => "testing".to_string(),
		_ if mode != install::Mode::Install => "unknown".to_string(),
		_ => {
			return Err(Failure::new(
				exit::USAGE,
				"This installer does not know which version it installs.",
				"It was not stamped by a release, and PYP_DIST does not name a local copy of one.",
				"Download ./install from https://nextpyp.app/files/pyp/latest/install, or set PYP_DIST.",
			)
			.into())
		}
	};
	if args.flag("cli") {
		let here = match args
			.value("here")
			.map(str::to_string)
			.or_else(|| env::var("PYP_INSTALL_DIR").ok().filter(|v| !v.is_empty()))
		{
			Some(dir) => PathBuf::from(dir),
			None => env::current_dir()?,
		};
		if !here.is_absolute() {
			return Err(usage("the install directory must be an absolute path"));
		}
		return cliprofile::install(&cliprofile::Options {
			here,
			version,
			rollback: args.flag("rollback"),
			container_only: args.flag("container-only"),
			container_sha256: args.value("container-sha256").map(str::to_string),
		});
	}
	if args.flag("rollback") {
		return Err(usage(
			"--rollback belongs to install-cli; for the website use: nextpyp rollback",
		));
	}
	let yes = args.flag("yes")
		|| env::var("PYP_YES")
			.map(|v| v == "1" || v == "true")
			.unwrap_or(false);
	install::install(&install::Options {
		here: args.value("here").map(PathBuf::from),
		version,
		mode,
		replace: args.flag("replace") || args.flag("force") || env::var("NP_FORCE").as_deref() == Ok("1"),
		interactive: args.flag("interactive") || env::var("PYP_WIZARD").as_deref() == Ok("1"),
		non_interactive: args.flag("non-interactive") || env::var("PYP_NONINTERACTIVE").as_deref() == Ok("1"),
		yes,
	})
}

fn config_command(rest: &[String]) -> Result<u8> {
	failure::set_docs("https://nextpyp.app/docs/start/operate.html");
	let args = Args::parse(rest, &["here"], &["restart"])?;
	let word = |i: usize| args.words.get(i).map(String::as_str);
	let need = |i: usize, what: &str, example: &str| -> Result<String> {
		word(i).map(str::to_string).ok_or_else(|| {
			Failure::new(
				exit::USAGE,
				format!("Missing {what}."),
				"Usage: nextpyp config <show | get KEY | set KEY VALUE [--restart] | add KEY VALUE | remove KEY VALUE | unset KEY | validate | edit | apply | migrate>",
				format!("Run: {example}"),
			)
			.into()
		})
	};
	let command = match word(0) {
		None | Some("show") => config::Command::Show,
		Some("get") => config::Command::Get(need(1, "key", "nextpyp config get web.auth")?),
		Some("set") => config::Command::Set {
			key: need(1, "key", "nextpyp config set web.auth login")?,
			value: need(2, "value", "nextpyp config set web.auth login")?,
			restart: args.flag("restart"),
		},
		Some("add") => config::Command::Add(
			need(1, "key", "nextpyp config add pyp.binds /data")?,
			need(2, "value", "nextpyp config add pyp.binds /data")?,
		),
		Some("remove") => config::Command::Remove(
			need(1, "key", "nextpyp config remove pyp.binds /data")?,
			need(2, "value", "nextpyp config remove pyp.binds /data")?,
		),
		Some("unset") => config::Command::Unset(need(1, "key", "nextpyp config unset web.port")?),
		Some("validate") => config::Command::Validate,
		Some("edit") => config::Command::Edit,
		Some("diff") => config::Command::Diff,
		Some("apply") => config::Command::Apply,
		Some("migrate") => config::Command::Migrate(word(1).map(PathBuf::from)),
		Some(other) => return Err(usage(format!("Unknown config command: {other}"))),
	};
	config::run(&tree::find_here(args.value("here"))?, command)
}

fn doctor_command(rest: &[String]) -> Result<u8> {
	failure::set_docs("https://nextpyp.app/docs/help/troubleshooting.html");
	let args = Args::parse(rest, &["here", "path"], &["verbose", "smoke"])?;
	// -v is the short form people type.
	let verbose = args.flag("verbose") || args.words.iter().any(|w| w == "-v");
	if args.words.iter().any(|w| w != "-v") {
		return Err(usage("Usage: nextpyp doctor [-v] [--smoke | --path <dir>]"));
	}
	let extra = match (args.flag("smoke"), args.value("path")) {
		(true, Some(_)) => return Err(usage("choose one of --smoke and --path")),
		(true, None) => doctor::Extra::Smoke,
		(false, Some(dir)) => doctor::Extra::DataFolder(PathBuf::from(dir)),
		(false, None) => doctor::Extra::None,
	};
	doctor::doctor(&tree::find_here(args.value("here"))?, verbose, extra)
}

fn user_command(command: &str, rest: &[String]) -> Result<u8> {
	failure::set_docs("https://nextpyp.app/docs/start/enable-login.html");
	let args = Args::parse(rest, &["here"], &[])?;
	let here = tree::find_here(args.value("here"))?;
	let name = args.words.first().map(String::as_str).unwrap_or("");
	match command {
		"user-add" => tools::user_add(&here, name),
		"user-remove" => tools::user_remove(&here, name),
		_ => tools::upgrade_users(&here),
	}
}

fn logs_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &["follow"])?;
	let mut name = "micromon";
	let mut follow = args.flag("follow");
	for word in &args.words {
		match word.as_str() {
			"-f" => follow = true,
			"init" | "superd" | "micromon" | "hostprocessor" | "slurm" => name = word,
			_ => {
				return Err(usage(
					"Usage: nextpyp logs [init | superd | micromon | hostprocessor | slurm] [-f]",
				))
			}
		}
	}
	tools::logs(&tree::find_here(args.value("here"))?, name, follow)
}

fn uninstall_command(rest: &[String]) -> Result<u8> {
	failure::set_docs("https://nextpyp.app/docs/start/operate.html");
	let args = Args::parse(rest, &["here"], &["purge"])?;
	if !args.words.is_empty() {
		return Err(usage("Usage: nextpyp uninstall [--purge]"));
	}
	uninstall::uninstall(&uninstall::Options {
		here: tree::find_here(args.value("here"))?,
		purge: args.flag("purge"),
	})
}

fn maintenance_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &[])?;
	let action = match args.words.first().map(String::as_str) {
		None | Some("status") => admin::Maintenance::Status,
		Some("on") => admin::Maintenance::On(
			args.words
				.get(1..)
				.map(|w| w.join(" "))
				.filter(|w| !w.is_empty())
				.unwrap_or_else(|| "manual".to_string()),
		),
		Some("off") => admin::Maintenance::Off,
		Some(_) => return Err(usage("Usage: nextpyp maintenance [on [reason] | off | status]")),
	};
	admin::maintenance(&tree::find_here(args.value("here"))?, action)
}

fn backup_db_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &[])?;
	let dest = match args.words.as_slice() {
		[] => None,
		[dir] => Some(PathBuf::from(dir)),
		_ => return Err(usage("backup-db takes at most one directory")),
	};
	admin::backup_db(&tree::find_here(args.value("here"))?, dest)
}

fn prune_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &["force", "when-idle"])?;
	if !args.words.is_empty() {
		return Err(usage("Usage: nextpyp prune [--force | --when-idle]"));
	}
	let mode = match (args.flag("force"), args.flag("when-idle")) {
		(true, true) => return Err(usage("choose one of --force and --when-idle")),
		(true, false) => admin::Prune::Force,
		(false, true) => admin::Prune::WhenIdle,
		(false, false) => admin::Prune::Report,
	};
	admin::prune(&tree::find_here(args.value("here"))?, mode)
}

fn rollback_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &["here"], &["with-db", "accept-migrated-db"])?;
	if !args.words.is_empty() {
		return Err(usage("rollback takes no plain arguments"));
	}
	let db = match (args.flag("with-db"), args.flag("accept-migrated-db")) {
		(true, true) => return Err(usage("choose one of --with-db and --accept-migrated-db")),
		(true, false) => upgrade::RollbackDb::WithDb,
		(false, true) => upgrade::RollbackDb::AcceptMigratedDb,
		(false, false) => upgrade::RollbackDb::Default,
	};
	let here = tree::find_here(args.value("here"))?;
	upgrade::rollback(&here, db)
}

fn recover_command(rest: &[String]) -> Result<u8> {
	let args = Args::parse(
		rest,
		&["here", "db-from"],
		&["forward", "back", "accept-migrated-db"],
	)?;
	if !args.words.is_empty() {
		return Err(usage("recover takes no plain arguments"));
	}
	let choice = match (
		args.flag("forward"),
		args.flag("back"),
		args.flag("accept-migrated-db"),
		args.value("db-from"),
	) {
		(false, false, false, None) => None,
		(true, false, false, None) => Some(upgrade::Choice::Forward),
		(false, true, true, None) => Some(upgrade::Choice::BackAcceptMigratedDb),
		(false, true, false, Some(dir)) => Some(upgrade::Choice::BackWithDbFrom(PathBuf::from(dir))),
		_ => {
			return Err(usage(
				"use --forward, or --back with either --accept-migrated-db or --db-from DIR",
			))
		}
	};
	let here = tree::find_here(args.value("here"))?;
	upgrade::recover(&here, choice)
}

fn verify_dist(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &[], &[])?;
	let dir = match args.words.as_slice() {
		[dir] => PathBuf::from(dir),
		_ => {
			return Err(usage(
				"verify-dist takes one argument: the directory of the release copy",
			))
		}
	};
	if !dir.is_dir() {
		return Err(Failure::new(
			exit::USAGE,
			format!("{} is not a directory.", dir.display()),
			"verify-dist checks a local copy of a release directory.",
			"Give the directory that holds SHA256SUMS and the release files.",
		)
		.into());
	}
	release::verify_dist(&dir)?;
	Ok(exit::OK)
}

fn latest(rest: &[String]) -> Result<u8> {
	let args = Args::parse(rest, &[], &[])?;
	if !args.words.is_empty() {
		return Err(usage("latest takes no arguments"));
	}
	let client = net::Client::detect()?;
	println!("{}", release::latest(&client)?);
	Ok(exit::OK)
}

/// Print what the test hooks resolved to. The harness reads this to prove
/// that a run used the sysroot, the timings and the fault plan it was given.
fn introspect(paths: &SysPaths) -> Result<u8> {
	println!("version={VERSION}");
	println!("role={}", faults::role());
	println!("euid={}", hooks::euid());
	match paths.sysroot() {
		Some(root) => println!("sysroot={}", root.display()),
		None => println!("sysroot="),
	}
	println!("faults={}", if faults::active() { "active" } else { "off" });
	for (role, path) in paths.table() {
		println!("path.{role}={}", path.display());
	}
	for (name, value) in timings::table() {
		println!("timing.{name}={}", value.as_millis());
	}
	println!("release-key={}", verify::RELEASE_FINGERPRINT);
	Ok(exit::OK)
}

/// Walk through the named fault points in order. The harness uses this to
/// check each fault action against a real process before relying on it.
fn fault_probe(names: &[String]) -> Result<u8> {
	for name in names {
		// A fault point takes a literal in real code. Here the names come from
		// the test, so they are leaked to get the same lifetime.
		let name: &'static str = Box::leak(name.clone().into_boxed_str());
		faults::point(name)?;
		println!("passed {name}");
	}
	Ok(exit::OK)
}
