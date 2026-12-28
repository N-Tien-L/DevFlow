---
name: devflow-qa
description: Replay DevFlow T-085 PR review findings and verify fixes, including P0, P1, follow-up PRs, bulk, split Gate A and live Group B (GitHub, Discord, Brevo, Turnstile, Android). Use for regression testing, retesting Claude fixes or appending QA evidence.
---

Read `scripts/qa/README.md` and the matching section of
`docs/reviews/2026-12-28-t085/README.md` from the QA checkout. Follow the target repo's AGENTS.md. Work inline unless dispatch is approved.

1. Identify the finding, the intended invariant and the target commit. Run `git status --short` and `git rev-parse HEAD` in the target. Explain that uncommitted changes are excluded. Never stash, switch or clean another agent's checkout. Use the absolute path to the QA runner from the target directory.
2. Check prerequisites with `python3 "$QA/preflight.py" PROFILE`. Select the smallest relevant mode. For patched tests run `"$QA/run-all.sh" MODE --ref baseline` first, then repeat with the fix SHA. Check the actual assertions, executed counts and skips against the historical evidence. Infrastructure errors do not reproduce a finding.
3. For conflicts, inspect the patch and the new tests. If already integrated, run the equivalent named tests in a private source copy. Otherwise adapt only the fixture in that copy and record the change. Preserve the assertion and recheck both revisions. Never weaken a test to turn it green.
4. For lab or live coverage follow the runbook. Check the stack slot, isolation and authorized sandbox scope. Use only test credentials. Record skipped integrations individually. Clean up only resources created by this run.
5. Append dated evidence when requested. Preserve historical findings. Include PR/finding, both SHAs, command, expected vs observed, counts, sanitized evidence, blockers, cleanup and next action. Distinguish FIX VERIFIED, STILL FAILING, BLOCKED and NOT RUN. Never claim complete coverage from a subset, setup, key presence or a patch applying.
