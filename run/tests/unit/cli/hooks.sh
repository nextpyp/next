#!/usr/bin/env bash
# npt: tier=1 tags=cli needs=cli timeout=90
# The new binary: version and help, the three-line error, and the test hooks every later test
# relies on (system-path prefix, shorter waits, fault points). A hook that is set but not owned
# by the caller must stop the program, never be silently ignored.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test

npt_run -- "$NPT_CLI" --version
npt_rc 0 "nextpyp version"
npt_out_matches '^nextpyp [0-9]+\.[0-9]+\.[0-9]+$'

npt_run -- "$NPT_CLI" frobnicate
npt_rc 2 "an unknown command"
npt_out_has "ERROR: Unknown command: frobnicate"
npt_eq "$(grep -c '^       ' "$NPT_OUT")" 3 "lines under the error (why, what to do, where to read more)"

npt_run -- "$NPT_CLI" __introspect
npt_rc 0 "introspection with no hooks"
npt_out_has "sysroot="
npt_out_has "faults=off"
npt_out_has "path.launcher=/usr/bin/nextpyp"

# --- the system-path prefix ---
root=$NPT_W/sysroot
mkdir -m 755 "$root"
NP_SYSROOT=$root npt_run -- "$NPT_CLI" __introspect
npt_rc 8 "a sysroot with no marker"
npt_out_has "NP_SYSROOT names a path this program will not trust."

: > "$root/.np-sysroot"
chmod 644 "$root/.np-sysroot"
NP_SYSROOT=$root npt_run -- "$NPT_CLI" __introspect
npt_rc 0 "a marked sysroot"
npt_out_has "sysroot=$root"
npt_out_has "path.launcher=$root/usr/bin/nextpyp"
npt_out_has "path.sudoers=$root/etc/sudoers.d/nextpyp"
if grep -E '^path\.' "$NPT_OUT" | grep -vqF "=$root/"; then
	npt_fail "a system path escaped the sysroot: $(grep -E '^path\.' "$NPT_OUT" | grep -vF "=$root/" | head -n 1)"
fi

chmod 777 "$root"
NP_SYSROOT=$root npt_run -- "$NPT_CLI" --version
npt_rc 8 "a sysroot other accounts can write"
chmod 755 "$root"

NP_SYSROOT=relative/dir npt_run -- "$NPT_CLI" --version
npt_rc 8 "a relative sysroot"

# --- waits ---
printf 'health-poll=5\n# comment\ndownload-stall = 40\n' > "$NPT_W/timings"
chmod 600 "$NPT_W/timings"
NP_TIMINGS=$NPT_W/timings npt_run -- "$NPT_CLI" __introspect
npt_rc 0 "a timings file"
npt_out_has "timing.health-poll=5"
npt_out_has "timing.download-stall=40"
npt_out_has "timing.stop-limit=180000"

printf 'no-such-wait=5\n' > "$NPT_W/timings"
NP_TIMINGS=$NPT_W/timings npt_run -- "$NPT_CLI" --version
npt_rc 2 "a timings file with an unknown name"

# --- fault points ---
plan=$NPT_W/plan
trace=$NPT_W/trace
printf 'b kill9\n' > "$plan"
: > "$trace"
chmod 600 "$plan" "$trace"
NP_FAULT_PLAN=$plan NP_FAULT_TRACE=$trace npt_run -- "$NPT_CLI" __fault-probe a b c
npt_rc 137 "a point that kills the process"
npt_out_has "passed a"
npt_out_lacks "passed b"
npt_eq "$(tr '\n' ' ' < "$trace")" "front:a#1 front:b#1 " "the trace up to the kill"

printf 'b fail\n' > "$plan"
NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" __fault-probe a b c
npt_rc 1 "a point that makes its step fail"
npt_out_has "injected failure at b"
npt_out_lacks "passed b"

# The second time a point is reached, and only in the named role.
printf 'worker:a#2 fail\n' > "$plan"
NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" __fault-probe a a a
npt_rc 0 "a rule for another role"
NP_ROLE=worker NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" __fault-probe a a a
npt_rc 1 "a rule for this role, second hit"
npt_eq "$(npt_out_count 'passed a')" 1 "passes before the second hit"

# A program run at a point, for example to change what a server offers mid-download.
npt_fake mark-reached <<EOF2
echo ran > "$NPT_W/marked"
EOF2
printf 'a exec %s\n' "$NPT_W/bin/mark-reached" > "$plan"
NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" __fault-probe a b
npt_rc 0 "a point that runs a program"
npt_exists "$NPT_W/marked"

# A gate: the process announces that it arrived and waits until it is let through.
mkdir "$NPT_W/gate"
printf 'b pause %s\n' "$NPT_W/gate/b" > "$plan"
NP_FAULT_PLAN=$plan "$NPT_CLI" __fault-probe a b c > "$NPT_W/gated.out" 2>&1 &
gated=$!
for _ in $(seq 100); do
	[ -e "$NPT_W/gate/b.reached" ] && break
	sleep 0.05
done
npt_exists "$NPT_W/gate/b.reached"
sleep 0.2
grep -q "passed b" "$NPT_W/gated.out" && npt_fail "the process went through a closed gate"
kill -0 "$gated" 2>/dev/null || npt_fail "the process ended at the gate instead of waiting"
: > "$NPT_W/gate/b.go"
wait "$gated" || npt_fail "the process failed after the gate was opened"
grep -q "passed c" "$NPT_W/gated.out" || npt_fail "the process did not continue after the gate: $(cat "$NPT_W/gated.out")"

# A plan other accounts could have written is refused.
chmod 666 "$plan"
NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" --version
npt_rc 8 "a fault plan other accounts can write"

printf 'a explode\n' > "$plan"
chmod 600 "$plan"
NP_FAULT_PLAN=$plan npt_run -- "$NPT_CLI" --version
npt_rc 2 "a fault plan with an unknown action"

npt_done
