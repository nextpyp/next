# nextPYP website (next)

## Seeing a change on the development website

Nothing is built on your machine. A push to `master` rebuilds the development website on
research-bartesaghilab-03 and checks it; `scripts/ci/README.md` describes the pipeline.

1. Commit and push to `master`.
2. Follow the pipeline: `glab ci status --live`. The log of a job: `glab ci trace deploy-dev`.
   - `deploy-dev` fails on a compile error. The website then still runs the previous commit.
   - `smoke-dev` passes only when the website answers and serves the pushed commit.
3. When both are green, look at the change at https://research-bartesaghilab-03.oit.duke.edu
   in the browser, where the user is signed in with Duke single sign-on. Do not report a
   change to the interface as working before you have looked at it there.
4. Publish the test release only when asked to: `glab ci trigger release-test`.

## Rules

- Never force-push `master`. The website's checkout only fast-forwards; rewritten history
  fails every deploy until someone repairs it by hand.
- On the servers, the checkouts `/nfs/bartesaghilab/micromon/research-bartesaghilab-03/next`
  and `/nfs/bartesaghilab/ab690/nextpyp/pyp` are what the website runs from. Never run
  `git reset --hard`, `git clean` or `git stash` in them: they hold files of the site that git
  does not track.
