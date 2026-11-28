#!/bin/bash
# Check that the development website is up and serves the commit that is checked out here.
#
# Run by the smoke-dev job of .gitlab-ci.yml after deploy-dev; it also runs by hand.
# It asks the website itself, not the proxy in front of it, so no login is involved:
#
#   1. /kv/admin/info answers. That call counts the users, so the database answers too.
#   2. /kv/apps/version answers with a version.
#   3. The commit the website says it was built from is the pipeline's commit ($CI_COMMIT_SHA),
#      or this checkout's HEAD when run by hand. A website that did not restart (it was
#      "already running") or restarted from an old build fails here.
#
#   SITE_URL       where the website listens (default: the development site)
#   SMOKE_WAIT     seconds to wait for the first answer (default 300)
#   SMOKE_LOG_DIR  the website's logs; their last lines are printed when a check fails
set -euo pipefail

SITE_URL=${SITE_URL:-http://research-bartesaghilab-03.rc.duke.edu:8080}
SMOKE_WAIT=${SMOKE_WAIT:-300}
SMOKE_LOG_DIR=${SMOKE_LOG_DIR:-/scratch/local/logs}

root=$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)

fail() {
	local log
	printf 'smoke-dev: FAILED: %s\n' "$*" >&2
	for log in init.log micromon mongod; do
		if [ -r "$SMOKE_LOG_DIR/$log" ]; then
			printf '\n---- last lines of %s ----\n' "$SMOKE_LOG_DIR/$log" >&2
			tail -n 40 "$SMOKE_LOG_DIR/$log" >&2
		fi
	done
	exit 1
}

# One call to a service of the website. Prints the answer; fails unless the status is 200.
call() { # path below /kv
	curl --silent --show-error --fail --max-time 20 \
		-X POST -H 'Content-Type: application/json' \
		--data '{"id":0,"method":"","params":[]}' \
		"$SITE_URL/kv/$1"
}

# The value of one text field of an answer. The result is JSON inside a JSON string.
field() { # answer, name
	printf '%s\n' "$1" | sed -n 's/.*\\"'"$2"'\\":\\"\([^"\\]*\)\\".*/\1/p'
}

printf 'smoke-dev: checking %s\n' "$SITE_URL"

deadline=$((SECONDS + SMOKE_WAIT))
until info=$(call admin/info 2> /dev/null); do
	[ "$SECONDS" -lt "$deadline" ] || fail "nothing answered at $SITE_URL/kv/admin/info within ${SMOKE_WAIT}s"
	sleep 5
done
case $info in
	*'"result":"{'*) ;;
	*) fail "admin/info answered without a result: $(printf '%s' "$info" | cut -c 1-300)" ;;
esac
printf 'smoke-dev: ok   admin/info answers (the database too)\n'

version_answer=$(call apps/version) || fail "apps/version did not answer"
version=$(field "$version_answer" version)
[ -n "$version" ] || fail "apps/version gave no version: $(printf '%s' "$version_answer" | cut -c 1-300)"
printf 'smoke-dev: ok   version %s\n' "$version"

got=$(field "$info" commit)
[ -n "$got" ] || fail "the website does not say which commit it was built from"
if [ -n "${CI_COMMIT_SHA:-}" ]; then
	want=$CI_COMMIT_SHA
	if [ "$got" != "$want" ]; then
		fail "the website serves commit $got, and this pipeline is for $want. It did not restart, it restarted from an older build, or another deploy ran in between."
	fi
else
	want=$(git -C "$root" rev-parse HEAD)
	if [ "$got" != "$want" ]; then
		fail "the website serves commit $got, and the checkout is at $want. It did not restart, or it restarted from an older build."
	fi
fi
printf 'smoke-dev: ok   serving commit %s\n' "$got"
