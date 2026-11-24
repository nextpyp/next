#!/bin/sh
# Regenerate the Python client (nextpyp-client) from this repo for a release.
# Usage: release-client.sh <nextpyp-client-dir> [<version>]
#
# Runs genPythonApi, copies gen.py and pyp's config/pyp_config.toml into the client,
# sets the client's version, and runs the client's tests. <version> defaults to the
# API version in build.gradle.kts; the client's major.minor must match the API's
# (client X.Y.* speaks API X.Y), so only the patch number may differ.
#
# It doesn't commit, tag, or push. Review the diff, then run the commands it prints.
# Pushing the tag starts the client's CI; publishing to (Test)PyPI is a manual job there.
#
#   JAVA_HOME   default the JDK 17 under .jdk/ in this repo (see docs/BUILD_HPC.md)
#   PYTHON      a Python with pytest and the client's dependencies; default python3
set -e

client=${1:-}
if [ -z "$client" ] || [ ! -f "$client/pyproject.toml" ]; then
	echo "Usage: release-client.sh <nextpyp-client-dir> [<version>]" >&2
	exit 2
fi
client=$(cd "$client" && pwd)
if ! grep -q '^name = "nextpyp-client"$' "$client/pyproject.toml"; then
	echo "$client doesn't look like the nextpyp-client project" >&2
	exit 1
fi
repo=$(cd "$(dirname "$0")/.." && pwd)

api=$(sed -n 's/^val apiVersion = "\([0-9.]*\)"$/\1/p' "$repo/build.gradle.kts")
if [ -z "$api" ]; then
	echo "can't find apiVersion in $repo/build.gradle.kts" >&2
	exit 1
fi
version=${2:-$api}
case $version in
	"${api%.*}".*) ;;
	*)
		echo "client version $version must start with the API's major.minor (${api%.*})" >&2
		exit 1
		;;
esac

# pypDir comes from local.properties, relative to this repo, like the gradle build reads it
pyp=$(sed -n 's/^pypDir=//p' "$repo/local.properties")
case $pyp in
	/*) ;;
	*) pyp=$repo/$pyp ;;
esac
pyp_config=$pyp/config/pyp_config.toml
if [ ! -f "$pyp_config" ]; then
	echo "pyp config not found at $pyp_config (check pypDir in local.properties)" >&2
	exit 1
fi

if [ -z "${JAVA_HOME:-}" ]; then
	for jdk in "$repo"/.jdk/jdk-17*; do
		[ -x "$jdk/bin/javac" ] && JAVA_HOME=$jdk
	done
fi
if [ -z "${JAVA_HOME:-}" ]; then
	echo "set JAVA_HOME to a JDK 17 (see docs/BUILD_HPC.md)" >&2
	exit 1
fi
export JAVA_HOME
PATH=$JAVA_HOME/bin:$PATH

echo "Generating the client for API $api"
(cd "$repo" && ./gradlew genPythonApi --console=plain)

gen=$repo/build/generated-src/python-api/gen.py
gen_api=$(sed -n "s/^API_VERSION = '\([0-9.]*\)'$/\1/p" "$gen")
if [ "$gen_api" != "$api" ]; then
	echo "generated $gen says API $gen_api, expected $api" >&2
	exit 1
fi

cp "$gen" "$client/src/nextpyp/client/gen.py"
cp "$pyp_config" "$client/src/nextpyp/client/pyp_config.toml"
sed -i "s/^version = \"[^\"]*\"$/version = \"$version\"/" "$client/pyproject.toml"
echo "Copied gen.py and pyp_config.toml, set the client version to $version"

echo "Running the client's tests"
(cd "$client" && PYTHONPATH=src:tests "${PYTHON:-python3}" -m pytest -q tests)

cat <<EOF

The client is ready for release $version. Review it, then:

  cd $client
  git diff --stat
  git commit -am "Client $version for nextPYP API $api"
  git tag v$version
  git push origin HEAD v$version

In the tag's pipeline, run publish-testpypi, check the TestPyPI install, then run publish-pypi.
EOF
