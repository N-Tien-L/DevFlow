# DevFlow CI

Require **CI Gate** on develop and main. The gate checks
the result of every selected job and accepts skips only for unselected jobs.

For develop pushes, compare the entire push against its previous tip. For PRs,
compare the synthetic merge commit against the base commit. Treat renames as a
deletion plus an addition. See scope.py for routing and test_scope.py for examples.
Unknown paths and missing history select all jobs. A check that reads a file of
another area needs a route for that file. test_scope.py finds missing routes for
files named by their full path. Frontend and backend changes do not select each
other, because no check compares their API types.

Main, manual and nightly runs select all jobs. GitHub enables the schedule
(02:17 Vietnam time) and manual dispatch once this workflow reaches the default
branch. Draft PRs use the same selection as ordinary PRs. Agent checks validate
syntax and run the unit tests of scripts/qa and scripts/smoke, without starting local
services or contacting model providers.

A merge into develop holds the files that the PR already tested. tested.py proves
this from the GitHub API: one squash commit on the previous tip, the same tree as the
PR head, a head that contains develop, and a successful latest run. Then only the jobs
that write a cache for later PRs run: the Gradle shards, the static split stage, and the
frontend job when package-lock.json changed. Any doubt or API error runs the full selection.

PR title and body edits leave in-flight runs alone and receive a non-required
metadata check. Base changes run full CI against the new base. Pushes each get
their own concurrency group.

Backend selection requires eight successful jobs with inventory proof. Split is
selected separately: changes to tests or to the code of the monolith do not reach the
split stack. The [split check](../split/README.md) runs as four
parallel stages: static checks, one rehearsal per PostgreSQL image and the Gate A
smoke. Each stage must produce its own proof. `scripts/split/check.sh` without an
argument still runs the first three in order. Modules
runs the root checks, including module boundaries, and those of every project that is
neither the app nor a split service. Services A runs the
checks of service-board, services B those of service-auth and service-notification,
services C those of service-ai and service-gitci. Each service shard divides the
test classes over two JVMs. These jobs and modules run two Gradle workers at most,
because more test JVMs on one runner starve the tests with a time limit. App
H2/general runs app checks with PostgreSQL classes excluded. App PostgreSQL A covers
board, B covers AI, configuration, GitCI, notification and schema, C covers auth and
cross-module integration. Each app job compares its report with its share of the
JUnit inventory, including nested classes and parameterized-only classes.

CI publishes report counts and Gradle elapsed time in each backend job's
summary. A failed job stores its summary as a short-lived artifact. Full local
verification remains `./gradlew check :verifyModuleBoundaries` in `backend/`.

Run from the repository root with Python 3, jq and actionlint installed.

```sh
python3 -m unittest discover -s scripts/ci
actionlint .github/workflows/ci.yml .github/workflows/ci-backend.yml
BASE=origin/develop HEAD_SHA=HEAD FULL=false python3 scripts/ci/scope.py
```
