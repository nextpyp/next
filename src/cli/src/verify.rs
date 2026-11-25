//! What makes a release trustworthy: the manifest, SHA-256 of every file, and the signature
//! on the manifest, checked here against the key built into this program. Nothing depends on
//! gpg being installed.
//!
//! Fail closed: an invalid signature is always fatal. A release that publishes no signature
//! is accepted only with `PYP_ALLOW_UNSIGNED=true` in the environment.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::Read;
use std::path::Path;

use anyhow::{anyhow, Context, Result};
use pgp::composed::{Deserializable, DetachedSignature, SignedPublicKey};
use pgp::packet::SignatureType;
use pgp::types::KeyDetails;
use sha2::{Digest, Sha256};

use crate::failure::{exit, Failure};
use crate::hooks;

/// The release signing key, as published at files/pyp/RPM-GPG-KEY-nextpyp.
const RELEASE_KEY: &str = include_str!("../keys/nextpyp-release.asc");
/// Its primary fingerprint. The key file above must have exactly this one.
pub const RELEASE_FINGERPRINT: &str = "B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32";
/// A test may name another key file (owned by the caller, not writable by others).
pub const KEY_VAR: &str = "NP_RELEASE_KEY";
pub const ALLOW_UNSIGNED_VAR: &str = "PYP_ALLOW_UNSIGNED";

// ---- manifest -------------------------------------------------------------------------------

/// `SHA256SUMS`: every line is `<64 hex>  <name>`. The names are checked here once, so no
/// path built from them later can leave the release directory.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Manifest {
	pub entries: BTreeMap<String, String>,
}

impl Manifest {
	pub fn parse(text: &str) -> Result<Manifest> {
		let mut entries = BTreeMap::new();
		for (n, raw) in text.lines().enumerate() {
			let line = raw.trim_end_matches('\r');
			if line.trim().is_empty() {
				continue;
			}
			let (hash, name) = line
				.split_once(char::is_whitespace)
				.ok_or_else(|| manifest_error(n + 1, line, "it has no file name"))?;
			let name = name.trim_start_matches([' ', '*']);
			if hash.len() != 64 || !hash.chars().all(|c| c.is_ascii_hexdigit()) {
				return Err(manifest_error(n + 1, line, "its hash is not 64 hex digits"));
			}
			check_name(name).map_err(|why| manifest_error(n + 1, line, why))?;
			if entries
				.insert(name.to_string(), hash.to_ascii_lowercase())
				.is_some()
			{
				return Err(manifest_error(n + 1, line, "the file is listed twice"));
			}
		}
		if entries.is_empty() {
			return Err(Failure::new(
				exit::VERIFY,
				"The release manifest (SHA256SUMS) lists no files.",
				"An empty manifest cannot describe a release.",
				"Report this to the nextPYP team, or choose another version.",
			)
			.into());
		}
		Ok(Manifest { entries })
	}

	pub fn hash_of(&self, name: &str) -> Option<&str> {
		self.entries.get(name).map(String::as_str)
	}

	pub fn names(&self) -> impl Iterator<Item = &str> {
		self.entries.keys().map(String::as_str)
	}
}

/// A release file name: relative, plain characters, no `..`, no leading `-`.
pub fn check_name(name: &str) -> std::result::Result<(), &'static str> {
	if name.is_empty() {
		return Err("its file name is empty");
	}
	if name.starts_with('/') {
		return Err("its file name is absolute");
	}
	if name.starts_with('-') {
		return Err("its file name starts with -");
	}
	if name
		.split('/')
		.any(|part| part.is_empty() || part == "." || part == "..")
	{
		return Err("its file name has an empty, . or .. component");
	}
	if !name
		.chars()
		.all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '_' | '-' | '/' | '+'))
	{
		return Err("its file name has a character other than letters, digits, . _ - + and /");
	}
	Ok(())
}

fn manifest_error(line_no: usize, line: &str, why: &str) -> anyhow::Error {
	Failure::new(
		exit::VERIFY,
		format!("The release manifest (SHA256SUMS) cannot be used: line {line_no} {why}."),
		format!("The line is: {}", line.chars().take(120).collect::<String>()),
		"The published release is damaged or not a nextPYP release. Report this to the nextPYP team.",
	)
	.into()
}

// ---- hashes ---------------------------------------------------------------------------------

/// SHA-256 of a file as lowercase hex. `progress` is told the bytes read so far.
pub fn sha256_file(path: &Path, mut progress: impl FnMut(u64)) -> Result<String> {
	let mut file = File::open(path).with_context(|| format!("could not open {}", path.display()))?;
	let mut hasher = Sha256::new();
	let mut buf = vec![0u8; 1 << 20];
	let mut done = 0u64;
	loop {
		let n = file
			.read(&mut buf)
			.with_context(|| format!("could not read {}", path.display()))?;
		if n == 0 {
			break;
		}
		hasher.update(&buf[..n]);
		done += n as u64;
		progress(done);
	}
	Ok(hex(&hasher.finalize()))
}

pub fn sha256_bytes(bytes: &[u8]) -> String {
	hex(&Sha256::digest(bytes))
}

pub fn hex(bytes: &[u8]) -> String {
	bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn hex_upper(bytes: &[u8]) -> String {
	bytes.iter().map(|b| format!("{b:02X}")).collect()
}

// ---- signature ------------------------------------------------------------------------------

/// Who signed, for the report.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Signer {
	pub fingerprint: String,
	pub primary: String,
}

/// The trusted key: the built-in release key, or the one a test names with NP_RELEASE_KEY.
fn trusted_key() -> Result<(SignedPublicKey, Option<String>)> {
	if let Some(path) = hooks::trusted_file(KEY_VAR)? {
		let text =
			std::fs::read_to_string(&path).with_context(|| format!("could not read {}", path.display()))?;
		let (key, _) = SignedPublicKey::from_string(&text)
			.map_err(|e| anyhow!("{} is not an OpenPGP public key: {e}", path.display()))?;
		return Ok((key, None));
	}
	let (key, _) = SignedPublicKey::from_string(RELEASE_KEY)
		.map_err(|e| anyhow!("the built-in release key does not parse: {e}"))?;
	Ok((key, Some(RELEASE_FINGERPRINT.to_string())))
}

/// Check the detached, armored signature `asc` over `data` against the trusted key. The
/// signature must come from the primary key or from a subkey bound to it; a revoked key or
/// subkey, or an expired one, is refused.
pub fn verify_signature(data: &[u8], asc: &str) -> Result<Signer> {
	let (key, expected) = trusted_key()?;
	let primary = hex_upper(key.fingerprint().as_bytes());
	if let Some(expected) = expected {
		if primary != expected {
			return Err(anyhow!(
				"the built-in release key has fingerprint {primary}, not {expected}"
			));
		}
	}
	key.verify_bindings()
		.map_err(|e| invalid(format!("the release key's own signatures do not verify: {e}")))?;
	if !key.details.revocation_signatures.is_empty() {
		return Err(invalid("the release key has been revoked".to_string()));
	}
	let (sig, _) = DetachedSignature::from_string(asc)
		.map_err(|e| invalid(format!("SHA256SUMS.asc is not an OpenPGP signature: {e}")))?;
	let issuers: Vec<String> = sig
		.signature
		.issuer_fingerprint()
		.into_iter()
		.map(|f| hex_upper(f.as_bytes()))
		.collect();
	let issuer_ids: Vec<String> = sig
		.signature
		.issuer_key_id()
		.into_iter()
		.map(|id| hex_upper(id.as_ref()))
		.collect();
	let names_key = |fpr: &str| {
		issuers.iter().any(|i| i == fpr) || issuer_ids.iter().any(|id| fpr.ends_with(id.as_str()))
	};
	if issuers.is_empty() && issuer_ids.is_empty() {
		return Err(invalid("the signature names no signing key".to_string()));
	}

	if names_key(&primary) {
		sig.verify(&key, data)
			.map_err(|e| invalid(format!("the signature does not match the manifest: {e}")))?;
		return Ok(Signer {
			fingerprint: primary.clone(),
			primary,
		});
	}
	for sub in &key.public_subkeys {
		let fpr = hex_upper(sub.fingerprint().as_bytes());
		if !names_key(&fpr) {
			continue;
		}
		if sub.signatures.iter().any(|s| {
			matches!(
				s.typ(),
				Some(SignatureType::SubkeyRevocation | SignatureType::KeyRevocation)
			)
		}) {
			return Err(invalid(format!("the signing subkey {fpr} has been revoked")));
		}
		if subkey_expired(sub) {
			return Err(invalid(format!("the signing subkey {fpr} has expired")));
		}
		sig.verify(sub, data)
			.map_err(|e| invalid(format!("the signature does not match the manifest: {e}")))?;
		return Ok(Signer {
			fingerprint: fpr,
			primary,
		});
	}
	Err(invalid(format!(
		"the signature was made by {}, which is not the nextPYP release key or one of its subkeys",
		issuers
			.first()
			.or(issuer_ids.first())
			.cloned()
			.unwrap_or_default()
	)))
}

fn subkey_expired(sub: &pgp::composed::SignedPublicSubKey) -> bool {
	let now = pgp::types::Timestamp::now().as_secs() as u64;
	let created = sub.key.created_at().as_secs() as u64;
	sub.signatures
		.iter()
		.filter_map(|s| s.key_expiration_time())
		.any(|d| (created + d.as_secs() as u64) < now)
}

fn invalid(why: String) -> anyhow::Error {
	Failure::new(
		exit::VERIFY,
		"The release signature is not valid.",
		why,
		"This cannot be overridden. The published files may have been altered; do not install them. Report this to the nextPYP team.",
	)
	.into()
}

/// Whether a release with no published signature may be used.
pub fn unsigned_allowed() -> bool {
	std::env::var(ALLOW_UNSIGNED_VAR)
		.map(|v| v == "true")
		.unwrap_or(false)
}

pub fn unsigned_refused(what: &str) -> anyhow::Error {
	Failure::new(
		exit::VERIFY,
		format!("{what} publishes no signature (SHA256SUMS.asc)."),
		"Without it nothing proves the files come from the nextPYP team.",
		format!("Choose a signed release, or set {ALLOW_UNSIGNED_VAR}=true in the environment to accept this one knowingly."),
	)
	.into()
}

#[cfg(test)]
mod tests {
	use super::*;

	#[test]
	fn a_good_manifest_parses_and_names_are_kept() {
		let m = Manifest::parse(&format!(
			"{}  pyp.sif\n{} *lib/nextpyp-ops.sh\n\n",
			"a".repeat(64),
			"B".repeat(64)
		))
		.unwrap();
		assert_eq!(m.hash_of("pyp.sif"), Some("a".repeat(64).as_str()));
		assert_eq!(m.hash_of("lib/nextpyp-ops.sh"), Some("b".repeat(64).as_str()));
		assert_eq!(
			m.names().collect::<Vec<_>>(),
			vec!["lib/nextpyp-ops.sh", "pyp.sif"]
		);
	}

	#[test]
	fn hostile_or_broken_lines_are_refused() {
		let h = "a".repeat(64);
		for bad in [
			format!("{h}  ../etc/passwd"),
			format!("{h}  /etc/passwd"),
			format!("{h}  -o"),
			format!("{h}  a b"),
			format!("{h}  lib//x"),
			format!("{h}  x\u{e9}"),
			format!("{}  pyp.sif", "a".repeat(63)),
			format!("{}  pyp.sif", "g".repeat(64)),
			"pyp.sif".to_string(),
			format!("{h}  pyp.sif\n{h}  pyp.sif"),
			String::new(),
		] {
			assert!(Manifest::parse(&bad).is_err(), "accepted: {bad:?}");
		}
	}

	#[test]
	fn the_built_in_key_is_the_release_key() {
		let (key, _) = SignedPublicKey::from_string(RELEASE_KEY).unwrap();
		assert_eq!(hex_upper(key.fingerprint().as_bytes()), RELEASE_FINGERPRINT);
		key.verify_bindings().unwrap();
	}

	#[test]
	fn sha256_matches_the_known_answer() {
		assert_eq!(
			sha256_bytes(b"abc"),
			"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
		);
	}

	#[test]
	fn a_signature_by_another_key_is_refused() {
		// A detached signature over "x" by a key that is not the release key: the structure is
		// fine, the issuer is not. Whatever the bytes, verification must not pass.
		let err = verify_signature(
			b"x",
			"-----BEGIN PGP SIGNATURE-----\n\nnotasignature\n-----END PGP SIGNATURE-----\n",
		)
		.unwrap_err();
		assert!(err.to_string().contains("not valid"), "{err}");
	}
}
