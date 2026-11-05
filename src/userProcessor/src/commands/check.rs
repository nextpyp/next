use std::env;
use std::path::Path;

use anyhow::{bail, Result};
use gumdrop::Options;


#[derive(Options)]
pub struct Args {
	// no args; --expect-uid is checked before dispatch
}


pub fn run(_quiet: bool, _args: Args) -> Result<()> {
	let uid = users::get_current_uid();
	let euid = users::get_effective_uid();
	let gid = users::get_effective_gid();
	let groups = current_groups();
	let home = env::var("HOME").unwrap_or_default();
	let path = env::var("PATH").unwrap_or_default();
	println!("uid: {uid}");
	println!("euid: {euid}");
	println!("gid: {gid}");
	println!("groups: {}", groups.iter().map(|g| g.to_string()).collect::<Vec<_>>().join(" "));
	println!("HOME: {home}");
	println!("PATH: {path}");
	let home_path = Path::new(&home);
	if home.is_empty() || !home_path.is_dir() {
		bail!("HOME is missing: {home}");
	}
	if !writable_dir(home_path) {
		bail!("HOME is not writable: {home}");
	}
	Ok(())
}


fn writable_dir(path: &Path) -> bool {
	let probe = path.join(".nextpyp-home-probe");
	match std::fs::OpenOptions::new().write(true).create_new(true).open(&probe) {
		Ok(_) => {
			let _ = std::fs::remove_file(&probe);
			true
		}
		Err(_) => false,
	}
}


fn current_groups() -> Vec<u32> {
	let mut buf = vec![0u32; 128];
	let n = unsafe { libc::getgroups(buf.len() as i32, buf.as_mut_ptr()) };
	if n < 0 {
		return Vec::new();
	}
	buf.truncate(n as usize);
	buf
}
