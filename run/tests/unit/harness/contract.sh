#!/usr/bin/env bash
# npt: tier=1 tags=harness,contract timeout=120
# The fakes against the real tools. Each question below is one that can be put to the real
# program on any machine without root and without changing anything; the fake must give the
# same exit status and the same text. A real tool that is not installed here is named in the
# output and its questions are skipped.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test
npt_machine
npt_account nobody 65534

asked=0
missing=""

# Ask the real program and the fake the same thing; status and output must be the same.
same() { # real program (absolute path), arguments...
	local real=$1 real_rc real_out
	shift
	if [ ! -x "$real" ]; then
		case " $missing " in
			*" ${real##*/} "*) ;;
			*) missing="$missing ${real##*/}" ;;
		esac
		return 0
	fi
	npt_run -- "$real" "$@"
	real_rc=$NPT_RC
	real_out=$(cat "$NPT_OUT")
	npt_run -- "${real##*/}" "$@"
	asked=$((asked + 1))
	npt_eq "$NPT_RC" "$real_rc" "exit status of [${real##*/} $*], fake against real"
	npt_eq "$(cat "$NPT_OUT")" "$real_out" "output of [${real##*/} $*], fake against real"
}

is_root=0
[ "$(/usr/bin/id -u)" = 0 ] && is_root=1

# ---- systemctl ----------------------------------------------------------------------------
ctl=/usr/bin/systemctl
# Without a running systemd (a container) the real tool answers nothing useful: skip it.
if [ -x "$ctl" ] && ! "$ctl" show -p Version > /dev/null 2>&1; then
	ctl=/nonexistent/systemctl
	missing="$missing systemd"
fi
same "$ctl" is-active npt-no-such-unit
same "$ctl" is-active --quiet npt-no-such-unit
same "$ctl" is-failed npt-no-such-unit
same "$ctl" is-enabled npt-no-such-unit
same "$ctl" is-enabled npt-no-such-unit.timer
same "$ctl" is-active npt-no-such-unit.timer
same "$ctl" cat npt-no-such-unit.service
same "$ctl" status npt-no-such-unit
same "$ctl" show -p LoadState --value npt-no-such-unit.service
same "$ctl" show -p LoadState,ActiveState,SubState npt-no-such-unit.service
same "$ctl" show -p SubState,LoadState,ActiveState npt-no-such-unit.service
same "$ctl" show -p ConditionResult --value npt-no-such-unit.service
same "$ctl" reset-failed npt-no-such-unit
if [ "$is_root" = 0 ]; then
	# An ordinary account may not change the system manager.
	same "$ctl" start npt-no-such-unit
	same "$ctl" stop npt-no-such-unit.service
	same "$ctl" restart npt-no-such-unit
	same "$ctl" enable npt-no-such-unit
	same "$ctl" daemon-reload
fi

# The order in which properties are printed is the tool's own, whatever order was asked for.
if [ -x "$ctl" ]; then
	properties=NeedDaemonReload,ConditionResult,UnitFileState,FragmentPath,SubState,ActiveState,LoadState,User,ExecMainStatus,NRestarts,Result,MainPID,Type
	real_order=$("$ctl" show -p "$properties" systemd-journald.service | cut -d = -f 1 | tr '\n' ' ')
	npt_unit ordered.service << 'EOF'
[Service]
ExecStart=/usr/bin/true
EOF
	npt_run -- systemctl show -p "$properties" ordered.service
	npt_eq "$(cut -d = -f 1 "$NPT_OUT" | tr '\n' ' ')" "$real_order" "order of properties in systemctl show"
	asked=$((asked + 1))
fi

# ---- setpriv, runuser, sudo ---------------------------------------------------------------
same /usr/bin/setpriv --regid 0 true
same /usr/bin/setpriv --init-groups true
same /usr/bin/setpriv --reuid npt-no-such-account true
same /usr/bin/setpriv true
if [ "$is_root" = 0 ]; then
	same /usr/bin/setpriv --reuid 0 true
	same /usr/bin/setpriv --reuid 0 --regid 0 --init-groups true
	same /usr/sbin/runuser -u nobody -- true
	same /usr/sbin/runuser -u npt-no-such-account -- true
	# Only where the real sudo wants a password from this account: then the refusal must match.
	if [ -x /usr/bin/sudo ] && ! /usr/bin/sudo -n true 2> /dev/null; then
		same /usr/bin/sudo -n true
	fi
fi

# ---- apptainer ----------------------------------------------------------------------------
same /usr/bin/apptainer instance stop npt-no-such-instance
same /usr/bin/apptainer exec /nonexistent/npt/image.sif true
printf 'half a download' > "$NPT_W/broken.sif"
same /usr/bin/apptainer exec "$NPT_W/broken.sif" true
same /usr/bin/apptainer instance start "$NPT_W/broken.sif" npt-no-such-instance
if [ "$is_root" = 0 ]; then
	same /usr/bin/apptainer instance list -u root
fi
if [ -x /usr/bin/apptainer ]; then
	# Only when this account has no real instance running: the empty listings must match.
	if [ "$(/usr/bin/apptainer instance list 2> /dev/null | wc -l)" = 1 ]; then
		same /usr/bin/apptainer instance list
		same /usr/bin/apptainer instance list --json
	fi
	/usr/bin/apptainer --version | grep -qE '^apptainer version [0-9]+\.[0-9]+' \
		|| npt_fail "the real apptainer --version has a form the fake does not copy: $(/usr/bin/apptainer --version)"
	npt_run -- apptainer --version
	npt_out_matches '^apptainer version [0-9]+\.[0-9]+'
fi

# ---- squeue -------------------------------------------------------------------------------
# An account SLURM does not know: an error on stderr and status 0. Compared only where the
# real controller answers.
if [ -x /usr/bin/squeue ] && timeout 20 /usr/bin/squeue -h -u "$(/usr/bin/id -un)" > /dev/null 2>&1; then
	echo denied > "$NPT_MACHINE/slurm/mode"
	same /usr/bin/squeue -h -t R,PD -u npt-no-such-account
fi

printf 'compared %d answers with the real tools' "$asked"
[ -z "$missing" ] || printf '; not installed here:%s' "$missing"
printf '\n'
[ "$asked" -gt 0 ] || npt_skip "none of the real tools is installed on this machine"
npt_done
