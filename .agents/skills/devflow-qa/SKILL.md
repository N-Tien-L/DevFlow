---
name: devflow-qa
description: Run Live E2E tests of DevFlow features and PRs using dedicated test accounts, browsers, split stacks, GitHub, Discord, Brevo, Gmail, Turnstile and Android. Use for real-user testing, “test thật”, QA reports, T-085 regression replay and verifying fixes.
---

Read `scripts/qa/README.md` and the matching section of
`docs/reviews/2026-12-28-t085/README.md` from the QA checkout. Follow the target repo's AGENTS.md. Work inline unless dispatch is approved.

1. Identify the finding, the intended invariant and the target commit. Run `git status --short` and `git rev-parse HEAD` in the target. Explain that uncommitted changes are excluded. Never stash, switch or clean another agent's checkout. Use the absolute path to the QA runner from the target directory.
2. Check prerequisites with `python3 "$QA/preflight.py" PROFILE`. Select the smallest relevant mode. For patched tests run `"$QA/run-all.sh" MODE --ref baseline` first, then repeat with the fix SHA. Check the actual assertions, executed counts and skips against the historical evidence. Infrastructure errors do not reproduce a finding.
3. For conflicts, inspect the patch and the new tests. If already integrated, run the equivalent named tests in a private source copy. Otherwise adapt only the fixture in that copy and record the change. Preserve the assertion and recheck both revisions. Never weaken a test to turn it green.
4. For lab or live coverage follow the runbook. Check the stack slot, isolation and authorized sandbox scope. Use only test credentials. Record skipped integrations individually. Clean up only resources created by this run.
5. Append dated evidence when requested. Preserve historical findings. Include PR/finding, both SHAs, command, expected vs observed, counts, sanitized evidence, blockers, cleanup and next action. Distinguish FIX VERIFIED, STILL FAILING, BLOCKED and NOT RUN. Never claim complete coverage from a subset, setup, key presence or a patch applying.

## Live E2E

When asked to test a feature as a real user, **execute** the relevant steps below.
Use the [live runbook](../../../scripts/qa/LIVE.md). Do not stop at preflight or replay.
For new features derive expected outcomes from the PR and acceptance criteria.
The T-085 report is optional for unrelated features.

1. Identify actor, trigger, visible outcome, forbidden outcome and recovery.
   Record the deployed build separately from the checkout. Inspect running
   Compose projects before starting anything. Never stop someone else's stack.
2. Discover the ignored test settings in the main checkout. Reuse the authorized
   test identity and dedicated browser profile. Never use a developer login as a
   fallback. Resolve ordinary prerequisites yourself. Continue independent cases
   while waiting on MFA, a challenge, missing access or another concrete blocker.
3. Use live.py for the relevant checks. Start a seeded lab if the slot is free.
   Use a persistent disposable lab for multi-step scenarios. For a running
   deployment, verify its origin and revision before authenticated mutations.
4. Drive the actual UI on the intended build. Run a happy path, denied/invalid
   case and retry or reconnect. Check persistence after reload, the relevant
   database row and service logs, and a second client for realtime changes.
   For live integrations follow the matching Group B cases through delivery.
   Never infer end-to-end success from provider access or a foreground app.
5. Clean up in reverse order even after failure. Write sanitized findings and
   execution evidence under the private run directory. Append to the requested
   report only after checking for secrets. Identify each untested step explicitly.

For real authentication run `python3 "$QA/live.py" oauth turnstile` against
the committed checkout. The default uses the private test browser profile,
real providers and a temporary Auth/Gateway integration fixture. A running LAN
deployment is optional. Respect manual provider challenges.

For authorized outbound tests use `notifications --send-test --sandbox OWNER/REPO --run-id ID`
with the live runner and add --mobile-dir and --expo-apk for Android. If the
Compose slot is busy, exercise the real Discord and email workers separately
with `notifications --receivers-only --send-test`. Report the reduced scope.
Distinguish a locally signed replay from a GitHub redelivery and a Discord
SENT row from human-visible content. See LIVE.md for credentials and assertions.
