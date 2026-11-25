#!/usr/bin/env bash
# npt: tier=2 tags=upgrade,containers needs=cli timeout=360
# A rolling channel publishes a new build under the same version name. For the install that is
# simply another release: its own directory under releases/, and its own compute container,
# because a container's file name carries the start of its hash. Upgrading "to the same
# version" therefore never overwrites or deletes the container that jobs are running, the
# build before it stays to roll back to, and prune removes only what nothing points at. (A5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

# ---- the first build of 2.0.0 ------------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade to the first build"
npt_install_on 2.0.0 running
first_release=$(basename "$(readlink "$INSTALL/current")")
first_container=$(readlink "$CONTAINERS/pyp.sif")
npt_eq "$first_container" "$(npt_container_two)" "the container of the first build"
first_sum=$(sha256sum < "$CONTAINERS/$first_container")
npt_eq "$(npt_installed container)" "$first_container" "the recorded container"

# ---- the channel is republished: same name, other files ----------------------------------------
npt_image "$DIST/nextPYP.sif" web-2.0.0b
npt_image "$DIST/pyp.sif" compute-2.0.0b
npt_release_sign
second_container=$(npt_container_two)
[ "$second_container" != "$first_container" ] || npt_fail "two builds got the same container name"

# Fetching ahead touches nothing that runs.
npt_core upgrade 2.0.0 --prefetch
npt_rc 0 "prefetch of the second build"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$first_container" "the live container after a prefetch"
npt_eq "$(sha256sum < "$CONTAINERS/$first_container")" "$first_sum" "the first build's container after a prefetch"
npt_exists "$CONTAINERS/$second_container"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after a prefetch"

# The upgrade "to the same version", told not to keep the previous one.
PYP_KEEP_PREVIOUS=false npt_core upgrade 2.0.0
npt_rc 0 "upgrade to the second build"
npt_out_lacks "nothing to do"
npt_install_on 2.0.0 running
npt_eq "$(npt_site_label)" web-2.0.0b "the website after the second build"
second_release=$(basename "$(readlink "$INSTALL/current")")
[ "$second_release" != "$first_release" ] || npt_fail "the second build did not get a release of its own"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$second_container" "the live container after the second build"
# The container that was running is whole, and is what a rollback returns to.
npt_eq "$(sha256sum < "$CONTAINERS/$first_container")" "$first_sum" "the first build's container after the upgrade"
npt_eq "$(npt_installed previousContainer)" "$first_container" "the recorded previous container"
npt_exists "$INSTALL/releases/$first_release/.sealed"

# ---- the same again: now there is nothing to do ---------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade when the channel has not moved"
npt_out_has "nothing to do"

# ---- back to the first build, and forward again ---------------------------------------------------
npt_core rollback --accept-migrated-db
npt_rc 0 "rollback to the first build"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the rollback"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$first_container" "the live container after the rollback"
npt_eq "$(basename "$(readlink "$INSTALL/current")")" "$first_release" "the release after the rollback"
npt_core upgrade 2.0.0
npt_rc 0 "upgrade to the second build again"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$second_container" "the live container after upgrading again"

# ---- prune: the build before goes, the one in use stays ---------------------------------------------
npt_core prune --when-idle
npt_rc 0 "prune --when-idle"
npt_out_has "deleted $first_container"
npt_absent "$CONTAINERS/$first_container"
npt_exists "$CONTAINERS/$second_container"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$second_container" "the live container after a prune"
npt_install_on 2.0.0 running

npt_kill_world
npt_done
