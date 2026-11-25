#!/usr/bin/env bash
# npt: tier=2 tags=wizard,install needs=cli timeout=300
# The setup questions through a real terminal. Each answer is checked where it is given: a
# relative path, a system directory, a file where a folder is wanted, a data folder that
# covers /etc. The question says what is wrong with the value that was typed and is asked
# again; the earlier answers are kept; nothing is written until the last question is answered.
# Then the install runs with the answers, and they are saved as data. (C11, C12)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
export NO_COLOR=1
DATA=$(npt_permanent_dir data)
printf 'not a folder\n' > "$DATA/a-file"
mkdir -p "$DATA/microscope"

# The nth time a question is asked is the trigger for the nth answer.
asked() { # question text, n
	printf '(%s \\[.*){%s}' "$1" "$2"
}

# ---- cancelled at the end: nothing but the answers file ----------------------------------------
PYP_INSTALL_DIR="" npt_installer --tty --size 50x200 \
	--on "$(asked 'Install directory' 1)" 'send:my/install\n' \
	--on "$(asked 'Install directory' 2)" 'send:/etc/nextpyp\n' \
	--on "$(asked 'Install directory' 3)" "send:$INSTALL\n" \
	--on "$(asked 'Storage folder' 1)" "send:$DATA/a-file\n" \
	--on "$(asked 'Storage folder' 2)" "send:$DATA/store\n" \
	--on 'Use it anyway\? \[y/N\]' 'send:y\n' \
	--on "$(asked 'blank for none.' 1)" 'send:microscope\n' \
	--on "$(asked 'blank for none.' 2)" "send:$DATA/microscope:/etc\n" \
	--on "$(asked 'blank for none.' 3)" "send:$DATA/microscope\n" \
	--on 'only from this computer\? \[Y/n\]' 'send:\n' \
	--on 'when you log in\? \[Y/n\]' 'send:n\n' \
	--on 'Proceed\? \[Y/n\]' 'send:n\n' \
	-- --interactive
npt_rc 2 "a setup that was cancelled at the last question"
text=$(npt_out_text)
has() { case "$text" in *"$1"*) ;; *) npt_fail "the output does not say: $1 -- $(npt_tail)" ;; esac; }
has '"my/install" is not an absolute path'
has '/etc/nextpyp is inside a system directory'
has "$DATA/a-file exists and is not a directory"
has '"microscope" is not an absolute path'
has '/etc is a system directory'
has "- Store data in $DATA/store"
has "- Open these data folders in the container: $DATA/microscope"
has "Setup was cancelled."
[ -z "$(ls -A "$INSTALL")" ] || npt_fail "a cancelled setup wrote into the install directory: $(ls -A "$INSTALL")"
npt_absent "$DATA/store"

# ---- again: the saved answers are the defaults, and Enter accepts each ------------------------
PYP_INSTALL_DIR="" npt_installer --tty --size 50x200 \
	--on "$(asked 'Install directory' 1)" 'send:\n' \
	--on "$(asked 'Storage folder' 1)" 'send:\n' \
	--on 'Use it anyway\? \[y/N\]' 'send:y\n' \
	--on "$(asked 'blank for none.' 1)" 'send:\n' \
	--on 'only from this computer\? \[Y/n\]' 'send:\n' \
	--on 'when you log in\? \[y/N\]' 'send:\n' \
	--on 'Proceed\? \[Y/n\]' 'send:\n' \
	-- --interactive
npt_rc 0 "the setup, accepted"
text=$(npt_out_text)
has "Install directory [$INSTALL]:"
has "Storage folder [$DATA/store]:"
has "Data folders, separated by colons (blank for none) [$DATA/microscope]:"
has "Start nextPYP when you log in? [y/N]:"
has "Finished installing nextPYP 2.0.0."
grep -q "^binds = \['$DATA/microscope'\]" "$DATA/store/sharedExec/config.toml" || npt_fail "config.toml does not hold the data folder: $(grep binds "$DATA/store/sharedExec/config.toml")"
grep -q '^auth = "login"' "$DATA/store/sharedExec/config.toml" || npt_fail "the wizard's install has no login"
grep -q "^localDir = '$DATA/store/local'" "$DATA/store/sharedExec/config.toml" || npt_fail "config.toml does not use the storage folder"
npt_eq "$(readlink "$INSTALL/local")" "$DATA/store/local" "the link to the local folder"
# The answers are data: KEY=value lines, readable only by the owner.
answers=$INSTALL/.np/answers
grep -qx "PYP_STORAGE=$DATA/store" "$answers" || npt_fail "the answers file does not hold the storage folder"
grep -qx "PYP_WIZARD_DONE=1" "$answers" || npt_fail "the answers are not marked as accepted"
npt_eq "$(stat -c %a "$answers")" 600 "the mode of the answers file"

npt_kill_world
npt_done
