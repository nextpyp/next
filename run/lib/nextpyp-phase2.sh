# Phase 2: wizard, configuration commands, background fetch, status, first-run helpers.
# Sourced by nextpyp-ops.sh. The installer stays POSIX sh and calls these through bash.

# Older than this, doctor warns. The package pin stays NP_APPTAINER_VERSION.
NP_APPTAINER_MIN=1.1.0

np_config_bin() {
	local cand
	if [ -n "${NP_CONFIG_BIN:-}" ]; then
		printf '%s\n' "$NP_CONFIG_BIN"
		return 0
	fi
	cand=$(dirname "${BASH_SOURCE[0]}")/../nextpyp-config
	if [ -f "$cand" ]; then
		printf '%s\n' "$cand"
		return 0
	fi
	if [ -n "${NP_HERE:-}" ] && [ -f "$NP_HERE/nextpyp-config" ]; then
		printf '%s\n' "$NP_HERE/nextpyp-config"
		return 0
	fi
	printf '%s\n' nextpyp-config
}

np_config_target() {
	local file
	file=$(np_config_file)
	[ -f "$file" ] || np_fail "$NP_USAGE" \
		"Configuration file not found." \
		"Looked for $file." \
		"Run this from an installed nextPYP, or pass the file to nextpyp-config directly."
	printf '%s\n' "$file"
}

# Edit a copy. The live file and its backups change only after the editor accepts the result.
np_config_commit() { # editor args after the copy path are in the function via the bin and subcommand
	local file tmp bin rc=0
	file=$(np_config_target)
	bin=$(np_config_bin)
	[ -x "$bin" ] || [ -f "$bin" ] || np_fail "$NP_PREFLIGHT" \
		"The configuration editor is missing." \
		"Expected $bin." \
		"Reinstall nextpyp-config next to the installer."
	np_require_owner
	np_config_lock "$file"
	tmp=$(mktemp "$(dirname -- "$file")/.config.XXXXXX")
	cp -a -- "$file" "$tmp"
	"$bin" "$1" "$tmp" "${@:2}" || rc=$?
	if [ "$rc" != 0 ]; then
		rm -f -- "$tmp"
		return "$rc"
	fi
	np_backup_config "$file"
	cat -- "$tmp" > "$file.tmp-$$"
	cat -- "$file.tmp-$$" > "$file"
	rm -f -- "$tmp" "$file.tmp-$$"
	if [ "${NP_SKIP_CONFIG_CHECK:-}" != 1 ] && [ -n "${NP_SCRIPT:-}" ] && [ -x "$NP_SCRIPT" ]; then
		if ! "$NP_SCRIPT" check; then
			local bak
			bak=$(ls -1t -- "$(dirname -- "$file")"/config.toml.bak-* 2>/dev/null | head -n 1)
			if [ -n "$bak" ]; then
				cat -- "$bak" > "$file"
			fi
			np_fail "$NP_VERIFY" \
				"The new configuration failed nextpyp check and the previous file was restored." \
				"The check output is above." \
				"Fix the value and run the same nextpyp config command again."
		fi
	fi
	return 0
}

np_config_show() {
	local file bin
	file=$(np_config_target)
	bin=$(np_config_bin)
	"$bin" show "$file"
}

np_config_get() {
	local file bin
	[ -n "${1:-}" ] || np_fail "$NP_USAGE" "Missing key." "nextpyp config get needs a key such as web.auth." "Run: nextpyp config get web.auth"
	file=$(np_config_target)
	bin=$(np_config_bin)
	"$bin" get "$file" "$1"
}

np_config_set() {
	local key=${1:-} value=${2:-} restart=${3:-}
	[ -n "$key" ] || np_fail "$NP_USAGE" "Missing key." "Usage: nextpyp config set <key> <value>" "Run: nextpyp config set web.auth login"
	np_config_commit set "$key" "$value" || return $?
	np_config_secret_mode "$(np_config_target)" || true
	if [ "$restart" = "--restart" ]; then
		np_say "[root] nextpyp restart"
		"${NP_SCRIPT:-nextpyp}" restart
	else
		np_say "restart required: nextpyp restart"
	fi
}

np_config_add() {
	np_config_commit add "$1" "$2" || return $?
	np_say "restart required: nextpyp restart"
}

np_config_remove() {
	np_config_commit remove "$1" "$2" || return $?
	np_say "restart required: nextpyp restart"
}

np_config_unset() {
	np_config_commit unset "$1" || return $?
	np_say "restart required: nextpyp restart"
}

np_config_validate() {
	local file bin
	file=$(np_config_target)
	bin=$(np_config_bin)
	"$bin" validate "$file"
}

np_config_edit() {
	local file tmp bin editor rc=0
	file=$(np_config_target)
	bin=$(np_config_bin)
	editor=${EDITOR:-vi}
	np_require_owner
	np_config_lock "$file"
	tmp=$(mktemp "$(dirname -- "$file")/.config.XXXXXX")
	cp -a -- "$file" "$tmp"
	while true; do
		"$editor" "$tmp" || rc=$?
		if [ "$rc" != 0 ]; then
			rm -f -- "$tmp"
			np_fail "$NP_USAGE" "The editor exited $rc." "Nothing was installed." "Run nextpyp config edit again."
		fi
		if "$bin" validate "$tmp"; then
			break
		fi
		np_warn "That edit is not valid. The editor will reopen."
		if [ ! -t 0 ]; then
			rm -f -- "$tmp"
			return 2
		fi
	done
	np_backup_config "$file"
	cat -- "$tmp" > "$file"
	rm -f -- "$tmp"
	np_say "restart required: nextpyp restart"
}

np_config_apply() {
	local pending file line key value user when bin
	np_load_paths
	pending=${NP_LOCAL:-}/pending/config.toml
	[ -f "$pending" ] || np_fail "$NP_USAGE" \
		"No pending configuration." \
		"Nothing is waiting in ${NP_LOCAL:-local}/pending/config.toml." \
		"Change a setting on the Setup tab, or run nextpyp config set."
	np_pending_config_warn || true
	user=$(grep -m1 '^# user = ' "$pending" | sed 's/^# user = //')
	when=$(grep -m1 '^# time = ' "$pending" | sed 's/^# time = //')
	np_say "Pending configuration from ${user:-unknown} at ${when:-unknown}."
	np_config_diff "$(np_config_file)" "$pending" || true
	if [ -t 0 ] && [ "${PYP_YES:-}" != 1 ] && [ "${PYP_YES:-}" != true ]; then
		printf 'Apply these changes? [y/N]:\n' >&2
		IFS= read -r line || line=
		case "$line" in
			y | Y | yes | YES) ;;
			*) np_say "Nothing applied."; return 0 ;;
		esac
	fi
	file=$(np_config_target)
	bin=$(np_config_bin)
	while IFS= read -r line || [ -n "$line" ]; do
		case "$line" in
			"" | \#*) continue ;;
			*=*) ;;
			*) continue ;;
		esac
		key=${line%%=*}
		key=${key//[[:space:]]/}
		value=${line#*=}
		value=$(printf '%s' "$value" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"//' -e 's/"$//' -e "s/^'//" -e "s/'$//")
		NP_PENDING=1 np_config_commit set "$key" "$value" || return $?
	done < "$pending"
	rm -f -- "$pending"
	np_say "Applied the pending configuration and removed $pending."
	np_say "restart required: nextpyp restart"
}

np_config_migrate() {
	local rules file
	rules=${1:-}
	if [ -z "$rules" ]; then
		rules=${NP_MIGRATIONS:-${NP_HERE:-}/releases.toml}
	fi
	[ -f "$rules" ] || np_fail "$NP_USAGE" \
		"No migration rules." \
		"Looked for $rules." \
		"Pass the release-notes file: nextpyp config migrate <file>"
	file=$(np_config_target)
	np_require_owner
	if [ -t 0 ] && [ "${PYP_YES:-}" != 1 ]; then
		np_say "Migrations in $rules rename keys only."
		printf 'Apply migrations? [y/N]:\n' >&2
		IFS= read -r line || line=
		case "$line" in
			y | Y | yes | YES) ;;
			*) np_say "Nothing migrated."; return 0 ;;
		esac
	fi
	np_backup_config "$file"
	"$(np_config_bin)" migrate "$file" "$rules"
	np_say "restart required: nextpyp restart"
}

# Refuse an open website with no login unless the administrator set the override.
np_remote_auth_guard() {
	# A cluster's compute nodes reach the website over the network. A website
	# bound to 127.0.0.1 would accept jobs it can never hear back from.
	if [ "${PYP_REMOTE:-}" = "false" ] && [ -n "${PYP_SLURM_HOST:-}" ]; then
		np_fail "$NP_USAGE" \
			"PYP_REMOTE=false with a SLURM login host." \
			"Compute nodes on $PYP_SLURM_HOST must reach this website, and 127.0.0.1 is this machine only." \
			"Set PYP_REMOTE=true with PYP_AUTH=login, or drop PYP_SLURM_HOST for a workstation install."
	fi
	[ "${PYP_REMOTE:-}" = "true" ] || return 0
	case "${PYP_AUTH:-none}" in
		none | "")
			if [ "${PYP_REMOTE_UNAUTHENTICATED_OK:-}" != "true" ]; then
				np_fail "$NP_REFUSED" \
					"Remote access without a login is refused." \
					"PYP_REMOTE=true would publish an unauthenticated website on the network." \
					"Set PYP_AUTH=login, or set PYP_REMOTE_UNAUTHENTICATED_OK=true if you mean to."
			fi
			;;
	esac
	PYP_HOST=${PYP_HOST:-0.0.0.0} np_resolve_web_host >/dev/null
}

np_bind_denied() {
	case "$1" in
		/ | /bin | /bin/* | /dev | /dev/* | /etc | /etc/* | /lib | /lib/* | /lib64 | /lib64/* \
			| /opt | /opt/* | /proc | /proc/* | /root | /root/* | /run | /run/* | /sbin | /sbin/* \
			| /sys | /sys/* | /usr | /usr/* | /var | /var/* | /tmp | /var/tmp)
			return 0
			;;
	esac
	return 1
}

np_quote_list() { # colon-separated words
	local old=$1 p first=1
	[ -n "$old" ] || { printf '[]'; return 0; }
	printf '['
	while [ -n "$old" ]; do
		case "$old" in
			*:*) p=${old%%:*}; old=${old#*:} ;;
			*) p=$old; old= ;;
		esac
		if [ "$first" = 1 ]; then
			first=0
		else
			printf ', '
		fi
		printf "'%s'" "$p"
	done
	printf ']'
}

np_format_binds() {
	local old=${PYP_BINDS:-} p first=1
	local -a parts=()
	[ -n "$old" ] || { printf '[]'; return 0; }
	# Check every path before printing. A failure here runs inside $(...), and
	# an opening "[" already sent would be saved into config.toml with no "]".
	while [ -n "$old" ]; do
		case "$old" in
			*:*) p=${old%%:*}; old=${old#*:} ;;
			*) p=$old; old= ;;
		esac
		case "$p" in
			"" | /*) ;;
			*) np_fail "$NP_USAGE" "A data folder must be an absolute path." "Got: $p" "Use a path that starts with /." ;;
		esac
		if np_bind_denied "$p"; then
			np_fail "$NP_REFUSED" \
				"$p is not allowed as a data folder." \
				"It covers a system directory." \
				"Choose the folder that holds the microscopy data, or leave the data folders blank."
		fi
		parts+=("$p")
	done
	printf '['
	for p in "${parts[@]}"; do
		if [ "$first" = 1 ]; then
			first=0
		else
			printf ', '
		fi
		printf "'%s'" "$p"
	done
	printf ']'
}

# The key np_slurm_ssh will use for the service account: id_ed25519, which it creates
# when no key exists, or the one that is already there. Empty when only id_rsa exists,
# because that is the website's own default. Empty when the home is unknown.
np_slurm_key_path() {
	local home=${NP_SERVICE_HOME:-}
	[ -n "$home" ] || return 0
	if [ -f "$home/.ssh/id_ed25519" ] || [ ! -f "$home/.ssh/id_rsa" ]; then
		printf '%s\n' "$home/.ssh/id_ed25519"
	fi
}

# Fresh config.toml. With no extra PYP_* settings the text matches the historical installer.
np_render_config() { # scratch, local, shared, shared-exec, workflows, templates
	local scratchDir=$1 localDir=$2 sharedDataDir=$3 sharedExecDir=$4 workflowDir=$5 templates=${6:-}
	local auth=${PYP_AUTH:-none} host_line="" webhost_line="" binds key
	np_remote_auth_guard
	# np_fail exits the command substitution, not this function. Keep that status
	# so a refused folder is not written into config.toml.
	binds=$(np_format_binds) || return $?
	if [ "${PYP_REMOTE:-}" = "true" ]; then
		host_line="host = '0.0.0.0'"
	elif [ -n "${PYP_HOST:-}" ]; then
		host_line="host = '$PYP_HOST'"
	fi
	if [ "${PYP_AUTH:-}" = "reverse-proxy" ]; then
		host_line="host = '$(PYP_HOST=${PYP_HOST:-127.0.0.1} np_resolve_web_host | tail -n 1)'"
	fi
	if [ -n "${PYP_WEBHOST:-}" ]; then
		webhost_line="webhost = '${PYP_WEBHOST}'"
	elif [ -n "${PYP_SLURM_HOST:-}${PYP_SLURM_LOCAL:-}" ]; then
		webhost_line="webhost = 'http://$(hostname -f 2>/dev/null || hostname):8080'"
	fi
	cat << EOF
[pyp]

# fast storage for temporary files, ideally local to the compute node
scratch = '$scratchDir'

# add folder paths into this list to make your data visible to nextPYP
binds = $binds


[web]

EOF
	if [ -n "$host_line" ]; then
		printf '%s\n\n' "$host_line"
	fi
	cat << EOF
# Storage space for website files, database, etc.
# For best performance, this should be on a filesystem local to the web server.
localDir = '$localDir'

# Storage space for files shared between the web server and the data processing jobs.
# This area should have a lot of available space for large files
# and should be writable by the account running nextpyp.
sharedDir = '$sharedDataDir'

# Storage space for the executables needed by data processing jobs,
# and the configuration (like this file) shared between the web server and the data processing jobs.
# This area should be read-only to the account running nextpyp.
sharedExecDir = '$sharedExecDir'

# directories for workflow files
workflowDirs = ['$workflowDir']

EOF
	if [ -n "$webhost_line" ]; then
		printf '%s\n\n' "$webhost_line"
	fi
	cat << EOF
# authentication mode: how to log into the website
# disable authentication entirely in single-user mode
auth = "$auth"

# How the website becomes the linked operating-system user.
# setuid keeps a per-user helper on the shared filesystem.
# sudo is the default for a new install.
userSwitch = "${PYP_USER_SWITCH:-sudo}"

# PATH for commands the sudo helper runs. secure_path omits /usr/local/bin.
jobPath = "${PYP_JOB_PATH:-/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin}"

usersGroup = "${PYP_USERS_GROUP:-nextpyp-users}"
EOF
	if [ -n "${PYP_SLURM_HOST:-}" ] || [ "${PYP_SLURM_LOCAL:-}" = "true" ]; then
		printf '\n[slurm]\n\n'
		printf "templatesDir = '%s'\n" "${templates:-$NP_HERE/templates}"
		if [ "${PYP_SLURM_LOCAL:-}" = "true" ]; then
			printf '%s\n' "# This machine submits with local sbatch. No login host is set."
		else
			printf "host = '%s'\n" "$PYP_SLURM_HOST"
			# The website defaults to ~/.ssh/id_rsa. The installer creates an ed25519
			# key (np_slurm_ssh), so name it here unless only an RSA key exists.
			key=$(np_slurm_key_path)
			if [ -n "$key" ]; then
				printf '%s\n' "# SSH key the website uses to reach the login host."
				printf "key = '%s'\n" "$key"
			fi
		fi
		if [ -n "${PYP_SLURM_PATH:-}" ]; then
			printf "path = '%s'\n" "$PYP_SLURM_PATH"
		fi
	fi
}

# Unset on a fresh command-line install means wait: a script can expect pyp.sif
# when ./install exits. An existing tree already has a website, so the 44 GiB
# container downloads in the background. Any set value, including wait, is kept.
np_fetch_mode() { # install directory
	local here=$1
	if [ -n "${PYP_FETCH:-}" ]; then
		printf '%s\n' "$PYP_FETCH"
		return 0
	fi
	if [ -f "$here/installed.toml" ] || [ -d "$here/local" ] || [ -d "$here/shared" ] || [ -f "$here/config.toml" ]; then
		printf '%s\n' background
	fi
}

# A command-line install skips the wizard, and some defaults then differ from the
# wizard's. Say which ones apply to this run, so a scripted install is not surprised.
np_cli_defaults_note() {
	local -a lines=()
	if [ -z "${PYP_AUTH:-}" ]; then
		lines+=("PYP_AUTH is not set: the website has no login page (auth = \"none\"). The wizard uses login. Set PYP_AUTH=login to match.")
	fi
	if [ -z "${PYP_FETCH:-}" ]; then
		lines+=("PYP_FETCH is not set: this run waits for the 44 GiB compute container. The wizard uses PYP_FETCH=background.")
	fi
	if [ -z "${PYP_CREATE:-}" ]; then
		lines+=("PYP_CREATE is not set: a storage folder that does not exist stops the install. The wizard uses PYP_CREATE=true.")
	fi
	if [ -z "${PYP_INSTALL_DEPS:-}" ] && ! command -v apptainer >/dev/null 2>&1; then
		lines+=("PYP_INSTALL_DEPS is not set and Apptainer is missing: the install stops before the download. The wizard offers to install it; PYP_INSTALL_DEPS=true does the same.")
	fi
	[ "${#lines[@]}" -gt 0 ] || return 0
	np_say "Command-line install. These defaults differ from the wizard's:"
	local line
	for line in "${lines[@]}"; do
		np_say "- $line"
	done
	np_say "Run ./install with no settings in front of it for the wizard. https://nextpyp.app/docs/start/install-wizard.html"
}

np_installer_vars_set() {
	local key
	for key in PYP_USER PYP_GROUP PYP_STORAGE PYP_LOCAL PYP_SHARED_DATA PYP_SHARED_EXEC \
		PYP_SCRATCH PYP_CREATE PYP_DOMAIN PYP_WEBHOST PYP_REMOTE PYP_AUTH PYP_BINDS \
		PYP_SLURM_HOST PYP_SLURM_PATH PYP_SLURM_LOCAL PYP_ADMIN PYP_ADMIN_GROUP \
		PYP_ALLOW_ROOT_OWNER PYP_INSTALL_DEPS PYP_NEW_INSTALL PYP_DIST PYP_FETCH \
		PYP_USER_SERVICE PYP_PROFILE PYP_CONTAINER_SOURCE PYP_NV PYP_ROCM PYP_HOST \
		PYP_TRUSTED_PROXIES
	do
		if [ -n "${!key:-}" ]; then
			return 0
		fi
	done
	return 1
}

# Questions used to carry their own [Y/n]. np_ask also prints the real default,
# so a saved "no" was shown as [Y/n] [N].
np_prompt_without_yesno_hint() {
	case "$1" in
		*' [Y/n]') printf '%s' "${1% \[Y/n\]}" ;;
		*' [y/N]') printf '%s' "${1% \[y/N\]}" ;;
		*) printf '%s' "$1" ;;
	esac
}

# The capital letter is the default. Enter accepts it; the other letter is still an answer.
np_yesno_shown() {
	case "$1" in
		Y) printf '%s\n' 'Y/n' ;;
		*) printf '%s\n' 'y/N' ;;
	esac
}

np_ask() { # prompt, default, optional text shown in the brackets
	local prompt=$1 def=$2 shown=${3:-$2} ans
	prompt=$(np_prompt_without_yesno_hint "$prompt")
	if [ "${PYP_YES:-}" = 1 ] || [ "${PYP_YES:-}" = "true" ]; then
		printf '%s\n' "$def"
		return 0
	fi
	if [ ! -t 0 ]; then
		printf '%s\n' "$def"
		return 0
	fi
	# A newline flushes the prompt. The install log is a pipe, and a prompt
	# with no newline stays in that buffer while read waits for an answer.
	printf '%s [%s]:\n' "$prompt" "$shown" >&2
	IFS= read -r ans || ans=
	if [ -z "$ans" ]; then
		printf '%s\n' "$def"
	else
		printf '%s\n' "$ans"
	fi
}

# Stop a retry loop when --yes already supplied the only answer this run will get.
np_wizard_give_up() {
	if [ "${PYP_YES:-}" = 1 ] || [ "${PYP_YES:-}" = "true" ]; then
		np_fail "$NP_USAGE" \
			"The answer was not valid." \
			"This run accepted the default and cannot ask again." \
			"Set the value with a PYP_ setting, or re-run without --yes."
	fi
}

# Y or N. Anything else is asked again. Enter accepts the default.
np_ask_yesno() { # prompt, default Y or N
	local prompt=$1 def=$2 ans norm
	def=$(printf '%s' "$def" | tr '[:lower:]' '[:upper:]')
	case "$def" in
		Y | YES) def=Y ;;
		*) def=N ;;
	esac
	while true; do
		ans=$(np_ask "$prompt" "$def" "$(np_yesno_shown "$def")")
		norm=$(printf '%s' "$ans" | tr '[:upper:]' '[:lower:]')
		case "$norm" in
			y | yes) printf '%s\n' Y; return 0 ;;
			n | no) printf '%s\n' N; return 0 ;;
		esac
		np_warn "Answer y or n."
		np_wizard_give_up
	done
}

# An absolute path. A relative path is asked again.
np_ask_abs_path() { # prompt, default
	local prompt=$1 def=$2 ans
	while true; do
		ans=$(np_ask "$prompt" "$def")
		case "$ans" in
			/*)
				printf '%s\n' "$ans"
				return 0
				;;
		esac
		np_warn "Enter an absolute path, starting with /."
		np_wizard_give_up
	done
}

# 0 when this user can create the install directory or replace files in it.
# Root is not checked: a root install can write through root-owned directories.
np_can_write_install() { # path
	local dir=$1 parent
	if [ "$(id -u)" = 0 ]; then
		return 0
	fi
	if [ -d "$dir" ]; then
		[ -w "$dir" ]
		return
	fi
	if [ -e "$dir" ]; then
		return 1
	fi
	parent=$dir
	while [ ! -d "$parent" ] && [ "$parent" != "/" ]; do
		parent=$(dirname "$parent")
	done
	[ -w "$parent" ]
}

np_location_ephemeral() {
	case "$1" in
		/tmp | /tmp/* | /var/tmp | /var/tmp/* | */Downloads | */Downloads/*) return 0 ;;
	esac
	if command -v findmnt >/dev/null 2>&1; then
		case "$(findmnt -T "$1" -no FSTYPE 2>/dev/null || true)" in
			tmpfs | devtmpfs) return 0 ;;
		esac
	fi
	return 1
}

np_list_filesystems() {
	if [ -n "${NP_DF:-}" ]; then
		cat "$NP_DF"
		return 0
	fi
	df -Pk -x tmpfs -x devtmpfs 2>/dev/null | awk 'NR>1 { print $1, $6, $2, $4 }'
}

# UID_MIN from login.defs. Accounts at or above this are ordinary logins.
np_login_uid_min() {
	local min=${NP_LOGIN_UID_MIN:-}
	if [ -z "$min" ] && [ -f /etc/login.defs ]; then
		min=$(awk '$1 == "UID_MIN" { print $2; exit }' /etc/login.defs 2>/dev/null || true)
	fi
	case "$min" in
		"" | *[!0-9]*) min=1000 ;;
	esac
	printf '%s\n' "$min"
}

# missing, service, system-login, or login.
# A local service account is a system uid whose shell is nologin or false.
# A directory (LDAP) account used on a cluster is a normal login uid; the
# cluster docs require that form so SSH and shared files use the same name.
# NP_GETENT replaces getent in tests.
np_account_record() { # name
	if [ -n "${NP_GETENT:-}" ]; then
		"$NP_GETENT" passwd "$1" 2>/dev/null || true
		return 0
	fi
	getent passwd "$1" 2>/dev/null || true
}

np_account_kind() { # name
	local row uid shell base min
	row=$(np_account_record "$1")
	[ -n "$row" ] || { printf '%s\n' missing; return 0; }
	uid=$(printf '%s\n' "$row" | cut -d: -f3)
	shell=$(printf '%s\n' "$row" | cut -d: -f7)
	base=$(basename "$shell")
	min=$(np_login_uid_min)
	if [ "$uid" -gt 0 ] && [ "$uid" -lt "$min" ]; then
		case "$base" in
			nologin | false)
				printf '%s\n' service
				return 0
				;;
		esac
		printf '%s\n' system-login
		return 0
	fi
	printf '%s\n' login
}

np_account_field() { # name, field number
	np_account_record "$1" | cut -d: -f"$2"
}

# True when a login-uid account is acceptable as the website service account.
# Cluster installs need a directory account that can SSH to the login node.
np_allow_login_service_account() {
	case "${PYP_ALLOW_LOGIN_SERVICE:-}" in
		true | TRUE | yes | YES | 1) return 0 ;;
	esac
	case "${PYP_PROFILE:-}" in
		cluster) return 0 ;;
	esac
	return 1
}

# Fail when this name is an existing login that this install will not use.
# A missing name will be created as a local system account.
np_require_service_account() { # name
	local kind uid shell
	kind=$(np_account_kind "$1")
	case "$kind" in
		missing | service) return 0 ;;
		system-login)
			uid=$(np_account_field "$1" 3)
			shell=$(np_account_field "$1" 7)
			if np_allow_login_service_account; then
				return 0
			fi
			np_fail "$NP_USAGE" \
				"$1 is a system account (uid $uid) but it can log in." \
				"Its shell is $shell." \
				"A local service account uses nologin or false. Choose another name," \
				"or set PYP_ALLOW_LOGIN_SERVICE=true / PYP_PROFILE=cluster for a directory account."
			;;
		login)
			uid=$(np_account_field "$1" 3)
			if np_allow_login_service_account; then
				return 0
			fi
			np_fail "$NP_USAGE" \
				"$1 is a normal login (uid $uid)." \
				"A local workstation service account should be a system account that cannot log in." \
				"On a cluster, use the directory account and set PYP_PROFILE=cluster," \
				"or set PYP_ALLOW_LOGIN_SERVICE=true."
			;;
	esac
}

# Recommend the largest filesystem with at least 1 TiB. Refuse a root disk under 200 GiB.
np_pick_storage() {
	local src mnt cap free best_cap=0 best="" line
	# Messages go to stderr. The caller captures stdout, and that must be the path only.
	while read -r src mnt cap free; do
		[ -n "$mnt" ] || continue
		np_say "$mnt has $cap KiB capacity and $free KiB free ($src)" >&2
		if [ "$mnt" = "/" ] && [ "$cap" -lt 209715200 ]; then
			np_warn "/ is a system disk under 200 GiB. nextPYP will not use it for data." >&2
			continue
		fi
		if [ "$cap" -ge 1073741824 ] && [ "$cap" -gt "$best_cap" ]; then
			best=$mnt
			best_cap=$cap
		fi
	done < <(np_list_filesystems)
	if [ -z "$best" ]; then
		best=${NP_HERE:-$PWD}
		np_warn "No filesystem has 1 TiB free to recommend. The default is $best." >&2
		PYP_STORAGE_OK=true
		export PYP_STORAGE_OK
	fi
	printf '%s\n' "$best"
}

np_wizard_cluster() {
	if [ -n "${PYP_SLURM_HOST:-}${PYP_SLURM_PATH:-}${PYP_SLURM_LOCAL:-}" ]; then
		return 0
	fi
	if [ "${PYP_PROFILE:-}" = "cluster" ]; then
		return 0
	fi
	if [ "${PYP_PROFILE:-}" = "workstation" ]; then
		return 1
	fi
	command -v sbatch >/dev/null 2>&1
}

# Keys the wizard saves. A later ./install reads them back before asking again.
NP_WIZARD_KEYS="PYP_WIZARD_DONE PYP_INSTALL_DIR PYP_PROFILE PYP_CREATE PYP_USER PYP_GROUP PYP_STORAGE \
PYP_STORAGE_OK PYP_LOCAL PYP_SHARED_DATA PYP_SHARED_EXEC PYP_SCRATCH PYP_BINDS \
PYP_REMOTE PYP_AUTH PYP_WEBHOST PYP_DOMAIN PYP_SLURM_LOCAL PYP_SLURM_HOST \
PYP_SLURM_PATH PYP_FETCH PYP_USER_SERVICE PYP_INSTALL_DEPS \
PYP_CONTAINER_SOURCE PYP_CLI_SHARE"

np_wizard_write() { # file
	local file=$1 key
	: > "$file"
	for key in $NP_WIZARD_KEYS; do
		[ -n "${!key:-}" ] || continue
		printf '%s=%q\n' "$key" "${!key}" >> "$file"
	done
}

# done=1 marks a questionnaire the user accepted. A cancelled one is kept as defaults.
np_wizard_save() { # file, done
	local file=$1 done=$2
	if [ "$done" = 1 ]; then
		PYP_WIZARD_DONE=1
	else
		unset PYP_WIZARD_DONE
	fi
	np_wizard_write "$file"
}

# Fill any wizard answer that this run did not already set. A value on the
# command line wins over the saved file.
np_wizard_load() { # file
	local file=$1 key snapshot
	[ -f "$file" ] || return 0
	snapshot=$(mktemp)
	for key in $NP_WIZARD_KEYS; do
		if [ -n "${!key:-}" ]; then
			printf '%s=%q\n' "$key" "${!key}"
		fi
	done > "$snapshot"
	set -a
	# shellcheck disable=SC1090
	. "$file" || {
		set +a
		rm -f "$snapshot"
		np_warn "Could not read $file. The questions will be asked again."
		return 0
	}
	set +a
	set -a
	# shellcheck disable=SC1090
	. "$snapshot"
	set +a
	rm -f "$snapshot"
}

# 0 when this directory has nextPYP program files and no version record.
# Data folders alone are not a prior install: a new install can adopt them.
np_older_install() { # directory
	local here=$1 name
	[ -n "$here" ] || return 1
	[ -f "$here/installed.toml" ] && return 1
	for name in nextPYP.sif nextpyp host-processor user-processor; do
		if [ -f "$here/$name" ]; then
			return 0
		fi
	done
	return 1
}

# Stop ./install on an older tree. --replace is what moves those files aside.
np_refuse_older_install() { # directory
	# The wizard adopt path also calls this. --replace already asked to replace.
	[ "${NP_FORCE:-}" = 1 ] && return 0
	np_older_install "$1" || return 0
	np_fail "$NP_REFUSED" \
		"This folder already has an older nextPYP installation." \
		"$1 has program files and no version record, so nextpyp upgrade cannot replace them." \
		"Run ./install --replace to replace the program files. The existing config.toml is kept."
}

np_wizard_maybe() { # directory for the answer file's parent
	local here=$1 answers=$1/.wizard.env already=${PYP_WIZARD_DONE:-} preset=0
	# The command was started in another directory and already asked. The answers
	# are in the environment and in .wizard.env. Asking again repeats the wizard.
	if [ "${NP_WIZARD_RAN:-}" = 1 ]; then
		np_wizard_load "$answers"
		return 0
	fi
	if [ "${PYP_NONINTERACTIVE:-}" = 1 ]; then
		if np_location_ephemeral "$here"; then
			np_warn "$here is not a permanent location. A wizard install would offer /opt/nextpyp."
		fi
		return 0
	fi
	# A value set before the file is loaded came from the command line. Values
	# that the file itself fills are defaults for the questions, not a reason to skip them.
	if np_installer_vars_set; then
		preset=1
	fi
	np_wizard_load "$answers"
	if [ "${PYP_WIZARD:-}" != 1 ] && [ "${PYP_WIZARD_DONE:-}" = 1 ]; then
		if [ "$already" != 1 ]; then
			np_say "Using the answers saved in $answers."
			np_say "Run ./install --interactive to change them."
		fi
		return 0
	fi
	if [ -d "$here/local" ] || [ -d "$here/shared" ] || [ -f "$here/config.toml" ]; then
		np_say "Adopting the existing local and shared folders. The fresh-install questions are skipped."
		# Program files from before installed.toml cannot be upgraded in place.
		np_refuse_older_install "$here"
		return 0
	fi
	local explicit=0
	if [ "${PYP_WIZARD:-}" = 1 ] || [ "${PYP_YES:-}" = 1 ] || [ "${PYP_YES:-}" = "true" ]; then
		explicit=1
	fi
	if [ "$explicit" != 1 ]; then
		[ -t 0 ] || return 0
		[ "$preset" = 1 ] && return 0
	fi
	NP_HERE=$here np_run_wizard "$answers"
}

np_run_wizard() {
	local answers=$1 here=${NP_HERE:-$PWD} dir def ans cluster=0 bad oldifs part need_apptainer need_wget
	np_say "nextPYP setup. Press Enter to accept a default. --yes accepts every default."
	need_apptainer=0
	need_wget=0
	command -v apptainer >/dev/null 2>&1 || need_apptainer=1
	np_downloader >/dev/null || need_wget=1
	if [ "$need_apptainer" = 1 ] || [ "$need_wget" = 1 ]; then
		def=Y
		[ "${PYP_INSTALL_DEPS:-}" = "false" ] && def=N
		if [ "$(np_euid)" != 0 ]; then
			np_say "Installing these needs sudo. If this account cannot use sudo, answer n and ask your administrator to install Apptainer first."
		fi
		if [ "$need_apptainer" = 1 ] && [ "$need_wget" = 1 ]; then
			ans=$(np_ask_yesno "Install Apptainer and wget now? [Y/n]" "$def")
		elif [ "$need_apptainer" = 1 ]; then
			ans=$(np_ask_yesno "Install Apptainer now? [Y/n]" "$def")
		else
			ans=$(np_ask_yesno "Install wget now? [Y/n]" "$def")
		fi
		case "$ans" in
			N) PYP_INSTALL_DEPS=false ;;
			*) PYP_INSTALL_DEPS=true ;;
		esac
	fi
	if [ -n "${PYP_INSTALL_DIR:-}" ]; then
		def=$PYP_INSTALL_DIR
	elif np_can_write_install /opt/nextpyp; then
		def=/opt/nextpyp
	else
		def=$here
	fi
	while true; do
		dir=$(np_ask "Install directory" "$def")
		case "$dir" in
			/*) ;;
			*) np_warn "The install directory must be an absolute path."; [ "${PYP_YES:-}" = 1 ] && return 2; continue ;;
		esac
		if np_location_ephemeral "$dir"; then
			np_warn "$dir is not permanent (Downloads, /tmp, or a temporary filesystem)."
			if [ "${PYP_YES:-}" = 1 ] || [ "${PYP_YES:-}" = "true" ]; then
				if np_can_write_install /opt/nextpyp; then
					dir=/opt/nextpyp
					np_say "Using /opt/nextpyp instead."
				else
					np_fail "$NP_USAGE" \
						"$dir is not a permanent install directory." \
						"Downloads and /tmp are cleared." \
						"Choose another directory, or create /opt/nextpyp."
				fi
			else
				ans=$(np_ask_yesno "Use it anyway? [y/N]" "N")
				case "$ans" in
					Y) ;;
					*) continue ;;
				esac
			fi
		fi
		if ! np_can_write_install "$dir"; then
			np_warn "$dir is not writable by $(id -un)."
			np_warn "Choose a directory you can write, or re-run this command with sudo."
			np_wizard_give_up
			continue
		fi
		break
	done
	PYP_INSTALL_DIR=$dir
	PYP_CREATE=true
	# Only root can create a service account. A user-mode install runs as the current login.
	if [ "$(id -u)" = 0 ]; then
		PYP_USER=${PYP_USER:-nextpyp}
	fi
	if np_wizard_cluster; then
		cluster=1
		PYP_PROFILE=cluster
		np_say "This machine has sbatch, so this is a cluster install. SLURM and shared folders follow."
	else
		PYP_PROFILE=workstation
		np_say "This is a workstation install. Cluster questions are skipped."
	fi
	if [ "$(id -u)" = 0 ]; then
		while true; do
			ans=$(np_ask "Service account" "$PYP_USER")
			if ! printf '%s' "$ans" | grep -Eq '^[A-Za-z_][A-Za-z0-9_-]*$'; then
				np_warn "Enter an account name: a letter or underscore, then letters, digits, _ or -."
				np_wizard_give_up
				continue
			fi
			PYP_USER=$ans
			case "$(np_account_kind "$PYP_USER")" in
				missing | service) break ;;
				system-login)
					np_warn "$PYP_USER is a system account (uid $(np_account_field "$PYP_USER" 3)) but its shell is $(np_account_field "$PYP_USER" 7), so it can log in."
					if np_allow_login_service_account; then
						np_say "A cluster install can use that directory account for SSH and shared files."
						break
					fi
					np_warn "A local workstation service account uses nologin or false."
					;;
				login)
					np_warn "$PYP_USER is a normal login (uid $(np_account_field "$PYP_USER" 3))."
					if np_allow_login_service_account; then
						np_say "A cluster install expects a directory account like this, with the same UID on the web server, login node, and shared filesystem."
						break
					fi
					np_warn "On a workstation, prefer a system account that cannot log in. On a cluster, set the profile to cluster first."
					;;
			esac
			# Workstation default stays N. Cluster / override already broke above.
			ans=$(np_ask_yesno "Use ${PYP_USER} anyway? [y/N]" "N")
			case "$ans" in
				Y) break ;;
			esac
			np_wizard_give_up
		done
		# A matching group already exists. Otherwise ask before any group is created.
		if [ -z "${PYP_GROUP:-}" ] && getent group "$PYP_USER" >/dev/null 2>&1; then
			PYP_GROUP=$PYP_USER
		else
			if [ -n "${PYP_GROUP:-}" ]; then
				def=$PYP_GROUP
			else
			def=$(np_account_field "$PYP_USER" 4)
			if [ -n "$def" ]; then
				def=$(getent group "$def" 2>/dev/null | cut -d: -f1)
			fi
			[ -n "$def" ] || def=$PYP_USER
			fi
			while true; do
				ans=$(np_ask "Service group" "$def")
				if ! printf '%s' "$ans" | grep -Eq '^[A-Za-z_][A-Za-z0-9_-]*$'; then
					np_warn "Enter a group name: a letter or underscore, then letters, digits, _ or -."
					np_wizard_give_up
					continue
				fi
				if getent group "$ans" >/dev/null 2>&1; then
					PYP_GROUP=$ans
					break
				fi
				np_warn "Group $ans does not exist."
				ans_yes=$(np_ask_yesno "Create the group ${ans}? [y/N]" "N")
				case "$ans_yes" in
					Y)
						PYP_GROUP=$ans
						break
						;;
				esac
				np_wizard_give_up
			done
		fi
	fi
	if [ "$cluster" = 0 ]; then
		if [ -n "${PYP_STORAGE:-}" ]; then
			def=$PYP_STORAGE
		else
			np_say "Local filesystems:"
			def=$(np_pick_storage)
		fi
		while true; do
			ans=$(np_ask "Storage folder" "$def")
			case "$ans" in
				*" "* | *$'\n'*)
					np_warn "Enter one directory."
					continue
					;;
				/*) ;;
				*) np_warn "Storage must be an absolute path."; continue ;;
			esac
			if [ "$ans" = "/" ]; then
				np_warn "Refusing /. A system disk is not a place for microscopy data."
				[ "${PYP_YES:-}" = 1 ] && return 2
				continue
			fi
			break
		done
		PYP_STORAGE=$ans
	else
		def=${PYP_SHARED_DATA:-/opt/nextpyp/shared}
		PYP_SHARED_DATA=$(np_ask_abs_path "Shared data folder" "$def")
		PYP_SHARED_EXEC=$(np_ask_abs_path "Shared programs folder" "${PYP_SHARED_EXEC:-/opt/nextpyp/sharedExec}")
		PYP_LOCAL=$(np_ask_abs_path "Local website folder" "${PYP_LOCAL:-/opt/nextpyp/local}")
		np_say "Scratch must exist on every compute node. The installer creates it only on this machine."
		while true; do
			ans=$(np_ask_abs_path "Scratch folder (must exist on every node)" "${PYP_SCRATCH:-/scratch/nextpyp}")
			confirm=$(np_ask_yesno "Confirm that path exists on every compute node? [y/N]" "Y")
			case "$confirm" in
				Y) PYP_SCRATCH=$ans; break ;;
				N)
					np_fail "$NP_USAGE" \
						"Scratch was not confirmed." \
						"The path was $ans." \
						"Re-run and confirm the path, or set PYP_SCRATCH."
					;;
			esac
		done
	fi
	while true; do
		ans=$(np_ask "Data folders, separated by colons (blank for none)" "${PYP_BINDS:-}")
		if [ -z "$ans" ]; then
			PYP_BINDS=
			break
		fi
		bad=0
		denied=
		oldifs=$IFS
		IFS=:
		for part in $ans; do
			case "$part" in
				/*) ;;
				*) bad=1 ;;
			esac
			if np_bind_denied "$part"; then
				denied=$part
				bad=1
			fi
		done
		IFS=$oldifs
		if [ "$bad" = 0 ]; then
			PYP_BINDS=$ans
			break
		fi
		if [ -n "$denied" ]; then
			np_warn "$denied is not allowed as a data folder. It covers a system directory."
			np_warn "Choose the folder that holds the microscopy data, or leave this blank."
		else
			np_warn "Each data folder must be an absolute path, separated by colons."
		fi
		np_wizard_give_up
	done
	# Y binds the website to 127.0.0.1: only a browser on this machine can open it.
	# N listens on the network, with a login. A cluster install always listens,
	# because the compute nodes report back to the website over the network.
	if [ "$cluster" = 1 ]; then
		np_say "This is a cluster install, so the website listens on the network for the compute nodes."
		ans=N
	else
		if [ "${PYP_REMOTE:-}" = "true" ]; then
			def=N
		else
			def=Y
		fi
		np_say "Answer Y if you will open nextPYP only in a browser on this computer."
		np_say "Answer N if other computers should reach it; a login page is then required."
		ans=$(np_ask_yesno "Will people use nextPYP only from this computer? [Y/n]" "$def")
	fi
	case "$ans" in
		N)
			PYP_REMOTE=true
			while true; do
				PYP_DOMAIN=$(np_ask "Public domain name for HTTPS (blank for none)" "${PYP_DOMAIN:-}")
				case "$PYP_DOMAIN" in
					*[[:space:]]* | */* | *@*)
						np_warn "Enter a domain name, or leave it blank."
						np_wizard_give_up
						;;
					*) break ;;
				esac
			done
			;;
		*)
			PYP_REMOTE=false
			PYP_AUTH=login
			;;
	esac
	if [ "${PYP_REMOTE:-}" = "true" ] && [ -z "${PYP_AUTH:-}" ]; then
		PYP_AUTH=login
	fi
	PYP_AUTH=${PYP_AUTH:-login}
	if [ "$cluster" = 1 ]; then
		if [ -n "${PYP_SLURM_HOST:-}" ]; then
			def=$PYP_SLURM_HOST
		else
			def=local
		fi
		while true; do
			ans=$(np_ask "SLURM login host, or 'local' if this machine is the controller" "$def")
			case "$ans" in
				local)
					PYP_SLURM_LOCAL=true
					break
					;;
				"" | *[[:space:]/]*)
					np_warn "Enter local, or the login host name."
					np_wizard_give_up
					;;
				*)
					PYP_SLURM_HOST=$ans
					PYP_SLURM_PATH=$(np_ask_abs_path "Folder containing sbatch" "/usr/bin")
					break
					;;
			esac
		done
		while true; do
			ans=$(np_ask "URL the cluster will use" "${PYP_WEBHOST:-http://$(hostname -f 2>/dev/null || hostname):8080}")
			case "$ans" in
				http://* | https://*)
					PYP_WEBHOST=$ans
					break
					;;
			esac
			np_warn "Enter a URL starting with http:// or https://."
			np_wizard_give_up
		done
	fi
	# The service account has no login, so a root install cannot use a user unit.
	# The system unit is still installed either way. This only chooses enable and start.
	case "${PYP_USER_SERVICE:-true}" in
		false) def=N ;;
		*) def=Y ;;
	esac
	if [ "$(id -u)" = 0 ]; then
		ans=$(np_ask_yesno "Start nextPYP now and at boot? [Y/n]" "$def")
	else
		ans=$(np_ask_yesno "Start nextPYP when you log in? [Y/n]" "$def")
	fi
	case "$ans" in
		N) PYP_USER_SERVICE=false ;;
		*) PYP_USER_SERVICE=true ;;
	esac
	PYP_FETCH=background
	np_say "The installer will:"
	if [ "${PYP_INSTALL_DEPS:-}" = "true" ]; then
		if ! command -v apptainer >/dev/null 2>&1; then
			np_say "- Install Apptainer ${NP_APPTAINER_VERSION}"
		fi
		if ! np_downloader >/dev/null; then
			np_say "- Install wget"
		fi
	fi
	if [ "$(id -u)" = 0 ]; then
		case "$(np_account_kind "$PYP_USER")" in
			service) np_say "- Use the existing service account ${PYP_USER}" ;;
			missing) np_say "- Create the service account ${PYP_USER}" ;;
			login | system-login)
				if np_allow_login_service_account; then
					np_say "- Use the existing directory account ${PYP_USER} as the service account"
				else
					np_say "- Use the existing account ${PYP_USER}. It is not a local service account."
				fi
				;;
			*) np_say "- Use the existing account ${PYP_USER}. It is not a service account." ;;
		esac
		if [ -n "${PYP_GROUP:-}" ]; then
			if getent group "$PYP_GROUP" >/dev/null 2>&1; then
				np_say "- Use the service group ${PYP_GROUP}"
			else
				np_say "- Create the service group ${PYP_GROUP}"
			fi
		fi
	else
		np_say "- Run as the current account $(id -un)"
	fi
	np_say "- Install nextPYP in ${PYP_INSTALL_DIR}"
	if [ "$cluster" = 0 ]; then
		np_say "- Store data in ${PYP_STORAGE} (local, shared, and scratch under it)"
	else
		np_say "- Shared data: ${PYP_SHARED_DATA}"
		np_say "- Shared programs: ${PYP_SHARED_EXEC}"
		np_say "- Website files: ${PYP_LOCAL}"
		np_say "- Scratch: ${PYP_SCRATCH}"
		if [ "${PYP_SLURM_LOCAL:-}" = "true" ]; then
			np_say "- Submit jobs to SLURM on this machine"
		else
			np_say "- Submit jobs to SLURM on ${PYP_SLURM_HOST}"
		fi
	fi
	if [ -n "${PYP_BINDS:-}" ]; then
		np_say "- Open these data folders in the container: ${PYP_BINDS}"
	else
		np_say "- Add data folders later with: nextpyp config add pyp.binds <folder>"
	fi
	np_say "- Open the website at ${PYP_WEBHOST:-http://localhost:8080/}"
	if [ "${PYP_REMOTE:-}" = "true" ]; then
		np_say "- Listen on the network. Authentication: ${PYP_AUTH}"
	else
		np_say "- Listen on this computer only. Authentication: ${PYP_AUTH}"
	fi
	np_say "- Download the containers in the background"
	if [ "${PYP_USER_SERVICE:-}" = "true" ]; then
		if [ "$(id -u)" = 0 ]; then
			np_say "- Start nextPYP now and at boot"
		else
			np_say "- Start nextPYP when you log in"
		fi
	fi
	np_say "First login: open that address and create the administrator account."
	ans=$(np_ask_yesno "Proceed? [Y/n]" "Y")
	case "$ans" in
		N)
			np_wizard_save "$answers" 0
			np_fail "$NP_USAGE" \
				"Setup was cancelled." \
				"Your answers were saved in $answers." \
				"Re-run ./install when you are ready. Those answers are the defaults."
			;;
	esac
	np_wizard_save "$answers" 1
	np_say "Saved answers to $answers."
	np_say "The next ./install uses them. Run ./install --interactive to change them."
	if [ ! -f "${here}/install.env" ]; then
		cp -- "$answers" "${here}/install.env" 2>/dev/null || cp -- "$answers" "$answers.install.env"
	fi
}

np_status_text() {
	local ver state free dbkib
	np_load_paths
	ver=$(np_installed_get version)
	printf 'nextPYP status\n'
	printf 'version: %s\n' "${ver:-unknown}"
	printf 'mode: %s\n' "$(np_installed_get mode)"
	if [ -n "${NP_SYSTEMCTL:-}" ]; then
		state=$("$NP_SYSTEMCTL" is-active nextPYP 2>/dev/null || true)
		printf 'service: %s\n' "${state:-unknown}"
	elif command -v systemctl >/dev/null 2>&1; then
		state=$(systemctl is-active nextPYP 2>/dev/null || true)
		printf 'service: %s\n' "${state:-unknown}"
	else
		printf 'service: not managed by systemd\n'
	fi
	if [ -f "$NP_HERE/maintenance" ]; then
		printf 'maintenance: on\n'
	else
		printf 'maintenance: off\n'
	fi
	np_fetch_status_show | sed 's/^/fetch: /'
	if [ -f "${NP_LOCAL:-}/pending/config.toml" ]; then
		printf 'pending config: %s\n' "$NP_LOCAL/pending/config.toml"
	else
		printf 'pending config: none\n'
	fi
	np_report_new_files || true
	free=$(np_free_kib "$NP_CONTAINERS" || true)
	if [ -n "$free" ]; then
		printf 'free space for containers: %s KiB\n' "$free"
		printf 'next upgrade peak is about 120 GiB while the previous container is kept\n'
	fi
	if [ -n "${NP_LOCAL:-}" ] && [ -d "$NP_LOCAL/db" ]; then
		dbkib=$(np_fs_run "$NP_LOCAL/db" du -sk "$NP_LOCAL/db" | awk '{print $1}') || dbkib=
		[ -n "$dbkib" ] && printf 'database: %s KiB\n' "$dbkib"
	fi
	if [ -f "$NP_HERE/installed.toml" ]; then
		printf 'installed at: %s\n' "$(np_installed_get installedAt)"
	fi
	local log
	log=$(ls -1t "$NP_HERE"/logs/upgrade-*.log "$NP_HERE"/logs/install-*.log 2>/dev/null | head -n 1 || true)
	[ -n "$log" ] && printf 'last transcript: %s\n' "$log"
}

np_status() {
	if [ "${1:-}" = "--json" ]; then
		np_status_text | awk '
			BEGIN { print "{" }
			{
				n = index($0, ": ")
				if (n == 0) next
				k = substr($0, 1, n - 1)
				v = substr($0, n + 2)
				gsub(/"/, "\\\"", v)
				gsub(/ /, "_", k)
				printf "  \"%s\": \"%s\",\n", k, v
			}
			END { print "  \"ok\": true }" }
		'
		return 0
	fi
	np_status_text
}

np_fetch_progress_loop() { # partial file
	local part=$1 last=-1 bytes total pct
	total=${NP_FETCH_TOTAL:-0}
	while [ ! -f "${NP_FETCH_DONE:-/nonexistent}" ]; do
		bytes=0
		if [ -f "$part" ]; then
			bytes=$(stat -c '%s' "$part" 2>/dev/null || echo 0)
		elif [ -f "${part%.partial}" ]; then
			bytes=$(stat -c '%s' "${part%.partial}" 2>/dev/null || echo 0)
		fi
		np_write_fetch_status downloading "$bytes" "$total" "" >/dev/null 2>&1 || true
		if [ "$total" -gt 0 ]; then
			pct=$((bytes * 100 / total))
			if [ "$pct" -ge $((last + 5)) ]; then
				np_say "pyp.sif $bytes/$total bytes ${pct}%"
				last=$pct
			fi
		fi
		sleep 2
	done
}

# An older install leaves a regular pyp.sif. Replacing that name with a symlink
# would delete the file. Move it aside first.
np_retire_regular_container() {
	local live=$NP_CONTAINERS/pyp.sif dest
	if [ -f "$live" ] && [ ! -L "$live" ]; then
		dest=$(np_aside_dest "$NP_CONTAINERS" "$live")
		np_say "Moving the existing pyp.sif aside to $dest"
		np_as_dir_owner "$NP_CONTAINERS" mkdir -p "$(dirname "$dest")" || return 1
		np_as_dir_owner "$NP_CONTAINERS" mv -f "$live" "$dest" || return 1
	fi
}

np_publish_fetched_container() { # staged file, version
	local src=$1 ver=$2 final
	final=$NP_CONTAINERS/pyp-$ver.sif
	np_retire_regular_container || return 1
	chmod 0444 "$src" 2>/dev/null || true
	mv -f "$src" "$final"
	np_retarget_container "pyp-$ver.sif" "$NP_CONTAINERS" || return 1
	chmod 0444 "$final" 2>/dev/null || true
	np_say "Compute container is $final"
}

np_fetch_containers() {
	local ver url dest dir partial bytes
	np_load_paths
	np_require_owner
	np_package_fetch_gate
	ver=$(np_installed_get version)
	[ -n "$ver" ] || ver=${NP_VERSION:-testing}
	dir=$NP_CONTAINERS/.staging/$ver
	mkdir -p "$dir"
	# pyp.sif.restage means the published checksum changed. The installed file
	# stays in place until upgrade swaps it; the new copy is only staged.
	local restage=0 keep_live=0
	[ -f "$dir/pyp.sif.restage" ] && restage=1
	# Versioned pyp-$ver.sif or a legacy regular pyp.sif both count as installed.
	# --replace starts nextPYP-fetch while only the legacy name exists
	# (ConditionPathExists=!pyp-$ver.sif). Without this skip, fetch-containers
	# re-downloads under Restart=on-failure even though jobs already use pyp.sif.
	if [ "$restage" = 0 ]; then
		local live kept=0 sums
		live=$(np_installed_container_path "$ver")
		if [ -n "$live" ] && [ -s "$live" ]; then
			sums=${NP_HERE:-}/.staging/$ver/SHA256SUMS
			if [ -f "$sums" ]; then
				np_installed_container_matches "$ver" "$sums" || kept=$?
			fi
			if [ "$kept" = 1 ]; then
				np_say "The installed compute container does not match the release checksum. Downloading it again."
			else
				np_say "Using the compute container already installed at $live"
				if [ ! -f "$NP_CONTAINERS/pyp-$ver.sif" ] && [ -f "$NP_CONTAINERS/pyp.sif" ] && [ ! -L "$NP_CONTAINERS/pyp.sif" ]; then
					chmod 0444 "$NP_CONTAINERS/pyp.sif" 2>/dev/null || true
					np_as_dir_owner "$NP_CONTAINERS" mv -f "$NP_CONTAINERS/pyp.sif" "$NP_CONTAINERS/pyp-$ver.sif" || return 1
				fi
				if [ -f "$NP_CONTAINERS/pyp-$ver.sif" ]; then
					np_retire_regular_container || return 1
					np_retarget_container "pyp-$ver.sif" "$NP_CONTAINERS" || return 1
					bytes=$(stat -L -c '%s' "$NP_CONTAINERS/pyp-$ver.sif" 2>/dev/null || echo 0)
				else
					bytes=$(stat -L -c '%s' "$live" 2>/dev/null || echo 0)
				fi
				np_fetch_mark_verified "$bytes" || true
				return 0
			fi
		fi
	fi
	if [ "$restage" = 1 ] && [ -s "$NP_CONTAINERS/pyp-$ver.sif" ]; then
		keep_live=1
	fi
	partial=$dir/pyp.sif.partial
	dest=$dir/pyp.sif
	url=${PYP_MIRROR:-${PYP_WWW:-https://nextpyp.app/files/pyp/$ver}}/pyp.sif
	local source="" have=0 skip_fetch=0
	if [ -n "${PYP_DIST:-}" ]; then
		source=$PYP_DIST/pyp.sif
	fi
	if ! np_fetch_acquire; then
		np_fetch_say_running "${NP_FETCH_BUSY_PID:-}"
		return 0
	fi
	# Drop the lock on interrupt or crash so a later fetch-status can heal.
	trap 'np_fetch_release' EXIT
	NP_FETCH_TOTAL=$(np_fetch_expected_bytes "$url" "$source")
	# A previous attempt may have left a complete staged file. Reuse it instead of
	# downloading another 44 GiB beside it.
	if [ -s "$dest" ] && [ ! -f "$partial" ]; then
		have=$(stat -c '%s' "$dest" 2>/dev/null || echo 0)
		case "$NP_FETCH_TOTAL" in
			'' | *[!0-9]* | 0) skip_fetch=1 ;;
			*) [ "$have" = "$NP_FETCH_TOTAL" ] && skip_fetch=1 ;;
		esac
		if [ "$skip_fetch" = 1 ]; then
			np_say "Using the compute container already staged at $dest"
		fi
	fi
	if [ "$skip_fetch" = 0 ]; then
		if [ -f "$partial" ]; then
			have=$(stat -c '%s' "$partial" 2>/dev/null || echo 0)
		else
			have=0
		fi
		np_write_fetch_status downloading "$have" "$NP_FETCH_TOTAL" ""
		# Clear the previous run's stop flag before the watcher starts. An empty
		# NP_FETCH_DONE left .done in place, so the watcher exited at once and
		# fetch-status stayed at 0 while wget kept writing the partial file.
		rm -f "$dir/.done"
		NP_FETCH_DONE=$dir/.done np_fetch_progress_loop "$partial" &
		local loop=$!
		if ! np_fetch_file "$url" "$dest" "pyp.sif" 1; then
			touch "$dir/.done"
			wait "$loop" 2>/dev/null || true
			np_write_fetch_status failed 0 0 "download failed" || true
			trap - EXIT
			np_fetch_release
			return 4
		fi
		touch "$dir/.done"
		wait "$loop" 2>/dev/null || true
	fi
	bytes=$(stat -c '%s' "$dest" 2>/dev/null || echo 0)
	np_write_fetch_status verifying 0 "$bytes" ""
	np_say "verifying pyp.sif"
	local expected="" sums actual
	sums=${NP_HERE:-}/.staging/$ver/SHA256SUMS
	if [ -f "$sums" ] && [ ! -r "$sums" ]; then
		# A root install on root_squash left nobody:600. Repair when we can.
		chmod a+r "$sums" 2>/dev/null || true
	fi
	if [ -f "$sums" ] && [ -r "$sums" ]; then
		expected=$(np_manifest_hash "$sums" pyp.sif)
	elif [ -f "$sums" ]; then
		np_warn "Cannot read $sums (permission denied). Continuing without a checksum check."
	fi
	actual=$(np_sha256_file "$dest")
	if [ -n "$expected" ] && [ "$actual" != "$expected" ]; then
		np_write_fetch_status failed "$bytes" "$bytes" "checksum mismatch" || true
		np_warn "Checksum mismatch for pyp.sif."
		np_say "Re-run: nextpyp fetch-containers"
		trap - EXIT
		np_fetch_release
		# Do not return failure: Restart=on-failure would download in a loop.
		return 0
	fi
	if [ "$keep_live" = 1 ]; then
		mv -f "$dest" "$dir/pyp-$ver.sif"
		rm -f "$dir/pyp.sif.restage"
		# Status before the sidecar: a crash must not leave verifying at 100%.
		np_fetch_mark_verified "$bytes" || true
		np_container_record "$dir/pyp-$ver.sif" match "$actual"
		np_say "Staged the updated compute container. Run nextpyp upgrade $ver to install it."
	else
		np_publish_fetched_container "$dest" "$ver" || {
			np_write_fetch_status failed "$bytes" "$bytes" "publish failed" || true
			np_warn "Could not publish the staged compute container."
			np_say "Re-run: nextpyp fetch-containers"
			trap - EXIT
			np_fetch_release
			return 0
		}
		rm -f "$dir/pyp.sif.restage"
		# Publish succeeded: mark verified before the sidecar write.
		np_fetch_mark_verified "$bytes" || true
		np_container_record "$NP_CONTAINERS/pyp-$ver.sif" match "$actual"
	fi
	np_say "container download: verified"
	trap - EXIT
	np_fetch_release
}

np_fetch_status_watch() {
	local path state
	np_load_paths
	np_say "Download continues in the background; press Ctrl-C to leave it running."
	# Replace the status line in place. A leftover width from another progress
	# bar would move the cursor onto the sentence above.
	NP_FETCH_REDRAW=1
	NP_PROGRESS_SHOWN=0
	NP_PROGRESS_WIDTH=0
	while true; do
		np_fetch_status_show || true
		path=$(np_fetch_status_path)
		state=$(np_json_field "$path" state 2>/dev/null || true)
		case "$state" in
			verified | failed)
				np_progress_finish
				return 0
				;;
		esac
		sleep 2
	done
}

np_enable_background_fetch() {
	local watch
	[ "${PYP_FETCH:-}" = "background" ] || return 0
	if [ -n "${NP_HERE:-}" ]; then
		watch="\"$NP_HERE/nextpyp\" fetch-status"
	else
		watch="nextpyp fetch-status"
	fi
	np_say "The compute container is about 44 GiB. This installer will not wait for it."
	np_say "Watch the download with: $watch"
	if np_fetch_is_running; then
		np_fetch_say_running "$(np_fetch_holder_pid 2>/dev/null || true)"
		return 0
	fi
	if [ "${NP_OSCAPS:-}" = "root" ] || [ "$(id -u)" = 0 ]; then
		# The fetch unit has no [Install] section, so enable prints a long notice and
		# does not survive a reboot. --now would also wait here for the whole download.
		np_say "[root] starting the container download in the background"
		np_systemctl start --no-block nextPYP-fetch || np_warn "Could not start nextPYP-fetch. Run: nextpyp fetch-containers"
		# start --no-block succeeds when a condition skips the unit. That happens
		# when an older regular pyp.sif is still treated as a finished download.
		if np_systemctl show -p ConditionResult --value nextPYP-fetch 2>/dev/null | grep -qx no; then
			np_warn "nextPYP-fetch did not start. Its condition says the compute container is already installed."
			np_say "Run: nextpyp fetch-containers"
		fi
		return 0
	fi
	if [ "${NP_USER_SYSTEMD:-}" = 1 ] || { command -v systemctl >/dev/null 2>&1 && systemctl --user show-environment >/dev/null 2>&1; }; then
		# A failed transient unit stays loaded. systemd-run then refuses the same name.
		if "${NP_SYSTEMCTL_USER:-systemctl}" --user cat nextpyp-fetch >/dev/null 2>&1; then
			np_say "Replacing the previous nextpyp-fetch service."
			"${NP_SYSTEMCTL_USER:-systemctl}" --user stop nextpyp-fetch >/dev/null 2>&1 || true
			"${NP_SYSTEMCTL_USER:-systemctl}" --user reset-failed nextpyp-fetch >/dev/null 2>&1 || true
		fi
		"${NP_SYSTEMD_RUN:-systemd-run}" --user --unit nextpyp-fetch "$(np_config_bin >/dev/null; printf '%s' "${NP_SCRIPT:-$NP_HERE/nextpyp}")" fetch-containers \
			|| np_warn "Could not start a user download. Run: nextpyp fetch-containers"
	else
		np_say "Run nextpyp fetch-containers to resume the download. A user service is not available."
	fi
}

np_write_user_unit() {
	local dir=$HOME/.config/systemd/user
	mkdir -p "$dir"
	cat > "$dir/nextpyp.service" << EOF
[Unit]
Description=nextPYP

[Service]
Type=forking
TimeoutStartSec=300
ExecStart=$NP_HERE/nextpyp start
ExecStop=$NP_HERE/nextpyp stop

[Install]
WantedBy=default.target
EOF
	np_say "Wrote $dir/nextpyp.service"
	if command -v systemctl >/dev/null 2>&1; then
		if "${NP_SYSTEMCTL_USER:-systemctl}" --user enable --now nextpyp; then
			command -v loginctl >/dev/null 2>&1 && loginctl enable-linger "$(id -un)" || true
			# The service has no terminal, so the countdown is printed here, as the root install does.
			if [ "${NP_SKIP_HEALTH:-}" != 1 ] && [ -f "$(np_config_file)" ]; then
				[ -n "${NP_HEALTH_MAX:-}" ] || NP_HEALTH_MAX=180
				np_health_poll || np_health_timeout
			fi
		else
			np_warn "Could not enable the user service."
			np_say "Start nextPYP with: $NP_HERE/nextpyp start"
		fi
	else
		np_say "systemd --user is not available. Start nextPYP with: $NP_HERE/nextpyp start"
	fi
}

np_write_logrotate() {
	local dest=${1:-$NP_HERE/nextpyp.logrotate} localdir=${NP_LOCAL:-$NP_HERE/local}
	cat > "$dest" << EOF
$localdir/logs/*.log $localdir/logs/micromon $localdir/logs/superd $localdir/logs/mongod {
    weekly
    rotate 8
    compress
    missingok
    notifempty
    copytruncate
}
EOF
	np_say "Log rotation snippet: $dest"
	if [ "$(id -u)" = 0 ] && [ -d /etc/logrotate.d ]; then
		cp -f "$dest" /etc/logrotate.d/nextpyp
		np_say "[root] Installed /etc/logrotate.d/nextpyp"
	fi
}

np_firewall_rules() {
	local open8080=0
	if [ "${PYP_REMOTE:-}" = "true" ]; then
		case "${PYP_AUTH:-none}" in
			none | "")
				[ "${PYP_REMOTE_UNAUTHENTICATED_OK:-}" = "true" ] && open8080=1
				;;
			*) open8080=1 ;;
		esac
	fi
	np_say "Cloud security groups and a corporate firewall are separate from this machine's firewall."
	if [ "$open8080" = 1 ]; then
		np_say "[root] Open port 8080 for nextPYP."
		if command -v firewall-cmd >/dev/null 2>&1 && systemctl is-active --quiet firewalld 2>/dev/null; then
			firewall-cmd --permanent --add-port=8080/tcp && firewall-cmd --reload
		elif command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q active; then
			ufw allow 8080/tcp
		else
			np_say "No firewalld or ufw is active. Open 8080 yourself if this machine filters it."
		fi
	fi
	if [ -n "${PYP_DOMAIN:-}" ]; then
		np_say "[root] Open http and https for ${PYP_DOMAIN}. Port 80 must be reachable for the certificate."
		np_say "A corporate TLS inspection proxy needs its CA installed with update-ca-trust or ca-certificates."
		if command -v firewall-cmd >/dev/null 2>&1 && systemctl is-active --quiet firewalld 2>/dev/null; then
			firewall-cmd --permanent --add-service=http
			firewall-cmd --permanent --add-service=https
			firewall-cmd --reload
		elif command -v ufw >/dev/null 2>&1 && ufw status 2>/dev/null | grep -q active; then
			ufw allow 80/tcp
			ufw allow 443/tcp
		else
			np_say "No firewalld or ufw is active. Open ports 80 and 443 yourself."
		fi
	fi
}

np_install_rprox_inline() {
	[ -n "${PYP_DOMAIN:-}" ] || return 0
	[ "${NP_OSCAPS:-}" = "root" ] || [ "$(id -u)" = 0 ] || return 0
	local unit=/lib/systemd/system/nextPYP-rprox.service
	np_say "[root] Install the HTTPS reverse proxy for $PYP_DOMAIN."
	if [ ! -x /usr/bin/nextpyp-startrprox ] && [ -f "$NP_HERE/startrprox" ]; then
		install -m 755 "$NP_HERE/startrprox" /usr/bin/nextpyp-startrprox
		install -m 755 "$NP_HERE/stoprprox" /usr/bin/nextpyp-stoprprox
	fi
	cat > "$unit" << EOF
[Unit]
Description=nextPYP-rprox

[Service]
Type=forking
TimeoutStartSec=300
Restart=always
RestartSec=1
# instance stop kills the Apptainer process with SIGKILL. That is a successful stop.
SuccessExitStatus=SIGKILL
WorkingDirectory=$NP_HERE
ExecStart=/usr/bin/nextpyp-startrprox $PYP_DOMAIN
ExecStop=/usr/bin/nextpyp-stoprprox

[Install]
WantedBy=multi-user.target
EOF
	np_systemctl daemon-reload || true
	np_systemctl enable --now nextPYP-rprox || np_warn "Could not start nextPYP-rprox."
	np_say_rprox_commands
}

np_slurm_ssh() {
	[ -n "${PYP_SLURM_HOST:-}" ] || return 0
	[ "${PYP_SLURM_LOCAL:-}" = "true" ] && return 0
	local home=${NP_SERVICE_HOME:-} user=${NP_SERVICE_USER:-} key
	[ -n "$home" ] && [ -n "$user" ] || return 0
	key=$home/.ssh/id_ed25519
	if [ ! -f "$key" ] && [ ! -f "$home/.ssh/id_rsa" ]; then
		np_say "[root] Create an ed25519 key for $user so the website can reach $PYP_SLURM_HOST."
		# Create ~/.ssh as $user. A root-owned directory leaves ssh-keygen unable to write.
		if [ "$(id -u)" = 0 ]; then
			install -d -o "$user" -g "$(id -gn "$user" 2>/dev/null || printf '%s' "$user")" -m 700 "$home/.ssh"
			if ! sudo -u "$user" ssh-keygen -t ed25519 -N "" -f "$key"; then
				np_warn "Could not create $key for $user. The website will not reach $PYP_SLURM_HOST until that key exists."
				return 0
			fi
		elif [ "$user" = "$(id -un)" ]; then
			# A regular-account install: the service account is this login.
			mkdir -p "$home/.ssh"
			chmod 700 "$home/.ssh"
			if ! ssh-keygen -t ed25519 -N "" -f "$key"; then
				np_warn "Could not create $key. The website will not reach $PYP_SLURM_HOST until that key exists."
				return 0
			fi
		else
			np_say "Run: sudo -u $user ssh-keygen -t ed25519 -N \"\" -f $key"
			return 0
		fi
	else
		np_say "Using the existing SSH key for $user."
		[ -f "$key" ] || key=$home/.ssh/id_rsa
	fi
	if [ -f "$key.pub" ]; then
		touch "$home/.ssh/authorized_keys"
		grep -q -F -f "$key.pub" "$home/.ssh/authorized_keys" 2>/dev/null || cat "$key.pub" >> "$home/.ssh/authorized_keys"
		chown -R "$user:" "$home/.ssh" 2>/dev/null || true
		chmod 700 "$home/.ssh"
		chmod 600 "$home/.ssh/authorized_keys" "$key" 2>/dev/null || true
	fi
	np_say "Add this public key to $user@$PYP_SLURM_HOST if it is not this machine."
	if [ -t 0 ]; then
		local ans
		ans=$(np_ask "Record $PYP_SLURM_HOST in known_hosts now? [Y/n]" "Y")
		case "$ans" in
			n | N | no) return 0 ;;
		esac
	fi
	if command -v ssh-keyscan >/dev/null 2>&1; then
		np_say "Host key for $PYP_SLURM_HOST:"
		ssh-keyscan -t ed25519 "$PYP_SLURM_HOST" 2>/dev/null | tee -a "$home/.ssh/known_hosts" || \
			np_warn "ssh-keyscan did not reach $PYP_SLURM_HOST."
		chown "$user:" "$home/.ssh/known_hosts" 2>/dev/null || true
	fi
}

np_install_phase2() {
	np_slurm_ssh || true
	np_firewall_rules || true
	np_install_rprox_inline || true
	np_write_logrotate "$NP_HERE/nextpyp.logrotate" || true
	# Start the download before any website wait that can exit this step.
	# A root install also starts it before np_install_start_service; a second
	# call is harmless (start --no-block on an already-started unit).
	np_enable_background_fetch || true
	if [ "${PYP_USER_SERVICE:-}" = "true" ] && [ "${NP_OSCAPS:-}" != "root" ]; then
		np_write_user_unit || true
	fi
	if [ -z "${TMUX:-}" ] && [ -z "${STY:-}" ] && [ "${PYP_FETCH:-}" != "background" ] && [ -t 1 ]; then
		np_say "This download can take longer than ten minutes. Use tmux or screen, or set PYP_FETCH=background."
	fi
}

np_apptainer_old() {
	local have min=${NP_APPTAINER_MIN:-1.1.0}
	command -v apptainer >/dev/null 2>&1 || return 0
	have=$(apptainer --version 2>/dev/null | grep -oE '[0-9]+\.[0-9]+(\.[0-9]+)?' | head -n 1)
	[ -n "$have" ] || return 0
	np_version_ge "$have" "$min" && return 0
	np_warn "Apptainer $have is older than $min."
	np_say "On Debian and Ubuntu, install the apptainer-suid package when the setuid starter is missing."
	return 1
}

np_doctor_known_hosts() {
	local home host file
	home=${NP_SERVICE_HOME:-}
	[ -n "$home" ] || return 0
	file=$home/.ssh/known_hosts
	host=$(np_toml_get "$(np_config_file)" host || true)
	[ -n "$host" ] || return 0
	if [ ! -f "$file" ] || ! grep -q "$host" "$file"; then
		np_warn "$host is not in $file."
		np_say "Run ssh-keyscan -t ed25519 $host as the service account and append the line to known_hosts."
		return 1
	fi
	np_say "known_hosts includes $host"
	return 0
}

np_doctor_selinux_nfs() {
	local enforce execdir
	command -v getenforce >/dev/null 2>&1 || return 0
	enforce=$(getenforce 2>/dev/null || true)
	[ "$enforce" = "Enforcing" ] || return 0
	execdir=${NP_SHARED_EXEC:-}
	[ -n "$execdir" ] || return 0
	if command -v findmnt >/dev/null 2>&1; then
		case "$(findmnt -T "$execdir" -no FSTYPE 2>/dev/null || true)" in
			nfs | nfs4)
				np_say "SELinux is Enforcing and $execdir is on NFS."
				command -v getsebool >/dev/null 2>&1 && getsebool virt_use_nfs || true
				;;
		esac
	fi
	if command -v ausearch >/dev/null 2>&1; then
		np_say "Recent Apptainer SELinux denials, if any:"
		ausearch -m avc -c apptainer --just-one 2>/dev/null | tail -n 5 || true
	fi
	return 0
}

np_doctor_phase2() {
	local problems=0
	np_apptainer_old || problems=1
	np_doctor_known_hosts || problems=1
	np_doctor_selinux_nfs || true
	if [ -f "${NP_LOCAL:-}/pending/config.toml" ]; then
		np_say "pending configuration: ${NP_LOCAL}/pending/config.toml"
		np_say "Apply it with: nextpyp config apply"
	fi
	[ "$problems" -eq 0 ]
}

np_configure() {
	local binds auth remote
	# A package host runs the installer once. After that, configure edits the
	# pending configuration like any other install.
	if np_package_managed && [ ! -f "${NP_HERE:-${NP_PACKAGE_ROOT:-/opt/nextpyp}}/installed.toml" ]; then
		np_package_configure
		return
	fi
	np_load_paths
	np_require_owner
	np_say "This updates the pending configuration. It does not reinstall nextPYP."
	binds=$(np_ask "Data folders, separated by colons" "${PYP_BINDS:-}")
	if [ -n "$binds" ]; then
		np_pending_config_put "pyp.binds" "$binds"
	fi
	remote=$(np_ask "Let other computers on this network connect? [y/N]" "N")
	case "$remote" in
		y | Y | yes) np_pending_config_put "web.host" "0.0.0.0" ;;
	esac
	auth=$(np_ask "Authentication (none, login, reverse-proxy)" "${PYP_AUTH:-login}")
	case "$auth" in
		none | login | reverse-proxy) np_pending_config_put "web.auth" "$auth" ;;
		*) np_warn "Leaving authentication unchanged." ;;
	esac
	np_say "Run: nextpyp config apply"
}

np_cli_web_container() {
	local root sif
	if [ -n "${PYP_WEB_INSTALL:-}" ] && [ -e "$PYP_WEB_INSTALL/containers/pyp.sif" ]; then
		printf '%s\n' "$PYP_WEB_INSTALL"
		return 0
	fi
	for root in /opt/nextpyp "$HOME"; do
		[ -n "$root" ] || continue
		if [ -e "$root/sharedExec/containers/pyp.sif" ]; then
			printf '%s\n' "$root"
			return 0
		fi
		if [ -L "$root" ] && [ -e "$root/sharedExec/containers/pyp.sif" ]; then
			printf '%s\n' "$(readlink "$root")"
			return 0
		fi
	done
	return 1
}

np_package_managed() {
	[ "${NP_PACKAGE:-}" = 1 ] && return 0
	if [ -n "${NP_RPM_Q:-}" ]; then
		"$NP_RPM_Q" nextpyp >/dev/null 2>&1 && return 0
	elif command -v rpm >/dev/null 2>&1 && rpm -q nextpyp >/dev/null 2>&1; then
		return 0
	fi
	if [ -n "${NP_DPKG_S:-}" ]; then
		"$NP_DPKG_S" nextpyp >/dev/null 2>&1 && return 0
	elif command -v dpkg >/dev/null 2>&1 && dpkg -s nextpyp >/dev/null 2>&1; then
		return 0
	fi
	return 1
}

np_refuse_package() {
	np_package_managed || return 0
	np_fail "$NP_REFUSED" \
		"This host installed nextPYP from a package." \
		"The package owns /usr/bin/nextpyp and the units." \
		"Upgrade with: dnf upgrade nextpyp    or    apt install nextpyp"
}

np_path_free_kib() {
	if [ -n "${NP_PACKAGE_FREE:-}" ]; then
		printf '%s\n' "$NP_PACKAGE_FREE"
		return 0
	fi
	df -Pk "$1" 2>/dev/null | awk 'NR==2 { print $4 }'
}

# 80 GiB free. A package install on a small root disk must not start the download.
np_package_storage_ok() {
	local path=$1 free
	[ -d "$path" ] || return 1
	free=$(np_path_free_kib "$path")
	[ "${free:-0}" -ge 83886080 ]
}

np_package_fetch_gate() {
	np_package_managed || return 0
	local env=${NP_INSTALL_ENV:-/etc/nextpyp/install.env} path storage shared fstype admin group
	if [ ! -f "$env" ]; then
		np_fail "$NP_PREFLIGHT" \
			"The container download has no install.env." \
			"Without storage paths it would fill the root disk." \
			"Run: sudo nextpyp configure"
	fi
	storage=$(sed -n 's/^PYP_STORAGE=//p' "$env")
	shared=$(sed -n 's/^PYP_SHARED_EXEC=//p' "$env")
	path=${shared:-$storage}
	path=${path#\"}
	path=${path%\"}
	if [ -z "$path" ] || [ ! -d "$path" ]; then
		np_fail "$NP_PREFLIGHT" \
			"install.env does not name storage that exists." \
			"The download stays stopped until it does." \
			"Run: sudo nextpyp configure"
	fi
	if ! np_package_storage_ok "$path"; then
		np_fail "$NP_PREFLIGHT" \
			"$path has less than 80 GiB free." \
			"The compute container does not fit." \
			"Choose a larger disk in /etc/nextpyp/install.env and run sudo nextpyp configure."
	fi
	if ! np_probe_write "$path"; then
		np_quota_explain "$path" || true
		np_fail "$NP_PREFLIGHT" \
			"Cannot write in $path." \
			"A disk quota is a likely cause." \
			"Raise the quota, then run: nextpyp fetch-containers"
	fi
	if [ -n "${NP_FSTYPE:-}" ]; then
		fstype=$NP_FSTYPE
	elif command -v findmnt >/dev/null 2>&1; then
		fstype=$(findmnt -T "$path" -no FSTYPE 2>/dev/null || true)
	fi
	case "$fstype" in
		nfs | nfs4)
			admin=$(sed -n 's/^PYP_ADMIN=//p' "$env")
			group=$(sed -n 's/^PYP_ADMIN_GROUP=//p' "$env")
			if [ -z "$admin" ] && [ -z "$group" ]; then
				np_fail "$NP_REFUSED" \
					"$path is on NFS." \
					"A root download fails on a root-squashed export." \
					"Set PYP_ADMIN or PYP_ADMIN_GROUP in $env."
			fi
			;;
	esac
}

np_package_configure() {
	local storage env here installer
	env=${NP_INSTALL_ENV:-/etc/nextpyp/install.env}
	here=${NP_PACKAGE_ROOT:-/opt/nextpyp}
	storage=$(np_ask "Storage folder" "${PYP_STORAGE:-$here}")
	case "$storage" in
		/*) ;;
		*)
			np_fail "$NP_USAGE" \
				"Storage must be an absolute path." \
				"Got: $storage" \
				"Run: sudo nextpyp configure"
			;;
	esac
	mkdir -p "$(dirname "$env")" "$storage"
	{
		printf 'PYP_STORAGE=%s\n' "$storage"
		printf 'PYP_USER=%s\n' "${PYP_USER:-nextpyp}"
		printf 'PYP_AUTH=%s\n' "${PYP_AUTH:-login}"
		printf 'PYP_FETCH=background\n'
		printf 'PYP_ALLOW_ROOT_OWNER=true\n'
		[ -n "${PYP_DIST:-}" ] && printf 'PYP_DIST=%s\n' "$PYP_DIST"
		[ -n "${PYP_ADMIN:-}" ] && printf 'PYP_ADMIN=%s\n' "$PYP_ADMIN"
		[ -n "${PYP_ADMIN_GROUP:-}" ] && printf 'PYP_ADMIN_GROUP=%s\n' "$PYP_ADMIN_GROUP"
	} > "$env"
	chmod 0640 "$env" 2>/dev/null || true
	if ! np_package_storage_ok "$storage"; then
		np_fail "$NP_PREFLIGHT" \
			"$storage does not pass the capacity check." \
			"A package install must not fill a small root disk." \
			"Choose a larger directory and run sudo nextpyp configure again."
	fi
	# The package ships the programs and the units. The installer still has to lay
	# out local/, shared/, sharedExec/, write config.toml and installed.toml, and
	# download the website container. It runs here, non-interactively, with the
	# answers above. NP_PACKAGE=1 tells it the programs and units are already in place.
	installer=${NP_PACKAGE_INSTALLER:-${NP_PACKAGE_LIB:-/usr/lib/nextpyp}/install}
	if [ ! -f "$installer" ]; then
		np_fail "$NP_PREFLIGHT" \
			"The package installer is missing." \
			"Expected $installer." \
			"Reinstall the nextpyp package, then run sudo nextpyp configure again."
	fi
	mkdir -p "$here"
	np_say "Running the installer in $here with the answers above."
	if [ "${NP_PACKAGE_DRY:-}" = 1 ]; then
		np_say "[root] (cd $here && $installer --non-interactive)"
		np_say "[root] systemctl start --no-block nextPYP-fetch"
		return 0
	fi
	# PYP_STORAGE_OK: the 80 GiB check above already accepted this folder. The
	# installer's one-terabyte warning would otherwise stop a chained run.
	if ! (cd "$here" && \
		PYP_STORAGE="$storage" PYP_STORAGE_OK=true PYP_CREATE=true \
		PYP_USER="${PYP_USER:-nextpyp}" PYP_AUTH="${PYP_AUTH:-login}" PYP_FETCH=background \
		PYP_ALLOW_ROOT_OWNER=true PYP_NONINTERACTIVE=1 NP_PACKAGE=1 \
		bash "$installer" --non-interactive); then
		np_fail "$NP_PREFLIGHT" \
			"The installer did not finish." \
			"Its transcript is in $here/logs." \
			"Fix the problem it named, then run sudo nextpyp configure again."
	fi
	np_say "Watch the compute container with: nextpyp fetch-status --watch"
	np_say "Setup tab: http://127.0.0.1:8080/#/setup"
}

np_verify_dist() {
	local dir=${PYP_DIST:-} sum name got
	if [ ! -d "$dir" ]; then
		np_fail "$NP_USAGE" \
			"PYP_DIST is not a directory." \
			"Got: ${dir:-empty}" \
			"Unpack the bundle and set PYP_DIST to that directory."
	fi
	if [ ! -f "$dir/SHA256SUMS" ]; then
		np_fail "$NP_VERIFY" \
			"SHA256SUMS is missing from $dir." \
			"The offline bundle is incomplete." \
			"Copy SHA256SUMS into that directory and run ./install --verify-dist again."
	fi
	while read -r sum name || [ -n "$sum" ]; do
		case "$sum" in
			"" | \#*) continue ;;
		esac
		name=${name# }
		if [ ! -f "$dir/$name" ]; then
			np_fail "$NP_VERIFY" \
				"$name is missing from $dir." \
				"SHA256SUMS lists it. pyp.sif stays beside the unpacked bundle, not inside the tar." \
				"Place $name in $dir and run ./install --verify-dist again."
		fi
		if command -v sha256sum >/dev/null 2>&1; then
			got=$(sha256sum "$dir/$name" | awk '{ print $1 }')
		else
			got=$(shasum -a 256 "$dir/$name" | awk '{ print $1 }')
		fi
		if [ "$got" != "$sum" ]; then
			np_fail "$NP_VERIFY" \
				"$name does not match SHA256SUMS." \
				"Expected $sum." \
				"Replace the file and run ./install --verify-dist again."
		fi
	done < "$dir/SHA256SUMS"
	np_say "Distribution verified. pyp.sif is not inside the bundle tarball."
}

np_find_cli_container() {
	local cand dir
	if [ -n "${PYP_CONTAINER_SOURCE:-}" ] && [ -e "$PYP_CONTAINER_SOURCE" ]; then
		printf '%s\n' "$PYP_CONTAINER_SOURCE"
		return 0
	fi
	for cand in "$HOME"/pyp.sif "$HOME"/*/pyp.sif /opt/*/pyp.sif; do
		[ -e "$cand" ] || continue
		printf '%s\n' "$cand"
		return 0
	done
	dir=$(command -v pyp 2>/dev/null || true)
	if [ -n "$dir" ]; then
		dir=$(dirname "$dir")
		if [ -e "$dir/pyp.sif" ]; then
			printf '%s\n' "$dir/pyp.sif"
			return 0
		fi
	fi
	return 1
}
