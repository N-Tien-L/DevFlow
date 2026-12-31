---
name: devflow-qa
description: Run Live E2E tests of DevFlow features and PRs using dedicated test accounts, browsers, split stacks, GitHub, Discord, Brevo, Gmail, Turnstile and Android. Use for real-user testing, “test thật”, QA reports, T-085 regression replay and verifying fixes.
---

## Five-service E2E

Start with [e2e_stack.py](../../../scripts/qa/e2e_stack.py), [P0 smoke](../../../docs/e2e/P0_SMOKE_VI.md)
and the [full design](../../../docs/reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md).
Follow the target checkout's AGENTS.md. Work inline unless dispatch is approved.
Use only the dedicated `devflow-e2e` project. Inspect ownership before changing a stack.
Never stop, rebuild, seed or reset another session's stack.

```bash
QA="$(git rev-parse --show-toplevel)/scripts/qa"
python3 "$QA/e2e_stack.py" status
python3 "$QA/e2e_stack.py" check
```

1. Run from the trusted checkout under test. The build includes tracked edits and untracked build inputs.
   For a fresh, authorized setup use `python3 "$QA/e2e_stack.py" up --mail local`.
   This can recreate containers. Use `stop` only on your own stack with permission. It keeps data.
   An old build without a fingerprint requires a full authorized build. Never edit the record to bypass it.
2. For an alternate layout set **all four** variables for `up`. Defaults are `DEVFLOW_EDGE_PORT=8443`,
   `DEVFLOW_STORAGE_PORT=9000`, `DEVFLOW_INBOX_PORT=8026` and `DEVFLOW_APPS_PREFIX=10.213.85` (/24).
   Reserve the Mailpit port even with real SMTP. Both `check` and `e2e_account.py` discover the actual
   layout. Any overrides, including `DEVFLOW_EDGE_PORT=8444`, must match. Only use the URL from `READY`.
3. Stop on `BLOCKED` or `FAILED`. Readiness covers build, config, health, SMTP mode and the host AI
   model list. Verify container egress, inference, mail delivery, OAuth and webhooks in separate cases.
   Use `python3 "$QA/preflight.py" ai --testing-only --env-dir "$HOME/Projects/DevFlow"` for key presence.
   QA reads the main checkout's `.env.testing` directly. Never source or print credentials.
4. Run `python3 "$QA/e2e_account.py" owner` and repeat with `member`. Use the same label after interruption.
   Credentials stay in `~/.local/state/devflow-e2e/accounts/`. Registration allows 3 per IP in 10 minutes.
   Local mode seeds three fixtures and uses Mailpit. Only `--check-ai` makes a draft and may create a workspace.
   Ask before sending real mail or Discord messages. Real mode needs `--mail real` at creation and on
   account registration. Never change modes on existing data. SMTP has no recipient filter. Use only
   plus-addresses of TEST_EMAIL_ADDRESS for every user and invitation, including UI actions.
5. Trust the stack certificate `~/.local/state/devflow-e2e/secrets/tls_fullchain` only for this target.
   Have the user accept the self-signed certificate in the dedicated test browser if needed. Keep TLS checks on.
   The QA Playwright profile is `~/.local/state/devflow-lan-smoke/playwright`. Reuse signed-in test sessions.
   Ask the user for sign-in or MFA. Never type third-party passwords. The test GitHub OAuth app covers 8443/8444.
   Turnstile uses test keys. GitHub cannot deliver to loopback. For sandbox `TN-Lam/devflow-t085-sandbox`,
   configure repository bindings per [split README](../../../scripts/split/README.md) before opting in to
   `DEVFLOW_GITHUB_LOGS` or `DEVFLOW_GITHUB_APP` in test settings.
6. Drive the UI, check persistence, denial, recovery and a second client for realtime. Keep sanitized
   evidence in the private run directory. Record skips and clean up only data created by this run.

## Legacy T-085 replay and isolated integration fixtures only

`live.py`, [LIVE.md](../../../scripts/qa/LIVE.md), `setup-lab.sh` and `run-all.sh` are historical tools.
They do not establish E2E readiness or coverage. The browser fixture can target a fixed port.

Read `scripts/qa/README.md` and the matching section of
`docs/reviews/2026-12-28-t085/README.md` from the QA checkout. Follow the target repo's AGENTS.md. Work inline unless dispatch is approved.

1. Identify the finding, the intended invariant and the target commit. Run `git status --short` and `git rev-parse HEAD` in the target. Explain that uncommitted changes are excluded. Never stash, switch or clean another agent's checkout. Use the absolute path to the QA runner from the target directory.
2. Check prerequisites with `python3 "$QA/preflight.py" PROFILE`. Select the smallest relevant mode. For patched tests run `"$QA/run-all.sh" MODE --ref baseline` first, then repeat with the fix SHA. Check the actual assertions, executed counts and skips against the historical evidence. Infrastructure errors do not reproduce a finding.
3. For conflicts, inspect the patch and the new tests. If already integrated, run the equivalent named tests in a private source copy. Otherwise adapt only the fixture in that copy and record the change. Preserve the assertion and recheck both revisions. Never weaken a test to turn it green.
4. For lab or live coverage follow the runbook. Check the stack slot, isolation and authorized sandbox scope. Use only test credentials. Record skipped integrations individually. Clean up only resources created by this run.
5. Append dated evidence when requested. Preserve historical findings. Include PR/finding, both SHAs, command, expected vs observed, counts, sanitized evidence, blockers, cleanup and next action. Distinguish FIX VERIFIED, STILL FAILING, BLOCKED and NOT RUN. Never claim complete coverage from a subset, setup, key presence or a patch applying.
