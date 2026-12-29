# DevFlow — Pre-Deploy Smoke Test Plan

> **Version:** 1.0 — 2026-12-10
> **Owner:** the person deploying (owner of the environment)
> **Audience:** deployer, reviewer, on-call
> **Status:** executed end to end on the Docker Compose stack with a fresh database —
> **124 PASS / 0 FAIL / 1 SKIP in 19 seconds** (evidence in §11).

---

## 1. Purpose

This plan answers one question: **after deployment, can the system actually serve the main
business flows?** It does not replace:

- CI unit/integration tests (`./gradlew check`, `npm test`) — that is gate G0.
- Load testing (k6, `loadtest/`) — run separately before opening heavy traffic.
- Security audit / pentest — see `docs/ARCHITECTURE.md` §9 and the security plugins.

Coverage maps to **every Done ticket** on the Trello board (T-000 → T-052): auth, workspace,
board/task, STOMP realtime, Git/CI webhooks, AI, notifications, PAT/MCP, observability and basic
security/abuse checks. The ticket → gate matrix is in §10.

---

## 2. Layers and timing

| Layer | Where | Tool | Time | Required |
|---|---|---|---|---|
| **L0 — Build & CI gates** | GitHub Actions / build machine | Gradle, npm, OpenSpec | ~10–15 min | Yes |
| **L1 — Automated smoke** | Staging or local Compose | `scripts/smoke/smoke-test.sh` | ~20 s | Yes |
| **L2 — Manual UI** | Staging (real browser) | Checklist §7 | 15–20 min | Yes |
| **L3 — Post-deploy read-only** | Production | `scripts/smoke/postdeploy-check.sh` | ~1 min | Yes |
| **L4 — Post-deploy watch** | Production | Grafana/Prometheus/logs | 30 min | Yes |

**Rule:** L1 writes and deletes real data (2 accounts, 2 workspaces, boards, tasks). **Never run L1
against production.** Production only runs L3 (read-only) with a pre-verified smoke account.

---

## 3. Prerequisites

### 3.1 Environment

**Local setup**

For a new database, generate a dedicated 32-byte key once with `openssl rand -base64 32`.
In the private Compose `.env`, set `DEVFLOW_AUTH_MFA_ACTIVE_KEY=local1` and
`DEVFLOW_AUTH_MFA_KEYS=local1=<generated value>`. For an existing database, load its
original keyring. Keep the keys outside the database and restore them with the backup.


```bash
docker compose up -d --build          # db, mailpit, backend, frontend, prometheus, grafana
docker compose ps                     # every container must be healthy
curl -s localhost:8080/api/v1/auth/health
```

**Staging/production:**

- API and SPA share an origin behind a reverse proxy (nginx/Cloudflare/PaaS); `/api`, `/ws`,
  `/sse`, `/mcp/` are proxied, `/actuator` is blocked.
- Management port `8081` **must not be published** to the internet. L1/L3 read actuator through
  `--management-url` or `docker compose exec backend` (the Compose default).
- SMTP: Mailpit locally (`http://localhost:8025`); a real relay in staging/production.
- If Turnstile is enabled, a real one-time token is required for registration (one per account) and a
  separate one for `forgot-password`.

### 3.2 Mandatory configuration before deploy

The variables below are **fail-closed** or change business behaviour if left at their defaults.
Verify them with `docker compose config` or the PaaS environment page — do not read another
person's `.env`.

| Variable | Production value | If wrong |
|---|---|---|
| `DEVFLOW_AUTH_MFA_ACTIVE_KEY` / `DEVFLOW_AUTH_MFA_KEYS` | Active ID and comma-separated `id=base64` entries from the secret manager on every replica | Missing or malformed keys block Auth readiness. Removing a retained key can lock out existing users. |
| `JWT_SECRET` | Random ≥ 32 bytes (`openssl rand -hex 32`) | Tokens can be forged; the repo default is local-only |
| `TURNSTILE_ENABLED` | `true` + `TURNSTILE_SECRET_KEY` | Enabled without a key → **startup fails** |
| `VITE_TURNSTILE_SITE_KEY` / `VITE_TURNSTILE_REQUIRED` | Frontend build args | No widget; public forms unprotected |
| `GITHUB_OAUTH_ENABLED` | `true` + client id/secret + exact callback | Enabled without keys → **startup fails**; wrong callback → OAuth fails |
| `GITHUB_OAUTH_SECURE_COOKIE` | `true` (HTTPS) | OAuth cookies not protected |
| `AI_PROVIDER` / `AI_REQUIRE_PROVIDER` | `gemini` or `openai` + `true` | `deterministic`/`false` → offline AI, not production behaviour |
| `WEBSOCKET_ALLOWED_ORIGINS` | Exact HTTPS origins | Empty/wildcard → **startup fails**; wrong origin → realtime blocked |
| `FRONTEND_BASE_URL` | `https://app.example.com` | Verify/reset/invite links point to the wrong host |
| `MAIL_HOST/PORT/USER/PASSWORD`, `MAIL_SMTP_AUTH`, `MAIL_STARTTLS` | Real relay | No email; circuit breaker opens |
| `REGISTRATION_MX_CHECK_ENABLED` | `true` | Accepts domains that cannot receive mail |
| `DB_POOL_SIZE` × instances | < PostgreSQL `max_connections` | Connection exhaustion, 503 `DATABASE_BUSY` |
| `SPRING_THREADS_VIRTUAL_ENABLED` | `true` (rollback: `false`) | Fast T-050 rollback switch |
| `SCHEDULING_POOL_SIZE` | `1` | Jobs run concurrently without an audit |
| `BOARD_GIT_AUTO_TRANSITION_ENABLED` | `true` if auto-transition is demoed | `false` → tasks do not move with Git |
| `GIT_OUTBOX_WORKER_ENABLED` | `true` | Webhooks still write the outbox but no events are delivered |
| `CI_LOG_FETCH_ENABLED`, `CI_FAILURE_PUBLISH_ENABLED`, `CI_LOG_RETENTION_ENABLED` | `true` if CI summarization is demoed | No log fetch/summarization |
| `devflow.gitci.github-webhook.enabled` + bindings | `true` + secret/repository matching `repositories` | Webhook returns 503 `WEBHOOK_UNAVAILABLE` |
| `MANAGEMENT_PORT` | `8081`, internal only | Health/metrics exposed publicly |
| `FORWARD_HEADERS_STRATEGY` / `TOMCAT_REMOTE_IP_HEADER` | `native` / `X-Forwarded-For` | Per-IP rate limits break; see the Cloudflare caveat in `.env.example` |

> **Frontend build args:** `docker-compose.yml` does not pass `VITE_TURNSTILE_*` to the frontend
> image. The deployment pipeline must pass them at build time (`docker build --build-arg
> VITE_TURNSTILE_SITE_KEY=... --build-arg VITE_TURNSTILE_REQUIRED=true`), otherwise the widget is
> absent even when the backend enforces Turnstile.

> **Flyway:** migrations run at startup (`ddl-auto=validate`). Back up the database before deploy.
> Migrations are **forward-only** — rolling back code does not roll back the schema; use
> expand/contract for breaking changes.

### 3.3 Test data

- L1 creates two addresses of the form `smoke.a.<timestamp>@<domain>` and `smoke.b...`, using a
  domain with a valid MX record (default `gmail.com`). In Compose all mail lands in Mailpit.
- At the end the script transfers workspace ownership, deletes account A, then account B (which
  cascades workspaces/boards/tasks). Verified: all related tables return to 0.
- Running again within 10 minutes from the same IP exhausts the registration bucket (3 per 10 min).
  Buckets are in memory → `docker compose restart backend` clears them.
- Use a real team test domain on staging; use a fixed smoke account for L3 on production.

### 3.4 Tooling

`curl`, `jq`, `openssl`, `docker compose`; Node.js 22 for the frontend gates and the STOMP/MCP
probes; a browser for L2.

> **Pin the runtimes to match CI:** the backend build needs **JDK 21** (Gradle 8.14 fails on
> JDK 25), and the frontend gates need **Node 22** (Node 26 currently breaks a jsdom test). If your
> workstation differs, run G0 in the CI container from the repository root:
> `docker run --rm --network host -v "$PWD:/workspace" -v /var/run/docker.sock:/var/run/docker.sock -w /workspace/backend eclipse-temurin:21-jdk ./gradlew check :verifyModuleBoundaries`
> (mount the whole repo, not only `backend/`: the observability tests locate `infra/`,
> `frontend/nginx.conf` and `docker-compose.yml` from the repository root).

---

## 4. Execution order and stop criteria

```
G0 build/CI ──► G1 platform ──► G2–G8 business ──► G9–G12 integration/security
                                                   │
                                                   ├─► L1 script (automated)
                                                   └─► L2 UI (manual)
                                                          │
                                                          ▼
                                              L3 post-deploy ──► L4 watch 30'
```

Stop and roll back immediately if:

- Any G1 gate fails (health, DB, edge, Prometheus).
- G2/G4 fails (register, verify, login, reset, session revocation).
- G5/G6 fails (workspace, board, task, authorization).
- An unexplained 5xx, a failed migration, or a response leaking a stack trace.
- G12 fails (IDOR, rate limit, security headers).

If G7–G11 fails, assess impact: the matching feature flag can be turned off (notifications, AI,
webhook, realtime) while the rest deploys, provided the core flows do not depend on it.

---

## 5. Gate details

Each case ID matches the script output exactly.

### G0 — Build and CI gates

```bash
cd backend && ./gradlew check :verifyModuleBoundaries
cd frontend && npm run lint && npm test && npm run build
openspec validate --all --strict
```

Expected: all green; the latest PR CI is green; images build
(`docker compose build backend frontend`). Record the commit SHA and image digests in the report.

### G1 — Platform, health and edge (G1-01 → G1-14)

| Case | Check | Expected |
|---|---|---|
| G1-01 | `/api/v1/auth/health` | 200, `status=UP` |
| G1-02..05 | boards/gitci/ai/notifications health | 200 |
| G1-06..08 | actuator health on the management port | `UP`, `db=UP`, `aiProvider` present |
| G1-09 | `/actuator/health` on the public API | 404 |
| G1-10 | API through the SPA edge | 200 |
| G1-11 | deep link `/login` | 200 + app shell |
| G1-12 | `/actuator` through the edge | 404 |
| G1-13 | `/api/v1/boards` through the edge without a token | 401 |
| G1-14 | Prometheus target `devflow-backend` | `up` (retried 30 s after a restart) |

### G2/G3 — Account lifecycle (G2-01 → G3-04)

Register → verification email → verify → login → `/me` → refresh → wrong password is 401 → garbage
token is 401. Emails come from Mailpit (`/api/v1/messages`); the token is extracted from the
`/verify-email?token=…` link.

Look for: correct 201/200; 401 as `application/problem+json`; **no** stack trace; the verification
token is single-use.

### G4 — Forgot/reset password (G4-01 → G4-07)

`forgot-password` → 202 (no account disclosure) → token in mail → `reset-password` → 200 → **old
access token 401**, **old refresh token 401**, old password 401, new password logs in. This is the
T-008 regression check (global session revocation).

### G5 — Workspace, invitation, roles (G5-01 → G5-12)

Create workspace (OWNER) → list → invite B (MEMBER) → B receives mail → accept → two members → B
(MEMBER) inviting someone gets **403**. The invitation link must point to `/invitations/accept`.

### G6 — Board, column, task (G6-01 → G6-31)

Create board → three columns (`TODO`, `IN_PROGRESS`, `DONE`) → task assigned to B → list → read with
an `ETag` → `PUT` without `If-Match` = **428** → `PUT` with the ETag = 200 → move to In Progress →
comment → progress dashboard → board/task activity → Git/CI summaries/outbox → validation
(`size=1000` = 400, blank title = 400) → member reads the board → **non-member reading another
workspace's board = 404** (existence hidden, IDOR defence).

### G7 — Notifications (G7-01 → G7-06)

A task assigned to B creates a notification for B (never for the actor) → `unread-count ≥ 1` → list
→ mark one read → read-all. Verify `type=task.created`, `title="Task assigned"`.

### G8 — AI (G8-01 → G8-06)

- `POST /api/v1/ai/task-breakdown` → 200, 3–5 subtasks with titles.
- `POST /api/v1/ai/project-query` → 200, non-empty answer, `totalTasks` matches the board.
- Querying a workspace the caller does not belong to → 403.

> L1 runs with `AI_PROVIDER=deterministic` (offline). On staging with a real key, rerun G8 and check
> the answer is grounded, not invented. Set `AI_REQUIRE_PROVIDER=true` so a silent fallback cannot
> happen.

### G9 — Git/CI webhook and outbox (G9-01 → G9-04)

- Webhook disabled: 503 `WEBHOOK_UNAVAILABLE` (local default).
- Webhook enabled: a bad signature → 401 `WEBHOOK_UNAUTHORIZED`; a correctly signed ping → 200
  (requires `SMOKE_GITHUB_REPOSITORY_ID`, `SMOKE_GITHUB_WEBHOOK_SECRET`, `SMOKE_GITHUB_REMOTE_ID`).
- Outbox FAILED: `GET /api/v1/gitci/workspaces/{id}/outbox/failed` → 200 (owner).
- The legacy `/api/v1/gitci/webhooks/git|ci` endpoints return **501** — an intentional stub, not a
  regression; do not use them in a demo.

### G10/G11 — PAT, MCP, realtime (G10-01 → G11-16)

- PAT `dfp_…` is returned once; listing never contains the raw token; a PAT **cannot** call REST
  (`/auth/me` = 401); SSE without a token = 401; revoke = 204 and the revoked token opens no SSE.
- STOMP: two users CONNECT; A subscribes to `/topic/boards/{id}`, B creates a task → A receives
  `CARD_CREATED`.
- B subscribes to `/user/queue/notifications`; A assigns a task to B → B receives `task.created`.
- Chat: A sends `/app/chat`, receives `CHUNK` frames and terminates with `END`.
- MCP: SSE → `initialize` → `tools/list` exposes `getMyTasks`, `lookupCiFailure`, `queryProject` →
  `getMyTasks` answers; `queryProject` on a foreign workspace returns `FORBIDDEN`.

### G12 — Security, rate limiting, account erasure (G12-01 → G12-13)

- 401 is `problem+json`; `X-Content-Type-Options: nosniff` and `X-Frame-Options` are present.
- Repeated bad logins → 429 with `Retry-After` and `code=RATE_LIMIT_EXCEEDED`.
- Deleting an account that still owns a workspace with other members → **409**; transfer ownership
  (`newOwnerId`) → 200 and role ADMIN; delete again → 204 and the old token is 401.
- Deleting account B (sole owner) → 204; its workspace/tasks are erased.

### G13 — Manual UI

See §7. This is the only layer that verifies **rendering, responsiveness and UX**; the script checks
HTTP/WS only.

### G14 — Observability and performance

- Prometheus target `up`; Grafana (`http://host:3001`, admin/admin locally) shows
  `DevFlow — System Overview`, `JVM`, and the virtual-threads dashboard.
- Within 10 minutes of the smoke run: 5xx error rate 0, CRUD P95 < 200 ms
  (`http_server_requests_seconds` histogram), Hikari active < pool size.
- Log lines carry `correlationId`; no tokens, passwords or PII. (The code logs text, not JSON; if
  the platform requires JSON, verify the logging encoder in that environment.)
- `infra/prometheus/alerts.yml` alerts are `inactive` at rest.

### G15 — Production post-deploy (T-085 11.1: GET-only, pre-issued token)

```bash
SMOKE_ACCESS_TOKEN='<short-lived pre-issued JWT>' \
SMOKE_EXPECT_GITHUB_OAUTH=1 \
scripts/smoke/postdeploy-check.sh \
  --api-url https://app.example.com \
  --frontend-url https://app.example.com \
  --prometheus-url https://prometheus.internal.example.com
```

Read-only: every probe is a GET. It never calls the login, refresh, register or
mutation routes and fails on any `Set-Cookie` response. Health, edge, actuator
isolation, `/me`, workspace/board list, notification count and providers are read
using a pre-issued short-lived token from `SMOKE_ACCESS_TOKEN` (or
`SMOKE_ACCESS_TOKEN_FILE`, mode 600). Legacy `SMOKE_LOGIN_EMAIL`/`SMOKE_LOGIN_PASSWORD`
are rejected on purpose. Writable smoke checks stay on isolated staging
(`scripts/smoke/smoke-test.sh`).

For the five-service stack use `scripts/split/hosted.sh probe`, which adds `--split`: the module health routes must then answer 404
(see [DEPLOY_SPLIT.md](DEPLOY_SPLIT.md)).

---

## 6. Running the automated suite

```bash
# Local Compose (full, including realtime/MCP)
./scripts/smoke/smoke-test.sh

# Staging through the edge
./scripts/smoke/smoke-test.sh \
  --api-url https://staging.example.com \
  --frontend-url https://staging.example.com \
  --mailpit-url https://mailpit.staging.example.com

# No Node.js / WebSocket blocked
./scripts/smoke/smoke-test.sh --skip-realtime --skip-mcp

# Production: read-only (T-085 11.1 — GET-only, pre-issued token)
SMOKE_ACCESS_TOKEN='<short-lived pre-issued JWT>' \
  ./scripts/smoke/postdeploy-check.sh --api-url https://app.example.com --frontend-url https://app.example.com
```

**Exit code:** `0` = every executed case passed; `1` = a failure; `2` = bad arguments/tooling.
Output prints `PASS/FAIL/SKIP` with IDs to reconcile against this document and attach to the report.

**Optional environment:**

| Variable | Meaning |
|---|---|
| `SMOKE_EMAIL_DOMAIN` | MX-capable domain for the two test accounts (default `gmail.com`) |
| `SMOKE_TURNSTILE_TOKEN` | Turnstile token for account A (when bot protection is on) |
| `SMOKE_TURNSTILE_TOKEN_B` | Turnstile token for account B |
| `SMOKE_TURNSTILE_TOKEN_FORGOT` | Turnstile token for `forgot-password` (single-use, not reusable) |
| `SMOKE_GITHUB_REPOSITORY_ID` / `SMOKE_GITHUB_WEBHOOK_SECRET` / `SMOKE_GITHUB_REMOTE_ID` | Enable the signed webhook ping |
| `MANAGEMENT_URL` | Actuator origin when reachable (default: `docker compose exec`) |
| `PROMETHEUS_URL` | Prometheus origin (default `http://localhost:9090`) |

**Troubleshooting:**

| Symptom | Likely cause | Fix |
|---|---|---|
| `G2-01` 429 | Registration bucket (3/10 min) exhausted | `docker compose restart backend`, rerun |
| `G2-02` no mail | Wrong SMTP or Mailpit URL | `docker compose logs mailpit`; check `MAIL_*` |
| `G2-01` 400 MX/disposable | Domain has no MX or is blocked | Change `SMOKE_EMAIL_DOMAIN` to a real domain |
| `G2-01` 400 Turnstile | Turnstile enabled without a token | Pass `SMOKE_TURNSTILE_TOKEN` (and `_B` for the second account) |
| `G4-01` 400 Turnstile | `forgot-password` is protected too | Pass `SMOKE_TURNSTILE_TOKEN_FORGOT` (a fresh token) |
| `G11` WS 403 | Origin not in `WEBSOCKET_ALLOWED_ORIGINS` | Fix the env, restart backend |
| `G11` MCP 401 | PAT expired/revoked | Rerun from the start (a new PAT is created) |
| `G1-14` Prometheus down | Just restarted, not scraped yet | The script retries 30 s; otherwise inspect target/logs |
| `--management-url` fails | Port 8081 is not published (by design) | Use `docker compose exec` or run inside the network |

---

## 7. Manual UI checklist (L2)

Use two browsers (or one incognito) for realtime.

| # | Flow | Expected |
|---|---|---|
| U1 | `/register` | Client validation; weak password blocked; Turnstile visible (staging); success → check-email notice |
| U2 | Verification link | `/verify-email?token=…` succeeds; reusing the token reports expired/invalid |
| U3 | `/login` wrong password | Inline error, no account disclosure; correct → workspace |
| U4 | Session expiry | Failed refresh → login with correct `returnTo` |
| U5 | `/workspaces` empty | Clear empty state; create and switch workspace |
| U6 | `/workspaces/new` | Creates and enters the workspace |
| U7 | Invite member | Mail arrives; open `/invitations/accept`; only the invited email can accept; wrong account errors |
| U8 | Board | Create board/columns/tasks; drag columns and cards; reload preserves order |
| U9 | Task modal | Markdown description, priority, assignee, due date, comments; save and reopen correctly |
| U10 | Filter/search | Search by key `T-…`/title; filter assignee/priority; empty state |
| U11 | Realtime | Two tabs on one board: drag in A → B updates in < 2 s |
| U12 | Insights | Progress chart and done/pending/overdue counts match actual tasks |
| U13 | Activity | Board/task activity with actor + time, newest first |
| U14 | Git badges | With Git data: correct commit/PR/CI badges; without: empty/degraded banner, layout intact |
| U15 | Chat panel | Opens, streams chunks, ends cleanly; creating a task from a proposal updates the board live |
| U16 | Notification bell | Unread badge; realtime on assignment; mark read/read-all |
| U17 | `/account` | Create PAT (copy once), list prefix, revoke; GitHub link/unlink when enabled; account deletion asks for the password |
| U18 | Responsive | 375/768/1440 px: no horizontal scroll, adequate tap targets, chat/notification do not cover content |
| U19 | Network errors | 401/403/500 show friendly messages, no blank page, no stack trace |
| U20 | Lazy routes | `/boards/:id` loads the detail modal; deep-link refresh does not 404 |

---

## 8. Pass criteria and rollback

### 8.1 PASS

- G0 green; all 14 G1 cases; L1 exit 0; L2 has no P0/P1 issue; L3 passes.
- No new 5xx in the 30 minutes after deploy; Prometheus target up; alerts quiet.
- No test data left on production (L3 is read-only).

### 8.2 Roll back when

Health fails > 2 minutes; login/verify/reset fails; IDOR/authorization fails; migration fails; 5xx >
1% for 5 minutes; P95 > 1 s for 10 minutes; realtime is completely down.

### 8.3 How to roll back

1. Redeploy the previous image tag (keep immutable tags, never `latest`).
2. Turn hot features off with environment flags, no rebuild needed:
   - `GIT_OUTBOX_WORKER_ENABLED=false` (stop Git event delivery; webhooks still enqueue).
   - `BOARD_GIT_AUTO_TRANSITION_ENABLED=false` (stop auto-move).
   - `AI_RISK_SCAN_ENABLED=false` (stop deadline scanning; pace/purge keep running).
   - `SPRING_THREADS_VIRTUAL_ENABLED=false` (back to platform threads).
3. **Do not** run down migrations. A code rollback must remain compatible with the schema
   (expand/contract) or restore the database from backup per the runbook.
4. Record the incident: time, failing gate, correlationId, image digest.

---

## 9. Evidence and sign-off

Attach to the release (report template: [smoke/REPORT_TEMPLATE.md](smoke/REPORT_TEMPLATE.md)):

- Commit SHA + backend/frontend image digests.
- L1 (`smoke-test.sh` full output) and L3 logs.
- L2 screenshots for U8/U11/U15/U16/U18 (minimum).
- Grafana screenshot 10 minutes after deploy (error rate, P95, Hikari, JVM).
- Sign-off table:

| Role | Name | Result | Time |
|---|---|---|---|
| Deployer | | ☐ Pass | |
| Reviewer | | ☐ Pass | |
| On-call 30' | | ☐ Stable | |

---

## 10. Ticket → gate matrix

| Ticket | Scope | Gate |
|---|---|---|
| T-000, T-001, T-010, T-020 | ERD, Flyway, board/gitci schema | G0, G1 (24 migrations), G6 |
| T-002, T-003, T-004, T-005 | Auth entities, JWT, /login /me /workspaces, AuthProvider | G2, G4, G12 |
| T-004A, T-004B, T-006 | Registration + verify, anti-abuse/Turnstile, auth UI | G2, U1–U4 |
| T-007, T-007B | Workspace + invitation, accept page | G5, U5–U7 |
| T-008 | Forgot/reset password | G4, U3 |
| T-009 | Account deletion (GDPR) | G12 |
| T-011, T-012, T-013 | Board/column/task CRUD, move | G6, U8–U10 |
| T-014, T-015, T-016, T-017, T-018 | Events, STOMP, board UI, task modal, STOMP client | G6, G11, U8–U11 |
| T-021, T-022, T-023 | Webhook HMAC, parser, domain events | G9 |
| T-024 | Auto transition | G9 (flag), U14 |
| T-025 | CI failure receiver | G9 |
| T-026 | Git/CI badges UI | U14 |
| T-030, T-031 | ChatClient + resilience, CI summarizer | G8, G9 |
| T-032, T-033, T-034, T-036 | Breakdown, Q&A, STOMP chat, ChatPanel | G8, G11, U15 |
| T-035, T-038 | MCP server, PAT | G10, G11 |
| T-037 | Deadline risk | G8, G14 (scan log) |
| T-040A, T-040B | Notification service + bell | G7, G11, U16 |
| T-041, T-042, T-046, T-047, T-048, T-050, T-051, T-052 | Integration suite, Grafana, proxy IP, outbox ops, UI polish, virtual threads, cross-module, progress/activity | G0, G1, G6, G9, G12, G14, U12–U13, U18 |

---

## 11. Verification result — 2026-12-10

> Full report (environment, evidence, sign-off):
> [smoke/REPORT-2026-12-10.md](smoke/REPORT-2026-12-10.md).

- Stack: Docker Compose (PostgreSQL 17, backend, frontend, Mailpit, Prometheus, Grafana), **fresh
  database** (`docker compose down -v` then `up -d`).
- G0: `./gradlew check :verifyModuleBoundaries` in a JDK 21 container → **BUILD SUCCESSFUL**, 1411
  tests / 0 failed / 1 skipped; `npm run lint && npm test && npm run build` (Node 22) → 36 files /
  300 tests pass and the production bundle builds; `openspec validate --all --strict` → 5/5; CI on
  `develop` green at commit `c7c6a6c`.
- Flyway: **24 migrations** applied (`flyway_schema_history`).
- `scripts/smoke/smoke-test.sh`: **124 PASS / 0 FAIL / 1 SKIP / 19 s**.
  - The only SKIP is `G9-04` signed GitHub ping (no binding/secret in the local environment; the
    503/401 cases still ran).
- Prometheus target `devflow-backend` = `up`; `http_server_requests_seconds` and `devflow_*`
  metrics are present.
- After the cleanup: `users=0, workspaces=0, boards=0, tasks=0, notifications=0`.
- `scripts/smoke/postdeploy-check.sh` (with a temporary smoke account): **22 PASS / 0 FAIL / 1 SKIP**.

---

## 12. Limitations and residual risks

Not proven by L1/L3; verify separately for a demo/deploy:

1. **GitHub OAuth end to end** needs a real GitHub App and a browser (U17). Local defaults off.
2. **Real AI provider** (Gemini/OpenAI): L1 uses deterministic. Rerun G8 on staging with a real key,
   and verify `AI_REQUIRE_PROVIDER=true` prevents fallback.
3. **Real CI logs from GitHub Actions**: needs a repository binding + `CI_LOG_FETCH_ENABLED=true` +
   a token; L1 only checks the endpoint and outbox.
4. **Signed webhook ping**: needs a binding; see `devflow.gitci.github-webhook` and the
   `repositories` table.
5. **Deadline risk scan** runs hourly; L1 only observes the job in logs/metrics. To test now, set
   `AI_RISK_SCAN_CRON=0 * * * * *`, create a task due < 24 h assigned to B, wait one minute, and
   check the `risk.deadline_flagged` notification.
6. **Real email deliverability** (SPF/DKIM/DMARC, relay limits) — outside smoke scope.
7. **TLS/HSTS/WAF/Cloudflare** — edge concerns, not the app.
8. **High load/multi-instance**: use `loadtest/k6`; verify outbox leases and the scheduler when
   scaling above 1.
9. **Structured JSON logging**: the code logs text with `correlationId`; if the platform requires
   JSON, configure the encoder and re-check.
10. **CORS/WebSocket origin allow-list, request-body limits and XSS rendering** are enforced in code
    and config but not asserted by L1; verify from a foreign browser origin, with an oversized
    payload, and by rendering a task title containing HTML (it must appear as text).