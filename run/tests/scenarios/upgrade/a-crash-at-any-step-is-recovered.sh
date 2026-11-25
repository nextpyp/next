#!/usr/bin/env bash
# npt: tier=2 tags=upgrade,crash needs=cli timeout=420
# The upgrade is killed (kill -9) at each recorded step. Every time: the record on disk names
# the step, a second upgrade is refused and names `nextpyp recover`, looking changes nothing,
# and `nextpyp recover` puts the install on one release: the old one when the new version
# never answered, the new one when it did. Then the next upgrade works. Signals during the
# switch do not interrupt it. (B1, B2, B3, B5, B8)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

plan=$NPT_W/fault-plan
crash_at() { # fault point
	printf '%s kill9\n' "$1" > "$plan"
	chmod 600 "$plan"
	NP_FAULT_PLAN=$plan npt_core upgrade 2.0.0
	npt_rc 137 "upgrade killed at $1"
	npt_exists "$INSTALL/.np/txn/active"
}
phase() { sed -n 's/^phase=//p' "$INSTALL/.np/txn/active"; }
locked_out() { # what is being checked
	local before
	before=$(npt_tree_digest "$INSTALL/.np")
	npt_core upgrade 2.0.0
	npt_rc 8 "a second upgrade after $1"
	npt_out_has "Run: nextpyp recover"
	npt_core upgrade 2.0.0 --check
	npt_rc 0 "upgrade --check after $1"
	npt_out_has "transaction: upgrade"
	npt_eq "$(npt_tree_digest "$INSTALL/.np")" "$before" "the transaction state after looking"
}

# ---- killed before the new version ran: back on 1.0.0 ---------------------------------------
for step in txn-prepared:PREPARED txn-stopping:STOPPING txn-snapshotting:SNAPSHOTTING \
	txn-switching:SWITCHING txn-switched:SWITCHING txn-starting:STARTING; do
	point=${step%%:*}
	crash_at "$point"
	npt_eq "$(phase)" "${step##*:}" "the recorded phase when killed at $point"
	locked_out "a crash at $point"
	npt_core recover
	npt_rc 0 "recover after a crash at $point"
	npt_install_on 1.0.0 running
	npt_eq "$(npt_site_label)" web-1.0.0 "the website after recovering from a crash at $point"
	npt_eq "$(cat "$INSTALL/local/db/rows")" "rows of 1.0.0" "the database after recovering from a crash at $point"
	npt_eq "$(cat "$INSTALL/workflows/tutorial.toml")" "steps = 1" "a workflow after recovering from a crash at $point"
	npt_absent "$INSTALL/local/.db.previous-1.0.0.partial"
	rm -rf "$INSTALL"/local/db.failed-*
done

# ---- killed after the new version answered: the upgrade is finished ------------------------
crash_at txn-healthy
npt_eq "$(phase)" STARTING "the recorded phase when killed after the health check"
npt_eq "$(npt_site_label)" web-2.0.0 "the website right after the crash"
npt_core recover
npt_rc 0 "recover after a crash once the new version answered"
npt_out_has "had finished"
npt_install_on 2.0.0 running

npt_core rollback --with-db
npt_rc 0 "rollback before the last crash test"
npt_install_on 1.0.0 running
crash_at txn-committed
npt_eq "$(phase)" COMMITTED "the recorded phase when killed during cleanup"
npt_core recover
npt_rc 0 "recover after a crash during cleanup"
npt_install_on 2.0.0 running

# ---- and after all that, an ordinary rollback and upgrade still work ------------------------
npt_core rollback --with-db
npt_rc 0 "rollback after the crash tests"
npt_install_on 1.0.0 running
npt_eq "$(cat "$INSTALL/local/db/rows")" "rows of 1.0.0" "the database after the last rollback"

# ---- signals during the switch do not interrupt it ----------------------------------------
cat > "$NPT_W/signal-parent" << 'EOF2'
#!/bin/bash
# Run by the upgrade at the fault point: Ctrl-C, a hang-up and a TERM for the upgrade itself.
kill -INT "$PPID"; kill -HUP "$PPID"; kill -TERM "$PPID"
sleep 0.5
EOF2
chmod +x "$NPT_W/signal-parent"
printf 'txn-switching exec %s\n' "$NPT_W/signal-parent" > "$plan"
NP_FAULT_PLAN=$plan npt_core upgrade 2.0.0
npt_rc 0 "upgrade that gets Ctrl-C, a hang-up and TERM during the switch"
npt_install_on 2.0.0 running

# ---- one install command at a time ---------------------------------------------------------
npt_core rollback --with-db
npt_rc 0 "rollback before the lock test"
printf 'txn-prepared pause %s\n' "$NPT_W/gate" > "$plan"
NP_FAULT_PLAN=$plan PYP_DIST=$DIST "$NPT_CLI" --color=never upgrade 2.0.0 --here "$INSTALL" > "$NPT_W/held.out" 2>&1 &
held=$!
for _ in $(seq 1 100); do
	[ -e "$NPT_W/gate.reached" ] && break
	sleep 0.1
done
[ -e "$NPT_W/gate.reached" ] || npt_fail "the first upgrade never reached its pause: $(tail -n 5 "$NPT_W/held.out")"
npt_core upgrade 2.0.0
npt_rc 8 "a second upgrade while the first is running"
npt_out_has "Another install or upgrade is in progress"
npt_core recover
npt_rc 8 "recover while the upgrade is running"
: > "$NPT_W/gate.go"
wait "$held" || npt_fail "the first upgrade failed after it was let go: $(tail -n 8 "$NPT_W/held.out")"
npt_install_on 2.0.0 running

npt_kill_world
npt_done
