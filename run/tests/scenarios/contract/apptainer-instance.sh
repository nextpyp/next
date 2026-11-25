#!/usr/bin/env bash
# npt: tier=2 tags=harness,contract timeout=180
# The fake apptainer against the real one, for what needs a real image: an instance is started,
# started again, listed (text and JSON), stopped, and a bind with a missing source is refused.
# Both transcripts are compared after process ids and paths are replaced by placeholders.
# The real instance runs the small Rust build image; nothing of nextPYP is started.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test

real=/usr/bin/apptainer
image=""
for candidate in "${NP_RUSTC_SIF:-}" "$NPT_RUN/rustc.sif" /nfs/bartesaghilab/ab690/nextpyp/apptainer/next/run/rustc.sif; do
	if [ -n "$candidate" ] && [ -r "$candidate" ]; then
		image=$candidate
		break
	fi
done
[ -x "$real" ] || npt_skip "apptainer is not installed on this machine"
[ -n "$image" ] || npt_skip "no real image to start an instance from (rustc.sif)"

# The real instance keeps its records in the real home directory.
real_home=$(/usr/bin/getent passwd "$(/usr/bin/id -un)" | cut -d : -f 6)
name=npt-contract-$$
npt_machine
fake_image=$NPT_W/image.sif
npt_image "$fake_image"
npt_site_port > /dev/null

# One conversation with an apptainer. Prints a transcript with the variable parts replaced.
converse() { # program, image
	local program=$1 img=$2 step
	{
		for step in "instance start $img $name" "instance start $img $name" "instance list" \
			"instance list --json" "instance stop $name" "instance list" \
			"exec --bind /nonexistent/npt-source:/mnt $img true"; do
			# shellcheck disable=SC2086 # the step is a list of words
			HOME=$3 npt_run --timeout 120 -- "$program" $step
			printf '$ %s -> status %s\n' "${step//$img/IMAGE}" "$(printf '%s' "$NPT_RC" | tr 0-9 a-j)"
			cat "$NPT_OUT"
		done
	} | sed -e "s#$img#IMAGE#g" -e 's/[0-9][0-9]*/N/g' \
		-e 's#"log\(Err\|Out\)Path": "[^"]*\.\(err\|out\)"#"logPath": "LOG"#' \
		-e '/^INFO: *Terminating squashfuse/d' -e '/^INFO: *Timeouts can be caused/d' -e 's/  *$//' \
		-e 's/^\(INSTANCE NAME\|npt-contract-N\)  */\1 /' -e 's/ \(PID\|N\)  *\(IP  *\)\{0,1\}/ \1 /'
}

# Whatever happens, the real instance does not outlive this test.
npt_at_exit "HOME='$real_home' '$real' instance stop '$name'"

converse "$real" "$image" "$real_home" > "$NPT_W/real.txt"
converse apptainer "$fake_image" "$HOME" > "$NPT_W/fake.txt"

if ! diff -u "$NPT_W/real.txt" "$NPT_W/fake.txt" > "$NPT_W/diff.txt"; then
	cat "$NPT_W/diff.txt"
	npt_fail "the fake apptainer and the real one answer differently (real is the - side above)"
fi
grep -q '^npt-contract-N N IMAGE$' "$NPT_W/real.txt" || npt_fail "the real listing has no line for the instance: $(tr '\n' '|' < "$NPT_W/real.txt")"
npt_kill_world
npt_done
