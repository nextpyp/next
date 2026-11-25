#!/usr/bin/env bash
# npt: tier=2 tags=cli needs=cli timeout=120
# run/nextpyp, the script a release ships as "nextpyp", only finds the program of its release
# and runs it with the arguments it was given. Through the launcher of an install it knows
# which install it is for; without the program it says what is missing.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test
npt_machine

release=$NPT_W/release
mkdir -p "$release/lib"
cp "$NPT_RUN/nextpyp" "$release/nextpyp"
cp "$NPT_CLI" "$release/lib/nextpyp-core"

npt_run -- "$release/nextpyp" help
npt_rc 0 "nextpyp help"
npt_out_has "upgrade"
npt_out_has "doctor"
npt_run -- "$release/nextpyp" no-such-command
npt_rc 2 "an unknown command"

# Through an install's launcher: NP_HERE says which install.
install=$(npt_permanent_dir install)
mkdir -p "$install/local" "$install/shared"
printf 'version = "1.0.0"\nowner = "%s"\n' "$(/usr/bin/id -un)" > "$install/installed.toml"
printf '[web]\nlocalDir = "%s"\nsharedDir = "%s"\n' "$install/local" "$install/shared" > "$install/config.toml"
NP_HERE=$install npt_run -- "$release/nextpyp" maintenance on "a reason with spaces"
npt_rc 0 "maintenance through the script"
grep -q "a reason with spaces" "$install/maintenance" || npt_fail "the arguments did not reach the program whole"
NP_HERE=$install npt_run -- "$release/nextpyp" version
npt_rc 0 "version through the script"
npt_out_has "1.0.0"

# Without the program.
rm -f "${release:?}/lib/nextpyp-core"
npt_run -- "$release/nextpyp" status
npt_rc 3 "nextpyp without its program"
npt_out_has "The nextpyp program is missing."
npt_done
