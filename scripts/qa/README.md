# DevFlow QA

For five-service E2E run `python3 scripts/qa/e2e_stack.py check` and follow
[P0 smoke](../../docs/e2e/P0_SMOKE_VI.md), [the full design](../../docs/reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md)
and [devflow-qa](../../.agents/skills/devflow-qa/SKILL.md). Use only the READY address.

## Legacy T-085 replay and lab fixtures only

Everything below is historical. Do not use the lab, live.py or run-all.sh for E2E.
Outbound messages require explicit permission.

Use [devflow-qa](../../.agents/skills/devflow-qa/SKILL.md) with the
[original report and patches](../../docs/reviews/2026-12-28-t085/README.md).
Run from the root of the checkout being tested. QA can live in another worktree.
Only test trusted commits. Git archive isolates edits, but build scripts still have host access.

```bash
QA="$(git rev-parse --show-toplevel)/scripts/qa"  # set in the QA checkout before changing directory
# cd to the target DevFlow checkout
git status --short
fix=$(git rev-parse HEAD)
python3 "$QA/preflight.py" backend
"$QA/run-all.sh" p1 --ref baseline
# Expect exit 1 on this baseline. Run the fixed revision separately.
"$QA/run-all.sh" p1 --ref "$fix"
```

Default target is committed HEAD of the current directory. Use `--repo /path/to/checkout`
to override it. Uncommitted files, local dotenv files and node_modules are excluded.
Use a full clone with the relevant commits, JDK 21 (set JAVA_HOME), Docker with
Compose, Python 3.10+, Bash, Node/npm and OpenSpec CLI as applicable.
Preflight profiles are quick, backend, web, gate, mobile and device. It only checks
prerequisites. Dependency downloads can still fail.

## Choose a mode

| Mode | Scope | Historical comparison |
|---|---|---|
| quick (default) | CI and split Python unit tests, strict OpenSpec validation | Check counts in logs |
| web | npm ci, lint, Vitest, split build | Default UI tests |
| split-ui | Same with split flag enabled for Vitest too | Compare failures separately from web |
| backend | Gradle check and module boundaries | Inspect JUnit skips |
| all | quick + web + backend | Excludes the remaining modes and all live integrations |
| p0 | Attachments, STOMP relay, chat delivery | f3c4b1d7, 6 failures in 6 |
| bulk | Largest board bulk edit with rules | f3c4b1d7, 1 pass |
| p1 | Recurring tasks, GitHub throttle, chat replacement | 454dac80, 3 failures in 6 |
| followup | Git hints, deadline scans, CI metrics | f5c2b5b5, 1 failure in 11 |
| mobile | B-03, inbox 404 in lvXuankg/DevFlow-mobile | a73cba4, 1 failure, 13 filtered |
| gate | Build splitBootJars and run Gate A smoke | Requires exclusive local stack slot |
| load | T-025 ten-minute CI failure test with slow GitHub fixture | Run separately on an idle host |

```bash
"$QA/run-all.sh" mobile --repo /path/to/DevFlow-mobile --ref baseline
"$QA/run-all.sh" mobile --repo /path/to/DevFlow-mobile --ref HEAD
"$QA/run-all.sh" followup --prepare --keep
```

Only the five rows with SHAs accept `--ref baseline`. For those modes the runner
applies a test patch to the extracted tree. Results are private under
`~/.local/state/devflow-qa/runs/<mode>-*/`. Read summary.json, step logs and
junit.csv for Gradle tests. Exit 0 can mean PREPARED (no tests) or PASS.
Exit 1 requires inspecting the failed step and assertion. Exit 2 can indicate
PATCH_CONFLICT, invalid arguments or blocked preflight. A missing summary or ERROR
requires investigation. Keep logs local, especially for authenticated flows.

On conflict, use `--keep` and compare the failing hunk with the source under
`source/`. Check whether the regression test already exists. Run equivalent
Gradle filters from qa.py in the copy if so. Otherwise port the patch there,
record the adaptation and compare the same assertions on both commits.
Remove retained copies after diagnosis. Never apply historical patches to Claude's working tree.

## Disposable P1 lab

Only one stack at a time. Leave existing stacks running and defer this section
if occupied. Check ports 28443, 28026, 29000 and Docker networks 10.213.88.0/24
and 10.213.120.0/24 through 10.213.126.0/24. Requires Python requests.
The lab uses test fixtures, Mailpit and local TLS with Turnstile disabled.
Keep it local. It cannot verify real OAuth, email delivery or Turnstile.

```bash
"$QA/setup-lab.sh" HEAD             # preparation only, prints Lab path
read -r -p "Paste the printed Lab path: " lab
"$QA/cleanup.sh" "$lab"             # set lab to the exact printed directory first
"$QA/setup-lab.sh" HEAD --up        # creates a NEW directory, builds, starts and seeds
read -r -p "Paste the new Lab path: " lab  # skip the probe if startup failed
(cd "$lab/src" && python3 suite.py)
"$QA/cleanup.sh" "$lab"
```

For each independent probe start with a fresh seed. Substitute bulk.py for
batch limits, gitflow.py for signed duplicate deliveries, mailtest.py for
notification email or probe.py for realtime chat. These helpers mutate fixtures
and some only print observations. Compare HTTP codes, database effects, event
counts and recipients to the report and http.csv. Inspect build.log, up.log
and seed.log on startup failures. Cleanup removes this lab's Compose volumes
and directory. Save sanitized evidence first. Verify the named project is gone.

## Historical sources and live Group B

The 64 files in history are sanitized snapshots for reference. Only the selected
P1 templates are materialized by setup-lab.sh. Other files may depend on old
paths, private fixtures, one-off SQL, tool sessions or previous steps.
Do not bulk execute them. Review the source, map placeholders to a disposable
sandbox and use the report for the exact scenario and expected result.

| Directory | Recipes |
|---|---|
| history/a | lab, gate2, parity, reset, file, readcopy, ui for split vs monolith and browser checks |
| history/p1 | Lab helpers above, remaining Gradle checks and JUnit comparison |
| history/review and history/followup | PR list and revision checks, shard probe, monitoring, audit and verify helpers |
| history/b | Provider stack, API probes, sandbox workflow, delivery checks, Android and reconnect diagnostics |

Run `python3 "$QA/preflight.py" mail --env-dir "$HOME/Projects/DevFlow"`
with each relevant profile (oauth, github, ai, discord, mail, turnstile).
This reads key presence in the environment, .env and .env.testing.
It never verifies credentials or grants permission. Keep secrets out of shell
history, browser traces, shared logs, screenshots, patches and reports.
Use dedicated test accounts and authorized destinations only.

* B-01 and B-08. Check OAuth callback URL and Turnstile hostname on the actual
  test origin. Sign in interactively, verify the returned session and check
  revocation independently for two recipients. Record any manual challenge.
* B-02, B-04 and B-05. Start with local gitflow.py. For a live run inspect
  b/stack, qa.yml, proxy3.py, checkci.py, runs.py and disctest.py. Use one
  sandbox repo and one test channel. Expose only the scoped webhook receiver,
  never the API or relay. Correlate a failed workflow with its task, summary,
  Discord message and client notifications. Redelivery must not duplicate them.
* B-03, B-06 and B-09. Run mobile first. For device coverage check adb and
  emulator, select the test device explicitly, inspect screen, inspectmob.py,
  trigger.py and relay.cjs. Compare one CI run across web and Android. Interrupt
  only the test WebSocket, generate a notification, reconnect and check that
  the missing item appears once without manual refresh. Repeat twice.
* B-07. Check Brevo sender and IP access, test mailbox IMAP and app password.
  Inspect mailflow.py, imapqa.py and maillink.cjs. Verify actual receipt and
  link use, then rejection on reuse. SMTP acceptance alone is insufficient.

Close test tunnels, stop relays, undo only the test device's port mappings,
remove temporary hooks and revoke disposable tokens created for this run.
Record any remaining resources. Never delete shared accounts or workspaces.

## Evidence to append

Date, PR and finding ID, baseline SHA, candidate SHA, runner mode and flags,
fixture/provider, expected behavior, observed behavior, executed/failed/skipped,
sanitized evidence, cleanup, verdict and uncovered cases. Keep the original
finding intact. A red baseline is useful only when the intended assertion fails.
