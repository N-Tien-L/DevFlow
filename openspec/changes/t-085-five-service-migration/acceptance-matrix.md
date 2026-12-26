# T-085 acceptance matrix and T-045 trace log

Started 25 December 2026 for the five-service migration change. This file records
the required checks and the evidence actually observed; it is not a release
claim. Candidate-level open/closed route evidence is signed in task 11.2. See
[design](design.md) §8 and [tasks](tasks.md).

## Acceptance matrix

| ID | Required outcome | Named checks (owner / command) | Status |
|---|---|---|---|
| P0-4 | Auth boundary: every service denies closed operations for outsiders, forged or revoked identity without writes or delivery; gateway is not the only authorization point. | `scripts/split/boundaries.sh`; `:verifyModuleBoundaries`; `ModuleBoundaryArchitectureTest` (boundary baseline). Split enforcement: gateway deny tests 4.2, internal caller verification 5.2, outsider/revoked/forged HTTP and socket denial 5.1/5.5, PAT vs JWT route matrix 5.4. | Partial pass locally at `c207822b` ([d3-local.md](d3-local.md)): 4.2, 5.2, 5.3 and split JWT/decision/WSS unit & PG17 tests pass (569 split tests). Pending: 5.1 restricted-preview integration/Vitest ports, 5.4 live TLS smoke, 5.5 temporary edge device/TLS checks. |
| P1-1 | Gateway smoke and process tests: six probes, HTTPS Auth/Board round trip, Board restart leaving the other five PIDs, Expo summary/inbox at Gate B. | Local rehearsal `scripts/split/check.sh` / `rehearse.sh` (six archives, probes, pools 4/6/4/3/3, Board restart, restart of all six). Gate A 5.4/5.5 process CI and staging smoke through the gateway URL with TLS and device checks. Gate B 8.1/8.4 Expo build, login, inbox and matching sanitized AI summary; `scripts/split/tls-preflight.sh` for the temporary host. | Local 6-service rehearsal re-verified at `c207822b` (plain 35s, pgvector 39s) in [d3-local.md](d3-local.md); Gate A 5.5 blocked on temporary edge (hostname, private DNS, publicly trusted cert, GitHub callback, physical device HTTPS/WSS/STOMP CONNECT); staging and Expo checks pending. |
| P1-2 | Restricted release profile reviewed, signed route scope and denial evidence for closed paths. | Appendix D inventory: 194 rows = 68 Required, 12 Optional, 114 Closed (scanned 193 annotations; the filter-presets `@GetMapping` declares two paths). Seed/bootstrap denial and closed-route tests 4.1–4.3; signed matrix and known-defects freeze 11.2; GET-only probes 11.1. | Local 4.1–4.3 automated enforcement and bootstrap checks pass at `c207822b` (`AppendixDMatrixCoverageTest` 452, `RestrictedRouteEnforcementFilterTest` 12, `FixtureGuardMatrixTest` 20, `AuthBootstrapJdbcPersistenceTest` 4, [d3-local.md](d3-local.md)); 11.1 GET-only probes and 11.2 signed freeze pending. |
| P0-1 / P0-2 / P0-3 / P0-5 | Workspace erasure, lifecycle fencing, account deletion reconciliation, cross-store audit snapshot/export. | Deferred to separate OpenSpec changes per design §3/§6. Erasure entry points stay closed; acceptance report records the deferral. | Deferred; closed on demo, not implemented. |

## Mandatory inputs — current decision

**NO-GO for hosted exposure.** No split traffic, registration, ingress or hosted demo
may open while any mandatory input or gate is missing. The following are still
unverified: temporary hostname/private DNS control and DNS-validated certificate,
test network, registered GitHub callback, physical device trust, Expo revision
before D6, VPS access, staging DNS and vault. See [design](design.md) Release
dependencies and [d2-local.md](d2-local.md) Release dependencies.

## T-045 daily trace log

| Date | Ticket | Command / evidence | Result | Remaining |
|---|---|---|---|---|
| 2026-12-25 | T-085 D1 | `git ls-tree` baseline at `f8c7b41c`; `git merge-base --is-ancestor` for T-070 and coordinator branches; PG17 V1–V49 catalog rehearsal; route annotation scan against Appendix D | 49 migrations; 77 tables / 79 local FKs / 282 indexes with vector (281 without) / 4 user triggers; 194 routes; 357 backend test files (141 under `app`); T-070 and coordinator not merged. | Design drift reconciled in proposal, design and multi-database spec. |
| 2026-12-25 | T-085 D1 | JDK 21 compose `check :verifyModuleBoundaries` at `f8c7b41c` | Exit 0, 10m27s, 46 tasks executed; 373 XML suites, 3145 cases, 3144 passed, 1 skipped, 0 failed/errors (skip: `CiWorkflowWebhookHttpIntegrationTest` load test). | Comparison baseline captured. |
| 2026-12-25 | T-085 D2 | Local split rehearsal recorded in [d2-local.md](d2-local.md) | Six archives/images, isolated roles (20/20 runtime and 20/20 migration foreign denials), catalog and trigger checks, cold start 19 s, Board restart kept five PIDs. | GitHub execution and external inputs pending. |
| 2026-12-25 | T-085 D2 review fixes | `scripts/split/check.sh`, JDK 21 module checks and targeted tests, [evidence](d2-local.md) | Plain/vector cold startup 19/20 s, repeat offline setup, retained-volume restart, 20 runtime, 20 migration, 20 system and five comparison denials. Tested management port separation and extension loss. | Independent review, real DNS and TLS, restricted application routes and mobile trust still outstanding. |
| 2026-12-26 | T-085 D3 verification | `docker compose -f docker-compose.test.yml run -T --rm backend-check bash -ec './gradlew check :verifyModuleBoundaries --console=plain'`; `scripts/split/check.sh </dev/null`; `openspec validate --all --strict` at `c207822b`, [evidence](d3-local.md) | Backend check exit 0 (10m11s, 393 suites, 3,728 tests, 3,727 passed, 1 skipped, 0 failed; split: 18 suites, 569 passed). `check.sh` exit 0 (4m06s; 10/10 Python tests; plain cold start 35s, pgvector 39s). `openspec validate` 45/45 passed. Ticked 4.1–4.3, 5.2–5.3. | 5.1 (restricted-preview integration/Vitest ports), 5.4 (live TLS `gate_a_smoke.sh` + process CI), 5.5/9.2 blocked on temporary edge (hostname, private DNS, publicly trusted cert, GitHub callback, physical device), Expo revision, VPS, vault; D4 (6.1–6.4) next. |
| 2026-12-26 | T-085 D4 (6.1–6.4) | `docker compose -f docker-compose.test.yml run -T --rm backend-check bash -ec './gradlew :service-board:test :service-gitci:test :service-notification:test :service-auth:test :gateway:test :verifyModuleBoundaries --console=plain'`; `scripts/split/check.sh </dev/null`; `python3 scripts/split/history.py` | Split tests exit 0 (44s; **25 suites, 582 tests, 582 passed, 0 failed**; V55–V58 local transport tables verified separately from Appendix B in `probes.py`). `check.sh` exit 0 (4m14s; 10/10 Python tests; plain cold start 34s, pgvector 37s). Ticked 6.1–6.4. | D5 (7.1–7.3 signed GitCI flow) next locally; external blockers unchanged (temporary edge, Expo revision, VPS, staging DNS, vault). |
