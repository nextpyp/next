# shellcheck shell=bash
# Helper library for the installer tests. Sourced by every file under unit/ and scenarios/.
#
# A test file is a bash script with a header line the runner can read without running it:
#
#     # npt: tier=2 tags=output,legacy needs=tty timeout=60
#
# and a body that sources this file, calls npt_test, makes its checks and ends with npt_done.
# The first failed check ends the test. A test that reproduces a known defect declares it with
# npt_xfail <finding id> <reason>: it then counts as "expected failure" while the defect is
# there, and fails the run (unexpected pass) the day the defect is fixed, so the marker is removed.
#
# Each test gets a private "world": a scratch directory with its own HOME, TMPDIR and working
# directory, and a marker in the environment that lets the launcher find any process the test
# left running.

set -uo pipefail

NPT_LIB=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
NPT_ROOT=$(dirname "$NPT_LIB")
NPT_RUN=$(dirname "$NPT_ROOT")
NPT_REPO=$(dirname "$NPT_RUN")
NPT_LAUNCH=$NPT_ROOT/bin/npt-launch
NPT_CLI=${NPT_CLI:-$NPT_REPO/build/cli/nextpyp}
# Today's shell installer library. Tests of the code that is being replaced source it.
NPT_PYTHON=/usr/bin/python3

NPT_FILE=${BASH_SOURCE[1]:-$0}
NPT_ID=${NPT_FILE#"$NPT_ROOT"/}
NPT_ID=${NPT_ID%.sh}
NPT_XFAIL_ID=""
NPT_XFAIL_WHY=""
NPT_FAILED=""
NPT_SKIPPED=""
NPT_FINISHED=0
NPT_W=""
NPT_RC=""
NPT_OUT=""
NPT_CENSUS=""
NPT_RUN_SEQ=0
NPT_AT_EXIT=()

# ---- result protocol -----------------------------------------------------------------

_npt_result() { # status, detail
	printf 'NPT-RESULT %s %s %s\n' "$1" "$NPT_ID" "${2:-}"
}

_npt_exit() {
	local rc=$?
	trap - EXIT
	_npt_world_end
	if [ -n "$NPT_SKIPPED" ]; then
		_npt_result skip "$NPT_SKIPPED"
		exit 0
	fi
	if [ -z "$NPT_FAILED" ] && { [ "$rc" != 0 ] || [ "$NPT_FINISHED" != 1 ]; }; then
		NPT_FAILED="the test ended without npt_done (exit status $rc)"
	fi
	if [ -n "$NPT_XFAIL_ID" ]; then
		if [ -n "$NPT_FAILED" ]; then
			_npt_result xfail "$NPT_XFAIL_ID: $NPT_XFAIL_WHY"
			exit 0
		fi
		_npt_result xpass "$NPT_XFAIL_ID no longer fails. Remove the npt_xfail line: $NPT_XFAIL_WHY"
		exit 1
	fi
	if [ -n "$NPT_FAILED" ]; then
		_npt_result fail "$NPT_FAILED"
		exit 1
	fi
	_npt_result pass
	exit 0
}
trap _npt_exit EXIT

# End the test here with a failure.
npt_fail() { # message
	NPT_FAILED=$*
	printf 'FAIL: %s\n' "$*" >&2
	exit 1
}

# End the test here without a verdict. The runner counts skips, so one cannot hide.
npt_skip() { # reason
	NPT_SKIPPED=$*
	exit 0
}

# This test reproduces a known defect and is expected to fail until it is fixed.
npt_xfail() { # finding id, reason
	NPT_XFAIL_ID=$1
	shift
	NPT_XFAIL_WHY=$*
}

npt_done() {
	# A fake that could not answer honestly means the test proved nothing about that call.
	if [ -n "$NPT_MACHINE" ] && [ -s "$NPT_MACHINE/unmodelled.log" ]; then
		npt_fail "calls the fakes do not model: $(tr '\t\n' ' ;' < "$NPT_MACHINE/unmodelled.log" | cut -c 1-1200)"
	fi
	NPT_FINISHED=1
	exit 0
}

# ---- declaration ----------------------------------------------------------------------

# Value of one key from the "# npt:" header of a test file. Empty when it is not there.
npt_header() { # file, key
	local line
	line=$(grep -m 1 -E '^# npt:' "$1" 2>/dev/null) || return 0
	line=" ${line#\# npt:} "
	case "$line" in
		*" $2="*)
			line=${line#*" $2="}
			printf '%s\n' "${line%% *}"
			;;
	esac
}

# 0 when this machine can provide what a test needs.
npt_has() { # need
	case "$1" in
		tty) [ -x "$NPT_PYTHON" ] ;;
		cli) [ -x "$NPT_CLI" ] ;;
		userns) unshare -r true 2>/dev/null ;;
		root) [ "$(id -u)" = 0 ] ;;
		*) return 1 ;;
	esac
}

# Check the header's needs and create the world. Call once, first.
npt_test() {
	local needs need
	[ -x "$NPT_PYTHON" ] || npt_skip "no $NPT_PYTHON for the launcher"
	needs=$(npt_header "$NPT_FILE" needs)
	for need in ${needs//,/ }; do
		case "$need" in
			cli) npt_has cli || npt_skip "the nextpyp binary is not built (run scripts/build-cli.sh)" ;;
			*) npt_has "$need" || npt_skip "this machine cannot provide: $need" ;;
		esac
	done
	_npt_world_begin
}

# ---- world ------------------------------------------------------------------------------

_npt_world_begin() {
	local base=${NPT_SCRATCH:-${TMPDIR:-/tmp}}
	NPT_W=$(mktemp -d "$base/npt.XXXXXXXX") || {
		NPT_FAILED="could not create a scratch directory under $base"
		exit 1
	}
	mkdir -p "$NPT_W/home" "$NPT_W/tmp" "$NPT_W/cwd" "$NPT_W/out" "$NPT_W/bin"
	NPT_WORLD=$(basename "$NPT_W")
	export NPT_WORLD
	export HOME=$NPT_W/home TMPDIR=$NPT_W/tmp
	# A clean, predictable environment: nothing from the developer's shell leaks into a test.
	unset NO_COLOR NP_COLOR PYP_YES PYP_WIZARD PYP_NONINTERACTIVE CDPATH BASH_ENV ENV
	export LC_ALL=C TERM=xterm
	cd "$NPT_W/cwd" || exit 1
}

# Something to undo when the test ends, however it ends: a command line, run with eval.
npt_at_exit() { # command line
	NPT_AT_EXIT+=("$1")
}

_npt_world_end() {
	local undo
	[ -n "$NPT_W" ] && [ -d "$NPT_W" ] || return 0
	cd / || true
	for undo in ${NPT_AT_EXIT[@]+"${NPT_AT_EXIT[@]}"}; do
		eval "$undo" > /dev/null 2>&1 || true
	done
	_npt_kill_world
	if [ "${NPT_KEEP:-}" = 1 ] || { [ -n "$NPT_FAILED" ] && [ "${NPT_KEEP:-}" = fail ]; }; then
		printf 'kept the world: %s\n' "$NPT_W" >&2
	else
		rm -rf "$NPT_W" "$NPT_REPO/build/test-scratch/$NPT_WORLD"
	fi
}

# Kill every process that still carries this world's marker.
_npt_kill_world() {
	local pid
	for pid in $(npt_world_pids); do
		kill -KILL "$pid" 2>/dev/null || true
	done
}

# Kill what earlier runs of this test left behind, so the next census starts clean.
npt_kill_world() {
	_npt_kill_world
}

# Pids of live processes that belong to this world (this shell excluded).
npt_world_pids() {
	local file pid
	# One grep over every environment this user may read; -z makes each NAME=value a line.
	while IFS= read -r file; do
		pid=${file#/proc/}
		pid=${pid%/environ}
		[ "$pid" = "$$" ] || [ "$pid" = "$BASHPID" ] && continue
		printf '%s\n' "$pid"
	done < <(grep -lzxF -- "NPT_WORLD=$NPT_WORLD" /proc/[0-9]*/environ 2> /dev/null)
}

# Put a fake program on PATH for this world. The body is read from standard input.
npt_fake() { # program name
	local path=$NPT_W/bin/$1
	{
		printf '#!/bin/bash\n'
		cat
	} > "$path"
	chmod +x "$path"
	case ":$PATH:" in
		*":$NPT_W/bin:"*) ;;
		*) PATH=$NPT_W/bin:$PATH ;;
	esac
}

# ---- the fake machine -------------------------------------------------------------------

NPT_FAKES=$NPT_ROOT/fakes
NPT_MACHINE=""
# Programs that act on the machine itself. With npt_machine a test can never reach the real
# ones: each name is a fake from run/tests/fakes, or a stub that fails the test when called.
NPT_GUARDED="systemctl journalctl loginctl sudo su runuser setpriv apptainer singularity
squeue sbatch scancel sacct srun useradd userdel usermod groupadd groupdel gpasswd
dnf yum apt apt-get rpm dpkg mount umount reboot shutdown crontab id getent
systemd-run firewall-cmd ufw ssh-keyscan add-apt-repository restorecon curl wget"

# Give this test a machine of its own: system directories under $NPT_MACHINE/root (also
# exported as NP_SYSROOT for the nextpyp binary), two accounts (root and the real user), and a
# PATH that holds the fakes and every ordinary program, but none of the guarded ones.
# The test runs as the real user's account; "NPT_PERSONA=root npt_run ..." runs a command as root.
npt_machine() {
	local tool dir user stub
	[ -n "$NPT_W" ] || npt_fail "npt_machine before npt_test"
	NPT_MACHINE=$NPT_W/machine
	mkdir -p "$NPT_MACHINE"/sudo "$NPT_MACHINE"/systemd "$NPT_MACHINE"/apptainer/exec \
		"$NPT_MACHINE"/slurm "$NPT_MACHINE"/site "$NPT_MACHINE"/setpriv "$NPT_W/sysbin"
	for dir in etc/systemd/system etc/sudoers.d etc/nextpyp usr/bin usr/lib/systemd/system \
		usr/libexec run opt root home; do
		mkdir -p "$NPT_MACHINE/root/$dir"
	done
	: > "$NPT_MACHINE/root/.np-sysroot"
	: > "$NPT_MACHINE/calls.log"
	: > "$NPT_MACHINE/unmodelled.log"
	user=$(/usr/bin/id -un)
	{
		printf 'root:0:0:root:%s\n' "$NPT_MACHINE/root/root"
		printf '%s:%s:%s:%s:%s\n' "$user" "$(/usr/bin/id -u)" "$(/usr/bin/id -g)" "$(/usr/bin/id -gn)" "$HOME"
	} > "$NPT_MACHINE/accounts"
	# /usr/sbin first, so a name that is in both resolves as it does for a normal PATH.
	ln -sf /usr/sbin/* "$NPT_W/sysbin/" 2> /dev/null || true
	ln -sf /usr/bin/* "$NPT_W/sysbin/" 2> /dev/null || true
	for tool in $NPT_GUARDED; do
		rm -f "$NPT_W/sysbin/$tool"
		if [ -x "$NPT_FAKES/$tool" ]; then
			ln -sf "$NPT_FAKES/$tool" "$NPT_W/bin/$tool"
			continue
		fi
		stub=$NPT_W/bin/$tool
		{
			printf '#!/bin/bash\n'
			printf 'printf "%%s\\t%%s\\t%%s\\n" "${NPT_PERSONA:-?}" "%s" "$*" >> "%s/unmodelled.log"\n' "$tool" "$NPT_MACHINE"
			printf 'echo "npt: %s was called, and there is no fake for it" >&2\n' "$tool"
			printf 'exit 97\n'
		} > "$stub"
		chmod +x "$stub"
	done
	PATH=$NPT_W/bin:$NPT_W/sysbin
	export PATH NPT_MACHINE
	export NPT_FAKE_PATH=$PATH
	export NPT_REAL_PREFIXES=$NPT_W:$NPT_REPO/build/test-scratch/$NPT_WORLD
	export NP_SYSROOT=$NPT_MACHINE/root
}

# Make a guarded program "not installed" on this test's machine.
npt_not_installed() { # program name
	rm -f "$NPT_W/bin/$1" "$NPT_W/sysbin/$1"
}

# Add an account to the machine. Its home is created under root/home.
# A guarded program that this machine does not have at all: asking for it finds nothing,
# where the default stub would answer "installed" and fail the test when run.
npt_not_installed() { # program...
	local tool
	for tool in "$@"; do
		rm -f "$NPT_W/bin/$tool"
	done
}

npt_account() { # name, uid, [group]
	local home=$NPT_MACHINE/root/home/$1
	mkdir -p "$home"
	printf '%s:%s:%s:%s:%s\n' "$1" "$2" "$2" "${3:-$1}" "$home" >> "$NPT_MACHINE/accounts"
}

# Write a container image the fake apptainer accepts.
npt_image() { # path, label
	mkdir -p "$(dirname "$1")"
	printf 'NPT-IMAGE %s\n' "${2:-image}" > "$1"
}

# Write a unit file where the system keeps them. The body is read from standard input.
npt_unit() { # unit file name
	cat > "$NPT_MACHINE/root/etc/systemd/system/$1"
}

# Pick a free port for the stand-in website and tell it. Prints the port.
npt_site_port() {
	local port
	port=$("$NPT_PYTHON" -I -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
	printf '%s\n' "$port" > "$NPT_MACHINE/site/port"
	printf '%s\n' "$port"
}

# What the stand-in website answers, or nothing when it does not answer.
npt_site_answer() {
	curl --silent --max-time 2 "http://127.0.0.1:$(cat "$NPT_MACHINE/site/port")/" 2> /dev/null || true
}

# Wait until the stand-in website answers.
npt_site_wait() { # seconds
	local tries=$((${1:-5} * 10))
	while [ "$tries" -gt 0 ]; do
		[ -n "$(npt_site_answer)" ] && return 0
		sleep 0.1
		tries=$((tries - 1))
	done
	npt_fail "the stand-in website did not answer within ${1:-5}s: $({ tr '\n' ';' < "$NPT_MACHINE/site/events"; } 2> /dev/null)"
}

# The calls a fake received, as "persona<TAB>tool<TAB>arguments" lines.
npt_calls() { # [tool]
	if [ -n "${1:-}" ]; then
		awk -F '\t' -v tool="$1" '$2 == tool' "$NPT_MACHINE/calls.log"
	else
		cat "$NPT_MACHINE/calls.log"
	fi
}

npt_called() { # persona, tool, arguments
	grep -qxF -- "$1	$2	$3" "$NPT_MACHINE/calls.log" \
		|| npt_fail "no call [$2 $3] as $1. Calls: $(tr '\t\n' ' ;' < "$NPT_MACHINE/calls.log" | cut -c 1-1200)"
}

npt_not_called() { # tool
	[ -z "$(npt_calls "$1")" ] || npt_fail "$1 was called: $(npt_calls "$1" | tr '\t\n' ' ;' | cut -c 1-600)"
}

# A test of the fakes themselves asks for something unmodelled on purpose, then forgets it.
npt_forget_unmodelled() {
	: > "$NPT_MACHINE/unmodelled.log"
}

# ---- the download server ----------------------------------------------------------------

NPT_HTTPD=""
NPT_HTTPD_URL=""
NPT_HTTPD_CA=""

# Serve a directory over HTTP, or HTTPS with --tls, on a free local port. Sets NPT_HTTPD_URL,
# NPT_HTTPD (the server's state: "requests" is its log, "faults" its instructions) and, with
# --tls, NPT_HTTPD_CA (the certificate a client must trust). See bin/npt-httpd for the faults.
npt_httpd() { # [--tls] directory
	local tls=0 scheme=http tries=100
	local -a extra=()
	if [ "${1:-}" = --tls ]; then
		tls=1
		scheme=https
		shift
	fi
	NPT_HTTPD=$NPT_W/httpd
	mkdir -p "$NPT_HTTPD"
	# A server started earlier in the test left its port; the new one writes its own.
	rm -f "$NPT_HTTPD/port" "$NPT_HTTPD/faults"
	if [ "$tls" = 1 ]; then
		NPT_HTTPD_CA=$NPT_HTTPD/cert.pem
		/usr/bin/openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj /CN=localhost \
			-addext "subjectAltName=DNS:localhost,IP:127.0.0.1" \
			-keyout "$NPT_HTTPD/key.pem" -out "$NPT_HTTPD_CA" > "$NPT_HTTPD/openssl.log" 2>&1 \
			|| npt_fail "could not make a certificate for the download server: $(tail -n 3 "$NPT_HTTPD/openssl.log" | tr '\n' ' ')"
		extra=(--tls "$NPT_HTTPD_CA" "$NPT_HTTPD/key.pem")
	fi
	"$NPT_PYTHON" -I "$NPT_ROOT/bin/npt-httpd" --root "$1" --state "$NPT_HTTPD" ${extra[@]+"${extra[@]}"} \
		> "$NPT_HTTPD/log" 2>&1 < /dev/null &
	disown
	while [ ! -s "$NPT_HTTPD/port" ]; do
		tries=$((tries - 1))
		[ "$tries" -gt 0 ] || npt_fail "the download server did not start: $(tr '\n' ' ' < "$NPT_HTTPD/log")"
		sleep 0.05
	done
	# shellcheck disable=SC2034 # read by the tests
	NPT_HTTPD_URL=$scheme://127.0.0.1:$(cat "$NPT_HTTPD/port")
}

# Replace the download server's instructions. Each argument is one rule: "TIMES GLOB ACTION [ARG]".
npt_httpd_faults() { # rules...
	if [ $# -eq 0 ]; then
		: > "$NPT_HTTPD/faults.new"
	else
		printf '%s\n' "$@" > "$NPT_HTTPD/faults.new"
	fi
	mv -f "$NPT_HTTPD/faults.new" "$NPT_HTTPD/faults"
}

# The requests the download server saw for a path, one per line.
npt_httpd_requests() { # path as requested, for example /pyp.sif
	awk -v path="$1" '$2 == path' "$NPT_HTTPD/requests" 2> /dev/null
}

# ---- running things -------------------------------------------------------------------

# Run a command through the launcher. Options before "--" go to npt-launch
# (--tty, --timeout S, --on REGEX ACTION, --after SECONDS ACTION, --size RxC).
# Sets NPT_RC, NPT_OUT (file with everything printed) and NPT_CENSUS (processes left running).
npt_run() {
	local -a opts=()
	while [ $# -gt 0 ] && [ "$1" != "--" ]; do
		opts+=("$1")
		shift
	done
	[ "${1:-}" = "--" ] || npt_fail "npt_run needs -- before the command"
	shift
	NPT_RUN_SEQ=$((NPT_RUN_SEQ + 1))
	NPT_OUT=$NPT_W/out/$NPT_RUN_SEQ.out
	NPT_CENSUS=$NPT_W/out/$NPT_RUN_SEQ.census
	NPT_RC=0
	"$NPT_PYTHON" -I "$NPT_LAUNCH" --out "$NPT_OUT" --census "$NPT_CENSUS" "${opts[@]}" -- "$@" || NPT_RC=$?
	if [ "$NPT_RC" = 125 ]; then
		npt_fail "the launcher itself failed for: $*"
	fi
}

# A directory outside /tmp for this world. The installer refuses temporary locations as an
# install directory, so tests that need a "real" one ask for it here. Removed with the world.
npt_permanent_dir() { # name
	local dir=$NPT_REPO/build/test-scratch/$NPT_WORLD/$1
	mkdir -p "$dir"
	printf '%s\n' "$dir"
}

# The output of the last run with terminal control sequences and carriage returns removed.
npt_out_text() {
	sed -e 's/\x1b\[[0-9;?]*[ -\/]*[@-~]//g' -e 's/\r$//' "$NPT_OUT"
}

# ---- checks ---------------------------------------------------------------------------

npt_rc() { # expected status, what was being done
	[ "$NPT_RC" = "$1" ] || npt_fail "${2:-the command}: exit status $NPT_RC, expected $1. Output: $(npt_tail)"
}

npt_rc_not() { # status that must not be returned, what was being done
	[ "$NPT_RC" != "$1" ] || npt_fail "${2:-the command}: exit status was $1. Output: $(npt_tail)"
}

npt_eq() { # got, wanted, what it is
	[ "$1" = "$2" ] || npt_fail "${3:-value}: got [$1], expected [$2]"
}

npt_out_has() { # fixed text
	grep -qF -- "$1" "$NPT_OUT" || npt_fail "the output does not contain [$1]. Output: $(npt_tail)"
}

npt_out_lacks() { # fixed text
	! grep -qF -- "$1" "$NPT_OUT" || npt_fail "the output contains [$1], which it must not. Output: $(npt_tail)"
}

npt_out_matches() { # extended regular expression
	grep -qE -- "$1" "$NPT_OUT" || npt_fail "the output does not match /$1/. Output: $(npt_tail)"
}

# How often a fixed text occurs in the output.
npt_out_count() { # fixed text
	grep -cF -- "$1" "$NPT_OUT" || true
}

# The last of the given paths that exists. Called with a pattern, that is the newest of files
# whose names sort by time. Prints nothing when none exists.
npt_last() { # path...
	local path last=""
	for path in "$@"; do
		if [ -e "$path" ] || [ -L "$path" ]; then last=$path; fi
	done
	[ -z "$last" ] || printf '%s\n' "$last"
}

# How many of the given paths exist. Called with a pattern, that is the number of matches.
npt_count() { # path...
	local path count=0
	for path in "$@"; do
		if [ -e "$path" ] || [ -L "$path" ]; then count=$((count + 1)); fi
	done
	printf '%s\n' "$count"
}

npt_exists() { # path
	[ -e "$1" ] || [ -L "$1" ] || npt_fail "missing: $1"
}

npt_absent() { # path
	if [ -e "$1" ] || [ -L "$1" ]; then
		npt_fail "exists and must not: $1"
	fi
}

# Nothing from the last run is still alive.
npt_no_leftovers() {
	if [ -s "$NPT_CENSUS" ]; then
		npt_fail "processes left running: $(tr '\n' ';' < "$NPT_CENSUS")"
	fi
}

# The last lines of the output, on one line, for failure messages.
npt_tail() {
	[ -f "$NPT_OUT" ] || return 0
	tail -n 12 "$NPT_OUT" | cat -v | tr '\n' '|' | cut -c 1-1500
}

# A digest of a directory tree: names, types, modes, link targets and file contents.
npt_tree_digest() { # directory
	(
		cd "$1" || exit 1
		find . -mindepth 1 \( -type f -printf 'f %m %p ' -exec sha256sum {} \; -o -type l -printf 'l %p -> %l\n' -o -type d -printf 'd %m %p\n' \) \
			| LC_ALL=C sort | sha256sum | cut -d ' ' -f 1
	)
}
