#!/bin/bash
# Install a GitLab runner for this account on this machine, and keep it running.
#
#   scripts/ci/install-runner.sh
#
# Run it once on each machine that runs jobs of .gitlab-ci.yml, as the account that owns the
# website and the release checkouts. No root is needed for the runner itself. The runner asks
# GitLab for work; nothing connects to this machine.
#
# Before running it, create the runner in GitLab (group nextpyp > Build > Runners > New group
# runner): tag dev-site on the website's machine or release on the build machine, "Protected",
# and not "Run untagged jobs". GitLab then shows a token (glrt-...). This script asks for it,
# or reads it from RUNNER_TOKEN. The token is written to the runner's configuration file,
# which only this account can read, and nowhere else.
#
#   GITLAB_URL       default https://gitlab.cs.duke.edu
#   RUNNER_VERSION   a release such as v17.5.0; default latest. Use the version of the GitLab
#                    server (Help > About) if the latest runner does not register with it.
#   RUNNER_TOKEN     the token from GitLab; asked for when not set
#
# Every file is named after the machine, so machines that share a home directory each get
# their own runner: ~/.gitlab-runner/<machine>.toml, ~/.gitlab-runner/<machine>-builds.
set -euo pipefail

GITLAB_URL=${GITLAB_URL:-https://gitlab.cs.duke.edu}
RUNNER_VERSION=${RUNNER_VERSION:-latest}

die() {
	printf 'install-runner: %s\n' "$*" >&2
	exit 1
}

[ "$(id -u)" != 0 ] || die "run this as the account that owns the checkouts, not as root"
[ "$(uname -m)" = x86_64 ] || die "this script downloads the x86_64 runner; this machine is $(uname -m)"

machine=$(hostname -s)
bin=$HOME/.local/bin/gitlab-runner
dir=$HOME/.gitlab-runner
config=$dir/$machine.toml
unit_dir=$HOME/.config/systemd/user
unit=$unit_dir/gitlab-runner.service

mkdir -p "$(dirname "$bin")" "$dir" "$dir/$machine-builds" "$unit_dir"
chmod 700 "$dir"

if [ ! -x "$bin" ]; then
	url=https://s3.dualstack.us-east-1.amazonaws.com/gitlab-runner-downloads/$RUNNER_VERSION/binaries/gitlab-runner-linux-amd64
	printf 'install-runner: downloading %s\n' "$url"
	curl --fail --location --silent --show-error --output "$bin.tmp" "$url"
	chmod 755 "$bin.tmp"
	mv -f "$bin.tmp" "$bin"
fi
"$bin" --version | head -n 1

if [ -s "$config" ] && grep -q '^\[\[runners\]\]' "$config"; then
	printf 'install-runner: %s already has a runner; not registering another\n' "$config"
else
	token=${RUNNER_TOKEN:-}
	if [ -z "$token" ]; then
		[ -t 0 ] || die "RUNNER_TOKEN is not set, and there is no terminal to ask on"
		printf 'Runner token from GitLab (glrt-...): '
		IFS= read -r -s token
		printf '\n'
	fi
	[ -n "$token" ] || die "no token given"
	# One job at a time: a job restarts the website, or runs the release.
	"$bin" register --non-interactive \
		--config "$config" \
		--url "$GITLAB_URL" \
		--token "$token" \
		--name "$machine" \
		--executor shell \
		--builds-dir "$dir/$machine-builds" \
		--cache-dir "$dir/$machine-cache"
	chmod 600 "$config"
fi

# %h is the home directory and %l the short machine name. On a machine that shares this home
# directory and has no runner of its own, the condition keeps the service from starting.
# KillMode=process: stopping or restarting the runner must not take down what its jobs
# started and left running: the website, the build VM.
cat > "$unit" <<'UNIT'
[Unit]
Description=GitLab runner of this account
After=network-online.target
ConditionPathExists=%h/.gitlab-runner/%l.toml

[Service]
ExecStart=%h/.local/bin/gitlab-runner run --config %h/.gitlab-runner/%l.toml --working-directory %h
Restart=always
RestartSec=10
KillMode=process

[Install]
WantedBy=default.target
UNIT

if systemctl --user daemon-reload 2> /dev/null; then
	systemctl --user enable gitlab-runner.service
	systemctl --user restart gitlab-runner.service
	sleep 2
	systemctl --user --no-pager --lines=5 status gitlab-runner.service || true
else
	printf '\ninstall-runner: this session cannot reach the systemd of this account.\n'
	printf 'Log in to %s directly (not through su or sudo) and run this script again, or start\n' "$machine"
	printf 'the runner by hand inside tmux:\n  %s run --config %s --working-directory %s\n' "$bin" "$config" "$HOME"
fi

user=$(id -un)
if [ "$(loginctl show-user "$user" --property=Linger --value 2> /dev/null)" != yes ]; then
	printf '\ninstall-runner: one step needs root. Without it the runner stops when you log out:\n'
	printf '  sudo loginctl enable-linger %s\n' "$user"
fi

printf '\ninstall-runner: checking the runner against %s\n' "$GITLAB_URL"
"$bin" verify --config "$config"
