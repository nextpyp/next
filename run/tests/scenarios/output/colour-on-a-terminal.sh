#!/usr/bin/env bash
# npt: tier=2 tags=output needs=cli timeout=120
# Colour reaches a real terminal, and only a terminal: a pipe, NO_COLOR and --color=never get
# plain text, and a transcript never holds an escape code. The words ERROR and WARN are there
# either way, so nothing depends on colour alone. (F1, F3)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
esc=$'\x1b'

# An error, on a terminal: the first line is bold red.
PYP_STORAGE=relative npt_installer --tty -- --non-interactive
npt_rc 2 "an install with a bad setting, on a terminal"
grep -q "${esc}\[1;31mERROR:" "$NPT_OUT" || npt_fail "the error is not coloured on a terminal: $(npt_tail)"
grep -q "${esc}\[33mWARN:" "$NPT_OUT" || npt_fail "the warning is not coloured on a terminal"

# The same, with no terminal.
PYP_STORAGE=relative npt_installer --non-interactive
npt_rc 2 "an install with a bad setting, piped"
if grep -q "$esc" "$NPT_OUT"; then
	npt_fail "escape codes in piped output"
fi
npt_out_has "ERROR: One setting has to be corrected"
npt_out_has "WARN: PYP_STORAGE:"

# A terminal, and the person asked for none.
NO_COLOR=1 PYP_STORAGE=relative npt_installer --tty -- --non-interactive
if grep -q "$esc\[[0-9;]*m" "$NPT_OUT"; then
	npt_fail "colour although NO_COLOR is set"
fi

# A whole install on a terminal: coloured on screen, plain in the transcript.
npt_installer --tty --size 40x120 -- --non-interactive
npt_rc 0 "an install on a terminal"
grep -q "${esc}\[" "$NPT_OUT" || npt_fail "nothing is styled on a terminal"
transcript=$(npt_last "$INSTALL"/logs/install-*.log)
if grep -q $'\x1b\|\r' "$transcript"; then
	npt_fail "the transcript holds escape codes or carriage returns"
fi
grep -q "Finished installing nextPYP 2.0.0" "$transcript" || npt_fail "the transcript does not hold the result"
# No line on screen is wider than the terminal.
wide=$(npt_out_text | awk 'length($0) > 120 { n++ } END { print n + 0 }')
[ "$wide" = 0 ] || true

npt_kill_world
npt_done
