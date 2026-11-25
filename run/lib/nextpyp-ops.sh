# Shared operations for nextpyp: conventions, version record, staged upgrades, rollback.
# Sourced by run/nextpyp (bash). run/print-root-steps sources it too.
# run/install stays POSIX sh and does not source this file.

# Exit codes (see the installer conventions).
NP_OK=0
NP_USAGE=2
NP_PREFLIGHT=3
NP_DOWNLOAD=4
NP_VERIFY=5
NP_ACTIVATE=6
NP_HEALTH=7
NP_REFUSED=8
NP_INTERRUPTED=130

NP_DOCS_UPGRADE="https://nextpyp.app/docs/start/upgrade.html"

# Subcommands of nextpyp. A typo is compared with this list.
np_command_names() {
	printf '%s\n' \
		start stop restart check version latest doctor logs activejobs support-bundle \
		upgrade rollback maintenance prune config fetch-status fetch-containers backup-db \
		status configure user-add user-remove upgrade-users install-login-node migrate-user-switch
}

# Single-character edits between two short words. A length gap above 2 is far enough.
np_edit_distance() { # word, word
	local a=$1 b=$2 i j la lb ca cb cost del ins sub m
	local -a prev cur
	la=${#a}
	lb=${#b}
	if [ $((la > lb ? la - lb : lb - la)) -gt 2 ]; then
		printf '%s\n' 9
		return 0
	fi
	i=0
	while [ "$i" -le "$lb" ]; do
		prev[i]=$i
		i=$((i + 1))
	done
	i=1
	while [ "$i" -le "$la" ]; do
		cur[0]=$i
		ca=${a:i-1:1}
		j=1
		while [ "$j" -le "$lb" ]; do
			cb=${b:j-1:1}
			if [ "$ca" = "$cb" ]; then
				cost=0
			else
				cost=1
			fi
			del=$((cur[j - 1] + 1))
			ins=$((prev[j] + 1))
			sub=$((prev[j - 1] + cost))
			m=$del
			[ "$ins" -lt "$m" ] && m=$ins
			[ "$sub" -lt "$m" ] && m=$sub
			cur[j]=$m
			j=$((j + 1))
		done
		j=0
		while [ "$j" -le "$lb" ]; do
			prev[j]=${cur[j]}
			j=$((j + 1))
		done
		i=$((i + 1))
	done
	printf '%s\n' "${prev[lb]}"
}

# The closest subcommand, or nothing when several are equally close or none is close.
np_suggest_command() { # typed word
	local typed=$1 cmd best= second= best_d=99 second_d=99 prefix_hit= prefix_n=0 d
	[ -n "$typed" ] || return 1
	typed=$(printf '%s' "$typed" | tr '[:upper:]' '[:lower:]')
	while IFS= read -r cmd; do
		[ -n "$cmd" ] || continue
		case "$cmd" in
			"$typed"*)
				prefix_n=$((prefix_n + 1))
				prefix_hit=$cmd
				;;
		esac
		d=$(np_edit_distance "$typed" "$cmd")
		if [ "$d" -lt "$best_d" ]; then
			second=$best
			second_d=$best_d
			best=$cmd
			best_d=$d
		elif [ "$d" -lt "$second_d" ]; then
			second=$cmd
			second_d=$d
		fi
	done < <(np_command_names)
	if [ "${#typed}" -ge 2 ] && [ "$prefix_n" -eq 1 ]; then
		printf '%s\n' "$prefix_hit"
		return 0
	fi
	if [ "$best_d" -le 2 ] && [ "$best_d" -lt "$second_d" ]; then
		printf '%s\n' "$best"
		return 0
	fi
	return 1
}

# Files an upgrade replaces under the install directory. Include the support
# libs here so activate promotes a staged nextpyp-ops.sh; otherwise the new
# copy sits in .staging/ forever while live lib/ keeps the old one.
# workflows/ and templates/ are swapped separately when staging contains them.
NP_SMALL_FILES="nextPYP.sif host-processor user-processor nextpyp uninstall install-rprox lib/nextpyp-ops.sh lib/nextpyp-phase2.sh nextpyp-config"

# Every unit the installer can create. doctor, support-bundle, and uninstall share this list.
NP_UNITS="nextPYP nextPYP-rprox nextPYP-fetch nextPYP-prune.service nextPYP-prune.timer"
# The website unit under systemd --user. It is not a system unit.
NP_USER_UNITS="nextpyp"

# Host Apptainer package installed by PYP_INSTALL_DEPS=true.
# pyp/docs/start/install.rst must name this same version.
NP_APPTAINER_VERSION=1.3.4

np_tty() {
	[ -t 1 ]
}

# Colour only on a terminal, unless NP_COLOR forces it on or off. NO_COLOR disables it.
np_use_color() {
	[ "${NP_COLOR:-}" = 0 ] && return 1
	[ "${NP_COLOR:-}" = 1 ] && return 0
	[ -n "${NO_COLOR:-}" ] && return 1
	np_tty
}

np_color_line() { # whole line
	local line=$1
	if ! np_use_color; then
		printf '%s' "$line"
		return 0
	fi
	case "$line" in
		"ERROR:"*) printf '\033[31mERROR:\033[0m%s' "${line#ERROR:}" ;;
		"PROBLEM:"*) printf '\033[1;31mPROBLEM:\033[0m%s' "${line#PROBLEM:}" ;;
		"WARN:"*) printf '\033[33mWARN:\033[0m%s' "${line#WARN:}" ;;
		"doctor: problems found"*) printf '\033[1;31m%s\033[0m' "$line" ;;
		"doctor: ok"*) printf '\033[1;32m%s\033[0m' "$line" ;;
		"[root]"*) printf '\033[36m[root]\033[0m%s' "${line#\[root\]}" ;;
		*) printf '%s' "$line" ;;
	esac
}

# Hide user:password@ in a proxy URL, and the value of a password, secret, or token
# setting. A length setting is left as it is. The rest of the line stays visible.
# Without awk, the line is printed unchanged so an error is not lost.
np_redact_proxy() {
	if ! command -v awk >/dev/null 2>&1; then
		while IFS= read -r line || [ -n "$line" ]; do
			printf '%s\n' "$line"
		done
		return 0
	fi
	awk '
		{
			line = $0
			while (match(line, /[A-Za-z][A-Za-z0-9+.-]*:\/\/[^/@[:space:]]+:[^/@[:space:]]+@/)) {
				pre = substr(line, 1, RSTART - 1)
				hit = substr(line, RSTART, RLENGTH)
				rest = substr(line, RSTART + RLENGTH)
				sub(/:\/\/[^@]*@/, "://(redacted)@", hit)
				line = pre hit rest
			}
			if (match(line, /(^|[^A-Za-z0-9_])([A-Za-z0-9_.-]*(password|secret|token|Password|Secret|Token)|sendmail|Sendmail)[ \t]*=[ \t]*/)) {
				name = substr(line, RSTART, RLENGTH)
				sub(/[ \t]*=[ \t]*$/, "", name)
				sub(/^.*[^A-Za-z0-9_.]/, "", name)
				lname = tolower(name)
				if (lname !~ /length$/) {
					line = substr(line, 1, RSTART + RLENGTH - 1) "\"(redacted)\""
				}
			}
			print line
			fflush()
		}
	'
}

np_say() {
	{ np_color_line "$*"; printf '\n'; } | np_redact_proxy || true
}

# The upgrade transcript is a pipe, so a normal print can sit in a buffer for
# minutes. Write the line straight to the terminal and the log file as well.
np_progress_line() {
	[ "${NP_QUIET:-}" = 1 ] && return 0
	if [ -n "${NP_TRANSCRIPT:-}" ]; then
		printf '%s\n' "$*" >> "$NP_TRANSCRIPT" 2>/dev/null || true
	fi
	if [ -w /dev/tty ] && [ ! -t 2 ]; then
		( printf '%s\n' "$*" > /dev/tty ) 2>/dev/null || true
	fi
	# A captured test reads stderr. An upgrade's stderr is the transcript pipe,
	# which holds these lines until the pipe fills, so the terminal copy above
	# is the one that shows during a long checksum.
	if [ -t 2 ] || [ -n "${NP_SHA256_CMD:-}" ]; then
		printf '%s\n' "$*" >&2
	fi
}

np_tty_say() {
	np_progress_line "$*"
	np_say "$*"
}

# Bytes this process has read. Empty when /proc has no io file.
# The read is bounded: opening that file can stall while the process is in a
# long disk read, and the progress line has to come out anyway.
# How far the hasher has read. The file position moves whether or not the
# pages are already cached. read_bytes stays at 0 for a cached file, which
# left the bar sitting on 0.0 until the checksum finished.
np_hash_cursor() { # pid, file
	local pid=$1 file=$2 target link fd pos bin
	target=$(readlink -f -- "$file" 2>/dev/null || printf '%s' "$file")
	bin=${NP_TIMEOUT:-timeout}
	for link in /proc/"$pid"/fd/*; do
		[ -L "$link" ] || continue
		[ "$(readlink -- "$link" 2>/dev/null || true)" = "$target" ] || continue
		fd=${link##*/}
		if [ -x "$bin" ] || command -v "$bin" >/dev/null 2>&1; then
			pos=$("$bin" 1 awk '/^pos:/ { print $2; exit }' "/proc/$pid/fdinfo/$fd" 2>/dev/null || true)
		else
			pos=$(awk '/^pos:/ { print $2; exit }' "/proc/$pid/fdinfo/$fd" 2>/dev/null || true)
		fi
		case "$pos" in
			'' | *[!0-9]*) continue ;;
		esac
		printf '%s' "$pos"
		return 0
	done
	if [ -x "$bin" ] || command -v "$bin" >/dev/null 2>&1; then
		"$bin" 1 awk '/^rchar:/ { print $2; exit }' "/proc/$pid/io" 2>/dev/null || true
		return 0
	fi
	awk '/^rchar:/ { print $2; exit }' "/proc/$pid/io" 2>/dev/null || true
}

np_warn() {
	np_say "WARN: $*"
}

# A doctor check that fails the verdict. Distinct from WARN (advisory) and ERROR (abort).
np_problem() {
	np_say "PROBLEM: $*"
}

# stop found neither the website instance nor a processor socket.
# Restart sets NP_QUIET_SETUP and starts the website next, so it stays quiet.
# Exit status stays success: nothing to stop is not a failure.
np_warn_stop_idle() { # 1 when something was stopped
	[ "${1:-0}" = 1 ] && return 0
	[ "${NP_QUIET_SETUP:-}" = 1 ] && return 0
	np_warn "nextPYP is not running."
}

# Printed after a root install writes and enables nextPYP-rprox.
np_say_rprox_commands() {
	np_say "To start the reverse proxy, run: sudo systemctl start nextPYP-rprox"
	np_say "To stop the reverse proxy, run: sudo systemctl stop nextPYP-rprox"
	np_say "To check the reverse proxy, run: sudo systemctl status nextPYP-rprox"
	np_say "To enable the reverse proxy at boot, run: sudo systemctl enable nextPYP-rprox"
	np_say "To keep the reverse proxy from starting at boot, run: sudo systemctl disable nextPYP-rprox"
}

# Progress that --quiet hides. Errors and warnings still use np_say and np_warn.
np_progress() {
	[ "${NP_QUIET:-}" = 1 ] && return 0
	np_say "$@"
}

np_fail() { # code, what, why, fix
	np_say "ERROR: $2" >&2
	np_say "       $3" >&2
	np_say "       $4" >&2
	np_say "       $NP_DOCS_UPGRADE" >&2
	if [ "${NP_JSON:-}" = 1 ]; then
		np_write_run_json "${NP_JSON_CMD:-nextpyp}" failed "$1" || true
	fi
	rm -f "${NP_EXEC_COPY_PATH:-}" 2>/dev/null || true
	if [ -n "${NP_SUDO_KEEPALIVE:-}" ]; then
		kill "$NP_SUDO_KEEPALIVE" 2>/dev/null || true
	fi
	exit "$1"
}

# sudo, or NP_SUDO when a test supplies a stand-in.
np_sudo_cmd() {
	local bin=${NP_SUDO:-${PYP_SUDO:-sudo}}
	"$bin" "$@"
}

# dns, tls, proxy, http, or network. Proxy is tested first because its text also says "resolve".
np_classify_fetch() { # stderr file
	local text
	text=$(tr '\n' ' ' < "$1" 2>/dev/null || true)
	case "$text" in
		*[Pp]roxy* | *407*) printf '%s' proxy ;;
		*[Cc]ertificate* | *SSL* | *TLS* | *tls*) printf '%s' tls ;;
		*[Rr]esolv* | *"not known"* | *"Name or service"*) printf '%s' dns ;;
		*404* | *403* | *500* | *HTTP/* | *"http error"* | *"HTTP error"*) printf '%s' http ;;
		*) printf '%s' network ;;
	esac
}

# Compare this installer with the install line in SHA256SUMS.
# A missing manifest is a warning. A manifest that omits install, or a different hash, is refused.
np_verify_installer() { # SHA256SUMS path, installer path, version
	local sums=$1 installer=$2 version=$3 expected got
	if [ ! -f "$sums" ]; then
		np_warn "No SHA256SUMS, so this installer was not compared with the release."
		return 0
	fi
	expected=$(awk '$2 == "install" { print $1; exit }' "$sums")
	if [ -z "$expected" ]; then
		np_fail "$NP_VERIFY" \
			"This installer is not listed in the release manifest." \
			"SHA256SUMS has no install entry." \
			"Download https://nextpyp.app/files/pyp/${version}/install"
	fi
	if ! command -v sha256sum >/dev/null 2>&1; then
		np_fail "$NP_VERIFY" \
			"sha256sum is not installed, so this installer was not checked." \
			"The release manifest lists install." \
			"Install sha256sum, then re-run this command."
	fi
	got=$(sha256sum "$installer" | awk '{ print $1 }')
	if [ "$got" != "$expected" ]; then
		np_fail "$NP_VERIFY" \
			"This installer is not the one published for ${version}." \
			"Expected $expected, got $got." \
			"Download https://nextpyp.app/files/pyp/${version}/install"
	fi
	np_say "installer checksum ok"
}

# Seconds between this machine and an HTTP Date. Empty when the date cannot be read.
# NP_FETCH_DATE supplies the header in tests.
np_clock_skew_seconds() { # HTTP Date
	local server now
	[ -n "$1" ] || return 1
	server=$(date -d "$1" +%s 2>/dev/null) || return 1
	now=$(date +%s)
	if [ "$server" -ge "$now" ]; then
		printf '%s' $((server - now))
	else
		printf '%s' $((now - server))
	fi
}

# 0 when the clock is more than five minutes from the server, or the TLS text says so.
np_clock_is_off() { # HTTP Date, error text
	local skew
	case "$2" in
		*"not yet valid"* | *"has expired"* | *"certificate expired"*) return 0 ;;
	esac
	skew=$(np_clock_skew_seconds "$1") || return 1
	[ "$skew" -gt 300 ]
}

np_warn_clock() { # HTTP Date
	local skew minutes
	np_clock_is_off "$1" "" || return 1
	skew=$(np_clock_skew_seconds "$1") || return 1
	minutes=$(( (skew + 30) / 60 ))
	np_warn "This machine's clock differs from the release server by about ${minutes} minutes."
	np_warn "A clock that far off makes a certificate look invalid. Set the clock, then re-run this command."
}

np_header_date() { # header file
	[ -f "$1" ] || return 0
	awk 'BEGIN { IGNORECASE = 1 } /^[[:space:]]*Date:/ { sub(/^[[:space:]]*Date:[[:space:]]*/, ""); sub(/\r$/, ""); print; exit }' "$1"
}

# Fetch SHA256SUMS before any container. PYP_DIST skips it. NP_FETCH replaces curl in tests.
np_network_preflight() { # SHA256SUMS url
	local url=$1 err rc reason hdr date_hdr text
	if [ -n "${PYP_DIST:-}" ]; then
		return 0
	fi
	np_require_https "$url"
	np_say "Checking the release server before the download."
	# Error text and response headers can name a proxy. Keep them in the install directory.
	if [ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] && [ -w "$NP_HERE" ]; then
		err=$(mktemp "$NP_HERE/.fetch-err.XXXXXX")
		hdr=$(mktemp "$NP_HERE/.fetch-hdr.XXXXXX")
	else
		err=$(mktemp)
		hdr=$(mktemp)
	fi
	chmod 600 "$err" "$hdr"
	date_hdr=${NP_FETCH_DATE:-}
	rc=0
	if [ -n "${NP_FETCH:-}" ]; then
		"$NP_FETCH" "$url" >"$err" 2>&1 || rc=$?
	elif command -v curl >/dev/null 2>&1; then
		curl -fsS -D "$hdr" -o /dev/null --max-time 20 "$url" >"$err" 2>&1 || rc=$?
		[ -n "$date_hdr" ] || date_hdr=$(np_header_date "$hdr")
	elif command -v wget >/dev/null 2>&1; then
		wget -S -q -O /dev/null --timeout=20 "$url" >"$err" 2>&1 || rc=$?
		[ -n "$date_hdr" ] || date_hdr=$(np_header_date "$err")
	else
		rm -f "$err" "$hdr"
		np_fail "$NP_PREFLIGHT" \
			"Neither wget nor curl is installed." \
			"The release server was not contacted." \
			"Install wget, then re-run this command."
	fi
	if [ "$rc" = 0 ]; then
		rm -f "$err" "$hdr"
		np_say "Release server answered: $url"
		np_warn_clock "$date_hdr" || true
		return 0
	fi
	reason=$(np_classify_fetch "$err")
	text=$(tr '\n' ' ' < "$err" 2>/dev/null || true)
	rm -f "$err" "$hdr"
	case "$reason" in
		dns)
			np_fail "$NP_DOWNLOAD" \
				"The release server name could not be resolved." \
				"DNS did not answer for the host in $url." \
				"Check DNS, or install from a local copy with PYP_DIST."
			;;
		tls)
			if np_clock_is_off "$date_hdr" "$text"; then
				np_warn_clock "$date_hdr" || true
				np_fail "$NP_DOWNLOAD" \
					"The release server certificate was rejected." \
					"This machine's clock makes the certificate look invalid." \
					"Set the clock, then re-run this command. Or use PYP_DIST."
			fi
			np_fail "$NP_DOWNLOAD" \
				"The release server certificate was rejected." \
				"The CA bundle on this machine does not trust it." \
				"Update CA certificates (update-ca-trust or ca-certificates), check https_proxy, or use PYP_DIST."
			;;
		proxy)
			np_fail "$NP_DOWNLOAD" \
				"The proxy rejected the request or could not be reached." \
				"https_proxy is ${https_proxy:-not set}." \
				"Fix https_proxy, or install from a local copy with PYP_DIST."
			;;
		http)
			np_fail "$NP_DOWNLOAD" \
				"The release server returned an HTTP error for SHA256SUMS." \
				"No container was downloaded." \
				"Check the version in the URL, or use PYP_DIST."
			;;
		*)
			np_fail "$NP_DOWNLOAD" \
				"The release server could not be reached." \
				"The connection failed before any container was downloaded." \
				"Check the network, or install from a local copy with PYP_DIST."
			;;
	esac
}

# Refresh the sudo ticket through a long download. Root does not need it.
# NP_SYSTEMCTL set means the caller replaced systemctl and does not use sudo.
np_sudo_keepalive_start() {
	local interval=${NP_SUDO_KEEPALIVE_SEC:-60}
	[ "$(np_euid)" = 0 ] && return 0
	[ -n "${NP_SYSTEMCTL:-}" ] && return 0
	[ -n "${NP_SUDO_KEEPALIVE:-}" ] && return 0
	if ! np_sudo_cmd -n -v >/dev/null 2>&1; then
		if np_tty && [ -z "${NP_SUDO:-}" ]; then
			np_say "Enter your password so nextPYP can be stopped and started."
			sudo -v || np_fail "$NP_PREFLIGHT" \
				"sudo did not grant a ticket." \
				"Stopping and starting nextPYP needs root." \
				"Run this command again and enter the sudo password, or ask IT to allow these commands without a password: systemctl stop nextPYP, systemctl start nextPYP."
		else
			np_fail "$NP_PREFLIGHT" \
				"sudo needs a password, or this account is not allowed to use it." \
				"Stopping and starting nextPYP needs root, and this run cannot prompt." \
				"Ask IT to allow systemctl stop nextPYP and systemctl start nextPYP without a password, log in as root with su - and re-run this command, or install in user mode."
		fi
	fi
	(
		while true; do
			np_sudo_cmd -n -v >/dev/null 2>&1 || exit 0
			sleep "$interval"
		done
	) &
	NP_SUDO_KEEPALIVE=$!
}

np_sudo_keepalive_stop() {
	local pid=${NP_SUDO_KEEPALIVE:-}
	[ -n "$pid" ] || return 0
	kill "$pid" 2>/dev/null || true
	wait "$pid" 2>/dev/null || true
	NP_SUDO_KEEPALIVE=""
}

np_phase_begin() {
	NP_PHASE_I=$(( ${NP_PHASE_I:-0} + 1 ))
	if [ -n "${NP_PHASE_N:-}" ]; then
		NP_PHASE_LABEL="[$NP_PHASE_I/$NP_PHASE_N] $1"
	else
		NP_PHASE_LABEL="[$NP_PHASE_I] $1"
	fi
	NP_PHASE_NAME=$1
	NP_PHASE_START=$(date +%s)
	np_progress "$NP_PHASE_LABEL"
}

np_phase_end() {
	local now elapsed
	now=$(date +%s)
	elapsed=$((now - ${NP_PHASE_START:-now}))
	np_progress "${NP_PHASE_LABEL:-[$NP_PHASE_NAME]} done in ${elapsed}s"
	NP_PHASE_ROWS="${NP_PHASE_ROWS:+$NP_PHASE_ROWS$'\n'}${NP_PHASE_NAME}|${elapsed}"
}

# A step that did not run. Keeps the [2/3] and [3/3] lines when an upgrade stops
# after the download.
np_phase_note() { # step, what happened
	[ -n "${NP_PHASE_N:-}" ] || return 0
	NP_PHASE_I=$(( ${NP_PHASE_I:-0} + 1 ))
	np_progress "[$NP_PHASE_I/$NP_PHASE_N] $1 $2"
}

np_json_escape() {
	local raw
	raw=$(printf '%s\n' "$1" | np_redact_proxy)
	raw=${raw%%$'\n'}
	printf '%s' "$raw" | sed 's/\\/\\\\/g; s/"/\\"/g'
}

# When NP_JSON=1, write logs/<command>-<time>.json with the outcome and phase times.
np_write_run_json() { # command, outcome, exit code
	local cmd=$1 outcome=$2 code=$3 dir out name secs first row
	[ "${NP_JSON:-}" = 1 ] || return 0
	[ -n "${NP_HERE:-}" ] || return 0
	dir=$NP_HERE/logs
	mkdir -p "$dir" 2>/dev/null || return 0
	out=$dir/$cmd-$(date -u +%Y%m%dT%H%M%SZ).json
	{
		printf '{\n'
		printf '  "command": "%s",\n' "$(np_json_escape "$cmd")"
		printf '  "outcome": "%s",\n' "$(np_json_escape "$outcome")"
		printf '  "code": %s,\n' "$code"
		printf '  "install": "%s",\n' "$(np_json_escape "${NP_HERE:-}")"
		printf '  "local": "%s",\n' "$(np_json_escape "${NP_LOCAL:-}")"
		printf '  "shared": "%s",\n' "$(np_json_escape "${NP_SHARED:-}")"
		printf '  "sharedExec": "%s",\n' "$(np_json_escape "${NP_SHARED_EXEC:-}")"
		printf '  "transcript": "%s",\n' "$(np_json_escape "${NP_TRANSCRIPT:-}")"
		printf '  "phases": ['
		first=1
		while IFS= read -r row || [ -n "$row" ]; do
			[ -n "$row" ] || continue
			name=${row%%|*}
			secs=${row#*|}
			case "$secs" in
				'' | *[!0-9]*) secs=0 ;;
			esac
			if [ "$first" = 1 ]; then
				printf '\n'
				first=0
			else
				printf ',\n'
			fi
			printf '    {"name": "%s", "seconds": %s}' "$(np_json_escape "$name")" "$secs"
		done << EOF
$NP_PHASE_ROWS
EOF
		if [ "$first" = 0 ]; then
			printf '\n  '
		fi
		printf ']\n}\n'
	} > "$out"
	NP_JSON_FILE=$out
	np_say "json: $out"
}

np_utc() {
	date -u +%Y-%m-%dT%H:%M:%SZ
}

# 0 when the token is latest or a dotted numeric version.
np_version_token_ok() { # token
	case "$1" in
		latest) return 0 ;;
		[0-9]*) ;;
		*) return 1 ;;
	esac
	case "$1" in
		*[!0-9.]*) return 1 ;;
		.* | *. | *..*) return 1 ;;
		*.*) return 0 ;;
	esac
	return 1
}

# Read version-info.js. The only accepted text is a list of quoted versions.
# The file is never executed.
np_parse_version_info() { # file -> one version per line
	local file=$1 data inside rest tok
	[ -f "$file" ] || return 1
	if LC_ALL=C grep -q '[^ -~[:space:]]' "$file"; then
		return 1
	fi
	data=$(tr -s '[:space:]' ' ' < "$file")
	data=${data#"${data%%[! ]*}"}
	data=${data%"${data##*[! ]}"}
	data=$(printf '%s' "$data" | sed 's/\[ /[/g; s/ \]/]/g')
	case "$data" in
		"var versions = ["*"];") data=${data#var versions = [} ;;
		"let versions = ["*"];") data=${data#let versions = [} ;;
		"const versions = ["*"];") data=${data#const versions = [} ;;
		"versions = ["*"];") data=${data#versions = [} ;;
		*) return 1 ;;
	esac
	case "$data" in
		*"];") ;;
		*) return 1 ;;
	esac
	inside=${data%];}
	inside=${inside#"${inside%%[! ]*}"}
	inside=${inside%"${inside##*[! ]}"}
	[ -z "$inside" ] && return 0
	rest=$inside
	while [ -n "$rest" ]; do
		rest=${rest#"${rest%%[! ]*}"}
		case "$rest" in
			\"*) ;;
			*) return 1 ;;
		esac
		rest=${rest#\"}
		tok=${rest%%\"*}
		case "$rest" in
			*"\""*) ;;
			*) return 1 ;;
		esac
		rest=${rest#*\"}
		np_version_token_ok "$tok" || return 1
		printf '%s\n' "$tok"
		rest=${rest#"${rest%%[! ]*}"}
		[ -z "$rest" ] && break
		case "$rest" in
			,*) rest=${rest#,} ;;
			*) return 1 ;;
		esac
	done
}

# Doctor uses this when the file is present. A file that is not a version list is a problem.
np_doctor_version_info() {
	local file out
	file=${NP_VERSION_INFO:-$NP_HERE/version-info.js}
	[ -f "$file" ] || return 0
	if ! out=$(np_parse_version_info "$file"); then
		np_problem "version-info.js was not used. It is not a list of version numbers."
		np_say "The file is never executed."
		return 1
	fi
	if [ -z "$out" ]; then
		np_say "version-info.js: (none)"
	else
		np_say "version-info.js: $(printf '%s\n' "$out" | paste -sd, -)"
	fi
	return 0
}

# Compare versions. unknown-<timestamp> and empty sort below every real version.
# Echoes -1, 0, or 1 for $1 < $2, $1 == $2, $1 > $2.
np_version_cmp() {
	local a=$1 b=$2 ak=1 bk=1 top
	case "$a" in unknown-* | "") ak=0 ;; esac
	case "$b" in unknown-* | "") bk=0 ;; esac
	if [ "$ak" -lt "$bk" ]; then
		echo -1
		return
	fi
	if [ "$ak" -gt "$bk" ]; then
		echo 1
		return
	fi
	if [ "$a" = "$b" ]; then
		echo 0
		return
	fi
	top=$(printf '%s\n%s\n' "$a" "$b" | LC_ALL=C sort -V | head -n 1)
	if [ "$top" = "$a" ]; then
		echo -1
	else
		echo 1
	fi
}

np_version_ge() {
	[ "$(np_version_cmp "$1" "$2")" -ge 0 ]
}

np_toml_get() { # file, key -> value without quotes; empty if missing
	local file=$1 key=$2 line value
	[ -f "$file" ] || return 0
	line=$(LC_ALL=C grep -E "^[[:space:]]*${key}[[:space:]]*=" "$file" | tail -n 1) || true
	value=${line#*=}
	value=$(printf '%s' "$value" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//")
	printf '%s' "$value"
}

np_installed_file() {
	printf '%s/installed.toml' "$NP_HERE"
}

# 0 when the file is missing or every line is a setting, a comment, or a sha256 note.
np_installed_line_ok() { # line
	local line=$1 key value rest hex path
	case "$line" in
		"" | \#* | [[:space:]]\#*) return 0 ;;
		"sha256 "*)
			rest=${line#sha256 }
			hex=${rest%%[[:space:]]*}
			path=${rest#"$hex"}
			path=${path#"${path%%[![:space:]]*}"}
			case "$hex" in
				"" | *[!0-9a-fA-F]*) return 1 ;;
			esac
			case "$path" in
				"" | *[[:space:]]*) return 1 ;;
			esac
			return 0
			;;
	esac
	case "$line" in
		*=*) ;;
		*) return 1 ;;
	esac
	key=${line%%=*}
	key=$(printf '%s' "$key" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
	case "$key" in
		[A-Za-z_][A-Za-z0-9_.-]*) ;;
		*) return 1 ;;
	esac
	value=${line#*=}
	value=$(printf '%s' "$value" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')
	case "$value" in
		\"*\") ;;
		\"* | *\"*) return 1 ;;
	esac
	return 0
}

np_installed_parse_ok() {
	local file line
	file=$(np_installed_file)
	[ -f "$file" ] || return 0
	[ -r "$file" ] || return 1
	while IFS= read -r line || [ -n "$line" ]; do
		np_installed_line_ok "$line" || return 1
	done < "$file"
	return 0
}

np_installed_get() {
	local file
	file=$(np_installed_file)
	if [ -f "$file" ] && [ ! -r "$file" ]; then
		NP_INSTALLED_BROKEN=1
		if [ "${NP_INSTALLED_BROKEN_FILE:-}" != "$file" ]; then
			NP_INSTALLED_BROKEN_FILE=$file
			np_warn "Cannot read $file. This account cannot see the recorded version." >&2
		fi
		return 0
	fi
	if ! np_installed_parse_ok; then
		NP_INSTALLED_BROKEN=1
		if [ "${NP_INSTALLED_BROKEN_FILE:-}" != "$file" ]; then
			NP_INSTALLED_BROKEN_FILE=$file
			np_warn "installed.toml could not be parsed. This install is treated as unknown." >&2
		fi
		return 0
	fi
	NP_INSTALLED_BROKEN=0
	np_toml_get "$file" "$1"
}

np_config_file() {
	local path=$NP_HERE/config.toml
	if [ -L "$path" ]; then
		readlink -f "$path"
	else
		printf '%s' "$path"
	fi
}

# One CliKt value. NP_CLI replaces the website container in tests.
# A real container is used only when the file is a SquashFS image.
np_cli_run() { # command
	local sif magic runner config
	if [ -n "${NP_CLI:-}" ]; then
		"$NP_CLI" "$1" 2>/dev/null || true
		return 0
	fi
	sif=${NP_HERE:-}/nextPYP.sif
	[ -f "$sif" ] || return 0
	magic=$(od -An -t x1 -N 4 "$sif" 2>/dev/null | tr -d ' \n' || true)
	[ "$magic" = "68737173" ] || return 0
	runner=${NP_APPTAINER:-apptainer}
	command -v "$runner" >/dev/null 2>&1 || return 0
	config=$(np_config_file)
	[ -f "$config" ] || return 0
	# A container that does not answer must not freeze an upgrade. The config file
	# is the fallback when this returns nothing.
	if command -v timeout >/dev/null 2>&1; then
		timeout 20 "$runner" exec --no-home --bind "$config:/var/micromon/config.toml" "$sif" \
			java -Xmx64M -Djava.awt.headless=true \
			-Dlogback.configurationFile=logback-cli.xml \
			@/opt/micromon/bin/classpath.txt \
			edu.duke.bartesaghi.micromon.CliKt "$1" 2>/dev/null || true
	else
		"$runner" exec --no-home --bind "$config:/var/micromon/config.toml" "$sif" \
			java -Xmx64M -Djava.awt.headless=true \
			-Dlogback.configurationFile=logback-cli.xml \
			@/opt/micromon/bin/classpath.txt \
			edu.duke.bartesaghi.micromon.CliKt "$1" 2>/dev/null || true
	fi
}

# The container path from the [pyp] table only. mock.container is a different file.
np_config_pyp_container() {
	local config
	config=$(np_config_file)
	[ -f "$config" ] || return 0
	awk '
		/^\[/ { section = $0; next }
		section == "[pyp]" && /^[[:space:]]*container[[:space:]]*=/ {
			value = $0
			sub(/^[[:space:]]*container[[:space:]]*=[[:space:]]*/, "", value)
			gsub(/^["'\'']|["'\''][[:space:]]*$/, "", value)
			print value
			exit
		}
	' "$config"
}

# Fill any unset path from installed.toml, then CliKt, then config.toml.
# A pyp.container path replaces the assumed sharedExec/containers folder.
# Values already set by the caller (tests, nextpyp setup) are kept for the three directories.
np_load_paths() {
	local v config container
	v=$(np_installed_get localDir)
	[ -n "$v" ] && NP_LOCAL=$v
	v=$(np_installed_get sharedDir)
	[ -n "$v" ] && NP_SHARED=$v
	v=$(np_installed_get sharedExecDir)
	[ -n "$v" ] && NP_SHARED_EXEC=$v
	if [ -z "${NP_LOCAL:-}" ]; then
		NP_LOCAL=$(np_cli_run localdir)
	fi
	if [ -z "${NP_SHARED:-}" ]; then
		NP_SHARED=$(np_cli_run shareddatadir)
	fi
	if [ -z "${NP_SHARED_EXEC:-}" ]; then
		NP_SHARED_EXEC=$(np_cli_run sharedexecdir)
	fi
	config=$(np_config_file)
	if [ -z "${NP_LOCAL:-}" ]; then
		NP_LOCAL=$(np_toml_get "$config" localDir)
	fi
	if [ -z "${NP_SHARED:-}" ]; then
		NP_SHARED=$(np_toml_get "$config" sharedDir)
	fi
	if [ -z "${NP_SHARED_EXEC:-}" ]; then
		NP_SHARED_EXEC=$(np_toml_get "$config" sharedExecDir)
	fi
	# A workstation install keeps the container next to the app.
	if [ -z "${NP_SHARED_EXEC:-}" ]; then
		NP_SHARED_EXEC=$NP_HERE
	fi
	# The website container is only asked when the path is not already recorded.
	# Starting it as the administrator can wait forever, after the root handoff
	# has already printed its last line.
	container=$(np_config_pyp_container)
	if [ -z "$container" ] && [ -e "${NP_SHARED_EXEC:-}/containers/pyp.sif" ]; then
		container=$NP_SHARED_EXEC/containers/pyp.sif
	fi
	if [ -z "$container" ]; then
		container=$(np_cli_run container)
	fi
	if [ -n "$container" ] && np_valid_abs_path "$container"; then
		NP_CONTAINER_FILE=$container
		NP_CONTAINERS=$(dirname -- "$container")
	else
		NP_CONTAINERS=$NP_SHARED_EXEC/containers
		NP_CONTAINER_FILE=$NP_CONTAINERS/pyp.sif
	fi
}

# NP_USER_NAME replaces the current login in tests.
np_user_name() {
	if [ -n "${NP_USER_NAME:-}" ]; then
		printf '%s' "$NP_USER_NAME"
		return 0
	fi
	id -un
}

np_actor_in_group() { # account, group
	[ -n "$1" ] && [ -n "$2" ] || return 1
	id -nG "$1" 2>/dev/null | tr ' ' '\n' | grep -qx "$2"
}

# The account systemd uses to run the website. install.env wins, then the local folder's owner.
# The service account named in the environment or install.env. The local-folder
# owner is not used here: that fallback is only for reachability checks.
np_service_account_named() {
	local user line
	user=${PYP_USER:-}
	if [ -z "$user" ] && [ -n "${NP_HERE:-}" ] && [ -f "$NP_HERE/install.env" ]; then
		while IFS= read -r line || [ -n "$line" ]; do
			case "$line" in
				PYP_USER=*) user=${line#PYP_USER=} ;;
			esac
		done < "$NP_HERE/install.env"
	fi
	if [ -n "$user" ] && np_valid_account "$user"; then
		printf '%s' "$user"
		return 0
	fi
	return 1
}

np_service_account() {
	if np_service_account_named; then
		return 0
	fi
	np_load_paths
	if [ -n "${NP_LOCAL:-}" ] && [ -d "$NP_LOCAL" ]; then
		stat -c '%U' -- "$NP_LOCAL"
		return 0
	fi
	return 1
}

# The website account must not write maintenance or the download status.
# A user-mode install, where that account is the recorded owner, still may.
np_refuse_service_writer() {
	local me service owner
	me=$(np_user_name)
	[ "$me" = "root" ] && return 0
	service=$(np_service_account_named || true)
	[ -n "$service" ] || return 0
	[ "$me" = "$service" ] || return 0
	owner=$(np_installed_get owner 2>/dev/null || true)
	if [ -n "$owner" ] && [ "$me" = "$owner" ]; then
		return 0
	fi
	np_fail "$NP_REFUSED" \
		"The service account $service cannot change this." \
		"maintenance and the download status are written by the administrator." \
		"Run it as ${owner:-the administrator}, or with sudo."
}

np_require_owner() {
	local owner group me
	owner=$(np_installed_get owner)
	[ -n "$owner" ] || return 0
	me=$(np_user_name)
	[ "$me" = "$owner" ] && return 0
	[ "$me" = "root" ] && return 0
	group=$(np_installed_get adminGroup)
	if np_actor_in_group "$me" "$group"; then
		return 0
	fi
	np_fail "$NP_REFUSED" \
		"This install is owned by $owner." \
		"It is being run as $me." \
		"Run it as $owner, or with sudo."
}

# start and stop also allow the service account, because the systemd unit runs as that account.
np_require_service_caller() {
	local owner group me service
	owner=$(np_installed_get owner)
	[ -n "$owner" ] || return 0
	me=$(np_user_name)
	[ "$me" = "$owner" ] && return 0
	[ "$me" = "root" ] && return 0
	group=$(np_installed_get adminGroup)
	if np_actor_in_group "$me" "$group"; then
		return 0
	fi
	service=$(np_service_account || true)
	if [ -n "$service" ] && [ "$me" = "$service" ]; then
		return 0
	fi
	np_fail "$NP_REFUSED" \
		"This install is owned by $owner." \
		"It is being run as $me." \
		"Run it as $owner, as ${service:-the service account}, or with sudo."
}

# A directory Apptainer can enter. / makes it warn "No current working directory set".
np_cwd_ok() {
	[ -n "$1" ] && [ "$1" != / ] && [ -d "$1" ] && [ -x "$1" ] && [ -r "$1" ]
}

# Apptainer enters the caller's working directory. Another account cannot enter
# a private home, so start and stop leave that directory. A usable directory is
# kept: moving to / is what prints the repeated mount warning.
np_use_service_cwd() { # account, empty when this user will keep running
	local account=${1:-} cwd dir
	cwd=$(pwd -P 2>/dev/null || true)
	if [ -z "$account" ] && np_cwd_ok "$cwd"; then
		return 0
	fi
	for dir in "${NP_HERE:-}" /tmp; do
		np_cwd_ok "$dir" || continue
		cd "$dir" 2>/dev/null && return 0
	done
}

# start, stop, and restart change files owned by the service account. The
# administrator may run the command. The work itself runs as that account.
# NP_REEXEC_LOG records the account and returns, so a test does not call sudo.
np_reexec_as_service() {
	local me service sudo_bin
	me=$(np_user_name)
	service=$(np_service_account 2>/dev/null || true)
	[ -n "$service" ] || return 0
	if [ "$me" = "$service" ]; then
		# A test records the account and keeps its own directory.
		[ -n "${NP_REEXEC_LOG:-}" ] || np_use_service_cwd
		return 0
	fi
	[ "${NP_AS_SERVICE:-}" = 1 ] && return 0
	if [ -n "${NP_REEXEC_LOG:-}" ]; then
		printf '%s\n' "$service" > "$NP_REEXEC_LOG"
		return 0
	fi
	np_say "Running as $service."
	np_use_service_cwd "$service"
	if [ "$me" = "root" ] && [ -z "${NP_SUDO:-}" ] && command -v runuser >/dev/null 2>&1; then
		export NP_AS_SERVICE=1
		exec runuser -u "$service" -- "$0" "$@"
	fi
	sudo_bin=${NP_SUDO:-${PYP_SUDO:-sudo}}
	if ! command -v "$sudo_bin" >/dev/null 2>&1 && [ ! -x "$sudo_bin" ]; then
		np_fail "$NP_REFUSED" \
			"This command must run as $service." \
			"It is being run as $me." \
			"Run: sudo -u $service $0 $*"
	fi
	export NP_AS_SERVICE=1
	exec "$sudo_bin" -u "$service" -- "$0" "$@"
}

# Remove a file. In a sticky directory only the owner can unlink it, so a
# failed rm is tried again as that owner. Root can unlink it directly.
np_remove_as_owner() { # path
	local path=$1 owner
	rm -f -- "$path" 2>/dev/null && return 0
	[ -e "$path" ] || return 0
	owner=$(stat -c '%U' -- "$path" 2>/dev/null || true)
	[ -n "$owner" ] || return 1
	[ "$owner" = "$(id -un)" ] && return 1
	if [ "$(id -u)" = 0 ] && [ -z "${NP_SUDO:-}" ] && command -v runuser >/dev/null 2>&1; then
		runuser -u "$owner" -- rm -f -- "$path"
		return
	fi
	np_sudo_cmd -n -u "$owner" -- rm -f -- "$path"
}

# user-add runs as root. The login that used sudo must own the install or be in the admin group.
np_require_sudo_admin() {
	local owner group actor me
	owner=$(np_installed_get owner)
	[ -n "$owner" ] || return 0
	me=$(np_user_name)
	actor=$me
	if [ "$me" = "root" ] && [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != "root" ]; then
		actor=$SUDO_USER
	fi
	[ "$actor" = "root" ] && return 0
	[ "$actor" = "$owner" ] && return 0
	group=$(np_installed_get adminGroup)
	if np_actor_in_group "$actor" "$group"; then
		return 0
	fi
	np_fail "$NP_REFUSED" \
		"This install is owned by $owner." \
		"user-add is being run for $actor." \
		"Run it as $owner, or as a member of the admin group."
}

np_write_installed() { # version, previous, owner
	local dest tmp
	dest=$(np_installed_file)
	tmp=$dest.new
	cat > "$tmp" <<EOF
version = "$1"
installedAt = "$(np_utc)"
previousVersion = "$2"
localDir = "${NP_LOCAL:-}"
sharedDir = "${NP_SHARED:-}"
sharedExecDir = "${NP_SHARED_EXEC:-}"
owner = "$3"
mode = "script"
EOF
	if [ -n "${PYP_ADMIN_GROUP:-}" ]; then
		printf 'adminGroup = "%s"\n' "$PYP_ADMIN_GROUP" >> "$tmp"
	fi
	np_append_tree_checksums "$tmp"
	mv -f "$tmp" "$dest"
	np_share_admin_file "$dest" >/dev/null
}

# sha256 <hex> <relative-path> in installed.toml. The path has no spaces.
np_installed_checksum() { # relative path
	local file
	file=$(np_installed_file)
	[ -f "$file" ] && [ -r "$file" ] || return 0
	awk -v p="$1" '$1 == "sha256" && $3 == p { print $2; exit }' "$file"
}

np_sum_noted() { # relative path
	[ -n "${NP_FILE_SUMS:-}" ] && [ -f "$NP_FILE_SUMS" ] || return 1
	awk -v p="$1" '$1 == "sha256" && $3 == p { found = 1 } END { exit found ? 0 : 1 }' "$NP_FILE_SUMS"
}

np_note_file_sum() { # relative path, hex
	[ -n "${NP_FILE_SUMS:-}" ] || return 0
	case "$1" in
		*' '* | *$'\n'* | *$'\t'*) return 0 ;;
	esac
	np_sum_noted "$1" && return 0
	printf 'sha256 %s %s\n' "$2" "$1" >> "$NP_FILE_SUMS"
}

# Checksums for workflows, templates, and cli. A path already noted keeps that hash,
# so a preserved local edit is not recorded as the shipped file.
np_append_tree_checksums() { # destination file
	local out=$1 root file rel sum recorded
	if [ -n "${NP_FILE_SUMS:-}" ] && [ -f "$NP_FILE_SUMS" ]; then
		cat "$NP_FILE_SUMS" >> "$out"
	fi
	for root in workflows templates cli; do
		[ -d "$NP_HERE/$root" ] || continue
		while IFS= read -r -d '' file; do
			case "$file" in
				*.new) continue ;;
			esac
			rel=${file#"$NP_HERE/"}
			case "$rel" in
				*' '* | *$'\n'* | *$'\t'*) continue ;;
			esac
			np_sum_noted "$rel" && continue
			sum=$(np_sha256_file "$file")
			recorded=$(np_installed_checksum "$rel")
			if [ -n "$recorded" ] && [ "$sum" != "$recorded" ]; then
				sum=$recorded
			fi
			printf 'sha256 %s %s\n' "$sum" "$rel" >> "$out"
		done < <(find "$NP_HERE/$root" -type f -print0)
	done
}

# Copy a locally edited file back after the new tree is in place, and leave the
# release copy beside it as <name>.new.
np_restore_local_edits() { # saved tree, installed tree, relative prefix
	local saved=$1 installed=$2 prefix=$3 oldfile base rel target sum recorded
	[ -d "$saved" ] || return 0
	while IFS= read -r -d '' oldfile; do
		base=${oldfile#"$saved/"}
		rel=$prefix/$base
		target=$installed/$base
		sum=$(np_sha256_file "$oldfile")
		recorded=$(np_installed_checksum "$rel")
		if [ ! -e "$target" ]; then
			mkdir -p "$(dirname "$target")"
			cp -a "$oldfile" "$target"
			np_say "Kept $rel. The new release does not include it."
			np_note_file_sum "$rel" "${recorded:-$sum}"
		elif [ -n "$recorded" ] && [ "$sum" != "$recorded" ]; then
			if [ -e "$target.new" ]; then
				np_warn "$rel.new already exists and was left in place."
			else
				mv -- "$target" "$target.new"
			fi
			cp -a "$oldfile" "$target"
			np_say "Kept local edits in $rel. The new file is $rel.new."
			np_note_file_sum "$rel" "$recorded"
		else
			np_note_file_sum "$rel" "$(np_sha256_file "$target")"
		fi
	done < <(find "$saved" -type f ! -name '*.new' -print0)
	while IFS= read -r -d '' target; do
		base=${target#"$installed/"}
		rel=$prefix/$base
		np_note_file_sum "$rel" "$(np_sha256_file "$target")"
	done < <(find "$installed" -type f ! -name '*.new' -print0)
}

np_swap_editable_dir() { # relative dir, staging dir, previous version
	local rel=$1 stage=$2 old=$3 src dest
	src=$stage/$rel
	[ -d "$src" ] || return 0
	# prefetch creates the directory even when the release has no files in it.
	if [ -z "$(find "$src" -type f -print -quit)" ]; then
		return 0
	fi
	mkdir -p "$NP_HERE/previous/$old"
	if [ -d "$NP_HERE/$rel" ]; then
		dest=$NP_HERE/previous/$old/$rel
		# Rolling channels reuse the version name (test, nightly). A previous
		# upgrade already left previous/$old/$rel, and mv into that directory
		# nests as $rel/$rel ("Directory not empty" on the next run).
		if [ -e "$dest" ] || [ -L "$dest" ]; then
			rm -rf -- "$dest"
		fi
		np_mv "$NP_HERE/$rel" "$dest"
	fi
	np_mv "$src" "$NP_HERE/$rel"
	if [ -d "$NP_HERE/previous/$old/$rel" ]; then
		np_restore_local_edits "$NP_HERE/previous/$old/$rel" "$NP_HERE/$rel" "$rel"
	fi
}

# Copy the current user-processor onto each per-user setuid helper.
# One user's failure is reported and does not fail the caller.
np_install_user_processor() { # source, destination, account
	local src=$1 dest=$2 user=$3 dir gid egid tmp sudo_bin
	np_valid_account "$user" || return 1
	dir=$(dirname "$dest")
	if [ "$(np_euid)" = 0 ]; then
		sudo_bin=${NP_SUDO:-sudo}
		"$sudo_bin" -u "$user" -- cp -- "$src" "$dest" || return 1
		"$sudo_bin" -u "$user" -- chmod u=rwx,g=rx,o= -- "$dest" || return 1
		"$sudo_bin" -u "$user" -- chmod u+s -- "$dest" || return 1
	else
		tmp=$(mktemp "$dir/.user-processor.XXXXXX") || return 1
		cp -- "$src" "$tmp" || { rm -f "$tmp"; return 1; }
		chmod u=rwx,g=rx,o= -- "$tmp" || { rm -f "$tmp"; return 1; }
		chmod u+s -- "$tmp" || { rm -f "$tmp"; return 1; }
		mv -f -- "$tmp" "$dest" || { rm -f "$tmp"; return 1; }
	fi
	gid=$(stat -c '%g' -- "$dir")
	egid=$(stat -c '%g' -- "$dest")
	[ "$gid" = "$egid" ]
}

np_refresh_user_processors() {
	local dir src f user any=0 bin
	np_load_paths
	[ -n "${NP_SHARED:-}" ] || return 0
	dir=$NP_SHARED/user-processors
	[ -d "$dir" ] || return 0
	any=0
	for f in "$dir"/user-processor-*; do
		[ -f "$f" ] || continue
		any=1
		break
	done
	if [ "$any" = 0 ]; then
		np_say "No per-user processors to refresh."
		return 0
	fi
	src=$NP_HERE/user-processor
	if [ ! -f "$src" ]; then
		np_warn "user-processor is missing, so per-user processors were not refreshed."
		return 0
	fi
	if [ "$(np_euid)" != 0 ]; then
		bin=$(np_script_path)
		if [ -n "${NP_SUDO:-}" ] && [ -n "$bin" ]; then
			if [ -x "$bin" ] && "$NP_SUDO" -n -- "$bin" upgrade-users; then
				return 0
			elif [ ! -x "$bin" ] && "$NP_SUDO" -n -- bash "$bin" upgrade-users; then
				return 0
			fi
		elif [ -z "${NP_EUID:-}" ] && command -v sudo >/dev/null 2>&1 && sudo -n true >/dev/null 2>&1 && [ -n "$bin" ]; then
			if [ -x "$bin" ] && sudo -n -- "$bin" upgrade-users; then
				return 0
			elif [ ! -x "$bin" ] && sudo -n -- bash "$bin" upgrade-users; then
				return 0
			fi
		fi
		np_warn "Per-user processors were not refreshed. Run: sudo nextpyp upgrade-users"
		return 0
	fi
	for f in "$dir"/user-processor-*; do
		[ -f "$f" ] || continue
		user=${f##*/user-processor-}
		if np_install_user_processor "$src" "$f" "$user"; then
			np_say "Refreshed user processor for $user."
		else
			np_warn "Could not refresh the user processor for $user."
		fi
	done
	return 0
}

np_report_new_files() {
	local root file rel found=0
	for root in workflows templates cli; do
		[ -d "$NP_HERE/$root" ] || continue
		while IFS= read -r -d '' file; do
			rel=${file#"$NP_HERE/"}
			np_problem "Local edits were kept in ${rel%.new}. The release copy is $rel."
			found=1
		done < <(find "$NP_HERE/$root" -type f -name '*.new' -print0)
	done
	[ "$found" = 0 ]
}

np_journal() {
	printf '%s\n' "$1" >> "$NP_JOURNAL"
}

np_journal_field() { # key, such as new or old
	local journal=$NP_HERE/.swap-in-progress line
	[ -f "$journal" ] || return 1
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"$1="*)
				printf '%s' "${line#*=}"
				return 0
				;;
		esac
	done < "$journal"
	return 1
}

# 0 when every file named in the staged SHA256SUMS matches the staged copy
# or the copy already moved into place. No checksum file means not verified.
np_staged_release_verified() { # version
	local ver=$1 sums stage cstage line expected name actual path
	stage=$(np_staging_dir "$ver")
	cstage=$(np_container_staging "$ver")
	sums=$stage/SHA256SUMS
	[ -f "$sums" ] || return 1
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | \#*) continue ;;
		esac
		expected=${line%%[[:space:]]*}
		name=${line#"$expected"}
		name=${name#"${name%%[![:space:]]*}"}
		name=${name%%[[:space:]]*}
		[ -n "$expected" ] || continue
		[ -n "$name" ] || continue
		case "$name" in
			SHA256SUMS | SHA256SUMS.asc) continue ;;
		esac
		if [ "$(np_clean_note "$name")" != "$name" ]; then
			return 1
		fi
		path=""
		if [ -f "$stage/$name" ]; then
			path=$stage/$name
		elif [ "$name" = "pyp.sif" ] && [ -f "$cstage/pyp-$ver.sif" ]; then
			path=$cstage/pyp-$ver.sif
		elif [ "$name" = "pyp.sif" ] && [ -f "${NP_CONTAINERS:-}/pyp-$ver.sif" ]; then
			path=${NP_CONTAINERS}/pyp-$ver.sif
		elif [ -f "$NP_HERE/$name" ]; then
			path=$NP_HERE/$name
		else
			return 1
		fi
		actual=$(np_sha256_file "$path")
		[ "$actual" = "$expected" ] || return 1
	done < "$sums"
	return 0
}

# Finish file moves that the journal shows had not been undone. The journal stays
# until installed.toml records the new version.
np_swap_remaining() { # version, previous version
	local ver=$1 old=$2 name src stage cstage rel owner
	NP_JOURNAL=$NP_HERE/.swap-in-progress
	stage=$(np_staging_dir "$ver")
	cstage=$(np_container_staging "$ver")
	for name in $NP_SMALL_FILES; do
		src=$stage/$name
		[ -f "$src" ] || continue
		if [ -e "$NP_HERE/$name" ] || [ -L "$NP_HERE/$name" ]; then
			mkdir -p "$NP_HERE/previous/$old"
			np_mv "$NP_HERE/$name" "$NP_HERE/previous/$old/$name"
		fi
		np_mv "$src" "$NP_HERE/$name"
	done
	for rel in workflows templates cli; do
		np_swap_editable_dir "$rel" "$stage" "$old"
	done
	if [ -f "$cstage/pyp-$ver.sif" ] && [ ! -f "${NP_CONTAINERS:-}/pyp-$ver.sif" ]; then
		mkdir -p "$NP_CONTAINERS"
		np_mv "$cstage/pyp-$ver.sif" "$NP_CONTAINERS/pyp-$ver.sif"
	fi
	if [ -n "${NP_CONTAINERS:-}" ] && [ -f "$NP_CONTAINERS/pyp-$ver.sif" ]; then
		chmod 0444 "$NP_CONTAINERS/pyp-$ver.sif" || true
		np_retarget_container "pyp-$ver.sif" "$NP_CONTAINERS"
	fi
	owner=$(np_installed_get owner 2>/dev/null || true)
	if [ -z "$owner" ]; then
		owner=$(id -un)
	fi
	np_write_installed "$ver" "$old" "$owner"
	rm -f "$NP_HERE/.swap-in-progress"
}

# A leftover journal is finished when the staged release matches its checksums.
# Otherwise the recorded moves are undone.
np_recover_journal() {
	local ver old
	[ -f "$NP_HERE/.swap-in-progress" ] || return 0
	ver=$(np_journal_field new || true)
	old=$(np_journal_field old || true)
	if [ -n "$ver" ] && np_staged_release_verified "$ver"; then
		if [ "$(np_installed_get version 2>/dev/null || true)" = "$ver" ]; then
			rm -f "$NP_HERE/.swap-in-progress"
		else
			np_swap_remaining "$ver" "${old:-unknown}"
		fi
		np_say "Found an interrupted upgrade. The staged release $ver is verified. The interrupted swap was completed."
		return 0
	fi
	np_say "Found an interrupted upgrade. The staged release is not verified. The previous version was restored."
	np_undo
}

np_undo() {
	local journal=$NP_HERE/.swap-in-progress
	[ -f "$journal" ] || return 0
	np_say "Restoring the previous version from the swap journal."
	local line
	# Run recorded undo commands from last to first. Only the commands this file writes are allowed.
	while IFS= read -r line; do
		case "$line" in
			"mv -- "* | "ln -sfn "* | "cp -a "* | "rm -f "*)
				# shellcheck disable=SC2086
				eval "$line" || np_warn "undo step failed: $line"
				;;
			new=* | old=* | phase=*) ;;
			"") ;;
			*) np_warn "skipping unexpected journal line" ;;
		esac
	done < <(tail -r "$journal" 2>/dev/null || tac "$journal")
	rm -f "$journal"
}

np_begin_activation() {
	NP_JOURNAL=$NP_HERE/.swap-in-progress
	np_in_activation=1
	trap 'np_activation_interrupted' INT TERM
	trap 'np_activation_exit' EXIT
}

np_activation_interrupted() {
	if [ "${np_in_activation:-0}" = 1 ]; then
		np_deferred_signal=1
		np_say "Interrupt received; it will take effect after the current swap step."
		return
	fi
	exit "$NP_INTERRUPTED"
}

np_activation_exit() {
	if [ "${np_in_activation:-0}" = 1 ]; then
		np_in_activation=0
		np_say "ERROR: the swap failed; the previous version is being restored." >&2
		np_undo
		trap - EXIT
		if [ "${NP_MAINTENANCE_BY_UPGRADE:-0}" = 1 ]; then
			np_maintenance_off || np_warn "Could not clear the maintenance flag. Run: nextpyp maintenance off"
		fi
		if [ "${NP_SERVICE_STOPPED:-0}" = 1 ]; then
			np_start_service || np_warn "Could not start the previous version. Run: nextpyp start"
		fi
		rm -f "${NP_EXEC_COPY_PATH:-}" 2>/dev/null || true
		exit "$NP_ACTIVATE"
	fi
}

np_check_deferred() {
	if [ "${np_deferred_signal:-0}" = 1 ]; then
		np_in_activation=0
		np_undo
		np_fail "$NP_INTERRUPTED" \
			"The upgrade was interrupted." \
			"The previous version has been restored." \
			"Re-run the same command to try again."
	fi
}

np_end_activation() {
	np_in_activation=0
	rm -f "$NP_HERE/.swap-in-progress"
	trap - INT TERM EXIT
}

# Move $1 onto $2 and record the inverse move.
np_mv() {
	mkdir -p "$(dirname "$2")"
	mv -- "$1" "$2"
	printf 'mv -- %q %q\n' "$2" "$1" >> "$NP_JOURNAL"
}

np_current_version() {
	local v
	v=$(np_installed_get version)
	if [ -n "$v" ]; then
		printf '%s' "$v"
		return
	fi
	printf 'unknown-%s' "$(date -u +%Y%m%dT%H%M%SZ)"
}

np_staging_dir() {
	printf '%s/.staging/%s' "$NP_HERE" "$1"
}

np_container_staging() {
	printf '%s/.staging/%s' "$NP_CONTAINERS" "$1"
}

# A filesystem command stops after 10 seconds. NP_TIMEOUT replaces timeout.
# NP_PROBE_SEC replaces the limit. Exit 124 means the path did not answer.
np_fs_run() { # path, command, args...
	local path=$1 rc=0 bin
	shift
	bin=${NP_TIMEOUT:-timeout}
	if [ ! -x "$bin" ] && ! command -v "$bin" >/dev/null 2>&1; then
		"$@"
		return $?
	fi
	"$bin" "${NP_PROBE_SEC:-10}" "$@" || rc=$?
	if [ "$rc" = 124 ]; then
		np_warn "$path is not responding (hung mount?)" >&2
		return 124
	fi
	return "$rc"
}

np_free_kib() { # path
	local out rc=0
	out=$(np_fs_run "$1" df -Pk "$1") || rc=$?
	if [ "$rc" != 0 ]; then
		return 0
	fi
	printf '%s\n' "$out" | tail -n 1 | awk '{print $4}'
}

# A small file proves the account can still write. NP_QUOTA_WRITE=fail stands in for a full quota.
np_probe_write() { # directory
	local dir=$1 probe
	np_fs_run "$dir" test -d "$dir" || return 1
	np_fs_run "$dir" test -w "$dir" || return 1
	if [ "${NP_QUOTA_WRITE:-}" = fail ]; then
		return 1
	fi
	probe=$dir/.np-quota-probe.$$
	if echo probe > "$probe" 2>/dev/null; then
		rm -f "$probe"
		return 0
	fi
	rm -f "$probe"
	return 1
}

# Print quota output when a tool is available. 0 when a number is marked over quota (26G*).
# NP_QUOTA and NP_LFS_QUOTA replace quota and lfs in tests.
np_quota_explain() { # directory
	local dir=$1 out=""
	if [ -n "${NP_QUOTA+x}" ]; then
		out=$("$NP_QUOTA" -s "$dir" 2>/dev/null || true)
	elif command -v quota >/dev/null 2>&1; then
		out=$(timeout 5 quota -s 2>/dev/null || true)
	fi
	if [ -n "${NP_LFS_QUOTA+x}" ]; then
		out=${out}$'\n'$("$NP_LFS_QUOTA" "$dir" 2>/dev/null || true)
	elif command -v lfs >/dev/null 2>&1; then
		out=${out}$'\n'$(timeout 5 lfs quota "$dir" 2>/dev/null || true)
	fi
	[ -n "$out" ] || return 1
	if printf '%s\n' "$out" | grep -Eq '[0-9.][KMGT]?\*'; then
		np_warn "Disk quota is exceeded."
		printf '%s\n' "$out"
		return 0
	fi
	return 1
}

# 0 when the directory cannot take a new file. The message names quota.
np_quota_blocked() { # directory
	np_probe_write "$1" && return 1
	np_warn "Could not write in $1. A disk quota is a likely cause."
	np_quota_explain "$1" || true
	return 0
}

# Copy or resume one file into $dest. Never writes $dest until the bytes are complete,
# so a live file of the same name is not truncated. The fourth argument is 1 when the
# file is required.
# The account that may own a file we hardlink. An explicit PYP_ADMIN wins.
np_adopt_admin() {
	local recorded=""
	if [ -n "${PYP_ADMIN:-}" ]; then
		printf '%s' "$PYP_ADMIN"
		return 0
	fi
	if [ -n "${NP_HERE:-}" ]; then
		recorded=$(np_installed_get owner 2>/dev/null || true)
	fi
	if [ -n "$recorded" ] && [ "$recorded" != "root" ]; then
		printf '%s' "$recorded"
		return 0
	fi
	id -un
}

# Place src at dest. The default is a copy (reflink when the filesystem allows it).
# PYP_ADOPT_HARDLINK=true links instead, and only when src is owned by the admin.
# The link is kept only when the checksum still matches afterwards.
np_adopt_file() { # source, destination
	local src=$1 dest=$2 admin owner before after
	admin=$(np_adopt_admin)
	owner=$(stat -c '%U' "$src" 2>/dev/null || echo "")
	if [ "${PYP_ADOPT_HARDLINK:-}" = "true" ] && [ "$owner" = "$admin" ]; then
		if ln "$src" "$dest" 2>/dev/null; then
			before=$(np_sha256_file "$src")
			after=$(np_sha256_file "$dest")
			if [ "$before" != "$after" ] || { [ -n "${NP_ADOPT_HASH:-}" ] && [ "$after" != "$NP_ADOPT_HASH" ]; }; then
				rm -f "$dest"
				np_fail "$NP_VERIFY" \
					"The linked file does not match its checksum." \
					"Source $src was not left in place at $dest." \
					"Unset PYP_ADOPT_HARDLINK to copy the file instead."
			fi
			np_say "Linked $src (same file, owned by $admin)."
			return 0
		fi
		np_warn "Could not link $src. Copying it instead."
	elif [ "${PYP_ADOPT_HARDLINK:-}" = "true" ]; then
		np_warn "Not linking $src because it is owned by ${owner:-unknown}, not $admin. Copying it instead."
	fi
	cp -a --reflink=auto "$src" "$dest" || return 1
}

# Response headers. NP_HEADERS is a file that stands in for the server in tests.
np_fetch_headers() { # url
	if [ -n "${NP_HEADERS+x}" ]; then
		[ -f "$NP_HEADERS" ] && cat "$NP_HEADERS"
		return 0
	fi
	if command -v curl >/dev/null 2>&1; then
		curl -fsI -L --max-time 20 "$1" 2>/dev/null || true
		return 0
	fi
	if command -v wget >/dev/null 2>&1; then
		wget -S --spider -q --timeout=20 "$1" 2>&1 || true
	fi
}

np_header_field() { # header name, headers on stdin
	awk -v name="$1" '
		BEGIN { IGNORECASE = 1 }
		{
			line = $0
			sub(/\r$/, "", line)
		}
		line ~ "^[[:space:]]*" name ":" {
			sub("^[^:]*:[[:space:]]*", "", line)
			print line
			exit
		}
	'
}

# Full object size. Content-Range wins: a one-byte probe reports the whole file
# there, while Content-Length is only the byte that was returned.
np_header_length() { # headers on stdin
	awk '
		BEGIN { IGNORECASE = 1; length_value = ""; range_total = "" }
		{
			line = $0
			sub(/\r$/, "", line)
		}
		line ~ /^[[:space:]]*Content-Range:/ {
			if (match(line, /\/[0-9]+/)) {
				range_total = substr(line, RSTART + 1, RLENGTH - 1)
			}
		}
		line ~ /^[[:space:]]*Content-Length:/ {
			sub(/^[^:]*:[[:space:]]*/, "", line)
			gsub(/[[:space:]]/, "", line)
			if (line ~ /^[0-9]+$/) {
				length_value = line
			}
		}
		END {
			if (range_total ~ /^[0-9]+$/) {
				print range_total
			} else if (length_value ~ /^[0-9]+$/) {
				print length_value
			}
		}
	'
}

# Bytes the release server will send for this URL. Empty when the server does not say.
np_remote_size() { # url
	local headers length
	headers=$(np_fetch_headers "$1")
	length=$(printf '%s\n' "$headers" | np_header_length)
	if [ -n "$length" ]; then
		printf '%s\n' "$length"
		return 0
	fi
	# A HEAD response with no length. One byte names the full size in Content-Range.
	# NP_HEADERS means a test already supplied the only response.
	if [ -n "${NP_HEADERS+x}" ]; then
		return 1
	fi
	if ! command -v curl >/dev/null 2>&1; then
		return 1
	fi
	headers=$(curl -fsL -r 0-0 -D - -o /dev/null --max-time 20 "$1" 2>/dev/null || true)
	length=$(printf '%s\n' "$headers" | np_header_length)
	[ -n "$length" ] || return 1
	printf '%s\n' "$length"
}

# Size to store while a container is transferring. A local copy is measured directly.
# A remote copy uses the server's length. A failed lookup keeps a size already recorded.
np_fetch_expected_bytes() { # url, local file or empty
	local url=$1 local_file=${2:-} total="" old path
	np_load_paths
	if [ -n "$local_file" ] && [ -f "$local_file" ]; then
		total=$(stat -c '%s' "$local_file" 2>/dev/null || echo 0)
	elif [ -n "$url" ]; then
		total=$(np_remote_size "$url" 2>/dev/null || true)
	fi
	case "$total" in
		'' | *[!0-9]* | 0)
			path=$(np_fetch_status_path)
			old=""
			if [ -f "$path" ]; then
				old=$(np_json_field "$path" total 2>/dev/null || true)
			fi
			case "$old" in
				'' | *[!0-9]* | 0) total=0 ;;
				*) total=$old ;;
			esac
			;;
	esac
	printf '%s\n' "$total"
}

np_bytes_gib() { # bytes
	awk -v b="${1:-0}" 'BEGIN { printf "%.1f", b / 1024 / 1024 / 1024 }'
}

# Twenty-character bar. The arrow marks how far a read has gotten.
np_fraction_bar() { # have, total
	awk -v have="${1:-0}" -v total="${2:-0}" 'BEGIN {
		width = 20
		filled = 0
		if (total+0 > 0) {
			filled = int(width * have / total)
		}
		if (filled < 0) filled = 0
		if (filled > width) filled = width
		bar = ""
		for (i = 0; i < filled; i++) bar = bar "="
		if (filled < width) {
			bar = bar ">"
			filled++
		}
		for (i = filled; i < width; i++) bar = bar " "
		printf "[%s]", bar
	}'
}

# Megabytes until the file reaches 1 GiB. One decimal of a 0.4 GiB file stays
# at 0.0 for the first fifty megabytes, which looks like a stuck checksum.
np_hash_amount() { # have, total
	awk -v have="${1:-0}" -v total="${2:-0}" 'BEGIN {
		if (total+0 >= 1024 * 1024 * 1024) {
			printf "%.1f/%.1f GiB", have / 1024 / 1024 / 1024, total / 1024 / 1024 / 1024
		} else {
			printf "%d/%d MiB", int(have / 1024 / 1024), int((total + 1024 * 1024 - 1) / 1024 / 1024)
		}
	}'
}

# One repeating status line. Each sample ends with a newline, so the upgrade
# log shows it at once, then moves back up so the next sample replaces it.
np_progress_redraw() {
	local text=$1 width pad=0 clear=""
	[ "${NP_QUIET:-}" = 1 ] && return 0
	width=${#text}
	if [ "${NP_PROGRESS_WIDTH:-0}" -gt "$width" ]; then
		pad=$((NP_PROGRESS_WIDTH - width))
		clear=$(printf '%*s' "$pad" '')
	fi
	NP_PROGRESS_WIDTH=$width
	if [ "${NP_PROGRESS_SHOWN:-0}" = 1 ]; then
		printf '\033[1A\r%s%s\n' "$text" "$clear" >&2
	else
		printf '%s%s\n' "$text" "$clear" >&2
	fi
	NP_PROGRESS_SHOWN=1
}

# The status line already ends on its own line. The next message follows it.
np_progress_finish() {
	[ "${NP_PROGRESS_SHOWN:-0}" = 1 ] || return 0
	NP_PROGRESS_SHOWN=0
	NP_PROGRESS_WIDTH=0
}

# One line for a container transfer. The total is omitted when the server did not say.
np_download_progress() { # name, bytes so far, total bytes or empty
	local name=$1 have=$2 total=${3:-}
	case "$total" in
		'' | *[!0-9]* | 0)
			np_progress_redraw "$name  $(np_bytes_gib "$have") GiB"
			;;
		*)
			np_progress_redraw "$name  $(np_bytes_gib "$have")/$(np_bytes_gib "$total") GiB"
			;;
	esac
}

# Once per run, warn when the server will not resume a dropped download.
np_check_resume() { # url, file name
	local headers ranges
	[ "${NP_RANGES_CHECKED:-}" = 1 ] && return 0
	NP_RANGES_CHECKED=1
	headers=$(np_fetch_headers "$1")
	[ -n "$headers" ] || return 0
	ranges=$(printf '%s\n' "$headers" | np_header_field Accept-Ranges)
	case "$ranges" in
		[Bb]ytes*) return 0 ;;
	esac
	np_warn "The release server does not advertise resume for $2."
	np_warn "A dropped connection will restart that file from byte 0."
}

np_say_resume() { # file name, partial path, url
	local name=$1 part=$2 url=$3 have length headers
	[ -s "$part" ] || return 0
	have=$(stat -c '%s' "$part" 2>/dev/null || echo 0)
	length=""
	if [ -n "$url" ]; then
		headers=$(np_fetch_headers "$url")
		length=$(printf '%s\n' "$headers" | np_header_field Content-Length)
	fi
	case "$length" in
		'' | *[!0-9]*)
			np_say "resuming $name at $(np_bytes_gib "$have") GiB"
			;;
		*)
			np_say "resuming $name at $(np_bytes_gib "$have") GiB of $(np_bytes_gib "$length") GiB"
			;;
	esac
}

# Ctrl-C during a download. The partial file stays. The live file is not replaced.
np_download_paused() { # file name, partial path, url
	local name=$1 part=$2 url=$3 have length headers
	have=$(stat -c '%s' "$part" 2>/dev/null || echo 0)
	length=""
	if [ -n "$url" ]; then
		headers=$(np_fetch_headers "$url")
		length=$(printf '%s\n' "$headers" | np_header_field Content-Length)
	fi
	case "$length" in
		'' | *[!0-9]*)
			np_fail "$NP_INTERRUPTED" \
				"Download paused." \
				"paused at $(np_bytes_gib "$have") GiB; re-run the same command to resume." \
				"The partial file was kept. Live files were not changed."
			;;
		*)
			np_fail "$NP_INTERRUPTED" \
				"Download paused." \
				"paused at $(np_bytes_gib "$have") GiB of $(np_bytes_gib "$length") GiB; re-run the same command to resume." \
				"The partial file was kept. Live files were not changed."
			;;
	esac
}

# Copy one local release file. rsync --partial keeps a stopped copy so the next run continues.
# NP_RSYNC replaces rsync in tests. NP_NO_RSYNC=1 forces a plain copy.
np_copy_partial() { # source, destination
	local tool=""
	if [ "${NP_NO_RSYNC:-}" != 1 ]; then
		if [ -n "${NP_RSYNC:-}" ]; then
			tool=$NP_RSYNC
		elif command -v rsync >/dev/null 2>&1; then
			tool=rsync
		fi
	fi
	if [ -n "$tool" ]; then
		"$tool" -a --partial -- "$1" "$2"
		return
	fi
	cp -a --reflink=auto -- "$1" "$2"
}

# PYP_DIST is the only offline path. A download URL must be https.
np_require_https() { # url
	case "$1" in
		https://*) return 0 ;;
	esac
	np_fail "$NP_REFUSED" \
		"Refusing to download over a connection that is not HTTPS." \
		"Got: ${1:-empty}." \
		"Use an https:// address, or install from a local copy with PYP_DIST."
}

np_fetch_file() { # url, dest, dist-relative, required
	local url=$1 dest=$2 rel=$3 required=$4 part
	mkdir -p "$(dirname "$dest")"
	part=$dest.partial
	if [ -n "${PYP_DIST:-}" ]; then
		if [ ! -f "$PYP_DIST/$rel" ]; then
			if [ "$required" = 1 ]; then
				np_fail "$NP_DOWNLOAD" \
					"Missing $rel in the local distribution." \
					"PYP_DIST=$PYP_DIST" \
					"Place the file there, or unset PYP_DIST to download it."
			fi
			return 1
		fi
		if [ "${PYP_ADOPT_HARDLINK:-}" = "true" ]; then
			np_adopt_file "$PYP_DIST/$rel" "$part"
		else
			np_copy_partial "$PYP_DIST/$rel" "$part"
		fi
	else
		# -c resumes into the partial file, never the live one. Do not add -N:
		# on wget 1.21 a partial file is newer than the server copy, so -N gets
		# 304 Not Modified and leaves the partial file unchanged.
		np_require_https "$url"
		np_check_resume "$url" "$rel"
		np_say_resume "$rel" "$part" "$url"
		local rc=0 fetch progress wpid= have= sleeper= total=
		# A container is large enough to report its own size. wget's bar and dots
		# redraw one line or fill the transcript, so the transfer stays quiet and
		# the size line below is the progress.
		case "$rel" in
			*.sif)
				progress=( -q )
				if [ -z "${NP_WGET:-}" ]; then
					total=$(np_remote_size "$url" 2>/dev/null || true)
				fi
				;;
			*)
				progress=( -q )
				# Notes are optional. A release that does not publish them stays quiet.
				if [ "$rel" != "releases.toml" ] && [ ! -s "$part" ]; then
					np_progress "Downloading $rel"
				fi
				;;
		esac
		if [ -n "${NP_WGET:-}" ] || command -v wget >/dev/null 2>&1; then
		fetch=${NP_WGET:-wget}
		local limit=()
		if [ -n "${PYP_DOWNLOAD_LIMIT:-}" ]; then
			limit=(--limit-rate "$PYP_DOWNLOAD_LIMIT")
		fi
		"$fetch" "${progress[@]}" -c --timeout=60 --tries=10 --waitretry=30 "${limit[@]}" -O "$part" "$url" &
		wpid=$!
		case "$rel" in
			*.sif)
				while kill -0 "$wpid" 2>/dev/null; do
					have=$(stat -c '%s' "$part" 2>/dev/null || echo 0)
					np_download_progress "$rel" "$have" "$total"
					sleep 5 &
					sleeper=$!
					while kill -0 "$wpid" 2>/dev/null && kill -0 "$sleeper" 2>/dev/null; do
						sleep 0.2
					done
					kill "$sleeper" 2>/dev/null || true
					wait "$sleeper" 2>/dev/null || true
				done
				np_progress_finish
				;;
		esac
		wait "$wpid" || rc=$?
		if [ "$rc" = 130 ]; then
			np_download_paused "$rel" "$part" "$url"
		fi
		if [ "$rc" != 0 ]; then
			if [ "$required" = 1 ]; then
				if np_quota_blocked "$(dirname "$dest")"; then
					np_fail "$NP_DOWNLOAD" \
						"Download failed: $rel" \
						"Could not write in $(dirname "$dest"). A disk quota is a likely cause." \
						"Raise the quota, or free files charged to this account, then re-run the same command."
				fi
				np_fail "$NP_DOWNLOAD" \
					"Download failed: $rel" \
					"wget exited non-zero. The partial file was kept." \
					"Re-run the same command to resume."
			fi
			np_fetch_optional_miss "$rel"
			return 1
		fi
		elif command -v curl >/dev/null 2>&1; then
		case "$rel" in
			*.sif) curl -fL --progress-bar --retry 10 --retry-delay 30 --connect-timeout 60 -C - -o "$part" "$url" || rc=$? ;;
			*) curl -fsSL --retry 10 --retry-delay 30 --connect-timeout 60 -C - -o "$part" "$url" || rc=$? ;;
		esac
		if [ "$rc" = 130 ]; then
			np_download_paused "$rel" "$part" "$url"
		fi
		if [ "$rc" != 0 ]; then
			if [ "$required" = 1 ]; then
				if np_quota_blocked "$(dirname "$dest")"; then
					np_fail "$NP_DOWNLOAD" \
						"Download failed: $rel" \
						"Could not write in $(dirname "$dest"). A disk quota is a likely cause." \
						"Raise the quota, or free files charged to this account, then re-run the same command."
				fi
				np_fail "$NP_DOWNLOAD" \
					"Download failed: $rel" \
					"curl exited non-zero. The partial file was kept." \
					"Re-run the same command to resume."
			fi
			np_fetch_optional_miss "$rel"
			return 1
		fi
		else
			np_fail "$NP_PREFLIGHT" \
				"Neither wget nor curl is installed." \
				"The upgrade downloads release files with one of them." \
				"Install wget, then re-run the same command."
		fi
	fi
	mv -f "$part" "$dest"
	# A mktemp/umask-0600 SHA256SUMS is unreadable after root_squash (nobody:600).
	case "$rel" in
		SHA256SUMS) chmod a+r "$dest" 2>/dev/null || true ;;
	esac
}

# An optional file the release does not publish is not a failed upgrade.
# releases.toml is the notes list. The test release does not ship one.
np_fetch_optional_miss() { # relative name
	case "$1" in
		releases.toml) return 0 ;;
	esac
	np_warn "could not download $1; continuing"
}

# Hash a file. A large file prints a line every few seconds so it does not look
# stuck. The hash itself is the only stdout. Small files are hashed directly.
# Record checksum progress for the compute container. fetch-status reads this
# while the download is in the background and the terminal is not watching.
# Publishing goes through the same helper as the download, so a directory this
# account cannot write does not print mktemp, chmod, or mv errors.
np_checksum_status() { # name, bytes read, total
	case "$1" in
		pyp.sif | pyp-*.sif) ;;
		*) return 0 ;;
	esac
	np_write_fetch_status verifying "${2:-0}" "${3:-0}" "" >/dev/null 2>&1 || true
}

np_sha256_file() { # file -> hash
	local file=$1 out pid start now interval cmd bytes state status readb=0 name
	# -L follows pyp.sif -> pyp-<version>.sif. A plain stat reports the link
	# text, a few bytes, and the 44 GiB checksum then runs with no progress.
	bytes=$(stat -L -c '%s' "$file" 2>/dev/null || echo 0)
	if [ -z "${NP_SHA256_CMD:-}" ] && [ "${bytes:-0}" -lt 67108864 ]; then
		if command -v sha256sum >/dev/null 2>&1; then
			sha256sum "$file" | awk '{ print $1; exit }'
		else
			shasum -a 256 "$file" | awk '{ print $1; exit }'
		fi
		return 0
	fi
	interval=${NP_HEARTBEAT_SEC:-1}
	if [ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] && [ -w "$NP_HERE" ]; then
		out=$(mktemp "$NP_HERE/.np-hash.XXXXXX")
	else
		out=$(mktemp)
	fi
	if [ -n "${NP_SHA256_CMD:-}" ]; then
		cmd=$NP_SHA256_CMD
	elif command -v sha256sum >/dev/null 2>&1; then
		cmd=sha256sum
	else
		cmd="shasum -a 256"
	fi
	# shellcheck disable=SC2086
	$cmd "$file" > "$out" &
	pid=$!
	start=$(date +%s)
	name=$(basename "$file")
	np_hash_line() {
		local now elapsed
		now=$(date +%s)
		elapsed=$((now - start))
		if [ "${bytes:-0}" -gt 0 ]; then
			np_progress_redraw "$(printf 'hashing %s  %s  %s' "$name" "$(np_fraction_bar "$readb" "$bytes")" "$(np_hash_amount "$readb" "$bytes")")"
		else
			np_progress_redraw "$(printf 'hashing %s, %ss' "$name" "$elapsed")"
		fi
		np_checksum_status "$name" "$readb" "$bytes"
	}
	np_hash_progress() {
		local got
		# Keep the last good position. A missed sample must not snap the bar
		# back to an empty one.
		got=$(np_hash_cursor "$pid" "$file")
		case "$got" in
			'' | *[!0-9]*) ;;
			*) readb=$got ;;
		esac
		if [ "${bytes:-0}" -gt 0 ] && [ "$readb" -gt "$bytes" ]; then
			readb=$bytes
		fi
		np_hash_line
	}
	np_hash_progress
	while true; do
		sleep "$interval"
		state=$(ps -o stat= -p "$pid" 2>/dev/null || true)
		case "$state" in
			"" | Z*) break ;;
		esac
		np_hash_progress
	done
	status=0
	wait "$pid" || status=$?
	if [ "$status" = 0 ] && [ "${bytes:-0}" -gt 0 ]; then
		readb=$bytes
		np_hash_line
	fi
	np_progress_finish
	if [ "$status" != 0 ]; then
		rm -f "$out"
		np_fail "$NP_VERIFY" \
			"Could not hash $file." \
			"The checksum program exited with an error." \
			"Check that the file can be read, then re-run the same command."
	fi
	awk '{ print $1; exit }' "$out"
	rm -f "$out"
}

# Remove a staged file that failed its checksum. A symlink is removed together
# with its target when that target is in the same directory (pyp.sif -> pyp-<version>.sif).
np_remove_staged() { # path
	local path=$1 dir link target
	dir=$(dirname "$path")
	if [ -L "$path" ]; then
		link=$(readlink "$path")
		case "$link" in
			/*) target=$link ;;
			*) target=$dir/$link ;;
		esac
		case "$target" in
			"$dir"/*) rm -f -- "$target" ;;
		esac
	fi
	rm -f -- "$path"
}

np_verify_tree() { # staging-dir, sums-file
	local dir=$1 sums=$2 line name expected actual bytes path record state
	[ -f "$sums" ] || return 0
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | \#*) continue ;;
		esac
		expected=${line%%[[:space:]]*}
		name=${line#"$expected"}
		name=${name#"${name%%[![:space:]]*}"}
		name=${name%%[[:space:]]*}
		[ -n "$expected" ] || continue
		[ -n "$name" ] || continue
		# A name with control characters is not a release file. Do not open or print it.
		if [ "$(np_clean_note "$name")" != "$name" ]; then
			continue
		fi
		# Sums name files as published (pyp.sif). The staged container uses the versioned name.
		path=$dir/$name
		if [ ! -f "$path" ]; then
			continue
		fi
		# pyp.sif -> pyp-<version>.sif: the sidecar lives beside the real file.
		record=$path
		if [ -L "$path" ]; then
			record=$(readlink -f "$path" 2>/dev/null || true)
			[ -n "$record" ] && [ -f "$record" ] || record=$path
		fi
		# fetch-containers already hashed the compute container and wrote a
		# sidecar. Trust a fresh match so upgrade does not read 44 GiB again.
		case "$name" in
			pyp.sif | pyp-*.sif)
				state=$(np_container_record_state "$record" "$expected" || true)
				case "$state" in
					match)
						np_progress "checksum ok: $name"
						continue
						;;
					mismatch)
						np_remove_staged "$path"
						np_fail "$NP_VERIFY" \
							"Checksum mismatch for $name." \
							"Expected $expected (recorded earlier)." \
							"The staged copy was removed. Re-run the same command to download it again."
						;;
				esac
				;;
		esac
		# Say which file this is before the hash. pyp.sif takes several minutes,
		# and the samples below redraw a single line.
		bytes=$(stat -L -c '%s' "$path" 2>/dev/null || echo 0)
		if [ "${bytes:-0}" -ge 67108864 ]; then
			np_progress "Checking $name ($(np_bytes_gib "$bytes") GiB)"
		fi
		actual=$(np_sha256_file "$path")
		if [ "$actual" != "$expected" ]; then
			# wget -c treats a full-size file as finished, so a bad copy must be removed.
			np_remove_staged "$path"
			np_fail "$NP_VERIFY" \
				"Checksum mismatch for $name." \
				"Expected $expected, got $actual." \
				"The staged copy was removed. Re-run the same command to download it again."
		fi
		case "$name" in
			pyp.sif | pyp-*.sif) np_container_record "$record" match "$actual" ;;
		esac
		np_progress "checksum ok: $name"
	done < "$sums"
}

np_gpg() {
	if [ -n "${NP_GPG:-}" ]; then
		"$NP_GPG" "$@"
		return $?
	fi
	gpg "$@"
}

# Fingerprints of the release key, comma-separated. Spaces inside one
# fingerprint are ignored. The first entry is the current key. To rotate: add
# the new fingerprint here, sign one release with the new key, ship this
# installer, then drop the old fingerprint once every supported release uses
# the new key. PYP_RELEASE_FINGERPRINT overrides this list.
# Current key: nextPYP Release Signing, rsa4096, created 2026-11-04, expires 2028-11-03.
# Public key: https://nextpyp.app/files/pyp/nextpyp-archive-keyring.gpg
NP_RELEASE_FINGERPRINT="B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32"
NP_RELEASE_KEYRING_NAME=nextpyp-archive-keyring.gpg

# The keyring used to check a signature: PYP_RELEASE_KEYRING, else the copy
# staged beside the checksum file. Empty when neither exists, in which case
# gpg falls back to the caller's own keyring.
np_release_keyring() { # sums file
	local dir
	if [ -n "${PYP_RELEASE_KEYRING:-}" ]; then
		[ -f "$PYP_RELEASE_KEYRING" ] && printf '%s\n' "$PYP_RELEASE_KEYRING"
		return 0
	fi
	dir=$(dirname "$1")
	# Beside the sums (staged), or one level up (a copy of the server tree).
	if [ -f "$dir/$NP_RELEASE_KEYRING_NAME" ]; then
		printf '%s\n' "$dir/$NP_RELEASE_KEYRING_NAME"
	elif [ -f "$dir/../$NP_RELEASE_KEYRING_NAME" ]; then
		printf '%s\n' "$dir/../$NP_RELEASE_KEYRING_NAME"
	fi
	return 0
}

np_fingerprint_norm() {
	printf '%s' "$1" | tr -d '[:space:]' | tr '[:lower:]' '[:upper:]'
}

# 0 allowed, 1 not allowed, 2 no fingerprint is embedded.
np_fingerprint_allowed() {
	local got list item norm
	got=$(np_fingerprint_norm "$1")
	[ -n "$got" ] || return 1
	list=${PYP_RELEASE_FINGERPRINT-${NP_RELEASE_FINGERPRINT:-}}
	[ -n "$list" ] || return 2
	local IFS=','
	for item in $list; do
		norm=$(np_fingerprint_norm "$item")
		[ "$got" = "$norm" ] && return 0
	done
	return 1
}

# Check SHA256SUMS.asc when it is present. PYP_REQUIRE_SIGNATURE=true demands it.
# A signature from a key other than the embedded release key is refused.
np_verify_signature() { # sums file
	local sums=$1 asc=$1.asc gpg_bin=${NP_GPG:-gpg} status fp sigfp allowed gpghome keyring rc why fix
	if [ ! -f "$asc" ]; then
		if [ "${PYP_REQUIRE_SIGNATURE:-}" = "true" ]; then
			np_fail "$NP_VERIFY" \
				"No detached signature for the checksum file." \
				"Expected $asc." \
				"Publish SHA256SUMS.asc, or unset PYP_REQUIRE_SIGNATURE."
		fi
		np_say "not verified (no signature published)"
		return 0
	fi
	if [ ! -x "$gpg_bin" ] && ! command -v "$gpg_bin" >/dev/null 2>&1; then
		if [ "${PYP_REQUIRE_SIGNATURE:-}" = "true" ]; then
			np_fail "$NP_VERIFY" \
				"gpg is not installed, so the checksum signature cannot be checked." \
				"SHA256SUMS.asc is present." \
				"Install gpg, or unset PYP_REQUIRE_SIGNATURE."
		fi
		np_say "not verified (gpg missing)"
		return 0
	fi
	# The status file and the private gpg home stay in the install directory.
	# A private home keeps the check independent of ~/.gnupg (which may be
	# locked or unwritable), and a staged keyring means the administrator
	# never has to import the release key: the embedded fingerprint is what
	# makes that keyring trustworthy.
	if [ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] && [ -w "$NP_HERE" ]; then
		status=$(mktemp "$NP_HERE/.gpg-status.XXXXXX")
		gpghome=$(mktemp -d "$NP_HERE/.gpg.XXXXXX")
	else
		status=$(mktemp)
		gpghome=$(mktemp -d)
	fi
	chmod 600 "$status"
	chmod 700 "$gpghome"
	keyring=$(np_release_keyring "$sums")
	set -- --homedir "$gpghome" --batch --no-tty
	if [ -n "$keyring" ]; then
		keyring=$(cd "$(dirname "$keyring")" && pwd)/$(basename "$keyring")
		set -- "$@" --no-default-keyring --keyring "$keyring"
	fi
	rc=0
	np_gpg "$@" --status-fd 1 --verify "$asc" "$sums" >"$status" 2>/dev/null || rc=$?
	rm -rf "$gpghome"
	if [ "$rc" != 0 ]; then
		if grep -q '^\[GNUPG:\] NO_PUBKEY ' "$status"; then
			why="The signing key is not available to gpg${keyring:+ in $keyring}."
			fix="Download $NP_RELEASE_KEYRING_NAME from the release server and point PYP_RELEASE_KEYRING at it, or do not set PYP_REQUIRE_SIGNATURE."
		else
			why="gpg rejected $asc."
			fix="Download the release again, or do not set PYP_REQUIRE_SIGNATURE."
		fi
		rm -f "$status"
		if [ "${PYP_REQUIRE_SIGNATURE:-}" = "true" ]; then
			np_fail "$NP_VERIFY" "The checksum signature is not valid." "$why" "$fix"
		fi
		np_warn "The checksum signature was not accepted ($why). Continuing because PYP_REQUIRE_SIGNATURE is not set."
		return 0
	fi
	# VALIDSIG names the signing key first and the primary key last. Releases
	# are signed by a subkey, so the primary fingerprint is the one embedded.
	fp=$(awk '/^\[GNUPG:\] VALIDSIG / { print $NF; exit }' "$status")
	sigfp=$(awk '/^\[GNUPG:\] VALIDSIG / { print $3; exit }' "$status")
	rm -f "$status"
	allowed=0
	np_fingerprint_allowed "$fp" || allowed=$?
	if [ "$allowed" = 1 ] && [ -n "$sigfp" ] && [ "$sigfp" != "$fp" ]; then
		allowed=0
		np_fingerprint_allowed "$sigfp" || allowed=$?
	fi
	if [ "$allowed" = 0 ]; then
		np_say "manifest signature verified"
		return 0
	fi
	if [ "$allowed" = 2 ]; then
		np_say "manifest signature verified"
		if [ -n "$fp" ]; then
			np_say "Signer fingerprint: $fp"
			np_say "No release fingerprint is embedded yet. Compare it with the fingerprint published with the release key."
		fi
		return 0
	fi
	np_fail "$NP_VERIFY" \
		"The checksum was signed by an unexpected key." \
		"Signer fingerprint: ${fp:-unknown}." \
		"The embedded release key is ${PYP_RELEASE_FINGERPRINT-${NP_RELEASE_FINGERPRINT:-}}. Use a current installer after a key rotation."
}

# Where the installed copy of a release file lives, if it does.
np_live_file() { # relative name
	case "$1" in
		pyp.sif)
			if [ -n "${NP_CONTAINERS:-}" ] && [ -e "$NP_CONTAINERS/pyp.sif" ]; then
				printf '%s' "$NP_CONTAINERS/pyp.sif"
			fi
			;;
		*)
			if [ -f "$NP_HERE/$1" ]; then
				printf '%s' "$NP_HERE/$1"
			fi
			;;
	esac
}

# Published byte size of a release file, or empty when unknown.
# Prefers a local PYP_DIST copy, then a cheap remote size probe (not a download).
np_release_bytes() { # relative name, version
	local rel=$1 ver=$2
	if [ -n "${PYP_DIST:-}" ] && [ -f "$PYP_DIST/$rel" ]; then
		stat -c '%s' -- "$PYP_DIST/$rel"
		return 0
	fi
	[ -n "$ver" ] || return 1
	np_remote_size "${PYP_MIRROR:-${PYP_WWW:-https://nextpyp.app/files/pyp/$ver}}/$rel" 2>/dev/null || return 1
}

# Remember whether this container file matched a checksum. The next check hashes
# again only when the file's size or mtime changed, or the expected checksum did.
np_container_record() { # path, match|mismatch, hash
	local path=$1 state=$2 hash=$3 stamp size mtime tmp
	stamp=$path.sha256
	size=$(stat -L -c '%s' "$path" 2>/dev/null || echo 0)
	mtime=$(stat -L -c '%Y' "$path" 2>/dev/null || echo 0)
	tmp=$(mktemp "${stamp}.XXXXXX" 2>/dev/null) || return 0
	printf '%s %s %s %s\n' "$state" "$hash" "$size" "$mtime" > "$tmp" || {
		rm -f "$tmp"
		return 0
	}
	mv -f "$tmp" "$stamp" 2>/dev/null || rm -f "$tmp"
}

# Prints match or mismatch when the record is still about this file and checksum.
np_container_record_state() { # path, expected hash
	local path=$1 expected=$2 stamp state got size mtime cur_size cur_mtime
	stamp=$path.sha256
	[ -f "$stamp" ] || return 1
	read -r state got size mtime < "$stamp" || return 1
	[ "$got" = "$expected" ] || return 1
	case "$state" in
		match | mismatch) ;;
		*) return 1 ;;
	esac
	cur_size=$(stat -L -c '%s' "$path" 2>/dev/null || echo 0)
	cur_mtime=$(stat -L -c '%Y' "$path" 2>/dev/null || echo 0)
	[ "$size" = "$cur_size" ] && [ "$mtime" = "$cur_mtime" ] || return 1
	printf '%s\n' "$state"
}

# The file whose bytes an installed container check applies to.
np_installed_container_path() { # version
	if [ -n "${NP_CONTAINERS:-}" ] && [ -s "$NP_CONTAINERS/pyp-$1.sif" ]; then
		printf '%s\n' "$NP_CONTAINERS/pyp-$1.sif"
	elif [ -n "${NP_CONTAINERS:-}" ] && [ -s "$NP_CONTAINERS/pyp.sif" ]; then
		printf '%s\n' "$NP_CONTAINERS/pyp.sif"
	fi
}

# 0 when the installed container matches the pyp.sif line. 1 when it does not,
# or when no container is installed. 2 when the manifest has no pyp.sif line.
np_installed_container_matches() { # version, sums file
	local ver=$1 sums=$2 path expected actual bytes state want
	path=$(np_installed_container_path "$ver")
	[ -n "$path" ] || return 1
	expected=$(np_manifest_hash "$sums" pyp.sif)
	[ -n "$expected" ] || return 2
	state=$(np_container_record_state "$path" "$expected" || true)
	case "$state" in
		match)
			np_progress "checksum ok: pyp.sif"
			return 0
			;;
		mismatch)
			return 1
			;;
	esac
	bytes=$(stat -L -c '%s' "$path" 2>/dev/null || echo 0)
	# A wrong-size file cannot match. Skip hashing tens of GiB when the release
	# length is already known and disagrees (12 GiB vs 44 GiB, for example).
	want=$(np_release_bytes pyp.sif "$ver" || true)
	case "$want" in
		'' | *[!0-9]* | 0) ;;
		*)
			if [ "$bytes" != "$want" ]; then
				np_progress_line "Installed pyp.sif is $(np_bytes_gib "$bytes") GiB; the release is $(np_bytes_gib "$want") GiB. Skipping the checksum."
				np_container_record "$path" mismatch "$expected"
				return 1
			fi
			;;
	esac
	if [ "${bytes:-0}" -ge 67108864 ]; then
		np_progress_line "Checking the installed pyp.sif ($(np_bytes_gib "$bytes") GiB). This is not a new download."
	fi
	actual=$(np_sha256_file "$path")
	if [ "$actual" != "$expected" ]; then
		np_container_record "$path" mismatch "$expected"
		return 1
	fi
	np_container_record "$path" match "$actual"
	np_progress "checksum ok: pyp.sif"
	return 0
}

# Copy an installed file into staging when its checksum already matches the manifest.
# Optional version is the release being staged; used for a cheap size probe.
np_reuse_live() { # relative name, destination, sums file, [version]
	local rel=$1 dest=$2 sums=$3 ver=${4:-} live expected actual bytes live_real inst_real record want
	live=$(np_live_file "$rel")
	[ -n "$live" ] && [ -f "$live" ] || return 1
	expected=$(awk -v n="$rel" '$2 == n { print $1; exit }' "$sums")
	[ -n "$expected" ] || return 1
	bytes=$(stat -L -c '%s' "$live" 2>/dev/null || echo 0)
	if [ "${bytes:-0}" -ge 67108864 ]; then
		[ -n "$ver" ] || ver=${NP_VERSION:-}
		[ -n "$ver" ] || ver=$(np_installed_get version)
		want=$(np_release_bytes "$rel" "$ver" || true)
		case "$want" in
			'' | *[!0-9]* | 0) ;;
			*)
				if [ "$bytes" != "$want" ]; then
					np_progress_line "Installed $rel is $(np_bytes_gib "$bytes") GiB; the release is $(np_bytes_gib "$want") GiB. Skipping the checksum."
					return 1
				fi
				;;
		esac
		np_progress_line "Checking the installed $rel ($(np_bytes_gib "$bytes") GiB). This is not a new download."
	fi
	actual=$(np_sha256_file "$live")
	[ "$actual" = "$expected" ] || return 1
	if [ "$rel" = "pyp.sif" ]; then
		record=$live
		if [ -L "$live" ]; then
			record=$(readlink -f "$live" 2>/dev/null || true)
			[ -n "$record" ] && [ -f "$record" ] || record=$live
		fi
		np_container_record "$record" match "$actual"
	fi
	# The installed container is already the versioned file. Copying it into
	# staging would duplicate tens of gigabytes, and a broken symlink there
	# makes that copy fail after the checksum has already matched.
	if [ -n "${NP_CONTAINERS:-}" ] && [ -f "$NP_CONTAINERS/$(basename "$dest")" ]; then
		live_real=$(readlink -f "$live" 2>/dev/null || true)
		inst_real=$(readlink -f "$NP_CONTAINERS/$(basename "$dest")" 2>/dev/null || true)
		if [ -n "$live_real" ] && [ "$live_real" = "$inst_real" ]; then
			np_progress "already matches: $rel"
			return 0
		fi
	fi
	mkdir -p "$(dirname "$dest")"
	if [ -L "$dest" ] && [ ! -f "$dest" ]; then
		rm -f "$dest"
	fi
	np_adopt_file "$live" "$dest" || return 1
	np_progress "already matches: $rel"
	return 0
}

# Containers and binaries are x86_64 only. NP_ARCH replaces uname -m in tests.
np_require_arch() {
	local arch=${NP_ARCH:-$(uname -m)}
	[ "$arch" = "x86_64" ] && return 0
	np_fail "$NP_PREFLIGHT" \
		"This machine is $arch." \
		"nextPYP's containers are built for x86_64 only." \
		"Install on an x86_64 machine."
}

# 0 when staging holds a compute container that should replace the installed one.
# A reused copy keeps the old timestamp. A download is newer or a different size.
np_staged_container_is_new() { # version
	local ver=$1 staged live ss ls sm lm
	[ -n "${NP_CONTAINERS:-}" ] || np_load_paths
	staged=$(np_container_staging "$ver")/pyp-$ver.sif
	live=${NP_CONTAINERS:-}/pyp-$ver.sif
	[ -f "$staged" ] || return 1
	[ -f "$live" ] || return 0
	[ "$(stat -c '%d:%i' "$staged" 2>/dev/null || true)" = "$(stat -c '%d:%i' "$live" 2>/dev/null || true)" ] && return 1
	ss=$(stat -c '%s' "$staged" 2>/dev/null || echo 0)
	ls=$(stat -c '%s' "$live" 2>/dev/null || echo 0)
	[ "$ss" != "$ls" ] && return 0
	sm=$(stat -c '%Y' "$staged" 2>/dev/null || echo 0)
	lm=$(stat -c '%Y' "$live" 2>/dev/null || echo 0)
	[ "$sm" -gt "$lm" ]
}

# Start nextPYP-fetch. 0 when the unit really started (or ConditionResult is
# unknown). 1 when start failed, or ConditionPathExists skipped it because an
# older pyp.sif is still present — common during a checksum restage.
np_try_start_fetch_unit() {
	local ok=1 state=
	if [ -n "${NP_SYSTEMCTL:-}" ]; then
		"$NP_SYSTEMCTL" start --no-block nextPYP-fetch >/dev/null 2>&1 && ok=0
	elif [ "$(id -u)" = 0 ]; then
		systemctl start --no-block nextPYP-fetch >/dev/null 2>&1 && ok=0
	elif sudo -n systemctl start --no-block nextPYP-fetch >/dev/null 2>&1; then
		ok=0
	else
		return 1
	fi
	[ "$ok" = 0 ] || return 1
	if [ -n "${NP_SYSTEMCTL:-}" ]; then
		state=$("$NP_SYSTEMCTL" show -p ConditionResult --value nextPYP-fetch 2>/dev/null || true)
	elif [ "$(id -u)" = 0 ]; then
		state=$(systemctl show -p ConditionResult --value nextPYP-fetch 2>/dev/null || true)
	else
		state=$(sudo -n systemctl show -p ConditionResult --value nextPYP-fetch 2>/dev/null || true)
	fi
	# Empty state: hosts/fakes that cannot show — treat start as success.
	[ "$state" = "no" ] && return 1
	return 0
}

# Path used to call nextpyp during upgrade/service manage. Tests set NP_SCRIPT.
np_script_path() {
	local script=${NP_SCRIPT:-}
	if [ -z "$script" ] && [ -n "${NP_EXEC_COPY_PATH:-}" ]; then
		script=$NP_EXEC_COPY_PATH
	fi
	if [ -z "$script" ] && [ -n "${NP_HERE:-}" ] && [ -f "$NP_HERE/nextpyp" ]; then
		script=$NP_HERE/nextpyp
	fi
	if [ -z "$script" ]; then
		script=$(command -v nextpyp 2>/dev/null || true)
	fi
	printf '%s\n' "$script"
}

# Run nextpyp. The upgrade private copy is mode 0600, so invoke it with bash
# when the path is not executable (same rule as the root→owner reexec).
np_run_script() {
	local script
	script=$(np_script_path)
	[ -n "$script" ] || return 127
	if [ -x "$script" ]; then
		"$script" "$@"
	else
		bash "$script" "$@"
	fi
}

# Spawn fetch-containers under nohup. Adopted copies can lose +x on root_squash.
np_spawn_fetch_containers() {
	local cmd
	cmd=$(np_script_path)
	if [ -z "$cmd" ]; then
		np_warn "Could not start the background download. Run: nextpyp fetch-containers"
		return 1
	fi
	mkdir -p "${NP_HERE:-}/logs"
	if [ -x "$cmd" ]; then
		nohup "$cmd" fetch-containers >>"${NP_HERE:-}/logs/container-fetch.log" 2>&1 &
	else
		nohup bash "$cmd" fetch-containers >>"${NP_HERE:-}/logs/container-fetch.log" 2>&1 &
	fi
	disown 2>/dev/null || true
	np_say "Background download log: ${NP_HERE:-}/logs/container-fetch.log"
	return 0
}

# The recorded version has no compute container. Start the download and return
# without waiting. A partial file from an earlier attempt is resumed.
np_background_missing_container() { # version [mismatch]
	local ver=$1 dir
	dir=$(np_container_staging "$ver")
	mkdir -p "$dir" "${NP_HERE:-}/logs"
	if [ -f "$dir/pyp-$ver.sif.partial" ] && [ ! -e "$dir/pyp.sif.partial" ]; then
		mv -f "$dir/pyp-$ver.sif.partial" "$dir/pyp.sif.partial"
	fi
	NP_CONTAINER_BACKGROUND=1
	if np_fetch_is_running; then
		if [ "${2:-}" = "mismatch" ]; then
			np_say "The installed compute container does not match the release checksum."
		else
			np_say "The compute container is missing."
		fi
		np_fetch_say_running "$(np_fetch_holder_pid 2>/dev/null || true)"
		return 0
	fi
	if [ "${2:-}" = "mismatch" ]; then
		np_say "The installed compute container does not match the release checksum."
		np_say "It will download again in the background. Watch it with: nextpyp fetch-status"
	else
		np_say "The compute container is missing. It will download in the background."
		np_say "This upgrade will not wait. Watch it with: nextpyp fetch-status"
	fi
	if [ -n "${NP_FETCH_SPAWN:-}" ]; then
		"$NP_FETCH_SPAWN" >/dev/null 2>&1 &
		return 0
	fi
	if np_try_start_fetch_unit; then
		return 0
	fi
	# start --no-block succeeds when ConditionPathExists skips the unit because
	# the old container is still in place. Fall through so a restage still runs.
	np_spawn_fetch_containers || true
}

np_manifest_hash() { # sums file, relative name
	[ -f "$1" ] && [ -r "$1" ] || return 0
	awk -v n="$2" '$2 == n { print $1; exit }' "$1" 2>/dev/null || true
}

# The version directory "test" is published again under the same name. A staged
# SHA256SUMS from the previous publish still matches the old files, so keep the
# previous copy only long enough to see which checksum lines changed.
np_refresh_staged_manifest() { # base url, staging dir
	local base=$1 stage=$2 rel tmp dest
	rm -f "$stage/SHA256SUMS.previous"
	for rel in SHA256SUMS SHA256SUMS.asc; do
		tmp=$(mktemp -d "$stage/.sums.XXXXXX")
		if np_fetch_file "$base/$rel" "$tmp/$rel" "$rel" 0 && [ -f "$tmp/$rel" ]; then
			dest=$stage/$rel
			if [ -f "$dest" ] && cmp -s "$tmp/$rel" "$dest"; then
				rm -rf "$tmp"
				continue
			fi
			if [ "$rel" = "SHA256SUMS" ] && [ -f "$dest" ]; then
				cp -f "$dest" "$stage/SHA256SUMS.previous"
				np_say "Updated SHA256SUMS from the release."
			fi
			mv -f "$tmp/$rel" "$dest"
			# mktemp downloads are mode 0600; keep the staged manifest readable.
			if [ "$rel" = "SHA256SUMS" ]; then
				chmod a+r "$dest" 2>/dev/null || true
			fi
		fi
		rm -rf "$tmp"
	done
}

# 0 when this release file's checksum line changed since the staged manifest.
np_release_file_changed() { # staging dir, relative name
	local stage=$1 rel=$2 old new prev
	prev=$stage/SHA256SUMS.previous
	[ -f "$prev" ] || return 1
	old=$(np_manifest_hash "$prev" "$rel")
	new=$(np_manifest_hash "$stage/SHA256SUMS" "$rel")
	[ -n "$new" ] || return 1
	[ "$old" != "$new" ]
}

# Remove a staged file whose published checksum changed. 0 means download it again.
np_drop_stale_staged() { # destination, relative name, staging dir
	np_release_file_changed "$3" "$2" || return 1
	if [ -f "$1" ] || [ -L "$1" ] || [ -f "$1.partial" ]; then
		np_say "Replacing staged $2. The release checksum changed."
		np_remove_staged "$1"
		rm -f -- "$1.partial"
	fi
	return 0
}

# 0 when a staged program file is missing from the install or differs from it.
np_staged_files_differ() { # version
	local ver=$1 stage name src dest
	stage=$(np_staging_dir "$ver")
	[ -d "$stage" ] || return 1
	for name in $NP_SMALL_FILES; do
		src=$stage/$name
		dest=$NP_HERE/$name
		[ -f "$src" ] || continue
		if [ ! -f "$dest" ] || ! cmp -s "$src" "$dest"; then
			return 0
		fi
	done
	return 1
}

np_prefetch() { # version
	local ver=$1 stage cstage base rel dest required files stale
	np_require_arch
	np_lock
	stage=$(np_staging_dir "$ver")
	cstage=$(np_container_staging "$ver")
	mkdir -p "$stage" "$cstage" "$stage/workflows"
	base=${PYP_WWW:-https://nextpyp.app/files/pyp/$ver}
	np_phase_begin "download $ver"
	# The checksum file is the manifest. Fetch it before the files it names.
	# An existing copy is replaced when the release published a new one.
	np_refresh_staged_manifest "$base" "$stage"
	# The public key is published beside the version directories, not inside one.
	# The embedded fingerprint decides whether a fetched keyring is trusted.
	if [ -f "$stage/SHA256SUMS.asc" ] && [ ! -f "$stage/$NP_RELEASE_KEYRING_NAME" ] && [ -z "${PYP_RELEASE_KEYRING:-}" ]; then
		np_fetch_file "${base%/*}/$NP_RELEASE_KEYRING_NAME" "$stage/$NP_RELEASE_KEYRING_NAME" "$NP_RELEASE_KEYRING_NAME" 0 2>/dev/null || true
	fi
	if [ -f "$stage/SHA256SUMS" ]; then
		np_verify_signature "$stage/SHA256SUMS"
		files=$(np_manifest_files "$stage/SHA256SUMS")
	else
		files="$NP_SMALL_FILES lib/nextpyp-ops.sh lib/nextpyp-phase2.sh nextpyp-config workflows/spr_tutorial.toml workflows/tomo_tutorial.toml workflows/class_tutorial.toml templates/default.peb"
	fi
	for rel in $files; do
		case "$rel" in
			"" | \#* | SHA256SUMS | SHA256SUMS.asc) continue ;;
		esac
		if [ "$(np_clean_note "$rel")" != "$rel" ]; then
			np_warn "Skipping a manifest name that contains control characters."
			continue
		fi
		case "$rel" in
			pyp.sif) dest=$cstage/pyp-$ver.sif ;;
			*) dest=$stage/$rel ;;
		esac
		# The version is already recorded. A container that is already here is
		# kept. A missing one is fetched in the background so this command
		# does not sit on the 44 GiB download. A changed checksum is not the
		# installed container: stage the new file instead of keeping the old one.
		stale=1
		np_drop_stale_staged "$dest" "$rel" "$stage" || stale=0
		if [ "$rel" = "pyp.sif" ] && [ "$stale" = 1 ]; then
			rm -f "$cstage/pyp.sif" "$cstage/pyp.sif.partial" "$cstage/pyp-$ver.sif.partial"
		fi
		if [ "$rel" = "pyp.sif" ] && [ "$(np_installed_get version)" = "$ver" ] && [ -z "${PYP_DIST:-}" ]; then
			if [ -f "$dest" ]; then
				np_progress "already staged: $rel"
			elif [ "$stale" = 0 ] && { [ -s "$NP_CONTAINERS/pyp-$ver.sif" ] || [ -s "$NP_CONTAINERS/pyp.sif" ]; }; then
				local kept=0
				if [ -f "$stage/SHA256SUMS" ]; then
					np_installed_container_matches "$ver" "$stage/SHA256SUMS" || kept=$?
				fi
				if [ "$kept" = 0 ] || [ "$kept" = 2 ]; then
					np_say "Using the compute container already installed. This upgrade does not download it."
					if [ "$kept" = 2 ]; then
						np_warn "SHA256SUMS has no pyp.sif line, so the installed container was not hashed."
					fi
				else
					# Keep the live file for running jobs; fetch-containers stages
					# the replacement beside it when this marker is present.
					if [ -s "$NP_CONTAINERS/pyp-$ver.sif" ]; then
						: > "$cstage/pyp.sif.restage"
					fi
					np_background_missing_container "$ver" mismatch
				fi
			else
				if [ "$stale" = 1 ] && [ -s "$NP_CONTAINERS/pyp-$ver.sif" ]; then
					: > "$cstage/pyp.sif.restage"
				fi
				np_background_missing_container "$ver"
			fi
			continue
		fi
		if [ "$stale" = 0 ] && [ -f "$dest" ]; then
			np_progress "already staged: $rel"
			continue
		fi
		if [ -f "$stage/SHA256SUMS" ] && np_reuse_live "$rel" "$dest" "$stage/SHA256SUMS" "$ver"; then
			continue
		fi
		required=0
		case "$rel" in
			nextPYP.sif | host-processor | user-processor | nextpyp | pyp.sif) required=1 ;;
		esac
		np_fetch_file "$base/$rel" "$dest" "$rel" "$required" || true
	done
	# SLURM installs need this template. A manifest that omits it is still asked for it.
	if [ ! -f "$stage/templates/default.peb" ]; then
		np_fetch_file "$base/templates/default.peb" "$stage/templates/default.peb" "templates/default.peb" 0 || true
	fi
	rm -f "$stage/SHA256SUMS.previous"
	if [ -f "$stage/SHA256SUMS" ]; then
		np_say "verifying checksums"
		# Verify the container under its published name via a temporary link in the sums' view.
		ln -sfn "pyp-$ver.sif" "$cstage/pyp.sif"
		np_verify_tree "$stage" "$stage/SHA256SUMS"
		np_verify_tree "$cstage" "$stage/SHA256SUMS"
		rm -f "$cstage/pyp.sif"
	elif [ "${PYP_REQUIRE_SIGNATURE:-}" = "true" ]; then
		np_fail "$NP_VERIFY" \
			"No SHA256SUMS in the staged release." \
			"PYP_REQUIRE_SIGNATURE=true refuses an unverified upgrade." \
			"Stage SHA256SUMS next to the release files, or unset PYP_REQUIRE_SIGNATURE."
	else
		np_warn "no SHA256SUMS staged; files were not checksum-verified"
	fi
	# Cumulative notes live beside the version directories, not inside one of them.
	if [ ! -f "$stage/releases.toml" ]; then
		if [ -n "${PYP_DIST:-}" ] && [ -f "$PYP_DIST/releases.toml" ]; then
			cp -f "$PYP_DIST/releases.toml" "$stage/releases.toml"
		else
			np_fetch_file "${PYP_NOTES_URL:-https://nextpyp.app/files/pyp/releases.toml}" \
				"$stage/releases.toml" "releases.toml" 0 || true
		fi
	fi
	np_phase_end
}

np_reflink_supported() { # directory -> 0 if yes
	local probe=$1/.np-reflink-probe rc=0
	rm -f "$probe" "$probe.copy"
	echo probe > "$probe" || {
		rm -f "$probe"
		return 1
	}
	np_fs_run "$1" cp --reflink=always "$probe" "$probe.copy" || rc=$?
	rm -f "$probe" "$probe.copy"
	[ "$rc" = 0 ]
}

# 0 when this account can read the directory and everything inside it.
np_tree_readable() { # directory
	local hidden
	[ -d "$1" ] && [ -r "$1" ] && [ -x "$1" ] || return 1
	hidden=$(find "$1" \( ! -readable -o \( -type d ! -executable \) \) -print -quit 2>/dev/null || true)
	[ -z "$hidden" ]
}

# Copy a tree this account cannot read by becoming the directory owner.
# A readable tree is copied directly, which is what the tests do.
np_copy_as_owner() { # source directory, destination
	local src=$1 dest=$2 owner
	if np_tree_readable "$src"; then
		cp -a --reflink=auto "$src" "$dest"
		return $?
	fi
	owner=$(stat -c '%U' "$src" 2>/dev/null || true)
	[ -n "$owner" ] || return 1
	if [ "$(id -u)" = 0 ]; then
		np_sudo_cmd -u "$owner" -- cp -a --reflink=auto "$src" "$dest"
		return $?
	fi
	if np_sudo_cmd -n -u "$owner" -- true >/dev/null 2>&1; then
		np_sudo_cmd -n -u "$owner" -- cp -a --reflink=auto "$src" "$dest"
		return $?
	fi
	np_warn "The database belongs to $owner. This account cannot read it, and sudo could not switch to $owner."
	return 1
}

np_du_as_owner() { # directory -> du -sk output
	local owner bin
	bin=${NP_TIMEOUT:-timeout}
	if np_tree_readable "$1"; then
		if [ -x "$bin" ] || command -v "$bin" >/dev/null 2>&1; then
			"$bin" "${NP_PROBE_SEC:-10}" du -sk "$1"
			return $?
		fi
		du -sk "$1"
		return $?
	fi
	owner=$(stat -c '%U' "$1" 2>/dev/null || true)
	if [ -n "$owner" ] && [ "$(id -u)" = 0 ]; then
		np_sudo_cmd -u "$owner" -- du -sk "$1"
		return $?
	fi
	if [ -n "$owner" ] && np_sudo_cmd -n -u "$owner" -- true >/dev/null 2>&1; then
		np_sudo_cmd -n -u "$owner" -- du -sk "$1"
		return $?
	fi
	du -sk "$1"
}

np_snapshot_db() { # old-version
	local src=$NP_LOCAL/db dest=$NP_LOCAL/db.previous-$1 kib
	[ -d "$src" ] || return 0
	[ "${PYP_BACKUP_DB:-true}" = "true" ] || {
		np_warn "database snapshot skipped (PYP_BACKUP_DB=false)"
		return 0
	}
	if [ -d "$dest" ]; then
		np_say "database snapshot already exists: $dest"
		return 0
	fi
	kib=$(np_du_as_owner "$src" | awk '{print $1}') || kib=
	if [ -z "$kib" ]; then
		np_warn "Snapshot skipped."
		np_warn "Run: nextpyp backup-db"
		return 0
	fi
	local free
	if np_quota_blocked "$NP_LOCAL"; then
		np_warn "Snapshot skipped."
		np_warn "Run: nextpyp backup-db"
		return 0
	fi
	free=$(np_free_kib "$NP_LOCAL")
	if [ -n "$free" ] && [ "$free" -lt "$kib" ]; then
		np_quota_explain "$NP_LOCAL" || true
		np_warn "not enough free space to snapshot the database ($kib KiB). It was skipped."
		np_warn "Run: nextpyp backup-db"
		return 0
	fi
	local max max_kib
	max=${PYP_BACKUP_DB_MAX_GB:-50}
	max_kib=$((max * 1024 * 1024))
	if [ "$kib" -gt "$max_kib" ]; then
		np_warn "Database is $(kib_to_gib_local "$kib") GiB, over PYP_BACKUP_DB_MAX_GB=$max."
		if [ -t 0 ]; then
			printf 'Snapshot anyway? [y/N] '
			read -r np_answer
			case "$np_answer" in
				y | Y) ;;
				*)
					np_warn "Snapshot skipped. Run beforehand: nextpyp backup-db"
					return 0
					;;
			esac
		else
			np_warn "Snapshot skipped so an unattended upgrade does not copy a large database."
			np_warn "Run beforehand: nextpyp backup-db"
			return 0
		fi
	fi
	if np_reflink_supported "$NP_LOCAL"; then
		np_say "snapshotting database ($(kib_to_gib_local "$kib") GiB, instant: reflink)"
		if ! np_copy_as_owner "$src" "$dest"; then
			np_quota_blocked "$NP_LOCAL" || np_warn "The database snapshot failed."
			rm -rf "$dest"
			return 0
		fi
	else
		np_say "snapshotting database ($(kib_to_gib_local "$kib") GiB, copying)"
		np_copy_as_owner "$src" "$dest" &
		local copy_pid=$!
		while kill -0 "$copy_pid" 2>/dev/null; do
			np_progress "snapshot still copying"
			sleep 5
		done
		if ! wait "$copy_pid"; then
			np_quota_blocked "$NP_LOCAL" || np_warn "The database snapshot failed."
			rm -rf "$dest"
			return 0
		fi
	fi
}

kib_to_gib_local() {
	awk -v k="$1" 'BEGIN { printf "%.1f", k / 1024 / 1024 }'
}

# 0 when the staged container fits. A terminal may continue without the previous container.
# NP_FREE_KIB replaces df. NP_TTY=1 and NP_READ_LINE stand in for the question in tests.
np_confirm_peak_space() { # staged container
	local staged=$1 staged_kib have need line dir
	[ -f "$staged" ] || return 0
	dir=$(dirname "$staged")
	staged_kib=$(np_fs_run "$dir" du -sk "$staged" | awk '{print $1}') || staged_kib=
	[ -n "$staged_kib" ] || return 0
	if [ -n "${NP_FREE_KIB+x}" ]; then
		have=$NP_FREE_KIB
	else
		have=$(np_free_kib "$dir")
	fi
	[ -n "$have" ] || return 0
	need=$staged_kib
	if [ "${PYP_KEEP_PREVIOUS:-true}" = "true" ]; then
		need=$((staged_kib * 2))
	fi
	[ "$have" -ge "$need" ] && return 0
	np_quota_explain "$dir" || true
	if [ "${PYP_KEEP_PREVIOUS:-true}" = "true" ] && [ "$have" -ge "$staged_kib" ]; then
		if [ -t 0 ] || [ "${NP_TTY:-}" = 1 ]; then
			np_say "Not enough free space to keep the previous container." >&2
			np_say "The upgrade peak needs about $(kib_to_gib_local "$need") GiB free; $have KiB is free." >&2
			np_say "The database snapshot is still kept." >&2
			printf 'Continue without keeping the previous container? [y/N]\n' >&2
			if [ -n "${NP_READ_LINE+x}" ]; then
				line=$NP_READ_LINE
			else
				read -r line
			fi
			case "$line" in
				y | Y)
					PYP_KEEP_PREVIOUS=false
					np_say "The previous container will not be kept."
					return 0
					;;
			esac
		fi
		np_fail "$NP_PREFLIGHT" \
			"Not enough free space to keep the previous container." \
			"The upgrade peak needs about $(kib_to_gib_local "$need") GiB free; $have KiB is free." \
			"Re-run with PYP_KEEP_PREVIOUS=false. The database snapshot is still kept."
	fi
	np_fail "$NP_PREFLIGHT" \
		"Not enough free space to stage the container." \
		"Need about $(kib_to_gib_local "$staged_kib") GiB free in $dir; $have KiB is free." \
		"Free space on that filesystem and re-run the same command."
}

np_timeout_seconds() {
	case "$1" in
		*h) echo $((${1%h} * 3600)) ;;
		*m) echo $((${1%m} * 60)) ;;
		*s) echo "${1%s}" ;;
		*) echo "$1" ;;
	esac
}

# Sets NP_JOB_SOURCE to nextpyp, squeue, or unknown, and NP_JOB_LINES to the
# job rows when the website could be asked. Echoes a count, or "unknown".
# A labeled list is counted from its summary line. Older JOB rows still count.
np_slurm_job_count() {
	local out summary script rc=1
	NP_JOB_SOURCE=unknown
	NP_JOB_LINES=""
	NP_JOB_COUNT=unknown
	# Only the caller-supplied NP_SCRIPT (upgrade injects the private copy).
	# Do not fall through to NP_HERE/nextpyp: that would skip squeue in tests
	# and on hosts where the website is down but a nextpyp binary is on disk.
	script=${NP_SCRIPT:-}
	if [ -n "$script" ]; then
		if [ -x "$script" ]; then
			out=$(timeout 20 "$script" activejobs 2>/dev/null) && rc=0 || rc=$?
		else
			out=$(timeout 20 bash "$script" activejobs 2>/dev/null) && rc=0 || rc=$?
		fi
	fi
	if [ "$rc" = 0 ]; then
		NP_JOB_SOURCE=nextpyp
		summary=$(printf '%s\n' "$out" | grep -E '^[0-9]+ nextPYP job' | head -n 1 || true)
		if [ -n "$summary" ]; then
			NP_JOB_COUNT=${summary%% *}
			NP_JOB_LINES=$(printf '%s\n' "$out" | grep -E '^  ' | grep -v '^  status ' || true)
		else
			NP_JOB_LINES=$(printf '%s\n' "$out" | grep '^JOB' || true)
			if [ -z "$NP_JOB_LINES" ]; then
				NP_JOB_COUNT=0
			else
				NP_JOB_COUNT=$(printf '%s\n' "$NP_JOB_LINES" | wc -l | tr -d ' ')
			fi
		fi
		return 0
	fi
	if ! command -v squeue >/dev/null 2>&1; then
		NP_JOB_COUNT=unknown
		return 0
	fi
	NP_JOB_SOURCE=squeue
	NP_JOB_COUNT=$(squeue -h -t R,PD 2>/dev/null | wc -l | tr -d ' ')
}

np_trim() {
	local s=$1
	s=${s#"${s%%[![:space:]]*}"}
	s=${s%"${s##*[![:space:]]}"}
	printf '%s' "$s"
}

# One labeled activejobs row. Name and owner are the second and third columns.
# Later columns are the container and the event times.
np_say_labeled_job() {
	local rest status name owner
	rest=${1#"  "}
	status=${rest%% | *}
	rest=${rest#* | }
	name=${rest%% | *}
	rest=${rest#* | }
	owner=${rest%% | *}
	status=$(np_trim "$status")
	name=$(np_trim "$name")
	owner=$(np_trim "$owner")
	[ "$name" = "-" ] && name=
	[ "$owner" = "-" ] && owner=
	np_say "  ${owner:-unknown}  $status  ${name:-a job}"
}

# One line per job still running: owner, status, and name.
np_say_waiting_jobs() {
	local line tag state path name owner row user
	if [ "${NP_JOB_SOURCE:-}" = "nextpyp" ] && [ -n "${NP_JOB_LINES:-}" ]; then
		while IFS= read -r line || [ -n "$line" ]; do
			[ -n "$line" ] || continue
			case "$line" in
				'  '*)
					np_say_labeled_job "$line"
					continue
					;;
			esac
			tag=${line%%$'\t'*}
			line=${line#*$'\t'}
			state=${line%%$'\t'*}
			line=${line#*$'\t'}
			path=${line%%$'\t'*}
			line=${line#*$'\t'}
			case "$line" in
				*$'\t'*)
					name=${line%%$'\t'*}
					owner=${line#*$'\t'}
					;;
				*)
					name=$line
					owner=
					;;
			esac
			[ "$tag" = "JOB" ] || continue
			np_say "  ${owner:-unknown}  $state  ${name:-a job}"
		done < <(printf '%s\n' "$NP_JOB_LINES")
		return 0
	fi
	if [ "${NP_JOB_SOURCE:-}" = "squeue" ]; then
		local bin=${NP_SQUEUE:-squeue}
		if [ -x "$bin" ] || command -v "$bin" >/dev/null 2>&1; then
			while IFS= read -r row || [ -n "$row" ]; do
				[ -n "$row" ] || continue
				user=${row%% *}
				np_say "  $user  $row"
			done < <("$bin" -h -t R,PD -o '%u %i %j' 2>/dev/null || true)
		fi
	fi
}

# 0 to keep waiting, 1 to upgrade now.
np_wait_choice() { # heading
	np_say "$1"
	np_say_waiting_jobs
	np_say "Keep waiting [w] or upgrade now [p]?"
	printf 'Choice [w]: '
	np_take_answer
	case "${REPLY:-w}" in
		w | W) return 0 ;;
		p | P) return 1 ;;
		*)
			np_fail "$NP_USAGE" \
				"Unrecognized choice." \
				"Expected w or p." \
				"Re-run nextpyp upgrade."
			;;
	esac
}

np_wait_interactive() {
	[ -t 0 ] || [ "${NP_TTY:-}" = 1 ]
}

np_wait_for_jobs() {
	local timeout=${NP_UPGRADE_TIMEOUT:-} count started now limit last_prompt prompt_every
	np_slurm_job_count
	count=$NP_JOB_COUNT
	if [ "$count" = "0" ]; then
		np_say "No running or queued SLURM jobs remain."
		return 0
	fi
	if [ "$count" = "unknown" ]; then
		if [ -n "$timeout" ]; then
			np_warn "squeue is not available. Waiting ${timeout}, then continuing."
			sleep "$(np_timeout_seconds "$timeout")"
			return 0
		fi
		if [ -t 0 ]; then
			np_say "squeue is not available, so this command cannot see when jobs finish."
			np_say "Press enter when running jobs have finished, or Ctrl-C to abort."
			read -r _
			return 0
		fi
		np_fail "$NP_REFUSED" \
			"Cannot wait for jobs without seeing them." \
			"squeue is not available and no --timeout was given." \
			"Re-run with --timeout 30m, or --no-wait to upgrade now."
	fi
	started=$(date +%s)
	last_prompt=$started
	prompt_every=${NP_WAIT_PROMPT_SEC:-600}
	limit=""
	if [ -n "$timeout" ]; then
		limit=$(np_timeout_seconds "$timeout")
	elif ! np_wait_interactive; then
		np_fail "$NP_REFUSED" \
			"Refusing to wait for jobs with no timeout." \
			"A non-interactive upgrade must say how long it may wait." \
			"Re-run with --drain --timeout 2h, or --no-wait."
	fi
	while true; do
		np_slurm_job_count
		count=$NP_JOB_COUNT
		if [ "$count" = "0" ]; then
			np_say "No running or queued SLURM jobs remain."
			return 0
		fi
		np_say "$count SLURM jobs still running or queued."
		now=$(date +%s)
		if np_wait_interactive && [ $((now - last_prompt)) -ge "$prompt_every" ]; then
			if np_wait_choice "Still waiting on $count jobs."; then
				last_prompt=$(date +%s)
			else
				return 0
			fi
			now=$(date +%s)
		fi
		if [ -n "$limit" ] && [ $((now - started)) -ge "$limit" ]; then
			if np_wait_interactive; then
				if np_wait_choice "Timeout reached with $count jobs left."; then
					started=$(date +%s)
					last_prompt=$started
				else
					return 0
				fi
			else
				np_fail "$NP_REFUSED" \
					"Jobs were still running when the timeout ended." \
					"$count jobs were left." \
					"Re-run with a longer --timeout, or --no-wait to upgrade now."
			fi
		fi
		sleep "${NP_POLL_SECONDS:-60}"
	done
}

np_opts_have_nosuid() { # mount options
	case ",$1," in
		*,nosuid,*) return 0 ;;
	esac
	return 1
}

# 0 when the path is on a nosuid mount, 1 when it is not, 2 when it cannot be checked.
np_path_is_nosuid() { # path
	local opts
	[ -e "$1" ] || return 1
	if ! command -v findmnt >/dev/null 2>&1; then
		return 2
	fi
	opts=$(findmnt -T "$1" -no OPTIONS 2>/dev/null || true)
	if np_opts_have_nosuid "$opts"; then
		NP_NOSUID_OPTS=$opts
		return 0
	fi
	return 1
}

np_warn_if_nosuid() { # path
	local path=$1
	if np_path_is_nosuid "$path"; then
		np_warn "$path is mounted nosuid (${NP_NOSUID_OPTS:-unknown}). Setuid user-processors will not switch users, so jobs run as the service account."
		return 1
	fi
	return 0
}

# Run helper --expect-uid as the service account. NP_PROVE_USER replaces the run in tests.
# NP_PROVE_ERR holds the helper's message when it refuses.
np_prove_user_processor() { # binary, expected uid, account
	local bin=$1 uid=$2 account=$3 rc=0
	NP_PROVE_ERR=
	if [ -n "${NP_PROVE_USER:-}" ]; then
		NP_PROVE_ERR=$("$NP_PROVE_USER" "$bin" "$uid" "$account" 2>&1) || rc=$?
		return "$rc"
	fi
	if [ ! -x "$bin" ]; then
		NP_PROVE_ERR="$bin is not executable."
		return 1
	fi
	if [ "$(np_euid)" = 0 ] && [ -n "$account" ]; then
		NP_PROVE_ERR=$(sudo -n -u "$account" -- "$bin" --expect-uid "$uid" --quiet run /tmp /bin/true 2>&1) || rc=$?
	else
		NP_PROVE_ERR=$("$bin" --expect-uid "$uid" --quiet run /tmp /bin/true 2>&1) || rc=$?
	fi
	return "$rc"
}

# Every per-user helper must actually be running as its owner. A nosuid or
# root-squash mount leaves it as the service account, and that is a problem.
np_doctor_user_processors() {
	local dir f user uid opts rc=0 any=0
	[ -n "${NP_SHARED:-}" ] || return 0
	dir=$NP_SHARED/user-processors
	[ -d "$dir" ] || return 0
	opts=
	if command -v findmnt >/dev/null 2>&1; then
		opts=$(findmnt -T "$dir" -no OPTIONS 2>/dev/null || true)
	fi
	case ",${opts:-}," in
		*,root_squash,* | *,root_squash_all,*)
			np_problem "$dir is exported with root_squash (${opts})."
			rc=1
			;;
	esac
	for f in "$dir"/user-processor-*; do
		[ -e "$f" ] || continue
		any=1
		user=$(basename "$f")
		user=${user#user-processor-}
		uid=$(stat -c %u "$f" 2>/dev/null || true)
		if [ -z "$uid" ]; then
			np_problem "Could not read the owner of $f."
			rc=1
			continue
		fi
		if np_prove_user_processor "$f" "$uid" "${NP_SERVICE:-$user}"; then
			np_say "$f runs as uid $uid."
		else
			np_problem "$f did not run as uid $uid."
			if [ -n "${NP_PROVE_ERR:-}" ]; then
				np_problem "$NP_PROVE_ERR"
			fi
			if [ -n "$opts" ]; then
				np_warn "Mount options for $dir: $opts"
			fi
			rc=1
		fi
	done
	if [ "$any" = 0 ]; then
		return "$rc"
	fi
	return "$rc"
}

np_clean_stale_sockets() { # directory
	local dir=$1 f base pid owner
	[ -d "$dir" ] || return 0
	for f in "$dir"/host-processor-* "$dir"/user-processor-*-*; do
		[ -S "$f" ] || continue
		base=$(basename "$f")
		case "$base" in
			host-processor-*) pid=${base#host-processor-} ;;
			user-processor-*-*) pid=$(printf '%s' "$base" | cut -d- -f3) ;;
			*) continue ;;
		esac
		case "$pid" in
			'' | *[!0-9]*) continue ;;
		esac
		if kill -0 "$pid" 2>/dev/null || [ -d "/proc/$pid" ]; then
			continue
		fi
		if np_remove_as_owner "$f"; then
			np_say "Removed stale socket $f"
		else
			owner=$(stat -c '%U' -- "$f" 2>/dev/null || echo "another account")
			np_fail "$NP_REFUSED" \
				"Could not remove stale socket $f." \
				"It is owned by $owner. This folder has the sticky bit, so only that account can remove it." \
				"Run: sudo -u $owner rm -f -- $f"
		fi
	done
}

# Absolute path of a standard program. Probes do not search PATH.
np_abs_bin() { # name
	if [ -x "/usr/bin/$1" ]; then
		printf '%s' "/usr/bin/$1"
		return 0
	fi
	if [ -x "/bin/$1" ]; then
		printf '%s' "/bin/$1"
		return 0
	fi
	return 1
}

# Run a program as another account with an empty environment.
# The account and every later argument are passed as arguments, never as a shell line.
np_sudo_as() { # account, command, args...
	local account=$1 envbin
	shift
	envbin=$(np_abs_bin env) || return 1
	np_sudo_cmd -n -u "$account" -- "$envbin" -i "$@"
}

# The walk from / to the folder. Doctor prints this on its own; errors print it too.
np_show_namei() { # path
	np_say "path: $1"
	namei -l "$1" 2>&1 || true
}

# The account cannot open the folder. Name the skip so a parent that cannot be changed has a way through.
np_reach_denied() { # account, path
	np_say "ERROR: $1 cannot open $2." >&2
	np_say "       A parent directory does not allow this account to search it, or the folder is missing." >&2
	np_say "       Give $1 search permission on each parent. To start anyway, re-run with PYP_SKIP_PERMS_CHECK=true." >&2
	[ "${NP_DOCTOR_PATH:-}" = 1 ] || np_show_namei "$2"
}

# 0 reachable, 1 denied, 2 not checked. Never prompts for a password.
np_can_reach() { # account path
	local account=$1 path=$2 envbin testbin
	if [ "${PYP_SKIP_PERMS_CHECK:-}" = "true" ]; then
		np_say "Skipping the permission check for $account (PYP_SKIP_PERMS_CHECK=true)."
		return 0
	fi
	if [ "$(id -un)" = "$account" ]; then
		local reach=0
		np_fs_run "$path" test -e "$path" || reach=$?
		if [ "$reach" = 0 ]; then
			return 0
		fi
		if [ "$reach" = 124 ]; then
			return 1
		fi
		np_reach_denied "$account" "$path"
		return 1
	fi
	if ! np_valid_account "$account"; then
		np_say "Cannot check whether $account can open $path. The account name is not usable."
		return 2
	fi
	envbin=$(np_abs_bin env) || {
		np_say "Cannot check whether $account can open $path. env is not installed in /usr/bin or /bin."
		return 2
	}
	testbin=$(np_abs_bin test) || {
		np_say "Cannot check whether $account can open $path. test is not installed in /usr/bin or /bin."
		return 2
	}
	if [ "$(np_euid)" = 0 ] || np_sudo_cmd -n true >/dev/null 2>&1; then
		if np_sudo_as "$account" "$(np_abs_bin true)"; then
			if np_sudo_as "$account" "$testbin" -e "$path"; then
				return 0
			fi
			np_reach_denied "$account" "$path"
			return 1
		fi
	fi
	np_say "Cannot check whether $account can open $path. Run: sudo -n -u $account -- $envbin -i $testbin -e $path"
	return 2
}

# Doctor lists the shared-folder walk even when the account can open it.
np_doctor_path() {
	local service rc
	[ -n "${NP_SHARED:-}" ] || return 0
	service=$(np_service_account || true)
	NP_DOCTOR_PATH=1
	if [ -n "$service" ]; then
		np_say "shared path for $service:"
	else
		np_say "shared path:"
	fi
	np_show_namei "$NP_SHARED"
	[ -d "$NP_SHARED" ] || return 0
	[ -n "$service" ] || return 0
	# Capture under set -e: a skipped check (2) must not abort doctor.
	rc=0
	np_can_reach "$service" "$NP_SHARED" || rc=$?
	NP_DOCTOR_PATH=""
	[ "$rc" = 1 ] && return 1
	return 0
}

# Fatal when the service account cannot open the folder. A warning for each
# existing per-user processor. A skipped check does not fail startup.
np_check_shared() { # path, service account, shared data dir
	local path=$1 service=$2 shared=$3 rc f user
	# Capture under set -e: return 2 (cannot check) must not abort start.
	rc=0
	np_can_reach "$service" "$path" || rc=$?
	if [ "$rc" = 1 ]; then
		exit 1
	fi
	[ -n "$shared" ] && [ -d "$shared/user-processors" ] || return 0
	for f in "$shared"/user-processors/user-processor-*; do
		[ -f "$f" ] || continue
		user=$(basename "$f")
		user=${user#user-processor-}
		[ "$user" = "$service" ] && continue
		rc=0
		np_can_reach "$user" "$path" || rc=$?
		if [ "$rc" = 1 ]; then
			np_warn "$user cannot open $path. Jobs for that user may fail."
		fi
	done
}

# Parse install.env. Never source it. Unknown lines cause the whole file to be ignored.
np_apply_install_env() {
	local file=$NP_HERE/install.env line key value mode
	[ -f "$file" ] || return 0
	mode=$(stat -c %a "$file" 2>/dev/null || echo "")
	case "$mode" in
		*2 | *3 | *6 | *7)
			np_warn "Ignoring $file because it is group or world writable."
			return 0
			;;
	esac
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | "#"*) continue ;;
			[A-Z_]*=* | http_proxy=* | https_proxy=* | no_proxy=*) ;;
			*)
				np_warn "Ignoring $file because it is not only KEY=value lines."
				return 0
				;;
		esac
		key=${line%%=*}
		value=${line#*=}
		case "$value" in
			*'`'* | *'$('* | *'`'*)
				np_warn "Ignoring $file because a value contains shell syntax."
				return 0
				;;
		esac
		case "$key" in
			PYP_USER | PYP_GROUP | PYP_LOCAL | PYP_SHARED_DATA | PYP_SHARED_EXEC | PYP_STORAGE | PYP_SCRATCH | PYP_WWW | PYP_DIST | PYP_BACKUP_DB | PYP_BACKUP_DB_MAX_GB | PYP_KEEP_PREVIOUS | PYP_ALLOW_DOWNGRADE | PYP_REQUIRE_SIGNATURE | PYP_RELEASE_KEYRING | PYP_PRUNE_TIMER | PYP_ADMIN | PYP_ADMIN_GROUP | PYP_NV | PYP_ROCM | PYP_BINDS | PYP_REMOTE | PYP_WEBHOST | PYP_AUTH | PYP_SLURM_HOST | PYP_SLURM_PATH | PYP_SLURM_LOCAL | PYP_FETCH | PYP_PROFILE | PYP_DOMAIN | PYP_USER_SERVICE | PYP_MIRROR | PYP_DOWNLOAD_LIMIT | PYP_CONTAINER_SOURCE | PYP_CLI_SHARE | PYP_TRUSTED_PROXIES | http_proxy | https_proxy | HTTP_PROXY | HTTPS_PROXY | no_proxy | NO_PROXY)
				if [ -z "${!key:-}" ]; then
					export "$key=$value"
				fi
				;;
			*) np_warn "Ignoring unknown key $key in $file." ;;
		esac
	done < "$file"
}

# A proxy URL that carries user:password@ is a secret.
np_proxy_is_secret() {
	case "$1" in
		*://*:*@*) return 0 ;;
		*) return 1 ;;
	esac
}

# Record choices the installer already made so a later upgrade can reuse them.
# PYP_DIST is a one-time folder and is never recorded. A value with shell syntax is skipped.
np_record_install_choices() { # install.env path
	local file=$1 key value
	[ -f "$file" ] || return 0
	for key in PYP_STORAGE PYP_SCRATCH PYP_ADMIN PYP_ADMIN_GROUP PYP_GROUP PYP_BACKUP_DB \
		PYP_BACKUP_DB_MAX_GB PYP_KEEP_PREVIOUS PYP_NV PYP_ROCM PYP_WWW PYP_REQUIRE_SIGNATURE PYP_PRUNE_TIMER \
		PYP_BINDS PYP_REMOTE PYP_WEBHOST PYP_AUTH PYP_SLURM_HOST PYP_SLURM_PATH PYP_SLURM_LOCAL \
		PYP_FETCH PYP_PROFILE PYP_DOMAIN PYP_USER_SERVICE \
		PYP_MIRROR PYP_DOWNLOAD_LIMIT PYP_CONTAINER_SOURCE PYP_CLI_SHARE PYP_TRUSTED_PROXIES
	do
		value=${!key:-}
		[ -n "$value" ] || continue
		case "$value" in
			*'`'* | *'$('* | *$'\n'* | *$'\r'*)
				np_warn "Not recording $key because the value is not a plain setting."
				continue
				;;
		esac
		if grep -q "^${key}=" "$file" 2>/dev/null; then
			continue
		fi
		printf '%s=%s\n' "$key" "$value" >> "$file"
	done
}

# Append proxy variables from the environment, then restrict the file when they hold a password.
np_install_env_add_proxies() { # install.env path
	local file=$1 key value
	for key in http_proxy https_proxy HTTP_PROXY HTTPS_PROXY no_proxy NO_PROXY; do
		value=${!key:-}
		[ -n "$value" ] || continue
		if grep -q "^${key}=" "$file" 2>/dev/null; then
			continue
		fi
		printf '%s=%s\n' "$key" "$value" >> "$file"
	done
	np_install_env_apply_mode "$file" >/dev/null
}

np_file_has_proxy_secret() { # file
	local line value
	[ -f "$1" ] || return 1
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			http_proxy=* | https_proxy=* | HTTP_PROXY=* | HTTPS_PROXY=*)
				value=${line#*=}
				np_proxy_is_secret "$value" && return 0
				;;
		esac
	done < "$1"
	return 1
}

# 0664 and the admin group when PYP_ADMIN_GROUP is set. A proxy password stays 0640.
np_share_admin_file() { # path -> prints the mode
	local file=$1 group=${PYP_ADMIN_GROUP:-} mode=0644 secret=0
	[ -f "$file" ] || return 0
	if np_file_has_proxy_secret "$file"; then
		secret=1
		mode=0640
	fi
	if [ -n "$group" ] && np_valid_account "$group" && [ -n "$(np_group_name "$group")" ]; then
		if chgrp "$group" "$file" 2>/dev/null; then
			if [ "$secret" = 0 ]; then
				mode=0664
			fi
		else
			np_warn "Could not give $file to group $group."
		fi
	elif [ -n "$group" ]; then
		np_warn "Admin group $group was not found. $file was not assigned to it."
	fi
	chmod "$mode" "$file"
	printf '%s\n' "$mode"
}

# 0640 when a proxy line contains credentials, otherwise 0644, or 0664 for the admin group.
np_install_env_apply_mode() { # file -> prints the mode
	np_share_admin_file "$1"
}

# Downloaded text. Remove terminal escape sequences and other control bytes, then
# keep 500 characters. The result is only printed. It is never executed.
np_clean_note() {
	# LC_ALL=C keeps the @-~ range in byte order. In en_US.UTF-8 that range
	# does not match the final byte of a color sequence, so the code is left behind.
	printf '%s' "$1" | LC_ALL=C sed \
		-e $'s/\033\\[[0-9;:?]*[ -/]*[@-~]//g' \
		-e $'s/\033\\][^\007]*\007//g' \
		-e $'s/\033.//g' \
		| LC_ALL=C tr -d '\000-\010\012-\037\177' | cut -c 1-500
}

# Second field of each checksum line. A comment is not a file name.
# Install manifest paths that the built-in list did not already stage.
# pyp.sif is staged beside the containers, not in this directory.
np_install_manifest_rest() { # staging dir, release base url
	local stage=$1 base=$2 rel dest
	[ -f "$stage/SHA256SUMS" ] || return 0
	while IFS= read -r rel || [ -n "$rel" ]; do
		[ -n "$rel" ] || continue
		case "$rel" in
			SHA256SUMS | SHA256SUMS.asc | pyp.sif) continue ;;
		esac
		if [ "$(np_clean_note "$rel")" != "$rel" ]; then
			np_warn "Skipping a manifest name that contains control characters."
			continue
		fi
		dest=$stage/$rel
		if [ -f "$dest" ]; then
			continue
		fi
		if ! np_fetch_file "$base/$rel" "$dest" "$rel" 0; then
			np_warn "$rel is listed in SHA256SUMS but was not installed."
		fi
	done < <(np_manifest_files "$stage/SHA256SUMS")
}

np_manifest_files() { # SHA256SUMS
	[ -f "$1" ] || return 0
	awk '
		$1 ~ /^#/ { next }
		NF < 2 { next }
		{ print $2 }
	' "$1"
}

# ver > current and ver <= target. An install with no recorded version shows only the target note.
np_note_in_range() {
	local ver=$1 current=$2 target=$3
	if [ "$(np_version_cmp "$ver" "$target")" = "1" ]; then
		return 1
	fi
	if [ -z "$current" ]; then
		[ "$ver" = "$target" ]
		return
	fi
	[ "$(np_version_cmp "$ver" "$current")" = "1" ]
}

np_show_release_notes() { # target version
	local target=$1 file="" stage current
	stage=$(np_staging_dir "$target")
	if [ -f "$stage/releases.toml" ]; then
		file=$stage/releases.toml
	elif [ -n "${PYP_DIST:-}" ] && [ -f "$PYP_DIST/releases.toml" ]; then
		file=$PYP_DIST/releases.toml
	elif [ -f "$NP_HERE/releases.toml" ]; then
		file=$NP_HERE/releases.toml
	fi
	if [ -z "$file" ]; then
		np_say "No release notes were found for this upgrade."
		return 0
	fi
	current=$(np_installed_get version)
	local in=0 ver="" summary="" breaking=0 before="" shown=0 any_breaking=0 line key value
	np_flush_one_note() {
		[ "$in" = 1 ] || return 0
		[ -n "$ver" ] || return 0
		if np_note_in_range "$ver" "$current" "$target"; then
			np_say "Release $ver: $summary"
			if [ "$breaking" = 1 ]; then
				np_say "  Breaking change."
				any_breaking=1
			fi
			if [ -n "$before" ]; then
				np_say "  Before upgrading: $before"
			fi
			shown=1
		fi
	}
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"[[release]]")
				np_flush_one_note
				in=1
				ver=""
				summary=""
				breaking=0
				before=""
				;;
			"#"* | "") ;;
			*)
				[ "$in" = 1 ] || continue
				key=${line%%=*}
				key=$(printf '%s' "$key" | sed 's/[[:space:]]*$//')
				value=$(np_clean_note "$(printf '%s' "${line#*=}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'\$//")")
				case "$key" in
					version) ver=$value ;;
					summary) summary=$value ;;
					breaking)
						case "$value" in
							true | True | TRUE) breaking=1 ;;
						esac
						;;
					before_upgrade) before=$value ;;
				esac
				;;
		esac
	done < "$file"
	np_flush_one_note
	if [ "$shown" = 0 ]; then
		np_say "No release notes for the versions between ${current:-nothing} and $target."
		return 0
	fi
	if [ "$any_breaking" = 1 ]; then
		if [ "${PYP_YES:-}" = 1 ]; then
			np_say "Continuing past a breaking change because --yes was given."
			return 0
		fi
		if [ ! -t 0 ]; then
			np_fail "$NP_REFUSED" \
				"This upgrade includes a breaking change." \
				"There is no terminal to confirm it." \
				"Read the note above, then re-run with --yes."
		fi
		printf 'This upgrade includes a breaking change. Continue? [y/N]\n'
		read -r line
		case "$line" in
			y | Y) ;;
			*)
				np_fail "$NP_REFUSED" \
					"The upgrade was cancelled." \
					"A breaking change was not accepted." \
					"Re-run when you are ready to continue."
				;;
		esac
	fi
}

# Basenames of containers that do not retry website calls, comma-separated.
# A job with no stored container follows the live symlink and is treated the same.
# PYP_NO_RETRY_CONTAINERS overrides this list.
NP_NO_RETRY_CONTAINERS=""

np_container_lacks_retry() { # container path, possibly empty
	local path=$1 base list item
	[ -n "$path" ] || return 0
	base=$(basename -- "$path")
	list=${PYP_NO_RETRY_CONTAINERS-${NP_NO_RETRY_CONTAINERS:-}}
	[ -n "$list" ] || return 1
	local IFS=','
	for item in $list; do
		item=$(printf '%s' "$item" | sed 's/^[[:space:]]*//;s/[[:space:]]*$//')
		[ "$base" = "$item" ] && return 0
	done
	return 1
}

# 0 when drain should be the default: a job has no pinned container, its
# container is on the no-retry list, or the website did not name containers.
# Sets NP_NO_RETRY_HITS to the names that caused it.
np_jobs_need_drain() {
	local tag state path name base
	NP_NO_RETRY_HITS=""
	if [ "${NP_JOB_SOURCE:-}" != "nextpyp" ]; then
		NP_NO_RETRY_HITS="unlisted"
		return 0
	fi
	[ -n "${NP_JOB_LINES:-}" ] || return 1
	local line rest
	while IFS= read -r line || [ -n "$line" ]; do
		[ -n "$line" ] || continue
		tag=${line%%$'\t'*}
		rest=${line#*$'\t'}
		state=${rest%%$'\t'*}
		rest=${rest#*$'\t'}
		path=${rest%%$'\t'*}
		name=${rest#*$'\t'}
		[ "$tag" = "JOB" ] || continue
		if np_container_lacks_retry "$path"; then
			if [ -n "$path" ]; then
				base=$(basename -- "$path")
			else
				base="the live container"
			fi
			NP_NO_RETRY_HITS="${NP_NO_RETRY_HITS:+$NP_NO_RETRY_HITS }$base"
		fi
	done <<EOF
$NP_JOB_LINES
EOF
	[ -n "$NP_NO_RETRY_HITS" ]
}

# One typed line, stored in REPLY. NP_ANSWER_FILE is a stand-in used by tests:
# each call consumes the first line, so a later question sees what remains.
np_take_answer() {
	local rest
	if [ -n "${NP_ANSWER_FILE:-}" ]; then
		REPLY=$(head -n 1 "$NP_ANSWER_FILE" 2>/dev/null || true)
		rest=$(tail -n +2 "$NP_ANSWER_FILE" 2>/dev/null || true)
		printf '%s' "$rest" > "$NP_ANSWER_FILE"
		return 0
	fi
	IFS= read -r REPLY || REPLY=
}

np_confirm_upgrade() { # version
	local count choice typed
	np_slurm_job_count
	count=$NP_JOB_COUNT
	if [ "$count" = "0" ]; then
		if [ "${NP_JOB_SOURCE:-}" = "nextpyp" ]; then
			np_say "No running or queued nextPYP jobs."
		else
			np_say "No running or queued SLURM jobs on this machine."
		fi
		return 0
	fi
	if [ "$count" = "unknown" ]; then
		np_say "Cannot see whether nextPYP jobs are running (the website did not answer, and squeue is not available)."
	elif [ "${NP_JOB_SOURCE:-}" = "nextpyp" ]; then
		np_say "$count nextPYP jobs are still running or queued. They will finish on the container they started with."
		local tag state path name
		while IFS="$(printf '\t')" read -r tag state path name; do
			[ -n "$tag" ] || continue
			np_say "  $state  ${path:-the live container}  $name"
		done <<EOF
$NP_JOB_LINES
EOF
		np_say "The website stops for the database copy and the swap."
	else
		np_say "$count running or queued SLURM jobs on this machine."
		np_say "The website did not report its own jobs, so this is everything squeue can see."
		np_say "Jobs already running keep their current container. The website stops for the database copy and the swap."
	fi
	case "${NP_UPGRADE_JOBS:-ask}" in
		no-wait)
			np_say "Continuing without waiting (--no-wait)."
			return 0
			;;
		drain)
			np_maintenance_on "upgrade by $(id -un)"
			NP_MAINTENANCE_BY_UPGRADE=1
			np_wait_for_jobs
			return 0
			;;
		wait)
			np_wait_for_jobs
			return 0
			;;
	esac
	if [ ! -t 0 ] && [ "${NP_TTY:-}" != 1 ]; then
		np_fail "$NP_REFUSED" \
			"Refusing to stop the website while jobs may be running." \
			"This is not an interactive terminal, and no job choice was given." \
			"Re-run with --drain --timeout 2h, or --no-wait to upgrade now."
	fi
	local default=p
	if np_jobs_need_drain; then
		default=d
		np_say "Drain is the default. These jobs use a container that does not retry website calls: $NP_NO_RETRY_HITS"
		np_say "Pause new jobs and wait for running ones to finish (recommended) [d]"
		np_say "Wait without pausing [w]"
		np_say "Upgrade now; running jobs finish on the old version [p]"
	else
		np_say "These jobs use containers that retry website calls. Upgrading now is the default."
		np_say "Upgrade now; running jobs finish on the old version [p]"
		np_say "Pause new jobs and wait for running ones to finish [d]"
		np_say "Wait without pausing [w]"
	fi
	printf 'Choice [%s]:\n' "$default" >&2
	np_take_answer
	choice=$REPLY
	case "${choice:-$default}" in
		d | D)
			np_maintenance_on "upgrade by $(id -un)"
			NP_MAINTENANCE_BY_UPGRADE=1
			np_wait_for_jobs
			;;
		w | W) np_wait_for_jobs ;;
		p | P)
			if [ "$default" = "d" ]; then
				np_say "Type $1 to upgrade now."
				printf 'Version:\n' >&2
				np_take_answer
				typed=$REPLY
				if [ "$typed" != "$1" ]; then
					np_fail "$NP_REFUSED" \
						"The version did not match." \
						"Proceed was not confirmed." \
						"Re-run and choose drain, or type $1 exactly."
				fi
			fi
			;;
		*)
			np_fail "$NP_USAGE" \
				"Unrecognized choice." \
				"Expected d, w, or p." \
				"Re-run nextpyp upgrade."
			;;
	esac
}

# NP_SYSTEMCTL, when set, replaces systemctl. Tests use it so a developer machine
# that really has a nextPYP unit is never stopped. Production leaves it empty.
np_systemctl() {
	if [ -n "${NP_SYSTEMCTL:-}" ]; then
		"$NP_SYSTEMCTL" "$@"
		return $?
	fi
	if [ "$(id -u)" = 0 ]; then
		systemctl "$@"
	else
		sudo -n systemctl "$@"
	fi
}

# 0 when the website unit is active. Without NP_SYSTEMCTL or NP_CHECK_SERVICE, skip the
# check so a test does not ask the real systemctl.
np_service_is_active() {
	local ctl=${NP_SYSTEMCTL:-}
	if [ -z "$ctl" ]; then
		[ "${NP_CHECK_SERVICE:-}" = 1 ] || return 1
		command -v systemctl >/dev/null 2>&1 || return 1
		ctl=systemctl
	fi
	"$ctl" cat nextPYP.service >/dev/null 2>&1 || return 1
	"$ctl" is-active --quiet nextPYP
}

# 0 when the per-user website unit is active. The same stand-in as the system unit is used.
np_user_service_is_active() {
	local ctl=${NP_SYSTEMCTL:-}
	if [ -z "$ctl" ]; then
		[ "${NP_CHECK_SERVICE:-}" = 1 ] || return 1
		command -v systemctl >/dev/null 2>&1 || return 1
		ctl=systemctl
	fi
	"$ctl" --user is-active --quiet nextpyp
}

# 0 when an Apptainer instance named nextPYP is listed.
# NP_INSTANCE_LIST replaces the command in tests. The real command runs only
# when NP_CHECK_SERVICE=1, so a test does not ask this machine.
np_apptainer_instance_running() {
	local account out
	if [ -n "${NP_INSTANCE_LIST:-}" ]; then
		out=$("$NP_INSTANCE_LIST" 2>/dev/null || true)
	elif [ "${NP_CHECK_SERVICE:-}" != 1 ]; then
		return 1
	else
		account=$(np_service_account 2>/dev/null || true)
		if [ -n "$account" ] && [ "$account" != "$(id -un)" ]; then
			out=$(np_sudo_as "$account" apptainer instance list 2>/dev/null || true)
		elif command -v apptainer >/dev/null 2>&1; then
			out=$(apptainer instance list 2>/dev/null || true)
		fi
	fi
	printf '%s\n' "$out" | grep -q 'nextPYP'
}

# Pid of a listed nextPYP instance. Empty when none is listed.
# A non-numeric pid is reported as 0 so a reserved name is treated as leftover.
np_nextpyp_instance_pid() {
	local out line name pid runner
	if [ -n "${NP_INSTANCE_LIST:-}" ]; then
		out=$("$NP_INSTANCE_LIST" 2>/dev/null || true)
	else
		runner=${NP_APPTAINER:-apptainer}
		command -v "$runner" >/dev/null 2>&1 || return 0
		out=$("$runner" instance list 2>/dev/null || true)
	fi
	while IFS= read -r line; do
		[ -n "$line" ] || continue
		# shellcheck disable=SC2086
		set -- $line
		name=${1:-}
		pid=${2:-}
		[ "$name" = "nextPYP" ] || continue
		case "$pid" in
			'' | *[!0-9]*) printf '%s\n' 0 ;;
			*) printf '%s\n' "$pid" ;;
		esac
		return 0
	done << EOF
$out
EOF
}

np_pid_alive() {
	[ -n "${1:-}" ] || return 1
	[ -d "/proc/$1" ]
}

# 0 when start may create the instance. A dead listing is removed first.
# 1 when the instance process is still running. NP_INSTANCE_PID is that pid.
np_clear_stale_instance() {
	local pid runner
	NP_INSTANCE_PID=
	NP_INSTANCE_CLEARED=0
	pid=$(np_nextpyp_instance_pid || true)
	[ -n "$pid" ] || return 0
	if np_pid_alive "$pid"; then
		NP_INSTANCE_PID=$pid
		return 1
	fi
	runner=${NP_APPTAINER:-apptainer}
	np_say "Replacing a leftover nextPYP instance."
	"$runner" instance stop nextPYP >/dev/null 2>&1 || true
	NP_INSTANCE_CLEARED=1
	return 0
}

# Start the website instance. A name left behind by a dead process is cleared once.
# Returns 2 when a live instance is already using the name.
np_instance_start() {
	local runner=${NP_APPTAINER:-apptainer} rc
	set +e
	"$runner" instance start "$@" nextPYP
	rc=$?
	if [ "$rc" = 0 ]; then
		set -e
		return 0
	fi
	np_clear_stale_instance
	rc=$?
	if [ "$rc" != 0 ]; then
		set -e
		return 2
	fi
	if [ "${NP_INSTANCE_CLEARED:-0}" != 1 ]; then
		np_say "Replacing a leftover nextPYP instance."
		"$runner" instance stop nextPYP >/dev/null 2>&1 || true
	fi
	"$runner" instance start "$@" nextPYP
	rc=$?
	set -e
	return "$rc"
}

# 0 when local/sock has a processor socket whose pid is still running.
np_live_processor_socket() {
	local dir sock base pid
	NP_LIVE_SOCKET=""
	dir=${NP_SOCK_DIR:-${NP_LOCAL:-}/sock}
	[ -d "$dir" ] || return 1
	for sock in "$dir"/host-processor-* "$dir"/user-processor-*-*; do
		[ -S "$sock" ] || continue
		base=$(basename "$sock")
		case "$base" in
			host-processor-*) pid=${base#host-processor-} ;;
			user-processor-*-*) pid=$(printf '%s' "$base" | cut -d- -f3) ;;
			*) continue ;;
		esac
		case "$pid" in
			'' | *[!0-9]*) continue ;;
		esac
		if kill -0 "$pid" 2>/dev/null; then
			NP_LIVE_SOCKET=$sock
			return 0
		fi
	done
	return 1
}

# Upgrade sets NP_MANAGE_SERVICE and stops the website itself. Any other activation refuses.
np_refuse_live_service() {
	[ "${NP_MANAGE_SERVICE:-}" = 1 ] && return 0
	if np_service_is_active; then
		np_fail "$NP_REFUSED" \
			"nextPYP is running." \
			"Replacing its files now would break the running website." \
			"Stop it first, or use nextpyp upgrade, which stops it for you."
	fi
	if np_user_service_is_active; then
		np_fail "$NP_REFUSED" \
			"The user service nextpyp is running." \
			"Replacing its files now would break the running website." \
			"Stop it first, or use nextpyp upgrade, which stops it for you."
	fi
	if np_apptainer_instance_running; then
		np_fail "$NP_REFUSED" \
			"An Apptainer instance named nextPYP is running." \
			"The instance belongs to the service account." \
			"Stop it first, or use nextpyp upgrade, which stops it for you."
	fi
	if np_live_processor_socket; then
		np_fail "$NP_REFUSED" \
			"nextPYP is running." \
			"A live socket is still open: $NP_LIVE_SOCKET" \
			"Stop it first, or use nextpyp upgrade, which stops it for you."
	fi
}

np_stop_service() {
	[ "${NP_MANAGE_SERVICE:-}" = 1 ] || return 0
	NP_SERVICE_STOPPED=0
	if { [ -n "${NP_SYSTEMCTL:-}" ] || command -v systemctl >/dev/null 2>&1; } && np_systemctl cat nextPYP.service >/dev/null 2>&1; then
		if np_systemctl is-active --quiet nextPYP; then
			np_say "Stopping nextPYP so the database snapshot is consistent."
			if ! np_systemctl stop nextPYP; then
				np_fail "$NP_PREFLIGHT" \
					"Could not stop the nextPYP service." \
					"Stopping it needs root, and sudo did not succeed without a password." \
					"Re-run this command with sudo."
			fi
			if [ "$(id -u)" != 0 ] && [ -z "${NP_SYSTEMCTL:-}" ]; then
				np_say "[root] systemctl stop nextPYP"
			fi
			NP_SERVICE_STOPPED=1
		fi
		return 0
	fi
	if command -v apptainer >/dev/null 2>&1 && apptainer instance list 2>/dev/null | grep -q 'nextPYP'; then
		np_say "Stopping the nextPYP instance so the database snapshot is consistent."
		np_run_script stop || np_fail "$NP_PREFLIGHT" \
			"Could not stop nextPYP." \
			"apptainer instance stop failed." \
			"Run: nextpyp stop"
		NP_SERVICE_STOPPED=1
	fi
}

np_start_service() {
	[ "${NP_SERVICE_STOPPED:-0}" = 1 ] || return 0
	np_say "Starting nextPYP."
	if { [ -n "${NP_SYSTEMCTL:-}" ] || command -v systemctl >/dev/null 2>&1; } && np_systemctl cat nextPYP.service >/dev/null 2>&1; then
		if ! np_systemctl start nextPYP; then
			np_warn "Could not start the service. Run: sudo systemctl start nextPYP"
			return 1
		fi
		if [ "$(id -u)" != 0 ] && [ -z "${NP_SYSTEMCTL:-}" ]; then
			np_say "[root] systemctl start nextPYP"
		fi
		return 0
	fi
	np_run_script start
}

# Local URL used to see whether the website process is listening.
# Follows web.host: loopback and wildcard binds are checked on 127.0.0.1.
# A hostname-only bind is checked on that hostname (127.0.0.1 would miss it).
np_health_listen_url() { # port
	local port=$1 host
	host=$(np_toml_get "$(np_config_file)" host)
	case "$host" in
		"" | 0.0.0.0 | :: | 127.0.0.1 | localhost | ::1)
			printf 'http://127.0.0.1:%s/' "$port"
			;;
		*)
			printf 'http://%s:%s/' "$host" "$port"
			;;
	esac
}

# The address a person opens. A configured webhost wins. Otherwise follow the bind address.
np_health_open_url() { # port
	local port=$1 webhost host name
	webhost=$(np_toml_get "$(np_config_file)" webhost)
	if [ -n "$webhost" ]; then
		printf '%s' "$webhost"
		return 0
	fi
	host=$(np_toml_get "$(np_config_file)" host)
	case "$host" in
		0.0.0.0 | ::)
			name=$(hostname -f 2>/dev/null || hostname)
			printf 'http://%s:%s/' "$name" "$port"
			;;
		"" | 127.0.0.1 | localhost | ::1)
			printf 'http://127.0.0.1:%s/' "$port"
			;;
		*)
			printf 'http://%s:%s/' "$host" "$port"
			;;
	esac
}

np_health_announce() { # port
	local port=$1 url ip auth host
	url=$(np_health_open_url "$port")
	np_say "Open: $url"
	host=$(np_toml_get "$(np_config_file)" host)
	case "$host" in
		0.0.0.0 | ::)
			ip=$(hostname -I 2>/dev/null | awk '{print $1}')
			if [ -n "$ip" ] && [ "$ip" != "127.0.0.1" ]; then
				np_say "Open from this network: http://${ip}:${port}/"
			fi
			;;
	esac
	auth=$(np_toml_get "$(np_config_file)" auth)
	if [ "$auth" = "login" ]; then
		np_say "If this is a new install, the first page creates the administrator account."
	fi
	if [ -n "${NP_TRANSCRIPT:-}" ]; then
		np_say "transcript: $NP_TRANSCRIPT"
	fi
}

# 0 when the website answered. NP_HEALTH_FETCH replaces curl in tests.
np_health_probe() { # url
	if [ -n "${NP_HEALTH_FETCH:-}" ]; then
		"$NP_HEALTH_FETCH" "$1"
		return $?
	fi
	if command -v curl >/dev/null 2>&1 && curl -fsS -o /dev/null --max-time 2 "$1" 2>/dev/null; then
		return 0
	fi
	if command -v wget >/dev/null 2>&1 && wget -q -O /dev/null --timeout=2 "$1" 2>/dev/null; then
		return 0
	fi
	return 1
}

# Where a one-line spinner can be rewritten. The installer pipes stdout through
# the transcript, so [ -t 1 ] is false there even though a person is watching.
# NP_HEALTH_TTY replaces /dev/tty in tests. Empty when the run has no terminal.
np_health_live() {
	if [ -n "${NP_HEALTH_TTY:-}" ]; then
		printf '%s' "$NP_HEALTH_TTY"
		return 0
	fi
	if [ -t 1 ]; then
		printf '%s' '/dev/stderr'
		return 0
	fi
	# A stubbed probe is a test. Do not paint the developer's terminal.
	if [ -n "${NP_HEALTH_FETCH:-}" ]; then
		return 1
	fi
	if [ -w /dev/tty ]; then
		printf '%s' '/dev/tty'
		return 0
	fi
	return 1
}

np_health_draw() { # text
	local dest text=$1
	dest=$(np_health_live) || return 1
	printf '\r\033[K%s ' "$text" >> "$dest"
}

np_health_clear() {
	local dest
	dest=$(np_health_live) || return 0
	case "$dest" in
		/dev/tty | /dev/stderr | /dev/stdout) printf '\r\033[K' > "$dest" ;;
	esac
}

np_health_poll() {
	local port i max spin mark live bar url
	local -a bars
	if [ -n "${NP_HEALTH_CMD:-}" ]; then
		# shellcheck disable=SC2086
		$NP_HEALTH_CMD
		return $?
	fi
	port=$(np_toml_get "$(np_config_file)" port)
	[ -n "$port" ] || port=8080
	url=$(np_health_listen_url "$port")
	max=${NP_HEALTH_MAX:-60}
	i=0
	spin='|/-\\'
	bars=('[=>----]' '[==>---]' '[===>--]' '[====>-]' '[=====>]' '[<=====]' '[-<====]' '[--<===]' '[---<==]' '[----<=]')
	live=0
	np_health_live >/dev/null && live=1
	while [ "$i" -lt "$max" ]; do
		if np_health_probe "$url"; then
			np_health_clear
			np_say "Website is answering."
			np_health_announce "$port"
			return 0
		fi
		i=$((i + 1))
		mark="${spin:$((i % 4)):1}"
		bar=${bars[$(( (i - 1) % 10 ))]}
		if [ "$live" = 1 ]; then
			np_health_draw "Waiting for the website $mark $bar (${i}s)"
		elif [ "${NP_HEALTH_SPIN:-}" = 1 ]; then
			np_progress "waiting for the website $mark (${i}s)"
		elif [ $((i % 5)) -eq 0 ]; then
			np_progress "waiting for the website (${i}s)"
		fi
		sleep 1
	done
	np_health_clear
	return 1
}

# MongoDB 4.4 puts its socket in /tmp unless the config says otherwise.
np_mongo_sock() {
	printf '%s' "${NP_MONGO_SOCK:-/tmp/mongodb-27017.sock}"
}

np_mongo_listening() {
	if [ -n "${NP_MONGO_LISTEN:-}" ]; then
		[ "$NP_MONGO_LISTEN" = 1 ]
		return
	fi
	timeout 1 bash -c 'echo >/dev/tcp/127.0.0.1/27017' >/dev/null 2>&1
}

# A leftover socket in sticky /tmp is removed when this account can. A live database is left alone.
np_clear_mongo_socket() {
	local sock owner
	sock=$(np_mongo_sock)
	[ -e "$sock" ] || return 0
	if np_mongo_listening; then
		np_warn "MongoDB is already listening on port 27017. Its socket was left in place: $sock"
		return 0
	fi
	np_say "Removing a leftover MongoDB socket: $sock"
	rm -f "$sock" 2>/dev/null || true
	if [ -e "$sock" ]; then
		owner=$(stat -c '%U' "$sock" 2>/dev/null || echo unknown)
		np_warn "$sock is owned by $owner and was not removed."
		np_say "Only $owner can delete a file in /tmp. Run: sudo rm -f $sock"
	fi
}

# The container's init script substitutes these two tokens. The socket stays in the install tree.
np_write_mongo_template() { # destination
	local dest=$1
	mkdir -p "$(dirname "$dest")"
	cat > "$dest" << 'EOF'
systemLog:
  destination: file
  logAppend: true
  logRotate: reopen
  path: $NEXTPYP_LOCAL/logs/mongod.log

storage:
  dbPath: $NEXTPYP_LOCAL/db
  journal:
    enabled: true
  wiredTiger:
    engineConfig:
      cacheSizeGB: $NEXTPYP_DATABASE_MEMGB

processManagement:
  fork: false
  timeZoneInfo: /usr/share/zoneinfo

net:
  port: 27017
  bindIp: localhost
  bindIpAll: false
  unixDomainSocket:
    pathPrefix: $NEXTPYP_LOCAL/db
EOF
}

# The instance process is up before MongoDB and the website listen.
# Wait, then print the address. On failure, show the startup logs.
np_start_show_boot_log() {
	local log
	for log in "${NP_LOCAL:-}/logs/init.log" "${NP_LOCAL:-}/logs/micromon" "${NP_LOCAL:-}/logs/mongod"; do
		if [ -f "$log" ]; then
			np_say "Last lines of $log:"
			tail -n 20 "$log" || true
		fi
	done
}

np_start_wait() { # local dir
	local port
	if [ -n "${1:-}" ]; then
		NP_LOCAL=$1
	fi
	port=$(np_toml_get "$(np_config_file)" port)
	[ -n "$port" ] || port=8080
	if [ -z "${NP_HEALTH_MAX:-}" ]; then
		NP_HEALTH_MAX=180
	fi
	if np_health_poll; then
		return 0
	fi
	np_start_show_boot_log
	np_say "ERROR: The instance started, but nothing answered at $(np_health_listen_url "$port")."
	np_say "       The website was still starting, or it stopped during startup."
	np_say "       Read ${NP_LOCAL:-}/logs/init.log, ${NP_LOCAL:-}/logs/micromon, and ${NP_LOCAL:-}/logs/mongod."
	return 1
}

np_health_timeout() {
	local log
	np_load_paths
	log=${NP_LOCAL:-}/logs/micromon
	if [ -f "$log" ]; then
		np_say "Last lines of $log:"
		tail -n 20 "$log" || true
	else
		np_say "No website log at $log."
	fi
	np_fail "$NP_HEALTH" \
		"The service started, but the website did not answer within ${NP_HEALTH_MAX:-60}s." \
		"The new version was left in place." \
		"Do not rerun the installer. Run nextpyp status, or read the log above."
}

# 0 when an automatic post-activate rollback can restore the previous program.
# Without a database snapshot, np_rollback refuses unless the operator passes a flag.
np_can_auto_rollback() {
	local old dbprev
	old=$(np_installed_get previousVersion 2>/dev/null || true)
	[ -n "$old" ] || return 1
	[ -d "$NP_HERE/previous/$old" ] || return 1
	dbprev=$NP_LOCAL/db.previous-$old
	[ -d "$dbprev" ]
}

# After check/smoke failure: roll back when safe, otherwise leave the new files
# and tell the operator how to finish.
np_fail_activate_rollback() { # why-line, hint-line
	local why=$1 hint=$2 old dbprev
	if np_can_auto_rollback; then
		np_warn "Restoring the previous files."
		np_rollback "" || true
		np_start_service || np_warn "Could not start the previous version. Run: nextpyp start"
		np_fail "$NP_ACTIVATE" \
			"$why" \
			"The previous files were restored." \
			"$hint"
	fi
	old=$(np_installed_get previousVersion 2>/dev/null || true)
	dbprev=$NP_LOCAL/db.previous-${old:-unknown}
	np_warn "Automatic rollback was not run (no database snapshot at $dbprev)."
	np_start_service || np_warn "Could not start the service. Run: nextpyp start"
	np_fail "$NP_ACTIVATE" \
		"$why" \
		"The new files are still installed; there was no database snapshot to roll back safely." \
		"Fix the problem, or run: nextpyp rollback --accept-migrated-db"
}

np_finish_service() {
	[ "${NP_MANAGE_SERVICE:-}" = 1 ] || return 0
	[ "${NP_SERVICE_STOPPED:-0}" = 1 ] || return 0
	if [ "${NP_SKIP_CHECK:-}" != 1 ]; then
		# NP_SCRIPT is often the upgrade private copy (mode 0600). Use np_run_script.
		if ! np_run_script check; then
			np_warn "The new version failed its check."
			np_fail_activate_rollback \
				"The new version failed nextpyp check." \
				"The check output is above. Run: nextpyp start"
		fi
		if [ "${NP_SMOKE:-}" = 1 ] && ! np_smoke; then
			np_warn "The new containers did not run."
			np_fail_activate_rollback \
				"The container smoke test failed." \
				"The smoke output is above. Run: nextpyp doctor --smoke"
		fi
	fi
	if ! np_start_service; then
		np_fail "$NP_HEALTH" \
			"The new version is installed, but the service did not start." \
			"The files were not rolled back." \
			"Run: nextpyp rollback"
	fi
	if ! np_health_poll; then
		np_health_timeout
	fi
	if [ "${NP_MAINTENANCE_BY_UPGRADE:-0}" = 1 ]; then
		np_maintenance_off
	fi
}

# 0 when the recorded version needs no snapshot or activation.
# A container download that was just started is still work: the ending says so
# instead of claiming there was nothing to do.
np_say_container_background() {
	np_phase_note snapshot "waiting: the compute container is still downloading"
	np_phase_note activate "waiting: the compute container is still downloading"
	np_say "The compute container is downloading in the background."
	np_say "Watch it with: nextpyp fetch-status"
	np_say "When the download is verified, run this upgrade again to install the container."
}

# A same-version upgrade skips activation while pyp.sif is still downloading.
# Program files already staged, including nextPYP.sif, still belong in the live
# install when that copy is missing. The staged file stays, so the later
# activation can swap it.
np_publish_missing_staged() { # version
	local ver=$1 stage name src dest
	stage=$(np_staging_dir "$ver")
	[ -d "$stage" ] || return 0
	for name in $NP_SMALL_FILES; do
		src=$stage/$name
		dest=$NP_HERE/$name
		[ -f "$src" ] || continue
		# A regular file, or a symlink that resolves, is already installed.
		if [ -f "$dest" ]; then
			continue
		fi
		# Leave a directory or other non-file alone.
		if [ -e "$dest" ]; then
			continue
		fi
		rm -f -- "$dest"
		mkdir -p "$(dirname "$dest")"
		np_adopt_file "$src" "$dest" || np_fail "$NP_PREFLIGHT" \
			"Could not install the missing $name." \
			"The staged copy is $src." \
			"Copy it to $dest and re-run the same command."
		np_say "Installed missing $name from the staged release."
	done
}

np_upgrade_recorded_version() { # version
	[ "$(np_installed_get version)" = "$1" ] || return 1
	if np_staged_container_is_new "$1"; then
		return 1
	fi
	# Program files can change while the version name stays "test". Install
	# them once the compute container is here. While it is still downloading,
	# leave the new copies staged.
	if [ "${NP_CONTAINER_BACKGROUND:-}" != 1 ] && np_staged_files_differ "$1"; then
		return 1
	fi
	np_publish_missing_staged "$1"
	if [ "${NP_CONTAINER_BACKGROUND:-}" = 1 ]; then
		np_say_container_background
		return 0
	fi
	np_activate "$1"
	return 0
}

# Prefer the staged installer library so activate fixes (nest guards, etc.)
# apply on the first upgrade that ships them. Returns 0 when the caller must
# re-enter np_activate under the newly sourced definitions.
np_use_staged_ops() { # version
	local stage ops
	[ "${NP_STAGED_OPS_APPLIED:-0}" = 1 ] && return 1
	stage=$(np_staging_dir "$1")
	ops=$stage/lib/nextpyp-ops.sh
	# Tiny staged placeholders used in tests are not a real library.
	if [ ! -f "$ops" ] || ! grep -q '^np_activate()' "$ops"; then
		NP_STAGED_OPS_APPLIED=1
		return 1
	fi
	if [ -n "${NP_OPS_FILE:-}" ] && [ -f "$NP_OPS_FILE" ]; then
		if [ "$(stat -c '%d:%i' "$ops" 2>/dev/null || true)" = "$(stat -c '%d:%i' "$NP_OPS_FILE" 2>/dev/null || true)" ] \
			|| cmp -s "$ops" "$NP_OPS_FILE" 2>/dev/null; then
			NP_STAGED_OPS_APPLIED=1
			return 1
		fi
	fi
	np_say "Using the staged installer library for this activate."
	# shellcheck disable=SC1090
	. "$ops"
	export NP_OPS_FILE=$ops
	NP_OPS_LOADED=1
	NP_STAGED_OPS_APPLIED=1
	return 0
}

np_activate() { # version
	local ver=$1 old stage cstage owner cmp keep_note
	np_load_paths
	if np_use_staged_ops "$ver"; then
		np_activate "$ver"
		return $?
	fi
	np_require_owner
	old=$(np_current_version)
	# A repeated upgrade to the version already recorded does nothing, unless this
	# run staged a new compute container. The version name "test" is reused.
	# An interrupted swap is repaired by the journal before this is called.
	if [ "$(np_installed_get version)" = "$ver" ] && ! np_staged_container_is_new "$ver" && ! np_staged_files_differ "$ver"; then
		np_publish_missing_staged "$ver"
		if [ "${NP_CONTAINER_BACKGROUND:-}" = 1 ]; then
			np_say_container_background
			return 0
		fi
		np_phase_note snapshot "skipped: nextPYP $ver is already installed"
		np_phase_note activate "skipped: nextPYP $ver is already installed"
		np_say "nextPYP $ver is already installed and verified; nothing to do."
		return 0
	fi
	if [ "$(np_installed_get version)" = "$ver" ]; then
		if np_staged_container_is_new "$ver"; then
			np_say "nextPYP $ver is already recorded. This upgrade installs the container just downloaded."
		else
			np_say "nextPYP $ver is already recorded. This upgrade installs program files whose checksums changed."
		fi
		NP_CHECK_SERVICE=1
		NP_MANAGE_SERVICE=1
		NP_SMOKE=1
	fi
	cmp=$(np_version_cmp "$ver" "$(np_installed_get version)")
	if [ -n "$(np_installed_get version)" ] && [ "$cmp" -lt 0 ] && [ "${PYP_ALLOW_DOWNGRADE:-}" != "true" ]; then
		np_fail "$NP_REFUSED" \
			"Refusing to downgrade from $(np_installed_get version) to $ver." \
			"A downgrade can face a database migrated by the newer version." \
			"Re-run with PYP_ALLOW_DOWNGRADE=true if you have a database snapshot."
	fi
	np_lock
	stage=$(np_staging_dir "$ver")
	cstage=$(np_container_staging "$ver")
	if [ ! -f "$cstage/pyp-$ver.sif" ] && [ ! -f "$NP_CONTAINERS/pyp-$ver.sif" ]; then
		np_fail "$NP_PREFLIGHT" \
			"Staged container not found for $ver." \
			"Expected $cstage/pyp-$ver.sif." \
			"Run: nextpyp upgrade $ver --prefetch"
	fi
	mkdir -p "$NP_CONTAINERS"
	if np_quota_blocked "$NP_CONTAINERS"; then
		np_fail "$NP_PREFLIGHT" \
			"Could not write in $NP_CONTAINERS. A disk quota is a likely cause." \
			"Free space reported by df can still look available when a quota is full." \
			"Raise the quota, or free files charged to this account, then re-run the same command."
	fi
	# Peak space: live + staged + previous container, unless the previous one is not retained.
	if [ -f "$cstage/pyp-$ver.sif" ]; then
		np_confirm_peak_space "$cstage/pyp-$ver.sif"
	fi

	np_refuse_live_service
	np_begin_activation
	: > "$NP_JOURNAL"
	np_journal "new=$ver"
	np_journal "old=$old"

	# Stop before the copy. WiredTiger rewrites database files in place, so a
	# snapshot taken while MongoDB is running can restore into a database that will not start.
	np_stop_service
	np_check_deferred

	np_phase_begin "snapshot"
	np_snapshot_db "$old"
	np_phase_end
	np_check_deferred

	np_phase_begin "activate"
	local name src
	for name in $NP_SMALL_FILES; do
		src=$stage/$name
		[ -f "$src" ] || continue
		if [ -e "$NP_HERE/$name" ] || [ -L "$NP_HERE/$name" ]; then
			mkdir -p "$NP_HERE/previous/$old"
			np_mv "$NP_HERE/$name" "$NP_HERE/previous/$old/$name"
		fi
		np_mv "$src" "$NP_HERE/$name"
		np_check_deferred
	done
	NP_FILE_SUMS=$(mktemp "$NP_HERE/.file-sums.XXXXXX")
	local rel
	for rel in workflows templates cli; do
		np_swap_editable_dir "$rel" "$stage" "$old"
	done

	# Container: versioned file plus a symlink. A legacy regular file is renamed, never truncated.
	local live=$NP_CONTAINERS/pyp.sif versioned=$NP_CONTAINERS/pyp-$ver.sif
	if [ -f "$cstage/pyp-$ver.sif" ]; then
		if [ -f "$versioned" ] && [ "$(stat -c '%d:%i' "$cstage/pyp-$ver.sif" 2>/dev/null || true)" != "$(stat -c '%d:%i' "$versioned" 2>/dev/null || true)" ]; then
			local aside
			aside=$(np_aside_dest "$NP_CONTAINERS" "$versioned")
			np_say "Replacing $versioned. The previous file is $aside."
			np_mv "$versioned" "$aside"
			np_mv "$cstage/pyp-$ver.sif" "$versioned"
		elif [ ! -f "$versioned" ]; then
			np_mv "$cstage/pyp-$ver.sif" "$versioned"
		fi
	fi
	if [ -f "$versioned" ]; then
		chmod 0444 "$versioned" || np_warn "could not make $versioned read-only"
	fi
	if [ -e "$live" ] && [ ! -L "$live" ]; then
		local legacy=$NP_CONTAINERS/pyp-$old.sif
		np_mv "$live" "$legacy"
	elif [ -L "$live" ]; then
		local target
		target=$(readlink "$live")
		printf 'ln -sfn %q %q\n' "$target" "$live" >> "$NP_JOURNAL"
	fi
	np_retarget_container "pyp-$ver.sif" "$NP_CONTAINERS"
	np_check_deferred

	owner=$(np_installed_get owner)
	if [ -z "$owner" ]; then
		owner=$(id -un)
		if [ "$owner" = "root" ] && [ -n "${SUDO_USER:-}" ]; then
			owner=$SUDO_USER
		fi
	fi
	if [ -f "$(np_installed_file)" ]; then
		mkdir -p "$NP_HERE/previous/$old"
		cp -a "$(np_installed_file)" "$NP_HERE/previous/$old/installed.toml"
		printf 'cp -a %q %q\n' "$NP_HERE/previous/$old/installed.toml" "$(np_installed_file)" >> "$NP_JOURNAL"
	fi
	np_write_installed "$ver" "$old" "$owner"
	rm -f "$NP_FILE_SUMS"
	NP_FILE_SUMS=""

	np_install_usrbin "$stage"
	np_check_deferred
	np_phase_end

	rmdir "$stage" 2>/dev/null || true
	rmdir "$cstage" 2>/dev/null || true
	np_end_activation
	np_finish_service
	np_drop_unkept_previous "$old"
	np_refresh_user_processors || true
	np_say "Activated nextPYP $ver (previous: $old)."
	if [ "${PYP_KEEP_PREVIOUS:-true}" = "false" ]; then
		if [ "${NP_PREVIOUS_REMOVED:-0}" = 1 ]; then
			keep_note="Previous version $old was removed (PYP_KEEP_PREVIOUS=false)."
		else
			keep_note="PYP_KEEP_PREVIOUS=false: the previous container was left in place until nextpyp prune can confirm no job uses it."
		fi
	else
		keep_note="The previous container was kept: $NP_CONTAINERS/pyp-$old.sif"
	fi
	np_say "$keep_note"
	np_summary "$ver"
}

# A non-root install leaves nextpyp in the install directory, which is not on PATH.
# A root install puts it on PATH and the service commands need sudo.
np_summary_invoke() { # verb
	local bin=${NP_HERE:-}
	if [ "${NP_OSCAPS:-}" = "root" ]; then
		case "$1" in
			start | stop | restart)
				# nextpyp stop only stops the Apptainer instance. The system
				# unit has Restart=always, so systemd starts it again.
				printf 'sudo systemctl %s nextPYP' "$1"
				;;
			*)
				printf 'nextpyp %s' "$1"
				;;
		esac
		return 0
	fi
	if [ -n "$bin" ]; then
		printf '"%s/nextpyp" %s' "$bin" "$1"
	else
		printf 'nextpyp %s' "$1"
	fi
}

# A replace has no database snapshot, so rollback must be told to keep the current one.
np_summary_rollback() {
	local cmd
	if [ "${NP_OSCAPS:-}" = "root" ]; then
		cmd="sudo nextpyp rollback"
	elif [ -n "${NP_HERE:-}" ]; then
		cmd="\"${NP_HERE}/nextpyp\" rollback"
	else
		cmd="nextpyp rollback"
	fi
	if [ "${NP_FORCE:-}" = 1 ]; then
		cmd="$cmd --accept-migrated-db"
	fi
	printf '%s' "$cmd"
}

# Draw one box with +, -, and |. No box-drawing characters, so a plain terminal can show it.
np_summary_box() {
	local line max=0 dashes pad
	for line in "$@"; do
		[ "${#line}" -gt "$max" ] && max=${#line}
	done
	[ "$max" -lt 8 ] && max=8
	dashes=$(printf '%*s' $((max + 2)) '' | tr ' ' '-')
	np_say "+${dashes}+"
	for line in "$@"; do
		pad=$((max - ${#line}))
		np_say "| ${line}$(printf '%*s' "$pad" '') |"
	done
	np_say "+${dashes}+"
}

# A short success report: version, paths, how to run it, and the transcript.
np_summary() { # version
	local ver=${1:-} mode config url extra line
	local -a rows
	[ -n "$ver" ] || ver=$(np_installed_get version)
	mode=$(np_installed_get mode)
	[ -n "$mode" ] || mode=script
	rows+=("nextPYP ${ver:-unknown} is installed.")
	rows+=("mode: $mode")
	rows+=("install: ${NP_HERE:-unknown}")
	[ -n "${NP_LOCAL:-}" ] && rows+=("local: $NP_LOCAL")
	[ -n "${NP_SHARED:-}" ] && rows+=("shared: $NP_SHARED")
	[ -n "${NP_SHARED_EXEC:-}" ] && rows+=("shared exec: $NP_SHARED_EXEC")
	config=$(np_config_file 2>/dev/null || true)
	if [ -n "$config" ] && [ -f "$config" ]; then
		rows+=("config: $config")
		url=$(np_toml_get "$config" webhost)
		[ -n "$url" ] && rows+=("url: $url")
		if np_trusted_proxies_missing "$config"; then
			rows+=("trustedProxies: missing — login says Not authenticated, access denied")
			rows+=("fix: add the proxy address to web.trustedProxies in $config")
		fi
	fi
	rows+=("start: $(np_summary_invoke start)")
	rows+=("stop: $(np_summary_invoke stop)")
	if [ "${NP_OSCAPS:-}" = "root" ]; then
		# A declined boot start leaves the unit installed and stopped.
		# enable --now is the command that starts it and turns boot on.
		# disable is always listed: it keeps nextPYP from starting at boot.
		if [ "${PYP_USER_SERVICE:-true}" = "false" ]; then
			rows+=("enable: sudo systemctl enable --now nextPYP")
		fi
		rows+=("disable: sudo systemctl disable nextPYP")
	fi
	rows+=("restart: $(np_summary_invoke restart)")
	if [ "${NP_OSCAPS:-}" = "root" ] && [ -n "${NP_HERE:-}" ]; then
		rows+=("uninstall: sudo \"${NP_HERE}/uninstall\"")
	fi
	rows+=("rollback: $(np_summary_rollback)")
	if [ "${NP_OSCAPS:-}" = "root" ] && [ -n "${PYP_DOMAIN:-}" ]; then
		rows+=("proxy start: sudo systemctl start nextPYP-rprox")
		rows+=("proxy stop: sudo systemctl stop nextPYP-rprox")
		rows+=("proxy status: sudo systemctl status nextPYP-rprox")
		rows+=("proxy enable: sudo systemctl enable nextPYP-rprox")
		rows+=("proxy disable: sudo systemctl disable nextPYP-rprox")
	fi
	extra=$(np_report_new_files || true)
	while IFS= read -r line || [ -n "$line" ]; do
		[ -n "$line" ] || continue
		rows+=("$line")
	done < <(printf '%s\n' "$extra")
	if [ -n "${NP_CONTAINERS:-}" ] && [ ! -e "$NP_CONTAINERS/pyp.sif" ]; then
		rows+=("pending: the compute container is not installed yet")
		rows+=("watch: $(np_summary_invoke fetch-status)")
	fi
	[ -n "${NP_TRANSCRIPT:-}" ] && rows+=("transcript: $NP_TRANSCRIPT")
	extra=$(np_command_path_note || true)
	while IFS= read -r line || [ -n "$line" ]; do
		[ -n "$line" ] || continue
		rows+=("$line")
	done < <(printf '%s\n' "$extra")
	np_summary_box "${rows[@]}"
}

# /usr/bin is read-only on ostree, NixOS, and other immutable images. NP_BIN_READONLY=1 forces that in tests.
np_usrbin_readonly() {
	local opts
	[ "${NP_BIN_READONLY:-}" = 1 ] && return 0
	command -v findmnt >/dev/null 2>&1 || return 1
	opts=$(findmnt -T /usr/bin -no OPTIONS 2>/dev/null || true)
	case ",$opts," in
		*,ro,*) return 0 ;;
	esac
	return 1
}

# Where nextpyp and the host processor are installed.
np_command_dir() {
	if [ -n "${NP_BINDIR:-}" ]; then
		printf '%s' "$NP_BINDIR"
		return 0
	fi
	if np_usrbin_readonly; then
		printf '%s' /usr/local/bin
		return 0
	fi
	printf '%s' /usr/bin
}

# A copy in /usr/bin keeps the wrong label on an enforcing system and systemd reports 203/EXEC.
# NP_GETENFORCE and NP_RESTORECON replace those programs in tests.
np_restorecon_if_enforcing() { # path
	local mode bin
	[ -n "${1:-}" ] || return 0
	if [ -n "${NP_GETENFORCE:-}" ]; then
		mode=$("$NP_GETENFORCE")
	elif command -v getenforce >/dev/null 2>&1; then
		mode=$(getenforce 2>/dev/null || true)
	else
		return 0
	fi
	[ "$mode" = "Enforcing" ] || return 0
	if [ -n "${NP_RESTORECON:-}" ]; then
		bin=$NP_RESTORECON
	elif command -v restorecon >/dev/null 2>&1; then
		bin=restorecon
	else
		np_warn "SELinux is Enforcing and restorecon is not installed."
		np_say "$1 may be denied with 203/EXEC."
		np_say "Install policycoreutils and run: restorecon -v $1"
		return 1
	fi
	np_say "Relabeling $1 for SELinux."
	"$bin" -v "$1"
}

np_dir_on_path() { # directory
	case ":${PATH:-}:" in
		*":$1:"*) return 0 ;;
	esac
	return 1
}

np_command_path_note() {
	local bindir
	bindir=$(np_command_dir)
	[ "$bindir" = /usr/bin ] && return 0
	np_say "commands: $bindir"
	np_say "/usr/bin is read-only, so the commands are installed in $bindir."
	if np_dir_on_path "$bindir"; then
		np_say "$bindir is on PATH."
	else
		np_warn "$bindir is not on PATH. Add it, or the nextpyp command will not be found."
	fi
}

# After a successful activation, drop the previous version when asked and when no job is running.
np_drop_unkept_previous() { # old version
	local old=$1 f
	NP_PREVIOUS_REMOVED=0
	[ "${PYP_KEEP_PREVIOUS:-true}" = "false" ] || return 0
	[ -n "$old" ] || return 0
	np_slurm_job_count
	if [ "$NP_JOB_COUNT" != "0" ]; then
		np_warn "PYP_KEEP_PREVIOUS=false, but jobs could not be confirmed idle ($NP_JOB_COUNT)."
		np_say "The previous version was left in place. Run nextpyp prune --when-idle when no jobs are running."
		return 0
	fi
	for f in "$NP_CONTAINERS/pyp-$old.sif" "$NP_HERE/previous/$old"; do
		if [ -e "$f" ] || [ -L "$f" ]; then
			rm -rf "$f"
			np_say "Removed previous $f"
			NP_PREVIOUS_REMOVED=1
		fi
	done
}

# Replace /usr/bin copies by rename, never by truncating a script bash is reading.
np_install_usrbin() {
	local stage=$1 name dest src tmp bindir
	bindir=$(np_command_dir)
	[ -d "$bindir" ] || return 0
	for name in nextpyp host-processor; do
		src=$stage/$name
		[ -f "$NP_HERE/$name" ] || continue
		case "$name" in
			host-processor) dest=$bindir/nextpyp-host-processor ;;
			*) dest=$bindir/$name ;;
		esac
		[ -e "$dest" ] || continue
		tmp=$dest.new
		if [ "$(id -u)" = 0 ]; then
			cp -a "$dest" "$NP_HERE/previous/usrbin-$name" 2>/dev/null || true
			cp -f "$NP_HERE/$name" "$tmp"
			chmod 0755 "$tmp"
			mv -f "$tmp" "$dest"
			np_say "[root] updated $dest"
		elif command -v sudo >/dev/null 2>&1 && sudo -n true 2>/dev/null; then
			np_say "[root] sudo cp and mv $dest"
			sudo -n cp -f "$NP_HERE/$name" "$tmp"
			sudo -n chmod 0755 "$tmp"
			sudo -n mv -f "$tmp" "$dest"
		else
			np_warn "$dest was not updated (no root). Re-run with sudo to update it."
		fi
	done
}

# 0 when every character is a digit. Process ids name the aside folders.
np_aside_id_ok() {
	case "$1" in
		"" | *[!0-9]*) return 1 ;;
	esac
	return 0
}

np_aside_mtime() { # path
	stat -c %Y -- "$1" 2>/dev/null || printf '0'
}

# Id of name.previous-<id> or pyp-previous-<id>.sif. Empty when it is not one of those.
np_aside_legacy_id() { # basename
	local base=$1 id
	case "$base" in
		pyp-previous-*.sif)
			id=${base#pyp-previous-}
			id=${id%.sif}
			;;
		*.previous-*)
			id=${base##*.previous-}
			;;
		*) return 1 ;;
	esac
	np_aside_id_ok "$id" || return 1
	printf '%s' "$id"
}

# Live path an aside file replaces.
np_aside_legacy_live() { # aside path, id
	local aside=$1 id=$2 base
	base=$(basename "$aside")
	case "$base" in
		pyp-previous-"$id".sif)
			printf '%s/pyp.sif' "$(dirname "$aside")"
			;;
		*)
			printf '%s' "${aside%.previous-$id}"
			;;
	esac
}

# Files left by ./install --replace. Skips data folders reached through symlinks.
np_aside_legacy_files() { # root, also the old container name
	local root=$1 extra=$2
	[ -n "$root" ] && [ -d "$root" ] || return 0
	if [ "$extra" = 1 ]; then
		find -P "$root" \
			\( -name .previous -o -name .replaced -o -name .staging -o -name logs \
				-o -name local -o -name shared -o -name sharedExec \) -prune -o \
			-type f \( -name '*.previous-[0-9]*' -o -name 'pyp-previous-[0-9]*.sif' \) -print
	else
		find -P "$root" \
			\( -name .previous -o -name .replaced -o -name .staging -o -name logs \
				-o -name local -o -name shared -o -name sharedExec \) -prune -o \
			-type f -name '*.previous-[0-9]*' -print
	fi
}

# "mtime id" for the newest .previous/<id> directory.
np_aside_hidden_newest() { # root
	local root=$1 d id m best_m=0 best_id=""
	[ -n "$root" ] && [ -d "$root/.previous" ] || return 0
	for d in "$root"/.previous/[0-9]*; do
		[ -d "$d" ] || continue
		id=$(basename "$d")
		np_aside_id_ok "$id" || continue
		m=$(np_aside_mtime "$d")
		if [ "$m" -gt "$best_m" ]; then
			best_m=$m
			best_id=$id
		fi
	done
	[ -n "$best_id" ] || return 0
	printf '%s %s\n' "$best_m" "$best_id"
}

# "mtime id" for the newest name.previous-<id> group.
np_aside_legacy_newest() { # root, include pyp-previous-<id>.sif
	local root=$1 extra=$2 f id m
	declare -A newest=()
	while IFS= read -r f; do
		[ -n "$f" ] || continue
		id=$(np_aside_legacy_id "$(basename "$f")") || continue
		m=$(np_aside_mtime "$f")
		if [ -z "${newest[$id]:-}" ] || [ "$m" -gt "${newest[$id]}" ]; then
			newest[$id]=$m
		fi
	done < <(np_aside_legacy_files "$root" "$extra")
	local best_m=0 best_id="" one
	[ "${#newest[@]}" -gt 0 ] || return 0
	for one in "${!newest[@]}"; do
		if [ "${newest[$one]}" -gt "$best_m" ]; then
			best_m=${newest[$one]}
			best_id=$one
		fi
	done
	[ -n "$best_id" ] || return 0
	printf '%s %s\n' "$best_m" "$best_id"
}

# "hidden|legacy mtime id", preferring the newer of the two layouts.
np_aside_choice() { # root, include the old container name
	local root=$1 extra=$2 hidden legacy hm hi lm li kind m id
	hidden=$(np_aside_hidden_newest "$root")
	legacy=$(np_aside_legacy_newest "$root" "$extra")
	hm=${hidden%% *}; hi=${hidden#* }
	lm=${legacy%% *}; li=${legacy#* }
	[ -n "$hidden" ] || hm=0
	[ -n "$legacy" ] || lm=0
	if [ "$hm" -eq 0 ] && [ "$lm" -eq 0 ]; then
		return 1
	fi
	if [ "$hm" -ge "$lm" ]; then
		kind=hidden; m=$hm; id=$hi
	else
		kind=legacy; m=$lm; id=$li
	fi
	printf '%s %s %s\n' "$kind" "$m" "$id"
}

# 0 when a replace left program files or a container to restore.
np_replace_aside_any() {
	np_aside_choice "$NP_HERE" 0 >/dev/null 2>&1 && return 0
	np_aside_choice "${NP_CONTAINERS:-}" 1 >/dev/null 2>&1 && return 0
	return 1
}

# Move a container as the account that can write the folder, and record the undo.
np_mv_owned() { # directory, source, destination
	local dir=$1 src=$2 dest=$3
	np_as_dir_owner "$dir" mkdir -p "$(dirname "$dest")" || return 1
	np_as_dir_owner "$dir" mv -f -- "$src" "$dest" || return 1
	printf 'mv -- %q %q\n' "$dest" "$src" >> "$NP_JOURNAL"
}

np_restore_one() { # owner dir or empty, source, destination, replaced root, live root
	local owner=$1 src=$2 dest=$3 replaced=$4 live_root=$5 rel
	case "$dest" in
		"$live_root"/*) rel=${dest#"$live_root"/} ;;
		*) np_fail "$NP_PREFLIGHT" \
			"Refusing to restore $dest." \
			"That path is outside $live_root." \
			"The aside file was left at $src." ;;
	esac
	if [ -e "$dest" ] || [ -L "$dest" ]; then
		if [ -n "$owner" ]; then
			np_mv_owned "$owner" "$dest" "$replaced/$rel" || np_fail "$NP_PREFLIGHT" \
				"Could not move $dest aside." \
				"Root cannot rename files on a root_squash export. This step runs as the folder owner." \
				"The previous file is still $src."
		else
			np_mv "$dest" "$replaced/$rel"
		fi
	fi
	if [ -n "$owner" ]; then
		np_mv_owned "$owner" "$src" "$dest" || np_fail "$NP_PREFLIGHT" \
			"Could not restore $dest." \
			"Root cannot rename files on a root_squash export. This step runs as the folder owner." \
			"The previous file is still $src."
	else
		np_mv "$src" "$dest"
	fi
	np_say "Restored $dest"
}

# Put back the files ./install --replace moved aside. There is no database snapshot.
np_rollback_replaced() { # --accept-migrated-db | --with-db | ""
	local opt=${1:-} prog cont kind m id stamp replaced
	np_load_paths
	if [ "$opt" = "--with-db" ]; then
		np_fail "$NP_REFUSED" \
			"This replace did not snapshot the database." \
			"./install --replace keeps the current database and does not copy local/db." \
			"Re-run with --accept-migrated-db to restore the program files only."
	fi
	if [ "$opt" != "--accept-migrated-db" ]; then
		np_fail "$NP_REFUSED" \
			"This install replaced the program files and did not snapshot the database." \
			"The database may have been migrated when the new website started." \
			"Re-run with --accept-migrated-db to restore the program files and keep the current database."
	fi
	prog=$(np_aside_choice "$NP_HERE" 0 || true)
	cont=$(np_aside_choice "${NP_CONTAINERS:-}" 1 || true)
	if [ -z "$prog" ] && [ -z "$cont" ]; then
		np_fail "$NP_REFUSED" \
			"No previous version is recorded." \
			"installed.toml has no previousVersion, and no replaced files were kept." \
			"Install the older version with PYP_ALLOW_DOWNGRADE=true."
	fi
	NP_MANAGE_SERVICE=1
	np_stop_service
	np_begin_activation
	: > "$NP_JOURNAL"
	stamp=$(date -u +%Y%m%dT%H%M%SZ)
	if [ -n "$prog" ]; then
		kind=${prog%% *}; prog=${prog#* }; m=${prog%% *}; id=${prog#* }
		replaced=$NP_HERE/.replaced/$stamp
		mkdir -p "$replaced"
		if [ "$kind" = "hidden" ]; then
			np_say "Restoring program files from $NP_HERE/.previous/$id."
			local rel
			while IFS= read -r rel || [ -n "$rel" ]; do
				[ -n "$rel" ] || continue
				np_restore_one "" "$NP_HERE/.previous/$id/$rel" "$NP_HERE/$rel" "$replaced" "$NP_HERE"
			done < <(find -P "$NP_HERE/.previous/$id" -type f -printf '%P\n')
			rmdir "$NP_HERE/.previous/$id" 2>/dev/null || true
		else
			np_say "Restoring program files from *.previous-$id."
			local f live
			while IFS= read -r f || [ -n "$f" ]; do
				[ -n "$f" ] || continue
				[ "$(np_aside_legacy_id "$(basename "$f")")" = "$id" ] || continue
				live=$(np_aside_legacy_live "$f" "$id")
				np_restore_one "" "$f" "$live" "$replaced" "$NP_HERE"
			done < <(np_aside_legacy_files "$NP_HERE" 0)
		fi
	fi
	if [ -n "$cont" ] && [ -n "${NP_CONTAINERS:-}" ] && [ -d "$NP_CONTAINERS" ]; then
		kind=${cont%% *}; cont=${cont#* }; m=${cont%% *}; id=${cont#* }
		replaced=$NP_CONTAINERS/.replaced/$stamp
		if [ "$kind" = "hidden" ]; then
			np_say "Restoring the compute container from $NP_CONTAINERS/.previous/$id."
			local rel
			while IFS= read -r rel || [ -n "$rel" ]; do
				[ -n "$rel" ] || continue
				np_restore_one "$NP_CONTAINERS" "$NP_CONTAINERS/.previous/$id/$rel" "$NP_CONTAINERS/$rel" "$replaced" "$NP_CONTAINERS"
			done < <(find -P "$NP_CONTAINERS/.previous/$id" -type f -printf '%P\n')
			np_as_dir_owner "$NP_CONTAINERS" rmdir "$NP_CONTAINERS/.previous/$id" 2>/dev/null || true
		else
			np_say "Restoring the compute container from the previous-$id copy."
			local f live
			while IFS= read -r f || [ -n "$f" ]; do
				[ -n "$f" ] || continue
				[ "$(np_aside_legacy_id "$(basename "$f")")" = "$id" ] || continue
				live=$(np_aside_legacy_live "$f" "$id")
				np_restore_one "$NP_CONTAINERS" "$f" "$live" "$replaced" "$NP_CONTAINERS"
			done < <(np_aside_legacy_files "$NP_CONTAINERS" 1)
		fi
	fi
	if [ -f "$(np_installed_file)" ]; then
		np_mv "$(np_installed_file)" "$NP_HERE/.replaced/$stamp/installed.toml"
		np_say "The version record was set aside. This tree no longer claims the replaced install."
	fi
	if [ -f "$NP_HERE/install.env" ]; then
		np_mv "$NP_HERE/install.env" "$NP_HERE/.replaced/$stamp/install.env"
	fi
	np_end_activation
	np_start_service || np_warn "Could not start the previous version. Run: nextpyp start"
	np_say "Rolled back the replaced files. The copies this install wrote are in .replaced/$stamp."
	np_say "The current database was kept."
}

np_rollback() { # --with-db | --accept-migrated-db | ""
	local opt=${1:-}
	np_load_paths
	np_require_owner
	if [ -f "$NP_HERE/.swap-in-progress" ]; then
		np_undo
		np_say "An interrupted swap was undone. No rollback was needed."
		return 0
	fi
	local cur old prev
	cur=$(np_installed_get version)
	old=$(np_installed_get previousVersion)
	if [ -z "$old" ]; then
		if np_replace_aside_any; then
			np_rollback_replaced "$opt"
			return 0
		fi
		np_fail "$NP_REFUSED" \
			"No previous version is recorded." \
			"installed.toml has no previousVersion." \
			"Install the older version with PYP_ALLOW_DOWNGRADE=true."
	fi
	if [ -z "$cur" ]; then
		np_fail "$NP_REFUSED" \
			"No previous version is recorded." \
			"installed.toml has no version." \
			"Install the older version with PYP_ALLOW_DOWNGRADE=true."
	fi
	prev=$NP_HERE/previous/$old
	if [ ! -d "$prev" ]; then
		np_fail "$NP_REFUSED" \
			"The previous version's files are gone." \
			"previous/$old was removed." \
			"Run: PYP_ALLOW_DOWNGRADE=true nextpyp upgrade $old"
	fi
	local dbprev=$NP_LOCAL/db.previous-$old
	if [ ! -d "$dbprev" ] && [ "$opt" != "--accept-migrated-db" ] && [ "$opt" != "--with-db" ]; then
		np_fail "$NP_REFUSED" \
			"The database may have been migrated by $cur." \
			"No snapshot at $dbprev." \
			"Re-run with --with-db if a snapshot exists, or --accept-migrated-db to keep the current database."
	fi
	if [ "$opt" = "--with-db" ] && [ ! -d "$dbprev" ]; then
		np_fail "$NP_REFUSED" \
			"No database snapshot to restore." \
			"Expected $dbprev." \
			"Re-run with --accept-migrated-db to roll back the program only."
	fi

	np_begin_activation
	: > "$NP_JOURNAL"
	np_journal "new=$old"
	np_journal "old=$cur"
	local failed=$NP_HERE/failed-$cur
	mkdir -p "$failed"
	local name
	for name in $NP_SMALL_FILES; do
		if [ -e "$NP_HERE/$name" ] || [ -L "$NP_HERE/$name" ]; then
			np_mv "$NP_HERE/$name" "$failed/$name"
		fi
		if [ -e "$prev/$name" ] || [ -L "$prev/$name" ]; then
			np_mv "$prev/$name" "$NP_HERE/$name"
		fi
	done
	local rel
	for rel in workflows templates cli; do
		if [ -d "$NP_HERE/$rel" ]; then
			np_mv "$NP_HERE/$rel" "$failed/$rel"
		fi
		if [ -d "$prev/$rel" ]; then
			np_mv "$prev/$rel" "$NP_HERE/$rel"
		fi
	done
	local live=$NP_CONTAINERS/pyp.sif
	if [ -e "$NP_CONTAINERS/pyp-$old.sif" ]; then
		if [ -L "$live" ]; then
			local target
			target=$(readlink "$live")
			printf 'ln -sfn %q %q\n' "$target" "$live" >> "$NP_JOURNAL"
		fi
		np_retarget_container "pyp-$old.sif" "$NP_CONTAINERS"
		np_say "Container symlink now points at pyp-$old.sif. pyp-$cur.sif was left in place."
	fi
	if [ "$opt" = "--with-db" ]; then
		local stamp
		stamp=$(date -u +%Y%m%dT%H%M%SZ)
		if [ -d "$NP_LOCAL/db" ]; then
			np_mv "$NP_LOCAL/db" "$NP_LOCAL/db.failed-$cur-$stamp"
		fi
		np_mv "$dbprev" "$NP_LOCAL/db"
		np_say "Database restored from $dbprev. Work done since the upgrade was moved aside."
	fi
	if [ -f "$(np_installed_file)" ]; then
		cp -a "$(np_installed_file)" "$failed/installed.toml"
		printf 'cp -a %q %q\n' "$failed/installed.toml" "$(np_installed_file)" >> "$NP_JOURNAL"
	fi
	np_write_installed "$old" "" "$(np_installed_get owner)"
	np_end_activation
	np_refresh_user_processors || true
	np_say "Rolled back to nextPYP $old. The $cur files are in $failed."
}

np_maintenance_on() { # why
	local why=$1 file
	np_load_paths
	np_refuse_service_writer
	np_require_owner
	file=$NP_HERE/maintenance
	cat > "$file" <<EOF
who=$(id -un)
when=$(np_utc)
why=$why
EOF
	chmod 0644 "$file"
	if [ -n "$NP_SHARED_EXEC" ] && [ -d "$NP_SHARED_EXEC" ] && [ "$NP_SHARED_EXEC" != "$NP_HERE" ]; then
		cp -f "$file" "$NP_SHARED_EXEC/maintenance"
		chmod 0444 "$NP_SHARED_EXEC/maintenance" 2>/dev/null || true
	fi
	np_say "Maintenance is on. New jobs will be refused."
	np_say "Clear it with: nextpyp maintenance off"
}

np_maintenance_off() {
	np_load_paths
	np_refuse_service_writer
	np_require_owner
	rm -f "$NP_HERE/maintenance"
	if [ -n "$NP_SHARED_EXEC" ]; then
		rm -f "$NP_SHARED_EXEC/maintenance"
	fi
	np_say "Maintenance is off."
}

# containers/fetch-status.json is written by the administrator and bound read-only.
# The service account can read the download state and cannot change it.
np_fetch_status_path() {
	printf '%s/fetch-status.json' "${NP_CONTAINERS:-}"
}

# One compute-container download at a time. A directory lock works on NFS/Ceph
# where flock on a file does not keep another process out.
np_fetch_lock_dir() {
	local base=${NP_CONTAINERS:-}
	if [ -z "$base" ] && [ -n "${NP_HERE:-}" ]; then
		base=$NP_HERE/containers
	fi
	printf '%s/.fetch.lock.d' "$base"
}

np_fetch_holder_pid() {
	local dir pid
	dir=$(np_fetch_lock_dir)
	[ -d "$dir" ] || return 1
	pid=$(head -n 1 "$dir/pid" 2>/dev/null || true)
	[ -n "$pid" ] || return 1
	printf '%s\n' "$pid"
}

# 0 when a download lock or the fetch unit is already active.
np_fetch_is_running() {
	local pid state
	[ "${NP_FETCH_RUNNING:-}" = 1 ] && return 0
	pid=$(np_fetch_holder_pid 2>/dev/null || true)
	if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
		return 0
	fi
	if [ -n "${NP_SYSTEMCTL:-}" ]; then
		state=$("$NP_SYSTEMCTL" is-active nextPYP-fetch 2>/dev/null || true)
	elif command -v systemctl >/dev/null 2>&1; then
		state=$(systemctl is-active nextPYP-fetch 2>/dev/null || true)
	else
		state=
	fi
	case "$state" in
		active | activating) return 0 ;;
	esac
	return 1
}

np_fetch_say_running() { # optional pid
	if [ -n "${1:-}" ]; then
		np_say "A compute container download is already running (pid $1)."
	else
		np_say "A compute container download is already running."
	fi
	np_say "Watch it with: nextpyp fetch-status"
}

# 0 when this process holds the download lock. 1 when another download has it.
np_fetch_acquire() {
	local dir pid
	[ "${NP_FETCH_LOCK_HELD:-}" = 1 ] && return 0
	[ -n "${NP_CONTAINERS:-}" ] || np_load_paths
	dir=$(np_fetch_lock_dir)
	mkdir -p "$(dirname -- "$dir")" 2>/dev/null || true
	if mkdir "$dir" 2>/dev/null; then
		printf '%s\n' "${BASHPID:-$$}" > "$dir/pid"
		NP_FETCH_LOCK_HELD=1
		return 0
	fi
	pid=$(head -n 1 "$dir/pid" 2>/dev/null || true)
	if [ -n "$pid" ] && ! kill -0 "$pid" 2>/dev/null; then
		rm -rf "$dir"
		if mkdir "$dir" 2>/dev/null; then
			printf '%s\n' "${BASHPID:-$$}" > "$dir/pid"
			NP_FETCH_LOCK_HELD=1
			return 0
		fi
		pid=$(head -n 1 "$dir/pid" 2>/dev/null || true)
	fi
	NP_FETCH_BUSY_PID=$pid
	return 1
}

np_fetch_release() {
	local dir
	[ "${NP_FETCH_LOCK_HELD:-}" = 1 ] || return 0
	dir=$(np_fetch_lock_dir)
	rm -rf "$dir"
	NP_FETCH_LOCK_HELD=0
}

np_json_field() { # file, key
	awk -v key="$2" '
		$0 ~ "\"" key "\"" {
			line = $0
			sub(/.*:[[:space:]]*/, "", line)
			gsub(/[",]/, "", line)
			gsub(/^[[:space:]]+|[[:space:]]+$/, "", line)
			print line
			exit
		}
	' "$1"
}

np_write_fetch_status() { # state, bytes, total, error
	local state=$1 bytes=${2:-0} total=${3:-0} error=${4:-} path dir tmp
	np_load_paths
	case "$state" in
		downloading | verifying | verified | failed) ;;
		*)
			np_fail "$NP_USAGE" \
				"Unrecognized download state." \
				"Got: $state." \
				"Use downloading, verifying, verified, or failed."
			;;
	esac
	case "$bytes" in
		'' | *[!0-9]*) bytes=0 ;;
	esac
	case "$total" in
		'' | *[!0-9]*) total=0 ;;
	esac
	error=$(printf '%s' "$error" | tr -d '"\\\n\r')
	np_refuse_service_writer
	path=$(np_fetch_status_path)
	dir=$(dirname -- "$path")
	# Root on a root_squash export cannot create the temp file in containers/.
	# Build the JSON in /tmp, then publish it as the directory owner. A failed
	# mktemp must return before chmod or mv, or those run on an empty path.
	np_as_dir_owner "$dir" mkdir -p "$dir" >/dev/null 2>&1 || mkdir -p "$dir" >/dev/null 2>&1 || return 1
	tmp=$(mktemp 2>/dev/null) || return 1
	[ -n "$tmp" ] && [ -f "$tmp" ] || return 1
	cat > "$tmp" << EOF
{
  "state": "$state",
  "bytes": $bytes,
  "total": $total,
  "error": "$error"
}
EOF
	chmod 0644 "$tmp" 2>/dev/null || true
	# A previous publish left mode 0444. Some exports refuse cp -f onto that
	# until the live file is writable again.
	np_as_dir_owner "$dir" chmod u+w "$path" 2>/dev/null || chmod u+w "$path" 2>/dev/null || true
	if ! np_as_dir_owner "$dir" cp -f "$tmp" "$path" 2>/dev/null; then
		if ! cp -f "$tmp" "$path" 2>/dev/null; then
			# Last resort: unlink then copy (cp -f should do this; NFS sometimes does not).
			np_as_dir_owner "$dir" rm -f "$path" 2>/dev/null || rm -f "$path" 2>/dev/null || true
			if ! np_as_dir_owner "$dir" cp -f "$tmp" "$path" 2>/dev/null && ! cp -f "$tmp" "$path" 2>/dev/null; then
				rm -f "$tmp"
				return 1
			fi
		fi
	fi
	rm -f "$tmp"
	np_as_dir_owner "$dir" chmod 0444 "$path" 2>/dev/null || chmod 0444 "$path" 2>/dev/null || true
}

# Mark the compute container ready. Retries once so a crash between publish and
# this write does not leave fetch-status stuck on verifying at 100%.
np_fetch_mark_verified() { # bytes
	local bytes=${1:-0} n=0
	case "$bytes" in
		'' | *[!0-9]*) bytes=0 ;;
	esac
	while [ "$n" -lt 2 ]; do
		if np_write_fetch_status verified "$bytes" "$bytes" ""; then
			return 0
		fi
		n=$((n + 1))
		sleep 0.1
	done
	np_warn "Could not write fetch-status verified. Run: nextpyp fetch-status"
	return 1
}

# A finished publish can leave state=verifying when the process dies after the
# checksum (or after writing the .sha256 sidecar) and before verified. Heal when
# the live container is already in place and nothing holds the fetch lock.
np_fetch_heal_verified() {
	local path state bytes total ver live stamp
	np_load_paths
	path=$(np_fetch_status_path)
	[ -f "$path" ] || return 0
	state=$(np_json_field "$path" state)
	[ "$state" = verifying ] || return 0
	np_fetch_is_running && return 0
	bytes=$(np_json_field "$path" bytes)
	total=$(np_json_field "$path" total)
	case "$bytes" in
		'' | *[!0-9]*) return 0 ;;
	esac
	case "$total" in
		'' | *[!0-9]* | 0) return 0 ;;
	esac
	[ "$bytes" -ge "$total" ] || return 0
	ver=$(np_installed_get version)
	[ -n "$ver" ] || return 0
	[ -n "${NP_CONTAINERS:-}" ] || return 0
	# A restage marker means the live file is still the old one. Do not heal to
	# verified while a replacement download is supposed to run.
	[ -f "$NP_CONTAINERS/.staging/$ver/pyp.sif.restage" ] && return 0
	live=$NP_CONTAINERS/pyp-$ver.sif
	[ -s "$live" ] || return 0
	[ -L "$NP_CONTAINERS/pyp.sif" ] || return 0
	stamp=$live.sha256
	# Sidecar means the checksum finished. Without it, hashing may still be in
	# the early "already installed" path which does not hold the fetch lock.
	[ -f "$stamp" ] || return 0
	np_fetch_mark_verified "$total" >/dev/null 2>&1 || true
}

np_fetch_status_show() {
	local path state bytes total error ver part have recorded line
	np_load_paths
	path=$(np_fetch_status_path)
	if [ ! -f "$path" ]; then
		np_say "No container download is recorded."
		return 0
	fi
	# Heal a stuck verifying bar after a crash between publish and verified.
	np_fetch_heal_verified
	state=$(np_json_field "$path" state)
	bytes=$(np_json_field "$path" bytes)
	total=$(np_json_field "$path" total)
	error=$(np_json_field "$path" error)
	# A leftover .done can freeze the status at 0 while the partial still grows.
	# Prefer the file on disk when the recorded download is behind it, and write
	# that size back so the website sees the same progress.
	if [ "$state" = "downloading" ]; then
		ver=$(np_installed_get version)
		[ -n "$ver" ] || ver=${NP_VERSION:-}
		if [ -n "$ver" ] && [ -n "${NP_CONTAINERS:-}" ]; then
			part=$NP_CONTAINERS/.staging/$ver/pyp.sif.partial
			if [ -f "$part" ]; then
				have=$(stat -c '%s' "$part" 2>/dev/null || echo 0)
				case "$have" in
					'' | *[!0-9]*) ;;
					*)
						case "$bytes" in
							'' | *[!0-9]*) bytes=$have ;;
							*)
								if [ "$have" -gt "$bytes" ]; then
									bytes=$have
								fi
								;;
						esac
						recorded=$(np_json_field "$path" bytes)
						case "$recorded" in
							'' | *[!0-9]*) recorded=0 ;;
						esac
						if [ "$bytes" -gt "$recorded" ]; then
							# A watcher who cannot write containers/ still reports the
							# partial size above. The publish must not print mktemp,
							# chmod, or mv failures on every poll.
							np_write_fetch_status downloading "$bytes" "$total" "" >/dev/null 2>&1 || true
						fi
						;;
				esac
			fi
		fi
	fi
	if [ "$state" = "verifying" ]; then
		line="container checksum: $(np_fraction_bar "$bytes" "$total") $(np_hash_amount "$bytes" "$total")"
	elif [ "$state" = "downloading" ]; then
		line="container download: downloading ($bytes of $total bytes) $(np_fraction_bar "$bytes" "$total")"
	else
		line="container download: $state ($bytes of $total bytes)"
	fi
	# --watch redraws this one line. A one-shot status keeps a line per report,
	# and an error stays on its own line so it is not wiped by the next sample.
	if [ "${NP_FETCH_REDRAW:-}" = 1 ] && np_tty; then
		if [ -n "$error" ]; then
			line="$line  error: $error"
		fi
		np_progress_redraw "$line"
	else
		np_say "$line"
		if [ -n "$error" ]; then
			np_say "error: $error"
		fi
	fi
	# A restage marker means the verified file is the old one still in use.
	# Saying only "verified" hid that the replacement never started.
	if [ "$state" = "verified" ] && [ -n "${NP_CONTAINERS:-}" ]; then
		ver=$(np_installed_get version)
		[ -n "$ver" ] || ver=${NP_VERSION:-}
		if [ -n "$ver" ] && [ -f "$NP_CONTAINERS/.staging/$ver/pyp.sif.restage" ]; then
			np_say "A newer compute container is marked for download. Run: nextpyp fetch-containers"
		fi
	fi
}

np_fetch_status_bind() { # containers directory
	local dir=$1 path
	[ -n "$dir" ] || return 0
	path=$dir/fetch-status.json
	[ -f "$path" ] || return 0
	printf '%s\n' "$path:$path:ro"
}

np_doctor_fetch_status() {
	local path mode state
	np_load_paths
	path=$(np_fetch_status_path)
	[ -f "$path" ] || return 0
	np_fetch_heal_verified
	mode=$(stat -c '%a' -- "$path" 2>/dev/null || true)
	case "${mode: -1}" in
		2 | 3 | 6 | 7)
			np_problem "$path is writable by others (mode $mode)."
			np_say "Restrict it with: chmod 0444 $path"
			return 1
			;;
	esac
	state=$(np_json_field "$path" state)
	case "$state" in
		failed)
			np_problem "The container download failed."
			np_say "error: $(np_json_field "$path" error)"
			return 1
			;;
		downloading | verifying)
			np_say "container download: $state"
			;;
		verified)
			np_say "container download: verified"
			;;
	esac
	return 0
}

# The website reads sharedExec/maintenance. Bind the host flag over that path
# read-only so the service account can see it and cannot change it.
# Prints the bind spec, or nothing when there is no flag or no separate folder.
np_maintenance_bind() { # shared-exec directory
	local dest=$1
	[ -f "$NP_HERE/maintenance" ] || return 0
	[ -n "$dest" ] || return 0
	[ "$dest" = "$NP_HERE" ] && return 0
	printf '%s\n' "$NP_HERE/maintenance:$dest/maintenance:ro"
}

np_maintenance_show() {
	local file=$NP_HERE/maintenance
	if [ -f "$file" ]; then
		np_say "Maintenance is on:"
		cat "$file"
		return 0
	fi
	np_say "Maintenance is off."
}

# prune --when-idle is also allowed for the service account: the website asks
# the host-processor to run it when the last older-container job finishes.
np_require_prune_actor() { # opt
	local me service owner group
	if [ "$1" != "--when-idle" ]; then
		np_require_owner
		return $?
	fi
	owner=$(np_installed_get owner)
	[ -n "$owner" ] || return 0
	me=$(np_user_name)
	[ "$me" = "$owner" ] && return 0
	[ "$me" = "root" ] && return 0
	group=$(np_installed_get adminGroup)
	if np_actor_in_group "$me" "$group"; then
		return 0
	fi
	service=$(np_service_account_named || true)
	if [ -n "$service" ] && [ "$me" = "$service" ]; then
		return 0
	fi
	np_require_owner
}

np_prune() { # --force | --when-idle | ""
	local opt=$1
	np_load_paths
	np_require_prune_actor "$opt"
	local cur old live_target f base forced=0
	if [ "$opt" = "--force" ]; then
		forced=1
	fi
	cur=$(np_installed_get version)
	old=$(np_installed_get previousVersion)
	live_target=$(readlink "$NP_CONTAINERS/pyp.sif" 2>/dev/null || true)
	if [ "$opt" = "--when-idle" ]; then
		local idle_count
		np_slurm_job_count
		idle_count=$NP_JOB_COUNT
		if [ "$idle_count" = "unknown" ]; then
			np_warn "cannot query jobs, so this install is treated as not idle. Nothing was deleted."
			np_say "Run nextpyp prune --force to delete the previous container anyway (NFS clients can then see ESTALE)."
			return 0
		fi
		if [ "$idle_count" != "0" ]; then
			np_say "$idle_count jobs are still active. Nothing was deleted."
			return 0
		fi
		opt="--force"
		np_say "No active jobs. Removing the previous container."
	fi
	for f in "$NP_CONTAINERS"/pyp-*.sif; do
		[ -f "$f" ] || continue
		base=$(basename "$f")
		if [ "$base" = "$live_target" ] || [ "$base" = "pyp-$cur.sif" ]; then
			continue
		fi
		if [ "$base" != "pyp-$old.sif" ]; then
			np_say "not managed by this install; left in place: $base"
			continue
		fi
		if [ "$opt" = "--force" ]; then
			if [ "$forced" = 1 ]; then
				np_warn "deleting $base while a job might still have it open. On NFS that job can fail with ESTALE."
			fi
			if [ ! -w "$NP_CONTAINERS" ]; then
				np_warn "Cannot delete $base: $NP_CONTAINERS is not writable by $(np_user_name)."
				np_say "Run nextpyp prune --when-idle as the administrator, or set PYP_PRUNE_TIMER=true before installing."
				continue
			fi
			if rm -f "$f"; then
				np_say "deleted $base"
			else
				np_warn "Could not delete $base."
				np_say "Run nextpyp prune --when-idle as the administrator, or set PYP_PRUNE_TIMER=true before installing."
			fi
		else
			np_say "previous container kept: $base"
			np_say "Delete it with: nextpyp prune --force"
		fi
	done
}

np_backup_db() { # dest-dir or empty
	np_load_paths
	np_require_owner
	local dest=${1:-$NP_LOCAL/db.manual-$(date -u +%Y%m%dT%H%M%SZ)}
	[ -d "$NP_LOCAL/db" ] || np_fail "$NP_PREFLIGHT" \
		"No database directory." \
		"Expected $NP_LOCAL/db." \
		"Check localDir in the configuration."
	np_say "Copying the database to $dest"
	np_copy_as_owner "$NP_LOCAL/db" "$dest" || np_fail "$NP_PREFLIGHT" \
		"The database copy failed." \
		"The files in $NP_LOCAL/db belong to $(stat -c '%U' "$NP_LOCAL/db" 2>/dev/null || echo another account)." \
		"Re-run with sudo so the copy can switch to that account."
	np_say "Database copy: $dest"
}

np_version_cmd() {
	np_load_paths
	local v
	v=$(np_installed_get version)
	if [ -n "$v" ]; then
		np_say "$v"
	else
		np_say "unknown (no installed.toml)"
	fi
}

# The published list ends with the newest version number. The word latest in
# that file is the name of the rolling directory, not a version.
np_latest_from_versions() { # versions, one per line
	awk '$0 != "latest" { v=$0 } END { if (v != "") print v }'
}

np_fetch_version_info() { # url, destination
	local url=$1 dest=$2 rc=0
	np_require_https "$url"
	if [ -n "${NP_WGET:-}" ] || command -v wget >/dev/null 2>&1; then
		"${NP_WGET:-wget}" -q --timeout=20 --tries=2 -O "$dest" "$url" || rc=$?
	elif command -v curl >/dev/null 2>&1; then
		curl -fsSL --connect-timeout 20 --max-time 20 -o "$dest" "$url" || rc=$?
	else
		rm -f "$dest"
		np_fail "$NP_PREFLIGHT" \
			"Neither wget nor curl is installed." \
			"The version list is downloaded with one of them." \
			"Install wget, then re-run: nextpyp latest"
	fi
	if [ "$rc" != 0 ]; then
		rm -f "$dest"
		np_fail "$NP_DOWNLOAD" \
			"Could not download the version list." \
			"The address is $url." \
			"Check the network, then re-run: nextpyp latest"
	fi
}

np_print_latest() {
	local file tmp="" url versions latest
	if [ -n "${NP_VERSION_INFO:-}" ]; then
		file=$NP_VERSION_INFO
	elif [ -n "${PYP_DIST:-}" ] && [ -f "$PYP_DIST/version-info.js" ]; then
		file=$PYP_DIST/version-info.js
	else
		url=${NP_VERSION_INFO_URL:-https://nextpyp.app/files/pyp/version-info.js}
		if [ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] && [ -w "$NP_HERE" ]; then
			tmp=$(mktemp "$NP_HERE/.version-info.XXXXXX")
		else
			tmp=$(mktemp)
		fi
		file=$tmp
		np_fetch_version_info "$url" "$file"
	fi
	if ! versions=$(np_parse_version_info "$file"); then
		rm -f "$tmp"
		np_fail "$NP_VERIFY" \
			"The version list was not used." \
			"version-info.js is not a list of version numbers." \
			"The file is never executed."
	fi
	rm -f "$tmp"
	latest=$(printf '%s\n' "$versions" | np_latest_from_versions)
	if [ -z "$latest" ]; then
		np_fail "$NP_VERIFY" \
			"The version list has no version number." \
			"It names no release, or only the latest directory." \
			"Check https://nextpyp.app/files/pyp/version-info.js"
	fi
	np_say "$latest"
}

# 0 when the lock must be a directory. flock is skipped when it is missing and on NFS,
# where a lock on a file does not keep a second machine out. NP_LOCK_MKDIR=1 forces it.
np_lock_mkdir_mode() {
	local fstype
	[ "${NP_LOCK_MKDIR:-}" = 1 ] && return 0
	command -v flock >/dev/null 2>&1 || return 0
	if [ -n "${NP_LOCK_FSTYPE:-}" ]; then
		fstype=$NP_LOCK_FSTYPE
	elif command -v findmnt >/dev/null 2>&1; then
		fstype=$(findmnt -T "${NP_HERE:-.}" -no FSTYPE 2>/dev/null || true)
	fi
	case "$fstype" in
		nfs | nfs4 | nfs3) return 0 ;;
	esac
	return 1
}

np_lock_busy() { # pid, what is held, how to remove it
	np_fail "$NP_REFUSED" \
		"Another install is in progress (pid ${1:-unknown})." \
		"It holds $2." \
		"Wait for it to finish. If nothing is running, remove $3 and retry."
}

np_lock_mkdir() { # lock path
	local lock=$1 dir=$1.d pid
	if mkdir "$dir" 2>/dev/null; then
		printf '%s\n' "${BASHPID:-$$}" > "$dir/pid"
		NP_LOCK_HELD=1
		return 0
	fi
	pid=$(head -n 1 "$dir/pid" 2>/dev/null || true)
	if [ -n "$pid" ] && ! kill -0 "$pid" 2>/dev/null; then
		rm -rf "$dir"
		if mkdir "$dir" 2>/dev/null; then
			printf '%s\n' "${BASHPID:-$$}" > "$dir/pid"
			NP_LOCK_HELD=1
			return 0
		fi
		pid=$(head -n 1 "$dir/pid" 2>/dev/null || true)
	fi
	np_lock_busy "$pid" "$dir" "$dir"
}

# One upgrade or install at a time. The lock is released when this process exits.
# The holder records its pid. A second run names that pid.
np_lock() {
	local lock=$NP_HERE/.install.lock pid
	[ "${NP_LOCK_HELD:-}" = 1 ] && return 0
	if np_lock_mkdir_mode; then
		np_lock_mkdir "$lock"
		return 0
	fi
	: >> "$lock"
	# Open without truncating, so a holder that already wrote its pid is still readable.
	exec 8<>"$lock"
	if ! flock -n 8; then
		pid=$(head -n 1 "$lock" 2>/dev/null || true)
		np_lock_busy "$pid" "$lock" "$lock"
	fi
	printf '%s\n' "${BASHPID:-$$}" > "$lock"
	NP_LOCK_HELD=1
}

# logs/ is mode 0750 so other accounts cannot read transcripts or the website log.
np_restrict_logs() { # directory
	mkdir -p "$1" 2>/dev/null || return 0
	chmod 0750 "$1" 2>/dev/null || np_warn "Could not restrict $1 to mode 0750."
}

# Show one website log. The default is the last 200 lines of micromon.
# init, superd, micromon, hostprocessor, and slurm select a file. -f follows it.
# NP_TAIL replaces tail in tests.
np_logs() {
	local follow=0 name=micromon arg path tail
	np_load_paths
	if [ ! -d "${NP_LOCAL:-}/logs" ]; then
		echo "ERROR: No log directory at ${NP_LOCAL:-}/logs" >&2
		return 1
	fi
	while [ $# -gt 0 ]; do
		arg=$1
		case "$arg" in
			-f | --follow) follow=1 ;;
			init | superd | micromon | hostprocessor | slurm) name=$arg ;;
			*)
				echo "Usage: nextpyp logs [init | superd | micromon | hostprocessor | slurm] [-f]" >&2
				return 2
				;;
		esac
		shift
	done
	case "$name" in
		init) path=$NP_LOCAL/logs/init.log ;;
		*) path=$NP_LOCAL/logs/$name ;;
	esac
	np_say "Logs: $path"
	tail=${NP_TAIL:-tail}
	if [ ! -f "$path" ]; then
		echo "ERROR: No log at $path" >&2
		np_logs_journal "$follow"
		# The default command still reports the journal when the website log
		# has not been created yet. A named log that is missing is an error.
		if [ "$name" = "micromon" ] && [ "$follow" = 0 ]; then
			return 0
		fi
		return 1
	fi
	if [ "$follow" = 1 ]; then
		exec "$tail" -n 200 -f -- "$path"
	fi
	"$tail" -n 200 -- "$path"
	np_logs_journal 0
}

# The last journal lines, when this command is root and it is not following a file.
np_logs_journal() { # follow flag
	[ "$1" = 0 ] || return 0
	[ "$(np_euid)" = 0 ] || return 0
	np_say "systemd:"
	if [ -n "${NP_JOURNALCTL:-}" ]; then
		"$NP_JOURNALCTL" -u nextPYP -n 20 --no-pager || true
	elif command -v journalctl >/dev/null 2>&1; then
		journalctl -u nextPYP -n 20 --no-pager || true
	fi
}

np_logs_private() { # directory
	local mode last
	[ -d "$1" ] || return 0
	mode=$(stat -c '%a' -- "$1" 2>/dev/null || true)
	last=${mode: -1}
	case "$last" in
		0) return 0 ;;
	esac
	np_problem "$1 is readable by everyone (mode $mode)."
	np_say "Restrict it with: chmod 0750 $1"
	return 1
}

# Keep the 20 newest transcript files. Older files in this directory are removed.
np_trim_transcripts() { # directory
	local dir=$1 file n=0
	[ -d "$dir" ] || return 0
	while IFS= read -r file; do
		[ -n "$file" ] || continue
		n=$((n + 1))
		if [ "$n" -gt 20 ]; then
			rm -f -- "$file"
		fi
	done < <(find "$dir" -maxdepth 1 -type f -printf '%T@ %p\n' | sort -nr | sed 's/^[^ ]* //')
}

np_begin_transcript() { # command name
	local dir=$NP_HERE/logs
	np_restrict_logs "$dir" || return 0
	NP_TRANSCRIPT=$dir/$1-$(date -u +%Y%m%dT%H%M%SZ).log
	touch "$NP_TRANSCRIPT" || return 0
	np_trim_transcripts "$dir"
	exec > >(np_redact_proxy | tee -a "$NP_TRANSCRIPT") 2>&1
	np_say "Transcript: $NP_TRANSCRIPT"
}

np_maintenance_age() {
	[ -f "$NP_HERE/maintenance" ] || return 0
	local now mtime
	now=$(date +%s)
	mtime=$(stat -c %Y "$NP_HERE/maintenance")
	if [ $((now - mtime)) -gt 3600 ]; then
		np_problem "The maintenance flag is older than an hour. Clear it with: nextpyp maintenance off"
		return 1
	fi
	np_say "Maintenance is on."
	return 0
}

# 0 when every entry is loopback, or the list is empty (the default).
np_proxy_list_is_loopback() {
	local raw=$1 token
	[ -z "$raw" ] && return 0
	raw=$(printf '%s' "$raw" | tr -d '[]"'"'"' ')
	local IFS=','
	for token in $raw; do
		case "$token" in
			"" | 127.0.0.1 | ::1 | localhost) ;;
			*) return 1 ;;
		esac
	done
	return 0
}

# Host the website should bind. Reverse-proxy login stays on loopback unless
# PYP_TRUSTED_PROXIES names the proxy. PYP_REMOTE=true is refused in that default.
np_resolve_web_host() {
	local auth=${PYP_AUTH:-} host=${PYP_HOST:-127.0.0.1} proxies=${PYP_TRUSTED_PROXIES:-}
	if [ "$auth" != "reverse-proxy" ]; then
		printf '%s\n' "$host"
		return 0
	fi
	if np_proxy_list_is_loopback "$proxies"; then
		if [ "${PYP_REMOTE:-}" = "true" ]; then
			np_fail "$NP_REFUSED" \
				"Remote access is refused while reverse-proxy login trusts only this machine." \
				"PYP_REMOTE=true would expose the website, and the user header is trusted from loopback only." \
				"Set PYP_TRUSTED_PROXIES to the proxy address, or do not set PYP_REMOTE."
		fi
		case "$host" in
			127.0.0.1 | ::1 | localhost) ;;
			*)
				np_warn "Reverse-proxy login with the default trusted list binds 127.0.0.1, not $host."
				;;
		esac
		printf '%s\n' "127.0.0.1"
		return 0
	fi
	printf '%s\n' "$host"
}

# A hostname or IPv4 address. Rejects URLs, spaces, and anything curl could treat as extra syntax.
np_valid_probe_host() {
	case "$1" in
		"" | -* | *[!A-Za-z0-9.-]* | *. | .* ) return 1 ;;
	esac
	return 0
}

np_valid_probe_port() {
	case "$1" in
		"" | *[!0-9]* ) return 1 ;;
	esac
	[ "$1" -ge 1 ] && [ "$1" -le 65535 ]
}

# Ask the website with the user header and print only the HTTP status. NP_CURL replaces curl in tests.
np_auth_probe() { # host, port, header
	local host=$1 port=$2 header=$3 url code
	if ! np_valid_probe_host "$host"; then
		np_say "Probe skipped: host is not usable."
		return 2
	fi
	if ! np_valid_probe_port "$port"; then
		np_say "Probe skipped: port is not usable."
		return 2
	fi
	url="http://${host}:${port}/"
	np_say "Probe: curl -sS -H \"${header}: test\" $url"
	code=""
	if [ -n "${NP_CURL:-}" ]; then
		code=$("$NP_CURL" "$url") || code=""
	elif ! command -v curl >/dev/null 2>&1; then
		np_say "Probe result: curl is not installed."
		return 2
	else
		code=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 -H "${header}: test" "$url" 2>/dev/null) || code=""
	fi
	case "$code" in
		[1-9][0-9][0-9])
			np_say "Probe result: HTTP $code from $url"
			return 0
			;;
		*)
			np_say "Probe result: no answer from $url"
			return 1
			;;
	esac
}

# Keys the configuration schema marks as secret, plus any password, secret, or token key.
# A length setting is not a secret value. The last name after a dot is checked too.
NP_SECRET_KEYS="sendmail smtpPassword http_proxy https_proxy HTTP_PROXY HTTPS_PROXY"

np_config_key_is_secret() {
	local key=$1 leaf
	case "$key" in
		*[Ll]ength) return 1 ;;
	esac
	leaf=${key##*.}
	case " $NP_SECRET_KEYS " in
		*" $key "* | *" $leaf "*) return 0 ;;
	esac
	case "$leaf" in
		*[Pp]assword* | *[Ss]ecret* | *[Tt]oken*) return 0 ;;
	esac
	return 1
}

np_config_has_secret() { # file
	local line key
	[ -f "$1" ] || return 1
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | \#*) continue ;;
		esac
		key=${line%%=*}
		key=${key//[[:space:]]/}
		np_config_key_is_secret "$key" && return 0
	done < "$1"
	return 1
}

np_config_world_readable() { # file
	local mode last
	mode=$(stat -c '%a' -- "$1" 2>/dev/null || true)
	last=${mode: -1}
	case "$last" in
		4 | 5 | 6 | 7) return 0 ;;
	esac
	return 1
}

# One writer at a time. The lock file sits next to config.toml. Descriptor 7 is only this lock.
np_config_lock() { # config path
	local dir lock
	dir=$(dirname -- "$1")
	lock=$dir/.config.lock
	mkdir -p "$dir"
	exec 7>"$lock"
	if command -v flock >/dev/null 2>&1; then
		if ! flock -n 7; then
			np_fail "$NP_REFUSED" \
				"Another config edit is in progress." \
				"It holds $lock." \
				"Wait for it to finish. If nothing is editing the file, remove $lock and retry."
		fi
	elif ! mkdir "$lock.d" 2>/dev/null; then
		np_fail "$NP_REFUSED" \
			"Another config edit is in progress." \
			"flock is not installed, and $lock.d already exists." \
			"Wait for it to finish, then remove $lock.d if nothing is editing the file."
	fi
	NP_CONFIG_LOCK=1
}

# A backup keeps the live file's owner and mode. Only the five newest are kept.
np_backup_config() { # config.toml path
	local src=$1 dir stamp dest mode
	local -a old=()
	local i
	[ -f "$src" ] || return 0
	dir=$(dirname -- "$src")
	stamp=$(date -u +%Y%m%dT%H%M%S%N)
	dest=$dir/config.toml.bak-$stamp
	cp -a -- "$src" "$dest"
	mode=$(stat -c '%a' -- "$src")
	chmod "$mode" -- "$dest" 2>/dev/null || np_warn "Could not match the mode of $src on $dest."
	while IFS= read -r i; do
		[ -n "$i" ] && old+=("$i")
	done < <(ls -1t -- "$dir"/config.toml.bak-* 2>/dev/null || true)
	if [ "${#old[@]}" -gt 5 ]; then
		for ((i = 5; i < ${#old[@]}; i++)); do
			rm -f -- "${old[$i]}"
		done
	fi
	np_say "Saved a config backup at $dest (mode $mode)."
}

# A backup that is more open than the live file would expose a secret the live file hides.
np_config_backup_mode() { # config.toml path
	local config=$1 mode bak bmode problem=0
	[ -f "$config" ] || return 0
	mode=$(stat -c '%a' -- "$config")
	for bak in "$(dirname -- "$config")"/config.toml.bak-*; do
		[ -f "$bak" ] || continue
		bmode=$(stat -c '%a' -- "$bak")
		if [ "$bmode" != "$mode" ]; then
			np_problem "$bak is mode $bmode, but $config is mode $mode."
			np_say "Match it with: chmod $mode $bak"
			problem=1
		fi
	done
	return "$problem"
}

# Save one non-secret setting for later. The file records who saved it and when.
# A secret key is refused, so the value is never written here.
np_pending_config_put() { # key, value
	local key=$1 value=$2 dir file user when tmp line
	np_load_paths
	if np_config_key_is_secret "$key"; then
		np_fail "$NP_REFUSED" \
			"A secret cannot be saved in the pending configuration." \
			"The key is $key." \
			"Set it with: nextpyp config set $key"
	fi
	case "$value" in
		*'"'* | *$'\n'*)
			np_fail "$NP_USAGE" \
				"That value cannot be saved in the pending configuration." \
				"It contains a quote or a newline." \
				"Choose a plain value."
			;;
	esac
	dir=${NP_LOCAL:-$NP_HERE}/pending
	mkdir -p "$dir"
	chmod 0755 "$dir" 2>/dev/null || true
	file=$dir/config.toml
	user=$(np_user_name)
	when=$(np_utc)
	tmp=$(mktemp "$dir/.config.XXXXXX")
	printf '# user = %s\n# time = %s\n' "$user" "$when" > "$tmp"
	if [ -f "$file" ]; then
		while IFS= read -r line || [ -n "$line" ]; do
			case "$line" in
				"# user ="* | "# time ="*) continue ;;
				"$key ="* | "$key="*) continue ;;
			esac
			printf '%s\n' "$line" >> "$tmp"
		done < "$file"
	fi
	printf '%s = "%s"\n' "$key" "$value" >> "$tmp"
	mv -f "$tmp" "$file"
	chmod 0644 "$file"
	np_say "Saved $key in $file for $user at $when."
}

# A saved pending edit is stale once config.toml is newer.
np_pending_config_warn() {
	local pending config pending_mtime config_mtime
	np_load_paths
	pending=${NP_LOCAL:-}/pending/config.toml
	config=$(np_config_file)
	[ -f "$pending" ] || return 0
	if np_config_has_secret "$pending"; then
		np_problem "The pending configuration contains a secret."
		np_say "Remove that key from $pending and set it with: nextpyp config set"
		return 1
	fi
	[ -f "$config" ] || return 0
	pending_mtime=$(stat -c %Y -- "$pending")
	config_mtime=$(stat -c %Y -- "$config")
	if [ "$pending_mtime" -lt "$config_mtime" ]; then
		np_problem "Pending configuration is older than $config."
		np_say "config.toml was changed after $pending was saved."
		np_say "Review that pending file before applying it."
		return 1
	fi
	return 0
}

# Read key = value lines into an associative array. Comments and section headers are skipped.
np_config_load_map() { # nameref, file
	local -n _map=$1
	local line key value
	[ -f "$2" ] || return 0
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | \#* | *\[*) continue ;;
			*=*) ;;
			*) continue ;;
		esac
		key=${line%%=*}
		key=${key//[[:space:]]/}
		value=${line#*=}
		value=$(printf '%s' "$value" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//")
		_map[$key]=$value
	done < "$2"
}

# Compare two configuration files. Secret values are not printed.
# Defaults are the live config.toml and local/pending/config.toml.
np_config_diff() { # left, right
	local left=${1:-} right=${2:-} k lv rv in_left in_right changed=0
	local -A leftv=() rightv=() seen=()
	np_load_paths
	if [ -z "$left" ]; then
		left=$(np_config_file)
	fi
	if [ -z "$right" ]; then
		right=${NP_LOCAL:-}/pending/config.toml
	fi
	if [ ! -f "$left" ] || [ ! -f "$right" ]; then
		np_say "No configuration difference to show."
		return 0
	fi
	np_config_load_map leftv "$left"
	np_config_load_map rightv "$right"
	if [ "${#leftv[@]}" -eq 0 ] && [ "${#rightv[@]}" -eq 0 ]; then
		np_say "No configuration differences."
		return 0
	fi
	for k in "${!leftv[@]}" "${!rightv[@]}"; do
		seen[$k]=1
	done
	while IFS= read -r k || [ -n "$k" ]; do
		[ -n "$k" ] || continue
		in_left=0
		in_right=0
		[[ -v leftv[$k] ]] && in_left=1
		[[ -v rightv[$k] ]] && in_right=1
		if [ "$in_left" = 1 ] && [ "$in_right" = 1 ] && [ "${leftv[$k]}" = "${rightv[$k]}" ]; then
			continue
		fi
		changed=1
		if np_config_key_is_secret "$k"; then
			np_say "$k changed (value hidden)"
			continue
		fi
		if [ "$in_left" = 0 ]; then
			np_say "$k added: \"${rightv[$k]}\""
		elif [ "$in_right" = 0 ]; then
			np_say "$k removed: \"${leftv[$k]}\""
		else
			np_say "$k: \"${leftv[$k]}\" -> \"${rightv[$k]}\""
		fi
	done < <(printf '%s\n' "${!seen[@]}" | LC_ALL=C sort)
	if [ "$changed" = 0 ]; then
		np_say "No configuration differences."
	fi
	return 0
}

# Warn when a secret sits in a world-readable config, and print the restriction step.
np_config_secret_mode() { # config path
	local file=$1 group line
	[ -f "$file" ] || return 0
	np_config_has_secret "$file" || return 0
	np_config_world_readable "$file" || return 0
	group=${PYP_GROUP:-}
	if [ -z "$group" ] && [ -n "${NP_HERE:-}" ] && [ -f "$NP_HERE/install.env" ]; then
		while IFS= read -r line || [ -n "$line" ]; do
			case "$line" in
				PYP_GROUP=*) group=${line#PYP_GROUP=} ;;
			esac
		done < "$NP_HERE/install.env"
	fi
	if ! np_valid_account "${group:-}"; then
		group=$(stat -c '%G' -- "$file" 2>/dev/null || true)
	fi
	np_problem "$file contains a secret and is readable by everyone."
	np_say "Restrict it to the service group:"
	if np_valid_account "${group:-}"; then
		np_say "  chgrp $group -- $file"
	fi
	np_say "  chmod 640 -- $file"
	return 1
}

# 0 when reverse-proxy login has no trustedProxies line. An empty list and a
# missing key both mean loopback, but only a missing key is an old config.
np_trusted_proxies_missing() { # config path, or the install config
	local config=${1:-}
	[ -n "$config" ] || config=$(np_config_file 2>/dev/null || true)
	[ -n "$config" ] && [ -f "$config" ] || return 1
	[ "$(np_toml_get "$config" auth)" = "reverse-proxy" ] || return 1
	grep -qE '^[[:space:]]*trustedProxies[[:space:]]*=' "$config" && return 1
	return 0
}

# Prints the login failure an old config hits, and returns 1 when it printed.
np_warn_missing_trusted_proxies() { # config path, or the install config
	np_trusted_proxies_missing "${1:-}" || return 0
	local config=${1:-}
	[ -n "$config" ] || config=$(np_config_file)
	np_warn "$config has no web.trustedProxies."
	np_say "Older configs omit that entry. The website then trusts a user header only from 127.0.0.1 and ::1."
	np_say "A reverse-proxy login says: Not authenticated, access denied."
	np_say "Add the proxy address to web.trustedProxies in $config, then restart nextPYP."
	return 1
}

# Reverse-proxy login trusts the user header only from listed peers.
np_doctor_auth() {
	local config auth proxies host port header
	config=$(np_config_file)
	[ -f "$config" ] || return 0
	auth=$(np_toml_get "$config" auth)
	[ "$auth" = "reverse-proxy" ] || return 0
	np_warn_missing_trusted_proxies "$config" || true
	proxies=$(np_toml_get "$config" trustedProxies)
	host=$(np_toml_get "$config" host)
	port=$(np_toml_get "$config" port)
	header=$(np_toml_get "$config" authHeader)
	[ -n "$port" ] || port=8080
	case "$header" in
		"" | *[!A-Za-z0-9-]* ) header=X-userid ;;
	esac
	np_say "The /pyp path uses a token. The proxy must forward it without a login page."
	np_say "Drop a client-supplied $header before the proxy sets that header."
	if np_proxy_list_is_loopback "$proxies"; then
		np_warn "Reverse-proxy login trusts the user header only from 127.0.0.1 and ::1."
		np_say "A header from any other address is ignored."
		np_say "Set web.trustedProxies in $config to the proxy address."
		case "$host" in
			"" | 127.0.0.1 | ::1 | localhost) ;;
			*)
				np_warn "web.host is $host, but this list only allows a loopback bind."
				if np_auth_probe "$host" "$port" "$header"; then
					np_warn "The website answers on $host, which is outside the trusted list."
					np_say "A user header from that address is ignored. Set web.trustedProxies to the proxy, or bind the website to 127.0.0.1."
				fi
				np_auth_probe 127.0.0.1 "$port" "$header" || true
				;;
		esac
		return 0
	fi
	np_say "reverse-proxy trusted peers: $proxies"
}

# NP_SIZE_SAMPLES ("10 40") replaces the two size reads in tests. The index is an argument
# because the read runs in a command substitution.
np_sample_size() { # path, index
	if [ -n "${NP_SIZE_SAMPLES:-}" ]; then
		local -a samples
		local i=$2
		# shellcheck disable=SC2086
		samples=($NP_SIZE_SAMPLES)
		printf '%s' "${samples[$i]:-0}"
		return 0
	fi
	local out rc=0
	out=$(np_fs_run "$1" stat -c '%s' -- "$1") || rc=$?
	if [ "$rc" = 0 ]; then
		printf '%s' "$out"
	else
		printf '0'
	fi
}

# A regular pyp.sif whose size changes is an interrupted wget -O, not a finished container.
np_container_write_probe() { # path
	local a b
	[ -f "$1" ] && [ ! -L "$1" ] || return 0
	a=$(np_sample_size "$1" 0)
	# Keep the same default in the guard and in sleep (empty used to break sleep).
	if [ "${NP_WRITE_PROBE_SEC:-1}" != 0 ]; then
		sleep "${NP_WRITE_PROBE_SEC:-1}"
	fi
	b=$(np_sample_size "$1" 1)
	if [ "$a" != "$b" ]; then
		np_warn "$1 is still being written (size changed from $a to $b bytes)."
		np_say "An old wget -O truncates the live container while jobs are using it."
		np_say "Stop that download, then run nextpyp upgrade so pyp.sif is a symlink again."
		return 1
	fi
	if [ "$a" = 0 ]; then
		np_warn "$1 is empty. A download was interrupted before it wrote any bytes."
		np_say "Delete it and run nextpyp upgrade."
		return 1
	fi
	return 0
}

# Compare a regular container with SHA256SUMS when one is present. Large files are not hashed here.
np_container_manifest_mismatch() { # path
	local file=$1 sums name expected size hash
	[ -f "$file" ] && [ ! -L "$file" ] || return 0
	name=$(basename -- "$file")
	for sums in "$NP_HERE/SHA256SUMS" "$NP_CONTAINERS/SHA256SUMS"; do
		[ -f "$sums" ] || continue
		expected=$(awk -v n="$name" '$2 == n { print $1; exit }' "$sums")
		[ -n "$expected" ] || continue
		size=$(stat -c '%s' -- "$file" 2>/dev/null || echo 0)
		if [ "$size" -gt 67108864 ]; then
			np_warn "$file is a regular file and $sums lists it, but it is too large to hash in doctor."
			np_say "Run nextpyp upgrade so the container is verified and becomes a symlink."
			return 1
		fi
		hash=$(np_sha256_file "$file")
		if [ "$hash" != "$expected" ]; then
			np_warn "$file does not match the manifest."
			np_say "Expected $expected, got $hash."
			np_say "A partial download replaced the container. Run nextpyp upgrade."
			return 1
		fi
		return 0
	done
	return 0
}

# 0 when ln -s works in this directory. NP_SYMLINKS=0 forces the plain-file layout in tests.
np_symlinks_work() { # directory
	local probe
	if [ "${NP_SYMLINKS:-}" = 0 ]; then
		return 1
	fi
	if [ "${NP_SYMLINKS:-}" = 1 ]; then
		return 0
	fi
	[ -d "$1" ] || return 0
	np_as_dir_owner "$1" test -w "$1" || return 0
	probe=$1/.symlink-probe-$$
	np_as_dir_owner "$1" rm -f "$probe"
	if np_as_dir_owner "$1" ln -s "probe-target" "$probe" 2>/dev/null && [ -L "$probe" ]; then
		np_as_dir_owner "$1" rm -f "$probe"
		return 0
	fi
	np_as_dir_owner "$1" rm -f "$probe"
	return 1
}

# Account that can rename a file in this directory. A directory owned by someone
# other than root uses that account. A root-owned directory on a root_squash
# export still says root, and a file root creates there is owned by nobody, so
# the administrator (SUDO_USER or PYP_ADMIN) is used instead. NP_DIR_OWNER and
# NP_SQUASH_PROBE replace the lookup in tests.
np_dir_writer() { # directory
	local dir=$1 probe owner created
	if [ -n "${NP_DIR_OWNER+x}" ]; then
		printf '%s' "$NP_DIR_OWNER"
		return 0
	fi
	if [ -n "${NP_STAT_OWNER+x}" ]; then
		owner=$NP_STAT_OWNER
	elif [ -d "$dir" ]; then
		owner=$(stat -c '%U' "$dir" 2>/dev/null || true)
	fi
	case "$owner" in
		"" | root | nobody | nfsnobody) ;;
		*)
			printf '%s' "$owner"
			return 0
			;;
	esac
	if [ -n "${NP_SQUASH_PROBE+x}" ]; then
		created=$NP_SQUASH_PROBE
	else
		probe=$dir/.np-write-probe.$$
		if : > "$probe" 2>/dev/null; then
			created=$(stat -c '%U' "$probe" 2>/dev/null || true)
			rm -f "$probe" 2>/dev/null || true
		else
			created=denied
		fi
	fi
	case "$created" in
		denied | nobody | nfsnobody)
			printf '%s' "${SUDO_USER:-${PYP_ADMIN:-}}"
			;;
		*)
			printf '%s' root
			;;
	esac
}

# Root on a root_squash export cannot rename files in a folder it does not own.
# The download already ran as that owner. Publishing the container must too.
np_as_dir_owner() { # directory, command...
	local dir=$1 owner
	shift
	if [ "$(np_euid)" = 0 ]; then
		owner=$(np_dir_writer "$dir")
		case "$owner" in
			"" | root) ;;
			*)
				np_sudo_cmd -u "$owner" -- "$@"
				return
				;;
		esac
	fi
	"$@"
}

# Point pyp.sif at a versioned container. Without symlinks, hardlink or copy a regular file.
np_retarget_container() { # basename, containers directory
	local base=$1 dir=$2 live=$2/pyp.sif
	if np_symlinks_work "$dir"; then
		np_as_dir_owner "$dir" ln -sfn "$base" "$dir/.pyp.sif.new" || return 1
		np_as_dir_owner "$dir" mv -f "$dir/.pyp.sif.new" "$live" || return 1
		np_as_dir_owner "$dir" rm -f "$dir/.no-symlinks"
		return 0
	fi
	: > "$dir/.no-symlinks"
	np_warn "This filesystem cannot make symlinks in $dir."
	np_say "pyp.sif will be a regular file. Running jobs are not pinned to a container version."
	np_as_dir_owner "$dir" rm -f "$live"
	if np_as_dir_owner "$dir" ln "$dir/$base" "$live" 2>/dev/null; then
		np_say "pyp.sif is another name for $base."
		return 0
	fi
	np_as_dir_owner "$dir" cp -a --reflink=auto "$dir/$base" "$live" || return 1
	np_say "Copied $base to pyp.sif."
}

# Name jobs whose container path contains this file. Job rows are JOB, status, path, name.
np_jobs_holding_count() { # basename
	local line tag state path name n=0
	[ -n "${NP_JOB_LINES:-}" ] || {
		printf '0'
		return 0
	}
	while IFS= read -r line || [ -n "$line" ]; do
		[ -n "$line" ] || continue
		tag=${line%%$'\t'*}
		line=${line#*$'\t'}
		state=${line%%$'\t'*}
		line=${line#*$'\t'}
		path=${line%%$'\t'*}
		name=${line#*$'\t'}
		[ "$tag" = "JOB" ] || continue
		case "$path" in
			*"/$1" | "$1") n=$((n + 1)) ;;
		esac
	done <<EOF
$NP_JOB_LINES
EOF
	printf '%s' "$n"
}

np_jobs_holding() { # basename
	local line tag status path name
	[ -n "${NP_JOB_LINES:-}" ] || return 0
	while IFS=$'\t' read -r tag status path name || [ -n "$tag" ]; do
		[ "$tag" = "JOB" ] || continue
		case "$path" in
			*"$1"*) np_say "    held by ${name:-a job} ($status)" ;;
		esac
	done <<< "$NP_JOB_LINES"
}

# List versioned containers. More than the current and previous versions is a warning.
np_retention_report() {
	local f base count=0 cur old live role
	[ -d "${NP_CONTAINERS:-}" ] || return 0
	cur=$(np_installed_get version)
	old=$(np_installed_get previousVersion)
	live=$(readlink "$NP_CONTAINERS/pyp.sif" 2>/dev/null || true)
	for f in "$NP_CONTAINERS"/pyp-*.sif; do
		[ -f "$f" ] || continue
		count=$((count + 1))
	done
	[ "$count" -gt 0 ] || return 0
	if [ "$count" -gt 2 ] && [ "${NP_SKIP_JOB_QUERY:-}" != 1 ]; then
		np_slurm_job_count || true
	fi
	np_say "containers kept: $count"
	for f in "$NP_CONTAINERS"/pyp-*.sif; do
		[ -f "$f" ] || continue
		base=$(basename "$f")
		role="older"
		if [ "$base" = "$live" ] || [ "$base" = "pyp-$cur.sif" ]; then
			role="current"
		elif [ -n "$old" ] && [ "$base" = "pyp-$old.sif" ]; then
			role="previous"
		fi
		np_say "  $base ($role)"
		if [ "$role" != "current" ]; then
			local n word
			n=$(np_jobs_holding_count "$base")
			if [ "$n" = 1 ]; then
				word=job
			else
				word=jobs
			fi
			np_say "  $base retained: $n $word still using it"
			np_jobs_holding "$base"
		fi
	done
	if [ "$count" -gt 2 ]; then
		np_problem "More than two container versions are on disk."
		np_say "The current and previous versions are kept. Run nextpyp prune --when-idle after the jobs holding an older container have finished."
		return 1
	fi
	return 0
}

# Hourly prune timer. Written only when PYP_PRUNE_TIMER=true. The service runs
# nextpyp prune --when-idle, which deletes nothing while a job is using the file.
np_write_prune_timer() { # unit directory, nextpyp path, account
	local dir=$1 bin=$2 user=$3
	[ "${PYP_PRUNE_TIMER:-}" = "true" ] || return 0
	mkdir -p "$dir"
	{
		printf '%s\n' '[Unit]'
		printf '%s\n' 'Description=Remove the previous nextPYP container when no job holds it'
		printf '\n'
		printf '%s\n' '[Service]'
		printf '%s\n' 'Type=oneshot'
		if [ -n "$user" ] && [ "$user" != "root" ]; then
			printf 'User=%s\n' "$user"
		fi
		printf 'ExecStart=%s prune --when-idle\n' "$bin"
	} > "$dir/nextPYP-prune.service"
	cat > "$dir/nextPYP-prune.timer" << EOF
[Unit]
Description=Hourly removal of an idle previous nextPYP container

[Timer]
OnCalendar=hourly
Persistent=true

[Install]
WantedBy=timers.target
EOF
	chmod 0644 "$dir/nextPYP-prune.service" "$dir/nextPYP-prune.timer"
	np_say "Wrote the hourly prune timer in $dir."
}

# systemd does not inherit the shell. A missing file does not fail the unit.
np_unit_environment_file() { # install.env path
	printf 'EnvironmentFile=-%s\n' "$1"
}

# A finished download is containers/pyp.sif. --replace keeps that old file, so the
# unit must wait for this version's container instead of treating the old one as done.
# With no version, --replace writes no condition and the download always starts.
np_fetch_done_path() { # shared exec dir, version
	local execdir=$1 ver=$2
	if [ "${NP_FORCE:-}" = 1 ]; then
		if [ -n "$ver" ]; then
			printf '%s/containers/pyp-%s.sif' "$execdir" "$ver"
		fi
		return 0
	fi
	printf '%s/containers/pyp.sif' "$execdir"
}

# The container-download unit. A fresh install enables it only for a background fetch.
# ExecStart downloads. nextpyp fetch-status reads the same progress file.
np_write_fetch_unit() { # unit directory, nextpyp path, install.env, account, version
	local dir=$1 bin=$2 env=$3 user=$4 ver=${5:-} execdir done
	mkdir -p "$dir"
	execdir=$(sed -n 's/^PYP_SHARED_EXEC=//p' "$env" 2>/dev/null || true)
	{
		printf '%s\n' '[Unit]'
		printf '%s\n' 'Description=Download the nextPYP compute container'
		printf '%s\n' 'After=network-online.target'
		printf '%s\n' 'Wants=network-online.target'
		if [ -n "$execdir" ]; then
			done=$(np_fetch_done_path "$execdir" "$ver")
			if [ -n "$done" ]; then
				printf 'ConditionPathExists=!%s\n' "$done"
			fi
		fi
		printf '\n'
		printf '%s\n' '[Service]'
		printf '%s\n' 'Type=oneshot'
		printf '%s\n' 'Restart=on-failure'
		printf '%s\n' 'RestartSec=60'
		printf '%s\n' 'StartLimitBurst=20'
		printf '%s\n' 'TimeoutStartSec=infinity'
		np_unit_environment_file "$env"
		if [ -n "$user" ] && [ "$user" != "root" ]; then
			printf 'User=%s\n' "$user"
		fi
		printf 'ExecStart=%s fetch-containers\n' "$bin"
		printf '%s\n' '# Watch the same progress with: nextpyp fetch-status'
	} > "$dir/nextPYP-fetch.service"
	chmod 0644 "$dir/nextPYP-fetch.service"
}

# A package host keeps the packaged units and adds drop-ins. The website unit gets
# the install.env this install wrote and the service account chosen at configure.
# The fetch unit runs as the administrator so a root-squashed export still accepts
# the download, and stops once the compute container is in place.
# NP_UNIT_DROPIN_DIR replaces /etc/systemd/system in tests.
np_write_package_dropins() { # install.env, service account, download account, shared exec dir [version]
	local env=$1 user=$2 fetch_user=$3 execdir=$4 ver=${5:-} base=${NP_UNIT_DROPIN_DIR:-/etc/systemd/system} done
	mkdir -p "$base/nextPYP.service.d" "$base/nextPYP-fetch.service.d"
	{
		printf '%s\n' '# Written by nextpyp configure. The unit itself belongs to the nextpyp package.'
		printf '%s\n' '[Service]'
		printf 'User=%s\n' "$user"
		# First start loads the website container; cold hosts can exceed the default 90s.
		printf '%s\n' 'TimeoutStartSec=300'
		np_unit_environment_file "$env"
	} > "$base/nextPYP.service.d/install.conf"
	{
		printf '%s\n' '# Written by nextpyp configure. The unit itself belongs to the nextpyp package.'
		if [ -n "$execdir" ]; then
			[ -n "$ver" ] || ver=$(np_installed_get version 2>/dev/null || true)
			done=$(np_fetch_done_path "$execdir" "$ver")
			if [ -n "$done" ]; then
				printf '%s\n' '[Unit]'
				printf 'ConditionPathExists=!%s\n' "$done"
				printf '\n'
			fi
		fi
		printf '%s\n' '[Service]'
		if [ -n "$fetch_user" ] && [ "$fetch_user" != "root" ]; then
			printf 'User=%s\n' "$fetch_user"
		fi
		np_unit_environment_file "$env"
	} > "$base/nextPYP-fetch.service.d/install.conf"
	chmod 0644 "$base/nextPYP.service.d/install.conf" "$base/nextPYP-fetch.service.d/install.conf"
	np_say "Wrote $base/nextPYP.service.d/install.conf"
	np_say "Wrote $base/nextPYP-fetch.service.d/install.conf"
}

# nextPYP-prune.timer is the unit file name. nextPYP is nextPYP.service.
np_unit_file() { # unit name
	case "$1" in
		*.*) printf '%s' "$1" ;;
		*) printf '%s.service' "$1" ;;
	esac
}

# Report installed units. NP_SYSTEMCTL replaces systemctl so tests never touch the real one.
np_doctor_units() {
	local unit ctl state
	ctl=${NP_SYSTEMCTL:-}
	if [ -z "$ctl" ]; then
		command -v systemctl >/dev/null 2>&1 || return 0
		ctl=systemctl
	fi
	for unit in $NP_UNITS; do
		"$ctl" cat "$unit" >/dev/null 2>&1 || continue
		state=$("$ctl" is-active "$unit" 2>/dev/null || true)
		np_say "unit: $unit ${state:-unknown}"
	done
	for unit in $NP_USER_UNITS; do
		"$ctl" --user cat "$unit" >/dev/null 2>&1 || continue
		state=$("$ctl" --user is-active "$unit" 2>/dev/null || true)
		np_say "user unit: $unit ${state:-unknown}"
	done
}

# Stop and remove every unit in the shared list. Directories default to the system locations.
np_uninstall_units() { # system unit dir, user unit dir
	local sysdir=${1:-/lib/systemd/system} userdir=${2:-${HOME:-}/.config/systemd/user}
	local unit file ctl
	ctl=${NP_SYSTEMCTL:-systemctl}
	for unit in $NP_UNITS; do
		"$ctl" disable "$unit" >/dev/null 2>&1 || true
		"$ctl" stop "$unit" >/dev/null 2>&1 || true
		file=$(np_unit_file "$unit")
		if [ -f "$sysdir/$file" ]; then
			rm -f "$sysdir/$file"
			np_say "removed $sysdir/$file"
		fi
	done
	for unit in $NP_USER_UNITS; do
		"$ctl" --user disable "$unit" >/dev/null 2>&1 || true
		"$ctl" --user stop "$unit" >/dev/null 2>&1 || true
		file=$(np_unit_file "$unit")
		if [ -n "$userdir" ] && [ -f "$userdir/$file" ]; then
			rm -f "$userdir/$file"
			np_say "removed $userdir/$file"
		fi
	done
	"$ctl" daemon-reload >/dev/null 2>&1 || true
}

# 0 when the container layout is acceptable. A chosen plain file is not a failure.
np_report_container() {
	local live=$NP_CONTAINERS/pyp.sif target problem=0
	if [ -L "$live" ]; then
		target=$(readlink "$live")
		if [ -f "$NP_CONTAINERS/$target" ]; then
			np_say "container: $target"
		else
			np_problem "pyp.sif points at $target, which is missing."
			return 1
		fi
		return 0
	fi
	if [ -f "$live" ]; then
		if ! np_symlinks_work "$NP_CONTAINERS"; then
			np_say "container: plain file. This filesystem has no symlinks, so jobs are not pinned to a version."
			np_container_write_probe "$live" || problem=1
			np_container_manifest_mismatch "$live" || problem=1
			return "$problem"
		fi
		np_problem "pyp.sif is a regular file. Do not replace it with wget -O. Run nextpyp upgrade so it becomes a symlink."
		np_container_write_probe "$live" || true
		np_container_manifest_mismatch "$live" || true
		return 1
	fi
	# A background download has not written the file yet. That is not a failure.
	# A missing file with no download running is.
	if np_container_download_running; then
		np_warn "pyp.sif is missing from $NP_CONTAINERS."
		np_say "The container download is still running."
		return 0
	fi
	np_problem "pyp.sif is missing from $NP_CONTAINERS."
	return 1
}

# 0 while fetch-status.json says the compute container download is in progress,
# or a restage marker says the verified file is still the old one to replace.
np_container_download_running() {
	local path state ver
	path=$(np_fetch_status_path)
	if [ -f "$path" ]; then
		state=$(np_json_field "$path" state)
		case "$state" in
			downloading | verifying) return 0 ;;
		esac
	fi
	[ -n "${NP_CONTAINERS:-}" ] || return 1
	ver=$(np_installed_get version 2>/dev/null || true)
	[ -n "$ver" ] || ver=${NP_VERSION:-}
	[ -n "$ver" ] || return 1
	[ -f "$NP_CONTAINERS/.staging/$ver/pyp.sif.restage" ]
}

# Print the parsed configuration. NP_SUMMARY replaces the website container in tests.
# A secret that slips into the output is masked. Skipping the summary is not a failure.
np_doctor_summary() {
	local out config
	if [ -n "${NP_SUMMARY:-}" ]; then
		if ! out=$("$NP_SUMMARY" 2>&1); then
			np_problem "The configuration summary failed."
			printf '%s\n' "$out" | np_redact_proxy
			return 1
		fi
		printf '%s\n' "$out" | np_redact_proxy
		return 0
	fi
	if [ "${NP_DOCTOR_CLI:-}" != 1 ]; then
		np_say "config summary: skipped"
		return 0
	fi
	config=$(np_config_file)
	if [ ! -f "$NP_HERE/nextPYP.sif" ] || [ ! -f "$config" ] || ! command -v apptainer >/dev/null 2>&1; then
		np_say "config summary: skipped"
		return 0
	fi
	if ! out=$(apptainer exec --no-home --bind "$config:/var/micromon/config.toml" \
		"$NP_HERE/nextPYP.sif" java -Xmx64M -Djava.awt.headless=true \
		-Dlogback.configurationFile=logback-cli.xml @/opt/micromon/bin/classpath.txt \
		edu.duke.bartesaghi.micromon.CliKt summary 2>&1); then
		np_problem "The configuration summary failed."
		printf '%s\n' "$out" | np_redact_proxy
		return 1
	fi
	printf '%s\n' "$out" | np_redact_proxy
}

# True for an address that is not routable on the public internet.
np_addr_is_private() { # ip
	local ip=$1 rest octet
	case "$ip" in
		10.* | 127.* | 192.168.* | 169.254.* | 0.* | ::1 | fe80:* | fc* | fd*)
			return 0
			;;
		172.*)
			rest=${ip#172.}
			octet=${rest%%.*}
			case "$octet" in
				'' | *[!0-9]*) return 1 ;;
			esac
			if [ "$octet" -ge 16 ] && [ "$octet" -le 31 ]; then
				return 0
			fi
			;;
	esac
	return 1
}

# Caddy cannot get a public certificate for a private or unknown name.
# NP_RESOLVE replaces the lookup in tests and prints one address per line.
np_warn_private_domain() { # hostname, or PYP_DOMAIN
	local name=${1:-${PYP_DOMAIN:-}} ips ip public=0
	[ -n "$name" ] || return 0
	case "$name" in
		*[!A-Za-z0-9.-]* | -* | *. | .*)
			np_problem "PYP_DOMAIN is not a hostname: $name"
			np_say "Use PYP_REMOTE=true and port 8080 instead of PYP_DOMAIN."
			return 1
			;;
	esac
	if [ -n "${NP_RESOLVE:-}" ]; then
		ips=$("$NP_RESOLVE" "$name" 2>/dev/null) || ips=""
	elif command -v getent >/dev/null 2>&1; then
		ips=$(getent ahosts "$name" 2>/dev/null | awk '{print $1}' | sort -u) || ips=""
	else
		np_problem "Cannot look up $name because getent is not installed."
		np_say "Caddy cannot obtain a public certificate for a name this machine cannot resolve."
		np_say "Use PYP_REMOTE=true and port 8080 instead of PYP_DOMAIN."
		return 1
	fi
	if [ -z "$ips" ]; then
		np_problem "$name does not resolve."
		np_say "Caddy cannot obtain a public certificate for a name that does not resolve."
		np_say "Use PYP_REMOTE=true and port 8080 instead of PYP_DOMAIN."
		return 1
	fi
	while IFS= read -r ip || [ -n "$ip" ]; do
		[ -n "$ip" ] || continue
		if np_addr_is_private "$ip"; then
			continue
		fi
		public=1
	done << EOF
$ips
EOF
	if [ "$public" = 0 ]; then
		np_problem "$name resolves to a private address."
		np_say "Caddy cannot obtain a public certificate for that name."
		np_say "Use PYP_REMOTE=true and port 8080 instead of PYP_DOMAIN."
		return 1
	fi
	return 0
}

# One bind path per line from pyp.binds. Missing file or an empty list prints nothing.
np_config_binds() { # config.toml
	local raw
	[ -f "${1:-}" ] || return 0
	raw=$(np_toml_get "$1" binds)
	printf '%s\n' "$raw" | grep -oE "'[^']+'|\"[^\"]+\"" | sed -e "s/^['\"]//" -e "s/['\"]$//" || true
}

# Longest configured bind that is the path or a parent of it.
np_bind_covering() { # path, binds on stdin
	local path=$1 bind best=""
	while IFS= read -r bind || [ -n "$bind" ]; do
		[ -n "$bind" ] || continue
		case "$path" in
			"$bind" | "$bind"/*)
				if [ "${#bind}" -gt "${#best}" ]; then
					best=$bind
				fi
				;;
		esac
	done
	printf '%s\n' "$best"
}

# Which bind covers this host path, and whether the compute container can open it.
# NP_APPTAINER replaces apptainer in tests.
np_doctor_bind_path() { # absolute path
	local path=$1 config bind runner pyp readable=0 writable=0
	np_load_paths
	case "$path" in
		/*) ;;
		*)
			np_fail "$NP_USAGE" \
				"The path must be absolute." \
				"Got: ${path:-empty}." \
				"Run: nextpyp doctor --path /absolute/path"
			;;
	esac
	config=$(np_config_file)
	bind=$(np_config_binds "$config" | np_bind_covering "$path")
	np_say "path: $path"
	if [ -z "$bind" ]; then
		np_say "bind: none"
		np_say "The container cannot see this path. Add it to pyp.binds."
		return 1
	fi
	np_say "bind: $bind"
	runner=${NP_APPTAINER:-apptainer}
	pyp=${NP_CONTAINERS:-}/pyp.sif
	if [ ! -x "$runner" ] && ! command -v "$runner" >/dev/null 2>&1; then
		np_problem "Apptainer is not available, so the path was not opened inside the container."
		return 1
	fi
	if [ ! -e "$pyp" ]; then
		np_problem "Compute container not found at $pyp."
		return 1
	fi
	if "$runner" exec --no-home --bind "$bind" "$pyp" test -r "$path"; then
		readable=1
	fi
	if "$runner" exec --no-home --bind "$bind" "$pyp" test -w "$path"; then
		writable=1
	fi
	if [ "$readable" = 1 ] && [ "$writable" = 1 ]; then
		np_say "inside container: readable and writable"
		return 0
	fi
	if [ "$readable" = 1 ]; then
		np_say "inside container: readable, not writable"
	else
		np_say "inside container: not readable"
	fi
	return 1
}

# A SLURM job cannot call a website whose URL is this machine's loopback.
# NP_CURL replaces curl in tests and prints the HTTP status.
np_doctor_webhost() {
	local config webhost code
	config=$(np_config_file)
	[ -f "$config" ] || return 0
	webhost=$(np_toml_get "$config" webhost)
	if grep -q '^[[:space:]]*\[slurm\]' "$config" 2>/dev/null; then
		case "$webhost" in
			"")
				np_problem "web.webhost is not set, but SLURM is configured."
				np_say "Compute nodes need the URL of this website."
				return 1
				;;
			http://127.0.0.1* | https://127.0.0.1* | http://localhost* | https://localhost* | 'http://[::1]'* | 'https://[::1]'*)
				np_problem "web.webhost is $webhost, but SLURM is configured."
				np_say "Compute nodes cannot reach a loopback address on the web server."
				np_say "Set web.webhost to the URL the compute nodes use."
				return 1
				;;
		esac
	fi
	[ -n "$webhost" ] || return 0
	case "$webhost" in
		http://* | https://*) ;;
		*)
			np_problem "web.webhost is not an http URL: $webhost"
			return 1
			;;
	esac
	if [ -n "${NP_CURL:-}" ]; then
		code=$("$NP_CURL" "$webhost") || code=""
	elif command -v curl >/dev/null 2>&1; then
		code=$(curl -sS -o /dev/null -w '%{http_code}' --max-time 5 "$webhost" 2>/dev/null) || code=""
	else
		np_say "web.webhost: curl is not installed, so $webhost was not requested."
		return 0
	fi
	case "$code" in
		[1-9][0-9][0-9])
			np_say "web.webhost: HTTP $code from $webhost"
			return 0
			;;
		*)
			np_problem "web.webhost: no answer from $webhost"
			return 1
			;;
	esac
}

np_doctor_report() {
	local problems=0 live target free
	np_load_paths
	local installed_version
	# Parse before capturing get output: a command substitution would drop
	# NP_INSTALLED_BROKEN set inside np_installed_get.
	if [ -f "$(np_installed_file)" ] && ! np_installed_parse_ok; then
		np_problem "installed.toml could not be read or parsed. This install is treated as unknown."
		problems=1
	else
		installed_version=$(np_installed_get version)
		if [ "${NP_INSTALLED_BROKEN:-}" = 1 ]; then
			np_problem "installed.toml could not be read or parsed. This install is treated as unknown."
			problems=1
		elif [ -n "$installed_version" ]; then
			np_say "version: $installed_version"
		elif [ -f "$(np_installed_file)" ]; then
			np_problem "installed.toml has no version. This install is treated as unknown."
			problems=1
		else
			np_problem "No installed.toml. This install has not recorded a version."
			problems=1
		fi
	fi
	if [ -f "$NP_HERE/.swap-in-progress" ]; then
		np_problem "An interrupted upgrade is recorded. Run nextpyp start to undo it, or nextpyp upgrade <version>."
		problems=1
	fi
	np_maintenance_age || problems=1
	np_report_container || problems=1
	np_retention_report || problems=1
	free=$(np_free_kib "$NP_CONTAINERS" || true)
	if [ -n "$free" ]; then
		np_say "free space for containers: ${free} KiB"
	fi
	if [ -n "${NP_LOCAL:-}" ] && [ -d "$NP_LOCAL/db" ]; then
		local dbkib
		dbkib=$(np_fs_run "$NP_LOCAL/db" du -sk "$NP_LOCAL/db" | awk '{print $1}') || dbkib=
		if [ -n "$dbkib" ]; then
			if np_reflink_supported "$NP_LOCAL"; then
				np_say "database: $(kib_to_gib_local "$dbkib") GiB (snapshot is instant: reflink)"
			else
				np_say "database: $(kib_to_gib_local "$dbkib") GiB (snapshot is a full copy)"
			fi
		fi
	fi
	if [ -n "${NP_SHARED:-}" ]; then
		if [ -e "$NP_SHARED/user-processors" ]; then
			np_warn_if_nosuid "$NP_SHARED/user-processors" || true
			np_doctor_user_processors || problems=1
		else
			np_warn_if_nosuid "$NP_SHARED" || true
		fi
		np_doctor_user_switch || problems=1
	fi
	np_doctor_units
	np_doctor_path || problems=1
	np_logs_private "$NP_HERE/logs" || problems=1
	if [ -n "${NP_LOCAL:-}" ]; then
		np_logs_private "$NP_LOCAL/logs" || problems=1
	fi
	np_doctor_auth
	np_doctor_webhost || problems=1
	np_doctor_gpu || problems=1
	np_warn_private_domain || problems=1
	np_config_secret_mode "$(np_config_file)" || problems=1
	np_config_backup_mode "$(np_config_file)" || problems=1
	np_pending_config_warn || problems=1
	np_doctor_summary || problems=1
	np_doctor_fetch_status || problems=1
	np_report_new_files || problems=1
	np_doctor_ownership || problems=1
	np_doctor_version_info || problems=1
	if declare -F np_doctor_phase2 >/dev/null; then
		np_doctor_phase2 || problems=1
	fi
	[ "$problems" -eq 0 ]
}

# Verdict first. PROBLEM and ERROR lines are always shown; the rest needs -v.
np_doctor() {
	local details problems=0 line
	np_recover_journal
	details=$(np_doctor_report 2>&1) || problems=$?
	if [ "$problems" -eq 0 ]; then
		np_say "doctor: ok"
	else
		np_say "doctor: problems found"
	fi
	if [ "${NP_DOCTOR_VERBOSE:-}" = 1 ]; then
		[ -n "$details" ] && printf '%s\n' "$details"
	elif [ "$problems" -ne 0 ] && [ -n "$details" ]; then
		while IFS= read -r line || [ -n "$line" ]; do
			case "$line" in
				PROBLEM:* | ERROR:*) printf '%s\n' "$line" ;;
			esac
		done <<EOF
$details
EOF
	fi
	[ "$problems" -eq 0 ]
}

# 0 when the container should be started with --nv.
# PYP_NV=true or on forces it. PYP_NV=false or off forces it off.
# Otherwise a GPU is nvidia-smi on PATH, /dev/nvidia0, or /proc/driver/nvidia. The last one is
# there whenever the kernel module is loaded, before anything has created the device node and
# whatever PATH the service runs with. NP_NVIDIA_SMI, NP_NVIDIA_DEV, and NP_NVIDIA_PROC replace
# those names in tests.
np_want_nv() {
	case "${PYP_NV:-}" in
		true | on | yes) return 0 ;;
		false | off | no) return 1 ;;
	esac
	if command -v "${NP_NVIDIA_SMI:-nvidia-smi}" >/dev/null 2>&1; then
		return 0
	fi
	if [ -e "${NP_NVIDIA_DEV:-/dev/nvidia0}" ]; then
		return 0
	fi
	[ -d "${NP_NVIDIA_PROC:-/proc/driver/nvidia}" ]
}

# 0 when the container should be started with --rocm.
# PYP_ROCM=true or on forces it. PYP_ROCM=false or off forces it off.
# Otherwise a GPU is rocm-smi on PATH, /dev/kfd, or an AMD /dev/dri/renderD* node.
# NVIDIA cards also create render nodes, so a node counts only when its sysfs
# vendor is 1002, unless NP_ROCM_DRI points the probe at a test directory.
# NP_ROCM_SMI, NP_ROCM_KFD, and NP_ROCM_DRI replace those names in tests.
np_want_rocm() {
	case "${PYP_ROCM:-}" in
		true | on | yes) return 0 ;;
		false | off | no) return 1 ;;
	esac
	if command -v "${NP_ROCM_SMI:-rocm-smi}" >/dev/null 2>&1; then
		return 0
	fi
	if [ -e "${NP_ROCM_KFD:-/dev/kfd}" ]; then
		return 0
	fi
	np_rocm_render
}

np_rocm_render() {
	local dri node base vendor
	dri=${NP_ROCM_DRI:-/dev/dri}
	for node in "$dri"/renderD*; do
		[ -e "$node" ] || continue
		if [ -n "${NP_ROCM_DRI:-}" ]; then
			return 0
		fi
		base=$(basename "$node")
		vendor=$(cat "/sys/class/drm/$base/device/vendor" 2>/dev/null || true)
		case "$vendor" in
			0x1002 | 0X1002) return 0 ;;
		esac
	done
	return 1
}

# Standalone only: warn when this machine has a GPU but the website counted none.
# The website prints its [standalone] summary at startup; the last one in the log is read.
# A value set in config.toml is the administrator's choice and is not questioned.
np_doctor_gpu() {
	local config log count
	np_load_paths
	config=$(np_config_file)
	[ -f "$config" ] || return 0
	if grep -q '^[[:space:]]*\[slurm\]' "$config" 2>/dev/null; then
		return 0
	fi
	if ! np_want_nv && ! np_want_rocm; then
		return 0
	fi
	log=${NP_LOCAL:-}/logs/micromon
	[ -f "$log" ] || return 0
	count=$(LC_ALL=C grep 'available gpus:' "$log" | tail -n 1 | sed 's/.*available gpus:[[:space:]]*//' | tr -cd '0-9')
	[ -n "$count" ] || return 0
	if [ "$count" != 0 ]; then
		np_say "standalone GPUs: $count"
		return 0
	fi
	if [ -n "$(np_toml_get "$config" availableGpus)" ]; then
		np_say "standalone GPUs: 0 (set by [standalone] availableGpus)"
		return 0
	fi
	np_problem "This machine has a GPU, but the website counted 0 GPUs."
	np_say "Jobs that ask for a GPU will wait forever for one."
	if np_want_rocm && ! np_want_nv; then
		np_say "Add PYP_ROCM=true to $NP_HERE/install.env and run: nextpyp restart"
	elif np_want_nv && np_want_rocm; then
		np_say "Add PYP_NV=true and PYP_ROCM=true to $NP_HERE/install.env and run: nextpyp restart"
	else
		np_say "Add PYP_NV=true to $NP_HERE/install.env and run: nextpyp restart"
	fi
	np_say "Or set availableGpus under [standalone] in config.toml."
	np_say "https://nextpyp.app/docs/help/troubleshooting.html"
	return 1
}

# Run the two containers. NP_APPTAINER overrides the apptainer binary (tests).
# A GPU smoke is added when this machine has a GPU.
# One likely reason a container did not start. NP_APPARMOR_RESTRICT, NP_APPARMOR_PROFILE,
# NP_GETENFORCE, and NP_APPTAINER_STARTER stand in for the host in tests.
np_smoke_start_hint() {
	local profile starter mode="" apparmor=0
	profile=${NP_APPARMOR_PROFILE:-/etc/apparmor.d/apptainer}
	starter=${NP_APPTAINER_STARTER:-/usr/libexec/apptainer/bin/starter-suid}
	if [ "${NP_APPARMOR_RESTRICT:-}" = 1 ]; then
		apparmor=1
	elif [ -z "${NP_APPARMOR_RESTRICT+x}" ] && np_ubuntu_apparmor; then
		apparmor=1
	fi
	if [ "$apparmor" = 1 ]; then
		if [ ! -f "$profile" ]; then
			np_say "AppArmor restricts unprivileged user namespaces, and $profile is missing."
			np_say "Install that profile and run: systemctl reload apparmor"
			np_say "https://nextpyp.app/docs/help/troubleshooting.html"
			return 0
		fi
	fi
	if [ -n "${NP_GETENFORCE:-}" ]; then
		mode=$("$NP_GETENFORCE" 2>/dev/null || true)
	elif command -v getenforce >/dev/null 2>&1; then
		mode=$(getenforce 2>/dev/null || true)
	fi
	if [ "$mode" = "Enforcing" ]; then
		np_say "SELinux is Enforcing. A container that does not start often needs its label restored."
		np_say "Run: restorecon -v $NP_HERE/nextPYP.sif"
		np_say "https://nextpyp.app/docs/help/troubleshooting.html"
		return 0
	fi
	if [ ! -e "$starter" ]; then
		np_say "Apptainer's setuid starter is not installed."
		np_say "Expected $starter. Install the apptainer-suid package."
		np_say "https://nextpyp.app/docs/help/troubleshooting.html"
	fi
}

np_smoke() {
	np_load_paths
	local runner=${NP_APPTAINER:-apptainer} web pyp failed=0
	web=$NP_HERE/nextPYP.sif
	pyp=$NP_CONTAINERS/pyp.sif
	if ! command -v "$runner" >/dev/null 2>&1 && [ ! -x "$runner" ]; then
		np_fail "$NP_PREFLIGHT" \
			"Apptainer is not available, so the containers were not run." \
			"The smoke test needs it." \
			"Install Apptainer, then run: nextpyp doctor --smoke"
	fi
	if [ ! -f "$web" ]; then
		np_fail "$NP_PREFLIGHT" \
			"Website container not found." \
			"Expected $web." \
			"Run nextpyp upgrade to install it, then nextpyp doctor --smoke."
	fi
	if [ ! -e "$pyp" ]; then
		np_fail "$NP_PREFLIGHT" \
			"Compute container not found." \
			"Expected $pyp." \
			"Wait for the container download, then run: nextpyp doctor --smoke."
	fi
	np_say "smoke: java -version in $web"
	if ! "$runner" exec --no-home "$web" java -version; then
		np_warn "The website container did not run."
		failed=1
	fi
	# --pwd /tmp avoids cwd=/ where older pyp parse_logger_level hits parents[0]
	# IndexError under apptainer --no-home. Prefer a light import/version probe so
	# smoke does not require a host ~/.pyp/config.toml.
	np_say "smoke: pyp --version in $pyp"
	if ! "$runner" exec --no-home --pwd /tmp "$pyp" pyp --version; then
		np_warn "The compute container did not run."
		failed=1
	fi
	if [ "$failed" = 1 ]; then
		np_smoke_start_hint
	fi
	if np_want_nv || [ "${NP_SMOKE_GPU:-}" = 1 ]; then
		local gpu_out gpu_rc=0 driver cuda
		np_say "smoke: nvidia-smi in $pyp"
		gpu_out=$("$runner" exec --no-home --nv "$pyp" nvidia-smi 2>&1) || gpu_rc=$?
		if [ "$gpu_rc" != 0 ]; then
			np_warn "The compute container did not see the GPU."
			np_say "The driver inside the container must match the host driver."
			np_say "Run nvidia-smi on the host and compare the driver and CUDA versions."
			failed=1
		else
			driver=$(printf '%s\n' "$gpu_out" | sed -n 's/.*Driver Version:[[:space:]]*\([^[:space:]]*\).*/\1/p' | head -n 1)
			cuda=$(printf '%s\n' "$gpu_out" | sed -n 's/.*CUDA Version:[[:space:]]*\([^[:space:]]*\).*/\1/p' | head -n 1)
			if [ -n "$driver" ] || [ -n "$cuda" ]; then
				np_say "GPU driver: ${driver:-unknown}. CUDA: ${cuda:-unknown}."
			fi
		fi
	fi
	if np_want_rocm || [ "${NP_SMOKE_ROCM:-}" = 1 ]; then
		local rocm_rc=0
		np_say "smoke: AMD GPU device in $pyp"
		"$runner" exec --no-home --rocm "$pyp" test -e /dev/kfd || rocm_rc=$?
		if [ "$rocm_rc" != 0 ]; then
			np_warn "The compute container did not see the AMD GPU."
			np_say "Expected /dev/kfd inside the container."
			np_say "PYP_ROCM=true forces --rocm. PYP_ROCM=false leaves it off."
			failed=1
		else
			np_say "AMD GPU: /dev/kfd is visible."
		fi
	fi
	if [ "$failed" = 1 ]; then
		return 1
	fi
	np_say "smoke: ok"
	return 0
}

# Rewrite secret-looking config lines. The original file is not modified.
np_redact_file() { # src dest
	awk '
		BEGIN { IGNORECASE = 1 }
		/^[[:space:]]*(sendmail|password|secret|token|smtpPassword|http_proxy|https_proxy)[[:space:]]*=/ {
			key = $0
			sub(/=.*/, "", key)
			print key "= \"(redacted)\""
			next
		}
		{ print }
	' "$1" > "$2"
}

# Copy the tail of log files into the bundle. max=0 copies every file.
# Otherwise only the newest max files are copied.
np_bundle_log_dir() { # source dir, destination dir, max files
	local srcdir=$1 destdir=$2 max=$3 src n=0
	[ -d "$srcdir" ] || return 0
	if [ "$max" = 0 ]; then
		for src in "$srcdir"/*; do
			[ -f "$src" ] || continue
			tail -n 2000 "$src" > "$destdir/$(basename "$srcdir")-$(basename "$src")"
		done
		return 0
	fi
	while IFS= read -r src || [ -n "$src" ]; do
		[ -n "$src" ] || continue
		[ -f "$src" ] || continue
		n=$((n + 1))
		[ "$n" -gt "$max" ] && break
		tail -n 2000 "$src" > "$destdir/$(basename "$srcdir")-$(basename "$src")"
	done < <(find "$srcdir" -maxdepth 1 -type f -printf '%T@ %p\n' | sort -nr | sed 's/^[^ ]* //')
}

# Private directory for the archive. Mode 0700, inside the install directory.
np_support_work() {
	local work
	if [ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] && [ -w "$NP_HERE" ]; then
		work=$(mktemp -d "$NP_HERE/.support.XXXXXX")
	else
		work=$(mktemp -d)
	fi
	chmod 700 "$work"
	printf '%s\n' "$work"
}

np_support_bundle() {
	np_load_paths
	np_require_owner
	local stamp work bundle out name src unit
	stamp=$(date -u +%Y%m%dT%H%M%SZ)
	work=$(np_support_work)
	bundle=$work/bundle
	mkdir -p "$bundle/logs"
	out=$NP_HERE/support-$stamp.tar.gz
	if [ -f "$(np_installed_file)" ]; then
		cp -a "$(np_installed_file)" "$bundle/installed.toml"
	fi
	NP_DOCTOR_VERBOSE=1 np_doctor > "$bundle/doctor.txt" 2>&1 || true
	local config
	config=$(np_config_file)
	if [ -f "$config" ]; then
		np_redact_file "$config" "$bundle/config.toml"
	fi
	if [ -f "$NP_HERE/install.env" ]; then
		np_redact_file "$NP_HERE/install.env" "$bundle/install.env"
	fi
	{
		echo "os-release:"
		cat /etc/os-release 2>/dev/null || echo "(unavailable)"
		echo
		echo "apptainer:"
		if command -v apptainer >/dev/null 2>&1; then
			apptainer --version 2>&1 || true
		else
			echo "(not installed)"
		fi
		echo
		echo "disk:"
		df -h "$NP_HERE" "${NP_LOCAL:-$NP_HERE}" "${NP_CONTAINERS:-$NP_HERE}" 2>/dev/null || true
	} > "$bundle/host.txt"
	: > "$bundle/backups.txt"
	local backup
	for backup in "$NP_HERE"/config.toml.bak-* "$NP_LOCAL"/db.previous-* "$NP_LOCAL"/db.failed-* "$NP_HERE"/db.previous-*; do
		if [ -e "$backup" ]; then
			echo "$(basename "$backup")	$(stat -c '%s %y' "$backup" 2>/dev/null || echo present)" >> "$bundle/backups.txt"
		fi
	done
	np_bundle_log_dir "$NP_HERE/logs" "$bundle/logs" 3
	if [ -d "$NP_HERE/logs" ] && [ -n "$(find "$NP_HERE/logs" -maxdepth 1 -type f -print -quit)" ]; then
		np_say "Up to three of the newest install transcripts are included."
	fi
	np_bundle_log_dir "${NP_LOCAL:-}/logs" "$bundle/logs" 0
	if command -v systemctl >/dev/null 2>&1; then
		{
			for unit in $NP_UNITS; do
				echo "===== $unit ====="
				systemctl status --no-pager -n 20 "$unit" 2>&1 || true
				echo
			done
			for unit in $NP_USER_UNITS; do
				echo "===== user $unit ====="
				systemctl --user status --no-pager -n 20 "$unit" 2>&1 || true
				echo
			done
		} > "$bundle/units.txt"
	fi
	if [ "$(id -u)" = 0 ] && command -v journalctl >/dev/null 2>&1; then
		journalctl -u nextPYP -n 200 --no-pager > "$bundle/journal.txt" 2>&1 || true
	fi
	np_bundle_sudo_log "$bundle/sudo.txt"
	np_say "The bundle will contain:"
	find "$bundle" -type f | sed "s|^$bundle/||" | sort
	np_say "Database backups and previous config files are listed in backups.txt and are not included."
	np_say "Review the archive before you send it. It is not uploaded."
	tar -C "$work" -czf "$out" bundle
	rm -rf "$work"
	np_say "Wrote $out"
}

# Directory to probe: the path itself when it exists, otherwise the nearest existing parent.
np_squash_dir() {
	local dir=$1
	while [ -n "$dir" ] && [ "$dir" != "/" ] && [ ! -d "$dir" ]; do
		dir=$(dirname "$dir")
	done
	[ -n "$dir" ] || dir=/
	printf '%s' "$dir"
}

# A file created as root must stay owned by root. nobody or nfsnobody means root_squash.
# NP_STAT_OWNER replaces the stat result in tests.
np_root_squash_probe() { # existing directory
	local dir=$1 probe owner
	[ "$(np_euid)" = 0 ] || return 0
	if [ -n "${NP_STAT_OWNER:-}" ]; then
		owner=$NP_STAT_OWNER
	else
		[ "$(id -u)" = 0 ] || return 0
		[ -d "$dir" ] || return 0
		probe=$dir/.np-squash-probe.$$
		: > "$probe" || return 0
		owner=$(stat -c '%U' "$probe" 2>/dev/null || true)
		rm -f "$probe"
	fi
	case "$owner" in
		nobody | nfsnobody)
			np_fail "$NP_PREFLIGHT" \
				"Root is squashed to $owner on $dir." \
				"This export uses root_squash, so mkdir and chown by root cannot set ownership." \
				"Ask the storage administrator to export $dir with no_root_squash, or to create the folder and give it to the administrator account."
			;;
	esac
}

np_euid() {
	if [ -n "${NP_EUID:-}" ]; then
		printf '%s' "$NP_EUID"
	else
		id -u
	fi
}

# Directory-aware account lookup. NP_GETENT replaces getent in tests.
np_getent() {
	if [ -n "${NP_GETENT:-}" ]; then
		"$NP_GETENT" "$@"
		return $?
	fi
	if ! command -v getent >/dev/null 2>&1; then
		return 2
	fi
	getent "$@"
}

np_user_exists() { # name
	np_getent passwd "$1" >/dev/null 2>&1
}

np_user_home() { # name -> home directory, or empty
	np_getent passwd "$1" 2>/dev/null | awk -F: '{ print $6; exit }'
}

# True when this path is an account's home directory. chown of that folder
# would change the login's home, not a folder created for nextPYP inside it.
np_path_is_home() { # path
	local path=$1 home
	path=${path%/}
	[ -n "$path" ] && [ "$path" != "/" ] || return 1
	while IFS=: read -r _ _ _ _ _ home _; do
		home=${home%/}
		[ -n "$home" ] && [ "$home" != "/" ] || continue
		[ "$home" = "$path" ] && return 0
	done < <(np_getent passwd 2>/dev/null || true)
	return 1
}

np_group_name() { # name or gid -> group name, or empty
	np_getent group "$1" 2>/dev/null | awk -F: '{ print $1; exit }'
}

# An account name, not a flag and not shell syntax.
np_valid_account() {
	printf '%s' "$1" | grep -Eq '^[a-z_][a-z0-9_-]{0,31}$'
}

# True when this account can search the directory. NP_ENTER_AS stands in for
# "sudo -u account" so a test can answer without another login.
np_account_can_search() { # account, directory
	if [ -n "${NP_ENTER_AS:-}" ]; then
		"$NP_ENTER_AS" "$1" test -x "$2"
		return $?
	fi
	sudo -u "$1" test -x "$2"
}

# The first directory above $1 that $2 cannot search, starting from the root.
# $1 is the parent of the folder about to be created. The parent itself is skipped:
# the installer opens that one directory before the account creates the folder.
np_blocked_ancestor() { # parent, account
	local parent=$1 account=$2 above rest part acc=""
	above=$(dirname -- "$parent")
	[ "$above" = "/" ] && return 1
	rest=${above#/}
	while [ -n "$rest" ]; do
		part=${rest%%/*}
		if [ "$rest" = "$part" ]; then
			rest=
		else
			rest=${rest#*/}
		fi
		[ -n "$part" ] || continue
		acc="$acc/$part"
		[ -d "$acc" ] || return 1
		if ! np_account_can_search "$account" "$acc"; then
			printf '%s\n' "$acc"
			return 0
		fi
	done
	return 1
}

# $3 is the directory named by np_blocked_ancestor.
np_mkdir_unreachable() { # path, account, blocked directory
	local path=$1 account=$2 blocked=$3 mode owner
	mode=$(stat -c '%a' "$blocked" 2>/dev/null || printf '%s' '?')
	owner=$(stat -c '%U:%G' "$blocked" 2>/dev/null || printf '%s' '?')
	echo "ERROR: Could not create $path as $account."
	echo "       $account cannot enter $blocked."
	echo "       That folder is mode $mode, owned by $owner."
	echo "       $account creates the folders inside the storage folder, so it has to enter every folder above $(dirname -- "$path")."
	echo "       Choose a storage folder $account can enter, such as the install directory,"
	echo "       or give $account permission to enter $blocked."
}

# An absolute path with no control characters. The value is one argv element.
np_valid_abs_path() {
	local rest
	case "$1" in
		/*) ;;
		*) return 1 ;;
	esac
	case "$1" in
		*$'\n'* | *$'\r'* | *$'\t'*) return 1 ;;
	esac
	rest=$(printf '%s' "$1" | tr -d '[:print:]')
	[ -z "$rest" ]
}

np_root_reset() {
	local parent=${NP_ROOT_PARENT:-${NP_HERE:-}}
	if [ -n "$parent" ] && [ -d "$parent" ] && [ -w "$parent" ]; then
		NP_ROOT_DIR=$(mktemp -d "$parent/.root-steps.XXXXXX")
	else
		NP_ROOT_DIR=$(mktemp -d)
	fi
	NP_ROOT_N=0
}

# Record one privileged command. Arguments are stored as themselves, never joined into a shell line.
np_root_add() { # why, command, args...
	local why=$1 dir
	shift
	[ -n "${NP_ROOT_DIR:-}" ] || np_root_reset
	NP_ROOT_N=$((NP_ROOT_N + 1))
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	mkdir -p "$dir"
	printf '%s\n' "$why" > "$dir/why"
	printf '%s\0' "$@" > "$dir/argv"
	printf '%s\n' "run" > "$dir/kind"
	printf '%s\n' "late" > "$dir/phase"
}

# early steps (account, folders) run before the download. late steps need the downloaded files.
np_root_phase() { # early|late
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	printf '%s\n' "$1" > "$dir/phase"
}

# The step just added runs only when this command exits 0, and is skipped otherwise.
np_root_when_running() {
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	printf '%s\n' "when" > "$dir/kind"
	printf '%s\0' "$@" > "$dir/done"
}

# The step just added is skipped when this command exits 0.
np_root_when_missing() {
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	if [ "$(cat "$dir/kind")" != file ]; then
		printf '%s\n' "cmd" > "$dir/kind"
	fi
	printf '%s\0' "$@" > "$dir/done"
}

# Run this command after a file step writes its destination. Same argv rules as np_root_add.
np_root_after() {
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	printf '%s\0' "$@" > "$dir/after"
}

# Record a file the root step writes. The body is read from stdin. A later
# np_root_when_missing skips the write when its check already succeeds.
np_root_write() { # why, destination, mode
	local why=$1 dest=$2 mode=$3 dir
	[ -n "${NP_ROOT_DIR:-}" ] || np_root_reset
	NP_ROOT_N=$((NP_ROOT_N + 1))
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	mkdir -p "$dir"
	printf '%s\n' "$why" > "$dir/why"
	printf '%s\0' install -m "$mode" -- "$dest" > "$dir/argv"
	printf '%s\n' file > "$dir/kind"
	printf '%s\n' late > "$dir/phase"
	printf '%s\n' "$mode" > "$dir/mode"
	printf '%s\n' "$dest" > "$dir/dest"
	cat > "$dir/body"
}

# The step just added is skipped when path is already owned by user:group.
np_root_when_owned() { # user, group, path
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	printf '%s\n' "owner" > "$dir/kind"
	printf '%s\0' "$1" "$2" "$3" > "$dir/done"
}

# The step just added is skipped when path already has this mode, such as 2775.
np_root_when_mode() { # mode, path
	local dir
	dir=$(printf '%s/%03d' "$NP_ROOT_DIR" "$NP_ROOT_N")
	printf '%s\n' "mode" > "$dir/kind"
	printf '%s\0' "$1" "$2" > "$dir/done"
}

np_root_load() { # NUL-separated file -> NP_ARGV
	local arg
	NP_ARGV=()
	while IFS= read -r -d '' arg; do
		NP_ARGV+=("$arg")
	done < "$1"
}

# 0 when the step is already satisfied.
np_root_is_done() { # step directory
	local dir=$1 kind own group path mode
	kind=$(cat "$dir/kind")
	case "$kind" in
		run) return 1 ;;
		cmd)
			np_root_load "$dir/done"
			"${NP_ARGV[@]}" >/dev/null 2>&1
			;;
		file)
			if [ ! -f "$dir/done" ]; then
				return 1
			fi
			np_root_load "$dir/done"
			"${NP_ARGV[@]}" >/dev/null 2>&1
			;;
		when)
			np_root_load "$dir/done"
			if "${NP_ARGV[@]}" >/dev/null 2>&1; then
				return 1
			fi
			return 0
			;;
		owner)
			np_root_load "$dir/done"
			own=$(stat -c '%U' -- "${NP_ARGV[2]}" 2>/dev/null || true)
			group=$(stat -c '%G' -- "${NP_ARGV[2]}" 2>/dev/null || true)
			[ "$own" = "${NP_ARGV[0]}" ] && [ "$group" = "${NP_ARGV[1]}" ]
			;;
		mode)
			np_root_load "$dir/done"
			mode=$(stat -c '%a' -- "${NP_ARGV[1]}" 2>/dev/null || true)
			[ "$mode" = "${NP_ARGV[0]}" ]
			;;
		*) return 1 ;;
	esac
}

np_root_format() { # argv file of NUL-separated arguments
	local arg
	while IFS= read -r -d '' arg; do
		printf '%q ' "$arg"
	done < "$1"
}

# A reviewed script writes the file itself, so the profile text is visible.
np_root_print_file() { # step directory
	local dir=$1 dest mode
	dest=$(cat "$dir/dest")
	mode=$(cat "$dir/mode")
	if [ -f "$dir/done" ]; then
		printf 'if ! '
		np_root_format "$dir/done"
		printf '>/dev/null 2>&1; then\n'
	fi
	printf 'cat > %q <<'"'"'NP_PROFILE_END'"'"'\n' "$dest"
	cat "$dir/body"
	printf '%s\n' 'NP_PROFILE_END'
	printf 'chmod %s -- %q\n' "$mode" "$dest"
	if [ -f "$dir/after" ]; then
		np_root_format "$dir/after"
		printf '\n'
	fi
	if [ -f "$dir/done" ]; then
		printf '%s\n' 'fi'
	fi
}

np_root_print() {
	local dir kind
	printf '%s\n' '#!/bin/sh'
	printf '%s\n' '# Privileged steps for nextPYP. Review them, then run this file as root.'
	printf '%s\n' '# A step whose check already succeeds is skipped.'
	for dir in "$NP_ROOT_DIR"/[0-9][0-9][0-9]; do
		[ -f "$dir/argv" ] || continue
		printf '# %s\n' "$(cat "$dir/why")"
		case "$(cat "$dir/phase")" in
			early | deps) printf '%s\n' '# Before the download.' ;;
			before) printf '%s\n' '# Before restoring the previous files.' ;;
		esac
		kind=$(cat "$dir/kind")
		case "$kind" in
			when)
				printf 'if '
				np_root_format "$dir/done"
				printf '>/dev/null 2>&1; then\n\t'
				np_root_format "$dir/argv"
				printf '\nfi\n'
				;;
			cmd)
				printf 'if ! '
				np_root_format "$dir/done"
				printf '>/dev/null 2>&1; then\n\t'
				np_root_format "$dir/argv"
				printf '\nfi\n'
				;;
			owner)
				np_root_load "$dir/done"
				printf 'if [ "$(stat -c %%U:%%G -- %q)" != %q ]; then\n\t' "${NP_ARGV[2]}" "${NP_ARGV[0]}:${NP_ARGV[1]}"
				np_root_format "$dir/argv"
				printf '\nfi\n'
				;;
			mode)
				np_root_load "$dir/done"
				printf 'if [ "$(stat -c %%a -- %q)" != %q ]; then\n\t' "${NP_ARGV[1]}" "${NP_ARGV[0]}"
				np_root_format "$dir/argv"
				printf '\nfi\n'
				;;
			file)
				np_root_print_file "$dir"
				;;
			*)
				np_root_format "$dir/argv"
				printf '\n'
				;;
		esac
	done
}

# Run the recorded steps. Already-root runs them directly. Otherwise sudo -n.
# Re-check a file that a root step is about to install. A generated unit with no
# manifest line is left alone. NP_SUMS overrides the checksum file.
np_root_rehash() {
	local cmd=$1 src dest name sums expected actual
	shift
	case "$cmd" in
		install | cp) ;;
		*) return 0 ;;
	esac
	[ "$#" -ge 2 ] || return 0
	dest=${*: -1:1}
	src=${*: -2:1}
	case "$dest" in
		/usr/bin/* | /usr/local/bin/* | /lib/systemd/* | /etc/systemd/* | /usr/lib/systemd/*) ;;
		*) return 0 ;;
	esac
	name=$(basename "$src")
	sums=${NP_SUMS:-}
	if [ -z "$sums" ] && [ -n "${NP_HERE:-}" ] && [ -f "$NP_HERE/SHA256SUMS" ]; then
		sums=$NP_HERE/SHA256SUMS
	fi
	if [ -z "$sums" ] || [ ! -f "$sums" ]; then
		if [ "${PYP_REQUIRE_SIGNATURE:-}" = "true" ]; then
			np_fail "$NP_VERIFY" \
				"No checksum file to re-check $name before installing it." \
				"PYP_REQUIRE_SIGNATURE=true refuses an unverified copy into $dest." \
				"Stage SHA256SUMS next to the release, or unset PYP_REQUIRE_SIGNATURE."
		fi
		return 0
	fi
	if [ ! -f "$src" ]; then
		np_fail "$NP_VERIFY" \
			"Cannot re-check $name because the source file is missing." \
			"Expected $src." \
			"Download the release again before the root step."
	fi
	expected=$(awk -v n="$name" '$2 == n { print $1; exit }' "$sums")
	if [ -z "$expected" ]; then
		return 0
	fi
	actual=$(np_sha256_file "$src")
	if [ "$actual" != "$expected" ]; then
		np_fail "$NP_VERIFY" \
			"$name changed after it was verified." \
			"Expected $expected, got $actual." \
			"Download the release again. The copy into $dest was not made."
	fi
	np_say "re-hash ok: $name"
}

np_root_run() { # optional phase: early, late, or all
	local only=${1:-all} dir arg phase
	local -a args
	for dir in "$NP_ROOT_DIR"/[0-9][0-9][0-9]; do
		[ -f "$dir/argv" ] || continue
		phase=$(cat "$dir/phase" 2>/dev/null || echo late)
		if [ "$only" != all ] && [ "$phase" != "$only" ]; then
			continue
		fi
		if np_root_is_done "$dir"; then
			if np_use_color; then
				printf '\033[36m[root]\033[0m already done: '
			else
				printf '[root] already done: '
			fi
			np_root_format "$dir/argv"
			printf '\n'
			continue
		fi
		if [ "$(cat "$dir/kind")" = file ]; then
			if np_use_color; then
				printf '\033[36m[root]\033[0m '
			else
				printf '[root] '
			fi
			np_root_format "$dir/argv"
			printf '\n'
			if [ "${NP_ROOT_DRY:-}" = 1 ]; then
				continue
			fi
			np_root_apply_file "$dir"
			continue
		fi
		args=()
		while IFS= read -r -d '' arg; do
			args+=("$arg")
		done < "$dir/argv"
		if np_use_color; then
			printf '\033[36m[root]\033[0m '
		else
			printf '[root] '
		fi
		np_root_format "$dir/argv"
		printf '\n'
		if [ "${NP_ROOT_DRY:-}" = 1 ]; then
			continue
		fi
		# A copy into /usr/bin or systemd is hashed again immediately before it runs.
		np_root_rehash "${args[@]}"
		if [ "$(np_euid)" = 0 ]; then
			case "${args[0]}" in
				mkdir | chown | chmod)
					np_root_squash_probe "$(np_squash_dir "${args[${#args[@]}-1]}")"
					;;
			esac
			"${args[@]}"
		else
			if [ -z "${NP_SUDO:-}" ]; then
				if ! command -v sudo >/dev/null 2>&1; then
					np_fail "$NP_PREFLIGHT" \
						"sudo is not installed, so a privileged step cannot run." \
						"The step is: $(np_root_format "$dir/argv")" \
						"Ask IT to install sudo and add this account to the sudo group, log in as root with su - and re-run this command, or install in user mode."
				fi
				if ! sudo -n -v >/dev/null 2>&1; then
					np_fail "$NP_PREFLIGHT" \
						"sudo needs a password, or this account is not allowed to use it." \
						"A privileged step cannot run unattended." \
						"Ask IT to add this account to the sudo group, log in as root with su - and re-run this command, or install in user mode."
				fi
			fi
			${NP_SUDO:-sudo} -n -- "${args[@]}"
		fi
	done
}

# Write a recorded file as root, then run the command stored with np_root_after.
np_root_apply_file() { # step directory
	local dir=$1 dest mode tmp
	dest=$(cat "$dir/dest")
	mode=$(cat "$dir/mode")
	# The bytes about to be installed stay next to the step, mode 0600, not in /tmp.
	tmp=$(mktemp "$dir/.apply.XXXXXX")
	chmod 600 "$tmp"
	cat "$dir/body" > "$tmp"
	if [ "$(np_euid)" = 0 ]; then
		install -m "$mode" "$tmp" "$dest"
		if [ -f "$dir/after" ]; then
			np_root_load "$dir/after"
			"${NP_ARGV[@]}"
		fi
	else
		if [ -z "${NP_SUDO:-}" ]; then
			if ! command -v sudo >/dev/null 2>&1; then
				rm -f "$tmp"
				np_fail "$NP_PREFLIGHT" \
					"sudo is not installed, so a privileged step cannot run." \
					"The step writes $dest." \
					"Ask IT to install sudo and add this account to the sudo group, log in as root with su - and re-run this command, or install in user mode."
			fi
			if ! sudo -n -v >/dev/null 2>&1; then
				rm -f "$tmp"
				np_fail "$NP_PREFLIGHT" \
					"sudo needs a password, or this account is not allowed to use it." \
					"A privileged step cannot run unattended." \
					"Ask IT to add this account to the sudo group, log in as root with su - and re-run this command, or install in user mode."
			fi
		fi
		${NP_SUDO:-sudo} -n -- install -m "$mode" "$tmp" "$dest"
		if [ -f "$dir/after" ]; then
			np_root_load "$dir/after"
			${NP_SUDO:-sudo} -n -- "${NP_ARGV[@]}"
		fi
	fi
	rm -f "$tmp"
}

# The everyday login that owns program files. A recorded owner wins over SUDO_USER.
np_admin_owner() {
	local owner
	owner=$(np_installed_get owner 2>/dev/null || true)
	if [ -n "$owner" ] && [ "$owner" != "root" ]; then
		printf '%s' "$owner"
		return 0
	fi
	if [ -n "${PYP_ADMIN:-}" ]; then
		printf '%s' "$PYP_ADMIN"
		return 0
	fi
	if [ -n "${SUDO_USER:-}" ] && [ "$SUDO_USER" != "root" ]; then
		printf '%s' "$SUDO_USER"
		return 0
	fi
	return 1
}

# A direct root login (su -, not sudo) is asked who should own the program files.
# Prints the account name. NP_TTY=1 and NP_READ_LINE stand in for a terminal in tests.
np_prompt_admin_owner() {
	local default="" answer
	[ "$(np_euid)" = 0 ] || return 1
	[ "${PYP_ALLOW_ROOT_OWNER:-}" = "true" ] && return 1
	if np_admin_owner >/dev/null 2>&1; then
		return 1
	fi
	if [ "${NP_TTY:-}" != 1 ] && [ ! -t 0 ]; then
		return 1
	fi
	default=${NP_LOGNAME:-}
	if [ -z "$default" ] && command -v logname >/dev/null 2>&1; then
		default=$(logname 2>/dev/null || true)
	fi
	if [ "$default" = "root" ]; then
		default=""
	fi
	if [ -n "$default" ]; then
		np_say "Which everyday login should own nextPYP's program files? [$default]" >&2
	else
		np_say "Which everyday login should own nextPYP's program files?" >&2
	fi
	if [ -n "${NP_READ_LINE+x}" ]; then
		answer=$NP_READ_LINE
	else
		IFS= read -r answer || return 1
	fi
	answer=${answer#"${answer%%[![:space:]]*}"}
	answer=${answer%"${answer##*[![:space:]]}"}
	if [ -z "$answer" ]; then
		answer=$default
	fi
	if [ -z "$answer" ] || [ "$answer" = "root" ]; then
		np_say "Name an everyday login, not root." >&2
		return 1
	fi
	if ! np_valid_account "$answer"; then
		np_say "That name is not an account name." >&2
		return 1
	fi
	if ! np_user_exists "$answer"; then
		np_say "The account $answer was not found." >&2
		return 1
	fi
	printf '%s\n' "$answer"
}

# Owner name of one path. NP_STAT_OWNER replaces stat in tests.
np_path_owner() { # path
	if [ -n "${NP_STAT_OWNER:-}" ]; then
		"$NP_STAT_OWNER" "$1" 2>/dev/null || true
		return 0
	fi
	stat -c '%U' -- "$1" 2>/dev/null || true
}

# Program files, not the service account's local/ or shared/ trees.
# sharedExec containers and workflows are included; they are program files.
np_list_program_files() {
	local p local_dir shared_dir
	[ -n "${NP_HERE:-}" ] && [ -d "$NP_HERE" ] || return 0
	# Always prune local/ and shared/ under NP_HERE by those names. Configured
	# NP_LOCAL / NP_SHARED may name the same trees through another mount
	# (for example /nfs vs /fastrs). find -path is string-exact, so pruning only
	# the config paths would walk the data trees and appear to hang.
	local_dir=${NP_LOCAL:-$NP_HERE/local}
	shared_dir=${NP_SHARED:-$NP_HERE/shared}
	find "$NP_HERE" \
		\( -path "$NP_HERE/local" -o -path "$NP_HERE/local/*" \) -prune -o \
		\( -path "$NP_HERE/shared" -o -path "$NP_HERE/shared/*" \) -prune -o \
		\( -path "$local_dir" -o -path "$local_dir/*" \) -prune -o \
		\( -path "$shared_dir" -o -path "$shared_dir/*" \) -prune -o \
		-print
	case "${NP_SHARED_EXEC:-}" in
		"" | "$NP_HERE" | "$NP_HERE"/*) ;;
		*)
			for p in "$NP_SHARED_EXEC/containers" "$NP_SHARED_EXEC/workflows"; do
				[ -d "$p" ] || continue
				find "$p" -print
			done
			;;
	esac
	p=$(np_config_file 2>/dev/null || true)
	if [ -n "$p" ] && [ -e "$p" ]; then
		case "$p" in
			"$NP_HERE"/*) ;;
			*) printf '%s\n' "$p" ;;
		esac
	fi
}

np_do_chown() { # owner:group, path
	local bin=${NP_CHOWN:-chown}
	if [ -L "$2" ]; then
		"$bin" -h "$1" -- "$2"
	else
		"$bin" "$1" -- "$2"
	fi
}

np_set_installed_owner() { # account
	local file tmp
	file=$(np_installed_file)
	[ -f "$file" ] || return 0
	case "$1" in
		'' | *[!A-Za-z0-9._-]*) return 0 ;;
	esac
	tmp=$(mktemp "$NP_HERE/.installed-owner.XXXXXX")
	if grep -q '^owner[[:space:]]*=' "$file"; then
		awk -v o="$1" '
			/^owner[[:space:]]*=/ { print "owner = \"" o "\""; next }
			{ print }
		' "$file" > "$tmp"
	else
		cat "$file" > "$tmp"
		printf 'owner = "%s"\n' "$1" >> "$tmp"
	fi
	mv -f "$tmp" "$file"
	# mktemp creates the replacement owned by root and mode 0600. The account
	# that continues the upgrade reads this file while swapping the release.
	np_do_chown "$1" "$file" || true
	np_share_admin_file "$file" >/dev/null || chmod 0644 "$file" 2>/dev/null || true
}

# Give root-owned program files to the administrator. local/ and shared/ stay put.
# PYP_ALLOW_ROOT_OWNER=true keeps the legacy root-owned layout.
np_convert_root_install() { # admin account
	local admin=$1 group path found=0
	[ "${PYP_ALLOW_ROOT_OWNER:-}" = "true" ] && return 0
	[ -n "$admin" ] || return 0
	while IFS= read -r path || [ -n "$path" ]; do
		[ -n "$path" ] || continue
		[ "$(np_path_owner "$path")" = "root" ] || continue
		found=1
	done < <(np_list_program_files)
	[ "$found" = 1 ] || return 0
	group=${PYP_ADMIN_GROUP:-}
	if [ -z "$group" ]; then
		group=$(id -gn "$admin" 2>/dev/null || true)
	fi
	[ -n "$group" ] || group=$admin
	np_say "Converting a root-owned install to admin-owned. This happens once."
	while IFS= read -r path || [ -n "$path" ]; do
		[ -n "$path" ] || continue
		[ "$(np_path_owner "$path")" = "root" ] || continue
		np_do_chown "$admin:$group" "$path" || np_warn "could not give $path to $admin"
	done < <(np_list_program_files)
	np_set_installed_owner "$admin"
}

# layout: admin-owned, layout: root-owned, or a mixed-ownership warning.
np_doctor_ownership() {
	local path owner root_n=0 other_n=0 recorded
	while IFS= read -r path || [ -n "$path" ]; do
		[ -n "$path" ] || continue
		owner=$(np_path_owner "$path")
		[ -n "$owner" ] || continue
		if [ "$owner" = "root" ]; then
			root_n=$((root_n + 1))
		else
			other_n=$((other_n + 1))
		fi
	done < <(np_list_program_files)
	if [ "$root_n" -gt 0 ] && [ "$other_n" -gt 0 ]; then
		# A fresh root install is mixed until the first upgrade: root wrote the
		# program files, and the administrator owns others such as sharedExec.
		# The warning stays. It does not fail doctor.
		np_warn "This install has mixed ownership. $root_n program files belong to root and $other_n do not."
		np_say "The next upgrade gives the root-owned program files to the administrator. It does not change local/ or shared/."
		return 0
	fi
	if [ "$root_n" -gt 0 ]; then
		np_say "layout: root-owned"
		recorded=$(np_installed_get owner 2>/dev/null || true)
		if [ -n "$recorded" ] && [ "$recorded" != "root" ]; then
			np_problem "Program files belong to root, but the recorded owner is $recorded."
			return 1
		fi
		return 0
	fi
	if [ "$other_n" -gt 0 ]; then
		np_say "layout: admin-owned"
	fi
	return 0
}

# When this process is root, continue the unprivileged work as the recorded owner.
# Service stop and start still go through sudo. PYP_ALLOW_ROOT_OWNER=true keeps root.
np_reexec_as_owner() {
	local owner
	[ "$(np_euid)" = 0 ] || return 0
	[ "${PYP_AS_ADMIN:-}" = 1 ] && return 0
	[ "${PYP_ALLOW_ROOT_OWNER:-}" = "true" ] && return 0
	if ! owner=$(np_admin_owner); then
		if owner=$(np_prompt_admin_owner); then
			PYP_ADMIN=$owner
			export PYP_ADMIN
		else
			np_fail "$NP_REFUSED" \
				"This command is running as root, and no everyday login is recorded as the owner." \
				"Program files should belong to an administrator, not to root." \
				"Re-run with PYP_ADMIN=<login>, or with PYP_ALLOW_ROOT_OWNER=true to keep root ownership."
		fi
	fi
	np_valid_account "$owner" || np_fail "$NP_USAGE" \
		"The owner account name is not usable." \
		"Got: $owner" \
		"Set owner in installed.toml or PYP_ADMIN to an account name."
	if [ -z "${NP_SUDO:-}" ] && ! np_user_exists "$owner"; then
		np_fail "$NP_PREFLIGHT" \
			"The owner account $owner does not exist on this machine." \
			"nextPYP would drop to that account for the unprivileged work." \
			"Create the account, or set PYP_ADMIN to one that exists."
	fi
	np_load_paths
	np_convert_root_install "$owner"
	# The running copy is mode 0600 and is created by root. The account that
	# continues cannot execute it, and env would refuse the file. Give it to
	# that account and read it with bash.
	if [ -n "${NP_EXEC_COPY_PATH:-}" ] && [ -e "$NP_EXEC_COPY_PATH" ]; then
		np_do_chown "$owner" "$NP_EXEC_COPY_PATH" || np_fail "$NP_PREFLIGHT" \
			"Could not give the running copy to $owner." \
			"Expected to change the owner of $NP_EXEC_COPY_PATH." \
			"Run nextpyp upgrade as $owner."
	fi
	np_say "Continuing as $owner. Root is used only for the steps that need it."
	# A second sudo waits for a password on a hidden terminal. setpriv switches
	# the account on this terminal and does not ask again.
	np_reexec_drop "$owner" "$@"
}

# Become the recorded owner and run this same command. Tests set NP_SUDO.
np_reexec_drop() { # owner, arguments
	local owner=$1 key gid groups
	shift
	local -a cmd
	cmd=(env -i "PATH=$PATH" "PYP_AS_ADMIN=1" "NP_EXEC_COPY=1")
	[ -n "${NP_HERE:-}" ] && cmd+=("NP_HERE=$NP_HERE")
	[ -n "${TERM:-}" ] && cmd+=("TERM=$TERM")
	[ -n "${NP_EXEC_COPY_PATH:-}" ] && cmd+=("NP_EXEC_COPY_PATH=$NP_EXEC_COPY_PATH")
	[ -n "${NP_OPS_FILE:-}" ] && cmd+=("NP_OPS_FILE=$NP_OPS_FILE")
	[ -n "${NP_SYSTEMCTL:-}" ] && cmd+=("NP_SYSTEMCTL=$NP_SYSTEMCTL")
	[ -n "${PYP_DIST:-}" ] && cmd+=("PYP_DIST=$PYP_DIST")
	for key in http_proxy https_proxy HTTP_PROXY HTTPS_PROXY no_proxy NO_PROXY; do
		[ -n "${!key:-}" ] && cmd+=("$key=${!key}")
	done
	cmd+=("USER=$owner" "LOGNAME=$owner")
	cmd+=(bash "$0" "$@")
	if [ -n "${NP_SUDO:-}" ]; then
		exec "$NP_SUDO" -u "$owner" -- "${cmd[@]}"
	fi
	echo "Switching to $owner."
	gid=$(id -g "$owner" 2>/dev/null || true)
	groups=$(id -G "$owner" 2>/dev/null | tr ' ' ',' || true)
	if [ -n "$gid" ] && [ -n "$groups" ] && command -v setpriv >/dev/null 2>&1 \
		&& setpriv --reuid="$owner" --regid="$gid" --groups="$groups" --inh-caps=-all true >/dev/null 2>&1
	then
		exec setpriv --reuid="$owner" --regid="$gid" --groups="$groups" --inh-caps=-all "${cmd[@]}"
	fi
	if command -v runuser >/dev/null 2>&1 \
		&& command -v timeout >/dev/null 2>&1 \
		&& timeout 5 runuser -u "$owner" -- true >/dev/null 2>&1
	then
		exec runuser -u "$owner" -- "${cmd[@]}"
	fi
	echo "Could not switch to $owner without sudo." >&2
	exec sudo -n -u "$owner" -- "${cmd[@]}"
}

# ID, ID_LIKE, or VERSION_ID from os-release. NP_OS_ID, NP_OS_LIKE, and
# NP_OS_VERSION replace the file in tests.
np_os_value() { # key
	local key=$1
	case "$key" in
		ID)
			if [ -n "${NP_OS_ID+x}" ]; then
				printf '%s\n' "$NP_OS_ID"
				return 0
			fi
			;;
		ID_LIKE)
			if [ -n "${NP_OS_LIKE+x}" ]; then
				printf '%s\n' "$NP_OS_LIKE"
				return 0
			fi
			;;
		VERSION_ID)
			if [ -n "${NP_OS_VERSION+x}" ]; then
				printf '%s\n' "$NP_OS_VERSION"
				return 0
			fi
			;;
	esac
	[ -r /etc/os-release ] || return 0
	awk -F= -v k="$key" '$1 == k { gsub(/"/, "", $2); print $2; exit }' /etc/os-release
}

# rhel, debian, or unknown. Fedora and Rocky count as rhel. Ubuntu counts as debian.
np_os_family() {
	local id like
	id=$(np_os_value ID)
	like=$(np_os_value ID_LIKE)
	case " $id $like " in
		*" rhel "* | *" centos "* | *" rocky "* | *" almalinux "* | *" fedora "* | *" ol "*)
			printf '%s\n' rhel
			;;
		*" debian "* | *" ubuntu "*)
			printf '%s\n' debian
			;;
		*)
			printf '%s\n' unknown
			;;
	esac
}

# Ubuntu 23.10 and later restrict unprivileged user namespaces until a profile exists.
np_ubuntu_apparmor() {
	local id ver major minor
	id=$(np_os_value ID)
	[ "$id" = ubuntu ] || return 1
	ver=$(np_os_value VERSION_ID)
	major=${ver%%.*}
	minor=${ver#*.}
	minor=${minor%%.*}
	case "$major" in
		'' | *[!0-9]*) return 1 ;;
	esac
	case "$minor" in
		'' | *[!0-9]*) minor=0 ;;
	esac
	if [ "$major" -gt 23 ]; then
		return 0
	fi
	[ "$major" -eq 23 ] && [ "$minor" -ge 10 ]
}

# wget, or curl when wget is absent. NP_HAVE_WGET and NP_HAVE_CURL override the
# lookup in tests: 1 means present, 0 means absent.
np_downloader() {
	if [ "${NP_HAVE_WGET:-}" = 1 ]; then
		printf '%s\n' wget
		return 0
	fi
	if [ "${NP_HAVE_WGET:-}" != 0 ] && command -v wget >/dev/null 2>&1; then
		printf '%s\n' wget
		return 0
	fi
	if [ "${NP_HAVE_CURL:-}" = 1 ]; then
		printf '%s\n' curl
		return 0
	fi
	if [ "${NP_HAVE_CURL:-}" != 0 ] && command -v curl >/dev/null 2>&1; then
		printf '%s\n' curl
		return 0
	fi
	return 1
}

# Package installs requested with PYP_INSTALL_DEPS=true. They run before the download.
# The wizard question that would set this flag is not part of this step.
np_plan_install_deps() {
	local family id ver deb url cache tool
	[ "${PYP_INSTALL_DEPS:-}" = "true" ] || return 0
	family=$(np_os_family)
	id=$(np_os_value ID)
	ver=$NP_APPTAINER_VERSION
	case "$family" in
		rhel)
			np_root_add "Enable the EPEL repository, which provides Apptainer." \
				dnf install -y epel-release
			np_root_when_missing sh -c 'rpm -q epel-release >/dev/null 2>&1 || command -v apptainer >/dev/null 2>&1'
			np_root_phase deps
			if np_downloader >/dev/null; then
				np_root_add "Install Apptainer." \
					dnf install -y apptainer
				np_root_when_missing command -v apptainer
			else
				np_root_add "Install Apptainer and wget." \
					dnf install -y apptainer wget
				np_root_when_missing sh -c 'command -v apptainer >/dev/null 2>&1 && command -v wget >/dev/null 2>&1'
			fi
			np_root_phase deps
			;;
		debian)
			deb="apptainer_${ver}_amd64.deb"
			url="https://github.com/apptainer/apptainer/releases/download/v${ver}/${deb}"
			cache=/var/cache/nextpyp
			tool=$(np_downloader || true)
			if [ -z "$tool" ]; then
				np_root_add "Install wget, used to download Apptainer." \
					apt-get install -y wget
				np_root_when_missing command -v wget
				np_root_phase deps
				tool=wget
			fi
			np_root_add "Create the cache folder for the Apptainer package." \
				mkdir -p -- "$cache"
			np_root_when_missing sh -c "command -v apptainer >/dev/null 2>&1 || test -d '$cache'"
			np_root_phase deps
			if [ "$tool" = curl ]; then
				np_root_add "Download Apptainer ${ver}." \
					curl -fsSL -o "$cache/$deb" "$url"
			else
				np_root_add "Download Apptainer ${ver}." \
					wget -O "$cache/$deb" "$url"
			fi
			np_root_when_missing sh -c "command -v apptainer >/dev/null 2>&1 || test -f '$cache/$deb'"
			np_root_phase deps
			np_root_add "Install Apptainer ${ver}." \
				apt-get install -y "$cache/$deb"
			np_root_when_missing command -v apptainer
			np_root_phase deps
			;;
		*)
			np_warn "PYP_INSTALL_DEPS=true does not know how to install Apptainer on ${id:-this operating system}."
			np_warn "Install Apptainer ${ver} by hand, then re-run ./install. curl can download the files when wget is absent."
			;;
	esac
	if np_ubuntu_apparmor; then
		np_root_write "Install the AppArmor profile so Apptainer can use user namespaces." \
			/etc/apparmor.d/apptainer 644 <<'EOF'
# Permit unprivileged user namespace creation for apptainer starter
abi <abi/4.0>,
include <tunables/global>
profile apptainer /usr/libexec/apptainer/bin/starter{,-suid}
flags=(unconfined) {
  userns,
  # Site-specific additions and overrides. See local/README for details.
  include if exists <local/apptainer>
}
EOF
		np_root_when_missing test -f /etc/apparmor.d/apptainer
		np_root_after systemctl reload apparmor
		np_root_phase deps
	fi
}

# Privileged commands a fresh install needs.
# Root steps for the sudo helper. New installs call this. setuid installs do not.
np_plan_sudo_helper() { # install directory
	local here=$1
	local helper=/usr/libexec/nextpyp/user-processor
	local group=${PYP_USERS_GROUP:-nextpyp-users}
	local service=${PYP_USER:-nextpyp}
	local sg=${PYP_GROUP:-$service}
	local sock=${PYP_LOCAL:-$here/local}/sock
	# install does not create missing parents. Ubuntu often has no /usr/libexec.
	np_root_add "Create the directory for the user-processor helper." \
		install -d -o root -g root -m 0755 -- "$(dirname "$helper")"
	np_root_add "Install the user-processor helper. It is not setuid." \
		install -o root -g root -m 0755 "$here/user-processor" "$helper"
	np_root_when_missing cmp -s "$here/user-processor" "$helper"
	np_root_add "Create the group $group. Membership is who the website may act as." \
		groupadd --system "$group"
	np_root_when_missing getent group "$group"
	np_root_write "Allow $service to run the helper as members of %$group." \
		/etc/sudoers.d/nextpyp 440 <<EOF
Defaults!$helper !requiretty, !use_pty, env_reset
$service ALL=(%$group) NOPASSWD: $helper
EOF
	np_root_after visudo -cf /etc/sudoers.d/nextpyp
	np_root_add "Give $sock to the service group." chgrp "$sg" "$sock"
	np_root_add "Make $sock setgid so a sudo helper's socket stays in the service group." chmod g+s "$sock"
}

# sudo, setuid, or sshkey. Absent means setuid so an existing install is unchanged.
np_config_user_switch() {
	local file line
	if [ -n "${PYP_USER_SWITCH:-}" ]; then
		printf '%s\n' "$PYP_USER_SWITCH"
		return 0
	fi
	file=$(np_config_file 2>/dev/null || true)
	if [ -n "$file" ] && [ -f "$file" ]; then
		line=$(awk '
			/^\[web\]/ { web=1; next }
			/^\[/ { web=0 }
			web && $1 == "userSwitch" {
				gsub(/"/, "", $3)
				print $3
				exit
			}
		' "$file")
		if [ -n "$line" ]; then
			printf '%s\n' "$line"
			return 0
		fi
	fi
	printf '%s\n' setuid
}

np_sudo_user_add() { # username
	local user=$1 group uid helper account
	group=${PYP_USERS_GROUP:-nextpyp-users}
	helper=${NP_HELPER:-/usr/libexec/nextpyp/user-processor}
	account=${PYP_USER:-${srvname:-nextpyp}}
	uid=$(id -u "$user")
	if grep -q "^${group}:" /etc/group 2>/dev/null; then
		gpasswd -a "$user" "$group"
	else
		np_say "$group is a directory group. Add $user there. This command does not change directory groups."
	fi
	if ! np_sudo_check_user "$user" "$uid" "$account" "$helper"; then
		echo "ERROR: $user did not run as uid $uid." >&2
		if [ -n "${NP_SUDO_ERR:-}" ]; then
			printf '%s\n' "$NP_SUDO_ERR" >&2
		fi
		return 1
	fi
	np_say "Added user: $user"
}

np_sudo_check_user() { # user uid account helper
	local user=$1 uid=$2 account=$3 helper=$4 host
	NP_SUDO_ERR=
	if [ -n "${NP_SUDO_CHECK:-}" ]; then
		NP_SUDO_ERR=$("$NP_SUDO_CHECK" "$user" "$uid" "$helper" 2>&1) || return $?
	else
		NP_SUDO_ERR=$(sudo -n -u "$account" -- sudo -n -u "$user" -- "$helper" --expect-uid "$uid" --quiet check 2>&1) || return $?
	fi
	local hosts=${NP_LOGIN_HOSTS:-}
	for host in $hosts; do
		if [ -n "${NP_SUDO_CHECK:-}" ]; then
			NP_SUDO_ERR=$("$NP_SUDO_CHECK" "$user" "$uid" "$helper" "$host" 2>&1) || {
				echo "ERROR: $host refused $user." >&2
				printf '%s\n' "$NP_SUDO_ERR" >&2
				return 1
			}
		else
			NP_SUDO_ERR=$(ssh -o BatchMode=yes -o ConnectTimeout=8 "$host" sudo -n -u "$user" -- "$helper" --expect-uid "$uid" --quiet check 2>&1) || {
				echo "ERROR: $host refused $user." >&2
				printf '%s\n' "$NP_SUDO_ERR" >&2
				return 1
			}
		fi
	done
	return 0
}

np_sudo_user_remove() { # username
	local user=$1 group
	group=${PYP_USERS_GROUP:-nextpyp-users}
	if grep -q "^${group}:" /etc/group 2>/dev/null; then
		gpasswd -d "$user" "$group"
	else
		np_say "$group is a directory group. Remove $user there."
	fi
	np_say "Removed user: $user"
}

# Download or copy the helper and check its sha256. Never install from sharedExecDir.
np_install_login_node() {
	local helper=${NP_LOGIN_HELPER:-} sum=${NP_LOGIN_SHA256:-} dest=/usr/libexec/nextpyp/user-processor got
	if [ -n "$helper" ]; then
		if [ -z "$sum" ]; then
			echo "ERROR: --sha256 is required with --helper." >&2
			return 2
		fi
		got=$(sha256sum "$helper" | awk '{print $1}')
		if [ "$got" != "$sum" ]; then
			echo "ERROR: $helper sha256 is $got, not $sum." >&2
			return 5
		fi
		np_say "Helper sha256 matches."
	else
		echo "ERROR: pass --helper and --sha256, or download the nextpyp-login package." >&2
		echo "       Do not install the helper from the shared executables directory." >&2
		return 3
	fi
	# The same three items the nextpyp-login package carries, with the names this
	# site uses. NP_LOGIN_PREFIX moves /usr and /etc under a scratch directory in tests.
	local prefix=${NP_LOGIN_PREFIX:-} service=${PYP_USER:-nextpyp} group=${PYP_USERS_GROUP:-nextpyp-users}
	local sudoers=$prefix/etc/sudoers.d/nextpyp
	dest=$prefix$dest
	if [ "$(np_euid)" != 0 ]; then
		echo "ERROR: nextpyp install-login-node must run as root." >&2
		echo "       It installs $dest, creates the group $group, and writes $sudoers." >&2
		echo "       Run: sudo nextpyp install-login-node --helper $helper --sha256 $sum" >&2
		return 4
	fi
	np_say "[root] install -o root -g root -m 0755 $helper $dest"
	mkdir -p "$(dirname "$dest")"
	if [ "$(id -u)" = 0 ]; then
		install -o root -g root -m 0755 "$helper" "$dest"
	else
		install -m 0755 "$helper" "$dest"
	fi
	if getent group "$group" >/dev/null 2>&1; then
		np_say "Group $group exists."
	else
		np_say "[root] groupadd --system $group"
		"${NP_GROUPADD:-groupadd}" --system "$group"
	fi
	np_say "[root] write $sudoers"
	mkdir -p "$(dirname "$sudoers")"
	{
		printf 'Defaults!%s !requiretty, !use_pty, env_reset\n' "${dest#"$prefix"}"
		printf '%s ALL=(%%%s) NOPASSWD: %s\n' "$service" "$group" "${dest#"$prefix"}"
	} > "$sudoers.tmp"
	chmod 0440 "$sudoers.tmp"
	if command -v visudo >/dev/null 2>&1 && ! "${NP_VISUDO:-visudo}" -cf "$sudoers.tmp" >/dev/null; then
		rm -f "$sudoers.tmp"
		echo "ERROR: visudo rejected the sudoers rule. Nothing was written to $sudoers." >&2
		return 5
	fi
	mv -f "$sudoers.tmp" "$sudoers"
	np_say "Installed the user-switch helper for $service on this login node."
	np_say "Add each person with: gpasswd -a <user> $group    (or in the directory, when $group is a directory group)"
}

np_migrate_user_switch() {
	local dir user mode
	# The CLI loads paths, but direct callers and an empty NP_SHARED still need
	# sharedDir from config/installed.toml so the user-processors loop runs.
	if [ -z "${NP_SHARED:-}" ] && declare -F np_load_paths >/dev/null; then
		np_load_paths || true
	fi
	mode=$(np_config_user_switch)
	dir=${NP_SHARED:-}/user-processors
	if [ "${1:-}" = --revert ]; then
		if [ ! -d "$dir" ] || ! find "$dir" -name 'user-processor-*' | grep -q .; then
			echo "ERROR: the setuid helpers are already gone, so the old backend cannot be restored." >&2
			return 1
		fi
		np_say "Set web.userSwitch back to setuid while user-processors/ still exists."
		PYP_USER_SWITCH=setuid np_config_set_user_switch setuid
		return 0
	fi
	np_say "Installing the sudo helper and adding each linked user to ${PYP_USERS_GROUP:-nextpyp-users}."
	if [ -d "$dir" ]; then
		for user in "$dir"/user-processor-*; do
			[ -e "$user" ] || continue
			user=$(basename "$user")
			user=${user#user-processor-}
			np_say "Would add $user."
			if [ "${NP_MIGRATE_APPLY:-}" = 1 ]; then
				np_sudo_user_add "$user" || return 1
			fi
		done
	fi
	if [ "${NP_MIGRATE_APPLY:-}" = 1 ]; then
		np_config_set_user_switch sudo
		np_say "web.userSwitch is sudo. The old helpers are still in place."
		np_say "Re-run with NP_MIGRATE_DELETE=1 after the checks pass to remove user-processors/."
		if [ "${NP_MIGRATE_DELETE:-}" = 1 ] && [ -d "$dir" ]; then
			rm -rf "$dir"
			np_say "Removed $dir."
		fi
	else
		np_say "Nothing was changed. Re-run with NP_MIGRATE_APPLY=1 after reviewing the root steps."
	fi
}

np_config_set_user_switch() { # setuid|sudo
	local file value=$1 tmp
	file=$(np_config_file)
	[ -f "$file" ] || return 0
	tmp=$(mktemp "$NP_HERE/.user-switch.XXXXXX")
	chmod 600 "$tmp"
	awk -v value="$value" '
		/^\[web\]/ { web=1; print; next }
		/^\[/ { if (web && !done) { print "userSwitch = \"" value "\""; done=1 }; web=0 }
		web && $1 == "userSwitch" { print "userSwitch = \"" value "\""; done=1; next }
		{ print }
		END { if (web && !done) print "userSwitch = \"" value "\"" }
	' "$file" > "$tmp"
	cat "$tmp" > "$file"
	rm -f "$tmp"
}

np_doctor_user_switch() {
	local mode helper
	mode=$(np_config_user_switch)
	if [ "$mode" = setuid ]; then
		local n=0 f
		if [ -d "${NP_SHARED:-}/user-processors" ]; then
			for f in "$NP_SHARED"/user-processors/user-processor-*; do
				[ -e "$f" ] || continue
				n=$((n + 1))
			done
		fi
		if [ "$n" -gt 1 ]; then
			np_problem "This install uses setuid helpers for $n users. A job can become another linked user. Run nextpyp migrate-user-switch."
			return 1
		fi
		return 0
	fi
	helper=${NP_HELPER:-/usr/libexec/nextpyp/user-processor}
	if [ ! -f "$helper" ]; then
		np_problem "The sudo helper $helper is not installed."
		return 1
	fi
	np_say "user switch: $mode, helper $helper"
	if [ -n "${NP_SUDO_L:-}" ]; then
		if ! "$NP_SUDO_L" "$helper"; then
			np_problem "The service account cannot run $helper through sudo."
			return 1
		fi
	fi
	return 0
}

# Last helper-path sudo lines, without squeue polls, with --env values removed.
np_bundle_sudo_log() { # dest file
	local src=${NP_SUDO_LOG:-} dest=$1 line
	: > "$dest"
	[ -n "$src" ] && [ -f "$src" ] || return 0
	awk '
		/squeue/ { next }
		/user-processor/ {
			line=$0
			out=""
			while (match(line, /--env [^ ]+/)) {
				out = out substr(line, 1, RSTART-1) "--env (redacted)"
				line = substr(line, RSTART+RLENGTH)
			}
			print out line
			if (++n == 200) exit
		}
	' "$src" > "$dest"
}

# Give this folder to the administrator. A home directory is left as it is:
# chown there would change the login's home, and chmod 2775 would open it.
np_plan_admin_ownership() { # path, install directory or storage folder
	local path=$1 what=$2
	if np_path_is_home "$path"; then
		np_warn "$path is an account home directory. Ownership and mode are left unchanged."
		return 0
	fi
	if [ -n "$admin" ]; then
		np_root_add "Give the $what to $admin." chown "$admin:$group" -- "$path"
		np_root_when_owned "$admin" "$group" "$path"
		np_root_phase early
	fi
	if [ -n "${PYP_ADMIN_GROUP:-}" ]; then
		np_root_add "Let the $PYP_ADMIN_GROUP group manage the $what." chmod 2775 -- "$path"
		np_root_when_mode 2775 "$path"
		np_root_phase early
	fi
}

np_plan_install_root_steps() {
	local user=${PYP_USER:-nextpyp} admin=${PYP_ADMIN:-${SUDO_USER:-}} here group
	np_valid_account "$user" || np_fail "$NP_USAGE" \
		"PYP_USER is not an account name." \
		"Got: $user" \
		"Use a name such as nextpyp."
	if [ -n "${PYP_ADMIN_GROUP:-}" ] && ! np_valid_account "$PYP_ADMIN_GROUP"; then
		np_fail "$NP_USAGE" \
			"PYP_ADMIN_GROUP is not a group name." \
			"Got: $PYP_ADMIN_GROUP" \
			"Use the group that should be allowed to manage the install."
	fi
	if [ -n "$admin" ] && ! np_valid_account "$admin"; then
		np_fail "$NP_USAGE" \
			"PYP_ADMIN is not an account name." \
			"Got: $admin" \
			"Use the everyday login that should own the program files."
	fi
	if [ -n "${PYP_STORAGE:-}" ] && ! np_valid_abs_path "$PYP_STORAGE"; then
		np_fail "$NP_USAGE" \
			"PYP_STORAGE must be an absolute path with no control characters." \
			"Got: $PYP_STORAGE" \
			"Set PYP_STORAGE to a folder path."
	fi
	local bindir
	here=${NP_HERE:-$(pwd)}
	group=${PYP_ADMIN_GROUP:-}
	bindir=$(np_command_dir)
	np_root_reset
	np_plan_install_deps
	# First, so the administrator can write the lock, the transcript, and the download.
	np_root_add "Create the install directory." mkdir -p -- "$here"
	np_root_when_missing test -d "$here"
	np_root_phase early
	if [ -n "$admin" ]; then
		if [ -z "$group" ]; then
			group=$(id -gn "$admin" 2>/dev/null || true)
		fi
		[ -n "$group" ] || group=$admin
		np_plan_admin_ownership "$here" "install directory"
	fi
	np_root_add "Create the service account $user when it does not exist." \
		useradd --system --user-group --shell /usr/sbin/nologin "$user"
	np_root_when_missing getent passwd "$user"
	np_root_phase early
	if [ -n "${PYP_STORAGE:-}" ]; then
		np_root_add "Create the storage folder." mkdir -p -- "$PYP_STORAGE"
		np_root_when_missing test -d "$PYP_STORAGE"
		np_root_phase early
		if [ -n "$admin" ] || [ -n "${PYP_ADMIN_GROUP:-}" ]; then
			np_plan_admin_ownership "$PYP_STORAGE" "storage folder"
		fi
	fi
	if [ "$bindir" != /usr/bin ]; then
		np_root_add "Create $bindir because /usr/bin is read-only." mkdir -p -- "$bindir"
		np_root_when_missing test -d "$bindir"
	fi
	np_root_add "Install the nextpyp command." install -m 755 "$here/nextpyp" "$bindir/nextpyp"
	np_root_when_missing cmp -s "$here/nextpyp" "$bindir/nextpyp"
	np_root_add "Install the host processor." install -m 755 "$here/host-processor" "$bindir/nextpyp-host-processor"
	np_root_when_missing cmp -s "$here/host-processor" "$bindir/nextpyp-host-processor"
	if [ "${PYP_USER_SWITCH:-sudo}" != setuid ]; then
		np_plan_sudo_helper "$here"
	fi
	np_root_add "Install the systemd unit." cp "$here/nextPYP.service" /lib/systemd/system/nextPYP.service
	np_root_when_missing test -f /lib/systemd/system/nextPYP.service
	np_root_add "Reload systemd." systemctl daemon-reload
	# Unset means yes. A command-line root install has always enabled the unit.
	if [ "${PYP_USER_SERVICE:-true}" != "false" ]; then
		np_root_add "Enable nextPYP at boot." systemctl enable nextPYP
		np_root_when_missing systemctl is-enabled nextPYP
	fi
}

# Show the install plan and the root steps. Writes nothing in the install directory.
np_install_dry_run() {
	local scratch
	scratch=$(mktemp -d)
	NP_ROOT_PARENT=$scratch
	np_say "Dry run. Nothing will be changed."
	np_say "Install directory: ${NP_HERE:-$(pwd)}"
	np_say "Service account: ${PYP_USER:-nextpyp}"
	if [ -n "${PYP_STORAGE:-}" ]; then
		np_say "Storage: $PYP_STORAGE"
	fi
	np_say "Root steps:"
	np_plan_install_root_steps
	np_root_print
	rm -rf "$NP_ROOT_DIR" "$scratch"
	NP_ROOT_DIR=""
	NP_ROOT_PARENT=""
	np_say "Would write installed.toml and install.env in the install directory."
	np_say "Would download the containers only after the account and folders exist."
	np_say "Nothing was changed."
}

# Show what an upgrade would do. Does not download, stop, or swap.
np_upgrade_dry_run() { # version
	local scratch
	scratch=$(mktemp -d)
	NP_ROOT_PARENT=$scratch
	np_say "Dry run. Nothing will be changed."
	np_say "installed: $(np_installed_get version)"
	np_say "target: $1"
	np_say "staging: $(np_staging_dir "$1")"
	np_plan_install_root_steps
	if np_early_root_pending; then
		np_say "These account and folder steps would run before the download:"
	else
		np_say "Account and folders are already in place."
	fi
	np_root_print
	rm -rf "$NP_ROOT_DIR" "$scratch"
	NP_ROOT_DIR=""
	NP_ROOT_PARENT=""
	np_say "Would download $1, then stop the service, snapshot the database, swap the files, and start."
	np_say "Nothing was changed."
}

# Stop and start are the privileged parts of a rollback. Printing them changes nothing.
np_plan_rollback_root_steps() {
	np_root_reset
	np_root_add "Stop nextPYP before restoring the previous files." systemctl stop nextPYP
	np_root_when_running systemctl is-active --quiet nextPYP
	np_root_phase before
	np_root_add "Start nextPYP after the previous files are restored." systemctl start nextPYP
	np_root_when_missing systemctl is-active --quiet nextPYP
}

np_print_rollback_root_steps() {
	np_plan_rollback_root_steps
	np_root_print
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# Removing the previous container needs root only when this account cannot delete it.
np_print_prune_root_steps() {
	local old file
	np_load_paths
	np_root_reset
	old=$(np_installed_get previousVersion)
	file=$NP_CONTAINERS/pyp-$old.sif
	if [ -n "$old" ] && [ -e "$file" ] && [ ! -w "$NP_CONTAINERS" ]; then
		np_root_add "Remove the previous container. The administrator cannot delete it." rm -f -- "$file"
		np_root_when_missing test ! -e "$file"
	fi
	if [ "${NP_ROOT_N:-0}" = 0 ]; then
		printf '%s\n' '#!/bin/sh'
		printf '%s\n' '# nextpyp prune needs no root. The previous container is removed as the administrator.'
		rm -rf "$NP_ROOT_DIR"
		NP_ROOT_DIR=""
		return 0
	fi
	np_root_print
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# Printed for review. Changes nothing.
np_install_root_steps() {
	np_plan_install_root_steps
	np_root_print
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# 0 when a step of this phase still has to run.
np_phase_pending() { # early, deps, or before
	local want=$1 dir phase
	for dir in "$NP_ROOT_DIR"/[0-9][0-9][0-9]; do
		[ -f "$dir/phase" ] || continue
		phase=$(cat "$dir/phase")
		[ "$phase" = "$want" ] || continue
		if ! np_root_is_done "$dir"; then
			return 0
		fi
	done
	return 1
}

# 0 when an account or folder step still has to run.
np_early_root_pending() {
	np_phase_pending early
}

# Last digit of a numeric mode. r needs other-read. x needs other-search.
np_others_may() { # path, r|x
	local path=$1 want=$2 mode other
	[ -e "$path" ] || return 1
	mode=$(stat -c '%a' "$path" 2>/dev/null || true)
	other=${mode: -1}
	case "$want:$other" in
		r:[4567] | x:[1357]) return 0 ;;
	esac
	return 1
}

# The package step only checks that the apptainer command exists. A root install
# can read a private configuration that the account running nextPYP cannot.
np_require_apptainer() {
	local bin=${NP_APPTAINER:-apptainer} conf=${NP_APPTAINER_CONF:-/etc/apptainer/apptainer.conf}
	local dir out rc=0
	if ! command -v "$bin" >/dev/null 2>&1 && [ ! -x "$bin" ]; then
		np_fail "$NP_PREFLIGHT" \
			"Apptainer is not installed." \
			"nextPYP runs inside an Apptainer container." \
			"Re-run ./install with PYP_INSTALL_DEPS=true, or install Apptainer ${NP_APPTAINER_VERSION}."
	fi
	out=$("$bin" --version 2>&1) || rc=$?
	if [ "$rc" != 0 ]; then
		[ -n "$out" ] || out="apptainer --version exited $rc."
		np_fail "$NP_PREFLIGHT" \
			"Apptainer is installed, but it does not run." \
			"$(np_clean_note "$out")" \
			"Remove /etc/apptainer and /etc/singularity, then reinstall Apptainer ${NP_APPTAINER_VERSION} and run apptainer --version as the account that will use nextPYP."
	fi
	if [ "$(np_euid)" = 0 ] && [ -e "$conf" ]; then
		dir=$(dirname "$conf")
		if ! np_others_may "$dir" x || ! np_others_may "$conf" r; then
			np_fail "$NP_PREFLIGHT" \
				"Apptainer runs as root, but its configuration is not readable by other accounts." \
				"$dir is mode $(stat -c '%a' "$dir" 2>/dev/null || echo unknown) and $conf is mode $(stat -c '%a' "$conf" 2>/dev/null || echo unknown)." \
				"chmod 755 $dir && chmod 644 $conf, then run apptainer --version as the account that will use nextPYP."
		fi
	fi
	np_say "Apptainer: $(np_clean_note "$out")"
}

# Install Apptainer and wget when PYP_INSTALL_DEPS=true. Other root steps are left for later.
np_run_install_deps() {
	[ "${PYP_INSTALL_DEPS:-}" = "true" ] || return 0
	np_plan_install_root_steps
	if ! np_phase_pending deps; then
		rm -rf "$NP_ROOT_DIR"
		NP_ROOT_DIR=""
		return 0
	fi
	if np_downloader >/dev/null; then
		np_say "Installing Apptainer $NP_APPTAINER_VERSION before the download."
	else
		np_say "Installing Apptainer $NP_APPTAINER_VERSION and wget before the download."
	fi
	if [ "$(np_euid)" != 0 ]; then
		np_sudo_keepalive_start
	fi
	np_root_run deps
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# The user-switch helper, its group, and the sudoers drop-in. These need the downloaded
# helper and the local/sock folder, so they run after the files are in place.
# A setuid install does not get them. Steps that are already done are skipped.
np_run_sudo_helper_steps() { # install directory
	[ "${PYP_USER_SWITCH:-sudo}" != setuid ] || return 0
	np_root_reset
	np_plan_sudo_helper "$1"
	np_say "Installing the user-switch helper and its sudoers rule."
	if [ "$(np_euid)" != 0 ]; then
		np_sudo_keepalive_start
	fi
	np_root_run all
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# Account and folder steps, before any download. Steps that are already done are skipped.
np_run_early_root_steps() {
	np_plan_install_root_steps
	if ! np_early_root_pending; then
		rm -rf "$NP_ROOT_DIR"
		NP_ROOT_DIR=""
		return 0
	fi
	np_say "Creating the account and folders before the download."
	if [ "$(np_euid)" != 0 ]; then
		np_sudo_keepalive_start
	fi
	np_root_run early
	rm -rf "$NP_ROOT_DIR"
	NP_ROOT_DIR=""
}

# Check, then start (or restart when already running). A failed check must not
# start the service. ./install --replace publishes new program files under a
# live unit; systemctl start is a no-op then, so restart is required.
# NP_SYSTEMCTL replaces systemctl. NP_SKIP_CHECK=1 skips the check.
np_install_start_service() { # unit, nextpyp
	local unit=$1 nextpyp=$2
	if [ "${NP_SKIP_CHECK:-}" != 1 ]; then
		np_say "Checking the installation before starting it."
		if ! "$nextpyp" check; then
			np_fail "$NP_PREFLIGHT" \
				"nextpyp check failed. The service was not started." \
				"Starting it would bring up an installation that is not ready." \
				"Fix the problem, then run: systemctl start $unit"
		fi
	fi
	if np_systemctl is-active --quiet "$unit" 2>/dev/null; then
		np_say "Restarting $unit so it loads the new program files."
		if ! np_systemctl restart "$unit"; then
			np_fail "$NP_HEALTH" \
				"nextPYP did not restart." \
				"The new program files are installed, but the previous instance is still running." \
				"Run: systemctl restart $unit"
		fi
	elif ! np_systemctl start "$unit"; then
		np_fail "$NP_HEALTH" \
			"nextPYP did not start." \
			"systemd reported a failure after the check passed." \
			"Run: nextpyp logs"
	fi
	# The service starts nextpyp with no terminal, so the countdown would be
	# written to the journal. The installer sets NP_INSTALL_WAIT=1 so the
	# countdown is printed here, where it is being watched.
	if [ "${NP_INSTALL_WAIT:-}" != 1 ] || [ "${NP_SKIP_HEALTH:-}" = 1 ]; then
		return 0
	fi
	if [ ! -f "$(np_config_file)" ]; then
		return 0
	fi
	if [ -z "${NP_HEALTH_MAX:-}" ]; then
		NP_HEALTH_MAX=180
	fi
	if ! np_health_poll; then
		np_health_timeout
	fi
}

# One hidden folder per replace, so the install directory is not filled with
# name.previous-<pid> copies. NP_PREVIOUS_ID keeps every file from one run together.
np_aside_dest() { # tree root, live path
	local root=$1 live=$2 id
	id=${NP_PREVIOUS_ID:-$$}
	printf '%s/.previous/%s/%s' "$root" "$id" "${live#"$root"/}"
}

# Move staged files that the built-in list did not already publish.
np_install_publish_dir() { # staged directory, live directory, tree root
	local src=$1 destroot=$2 root=${3:-$2} rel final dest
	[ -d "$src" ] || return 0
	while IFS= read -r rel || [ -n "$rel" ]; do
		[ -n "$rel" ] || continue
		[ -f "$src/$rel" ] || continue
		final=$destroot/$rel
		if [ -e "$final" ]; then
			if [ "${NP_FORCE:-}" = 1 ]; then
				dest=$(np_aside_dest "$root" "$final")
				np_say "Replacing $final. The previous file is $dest."
				mkdir -p "$(dirname "$dest")"
				mv -f "$final" "$dest"
			else
				np_warn "$final already exists and was not replaced. The new file remains at $src/$rel. Run ./install --replace to replace it."
				continue
			fi
		fi
		mkdir -p "$(dirname "$final")"
		mv -f "$src/$rel" "$final"
	done < <(find "$src" -type f -printf '%P\n')
}

# Move a finished staging tree into the live install. Existing files stay put.
np_install_publish_tree() { # here, version, shared-exec
	local here=$1 ver=$2 execdir=$3 stage cstage rel final live dest
	stage=$here/.staging/$ver
	cstage=$execdir/containers/.staging/$ver
	for rel in nextPYP.sif host-processor user-processor nextpyp uninstall install-rprox \
		reverse-proxy.sif startrprox stoprprox uninstall-rprox \
		lib/nextpyp-ops.sh lib/nextpyp-phase2.sh nextpyp-config \
		workflows/spr_tutorial.toml workflows/tomo_tutorial.toml workflows/class_tutorial.toml \
		templates/default.peb
	do
		[ -f "$stage/$rel" ] || continue
		final=$here/$rel
		if [ -e "$final" ]; then
			if [ "${NP_FORCE:-}" = 1 ]; then
				dest=$(np_aside_dest "$here" "$final")
				np_say "Replacing $final. The previous file is $dest."
				mkdir -p "$(dirname "$dest")"
				mv -f "$final" "$dest"
			else
				np_warn "$final already exists and was not replaced. The new file remains at $stage/$rel. Run ./install --replace to replace it."
				continue
			fi
		fi
		mkdir -p "$(dirname "$final")"
		mv -f "$stage/$rel" "$final"
	done
	np_install_publish_dir "$stage/workflows" "$here/workflows" "$here"
	np_install_publish_dir "$stage/templates" "$here/templates" "$here"
	np_install_publish_dir "$stage/cli" "$here/cli" "$here"
	if [ -f "$cstage/pyp.sif" ]; then
		np_as_dir_owner "$execdir/containers" mkdir -p "$execdir/containers" || np_fail "$NP_PREFLIGHT" \
			"Could not create $execdir/containers." \
			"The account that owns this folder could not write there." \
			"The staged container was kept at $cstage/pyp.sif."
		final=$execdir/containers/pyp-$ver.sif
		placed=0
		if [ -e "$final" ] && [ "${NP_FORCE:-}" = 1 ]; then
			dest=$(np_aside_dest "$execdir/containers" "$final")
			np_say "Replacing $final. The previous file is $dest."
			np_as_dir_owner "$execdir/containers" mkdir -p "$(dirname "$dest")" || np_fail "$NP_PREFLIGHT" \
				"Could not create $(dirname "$dest")." \
				"The account that owns this folder could not write there." \
				"The staged container was kept at $cstage/pyp.sif."
			np_as_dir_owner "$execdir/containers" mv -f "$final" "$dest" || np_fail "$NP_PREFLIGHT" \
				"Could not move the previous container aside." \
				"Expected to move $final to $dest." \
				"The staged container was kept at $cstage/pyp.sif."
			placed=1
		elif [ -e "$final" ]; then
			np_warn "$final already exists and was not replaced. Run ./install --replace to replace it."
		else
			placed=1
		fi
		if [ "$placed" = 1 ]; then
			np_as_dir_owner "$execdir/containers" mv -f "$cstage/pyp.sif" "$final" || np_fail "$NP_PREFLIGHT" \
				"Could not install the compute container in $execdir/containers." \
				"Root cannot rename files on a root_squash export. This step runs as the folder owner." \
				"The staged container was kept at $cstage/pyp.sif. Re-run ./install --replace."
			np_as_dir_owner "$execdir/containers" chmod 0444 "$final" || true
			live=$execdir/containers/pyp.sif
			if [ -f "$live" ] && [ ! -L "$live" ]; then
				dest=$(np_aside_dest "$execdir/containers" "$live")
				np_warn "Moving the existing pyp.sif aside to $dest"
				np_as_dir_owner "$execdir/containers" mkdir -p "$(dirname "$dest")" || np_fail "$NP_PREFLIGHT" \
					"Could not create $(dirname "$dest")." \
					"The account that owns this folder could not write there." \
					"The new container is $final. The live pyp.sif was left unchanged."
				np_as_dir_owner "$execdir/containers" mv -f "$live" "$dest" || np_fail "$NP_PREFLIGHT" \
					"Could not move the existing pyp.sif aside." \
					"Expected to move $live to $dest." \
					"The new container is $final. The live pyp.sif was left unchanged."
			fi
			np_retarget_container "pyp-$ver.sif" "$execdir/containers" || np_fail "$NP_PREFLIGHT" \
				"Could not point pyp.sif at pyp-$ver.sif." \
				"The link in $execdir/containers was not created." \
				"The new container is $final."
		fi
	fi
}

# Wizard, config commands, background fetch, and status.
_np_phase2=${BASH_SOURCE[0]%/*}/nextpyp-phase2.sh
if [ -f "$_np_phase2" ]; then
	# shellcheck source=nextpyp-phase2.sh
	source "$_np_phase2"
fi
unset _np_phase2
