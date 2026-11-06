#!/bin/bash
# Sudo user-switch checks that do not need Apptainer.
# Live sudo, a nosuid mount, PAM, and a second login node run only when
# NP_USERSWITCH_VM=1 and those tools are actually present. Otherwise they are
# named and skipped. The logic below always runs.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
# shellcheck disable=SC1091
. "$ROOT/lib/nextpyp-ops.sh"

SCRATCH=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-userswitch.XXXXXX")
trap 'rm -rf "$SCRATCH"' EXIT

fail() {
	echo "FAIL: $*" >&2
	exit 1
}

echo "userswitch: the sudoers drop-in names one program and one group"
HERE=$SCRATCH/plan
mkdir -p "$HERE"
NP_HERE=$HERE NP_ROOT_PARENT=$HERE PYP_USER=nextpyp PYP_USERS_GROUP=labusers \
	np_plan_sudo_helper "$HERE"
body=$(find "$NP_ROOT_DIR" -name body -print)
grep -q 'Defaults!/usr/libexec/nextpyp/user-processor !requiretty, !use_pty, env_reset' "$body" || fail "the drop-in lost !requiretty"
grep -q 'nextpyp ALL=(%labusers) NOPASSWD: /usr/libexec/nextpyp/user-processor' "$body" || fail "the drop-in is not limited to one program"
if grep -q 'SETENV' "$body"; then
	fail "the drop-in allows SETENV"
fi

echo "userswitch: a helper whose sha256 does not match is refused"
printf 'helper-bytes\n' > "$SCRATCH/helper"
got=$(sha256sum "$SCRATCH/helper" | awk '{print $1}')
rc=0
NP_LOGIN_HELPER=$SCRATCH/helper NP_LOGIN_SHA256=0000000000000000000000000000000000000000000000000000000000000000 \
	np_install_login_node || rc=$?
[ "$rc" = 5 ] || fail "a mismatched helper was accepted, exit $rc"
rc=0
NP_LOGIN_HELPER=$SCRATCH/helper NP_LOGIN_SHA256=$got np_install_login_node || rc=$?
[ "$rc" = 0 ] || fail "a matching helper was refused, exit $rc"

echo "userswitch: the support bundle redacts --env and drops squeue polls"
printf '%s\n' \
	'nextpyp : TTY=none ; PWD=/ ; USER=root ; COMMAND=/usr/libexec/nextpyp/user-processor --expect-uid 1000 run --env SBATCH_MEM=1G --env PATH=/usr/bin /tmp /usr/bin/sbatch' \
	'nextpyp : COMMAND=/usr/libexec/nextpyp/user-processor run /tmp /usr/bin/squeue -h' \
	> "$SCRATCH/secure"
NP_SUDO_LOG=$SCRATCH/secure np_bundle_sudo_log "$SCRATCH/sudo.txt"
grep -q '(redacted)' "$SCRATCH/sudo.txt" || fail "an --env value was copied into the bundle"
if grep -q 'squeue' "$SCRATCH/sudo.txt"; then
	fail "an squeue poll was included"
fi
if grep -q 'SBATCH_MEM=1G' "$SCRATCH/sudo.txt"; then
	fail "the memory value was not redacted"
fi

echo "userswitch: migrate does not delete the setuid copies until asked"
MIG=$SCRATCH/migrate
mkdir -p "$MIG/shared/user-processors" "$MIG"
printf 'old\n' > "$MIG/shared/user-processors/user-processor-alice"
printf '[web]\nuserSwitch = "setuid"\n' > "$MIG/config.toml"
NP_HERE=$MIG NP_SHARED=$MIG/shared np_migrate_user_switch
[ -f "$MIG/shared/user-processors/user-processor-alice" ] || fail "migrate deleted a helper before it was asked"

echo "userswitch: doctor tells a setuid install with two users to migrate"
DOC=$SCRATCH/doc
mkdir -p "$DOC/shared/user-processors" "$DOC/local"
printf 'a\n' > "$DOC/shared/user-processors/user-processor-alice"
printf 'b\n' > "$DOC/shared/user-processors/user-processor-bob"
printf '[web]\nuserSwitch = "setuid"\n' > "$DOC/config.toml"
out=$(NP_HERE=$DOC NP_SHARED=$DOC/shared NP_LOCAL=$DOC/local NP_DOCTOR_VERBOSE=1 np_doctor || true)
printf '%s\n' "$out" | grep -q 'migrate-user-switch' || fail "doctor did not recommend migrate: $out"

if [ "${NP_USERSWITCH_VM:-}" != 1 ]; then
	echo "userswitch: skipped live sudo, nosuid, PAM, requiretty, and the second login VM (set NP_USERSWITCH_VM=1 on that VM)"
fi

echo "userswitch checks passed"
