# Tasks

Land T-072 first. Rebase before 1.1–1.3 and freeze schema, API, events and errors. Pair 2.1–2.4 with 5.1–5.2 for onboarding. Complete 3.1–3.3 before 4.1–4.4 and 5.3–5.4 for preview and publish. Finish with 6.1–6.3.

## 1. Migration and lifecycle foundation

- [x] 1.1 Add PostgreSQL Testcontainers coverage for fresh install and populated migration from the refresh-token baseline through T-072 then T-070. Seed property-backed, pending, and verified manual repositories and assert preserved data, receipts, and valid sessions. Cover duplicate App claims, source-mode constraints, token/preview expiry, and workspace, task and user cleanup.
  - Test persistence of rollback status and the scoped installation identity after restart.
- [x] 1.2 After T-072 lands, verify the refreshed `origin/develop` migration and session baseline, claim the next free Flyway number, and add only Git & CI schema and cleanup changes from the design. Verify the seeded upgrades and the existing session integration suite. Record the deployed order in the rollout runbook.
  - Include removal tracking in the repository schema.
- [x] 1.3 Add T-070 tables and cleanup to existing workspace erasure/write fencing, task-reference removal and user-account erasure. Verify erasure rollback on a failed participant and confirm that new mutations after erasure cannot recreate scoped rows.

## 2. GitHub App installation and repository settings APIs

- [x] 2.1 Add H2 API and stub GitHub tests for valid setup/OAuth and existing installation selection, setup hint spoofing, missing/replayed state, different browser or user, revoked session/role, denied or pending installation, pagination limits, wrong board, repository administration permission, and safe callback/provider/429 failures. Use PostgreSQL tests for concurrent state consumption, active binding conflicts and atomic manual-to-App cutover.
  - Prove that only verified manual delivery resumes while removal is pending, including after restart.
  - Test rollback during outage, shared installations, token eviction and verified removal.
- [x] 2.2 Implement exact setup and authorization routes, bounded App user OAuth transport and expiring browser-bound grants. Verify startup fail-closed behavior for missing HTTPS, App or encryption settings and that no credentials, state, codes or installation details leak in redirects, errors or logs.
- [x] 2.3 Implement live installation/repository selection, explicit upgrade, recovery to manual mode, and a secret-free health model that distinguishes modes and access states. Verify rechecks at save, idempotent repeats, authorization scope and unchanged repository links.
  - Fence App access immediately and track residual GitHub access until verified removal.
- [x] 2.4 Document registration, per-environment secrets, permissions, callback URLs, organization approval, health and safe manual transition. Verify the instructions against the provider stub and Compose configuration.
  - Document repository deselection, dedicated uninstall and residual token lifetime.

## 3. App event ingestion and GitHub reads

- [x] 3.1 Add HTTP and PostgreSQL tests for valid raw bytes/signature, cross-route secret isolation, oversized and malformed requests, unknown or disabled bindings, transactional receipt concurrency, duplicate delivery or payload, cutover redelivery, verified health, suspension/removal races and stale lifecycle recovery. Test dynamic App PR and Actions reads plus manual credential regressions, including scoped tokens and safe archive redirects.
  - Capture access and application logs for accepted and rejected deliveries and assert absence of signatures, credentials and raw bodies.
- [x] 3.2 Implement dedicated App ingress with the exact route exemptions, reuse Git/CI plans, receipts and shared outbox, add lifecycle invalidation and verified reactivation, and meter outcomes. Verify normal push/PR/workflow results and that unauthorized deliveries do not modify health or emit business events.
- [x] 3.3 Resolve App-backed PR and CI reads from the current scoped binding, narrow token permissions and revoke cache entries on invalidation. Verify App outages and disabled bindings cannot fall back to manual credentials. Document and verify the HTTPS/reverse-proxy route, trust boundary and health metrics for staging.

## 4. AI Draft PR preview and publishing

- [x] 4.1 Add H2, unit and provider-stub tests proving default-off behavior, settings authorization, task/attempt/repository/GitHub grant scoping, zero generation on denied requests, missing/oversized/unsafe diffs, exact-base application, digest mismatch, expiry, revoked access, changed opt-in generation, quotas and zero GitHub writes on preview or dismissal. Add PostgreSQL tests for concurrent confirmation, erasure and lease handoff.
  - Test 10 versus 11 files and 100,000 versus 100,001 UTF-8 bytes including multibyte input. Use a controlled clock for earlier grant expiry, the 15-minute cutoff and both 30-day purge paths.
  - Race cancel against admission in both orders on PostgreSQL. Assert exact conflicts, operation counts and provider calls. Check no-store headers and captured logs across preview and confirmation success and failure, including provider errors, OAuth state, credentials, code and diffs.
- [x] 4.2 Reuse `AiServiceApi.suggestedFix` after admission and implement scoped draft settings and immutable previews with strict text patch validation and encrypted short-lived storage. Verify existing suggested-fix/checklist and CI linking contracts plus canonical diff and result bytes against a known base.
  - Enforce 10 files and 100 KB without truncation. Delete patch content at the effective preview deadline and purge outcome metadata after 30 days.
  - Make preview and status responses non-cacheable.
- [x] 4.3 Add provider fault tests for ruleset rejection, base/head drift, timeout or lost response after commit/ref/PR creation, crash before stage update, conflicting external ref, throttling and resume with changed permission. Assert the exact tree and parent, one draft PR, one unique head, zero force pushes and zero writes during status reconciliation.
  - Verify fixed title/body and task-free branch and commit metadata through webhook replay with no task transitions.
- [x] 4.4 Implement explicit confirmation, fenced durable operation state, scoped GitHub mutations, status and safe resume. Verify deterministic recovery and the authenticated happy path from real diff to a verified draft URL using provider stubs. Add code-free audit and metrics checks and document partial-failure and retention behavior.
  - Serialize cancellation and admission, return stable conflicts and enforce safe metadata templates.

## 5. Workspace and task UI

- [x] 5.1 Add Vitest coverage for install start/return, denied/cancelled/pending/stale or expired callback, unauthorized workspace switch, repository/board selection and upgrade, HTTPS configuration unavailable, health states, and manual secret rotation regression.
  - Test persistent residual-access warnings and verified clearance.
- [x] 5.2 Implement repository settings App onboarding, recovery, mode-specific health and default-off Draft PR controls. Verify that old manual connections keep their existing workflow and only current managers can initiate or save changes.
  - Show GitHub removal steps separately from manual delivery status.
- [x] 5.3 Add Vitest cases for repository opt-in state, permission denied, GitHub authorization return, no patch, literal rendering of HTML-like diff, target and expiry, explicit confirm/cancel, double submission prevention, stale preview, status polling, recoverable failure and the safe draft link. Assert no create request on render, preview, or dismissal.
  - Cover cancellation loss, logout, expiry, late responses and storage exclusion.
- [x] 5.4 Integrate preview and confirmation into the task AI fix section with accessible controls, loading/errors, and refresh of scoped state on actor/task changes. Verify route recovery, existing suggestion/checklist behavior and the reviewed diff and CI-trigger message before confirmation.
  - Handle admission conflicts and clear memory on scope changes. Enforce framing protection on served HTML and reject cross-site browser mutations.

## 6. Verification and release preparation

- [x] 6.1 Run `./gradlew :verifyModuleBoundaries` and `./gradlew check` from `backend/`, `npm run lint`, `npm test`, and `npm run build` from `frontend/`, and `openspec validate t-070-github-app-and-ai-draft-pr --strict` from the worktree root. Record outcomes and any skipped Testcontainers tests as pending evidence.
  - 2026-12-21 local verification passed. Backend boundaries and check passed with 3,347 tests passing. The optional ten-minute GitCI slow-provider load test remains pending. Frontend lint, 928 tests, build and strict OpenSpec validation passed. Chromium checks used stubbed providers.
- [ ] 6.2 Perform the DevFlow security diff review on OAuth, webhooks, consent, idempotency, authorization, sensitive data and migration order. In a disposable staging repository, verify actual HTTPS setup and callbacks for a valid installation, redelivery and lifecycle, manual compatibility, both opt-in gates, exact preview/commit match and draft status. Record operator rollback steps and evidence without secrets. Smoke-test external iframe blocking on deep links, cross-site rejection and private response cache behavior.
- [ ] 6.3 In the authorized release phase, open a PR against `develop` using the repository template and verify its base, CI Gate and required review status.
