#!/bin/sh
# Build the wheel of the PYP command-line tools, nextpyp-cli on PyPI, from a published
# release directory.
#
#   scripts/build-wheel.sh <release-directory> <version> [output-directory]
#
# The wheel holds real executables, not Python: the pyp launcher under its five names, the
# seven wrapper scripts, the nextpyp program, and pyp-setup. pip puts them on PATH, and none
# of them needs Python to run. The compute container (tens of GiB) cannot go on PyPI; pyp-setup
# downloads it, checked against the release's signed manifest and against the SHA-256 this
# wheel carries (taken from the release's SHA256SUMS here), so the hash arrives through pip.
#
# The wheel is built with the Python standard library only. PYTHON names the interpreter.
set -eu
if [ $# -lt 2 ]; then
	echo "Usage: build-wheel.sh <release-directory> <version> [output-directory]" >&2
	exit 2
fi
release=$1
version=$2
out=${3:-.}
case $version in
	[0-9]*.[0-9]*.[0-9]*) ;;
	*)
		echo "ERROR: $version is not a numbered version." >&2
		echo "       A wheel is published once and cannot be replaced, so rolling builds get none." >&2
		exit 2
		;;
esac
case $version in
	*[!0-9.]*)
		echo "ERROR: $version is not a numbered version (digits and dots only)." >&2
		exit 2
		;;
esac
for file in SHA256SUMS lib/nextpyp-core cli/launcher cli/pyp_clean.sh cli/pyp_csp.sh cli/pyp_export.sh \
	cli/pyp_gain.sh cli/pyp_mask.sh cli/pyp_prl.sh cli/pyp_rlp.sh; do
	if [ ! -f "$release/$file" ]; then
		echo "ERROR: $release/$file is missing; this is not a complete release." >&2
		exit 2
	fi
done
python=${PYTHON:-}
if [ -z "$python" ]; then
	if [ -x /usr/bin/python3 ]; then
		python=/usr/bin/python3
	else
		python=python3
	fi
fi
mkdir -p "$out"
exec "$python" -I - "$release" "$version" "$out" << 'PYEOF'
import base64, hashlib, os, sys, zipfile

release, version, out = sys.argv[1], sys.argv[2], sys.argv[3]
# The project is nextpyp-cli. In file names inside and outside the wheel the hyphen is an
# underscore, as the wheel format asks.
project = "nextpyp-cli"
name = "nextpyp_cli"
tag = "py3-none-manylinux2014_x86_64"
data = "%s-%s.data/scripts" % (name, version)
info = "%s-%s.dist-info" % (name, version)

def read(rel):
    with open(os.path.join(release, rel), "rb") as handle:
        return handle.read()

# Every file the wheel carries must be the one the release's manifest lists.
sums = {}
for line in read("SHA256SUMS").decode().splitlines():
    parts = line.split(None, 1)
    if len(parts) == 2:
        sums[parts[1].strip()] = parts[0]

def checked(rel):
    blob = read(rel)
    if sums.get(rel) != hashlib.sha256(blob).hexdigest():
        sys.exit("ERROR: %s does not match the release's SHA256SUMS" % rel)
    return blob

container = sums.get("pyp.sif")
if not container or len(container) != 64:
    sys.exit("ERROR: the release's SHA256SUMS does not list pyp.sif")
# Its size, for the description; the number changes from release to release.
try:
    size = "about %d GiB" % round(os.path.getsize(os.path.join(release, "pyp.sif")) / 2**30)
except OSError:
    size = "tens of GiB"

launcher = checked("cli/launcher")
scripts = {}
for command in ("pyp", "streampyp", "psp", "fyp", "byp"):
    scripts[command] = launcher
for command, rel in (("pcl", "pyp_clean.sh"), ("csp", "pyp_csp.sh"), ("pex", "pyp_export.sh"),
                     ("gyp", "pyp_gain.sh"), ("pmk", "pyp_mask.sh"), ("prl", "pyp_prl.sh"),
                     ("rlp", "pyp_rlp.sh")):
    scripts[command] = checked("cli/" + rel)
scripts["nextpyp"] = checked("lib/nextpyp-core")
scripts["pyp-setup"] = ("""#!/bin/sh
# Fetch the compute container of PYP %(version)s into the current directory (or
# PYP_INSTALL_DIR) and write config.toml there. The container is checked against the
# release's signed manifest and against the hash this package was built with.
exec "$(dirname -- "$0")/nextpyp" install --cli --container-only --version %(version)s \\
	--container-sha256 %(container)s "$@"
""" % {"version": version, "container": container}).encode()

metadata = """Metadata-Version: 2.1
Name: %(project)s
Version: %(version)s
Summary: Command-line tools of nextPYP for cryo-EM and cryo-ET data processing
Home-page: https://nextpyp.app
Project-URL: Documentation, https://nextpyp.app/files/pyp/%(version)s/docs/cli/installation.html
License: BSD-3-Clause
Classifier: Operating System :: POSIX :: Linux
Classifier: Topic :: Scientific/Engineering
Requires-Python: >=3.6
Description-Content-Type: text/plain

The PYP command-line tools: pyp, psp, csp and the others, as ready-to-run programs.

After "pip install nextpyp-cli", run "pyp-setup" in the directory that should hold the
compute container (%(size)s). It downloads the container of this exact version,
verifies it, and writes config.toml. Then set PYP_CONFIG as it tells you.

Apptainer must be installed on every machine the commands run on.
Documentation: https://nextpyp.app/files/pyp/%(version)s/docs/cli/installation.html
""" % {"project": project, "version": version, "size": size}
wheel = "Wheel-Version: 1.0\nGenerator: nextpyp build-wheel.sh\nRoot-Is-Purelib: false\nTag: %s\n" % tag

entries = [("%s/%s" % (data, command), blob, 0o755) for command, blob in sorted(scripts.items())]
entries.append(("%s/METADATA" % info, metadata.encode(), 0o644))
entries.append(("%s/WHEEL" % info, wheel.encode(), 0o644))
record = []
for path, blob, _ in entries:
    digest = base64.urlsafe_b64encode(hashlib.sha256(blob).digest()).rstrip(b"=").decode()
    record.append("%s,sha256=%s,%d" % (path, digest, len(blob)))
record.append("%s/RECORD,," % info)
entries.append(("%s/RECORD" % info, ("\n".join(record) + "\n").encode(), 0o644))

target = os.path.join(out, "%s-%s-%s.whl" % (name, version, tag))
partial = target + ".partial"
with zipfile.ZipFile(partial, "w", zipfile.ZIP_DEFLATED) as archive:
    for path, blob, mode in entries:
        item = zipfile.ZipInfo(path, date_time=(1980, 1, 1, 0, 0, 0))
        item.external_attr = (0o100000 | mode) << 16
        item.compress_type = zipfile.ZIP_DEFLATED
        archive.writestr(item, blob)
os.replace(partial, target)
print(target)
PYEOF
