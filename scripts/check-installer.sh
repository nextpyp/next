#!/usr/bin/env bash
# Every check of the installer, in one command. Needs no root.
#
#   scripts/check-installer.sh [--tier N] [--strict] [--only STAGE]...
#
#   --tier N      highest tier of run/tests to run (default 2, see run/tests/run --help)
#   --legacy      accepted and ignored: the shell suite it used to run is gone with the shell
#                 installer it tested
#   --strict      a stage that could not run (tool missing) fails the check; used for a release
#   --only STAGE  run only this stage; may be repeated
#
# Stages, in order:
#   syntax    every installer shell script parses; the launcher parses
#   shell     shellcheck on the scripts written to its standard (the new ones)
#   format    rustfmt would change nothing in src/cli
#   lint      cargo clippy on src/cli, warnings are errors
#   unit      cargo test on src/cli
#   build     the nextpyp binary, which the scenarios drive
#   tests     run/tests up to the chosen tier
#
# Each stage prints one line. The output of a stage is shown only when it fails.
set -uo pipefail

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)
tier=2
strict=0
only=()

while [ $# -gt 0 ]; do
	case "$1" in
		--tier) tier=${2:?--tier needs a number}; shift ;;
		--legacy) ;;
		--strict) strict=1 ;;
		--only) only+=("${2:?--only needs a stage name}"); shift ;;
		-h | --help) sed -n '2,21p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'; exit 0 ;;
		*) echo "check-installer: unknown argument $1" >&2; exit 2 ;;
	esac
	shift
done

for name in ${only[@]+"${only[@]}"}; do
	case "$name" in
		syntax | shell | format | lint | unit | build | tests | legacy) ;;
		*) echo "check-installer: no stage named $name" >&2; exit 2 ;;
	esac
done

logs=$(mktemp -d "${TMPDIR:-/tmp}/check-installer.XXXXXXXX")
trap 'rm -rf "$logs"' EXIT

failed=()
skipped=()

wanted() { # stage
	local name
	[ "${#only[@]}" -eq 0 ] && return 0
	for name in "${only[@]}"; do
		[ "$name" = "$1" ] && return 0
	done
	return 1
}

# Run one stage. A stage function returns 0 (passed), 77 (could not run here) or anything
# else (failed).
stage() { # name, function
	local name=$1 log=$logs/$1.log rc t0=$SECONDS
	wanted "$name" || return 0
	"$2" > "$log" 2>&1
	rc=$?
	case "$rc" in
		0) printf 'ok      %-7s %4ds  %s\n' "$name" "$((SECONDS - t0))" "$(tail -n 1 "$log" | cut -c 1-100)" ;;
		77)
			skipped+=("$name")
			printf 'skip    %-7s        %s\n' "$name" "$(tail -n 1 "$log" | cut -c 1-100)"
			;;
		*)
			failed+=("$name")
			printf 'FAIL    %-7s %4ds\n' "$name" "$((SECONDS - t0))"
			tail -n 60 "$log" | sed 's/^/        | /'
			;;
	esac
}

# The shell scripts that install, upgrade, remove or publish nextPYP.
installer_scripts() {
	local file
	for file in run/install run/nextpyp run/uninstall run/dry-run run/print-root-steps \
		run/lib/nextpyp-ops.sh run/lib/nextpyp-phase2.sh run/nextpyp-config \
		scripts/*.sh run/tests/run run/tests/lib/*.sh
	do
		[ -f "$root/$file" ] && printf '%s\n' "$file"
	done
	(cd "$root" && find run/tests/unit run/tests/scenarios run/tests/fakes -type f 2>/dev/null) | LC_ALL=C sort
}

# The scripts held to shellcheck's standard: the short scripts of a release and the tests.
linted_scripts() {
	local file
	for file in run/install run/nextpyp run/uninstall run/dry-run run/print-root-steps \
		scripts/build-cli.sh scripts/check-installer.sh run/tests/run run/tests/lib/*.sh; do
		[ -f "$root/$file" ] && printf '%s\n' "$file"
	done
	(cd "$root" && find run/tests/unit run/tests/scenarios run/tests/fakes -type f 2>/dev/null) | LC_ALL=C sort
}

# The interpreter a script asks for: sh, bash or python3.
interpreter() { # file
	local first
	IFS= read -r first < "$1" || true
	case "$first" in
		'#!'*python*) echo python3 ;;
		'#!'*bash*) echo bash ;;
		'#!'*) echo sh ;;
		*) echo bash ;;
	esac
}

stage_syntax() {
	local file bad=0 count=0
	cd "$root" || return 1
	while IFS= read -r file; do
		count=$((count + 1))
		case "$(interpreter "$file")" in
			# The system Python, isolated: the same one the launcher runs under, and immune to
			# whatever PYTHONPATH or conda environment the caller's shell carries.
			python3) /usr/bin/python3 -I -c 'import ast, sys; ast.parse(open(sys.argv[1]).read(), sys.argv[1])' "$file" || bad=1 ;;
			# bash for "#!/bin/sh" scripts too: run/install starts as sh and re-runs itself
			# under bash, and where sh is dash, "sh -n" cannot read its bash half.
			*) bash -n "$file" || bad=1 ;;
		esac
	done < <(installer_scripts; echo run/tests/bin/npt-launch)
	[ "$bad" = 0 ] || return 1
	echo "$count scripts parse"
}

stage_shell() {
	local -a files=()
	local file
	cd "$root" || return 1
	if ! command -v shellcheck > /dev/null 2>&1; then
		echo "shellcheck is not installed on this machine"
		return 77
	fi
	while IFS= read -r file; do
		[ "$(interpreter "$file")" = python3 ] || files+=("$file")
	done < <(linted_scripts)
	# The tests source their libraries as "$NPT_ROOT/lib/<name>.sh"; the second source path is
	# where those are. SC2016 is off because the tests hand single-quoted code to another shell
	# on purpose, SC2119 because the test helpers take optional arguments.
	shellcheck --external-sources --source-path=SCRIPTDIR --source-path="$root/run/tests" \
		--exclude=SC2016,SC2119 "${files[@]}" || return 1
	echo "${#files[@]} scripts pass shellcheck"
}

cargo_stage() { # build-cli action, success line
	local rc=0
	"$root/scripts/build-cli.sh" "$1" || rc=$?
	# build-cli.sh exits 3 when Apptainer or the build image is missing.
	[ "$rc" = 3 ] && return 77
	[ "$rc" = 0 ] || return "$rc"
	echo "$2"
}

stage_format() { cargo_stage fmt-check "rustfmt agrees with src/cli"; }
stage_lint() { cargo_stage clippy "clippy has no warnings"; }
stage_build() { cargo_stage build "built build/cli/nextpyp"; }

stage_unit() {
	local rc=0 out
	out=$("$root/scripts/build-cli.sh" test 2>&1) || rc=$?
	printf '%s\n' "$out"
	[ "$rc" = 3 ] && return 77
	[ "$rc" = 0 ] || return "$rc"
	printf '%s\n' "$out" | grep -E '^test result:' | head -n 1
}

stage_tests() {
	local rc=0 out
	out=$("$root/run/tests/run" --tier "$tier" 2>&1) || rc=$?
	printf '%s\n' "$out"
	[ "$rc" = 0 ] || return "$rc"
	# A skipped test did not check anything: with --strict that is a failure.
	if [ "$strict" = 1 ] && ! printf '%s\n' "$out" | grep -qE ', 0 skipped \('; then
		echo "tests were skipped, and --strict does not allow that"
		return 1
	fi
	printf '%s\n' "$out" | grep -E '^[0-9]+ passed, ' | tail -n 1
}

started=$SECONDS
stage syntax stage_syntax
stage shell stage_shell
stage format stage_format
stage lint stage_lint
stage unit stage_unit
stage build stage_build
stage tests stage_tests

echo
if [ "${#skipped[@]}" -gt 0 ]; then
	printf 'not run on this machine: %s\n' "${skipped[*]}"
	[ "$strict" = 1 ] && failed+=("${skipped[@]}")
fi
if [ "${#failed[@]}" -gt 0 ]; then
	printf 'check-installer: FAILED (%s) after %ds\n' "${failed[*]}" "$((SECONDS - started))"
	exit 1
fi
printf 'check-installer: all checks passed in %ds\n' "$((SECONDS - started))"
