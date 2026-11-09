#!/bin/bash
# Build nextpyp RPM and DEB with nfpm. No containers in the payload.
# The Gradle task packageDistro runs this. nfpm is not vendored.
set -euo pipefail
root=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
pack=$root/run/packaging
version=${NEXTPYP_VERSION:-}
if [ -z "$version" ] && [ -f "$root/../pyp/nextpyp.toml" ]; then
  version=$(sed -n 's/^version = "//p' "$root/../pyp/nextpyp.toml" | sed 's/"$//')
fi
if [ -z "$version" ]; then
  echo "ERROR: No nextPYP version. Set NEXTPYP_VERSION or keep ../pyp/nextpyp.toml." >&2
  exit 2
fi
if ! command -v nfpm >/dev/null 2>&1; then
  echo "ERROR: nfpm is not on PATH." >&2
  echo "Install the static binary from https://github.com/goreleaser/nfpm/releases" >&2
  echo "and put it on PATH, then re-run: ./gradlew packageDistro" >&2
  exit 3
fi
stage=$root/build/dist/stage
rm -rf "$stage"
mkdir -p "$stage/payload/lib" "$stage/scripts" "$stage/units"
copy() { cp -f "$1" "$2"; }
# nextpyp configure runs this copy of the installer. A release build fills in the
# version the same way, and the installer refuses to run with the placeholder.
sed "s/__TARGET_VERSION__/$version/g" "$root/run/install" > "$stage/payload/install"
if grep -q '__TARGET_VERSION__' "$stage/payload/install"; then
  echo "ERROR: install still contains __TARGET_VERSION__." >&2
  exit 4
fi
copy "$root/run/nextpyp" "$stage/payload/nextpyp"
copy "$root/run/host-processor" "$stage/payload/host-processor"
copy "$root/run/user-processor" "$stage/payload/user-processor"
copy "$root/run/uninstall" "$stage/payload/uninstall"
copy "$root/run/nextpyp-config" "$stage/payload/nextpyp-config"
copy "$root/run/lib/nextpyp-ops.sh" "$stage/payload/lib/nextpyp-ops.sh"
copy "$root/run/lib/nextpyp-phase2.sh" "$stage/payload/lib/nextpyp-phase2.sh"
copy "$root/run/cluster-templates/default.peb" "$stage/payload/default.peb"
copy "$pack/install.env" "$stage/payload/install.env"
copy "$pack/nextPYP.service" "$stage/units/nextPYP.service"
copy "$pack/nextPYP-fetch.service" "$stage/units/nextPYP-fetch.service"
copy "$pack/nextPYP-rprox.service" "$stage/units/nextPYP-rprox.service"
copy "$pack/sysusers.d/nextpyp.conf" "$stage/payload/nextpyp.sysusers"
copy "$pack/tmpfiles.d/nextpyp.conf" "$stage/payload/nextpyp.tmpfiles"
sed "s/__VERSION__/$version/" "$pack/scripts/preinstall.sh" > "$stage/scripts/preinstall.sh"
cp -f "$pack/scripts/postinstall.sh" "$stage/scripts/postinstall.sh"
cp -f "$pack/scripts/preremove.sh" "$stage/scripts/preremove.sh"
cp -f "$pack/scripts/postremove.sh" "$stage/scripts/postremove.sh"
chmod 755 "$stage/scripts/"*.sh "$stage/payload/nextpyp" "$stage/payload/install" "$stage/payload/nextpyp-config"
cat > "$stage/nfpm.yaml" << EOF
name: nextpyp
arch: amd64
platform: linux
version: "$version"
release: "1"
maintainer: "nextPYP <lab@duke.edu>"
description: nextPYP web application
homepage: https://nextpyp.app
license: "see the project"
depends:
  - apptainer
  - wget
  - systemd
contents:
  - src: payload/install
    dst: /usr/lib/nextpyp/install
    file_info: { mode: 0755 }
  - src: payload/nextpyp
    dst: /usr/bin/nextpyp
    file_info: { mode: 0755 }
  - src: payload/host-processor
    dst: /usr/bin/nextpyp-host-processor
    file_info: { mode: 0755 }
  - src: payload/user-processor
    dst: /usr/lib/nextpyp/user-processor
    file_info: { mode: 0755 }
  - src: payload/uninstall
    dst: /usr/lib/nextpyp/uninstall
    file_info: { mode: 0755 }
  - src: payload/nextpyp-config
    dst: /usr/lib/nextpyp/nextpyp-config
    file_info: { mode: 0755 }
  - src: payload/lib/nextpyp-ops.sh
    dst: /usr/lib/nextpyp/lib/nextpyp-ops.sh
    file_info: { mode: 0644 }
  - src: payload/lib/nextpyp-phase2.sh
    dst: /usr/lib/nextpyp/lib/nextpyp-phase2.sh
    file_info: { mode: 0644 }
  - src: payload/default.peb
    dst: /usr/share/nextpyp/templates/default.peb
    file_info: { mode: 0644 }
  - src: payload/install.env
    dst: /etc/nextpyp/install.env
    type: config|noreplace
    file_info: { mode: 0640 }
  - src: units/nextPYP.service
    dst: /usr/lib/systemd/system/nextPYP.service
    file_info: { mode: 0644 }
  - src: units/nextPYP-fetch.service
    dst: /usr/lib/systemd/system/nextPYP-fetch.service
    file_info: { mode: 0644 }
  - src: units/nextPYP-rprox.service
    dst: /usr/lib/systemd/system/nextPYP-rprox.service
    file_info: { mode: 0644 }
  - src: payload/nextpyp.sysusers
    dst: /usr/lib/sysusers.d/nextpyp.conf
    file_info: { mode: 0644 }
  - src: payload/nextpyp.tmpfiles
    dst: /usr/lib/tmpfiles.d/nextpyp.conf
    file_info: { mode: 0644 }
scripts:
  preinstall: scripts/preinstall.sh
  postinstall: scripts/postinstall.sh
  preremove: scripts/preremove.sh
  postremove: scripts/postremove.sh
rpm:
  group: Applications/Engineering
EOF
# The login-node subpackage: the helper, the sudoers drop-in, and the users group.
# reference/hpc-request.rst describes the same three items.
login=$stage/login
mkdir -p "$login"
copy "$root/run/user-processor" "$login/user-processor"
copy "$pack/nextpyp.sudoers" "$login/nextpyp.sudoers"
{
  cat "$pack/nextpyp-login.yaml"
  cat << EOF
version: "$version"
release: "1"
maintainer: "nextPYP <lab@duke.edu>"
description: nextPYP user-switch helper for a SLURM login node
homepage: https://nextpyp.app
license: "see the project"
EOF
} > "$login/nfpm.yaml"
out=$root/build/dist
mkdir -p "$out"
(
  cd "$stage"
  nfpm package -p rpm -t "$out" -f nfpm.yaml
  nfpm package -p deb -t "$out" -f nfpm.yaml
)
(
  cd "$login"
  nfpm package -p rpm -t "$out" -f nfpm.yaml
  nfpm package -p deb -t "$out" -f nfpm.yaml
)
echo "Packages are in $out"
if command -v rpm >/dev/null 2>&1; then
  rpm=$(ls "$out"/nextpyp-*.rpm | head -n 1)
  echo "--- rpm -qp --scripts ---"
  rpm -qp --scripts "$rpm" || true
fi
