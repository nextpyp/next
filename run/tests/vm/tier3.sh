#!/bin/bash
# The tier-3 tests: real root, real accounts, real systemd, sudo and runuser, on a disposable
# VirtualBox guest. Run from any machine that can ssh to the VM host.
#
#   run/tests/vm/tier3.sh prepare        once: prepare the guest and snapshot it
#   run/tests/vm/tier3.sh run [FILE...]  restore the snapshot, copy this build in, run the
#                                        tier-3 scenarios (tag "real") as root, power off
#   run/tests/vm/tier3.sh shell          a shell in the guest (after a run, to look around)
#
# Settings (environment):
#   NPT_VM_HOST   the machine that runs VirtualBox   (research-bartesaghilab-02)
#   NPT_VM        the guest                          (nextpyp-rocky9)
#   NPT_VM_PORT   its ssh port, forwarded on the host (2213)
#   NPT_VM_KEY    the ssh key for the guest, on the host (/scratch/ab690/nextpyp-vms/id_ed25519)
#   NPT_VM_USER   the guest account with sudo        (ab690)
#
# The working tree must be readable on the VM host at the same path (it is on NFS). The binary
# is the one in build/cli/nextpyp: build it first (scripts/build-cli.sh build).
set -uo pipefail

HOST=${NPT_VM_HOST:-research-bartesaghilab-02}
VM=${NPT_VM:-nextpyp-rocky9}
PORT=${NPT_VM_PORT:-2213}
KEY=${NPT_VM_KEY:-/scratch/ab690/nextpyp-vms/id_ed25519}
GUSER=${NPT_VM_USER:-ab690}
SNAP=npt-tier3-base
REPO=$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd -P)
GREPO=/opt/npt-repo

die() {
	echo "tier3: $*" >&2
	exit 2
}

# One ssh connection to the VM host for the whole run: new logins there sometimes hang.
MUX=(-o ControlMaster=auto -o "ControlPath=${XDG_RUNTIME_DIR:-/tmp}/npt-tier3-%r@%h:%p" -o ControlPersist=15m)

# A command on the VM host. Every call has a limit, and a connection that fails (status 255,
# or a login that hangs past 20s before anything runs) is tried again: the command itself never
# ran then. A command that ran and failed is not repeated.
on_host() { # seconds, command
	local limit=$1 rc try
	shift
	for try in 1 2 3 4; do
		# A master connection first, with its own short limit: that is where a login hangs.
		if ! timeout 20 ssh "${MUX[@]}" -o BatchMode=yes -o ConnectTimeout=15 -O check "$HOST" > /dev/null 2>&1; then
			timeout 20 ssh "${MUX[@]}" -o BatchMode=yes -o ConnectTimeout=15 -o ServerAliveInterval=30 -fN "$HOST" > /dev/null 2>&1 || {
				sleep $((try * 5))
				continue
			}
		fi
		timeout "$limit" ssh "${MUX[@]}" -o BatchMode=yes -o ConnectTimeout=15 -o ServerAliveInterval=30 "$HOST" "$@"
		rc=$?
		[ "$rc" = 255 ] || return "$rc"
		sleep $((try * 5))
	done
	return 255
}

GSSH="ssh -o BatchMode=yes -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR -o ConnectTimeout=5 -i $KEY -p $PORT"

# A command in the guest, through the host.
on_guest() { # seconds, command
	local limit=$1
	shift
	on_host "$limit" "$GSSH $GUSER@127.0.0.1 $(printf '%q' "$*")"
}

# The VM's state. Never empty: a state that cannot be read ends the run, rather than be taken
# for "not running".
vm_state() {
	local state try
	for try in 1 2 3; do
		state=$(on_host 60 "VBoxManage showvminfo '$VM' --machinereadable" | sed -n 's/^VMState="\(.*\)"/\1/p')
		[ -n "$state" ] && { printf '%s\n' "$state"; return 0; }
		sleep $((try * 5))
	done
	die "could not read the state of $VM on $HOST"
}

power_off() {
	local state
	state=$(vm_state) || exit 2
	if [ "$state" = running ]; then
		on_guest 30 "sudo systemctl poweroff" > /dev/null 2>&1 || true
		for _ in $(seq 1 24); do
			state=$(vm_state) || exit 2
			[ "$state" = poweroff ] && return 0
			sleep 5
		done
		on_host 60 "VBoxManage controlvm '$VM' poweroff" > /dev/null 2>&1 || true
		sleep 3
	fi
}

start_and_wait() {
	local state
	state=$(vm_state) || exit 2
	if [ "$state" != running ]; then
		on_host 120 "VBoxManage startvm '$VM' --type headless" > /dev/null || die "could not start $VM"
	fi
	for _ in $(seq 1 60); do
		on_guest 15 true > /dev/null 2>&1 && return 0
		sleep 5
	done
	die "$VM did not accept ssh within 5 minutes"
}

# This build into the guest: the tests, the scripts they install from, and the binary.
push_build() {
	[ -x "$REPO/build/cli/nextpyp" ] || die "build/cli/nextpyp is missing: run scripts/build-cli.sh build"
	on_guest 60 "sudo mkdir -p $GREPO/build/cli" || die "could not prepare $GREPO in the guest"
	on_host 600 "rsync -a --delete --rsync-path='sudo rsync' -e '$GSSH' \
		--exclude 'run/rustc.sif' --exclude '*.sif' --exclude 'run/lib/nextpyp-core' \
		'$REPO/run/' $GUSER@127.0.0.1:$GREPO/run/ && \
		rsync -a --rsync-path='sudo rsync' -e '$GSSH' '$REPO/build/cli/nextpyp' $GUSER@127.0.0.1:$GREPO/build/cli/nextpyp" \
		|| die "could not copy the build into the guest"
	# Root's copy, readable by every account the tests use.
	on_guest 60 "sudo chown -R root:root $GREPO && sudo chmod -R a+rX,go-w $GREPO" || die "could not set the modes of $GREPO"
}

# Whether the base snapshot is there. An answer that cannot be had is asked again, never taken
# for "no snapshot".
has_snapshot() {
	local list try
	for try in 1 2 3; do
		list=$(on_host 60 "VBoxManage snapshot '$VM' list --machinereadable" 2>&1)
		case "$list" in
			*"SnapshotName=\"$SNAP\""*) return 0 ;;
			*"does not have any snapshots"* | *SnapshotName=*) return 1 ;;
		esac
		sleep $((try * 5))
	done
	die "could not list the snapshots of $VM on $HOST"
}

case "${1:-}" in
	prepare)
		power_off
		start_and_wait
		push_build
		on_guest 300 "sudo bash $GREPO/run/tests/vm/prep-guest.sh $GREPO" || die "the guest preparation failed"
		power_off
		if has_snapshot; then
			on_host 120 "VBoxManage snapshot '$VM' delete '$SNAP'" > /dev/null || die "could not delete the old snapshot"
		fi
		on_host 300 "VBoxManage snapshot '$VM' take '$SNAP' --description 'tier-3 base (run/tests/vm/prep-guest.sh)'" > /dev/null \
			|| die "could not take the snapshot"
		echo "tier3: $VM is prepared; snapshot $SNAP taken"
		;;
	run)
		shift
		has_snapshot || die "$VM has no snapshot $SNAP: run 'run/tests/vm/tier3.sh prepare' first"
		power_off
		on_host 120 "VBoxManage snapshot '$VM' restore '$SNAP'" > /dev/null || die "could not restore $SNAP"
		start_and_wait
		push_build
		files=()
		for file in "$@"; do
			files+=("$GREPO/run/tests/${file#run/tests/}")
		done
		# The guest's copy of the build lives in $GREPO; the scratch of each test in /var/tmp.
		on_guest 3600 "sudo env NPT_SCRATCH=/var/tmp $GREPO/run/tests/run --tier 3 --tag real --keep ${files[*]:-}"
		rc=$?
		if [ "${NPT_VM_KEEP:-}" != 1 ]; then
			power_off
		else
			echo "tier3: $VM left running (NPT_VM_KEEP=1): run/tests/vm/tier3.sh shell"
		fi
		exit "$rc"
		;;
	shell)
		timeout 3600 ssh -t -o ConnectTimeout=15 "$HOST" "$GSSH -t $GUSER@127.0.0.1"
		;;
	*)
		sed -n '2,19p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
		exit 2
		;;
esac
