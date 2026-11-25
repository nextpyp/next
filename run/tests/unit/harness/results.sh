#!/usr/bin/env bash
# npt: tier=1 tags=harness timeout=60
# The result protocol: what the runner is told for a pass, a failure, a known defect that still
# fails, a known defect that stopped failing, a skip, and a test that dies without a verdict.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test

sample() { # body -> prints the NPT-RESULT line, sets rc
	local file=$NPT_W/sample.sh
	{
		printf '#!/usr/bin/env bash\n# npt: tier=1 tags=sample\n. %q\nnpt_test\n' "$NPT_LIB/npt.sh"
		printf '%s\n' "$1"
	} > "$file"
	rc=0
	line=$(NPT_SCRATCH=$NPT_W/tmp bash "$file" 2>/dev/null | grep '^NPT-RESULT ') || rc=$?
	rc=${PIPESTATUS[0]:-$rc}
}

sample 'npt_done'
case "$line" in "NPT-RESULT pass "*) ;; *) npt_fail "a passing test reported: $line" ;; esac

sample 'npt_fail "it broke"'
case "$line" in "NPT-RESULT fail "*"it broke") ;; *) npt_fail "a failing test reported: $line" ;; esac

sample 'npt_xfail Z9 "known"; npt_fail "still broken"'
case "$line" in "NPT-RESULT xfail "*"Z9: known") ;; *) npt_fail "a known defect reported: $line" ;; esac

sample 'npt_xfail Z9 "known"; npt_done'
case "$line" in "NPT-RESULT xpass "*) ;; *) npt_fail "a fixed defect reported: $line" ;; esac

sample 'npt_skip "not here"'
case "$line" in "NPT-RESULT skip "*"not here") ;; *) npt_fail "a skipped test reported: $line" ;; esac

sample 'exit 0'
case "$line" in "NPT-RESULT fail "*"without npt_done"*) ;; *) npt_fail "a test with no verdict reported: $line" ;; esac

sample 'false; nosuchcommand_xyz; npt_done'
case "$line" in "NPT-RESULT pass "*) ;; *) npt_fail "a test whose checks are explicit reported: $line" ;; esac

npt_done
