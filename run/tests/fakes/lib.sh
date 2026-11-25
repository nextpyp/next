# shellcheck shell=bash
# Shared by the fake system tools in this directory. Sourced, never run.
#
# The fakes stand in for the tools a test must never run for real on a developer's machine:
# systemctl, sudo, runuser, setpriv, apptainer, squeue, id, getent. They share one "machine", a
# directory the test owns ($NPT_MACHINE):
#
#   root/               what the system directories look like (/etc, /usr/bin, /run ...)
#   accounts            name:uid:gid:group:home, one account per line
#   calls.log           every call of a fake: persona, tool, arguments
#   unmodelled.log      every call a fake could not answer honestly
#   sudo/ systemd/ apptainer/ slurm/ site/     each tool's state and the test's settings for it
#
# Three rules keep them honest:
#   1. A fake answers only what it models. Anything else is written to unmodelled.log and ends
#      with status 97, so a test cannot pass on a guess. Add the behaviour, with a contract check
#      against the real tool (unit/harness/contract.sh), or change the code under test.
#   2. Programs a fake starts are real processes with the environment the real tool would give
#      them: sudo and systemd start from an empty one.
#   3. Who a process "is" travels in NPT_PERSONA. The fakes cannot change the real user id, so
#      file ownership is not modelled here; that is the job of the real-system tier.

set -u

fake_tool=${0##*/}
if [ -z "${NPT_MACHINE:-}" ] || [ ! -d "${NPT_MACHINE:-}" ]; then
	echo "npt fake $fake_tool: NPT_MACHINE does not name a machine directory" >&2
	exit 97
fi
fake_root=$NPT_MACHINE/root
fake_real_user=$(/usr/bin/id -un)
fake_persona=${NPT_PERSONA:-$fake_real_user}

# "exit" inside $(...) only ends that subshell. A call that hit something unmodelled there
# must still end with status 97, so the top shell checks for it on the way out.
fake_top=$$
fake_exit() {
	local rc=$?
	if [ -e "$NPT_MACHINE/.unmodelled.$fake_top" ]; then
		rm -f "$NPT_MACHINE/.unmodelled.$fake_top"
		exit 97
	fi
	exit "$rc"
}
trap fake_exit EXIT

fake_log() { # the arguments the fake was called with
	local IFS=' '
	printf '%s\t%s\t%s\n' "$fake_persona" "$fake_tool" "$*" >> "$NPT_MACHINE/calls.log"
}

# The fake cannot answer this call honestly.
fake_unmodelled() { # what was asked
	printf '%s\t%s\t%s\n' "$fake_persona" "$fake_tool" "$*" >> "$NPT_MACHINE/unmodelled.log"
	echo "npt fake $fake_tool: not modelled: $*" >&2
	: > "$NPT_MACHINE/.unmodelled.$fake_top"
	exit 97
}

# One field of an account, looked up by name or by number. Status 1 when there is no such account.
# Fields: 1 name, 2 uid, 3 gid, 4 group, 5 home, 6 shell (/bin/bash when absent).
fake_account() { # name or uid, field number
	awk -F: -v key="$1" -v field="$2" '
		$1 == key || $2 == key { print $field; found = 1; exit }
		END { exit !found }
	' "$NPT_MACHINE/accounts"
}

# A setting the test wrote for a fake, or the default.
fake_setting() { # file below the machine directory, default
	if [ -f "$NPT_MACHINE/$1" ]; then
		head -n 1 "$NPT_MACHINE/$1"
	else
		printf '%s\n' "${2:-}"
	fi
}

# Where a path named by the code under test really is. Paths inside the test's own directories
# are used as they are; every other absolute path is a system path and lives under root/.
fake_path() { # absolute path
	local prefix
	local IFS=:
	for prefix in ${NPT_REAL_PREFIXES:-} "$fake_root"; do
		case "$1" in
			"$prefix" | "$prefix"/*)
				printf '%s\n' "$1"
				return 0
				;;
		esac
	done
	printf '%s%s\n' "$fake_root" "$1"
}

# Run a command as an account, from an empty environment, the way sudo and systemd do. Only the
# harness's own markers and the binary's test hooks cross: without them a fake child would act
# on the real machine. Extra NAME=value arguments before "--" are added.
fake_run_clean() { # account, [NAME=value ...] -- command...
	local who=$1 home name
	local -a vars=()
	shift
	home=$(fake_account "$who" 5) || home=/
	vars=(PATH="$NPT_FAKE_PATH" HOME="$home" USER="$who" LOGNAME="$who" SHELL=/bin/bash LC_ALL=C)
	[ -n "${TERM:-}" ] && vars+=(TERM="$TERM")
	for name in NPT_WORLD NPT_MACHINE NPT_FAKE_PATH NPT_REAL_PREFIXES NPT_UNIT NPT_INSTANCE \
		NP_SYSROOT NP_FAULT_PLAN NP_FAULT_TRACE NP_TIMINGS NP_RELEASE_KEY; do
		[ -n "${!name:-}" ] && vars+=("$name=${!name}")
	done
	vars+=(NPT_PERSONA="$who")
	while [ $# -gt 0 ] && [ "$1" != "--" ]; do
		vars+=("$1")
		shift
	done
	shift
	env -i "${vars[@]}" "$@"
}

# Pids of this user's live processes that carry NAME=value in their environment. This is how
# the fakes know what belongs to a systemd unit or an Apptainer instance. The fake itself and
# its own helper processes are left out: they share its environment and are gone in a moment.
fake_pids_with() { # NAME=value
	local file pid parent
	# One grep over every environment this user may read; -z makes each NAME=value a line.
	while IFS= read -r file; do
		pid=${file#/proc/}
		pid=${pid%/environ}
		[ "$pid" = "$$" ] || [ "$pid" = "$BASHPID" ] && continue
		# Field 4 of stat is the parent; the name in field 2 may hold spaces and brackets.
		parent=$(sed 's/^.*) [A-Za-z] \([0-9]*\) .*/\1/' "/proc/$pid/stat" 2> /dev/null) || continue
		[ "$parent" = "$$" ] || [ "$parent" = "$BASHPID" ] && continue
		printf '%s\n' "$pid"
	done < <(grep -lzxF -- "$1" /proc/[0-9]*/environ 2> /dev/null)
}

# End the processes that carry NAME=value: ask first, then insist. 0 when none is left.
fake_end_pids() { # NAME=value, seconds to wait, [signal]
	local mark=$1 limit=$2 signal=${3:-TERM} pid waited=0
	local -a pids
	mapfile -t pids < <(fake_pids_with "$mark")
	[ "${#pids[@]}" -eq 0 ] && return 0
	for pid in "${pids[@]}"; do
		[ "$pid" = "$$" ] || kill "-$signal" "$pid" 2> /dev/null || true
	done
	while [ "$waited" -lt $((limit * 10)) ]; do
		mapfile -t pids < <(fake_pids_with "$mark" | grep -vx "$$")
		[ "${#pids[@]}" -eq 0 ] && return 0
		sleep 0.1
		waited=$((waited + 1))
	done
	for pid in "${pids[@]}"; do
		kill -KILL "$pid" 2> /dev/null || true
	done
	sleep 0.1
	# shellcheck disable=SC2143 # grep -q would end the pipe early and fail it under pipefail
	[ -z "$(fake_pids_with "$mark" | grep -vx "$$")" ]
}

# Where a program named by an absolute path really is. As fake_path, and an ordinary system
# program that the machine does not shadow (/usr/bin/true) is the real one, provided the sealed
# PATH offers it too: a guarded program is never reached this way.
fake_program() { # absolute path
	local mapped offered
	mapped=$(fake_path "$1")
	if [ ! -e "$mapped" ] && [ -x "$1" ]; then
		offered=$(PATH=$NPT_FAKE_PATH type -P "${1##*/}" 2> /dev/null) || offered=""
		if [ -n "$offered" ] && [ "$(readlink -f "$offered")" = "$(readlink -f "$1")" ]; then
			printf '%s\n' "$1"
			return 0
		fi
	fi
	printf '%s\n' "$mapped"
}
