# DevFlow

[![CI on develop](https://github.com/N-Tien-L/DevFlow/actions/workflows/ci.yml/badge.svg?branch=develop)](https://github.com/N-Tien-L/DevFlow/actions/workflows/ci.yml)
[![Release v1.0.0](https://img.shields.io/badge/release-v1.0.0-blue)](https://github.com/N-Tien-L/DevFlow/releases/tag/v1.0.0)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](backend/build.gradle.kts)
[![Spring Boot 3.4.5](https://img.shields.io/badge/Spring_Boot-3.4.5-green)](backend/build.gradle.kts)
[![React 19](https://img.shields.io/badge/React-19-blue)](frontend/package.json)
[![TypeScript 5.8](https://img.shields.io/badge/TypeScript-5.8-3178C6)](frontend/package.json)

When a build fails, developers often have to piece together the task, pull request and CI logs across several tools.
DevFlow connects them on a shared board so teams can trace a failure to the work it affects and reuse a fix that worked before.

**Release scope** · [v1.0.0](CHANGELOG.md) on `main` already includes the five-service stack, on-demand CI analysis and approval-based fix memory.
This guide follows [develop](https://github.com/N-Tien-L/DevFlow/tree/develop) through [#214](https://github.com/N-Tien-L/DevFlow/pull/214).
Post-release work includes evidence-based suggestions, optional automatic analysis and saving fixes without approval (T-060), richer sprint and conversation context (T-085), and the guarded E2E setup.

[Run locally](#quick-start-local) · [Architecture](#architecture-overview) · [Test evidence](#testing-ci--reliability) · [Documentation](docs/README.md)

## Key features

| Area | What you can do | Setup |
| --- | --- | --- |
| Accounts and authentication | Verify email, recover a password, enable two-factor sign-in and issue personal access tokens (PATs) | GitHub sign-in needs an OAuth app. Local email goes to Mailpit. |
| Workspaces | Invite members, assign roles, search and export the audit log | Included locally |
| Boards and real-time collaboration | Move cards, plan sprints, switch between list, timeline and calendar, and see live changes and presence | Included locally |
| Git and CI | Link commits and pull requests to tasks and group similar failed runs | Configure signed GitHub webhooks. Real logs need `DEVFLOW_GITHUB_LOGS` and a token. PR details need `DEVFLOW_GITHUB_APP` and app credentials. |
| AI and solved-CI memory | Ask about a project, break down tasks, inspect suggested fixes and record the team's solution | A model provider needs credentials. The default demo uses labelled fixtures. Memory and automatic analysis are opt-in. |
| MCP server | Connect a coding assistant to DevFlow | Supply a PAT and allow the account ID in `MCP_APPROVED_USERS`. The split stack denies access by default. |
| Notifications and webhooks | Read the inbox, schedule digests and mute noisy tasks | External mail needs `DEVFLOW_SMTP` and a mail server. Slack and Discord need `DEVFLOW_CHAT_WEBHOOKS` and webhook URLs. |
| Interface | Switch between Vietnamese and English, light and dark themes | Included locally |

## Screenshots

Task list and detail panel from an [earlier frontend review](docs/product-registry/evidence/pr-0/frontend/after/).
The current task tabs have changed since this capture.

![DevFlow task list with a selected task in the dark theme](docs/product-registry/evidence/pr-0/frontend/after/1440-en-dark.png)

## Architecture overview

```text
React web client --> TLS web proxy --> gateway
                         |                |
                         |                +-- service-auth ---------> Auth DB + Redis
                         |                +-- service-board --------> Board DB
                         |                +-- service-gitci --------> GitCI DB
                         |                +-- service-ai -----------> AI DB
                         |                +-- service-notification -> Notification DB
                         |
                         +--> MinIO object storage (attachments)

RabbitMQ carries asynchronous events between participating services.
PostgreSQL 17 hosts five separate databases in the local stack.
```

Each runner reuses its domain's `*-impl` module. Public contracts live in `*-api` and shared types in `common`.
The split uses private calls for decisions that must be made before a write. Events can arrive later.
[backend/app](backend/app) runs the same domains as a modular monolith for comparison.
Gradle's `:verifyModuleBoundaries` checks dependency rules, including the ban on cross-domain implementation imports.
See the [architecture](docs/ARCHITECTURE.md) and [split-stack trade-offs](docs/SPLIT_STACK_LIMITATIONS.md).

### Tech stack

| Layer | Declared versions |
| --- | --- |
| [Backend](backend/build.gradle.kts) | Java 21, Spring Boot 3.4.5, Gradle wrapper |
| [Frontend](frontend/package.json) | React ^19.1.0, TypeScript ~5.8.3, Vite ^6.3.5, Tailwind CSS ^4.1.7 |
| [Split infrastructure](compose.split.yml) | PostgreSQL 17, RabbitMQ 4, Redis 7 |
| [Local web overlay](compose.split.web.yml) | MinIO, Mailpit v1.21 |

## Team and ownership

| Contributor | Primary responsibility |
| --- | --- |
| Tien Lam ([@N-Tien-L](https://github.com/N-Tien-L)) | Intelligence & Identity · Auth, AI, Notification, the five-service migration, gateway and hosted deployment preparation |
| Xuan Le ([@lvXuankg](https://github.com/lvXuankg)) | DevOps & Process Core · Board, GitCI and local Docker setup |

These are primary responsibilities. Contributions overlap, especially during the migration across all five domains.
Development is spec-driven and AI-assisted. [OpenSpec](openspec/) records requirements and changes, and [AGENTS.md](AGENTS.md) describes ownership and review rules.

## Quick start (local)

From the repository root on a machine with Bash, Docker Compose v2, Python 3 and OpenSSL, use a free local demo project (`devflow-demo`).
The helper combines [compose.split.yml](compose.split.yml) with [compose.split.web.yml](compose.split.web.yml). The build runs inside a JDK 21 container. No external account is required for the seeded board.

```bash
scripts/split/demo.sh build
scripts/split/demo.sh up
scripts/split/demo.sh seed
```

Open [the local app](https://devflow.localhost:8443) and expect a self-signed certificate.
Use an address printed by `seed` and its matching local password under `~/.local/state/devflow-demo/secrets/logins/`.
Open a board and move a task. A second session on the same board lets you check live updates.
Run `scripts/split/demo.sh stop` to shut down and keep the data.

**Optional integrations.** Before `up`, export `DEVFLOW_CI_MEMORY=true` to enable solved-CI memory and automatic analysis on this branch.
Set `DEVFLOW_AI_AUTO_ANALYSIS_ENABLED=false` to keep analysis manual.
Keep the same settings across commands. The [split runbook](scripts/split/README.md) covers provider keys, GitHub, mail, chat and metrics.
The demo uses Turnstile test keys and a [local inbox](http://127.0.0.1:8026). Keep it private.

## Testing, CI & reliability

For local checks use JDK 21, Docker and Node.js 22. Run each command group from the root.

```bash
(cd backend && ./gradlew :verifyModuleBoundaries && ./gradlew check)
(cd frontend && npm ci && npm run lint && npm test && npm run build)
scripts/split/check.sh
```

For a provisioned QA stack, run `python3 scripts/qa/e2e_stack.py check` and use only the `READY` origin for the [P0 scenarios](docs/e2e/P0_SMOKE_VI.md).
This checks readiness. The scenarios still need to be exercised.

[CI](.github/workflows/ci.yml) selects work by change scope. `changes` determines scope, `spec` validates OpenSpec, `tools` checks scripts and QA/smoke tests, and `split` runs the selected stages.
`backend-modules`, `backend-services-a`, `backend-services-b`, `backend-services-c`, `backend-h2`, `backend-pg-a`, `backend-pg-b` and `backend-pg-c` call the [reusable Gradle job](.github/workflows/ci-backend.yml) (`check`).
`frontend` runs lint, tests and build. `gate` evaluates the results.

- **Outage exercise.** On an isolated demo, stop one dependency, time affected and unaffected requests, restart it and measure time to first success. The [local measurements and reproduction steps](docs/SPLIT_STACK_LIMITATIONS.md#4-when-a-service-stops) cover short single outages. For example, the inbox recovered after 5 seconds and delivered a comment notification queued during the stop.
- **Load testing.** The [k6 and WireMock harness](loadtest/README.md) compares virtual threads off and on. The [archived T-050 results](openspec/changes/archive/2026-12-09-t-050-enable-virtual-threads/evidence/RESULTS.md) cover the local monolith with a stubbed AI provider.

## Known limitations and deployment status

The team rehearsed the [hosted deployment procedure](docs/DEPLOY_SPLIT.md) locally. Hosted operation, hosted load, a physical phone and a screen reader remain unverified.
When an access decision is unavailable, requests can return 503. Some failed webhooks need manual redelivery and quarantined events need operator replay.
See [operational limits and data retention](docs/SPLIT_STACK_LIMITATIONS.md) before deploying.

## Documentation index

| Start here | Purpose |
| --- | --- |
| [Documentation map](docs/README.md) | English and Vietnamese references, current guidance and historical reports |
| [Product specification](docs/PRODUCT_SPEC.md) | Users, workflows and intended scope |
| [Architecture](docs/ARCHITECTURE.md) | Domain boundaries, events and data ownership |
| [MCP client setup](docs/MCP_CLIENT_SETUP.md) | Connecting a coding agent |
| [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) | Pull requests and private reporting |
