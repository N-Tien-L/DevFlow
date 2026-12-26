# D3 local acceptance record, 26 December 2026

Verified at commit `c207822b` (`feature/T-085-five-service-implementation`, 9 commits ahead of `origin/develop` `f8c7b41c`),
PostgreSQL 17, Temurin 21 (`docker-compose.test.yml` `backend-check`) and Docker Compose.
These observations cover local unit, H2/Testcontainers integration, boundary, and local multi-process rehearsal checks.
They do **not** satisfy Gate A temporary-edge TLS/device requirements or hosted release readiness.

## Verification commands and observed results

| Check | Command | Observed result |
|---|---|---|
| Full JDK 21 backend check + boundaries | `docker compose -f docker-compose.test.yml run -T --rm backend-check bash -ec './gradlew check :verifyModuleBoundaries --console=plain'` | Exit 0 (`BUILD SUCCESSFUL in 10m 11s`, 64 actionable tasks: 35 executed, 18 from cache, 11 up-to-date). XML totals: **393 suites, 3,728 tests, 3,727 passed, 1 skipped, 0 failed, 0 errors** (single skip: `CiWorkflowWebhookHttpIntegrationTest` load test). Split modules (`gateway` + `service-*`): **18 suites, 569 tests, 569 passed, 0 failed**. |
| Local split rehearsal (plain + pgvector) | `scripts/split/check.sh </dev/null` | Exit 0 (`4m 06s`). Python unit tests (`scripts/split/test_*.py`): **10/10 OK** (`0.389s`). `:splitBootJars`, `:service-auth:test`, `scripts/split/boundaries.sh`, `scripts/split/artifacts.py`: PASS. Plain PG17 rehearsal: cold start **35s**, negative readiness/checksum checks passed. `pgvector/pgvector:pg17` rehearsal: cold start **39s**, negative readiness/checksum checks passed. |
| OpenSpec strict validation | `openspec validate --all --strict` | Exit 0 (**45 passed, 0 failed**). |
| Frontend diff check | `git diff --stat origin/develop..HEAD -- frontend/` | Empty (no frontend changes in T-085 D2–D3 commits). |

## Per-task evidence (tasks.md 4.1–4.3 and 5.1–5.5)

| Task | Status | Verified local evidence (at `c207822b`) | Open gaps / blockers |
|---|---|---|---|
| 4.1 | `[x]` | `AppendixDMatrixCoverageTest` (452 passed), `FixtureGuardMatrixTest` (20 passed), `FrozenRoutePolicyAcceptanceTest` (7 passed), `FrozenFixtureBootstrapAcceptanceTest` (4 passed). | None. |
| 4.2 | `[x]` | `DefaultRestrictedRoutePolicy`, `RestrictedRouteEnforcementFilter`, `RestrictedRouteEnforcementFilterTest` (12 passed), `FrozenRoutePolicyAcceptanceTest` (7 passed), wired across gateway and all 5 services. | None. |
| 4.3 | `[x]` | `AuthBootstrapCli`, `AuthBootstrapJdbcExecutor`, `DefaultProtectedFixtureRunner`, `AuthBootstrapUnitTest` (4 passed), `AuthBootstrapJdbcPersistenceTest` (4 passed, PG17 Testcontainers), `FixtureGuardMatrixTest` (20 passed). | None. |
| 5.1 | `[ ]` | Split contract/JWT/decision/OAuth/WSS tests pass (`FrozenAuthDecisionAndJwtAcceptanceTest` 6, `AsymmetricSplitJwtVerifierTest` 14, `LiveInternalAuthDecisionServiceTest` 9, `SplitAuthJdbcSessionVerifierTest` 9, `RestrictedGitHubSignInTest` 11, `GatewayStompHandshakePolicyTest` 4). | `MobileOAuthPkceApiIntegrationTest` and `ProfileSessionsAndInvitePreviewApiIntegrationTest` are not yet ported with restricted preview denial; no Vitest tests added for 5.1. |
| 5.2 | `[x]` | `AsymmetricSplitJwtVerifierTest` (14 passed), `LiveInternalAuthDecisionServiceTest` (9 passed), `SplitAuthJdbcSessionVerifierTest` (9 passed), `InternalAuthDecisionControllerTest` (4 passed), `RestrictedGitHubSignInTest` (11 passed), `FrozenAuthDecisionAndJwtAcceptanceTest` (6 passed). | None. |
| 5.3 | `[x]` | `BoardSplitJdbcStoreTest` (4 passed), `ScopedAuthHttpAdapterTest` (5 passed), `SplitBoardOperationServiceTest` (5 passed), `FrozenBoardAdapterAcceptanceTest` (4 passed). | None. |
| 5.4 | `[ ]` | `deploy/split/nginx-tls.conf`, `GatewayStompHandshakePolicyTest` (4 passed), `scripts/split/test_edge_config.py` (in `check.sh` 10/10), `scripts/split/gate_a_smoke.sh` implemented and hardened at `c207822b`. | Live execution of `scripts/split/gate_a_smoke.sh` against a TLS gateway URL and process CI integration remain pending a real TLS edge / staging target. |
| 5.5 | `[ ]` | Local 6-service rehearsal (`scripts/split/check.sh`) passed plain & pgvector. | **Blocked on external Gate A temporary edge**: no temporary hostname, private DNS, publicly trusted DNS-validated TLS certificate, registered GitHub OAuth callback, or physical device HTTPS/WSS/STOMP CONNECT verification. |

## Local rehearsal vs. unattained Gate A criteria

- **Local rehearsal passed:** Default-deny Appendix D 194-row route enforcement, offline fixture runner + Auth bootstrap on PostgreSQL 17, Ed25519 JWT rotation + live Auth decisions + prebound OAuth guard, Board scoped Auth adapter + V51 write-transaction network guard, Nginx TLS config + WSS handshake policy unit tests, and 6-service Docker Compose rehearsal (plain + pgvector).
- **Not yet attained (NO-GO for exposure):** Temporary edge hostname + private DNS + publicly trusted cert, registered GitHub callback, physical device HTTPS/WSS/STOMP CONNECT, live `gate_a_smoke.sh` run through TLS gateway, ported restricted-preview integration tests + Vitest tests in 5.1, Expo revision, VPS, staging DNS, and vault.
