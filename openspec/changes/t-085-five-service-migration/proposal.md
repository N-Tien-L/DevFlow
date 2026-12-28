# Proposal

## Why

DevFlow must run and be demonstrated as five independently deployable business services, each with
its own database and credentials, behind a single gateway before the 4 January 2027 defense. The
current application is a single Spring Boot process with one shared database, one shared security
chain and in-process events, while the Expo app (backend prerequisites merged in M-003) is mandatory demo scope. The
owner approved a restricted hosted demo first with general production behind a separate gate.

**Owner scope decision, 27 December 2026.** The submitted and demonstrated system is the
five-service stack with the features of the monolith, not a reduced demo. The restricted
profile stays as the safe starting point: a route remains closed until its parity wave
passes. Cross-service deletion and combined audit logs come last and may be deferred if time
runs out. This decision supersedes the "approved demo identities only" and "deny deferred
operations" limits in criterion 2 below for each route whose wave has passed. The card text is
quoted unchanged. General production and hosted exposure keep their separate approval.

[T-085 on Trello](https://trello.com/c/n00GciJk) tracks this change. The owner retained
`feature/five-service-migration` for the planning PR against `develop`. Its merge leaves
implementation tasks open and does not authorize deployment or archive the change.

### Acceptance criteria from T-085

> 1. Start Auth, Board, GitCI, AI and Notification independently behind one gateway with five isolated PostgreSQL databases. Prove runtime isolation and keep the comparison app separate.
> 2. Enforce the restricted profile at both boundaries. Only approved demo identities can sign in. Seed synthetic data twice safely and deny deferred operations without side effects.
> 3. Demonstrate signed Git and CI events through AI summary and one eligible inbox notification on web and Expo mobile. Prove authorization, session revocation, replay and recovery.
> 4. Verify HTTPS, native realtime, resource limits, restore, rollback and CI gates. Record measured results, exclusions and fallback evidence before the 4 January 2027 defense.

## What Changes

- Split startup into five business applications and one gateway. Keep the monolith as
  an isolated comparison harness. Retain public module interfaces and add scoped,
  authenticated service adapters.
- Build five reviewed Flyway baselines from immutable V1–V49. Use fresh PostgreSQL
  databases and distinct runtime and migration roles. Retain Notification user IDs as
  soft references and defer cleanup until deletion protocols exist.
- Classify all 23 existing event types. Move critical Board, AI and GitCI publications
  to transactional outboxes. Require RabbitMQ routing confirmation per recipient,
  ordered consumption, deduplication, quarantine and controlled replay.
- Route by exact method and path through Nginx TLS and one gateway. Require live Auth
  checks, service-owned authorization and mobile STOMP support. Open MCP in its parity
  wave, after scoped PATs, revocation, isolation and streaming pass verification.
- Enforce the restricted profile in gateway and services. Seed only synthetic fixtures
  through an offline operator job without publishing events or triggering delivery.
  Permit prebound GitHub accounts only until the account wave opens registration.
  Record closed operations and test direct and indirect denials.
- Move the remaining features in verified waves (design §9): web UI and realtime, Board,
  accounts and workspaces, AI and chat, then public webhook, email, chat webhooks, MCP and
  background jobs. Each wave opens its routes and moves the events and jobs behind them.
- Adapt CI, smoke, backup, restore, rollback and defense documentation. Keep the
  hosted release conditional on measured results and owner approval. Require a tested
  Expo build and the same stored AI summary in one CI inbox item on both clients.

### Out of scope

Deferrable, last in the order: workspace deletion, account deletion, permanent deletion of
boards, columns and tasks, and the combined audit log with its export. These need atomic
erasure, lifecycle fencing, account cleanup and cross-database audit snapshots. If they are
not finished they stay closed and are listed as known limitations.

T-070 draft PR, T-071 Git providers, T-078 audit chat, T-083
failure ownership, T-084 billing, learning telemetry, risk calibration and new mobile
features remain outside this release.

## Capabilities

### New Capabilities

- `service-architecture`: five independently runnable business services plus a gateway, scoped
  authenticated internal contracts, ownership boundaries and runtime verification.
- `multi-database-ownership`: per-service logical database, credential isolation, reviewed
  Flyway baselines, extension provisioning and cross-service reference/cascade handling.
- `service-event-transport`: durable versioned domain events over RabbitMQ with outbox, inbox
  deduplication, routing/confirm rules, retry/DLQ/replay and event classification.
- `realtime-gateway`: single gateway for STOMP and conditional SSE/MCP streaming, destination authorization,
  native mobile handshake compatibility and streaming buffering rules.
- `restricted-release-profile`: server-side open/closed route profile, controlled seed/fixture
  bootstrap, deferred-contract acceptance reporting and operational deployment/rollback rules.

### Modified Capabilities

- No global capability amendment. The split demo alone requires live session families,
  prebound OAuth identities and the restricted route matrix. Existing monolith and M-003
  contracts remain the comparison reference. Reopening deferred operations requires a separate delta.

## Ownership

Tien Lam (`N-Tien-L`) implements all migration tasks within the 78-hour budget.
That budget was set for the restricted profile. The parity plan re-estimates the remaining work.
Xuan Le (`lvXuankg`) supplies the Expo app separately. No parallel backend capacity
is assumed. Module ownership identifies who to consult for contract changes.

| Scope | Owner | Work within the migration budget |
|---|---|---|
| Auth, AI, Notification, hosted deployment | Tien | Tien implements and verifies |
| Board, GitCI, local Docker | Xuan | Tien migrates and verifies with input from Xuan |
| Common contracts, gateway, build, databases, CI, SPA and evidence | Tien for T-085 | Tien implements and verifies |
| Expo app | Xuan | Tien builds and tests the supplied revision against the stack |

See [design](design.md) for the pinned inventory, contracts and restricted matrix.

## Impact

- **Build and runtime** — Update `backend/settings.gradle.kts`, `backend/build.gradle.kts`,
  `backend/app/build.gradle.kts`, `backend/Dockerfile`, `docker-compose.yml` and
  `frontend/nginx.conf` during implementation.
- **Modules** — Keep API and implementation boundaries across the five domains,
  `common` and the new gateway. No foreign implementation imports.
- **Data** — Preserve 49 migrations and separate 77 owned domain tables from new
  transport metadata. Remove six cross-owner cascades. Provision pgcrypto everywhere,
  pg_trgm on Board and optional vector on GitCI.
- **Clients** — Verify the SPA and Expo against the proposed 197-row matrix, OAuth
  callbacks, WSS and the current route profile. Confirm closed features do not block login.
- **Operations** — Update CI path filters, shards, migration guards, process tests,
  `scripts/smoke/`, `docs/SMOKE_TEST_PLAN.md`, `docs/ARCHITECTURE.md`, T-043/T-044/T-045
  evidence, deployment diagram and reports.
- **Tests** — Retain the reference suite of 357 backend `*Test.java` files (141 under
  `backend/app/src/test`). Add service boundary, isolation, gateway, transport,
  restricted release and mobile tests.
