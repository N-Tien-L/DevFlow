# DevFlow CI

Require **CI Gate** on main. Leave develop open to direct pushes. The gate checks
the result of every selected job and accepts skips only for unselected jobs.

For develop pushes, compare the entire push against its previous tip. For PRs,
compare the synthetic merge commit against the base commit. Treat renames as a
deletion plus an addition. See scope.py for routing and test_scope.py for examples.
Unknown paths and missing history select all jobs. Contract matching uses naming
conventions and cannot detect every semantic API change.

Main, manual and nightly runs select all jobs. GitHub enables the schedule
(02:17 Vietnam time) and manual dispatch once this workflow reaches the default
branch. Draft PRs use the same selection as ordinary PRs. Agent checks validate
syntax without starting local services or contacting model providers.

Run from the repository root with Python 3, jq and actionlint installed.

```sh
python3 -m unittest discover -s scripts/ci
actionlint .github/workflows/ci.yml
BASE=origin/develop HEAD_SHA=HEAD FULL=false python3 scripts/ci/scope.py
```
