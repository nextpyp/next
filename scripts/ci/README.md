# Push-to-deploy

A push to `master` of `next` or `pyp` on gitlab.cs.duke.edu starts a pipeline. Nothing else
does: other branches are not built.

| Push to | Job | Machine | What it does |
|---|---|---|---|
| next | `deploy-dev` | research-bartesaghilab-03 | Fast-forwards the website's checkout to the pushed commit and runs `./gradlew containerRerun`. |
| next | `smoke-dev` | research-bartesaghilab-03 | Checks that the website answers and serves the pushed commit. |
| pyp | `deploy-dev-pyp` | research-bartesaghilab-03 | Fast-forwards the pyp checkout the website reads. Rebuilds the website if `nextpyp.toml` or `config/pyp_config.toml` changed. |
| pyp | `docs` | a shared runner | Builds the Sphinx docs with `docs/requirements_docs_minimal.txt` and keeps the HTML as the `public` artifact. |
| both | `release-test` | research-bartesaghilab-02 | Publishes the `test` release. Waits to be started. |

The pipelines are `.gitlab-ci.yml` (next) and `scripts/ci/pyp.gitlab-ci.yml` (pyp).

## Day to day

```
git push origin master
glab ci status --live          # follow the pipeline
glab ci trace deploy-dev       # the log of one job
glab ci trigger release-test   # publish the test release
```

To pass more options to `scripts/release-version.sh` (for example `--republish` to replace a
numbered version already published), start the manual `release-test` job with the variable
`RELEASE_ARGS` set, in GitLab's "Run job" form or through the API's `job_variables_attributes`.

A commit that does not compile fails `deploy-dev` and leaves the website running as it was.
A job on research-bartesaghilab-03 also runs by hand: `scripts/ci/deploy-dev.sh`,
`scripts/ci/smoke-dev.sh`.

`release-test` builds next every time. pyp's own code ships in every release as
`pyp-code.tar.gz`, made in seconds from the pyp checkout's commit (`apptainer/bundle.sh` in
pyp), and installs bind it over the code in the pyp container. The container itself
(`apptainer/pyp.def`: system packages, the programs pyp runs and their environments; hours)
is built only when something it is built from changed since its last build, such as
`externals.sh`, `requirements.txt` or the cryoluge and csp2 checkouts; the log names what
changed. A commit to pyp's code builds nothing, and the release links the image of the build
before instead of copying 57 GB. To force a build, run the release by hand with
`--pyp always`; to accept a container built by hand, with `--pyp reuse` (see
`scripts/release-version.sh --help`).

## The two checkouts are deploy targets

`/nfs/bartesaghilab/micromon/research-bartesaghilab-03/next` and
`/nfs/bartesaghilab/ab690/nextpyp/pyp` are what the website runs from. The jobs only
fast-forward them. They hold files of this site that git does not track, so never run
`git reset --hard` or `git clean` there, and never force-push `master`: a checkout that
cannot fast-forward fails every deploy until it is sorted out by hand.

A commit made in one of those checkouts has to be pushed before the next push from elsewhere,
for the same reason.

## Setting it up, once

1. **GitLab, group `nextpyp`**: create two group runners (Build > Runners > New group runner).
   Tag one `dev-site` and the other `release`. For both: "Protected", and not "Run untagged
   jobs". Keep the token each one shows.
2. **GitLab, both projects**: protect `master` (Settings > Repository > Protected branches).
3. **GitLab, project `pyp`**: Settings > CI/CD > General pipelines > CI/CD configuration
   file: `scripts/ci/pyp.gitlab-ci.yml@nextpyp/next`.
4. **research-bartesaghilab-03** (tag `dev-site`) and **research-bartesaghilab-02** (tag
   `release`), as the account that owns the checkouts:
   ```
   /nfs/bartesaghilab/micromon/research-bartesaghilab-03/next/scripts/ci/install-runner.sh
   sudo loginctl enable-linger "$USER"
   ```
5. **research-bartesaghilab-02**, so the pyp build runs with no terminal: these sudoers rules,
   replacing `ACCOUNT`. The machine is managed by OIT's Puppet, which deletes files in
   `/etc/sudoers.d` that it does not manage, every 4 hours, so ask OIT to install them.
   Added by hand with `visudo -f /etc/sudoers.d/nextpyp-release`, they last until the next
   Puppet run.
   ```
   Defaults!/nfs/bartesaghilab/ab690/nextpyp/pyp/apptainer/build.sh env_keep += "INTEL_ROOT"
   ACCOUNT ALL=(root) NOPASSWD: /nfs/bartesaghilab/ab690/nextpyp/pyp/apptainer/build.sh
   ```
   The rule leaves out `SETENV`, which would let the account give the script any environment,
   `LD_PRELOAD` included. The script needs only `INTEL_ROOT`, which `env_keep` lets through
   `sudo --preserve-env=INTEL_ROOT`. Whoever can rename the folders on the script's path
   chooses what runs as root, so `/fastrs/bartesaghi`, which the group `bartesaghilab` can
   write, needs the sticky bit: `chmod +t /fastrs/bartesaghi`.
6. **Check that nothing asks for a password.** Each of these must succeed as it stands:
   ```
   ssh -o BatchMode=yes -T git@gitlab.cs.duke.edu       # on both machines
   ssh -o BatchMode=yes hpc-bartesaghi-xfer-01 true     # on research-bartesaghilab-02
   VBoxManage list vms                                  # on research-bartesaghilab-02
   sudo -n -l /nfs/bartesaghilab/ab690/nextpyp/pyp/apptainer/build.sh   # on research-bartesaghilab-02
   ```
   Where the first fails, give that machine a key without a passphrase and add it to the
   projects as a read-only deploy key.
7. **GitLab, project `next`**: make the jobs on the website take turns in the order of their
   pipelines, so one push's `smoke-dev` runs before the next push's `deploy-dev`:
   ```
   glab api -X PUT projects/nextpyp%2Fnext/resource_groups/dev-site -f process_mode=oldest_first
   glab api projects/nextpyp%2Fnext/resource_groups/dev-site     # shows "process_mode"
   ```
   The group exists once a pipeline has run. Without this, `smoke-dev` of an earlier push
   can fail because the next push was deployed in between.
8. **research-bartesaghilab-02**: record the pyp container there is as current, so the first
   release does not build it again:
   ```
   NIGHTLY=/nfs/bartesaghilab/www/files/pyp/test INTEL_ROOT=/fastrs/bartesaghi/ab690/intel-2020 \
     /nfs/bartesaghilab/micromon/research-bartesaghilab-03/next/scripts/release-version.sh \
     --from pyp --pyp reuse --version test
   ```

## Who can run what

The runners run what is on `master` as the account that installed them, on both machines.
With the sudoers rule, a push that changes `apptainer/build.sh` in pyp runs as root on
research-bartesaghilab-02. Protected runners and a protected `master` limit that to the
people allowed to push to `master`. Keep that list short.
