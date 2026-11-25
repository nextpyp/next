#!/usr/bin/env bash
# npt: tier=1 tags=harness needs=tty timeout=90
# The launcher itself: exit status, terminal, Ctrl-C, hang-up, time limit, and the census of
# processes left behind. Everything else in the suite rests on these.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test

npt_run -- sh -c 'echo hello; exit 3'
npt_rc 3 "a plain command"
npt_out_has hello

npt_run -- sh -c '[ -t 1 ] && echo is-a-terminal || echo not-a-terminal'
npt_out_has not-a-terminal

npt_run --tty --size 30x100 -- sh -c '[ -t 1 ] && echo is-a-terminal; stty size'
npt_rc 0 "a command on a terminal"
npt_out_has is-a-terminal
npt_out_has "30 100"

# A real Ctrl-C: the interrupt character goes to the terminal and the kernel signals the group.
npt_run --tty --on READY intr -- bash -c 'trap "echo GOT-INT; exit 42" INT; echo READY; sleep 30'
npt_rc 42 "a command interrupted with Ctrl-C"
npt_out_has GOT-INT

# The same key reaches a foreground child that has no handler of its own.
npt_run --tty --on READY intr -- bash -c 'echo READY; sleep 30; echo "child status $?"'
npt_rc 130 "bash after its foreground child was interrupted"

# A hang-up: the terminal goes away, as when an ssh session drops.
npt_run --tty --on READY hup -- bash -c 'trap "echo seen > \"$0\"; exit 0" HUP; echo READY; sleep 30' "$NPT_W/hup"
npt_exists "$NPT_W/hup"

npt_run --timeout 1 -- sleep 30
npt_rc 124 "a command that outlives its time limit"

# A background child that outlives the command is found by the census.
npt_run -- bash -c 'sleep 30 & echo started'
npt_rc 0 "a command that leaves a child behind"
grep -q sleep "$NPT_CENSUS" || npt_fail "the census missed the child left running: $(cat "$NPT_CENSUS")"

npt_kill_world
npt_run -- sh -c 'echo tidy'
npt_no_leftovers

npt_done
