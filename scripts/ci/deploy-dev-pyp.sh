#!/bin/bash
# Bring the pyp checkout of the development website up to date after a push to pyp master.
#
# Run by the deploy-dev-pyp job of scripts/ci/pyp.gitlab-ci.yml. pyp jobs read their sources
# from that checkout when they start, so a pull is all most changes need. The website itself
# reads two files of it, when it is built (nextpyp.toml, the version) and when it starts
# (config/pyp_config.toml, the blocks and their arguments): a change to either rebuilds and
# restarts the website.
#
# Like the website's checkout, this one is only ever fast-forwarded. Edits in it that are not
# committed stay as they are; a push that touches the same files makes the pull fail, and the
# checkout is then sorted out by hand.
#
#   PYP_DEV_DIR  the pyp checkout (default /nfs/bartesaghilab/ab690/nextpyp/pyp)
set -euo pipefail

PYP_DEV_DIR=${PYP_DEV_DIR:-/nfs/bartesaghilab/ab690/nextpyp/pyp}

die() {
	printf 'deploy-dev-pyp: %s\n' "$*" >&2
	exit 1
}

here=$(CDPATH='' cd -- "$(dirname "${BASH_SOURCE[0]}")" && pwd)

branch=$(git -C "$PYP_DEV_DIR" rev-parse --abbrev-ref HEAD)
[ "$branch" = master ] || die "$PYP_DEV_DIR is on branch $branch, not master"

before=$(git -C "$PYP_DEV_DIR" rev-parse HEAD)
git -C "$PYP_DEV_DIR" pull --ff-only origin master
after=$(git -C "$PYP_DEV_DIR" rev-parse HEAD)
printf 'deploy-dev-pyp: %s went from %s to %s\n' "$PYP_DEV_DIR" "$before" "$after"
if [ -n "${CI_COMMIT_SHA:-}" ]; then
	git -C "$PYP_DEV_DIR" merge-base --is-ancestor "$CI_COMMIT_SHA" "$after" \
		|| die "the checkout does not contain the pushed commit $CI_COMMIT_SHA"
fi

if git -C "$PYP_DEV_DIR" diff --quiet "$before" "$after" -- nextpyp.toml config/pyp_config.toml; then
	printf 'deploy-dev-pyp: nothing the website reads changed; it keeps running\n'
	exit 0
fi

printf 'deploy-dev-pyp: nextpyp.toml or config/pyp_config.toml changed; rebuilding the website\n'
# The commit of this pipeline is a pyp commit. The website's checkout is not asked about it.
unset CI_COMMIT_SHA
"$here/deploy-dev.sh"
"$here/smoke-dev.sh"
