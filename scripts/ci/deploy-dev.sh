#!/bin/bash
# Rebuild the development website from this checkout and restart it.
#
# Run by the deploy-dev job of .gitlab-ci.yml, right after the job has fast-forwarded this
# checkout to the pushed commit. It also runs by hand, from anywhere: scripts/ci/deploy-dev.sh
#
# This checkout is the directory the website runs from. It holds files of this one site that
# git does not track (run/config.toml, the containers, cluster templates, workflows), so
# nothing here resets, cleans or stashes. The job only ever fast-forwards.
#
# The build finishes before the running website is stopped: a commit that does not compile
# fails here and leaves the website as it was.
set -euo pipefail

die() {
	printf 'deploy-dev: %s\n' "$*" >&2
	exit 1
}

root=$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$root"

head=$(git rev-parse HEAD)
printf 'deploy-dev: %s is at %s\n' "$root" "$head"
if [ -n "${CI_COMMIT_SHA:-}" ]; then
	# A later push may already be here. A checkout that does not hold the pushed commit
	# was not fast-forwarded, and building it would deploy something else.
	git merge-base --is-ancestor "$CI_COMMIT_SHA" "$head" \
		|| die "this checkout does not contain the pushed commit $CI_COMMIT_SHA"
fi

[ -f run/config.toml ] || die "run/config.toml is missing: this is not the website's checkout"
[ -f local.properties ] || die "local.properties is missing (it names the pyp checkout)"

java_home=""
for dir in .jdk/jdk-17*; do
	if [ -x "$dir/bin/javac" ]; then
		java_home=$root/$dir
		break
	fi
done
[ -n "$java_home" ] || die "no JDK 17 under $root/.jdk"
export JAVA_HOME=$java_home
export PATH="$JAVA_HOME/bin:$PATH"

# Without a terminal the start returns as soon as the container is up. With this it waits
# until the website answers, and fails with the last log lines when it does not.
export NP_HEALTH_SPIN=1

# No daemon: nothing of this build stays behind in the job, and the next one starts clean.
./gradlew containerRerun --console=plain --no-daemon < /dev/null

printf 'deploy-dev: the website was rebuilt from %s\n' "$head"
