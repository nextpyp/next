
use std::io::Cursor;

use anyhow::{anyhow, bail, Context, Result};
use byteorder::{BigEndian, ReadBytesExt, WriteBytesExt};


#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RequestEnvelope {
	pub id: u32,
	pub request: Request
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Request {

	Ping,

	/// launch a new process
	Exec(ExecRequest),

	/// query the status of a process launched with Exec
	Status {
		pid: u32
	},

	/// send a chunk to the stdin of a process launched with Exec
	WriteStdin {
		pid: u32,
		chunk: Vec<u8>
	},

	/// send a chunk to the stdin of a process launched with Exec
	CloseStdin {
		pid: u32
	},

	/// send SIGTERM to a process launched with Exec
	Kill {
		signal: KillSignal,
		pid: u32,
		process_group: bool
	},

	/// lookup the username for a uid
	Username {
		uid: u32
	},

	/// lookup the uid for a username
	Uid {
		username: String
	},

	/// lookup the groupname for a gid
	Groupname {
		gid: u32
	},

	/// lookup the gid for a groupname
	Gid {
		groupname: String
	},

	/// lookup the gids for a uid
	Gids {
		uid: u32
	},

	/// run stat() on a filesystem path
	Stat {
		path: String
	}
}

impl Request {
	const ID_PING: u32 = 1;
	const ID_EXEC: u32 = 2;
	const ID_STATUS: u32 = 3;
	const ID_WRITE_STDIN: u32 = 4;
	const ID_CLOSE_STDIN: u32 = 5;
	const ID_KILL: u32 = 6;
	const ID_USERNAME: u32 = 7;
	const ID_UID: u32 = 8;
	const ID_GROUPNAME: u32 = 9;
	const ID_GID: u32 = 10;
	const ID_GIDS: u32 = 11;
	const ID_STAT: u32 = 12;
}


#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ExecRequest {
	pub program: String,
	pub args: Vec<String>,
	pub dir: Option<String>,
	pub envvars: Vec<(String,String)>,
	pub stdin: ExecStdin,
	pub stdout: ExecStdout,
	pub stderr: ExecStderr,
	pub stream_fin: bool
}


#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ExecStdin {
	Stream,
	Ignore
}

impl ExecStdin {
	const ID_STREAM: u32 = 1;
	const ID_IGNORE: u32 = 2;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ExecStdout {
	Stream,
	Write {
		path: String
	},
	Log,
	Ignore
}

impl ExecStdout {
	const ID_STREAM: u32 = 1;
	const ID_WRITE: u32 = 2;
	const ID_LOG: u32 = 3;
	const ID_IGNORE: u32 = 4;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ExecStderr {
	Stream,
	Write {
		path: String
	},
	Merge,
	Log,
	Ignore
}

impl ExecStderr {
	const ID_STREAM: u32 = 1;
	const ID_WRITE: u32 = 2;
	const ID_MERGE: u32 = 3;
	const ID_LOG: u32 = 4;
	const ID_IGNORE: u32 = 5;
}


#[derive(Debug, Clone, PartialEq, Eq)]
pub enum KillSignal {
	Interrupt,
	Terminate,
	Kill
}

impl KillSignal {

	pub fn name(&self) -> &'static str {
		match self {
			Self::Interrupt => "SIGINT",
			Self::Terminate => "SIGTERM",
			Self::Kill => "SIGKILL"
		}
	}

	fn from(s: &str) -> Option<Self> {
		if Self::Interrupt.name() == s {
			Some(Self::Interrupt)
		} else if Self::Terminate.name() == s {
			Some(Self::Terminate)
		} else if Self::Kill.name() == s {
			Some(Self::Kill)
		} else {
			None
		}
	}
}


impl RequestEnvelope {

	pub fn encode(&self) -> Result<Vec<u8>> {
		let mut out = Vec::<u8>::new();

		out.write_u32::<BigEndian>(self.id)?;

		match &self.request {

			Request::Ping => {
				// only need the type id
				out.write_u32::<BigEndian>(Request::ID_PING)?
			}

			Request::Exec(request) => {
				out.write_u32::<BigEndian>(Request::ID_EXEC)?;
				out.write_utf8(&request.program)?;
				out.write_vec(&request.args, |out, item| {
					out.write_utf8(item)
				})?;
				out.write_option(&request.dir, |out, item| {
					out.write_utf8(item)
				})?;
				out.write_vec(&request.envvars, |out, (k, v)| {
					out.write_utf8(k)?;
					out.write_utf8(v)?;
					Ok(())
				})?;
				match &request.stdin {
					ExecStdin::Stream => {
						out.write_u32::<BigEndian>(ExecStdin::ID_STREAM)?;
					}
					ExecStdin::Ignore => {
						out.write_u32::<BigEndian>(ExecStdin::ID_IGNORE)?;
					}
				}
				match &request.stdout {
					ExecStdout::Stream => {
						out.write_u32::<BigEndian>(ExecStdout::ID_STREAM)?;
					}
					ExecStdout::Write { path } => {
						out.write_u32::<BigEndian>(ExecStdout::ID_WRITE)?;
						out.write_utf8(path)?;
					}
					ExecStdout::Log => {
						out.write_u32::<BigEndian>(ExecStdout::ID_LOG)?;
					}
					ExecStdout::Ignore => {
						out.write_u32::<BigEndian>(ExecStdout::ID_IGNORE)?;
					}
				}
				match &request.stderr {
					ExecStderr::Stream => {
						out.write_u32::<BigEndian>(ExecStderr::ID_STREAM)?;
					}
					ExecStderr::Write { path } => {
						out.write_u32::<BigEndian>(ExecStderr::ID_WRITE)?;
						out.write_utf8(path)?;
					}
					ExecStderr::Merge => {
						out.write_u32::<BigEndian>(ExecStderr::ID_MERGE)?;
					}
					ExecStderr::Log => {
						out.write_u32::<BigEndian>(ExecStderr::ID_LOG)?;
					}
					ExecStderr::Ignore => {
						out.write_u32::<BigEndian>(ExecStderr::ID_IGNORE)?;
					}
				}
				out.write_bool(request.stream_fin)?;
			}

			Request::Status { pid } => {
				out.write_u32::<BigEndian>(Request::ID_STATUS)?;
				out.write_u32::<BigEndian>(*pid)?;
			}

			Request::WriteStdin { pid, chunk } => {
				out.write_u32::<BigEndian>(Request::ID_WRITE_STDIN)?;
				out.write_u32::<BigEndian>(*pid)?;
				out.write_bytes(chunk)?;
			}

			Request::CloseStdin { pid} => {
				out.write_u32::<BigEndian>(Request::ID_CLOSE_STDIN)?;
				out.write_u32::<BigEndian>(*pid)?;
			}

			Request::Kill { signal, pid, process_group } => {
				out.write_u32::<BigEndian>(Request::ID_KILL)?;
				out.write_utf8(signal.name())?;
				out.write_u32::<BigEndian>(*pid)?;
				out.write_bool(*process_group)?;
			}

			Request::Username { uid } => {
				out.write_u32::<BigEndian>(Request::ID_USERNAME)?;
				out.write_u32::<BigEndian>(*uid)?;
			}

			Request::Uid { username } => {
				out.write_u32::<BigEndian>(Request::ID_UID)?;
				out.write_utf8(username)?;
			}

			Request::Groupname { gid } => {
				out.write_u32::<BigEndian>(Request::ID_GROUPNAME)?;
				out.write_u32::<BigEndian>(*gid)?;
			}

			Request::Gid { groupname } => {
				out.write_u32::<BigEndian>(Request::ID_GID)?;
				out.write_utf8(groupname)?;
			}

			Request::Gids { uid } => {
				out.write_u32::<BigEndian>(Request::ID_GIDS)?;
				out.write_u32::<BigEndian>(*uid)?;
			}

			Request::Stat { path } => {
				out.write_u32::<BigEndian>(Request::ID_STAT)?;
				out.write_utf8(path)?;
			}
		}

		Ok(out)
	}

	pub fn decode(msg: impl AsRef<[u8]>) -> std::result::Result<Self,(anyhow::Error,Option<u32>)> {

		let msg = msg.as_ref();
		let mut reader = Cursor::new(msg);

		let request_id = reader.read_u32::<BigEndian>()
			.context("Failed to read request id")
			.map_err(|e| (e, None))?;

		// read the request type id
		let type_id = reader.read_u32::<BigEndian>()
			.context("Failed to read request type id")
			.map_err(|e| (e, Some(request_id)))?;
		// NOTE: we can't match on constants here, so use if/elseif/else instead
		//       see: https://doc.rust-lang.org/unstable-book/language-features/inline-const-pat.html
		let request =
			if type_id == Request::ID_PING {
				Request::Ping
			} else if type_id == Request::ID_EXEC {
				Request::Exec(ExecRequest {
					program: reader.read_utf8().map_err(|e| (e, Some(request_id)))?,
					args: reader.read_vec(|r| r.read_utf8()).map_err(|e| (e, Some(request_id)))?,
					dir: reader.read_option(|r| r.read_utf8()).map_err(|e| (e, Some(request_id)))?,
					envvars: reader.read_vec(|r| {
						let k = r.read_utf8()?;
						let v = r.read_utf8()?;
						Ok((k, v))
					}).map_err(|e| (e, Some(request_id)))?,
					stdin: {
						let stdin_type_id = reader.read_u32::<BigEndian>()
							.context("Failed to read exec stdin type id")
							.map_err(|e| (e, Some(request_id)))?;
						if stdin_type_id == ExecStdin::ID_STREAM {
							ExecStdin::Stream
						} else if stdin_type_id == ExecStdin::ID_IGNORE {
							ExecStdin::Ignore
						} else {
							return Err((anyhow!("Unrecognized exec stdin type id: {}", stdin_type_id), Some(request_id)));
						}
					},
					stdout: {
						let stdout_type_id = reader.read_u32::<BigEndian>()
							.context("Failed to read exec stdout type id")
							.map_err(|e| (e, Some(request_id)))?;
						if stdout_type_id == ExecStdout::ID_STREAM {
							ExecStdout::Stream
						} else if stdout_type_id == ExecStdout::ID_WRITE {
							ExecStdout::Write {
								path: reader.read_utf8().map_err(|e| (e, Some(request_id)))?
							}
						} else if stdout_type_id == ExecStdout::ID_LOG {
							ExecStdout::Log
						} else if stdout_type_id == ExecStdout::ID_IGNORE {
							ExecStdout::Ignore
						} else {
							return Err((anyhow!("Unrecognized exec stdin type id: {}", stdout_type_id), Some(request_id)));
						}
					},
					stderr: {
						let stderr_type_id = reader.read_u32::<BigEndian>()
							.context("Failed to read exec stderr type id")
							.map_err(|e| (e, Some(request_id)))?;
						if stderr_type_id == ExecStderr::ID_STREAM {
							ExecStderr::Stream
						} else if stderr_type_id == ExecStderr::ID_WRITE {
							ExecStderr::Write {
								path: reader.read_utf8().map_err(|e| (e, Some(request_id)))?
							}
						} else if stderr_type_id == ExecStderr::ID_MERGE {
							ExecStderr::Merge
						} else if stderr_type_id == ExecStderr::ID_LOG {
							ExecStderr::Log
						} else if stderr_type_id == ExecStderr::ID_IGNORE {
							ExecStderr::Ignore
						} else {
							return Err((anyhow!("Unrecognized exec stdin type id: {}", stderr_type_id), Some(request_id)));
						}
					},
					stream_fin: reader.read_bool().map_err(|e| (e, Some(request_id)))?
				})
			} else if type_id == Request::ID_STATUS {
				Request::Status {
					pid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_WRITE_STDIN {
				Request::WriteStdin {
					pid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?,
					chunk: reader.read_bytes().map_err(|e| (e, Some(request_id)))?
				}
			} else if type_id == Request::ID_CLOSE_STDIN {
				Request::CloseStdin {
					pid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_KILL {
				Request::Kill {
					signal: {
						let signal_str = reader.read_utf8().map_err(|e| (e.into(), Some(request_id)))?;
						match KillSignal::from(&signal_str) {
							Some(s) => s,
							None => return Err((anyhow!("Unrecognized kill signal: {}", &signal_str), Some(request_id)))
						}
					},
					pid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?,
					process_group: reader.read_bool().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_USERNAME {
				Request::Username {
					uid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_UID {
				Request::Uid {
					username: reader.read_utf8().map_err(|e| (e, Some(request_id)))?
				}
			} else if type_id == Request::ID_GROUPNAME {
				Request::Groupname {
					gid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_GID {
				Request::Gid {
					groupname: reader.read_utf8().map_err(|e| (e, Some(request_id)))?
				}
			} else if type_id == Request::ID_GIDS {
				Request::Gids {
					uid: reader.read_u32::<BigEndian>().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else if type_id == Request::ID_STAT {
				Request::Stat {
					path: reader.read_utf8().map_err(|e| (e.into(), Some(request_id)))?
				}
			} else {
				return Err((anyhow!("Unrecognized request type id: {}", type_id), Some(request_id)));
			};

		Ok(RequestEnvelope {
			id: request_id,
			request,
		})
	}
}


#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResponseEnvelope {
	pub id: u32,
	pub response: Response
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Response {

	Error { reason: String },

	Pong,
	Exec(ExecResponse),
	ProcessEvent(ProcessEvent),
	Status(bool),

	// no response needed for kill

	Username(Option<String>),
	Uid(Option<u32>),
	Groupname(Option<String>),
	Gid(Option<u32>),
	Gids(Option<Vec<u32>>),
	Stat(StatResponse),
}

impl Response {
	const ID_ERROR: u32 = 1;
	const ID_PONG: u32 = 2;
	const ID_EXEC: u32 = 3;
	const ID_PROCESS_EVENT: u32 = 4;
	const ID_STATUS: u32 = 5;
	const ID_USERNAME: u32 = 6;
	const ID_UID: u32 = 7;
	const ID_GROUPNAME: u32 = 8;
	const ID_GID: u32 = 9;
	const ID_GIDS: u32 = 10;
	const ID_STAT: u32 = 11;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ExecResponse {
	Success {
		pid: u32
	},
	Failure {
		reason: String
	}
}

impl ExecResponse {
	const ID_SUCCESS: u32 = 1;
	const ID_FAILURE: u32 = 2;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProcessEvent {
	Console {
		kind: ConsoleKind,
		chunk: Vec<u8>
	},
	Fin {
		exit_code: Option<i32>
	}
}

impl ProcessEvent {
	const ID_CONSOLE: u32 = 1;
	const ID_FIN: u32 = 2;
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum ConsoleKind {
	Stdout,
	Stderr
}

impl ConsoleKind {

	pub const ID_STDOUT: u32 = 1;
	pub const ID_STDERR: u32 = 2;

	pub fn name(&self) -> &'static str {
		match self {
			Self::Stdout => "stdout",
			Self::Stderr => "stderr"
		}
	}
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StatResponse {
	NotFound,
	File {
		size: u64,
		meta: FilesystemMetadata
	},
	Dir {
		meta: FilesystemMetadata,
	},
	Symlink(StatSymlinkResponse),
	Other
}

impl StatResponse {
	const ID_NOT_FOUND: u32 = 1;
	const ID_FILE: u32 = 2;
	const ID_DIR: u32 = 3;
	const ID_SYMLINK: u32 = 4;
	const ID_OTHER: u32 = 5;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum StatSymlinkResponse {
	NotFound,
	File {
		size: u64,
		meta: FilesystemMetadata
	},
	Dir {
		meta: FilesystemMetadata,
	},
	Other
}

impl StatSymlinkResponse {
	const ID_NOT_FOUND: u32 = 1;
	const ID_FILE: u32 = 2;
	const ID_DIR: u32 = 3;
	const ID_OTHER: u32 = 4;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FilesystemMetadata {
	pub mode: u32,
	pub uid: u32,
	pub gid: u32
}


impl ResponseEnvelope {

	pub fn encode(&self) -> Result<Vec<u8>> {
		let mut out = Vec::<u8>::new();

		out.write_u32::<BigEndian>(self.id)?;

		match &self.response {

			Response::Error { reason } => {
				out.write_u32::<BigEndian>(Response::ID_ERROR)?;
				out.write_utf8(reason)?;
			}

			Response::Pong => {
				// only need the type id
				out.write_u32::<BigEndian>(Response::ID_PONG)?;
			}

			Response::Exec(response) => {
				out.write_u32::<BigEndian>(Response::ID_EXEC)?;
				match response {
					ExecResponse::Success { pid} => {
						out.write_u32::<BigEndian>(ExecResponse::ID_SUCCESS)?;
						out.write_u32::<BigEndian>(*pid)?;
					}
					ExecResponse::Failure { reason } => {
						out.write_u32::<BigEndian>(ExecResponse::ID_FAILURE)?;
						out.write_utf8(reason)?;
					}
				}
			}

			Response::ProcessEvent(event) => {
				out.write_u32::<BigEndian>(Response::ID_PROCESS_EVENT)?;
				match event {
					ProcessEvent::Console { kind, chunk } => {
						out.write_u32::<BigEndian>(ProcessEvent::ID_CONSOLE)?;
						out.write_u32::<BigEndian>(match kind {
							ConsoleKind::Stdout => ConsoleKind::ID_STDOUT,
							ConsoleKind::Stderr => ConsoleKind::ID_STDERR
						})?;
						out.write_bytes(chunk.as_slice())?;
					}
					ProcessEvent::Fin { exit_code } => {
						out.write_u32::<BigEndian>(ProcessEvent::ID_FIN)?;
						out.write_option(&exit_code, |out, exit_code| {
							out.write_i32::<BigEndian>(*exit_code)?;
							Ok(())
						})?
					}
				}
			}

			Response::Status(status) => {
				out.write_u32::<BigEndian>(Response::ID_STATUS)?;
				out.write_bool(*status)?;
			}

			Response::Username(username) => {
				out.write_u32::<BigEndian>(Response::ID_USERNAME)?;
				out.write_option(username, |out, username| {
					out.write_utf8(username)
				})?
			}

			Response::Uid(uid) => {
				out.write_u32::<BigEndian>(Response::ID_UID)?;
				out.write_option(uid, |out, uid| {
					out.write_u32::<BigEndian>(*uid)?;
					Ok(())
				})?
			}

			Response::Groupname(groupname) => {
				out.write_u32::<BigEndian>(Response::ID_GROUPNAME)?;
				out.write_option(groupname, |out, groupname| {
					out.write_utf8(groupname)
				})?
			}

			Response::Gid(gid) => {
				out.write_u32::<BigEndian>(Response::ID_GID)?;
				out.write_option(gid, |out, gid| {
					out.write_u32::<BigEndian>(*gid)?;
					Ok(())
				})?
			}

			Response::Gids(gids) => {
				out.write_u32::<BigEndian>(Response::ID_GIDS)?;
				out.write_option(gids, |out, gids| {
					out.write_vec(gids, |out, gid| {
						out.write_u32::<BigEndian>(*gid)?;
						Ok(())
					})
				})?
			}

			Response::Stat(response) => {
				out.write_u32::<BigEndian>(Response::ID_STAT)?;
				match response {
					StatResponse::NotFound => {
						out.write_u32::<BigEndian>(StatResponse::ID_NOT_FOUND)?;
					}
					StatResponse::File { size, meta } => {
						out.write_u32::<BigEndian>(StatResponse::ID_FILE)?;
						out.write_u64::<BigEndian>(*size)?;
						out.write_u32::<BigEndian>(meta.mode)?;
						out.write_u32::<BigEndian>(meta.uid)?;
						out.write_u32::<BigEndian>(meta.gid)?;
					}
					StatResponse::Dir { meta } => {
						out.write_u32::<BigEndian>(StatResponse::ID_DIR)?;
						out.write_u32::<BigEndian>(meta.mode)?;
						out.write_u32::<BigEndian>(meta.uid)?;
						out.write_u32::<BigEndian>(meta.gid)?;
					}
					StatResponse::Symlink(inner) => {
						out.write_u32::<BigEndian>(StatResponse::ID_SYMLINK)?;
						match inner {
							StatSymlinkResponse::NotFound => {
								out.write_u32::<BigEndian>(StatSymlinkResponse::ID_NOT_FOUND)?;
							}
							StatSymlinkResponse::File { size, meta } => {
								out.write_u32::<BigEndian>(StatSymlinkResponse::ID_FILE)?;
								out.write_u64::<BigEndian>(*size)?;
								out.write_u32::<BigEndian>(meta.mode)?;
								out.write_u32::<BigEndian>(meta.uid)?;
								out.write_u32::<BigEndian>(meta.gid)?;
							}
							StatSymlinkResponse::Dir { meta } => {
								out.write_u32::<BigEndian>(StatSymlinkResponse::ID_DIR)?;
								out.write_u32::<BigEndian>(meta.mode)?;
								out.write_u32::<BigEndian>(meta.uid)?;
								out.write_u32::<BigEndian>(meta.gid)?;
							}
							StatSymlinkResponse::Other => {
								out.write_u32::<BigEndian>(StatSymlinkResponse::ID_OTHER)?;
							}
						}
					}
					StatResponse::Other => {
						out.write_u32::<BigEndian>(StatResponse::ID_OTHER)?;
					}
				}
			}
		}

		Ok(out)
	}

	pub fn decode(msg: impl AsRef<[u8]>) -> Result<Self> {

		let msg = msg.as_ref();
		let mut reader = Cursor::new(msg);

		// read the request id
		let request_id = reader.read_u32::<BigEndian>()
			.context("Failed to read the request id")?;

		// read the request type id
		let type_id = reader.read_u32::<BigEndian>()
			.context("Failed to read response type id")?;
		// NOTE: we can't match on constants here, so use if/elseif/else instead
		//       see: https://doc.rust-lang.org/unstable-book/language-features/inline-const-pat.html
		let response =
			if type_id == Response::ID_ERROR {
				Response::Error {
					reason: reader.read_utf8()?
				}
			} else if type_id == Response::ID_PONG {
				Response::Pong
			} else if type_id == Response::ID_EXEC {
				Response::Exec({
					let kind = reader.read_u32::<BigEndian>()?;
					match kind {
						ExecResponse::ID_SUCCESS => ExecResponse::Success {
							pid: reader.read_u32::<BigEndian>()?
						},
						ExecResponse::ID_FAILURE => ExecResponse::Failure {
							reason: reader.read_utf8()?
						},
						_ => bail!("Unrecognized response exec kind: {}", kind)
					}
				})
			} else if type_id == Response::ID_PROCESS_EVENT {
				Response::ProcessEvent({
					let kind = reader.read_u32::<BigEndian>()?;
					match kind {
						ProcessEvent::ID_CONSOLE => ProcessEvent::Console {
							kind: {
								let kind = reader.read_u32::<BigEndian>()?;
								match kind {
									ConsoleKind::ID_STDOUT => ConsoleKind::Stdout,
									ConsoleKind::ID_STDERR => ConsoleKind::Stderr,
									_ => bail!("Unrecognized console kind: {}", kind)
								}
							},
							chunk: reader.read_bytes()?
						},
						ProcessEvent::ID_FIN => ProcessEvent::Fin {
							exit_code: reader.read_option(|reader| {
								let c = reader.read_i32::<BigEndian>()?;
								Ok(c)
							})?
						},
						_ => bail!("Unrecognized response process event kind: {}", kind)
					}
				})
			} else if type_id == Response::ID_STATUS {
				Response::Status(
					reader.read_bool()?
				)
			} else if type_id == Response::ID_USERNAME {
				Response::Username(
					reader.read_option(|reader| {
						reader.read_utf8()
					})?
				)
			} else if type_id == Response::ID_UID {
				Response::Uid(
					reader.read_option(|reader| {
						let uid = reader.read_u32::<BigEndian>()?;
						Ok(uid)
					})?
				)
			} else if type_id == Response::ID_GROUPNAME {
				Response::Groupname(
					reader.read_option(|reader| {
						reader.read_utf8()
					})?
				)
			} else if type_id == Response::ID_GID {
				Response::Gid(
					reader.read_option(|reader| {
						let gid = reader.read_u32::<BigEndian>()?;
						Ok(gid)
					})?
				)
			} else if type_id == Response::ID_GIDS {
				Response::Gids(
					reader.read_option(|reader| {
						reader.read_vec(|reader| {
							let gid = reader.read_u32::<BigEndian>()?;
							Ok(gid)
						})
					})?
				)
			} else if type_id == Response::ID_STAT {
				Response::Stat({
					let lstat_type_id = reader.read_u32::<BigEndian>()?;
					if lstat_type_id == StatResponse::ID_NOT_FOUND {
						StatResponse::NotFound
					} else if lstat_type_id == StatResponse::ID_FILE {
						StatResponse::File {
							size: reader.read_u64::<BigEndian>()?,
							meta: FilesystemMetadata {
								mode: reader.read_u32::<BigEndian>()?,
								uid: reader.read_u32::<BigEndian>()?,
								gid: reader.read_u32::<BigEndian>()?
							}
						}
					} else if lstat_type_id == StatResponse::ID_DIR {
						StatResponse::Dir {
							meta: FilesystemMetadata {
								mode: reader.read_u32::<BigEndian>()?,
								uid: reader.read_u32::<BigEndian>()?,
								gid: reader.read_u32::<BigEndian>()?
							}
						}
					} else if lstat_type_id == StatResponse::ID_SYMLINK {
						StatResponse::Symlink({
							let stat_type_id = reader.read_u32::<BigEndian>()?;
							if stat_type_id == StatSymlinkResponse::ID_NOT_FOUND {
								StatSymlinkResponse::NotFound
							} else if stat_type_id == StatSymlinkResponse::ID_FILE {
								StatSymlinkResponse::File {
									size: reader.read_u64::<BigEndian>()?,
									meta: FilesystemMetadata {
										mode: reader.read_u32::<BigEndian>()?,
										uid: reader.read_u32::<BigEndian>()?,
										gid: reader.read_u32::<BigEndian>()?
									}
								}
							} else if stat_type_id == StatSymlinkResponse::ID_DIR {
								StatSymlinkResponse::Dir {
									meta: FilesystemMetadata {
										mode: reader.read_u32::<BigEndian>()?,
										uid: reader.read_u32::<BigEndian>()?,
										gid: reader.read_u32::<BigEndian>()?
									}
								}
							} else if stat_type_id == StatSymlinkResponse::ID_OTHER {
								StatSymlinkResponse::Other
							} else {
								bail!("Unrecognized stat type id: {}", stat_type_id);
							}
						})
					} else if lstat_type_id == StatResponse::ID_OTHER {
						StatResponse::Other
					} else {
						bail!("Unrecognized lstat type id: {}", lstat_type_id);
					}
				})
			} else {
				bail!("Unrecognized response type id: {}", type_id);
			};

		Ok(ResponseEnvelope {
			id: request_id,
			response
		})
	}
}


trait WriteExt {
	fn write_bool(&mut self, b: bool) -> Result<()>;
	fn write_bytes(&mut self, bytes: impl AsRef<[u8]>) -> Result<()>;
	fn write_utf8(&mut self, s: impl AsRef<str>) -> Result<()>;
	fn write_vec<T,F>(&mut self, v: &Vec<T>, f: F) -> Result<()>
		where F: Fn(&mut Self, &T) -> Result<()>;
	fn write_option<T,F>(&mut self, opt: &Option<T>, f: F) -> Result<()>
		where F: Fn(&mut Self, &T) -> Result<()>;
}

impl<W> WriteExt for W
	where
		W: WriteBytesExt
{
	fn write_bool(&mut self, b: bool) -> Result<()> {

		// convert to u8 explicitly (because who knows what `as u8` does ...)
		let i: u8 = if b {
			1
		} else {
			0
		};

		self.write_u8(i)
			.context("Failed to write bool")
	}

	fn write_bytes(&mut self, bytes: impl AsRef<[u8]>) -> Result<()> {

		let bytes = bytes.as_ref();

		// write the size
		let size: u32 = bytes.len()
			.try_into()
			.map_err(|_| anyhow!("Too many bytes: {}, max of {}", bytes.len(), u32::MAX))?;
		self.write_u32::<BigEndian>(size)
			.context("Failed to write bytes size")?;

		// write the bytes
		self.write_all(bytes)
			.context("Failed to write bytes")?;

		Ok(())
	}

	fn write_utf8(&mut self, s: impl AsRef<str>) -> Result<()> {
		self.write_bytes(s.as_ref().as_bytes())
	}

	fn write_vec<T,F>(&mut self, v: &Vec<T>, f: F) -> Result<()>
		where
			F: Fn(&mut Self, &T) -> Result<()>
	{

		// write the vec size first
		let size: u32 = v.len()
			.try_into()
			.map_err(|_| anyhow!("Vec too large: {}, max of {}", v.len(), u32::MAX))?;
		self.write_u32::<BigEndian>(size)
			.context("Failed to write vec size")?;

		// write the vec items
		for item in v {
			f(self, item)?;
		}

		Ok(())
	}

	fn write_option<T,F>(&mut self, opt: &Option<T>, f: F) -> Result<()>
		where
			F: Fn(&mut Self, &T) -> Result<()>
	{
		if let Some(val) = opt {
			self.write_u32::<BigEndian>(1)?;
			f(self, val)?;
		} else {
			self.write_u32::<BigEndian>(2)?;
		}

		Ok(())
	}
}


trait ReadExt {
	fn read_bool(&mut self) -> Result<bool>;
	fn read_bytes(&mut self) -> Result<Vec<u8>>;
	fn read_utf8(&mut self) -> Result<String>;
	fn read_vec<T,F>(&mut self, f: F) -> Result<Vec<T>>
		where F: Fn(&mut Self) -> Result<T>;
	fn read_option<T,F>(&mut self, f: F) -> Result<Option<T>>
		where F: Fn(&mut Self) -> Result<T>;
}

impl<R> ReadExt for R
	where
		R: ReadBytesExt
{
	fn read_bool(&mut self) -> Result<bool> {
		let i = self.read_u8()
			.context("Failed to read bool")?;
		match i {
			0 => Ok(false),
			1 => Ok(true),
			_ => bail!("Unexpected bool encoding: {}", i)
		}
	}

	fn read_bytes(&mut self) -> Result<Vec<u8>> {

		// read the size
		let size = self.read_u32::<BigEndian>()
			.context("Failed to read bytes size")?;

		// read the bytes
		let mut buf = vec![0u8; size as usize];
		self.read_exact(buf.as_mut())
			.context("Failed to read bytes")?;

		Ok(buf)
	}

	fn read_utf8(&mut self) -> Result<String> {

		// read the bytes, then convert to UTF8
		let bytes = self.read_bytes()?;
		Ok(String::from_utf8_lossy(bytes.as_ref()).to_string())
	}

	fn read_vec<T,F>(&mut self, f: F) -> Result<Vec<T>>
		where
			F: Fn(&mut Self) -> Result<T>
	{

		// read the vec length
		let size = self.read_u32::<BigEndian>()
			.context("Failed to read vec size")?;

		// read the vec items
		let mut out = Vec::<T>::with_capacity(size as usize);
		for _ in 0 .. size {
			let item = f(self)?;
			out.push(item);
		}

		Ok(out)
	}

	fn read_option<T,F>(&mut self, f: F) -> Result<Option<T>>
		where
			F: Fn(&mut Self) -> Result<T>
	{
		let signal = self.read_u32::<BigEndian>()?;
		match signal {
			1 => {
				let val = f(self)?;
				Ok(Some(val))
			}
			2 => Ok(None),
			_ => bail!("Unrecognized option signal: {}", signal)
		}
	}
}


#[cfg(test)]
mod test {

	use galvanic_assert::{assert_that, matchers::*};

	use super::*;


	#[test]
	fn request() {

		fn assert_roundtrip(request: Request) {
			let envelope = RequestEnvelope {
				id: 5,
				request
			};
			let msg = envelope.encode()
				.expect("Failed to encode");
			let envelope2 = RequestEnvelope::decode(msg)
				.expect("Failed to decode");
			assert_that!(&envelope2, eq(envelope));
		}

		assert_roundtrip(Request::Ping);

		assert_roundtrip(Request::Exec(ExecRequest {
			program: "program".to_string(),
			args: vec!["arg1".to_string(), "arg2".to_string()],
			dir: None,
			envvars: vec![],
			stdin: ExecStdin::Stream,
			stdout: ExecStdout::Stream,
			stderr: ExecStderr::Stream,
			stream_fin: true
		}));
		assert_roundtrip(Request::Exec(ExecRequest {
			program: "program".to_string(),
			args: vec![],
			dir: Some("/path/to/dir".to_string()),
			envvars: vec![
				("a".to_string(), "b".to_string()),
				("c".to_string(), "d".to_string())
			],
			stdin: ExecStdin::Ignore,
			stdout: ExecStdout::Ignore,
			stderr: ExecStderr::Ignore,
			stream_fin: false
		}));
		assert_roundtrip(Request::Exec(ExecRequest {
			program: "program".to_string(),
			args: vec![],
			dir: Some("/path/to/dir".to_string()),
			envvars: vec![],
			stdin: ExecStdin::Ignore,
			stdout: ExecStdout::Write {
				path: "file".to_string()
			},
			stderr: ExecStderr::Write {
				path: "file".to_string()
			},
			stream_fin: false
		}));
		assert_roundtrip(Request::Exec(ExecRequest {
			program: "program".to_string(),
			args: vec![],
			dir: Some("/path/to/dir".to_string()),
			envvars: vec![],
			stdin: ExecStdin::Ignore,
			stdout: ExecStdout::Stream,
			stderr: ExecStderr::Merge,
			stream_fin: false
		}));
		assert_roundtrip(Request::Exec(ExecRequest {
			program: "program".to_string(),
			args: vec![],
			dir: Some("/path/to/dir".to_string()),
			envvars: vec![],
			stdin: ExecStdin::Ignore,
			stdout: ExecStdout::Ignore,
			stderr: ExecStderr::Ignore,
			stream_fin: false
		}));

		assert_roundtrip(Request::Status {
			pid: 5
		});

		assert_roundtrip(Request::WriteStdin {
			pid: 37,
			chunk: b"a line".to_vec()
		});

		assert_roundtrip(Request::CloseStdin {
			pid: 5
		});

		assert_roundtrip(Request::Kill {
			signal: KillSignal::Interrupt,
			pid: 42,
			process_group: false
		});

		assert_roundtrip(Request::Username {
			uid: 5
		});

		assert_roundtrip(Request::Uid {
			username: "bob".to_string()
		});

		assert_roundtrip(Request::Groupname {
			gid: 42
		});

		assert_roundtrip(Request::Gid {
			groupname: "peeps".to_string()
		});

		assert_roundtrip(Request::Gids {
			uid: 7
		});

		assert_roundtrip(Request::Stat {
			path: "foo".to_string()
		});
	}


	#[test]
	fn response() {

		fn assert_roundtrip(response: Response) {
			let envelope = ResponseEnvelope {
				id: 5,
				response
			};
			let msg = envelope.encode()
				.expect("Failed to encode");
			let envelope2 = ResponseEnvelope::decode(msg)
				.expect("Failed to decode");
			assert_that!(&envelope2, eq(envelope));
		}

		assert_roundtrip(Response::Error {
			reason: "foo".to_string()
		});

		assert_roundtrip(Response::Pong);

		assert_roundtrip(Response::Exec(ExecResponse::Success {
			pid: 5
		}));
		assert_roundtrip(Response::Exec(ExecResponse::Failure {
			reason: "nope".to_string()
		}));

		assert_roundtrip(Response::ProcessEvent(ProcessEvent::Console {
			kind: ConsoleKind::Stdout,
			chunk: b"foo bar".to_vec(),
		}));
		assert_roundtrip(Response::ProcessEvent(ProcessEvent::Console {
			kind: ConsoleKind::Stderr,
			chunk: b"oh noes!".to_vec(),
		}));
		assert_roundtrip(Response::ProcessEvent(ProcessEvent::Fin {
			exit_code: None
		}));
		assert_roundtrip(Response::ProcessEvent(ProcessEvent::Fin {
			exit_code: Some(-9)
		}));

		assert_roundtrip(Response::Status(true));
		assert_roundtrip(Response::Status(false));

		assert_roundtrip(Response::Username(Some("bob".to_string())));
		assert_roundtrip(Response::Username(None));

		assert_roundtrip(Response::Uid(Some(32)));
		assert_roundtrip(Response::Uid(None));

		assert_roundtrip(Response::Groupname(Some("peeps".to_string())));
		assert_roundtrip(Response::Groupname(None));

		assert_roundtrip(Response::Gid(Some(5)));
		assert_roundtrip(Response::Gid(None));

		assert_roundtrip(Response::Gids(Some(vec![1, 2, 3])));
		assert_roundtrip(Response::Gids(None));

		assert_roundtrip(Response::Stat(StatResponse::NotFound));
		assert_roundtrip(Response::Stat(StatResponse::File {
			size: 5,
			meta: FilesystemMetadata {
				mode: 42,
				uid: 7,
				gid: 9
			}
		}));
		assert_roundtrip(Response::Stat(StatResponse::Dir {
			meta: FilesystemMetadata {
				mode: 42,
				uid: 7,
				gid: 9
			}
		}));
		assert_roundtrip(Response::Stat(StatResponse::Symlink(StatSymlinkResponse::NotFound)));
		assert_roundtrip(Response::Stat(StatResponse::Symlink(StatSymlinkResponse::File {
			size: 5,
			meta: FilesystemMetadata {
				mode: 42,
				uid: 7,
				gid: 9
			}
		})));
		assert_roundtrip(Response::Stat(StatResponse::Symlink(StatSymlinkResponse::Dir {
			meta: FilesystemMetadata {
				mode: 42,
				uid: 7,
				gid: 9
			}
		})));
		assert_roundtrip(Response::Stat(StatResponse::Symlink(StatSymlinkResponse::Other)));
		assert_roundtrip(Response::Stat(StatResponse::Other));
	}
}
