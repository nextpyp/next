//! Validators for what a person tells the installer: one per kind of answer, shared by the
//! setup questions and by `PYP_*` settings, so a value is judged the same way wherever it
//! came from. A validator changes nothing on disk. It returns the cleaned value, or a sentence
//! that says what is wrong with the value given.

use std::ffi::CString;
use std::fs;
use std::os::unix::fs::MetadataExt;
use std::path::{Component, Path, PathBuf};

use crate::accounts::{self, Passwd};

/// What a directory is for. The role decides what is asked of it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Role {
	/// The program files. Permanent, writable by the installing account.
	Install,
	/// The parent of local, shared, sharedExec and scratch on a workstation.
	Storage,
	/// Database and sockets. Should be on a local disk.
	Local,
	/// Data shared between the website and the jobs.
	SharedData,
	/// Programs and configuration shared with the jobs.
	SharedExec,
	/// Temporary files, on every compute node. Not required to exist on this machine.
	Scratch,
	/// The folder that holds sbatch on the login host. Not on this machine.
	Remote,
	/// A data folder opened inside the container.
	Bind,
}

impl Role {
	pub fn label(self) -> &'static str {
		match self {
			Role::Install => "install directory",
			Role::Storage => "storage folder",
			Role::Local => "local website folder",
			Role::SharedData => "shared data folder",
			Role::SharedExec => "shared programs folder",
			Role::Scratch => "scratch folder",
			Role::Remote => "folder",
			Role::Bind => "data folder",
		}
	}
}

/// Directories that belong to the operating system. Nothing of nextPYP goes directly in them,
/// and none of them is opened inside a container as a data folder.
const SYSTEM_EXACT: &[&str] = &[
	"/",
	"/bin",
	"/boot",
	"/dev",
	"/etc",
	"/home",
	"/lib",
	"/lib32",
	"/lib64",
	"/proc",
	"/root",
	"/run",
	"/sbin",
	"/sys",
	"/usr",
	"/var",
	"/tmp",
	"/var/tmp",
	"/usr/local",
	"/opt",
	"/mnt",
	"/media",
	"/srv",
];

/// System trees: nothing below them either.
const SYSTEM_TREES: &[&str] = &[
	"/bin",
	"/boot",
	"/dev",
	"/etc",
	"/lib",
	"/lib32",
	"/lib64",
	"/proc",
	"/run",
	"/sbin",
	"/sys",
	"/usr/bin",
	"/usr/sbin",
	"/usr/lib",
	"/usr/lib64",
	"/usr/libexec",
	"/usr/include",
	"/usr/share",
];

fn under(path: &Path, tree: &str) -> bool {
	path == Path::new(tree) || path.starts_with(tree)
}

/// Clean up a path as typed: trimmed, absolute, no `..`, no doubled or trailing slashes.
pub fn normalise(raw: &str) -> Result<PathBuf, String> {
	let text = raw.trim();
	if text.is_empty() {
		return Err("no path was given".to_string());
	}
	if text.chars().any(|c| c.is_control()) {
		return Err("the path holds a control character".to_string());
	}
	if !text.starts_with('/') {
		return Err(format!(
			"\"{text}\" is not an absolute path (it must start with /)"
		));
	}
	let mut out = PathBuf::from("/");
	for part in Path::new(text).components() {
		match part {
			Component::RootDir | Component::CurDir => {}
			Component::Normal(name) => out.push(name),
			Component::ParentDir => {
				return Err(format!("\"{text}\" contains \"..\"; give the directory itself"));
			}
			Component::Prefix(_) => return Err(format!("\"{text}\" is not a path on this system")),
		}
	}
	Ok(out)
}

/// Downloads, /tmp and temporary filesystems are cleared.
pub fn ephemeral(path: &Path) -> bool {
	let text = path.to_string_lossy();
	if under(path, "/tmp")
		|| under(path, "/var/tmp")
		|| text.ends_with("/Downloads")
		|| text.contains("/Downloads/")
	{
		return true;
	}
	matches!(fstype(path).as_deref(), Some("tmpfs" | "devtmpfs" | "ramfs"))
}

/// The nearest ancestor that exists (the path itself when it does).
pub fn existing_ancestor(path: &Path) -> PathBuf {
	let mut p = path;
	loop {
		if fs::symlink_metadata(p).is_ok() {
			return p.to_path_buf();
		}
		match p.parent() {
			Some(parent) => p = parent,
			None => return PathBuf::from("/"),
		}
	}
}

/// Whether this process may write in a directory.
pub fn writable(dir: &Path) -> bool {
	let Ok(c) = CString::new(dir.as_os_str().as_encoded_bytes()) else {
		return false;
	};
	// SAFETY: access with a valid, NUL-terminated path.
	unsafe { libc::access(c.as_ptr(), libc::W_OK | libc::X_OK) == 0 }
}

/// Total and free space of the filesystem that holds `path`, in KiB.
pub fn space_kib(path: &Path) -> Option<(u64, u64)> {
	let at = existing_ancestor(path);
	let c = CString::new(at.as_os_str().as_encoded_bytes()).ok()?;
	let mut vfs: libc::statvfs = unsafe { std::mem::zeroed() };
	// SAFETY: statvfs with a valid path and a struct we own.
	if unsafe { libc::statvfs(c.as_ptr(), &mut vfs) } != 0 {
		return None;
	}
	let unit = vfs.f_frsize as u64;
	Some((
		(vfs.f_blocks as u64).saturating_mul(unit) / 1024,
		(vfs.f_bavail as u64).saturating_mul(unit) / 1024,
	))
}

/// One mounted filesystem, as /proc/self/mountinfo lists it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Mount {
	pub point: PathBuf,
	pub fstype: String,
	pub options: String,
	pub source: String,
}

pub fn parse_mountinfo(text: &str) -> Vec<Mount> {
	let mut mounts = Vec::new();
	for line in text.lines() {
		// id parent major:minor root mountpoint options [optional...] - fstype source superopts
		let Some((left, right)) = line.split_once(" - ") else {
			continue;
		};
		let l: Vec<&str> = left.split(' ').collect();
		let r: Vec<&str> = right.split(' ').collect();
		if l.len() < 6 || r.len() < 2 {
			continue;
		}
		mounts.push(Mount {
			point: PathBuf::from(l[4].replace("\\040", " ")),
			fstype: r[0].to_string(),
			options: format!("{},{}", l[5], r.get(2).unwrap_or(&"")),
			source: r[1].to_string(),
		});
	}
	mounts
}

pub fn mounts() -> Vec<Mount> {
	parse_mountinfo(&fs::read_to_string("/proc/self/mountinfo").unwrap_or_default())
}

pub fn mount_of<'a>(mounts: &'a [Mount], path: &Path) -> Option<&'a Mount> {
	mounts
		.iter()
		.filter(|m| path.starts_with(&m.point))
		.max_by_key(|m| m.point.as_os_str().len())
}

pub fn fstype(path: &Path) -> Option<String> {
	let at = fs::canonicalize(existing_ancestor(path)).ok()?;
	let all = mounts();
	mount_of(&all, &at).map(|m| m.fstype.clone())
}

pub fn network_fs(fstype: &str) -> bool {
	matches!(
		fstype,
		"nfs" | "nfs4" | "cifs" | "smb3" | "lustre" | "gpfs" | "ceph" | "beegfs" | "glusterfs" | "fuse.sshfs"
	) || fstype.starts_with("fuse.gluster")
}

/// A file of the database folder that does not belong to `uid`, with its owner's name.
/// MongoDB opens its files in a way only their owner may (O_NOATIME), so one file left by
/// another account stops it with "Operation not permitted", whatever the permission bits
/// and access-control lists allow. Only the folder and what is directly in it are looked at:
/// that is where the lock file and the storage engine's files are.
pub fn foreign_database_file(db: &Path, uid: u32) -> Option<(PathBuf, String)> {
	let foreign = |path: &Path| -> Option<(PathBuf, String)> {
		let meta = fs::symlink_metadata(path).ok()?;
		(meta.uid() != uid).then(|| {
			let owner = crate::tree::user_name(meta.uid()).unwrap_or_else(|| format!("uid {}", meta.uid()));
			(path.to_path_buf(), owner)
		})
	};
	if let Some(found) = foreign(db) {
		return Some(found);
	}
	fs::read_dir(db)
		.ok()?
		.flatten()
		.take(5000)
		.find_map(|entry| foreign(&entry.path()))
}

/// A directory an account cannot pass through, and how sure that is.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Blocked {
	pub at: PathBuf,
	/// True when the system itself refused the account, or when the permission bits are all
	/// that applies there. False when the bits say no on storage where an access-control
	/// list or the file server's account mapping may still say yes.
	pub certain: bool,
}

/// The first directory on the way to `path` that this process is refused at. The kernel
/// answers, so access-control lists, group membership as the system resolves it and a file
/// server's account mapping all count. `access` judges the real ids, which are the effective
/// ones here and after `actor` has become an account.
fn first_refusal(path: &Path) -> Option<PathBuf> {
	let mut walked = PathBuf::new();
	for part in path.components() {
		walked.push(part);
		let c = CString::new(walked.as_os_str().as_encoded_bytes()).ok()?;
		// SAFETY: access with a valid, NUL-terminated path.
		if unsafe { libc::access(c.as_ptr(), libc::X_OK) } == 0 {
			continue;
		}
		let refused = std::io::Error::last_os_error().raw_os_error() == Some(libc::EACCES);
		// Every directory before this one let the account through, so it can be looked at:
		// a directory here is the one that refuses. Anything else (not there yet, a file)
		// ends the walk with nothing to report.
		return (refused && fs::metadata(&walked).map(|m| m.is_dir()).unwrap_or(false)).then_some(walked);
	}
	None
}

/// Whether more than the permission bits decides access to `dir`: a network filesystem (the
/// server may hold access-control lists and map accounts) or a POSIX access-control list.
fn bits_are_not_all(dir: &Path) -> bool {
	if fstype(dir).is_some_and(|t| network_fs(&t)) {
		return true;
	}
	let Ok(c) = CString::new(dir.as_os_str().as_encoded_bytes()) else {
		return false;
	};
	// SAFETY: getxattr with valid, NUL-terminated strings and no buffer: it returns the size.
	unsafe {
		libc::getxattr(
			c.as_ptr(),
			c"system.posix_acl_access".as_ptr(),
			std::ptr::null_mut(),
			0,
		) > 0
	}
}

/// The first directory on the way to `path` that `account` cannot pass through.
///
/// The system is asked wherever it can be: directly when this process is the account, and as
/// root by becoming the account in a child process. A check of the permission bits alone
/// refused installs on storage that grants access through access-control lists, and passed
/// folders that a root-squashing file server hides from root. Only when neither is possible
/// (another account, without root) are the bits read, and the answer says so.
pub fn blocked_for(path: &Path, account: &Passwd, groups: &[u32]) -> Option<Blocked> {
	if account.uid == 0 {
		return None;
	}
	let real = crate::hooks::real_euid();
	if real == account.uid {
		return first_refusal(path).map(|at| Blocked { at, certain: true });
	}
	if real == 0 && accounts::passwd(&account.name).is_some_and(|known| known.uid == account.uid) {
		let asked = crate::actor::run_as_answer(&account.name, Path::new("/"), || {
			Ok(first_refusal(path)
				.map(|at| at.display().to_string())
				.unwrap_or_default())
		});
		match asked {
			Ok(at) if at.is_empty() => return None,
			Ok(at) => {
				return Some(Blocked {
					at: PathBuf::from(at),
					certain: true,
				})
			}
			// The account could not be become: the bits are what is left.
			Err(_) => {}
		}
	}
	blocked_ancestor(path, account, groups).map(|at| {
		let certain = !bits_are_not_all(&at);
		Blocked { at, certain }
	})
}

/// How to let an account through a directory, for messages. Opening the directory to
/// everyone is one way and not the only one: sites that keep a lab's folder closed add the
/// account to the folder's group or to its access-control list.
pub fn let_through_hint(account: &str, dir: &Path) -> String {
	format!(
		"add {account} to the group of {dir} (or to its access-control list: setfacl -m u:{account}:x {dir}), or open it to every account with chmod o+x {dir}",
		dir = dir.display()
	)
}

/// The first directory on the way to `path` that `account` cannot pass through, judged by
/// the permission bits alone. `blocked_for` asks the system first and is what callers use.
pub fn blocked_ancestor(path: &Path, account: &Passwd, groups: &[u32]) -> Option<PathBuf> {
	if account.uid == 0 {
		return None;
	}
	let mut walked = PathBuf::new();
	for part in path.components() {
		walked.push(part);
		let Ok(meta) = fs::metadata(&walked) else {
			// Not there yet: it will be created for the account.
			return None;
		};
		if !meta.is_dir() {
			return None;
		}
		let mode = meta.mode();
		let may = if meta.uid() == account.uid {
			mode & 0o100 != 0
		} else if meta.gid() == account.gid || groups.contains(&meta.gid()) {
			mode & 0o010 != 0
		} else {
			mode & 0o001 != 0
		};
		if !may {
			return Some(walked);
		}
	}
	None
}

/// What a directory check needs to know about the install being planned.
#[derive(Debug, Clone, Default)]
pub struct Context {
	/// The account that will run the website, when it exists already.
	pub service: Option<Passwd>,
	pub service_groups: Vec<u32>,
	/// Folders that do not exist may be created (PYP_CREATE=true).
	pub create: bool,
	/// This process is root (it can write anywhere a local disk allows).
	pub root: bool,
}

/// A directory answer for a role. Returns the cleaned path.
pub fn directory(role: Role, raw: &str, ctx: &Context) -> Result<PathBuf, String> {
	let path = normalise(raw)?;
	let text = path.to_string_lossy().into_owned();
	if text.contains(':') || text.contains(',') {
		return Err(format!(
			"\"{text}\" contains a colon or a comma, which Apptainer reads as a separator"
		));
	}
	if matches!(
		role,
		Role::Install | Role::Storage | Role::Local | Role::SharedData | Role::SharedExec
	) && text.contains(char::is_whitespace)
	{
		return Err(format!(
			"\"{text}\" contains a space; systemd and SLURM scripts cannot use it as the {}",
			role.label()
		));
	}
	if role == Role::Remote {
		// A path on another machine: only its shape can be checked here.
		return Ok(path);
	}
	if SYSTEM_EXACT.contains(&text.as_str()) {
		return Err(format!(
			"{text} is a system directory; choose a folder of its own for the {}",
			role.label()
		));
	}
	if SYSTEM_TREES.iter().any(|t| under(&path, t)) {
		return Err(format!("{text} is inside a system directory"));
	}
	if role == Role::Bind {
		// Inside the container these would cover the container's own files.
		if ["/opt", "/var", "/usr", "/root", "/srv", "/tmp"]
			.iter()
			.any(|t| under(&path, t))
		{
			return Err(format!("{text} is inside a system directory"));
		}
		return Ok(path);
	}
	if role != Role::Install && role != Role::Scratch && ephemeral(&path) {
		return Err(format!(
			"{text} is a temporary location (it is cleared), not a place for the {}",
			role.label()
		));
	}
	match fs::metadata(&path) {
		Ok(meta) if meta.is_dir() => {}
		Ok(_) => return Err(format!("{text} exists and is not a directory")),
		Err(_) => {
			if fs::symlink_metadata(&path).is_ok() {
				return Err(format!("{text} is a symbolic link that leads nowhere"));
			}
			if role == Role::Scratch {
				// Scratch lives on the compute nodes; this machine may not have it.
				return Ok(path);
			}
			let ancestor = existing_ancestor(&path);
			if !fs::metadata(&ancestor).map(|m| m.is_dir()).unwrap_or(false) {
				return Err(format!(
					"{text} cannot be created: {} is not a directory",
					ancestor.display()
				));
			}
			if role != Role::Install && !ctx.create {
				return Err(format!(
					"{text} does not exist; create it, or set PYP_CREATE=true to have it created"
				));
			}
			if !ctx.root && !writable(&ancestor) {
				return Err(format!(
					"{text} cannot be created: {} is not writable by {}",
					ancestor.display(),
					accounts::me()
				));
			}
		}
	}
	if role == Role::Install && !ctx.root && path.is_dir() && !writable(&path) {
		return Err(format!("{text} is not writable by {}", accounts::me()));
	}
	if matches!(role, Role::Local | Role::SharedData | Role::Storage) {
		if let Some(service) = &ctx.service {
			if let Some(blocked) = blocked_for(fsx_parent(&path), service, &ctx.service_groups) {
				return Err(format!(
					"the account {} cannot reach {text}: it may not pass through {}. To let it through, {}",
					service.name,
					blocked.at.display(),
					let_through_hint(&service.name, &blocked.at)
				));
			}
		}
	}
	Ok(path)
}

fn fsx_parent(path: &Path) -> &Path {
	path.parent().unwrap_or(Path::new("/"))
}

/// The capacity a role wants from its filesystem, in KiB, with the words for it and the
/// setting that accepts less.
pub fn wanted_capacity(role: Role) -> Option<(u64, &'static str, &'static str)> {
	match role {
		Role::Storage => Some((1 << 30, "one terabyte", "PYP_STORAGE_OK")),
		Role::Install | Role::Local => Some((100 << 20, "one hundred gigabytes", "PYP_HERE_OK")),
		_ => None,
	}
}

/// "It has 212.4 GiB total capacity", when that is less than the role wants.
pub fn too_small(role: Role, path: &Path) -> Option<String> {
	let (want, words, _) = wanted_capacity(role)?;
	let (total, _) = space_kib(path)?;
	if total >= want {
		return None;
	}
	Some(format!(
		"{} is on a filesystem with {:.1} GiB in total, less than the {words} recommended for the {}",
		path.display(),
		total as f64 / 1024.0 / 1024.0,
		role.label()
	))
}

/// Data folders: absolute paths separated by colons, none of them a system directory.
pub fn binds(raw: &str) -> Result<Vec<PathBuf>, String> {
	let mut out = Vec::new();
	for part in raw.split(':') {
		if part.trim().is_empty() {
			continue;
		}
		match directory(Role::Bind, part, &Context::default()) {
			Ok(path) => out.push(path),
			Err(why) => {
				return Err(format!(
					"{why}. Choose the folder that holds the microscopy data, or leave the data folders blank"
				))
			}
		}
	}
	Ok(out)
}

/// A host name or address: letters, digits, dots, hyphens, colons (IPv6).
pub fn host(raw: &str) -> Result<String, String> {
	let text = raw.trim();
	if text.is_empty() {
		return Err("no host name was given".to_string());
	}
	let ok = text.len() <= 253
		&& !text.starts_with('-')
		&& text
			.chars()
			.all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | ':' | '_'));
	if !ok {
		return Err(format!("\"{text}\" is not a host name"));
	}
	Ok(text.to_string())
}

/// A public domain name for HTTPS.
pub fn domain(raw: &str) -> Result<String, String> {
	let text = host(raw)?;
	if text.contains(':') || !text.contains('.') {
		return Err(format!(
			"\"{text}\" is not a domain name such as nextpyp.example.org"
		));
	}
	Ok(text)
}

/// The address the cluster uses to reach the website.
pub fn url(raw: &str) -> Result<String, String> {
	let text = raw.trim();
	let rest = text
		.strip_prefix("http://")
		.or_else(|| text.strip_prefix("https://"))
		.ok_or_else(|| format!("\"{text}\" does not start with http:// or https://"))?;
	let authority = rest.split('/').next().unwrap_or("");
	let name = authority.rsplit_once(':').map(|(h, _)| h).unwrap_or(authority);
	if name.is_empty()
		|| text
			.chars()
			.any(|c| c.is_whitespace() || c.is_control() || c == '\'' || c == '"')
	{
		return Err(format!("\"{text}\" is not a URL"));
	}
	host(name.trim_matches(|c| c == '[' || c == ']'))?;
	Ok(text.to_string())
}

pub fn account_name(raw: &str, what: &str) -> Result<String, String> {
	let text = raw.trim();
	if !accounts::valid_name(text) {
		return Err(format!(
			"\"{text}\" is not {what} name: use a letter or underscore, then letters, digits, _ or -"
		));
	}
	Ok(text.to_string())
}

pub fn one_of(raw: &str, allowed: &[&str], what: &str) -> Result<String, String> {
	let text = raw.trim();
	if allowed.contains(&text) {
		Ok(text.to_string())
	} else {
		Err(format!(
			"\"{text}\" is not a value for {what}; use one of: {}",
			allowed.join(", ")
		))
	}
}

#[cfg(test)]
mod tests {
	use super::*;

	fn scratch(name: &str) -> PathBuf {
		// Under the build tree, not /tmp: a temporary location is refused for most roles.
		let base = std::env::var_os("CARGO_TARGET_DIR")
			.map(PathBuf::from)
			.unwrap_or_else(|| std::env::current_dir().unwrap().join("target"));
		let dir = base.join(format!("np-check-{}-{name}", std::process::id()));
		let _ = fs::remove_dir_all(&dir);
		fs::create_dir_all(&dir).unwrap();
		dir
	}

	#[test]
	fn paths_are_cleaned_or_explained() {
		assert_eq!(normalise(" /data//lab/ ").unwrap(), PathBuf::from("/data/lab"));
		assert_eq!(normalise("/data/./lab").unwrap(), PathBuf::from("/data/lab"));
		assert!(normalise("data/lab").unwrap_err().contains("absolute"));
		assert!(normalise("/data/../etc").unwrap_err().contains(".."));
		assert!(normalise("").is_err());
		assert!(normalise("/a\nb").is_err());
	}

	#[test]
	fn system_and_temporary_places_are_refused() {
		let ctx = Context {
			create: true,
			..Context::default()
		};
		for bad in [
			"/",
			"/etc",
			"/usr",
			"/home",
			"/etc/nextpyp",
			"/proc/1",
			"/usr/bin/x",
		] {
			let err = directory(Role::Storage, bad, &ctx).unwrap_err();
			assert!(err.contains("system directory"), "{bad}: {err}");
		}
		assert!(directory(Role::Storage, "/tmp/lab", &ctx)
			.unwrap_err()
			.contains("temporary"));
		assert!(directory(Role::Storage, "/data/my lab", &ctx)
			.unwrap_err()
			.contains("space"));
		assert!(directory(Role::Storage, "/data/a:b", &ctx)
			.unwrap_err()
			.contains("colon"));
		// The install directory may be temporary (that is a question, not a refusal).
		assert!(ephemeral(Path::new("/tmp/x")));
		assert!(ephemeral(Path::new("/home/a/Downloads/nextpyp")));
		assert!(!ephemeral(Path::new("/home/a/DownloadsOld")));
	}

	#[test]
	fn a_directory_must_exist_or_be_creatable() {
		let dir = scratch("dirs");
		let ctx = Context::default();
		let creating = Context {
			create: true,
			..Context::default()
		};
		fs::write(dir.join("file"), "x").unwrap();
		let file = dir.join("file").display().to_string();
		assert!(directory(Role::Storage, &file, &creating)
			.unwrap_err()
			.contains("not a directory"));
		let below_file = format!("{file}/sub");
		assert!(directory(Role::Storage, &below_file, &creating)
			.unwrap_err()
			.contains("cannot be created"));
		let missing = dir.join("new/deeper").display().to_string();
		assert!(directory(Role::Storage, &missing, &ctx)
			.unwrap_err()
			.contains("PYP_CREATE=true"));
		assert_eq!(
			directory(Role::Storage, &missing, &creating).unwrap(),
			dir.join("new/deeper")
		);
		// Scratch need not exist here; a remote path is only checked for shape.
		assert!(directory(Role::Scratch, "/scratch/nextpyp-not-here", &ctx).is_ok());
		assert!(directory(Role::Remote, "/usr/bin", &ctx).is_ok());
		std::os::unix::fs::symlink(dir.join("nowhere"), dir.join("dangling")).unwrap();
		assert!(directory(
			Role::Storage,
			&dir.join("dangling").display().to_string(),
			&creating
		)
		.unwrap_err()
		.contains("leads nowhere"));
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_folder_the_service_account_cannot_reach_is_named() {
		let dir = scratch("reach");
		let private = dir.join("private");
		fs::create_dir_all(private.join("inner")).unwrap();
		crate::fsx::set_mode(&private, 0o700).unwrap();
		let other = Passwd {
			name: "svc".to_string(),
			uid: 4_000_000,
			gid: 4_000_000,
			home: PathBuf::from("/"),
			shell: String::new(),
		};
		let blocked = blocked_ancestor(&private.join("inner"), &other, &[]);
		// Either this test's own tree is closed to others higher up, or `private` is the block.
		assert!(blocked.is_some());
		let ctx = Context {
			service: Some(other),
			create: true,
			..Context::default()
		};
		let err = directory(
			Role::Local,
			&private.join("inner/local").display().to_string(),
			&ctx,
		)
		.unwrap_err();
		assert!(err.contains("cannot reach"), "{err}");
		crate::fsx::set_mode(&private, 0o755).unwrap();
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn the_system_is_asked_when_this_process_is_the_account() {
		// Reported by sites whose lab folder is closed to others (mode 770, or an
		// access-control list): what counts is whether the account gets through, and the
		// kernel is the one that knows.
		let dir = scratch("asked");
		let closed = dir.join("closed");
		fs::create_dir_all(closed.join("inner")).unwrap();
		let me = accounts::passwd(&accounts::me()).expect("the test account exists");
		assert_eq!(blocked_for(&closed.join("inner"), &me, &[]), None);
		// A folder that does not exist yet is not a refusal: it will be made for the account.
		assert_eq!(blocked_for(&closed.join("inner/not-yet/deeper"), &me, &[]), None);
		crate::fsx::set_mode(&closed, 0o600).unwrap();
		let blocked =
			blocked_for(&closed.join("inner"), &me, &[]).expect("a folder without x stops its owner too");
		assert_eq!(blocked.at, closed);
		assert!(blocked.certain);
		crate::fsx::set_mode(&closed, 0o755).unwrap();
		let hint = let_through_hint("svc", &closed);
		assert!(
			hint.contains("setfacl -m u:svc:x") && hint.contains("chmod o+x"),
			"{hint}"
		);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn a_database_file_of_another_account_is_found() {
		let dir = scratch("dbowner");
		let db = dir.join("db");
		fs::create_dir_all(&db).unwrap();
		fs::write(db.join("WiredTiger.wt"), b"x").unwrap();
		let mine = fs::metadata(&db).unwrap().uid();
		assert_eq!(foreign_database_file(&db, mine), None);
		// Seen from any other account, the folder itself is the first thing that is not its own.
		let (path, owner) = foreign_database_file(&db, mine + 1).unwrap();
		assert_eq!(path, db);
		assert!(!owner.is_empty());
		assert_eq!(foreign_database_file(&dir.join("no-db-yet"), mine), None);
		fs::remove_dir_all(dir).unwrap();
	}

	#[test]
	fn binds_hosts_and_urls() {
		assert_eq!(
			binds("/data/a:/data/b:").unwrap(),
			vec![PathBuf::from("/data/a"), PathBuf::from("/data/b")]
		);
		assert!(binds("").unwrap().is_empty());
		assert!(binds("/data/a:relative").unwrap_err().contains("absolute"));
		assert!(binds("/data/a:/etc").unwrap_err().contains("system directory"));
		assert!(binds("/").is_err());
		assert!(host("login01.cluster.edu").is_ok());
		assert!(host("a b").is_err());
		assert!(host("-oProxyCommand=x").is_err());
		assert!(domain("nextpyp.example.org").is_ok());
		assert!(domain("localhost").is_err());
		assert!(domain("user@host.org").is_err());
		assert!(url("http://web01:8080").is_ok());
		assert!(url("https://nextpyp.example.org/").is_ok());
		assert!(url("ftp://x").is_err());
		assert!(url("http://").is_err());
		assert!(url("http://a b").is_err());
		assert!(account_name("nextpyp", "an account").is_ok());
		assert!(account_name("next pyp", "an account").is_err());
		assert!(one_of("login", &["none", "login"], "PYP_AUTH").is_ok());
		assert!(one_of("maybe", &["none", "login"], "PYP_AUTH")
			.unwrap_err()
			.contains("none, login"));
	}

	#[test]
	fn mountinfo_is_read() {
		let text = "36 35 98:0 / / rw,noatime shared:1 - ext4 /dev/root rw\n\
			40 36 0:33 / /data rw,nosuid shared:5 - nfs4 server:/export rw,vers=4.2\n\
			41 36 0:34 / /my\\040disk rw - xfs /dev/sdb rw\n\
			broken line\n";
		let m = parse_mountinfo(text);
		assert_eq!(m.len(), 3);
		assert_eq!(mount_of(&m, Path::new("/data/lab")).unwrap().fstype, "nfs4");
		assert_eq!(mount_of(&m, Path::new("/home/x")).unwrap().fstype, "ext4");
		assert_eq!(m[2].point, PathBuf::from("/my disk"));
		assert!(m[1].options.contains("nosuid"));
		assert!(network_fs("nfs4") && !network_fs("xfs"));
	}

	#[test]
	fn small_filesystems_are_described() {
		assert!(wanted_capacity(Role::Bind).is_none());
		assert_eq!(wanted_capacity(Role::Storage).unwrap().2, "PYP_STORAGE_OK");
		// /proc reports no capacity at all: the message, not a crash.
		if let Some(msg) = too_small(Role::Storage, Path::new("/proc")) {
			assert!(msg.contains("less than the one terabyte"), "{msg}");
		}
	}
}
