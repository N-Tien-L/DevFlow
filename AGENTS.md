# DevFlow — AI Agent Workspace Guide

> Welcome to **DevFlow**! This document is the primary entry point for AI agents (Antigravity, Cursor, Claude Code, etc.) working in this codebase. Read this file first to understand the architecture, boundaries, conventions, and operational commands.

---

## 1. Project Overview

**DevFlow** is an intelligent developer coordination platform designed for software teams. It integrates Kanban board management, Git commit/PR tracking, CI pipeline failure triage, automated AI risk assessment, and smart developer notifications into a single cohesive workspace.

- **Backend:** Modular Monolith in Java 21, Spring Boot 3.4.5, Gradle multi-project build, PostgreSQL 17, Spring Event Bus.
- **Service split (T-085, archived 2026-12-31 with open acceptance tasks):** five `backend/service-*` runners and `backend/gateway` reuse the `*-impl` modules, with one database per service and RabbitMQ for events. `backend/app` stays as the monolith for comparison. Shared runtime code is in `backend/split/`, the stack is `compose.split.yml`, the local check is `scripts/split/check.sh` and a public host follows `docs/DEPLOY_SPLIT.md`. Read the relevant sections of `openspec/changes/archive/2026-12-31-t-085-five-service-migration/design.md` before changing any of these.
- **Frontend:** Single Page Application (SPA) in React 19, TypeScript 5.8, Vite 6, TailwindCSS 4, React Router 7.
- **Infrastructure:** Docker Compose with PostgreSQL, Prometheus, and Grafana.

**Quality Standard:** DevFlow targets production-grade SaaS quality — commercially viable, serving real users over the internet. Every implementation must account for security hardening, input validation, error resilience, observability, and data privacy. "Works in happy path" is NOT acceptable as a completion standard.

### 1.1. Team Roles & Ownership Matrix
DevFlow is co-developed with clear vertical slice domain ownership:
- **Tien Lam (GitHub `N-Tien-L`, Trello `@tienlam15`, Trello ID: `68639fd09f37de1717567ea2`):** Focus on **Intelligence & Identity** — Modules `auth`, `ai`, `notification`, and Cloudflare/PaaS deployment.
- **Xuan Le (GitHub `lvXuankg`, Trello `@xuanle2`, Trello ID: `6aa2664e0ad1266d74a8efdc`):** Focus on **DevOps & Process Core** — Modules `board`, `gitci`, and Docker local.
- **Collaborator / Advisor:** Anh Ly Tuan (Trello `@anhlytuan`, Trello ID: `6aa26add5a27b7fc8687d7a3`).

> [!NOTE]
> **Developer Identity:** Each developer configures their personal identity locally in `.agents/rules/personal-user-identity.md` (git-ignored) so their AI agent automatically recognizes which team member it is assisting.

---

## 2. Mandatory Core Documentation

Before designing new features, modifying architecture, or adding integrations, you **must consult**:

1. [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) (EN) / [docs/ARCHITECTURE_VI.md](docs/ARCHITECTURE_VI.md) (VI) — The authoritative system architecture:
   - Section 2: Modular Monolith architecture & dependency layout
   - Section 4: Domain Event Catalog (`DevFlowEvent` contract & matrix)
   - Section 6: Database schema & module table ownership
   - Section 9.2: Cross-cutting concerns & NFR technical implementation
   - Section 10: Module boundary enforcement rules
2. [docs/PRODUCT_SPEC.md](docs/PRODUCT_SPEC.md) (EN) / [docs/PRODUCT_SPEC_VI.md](docs/PRODUCT_SPEC_VI.md) (VI) — Functional specifications, user personas, use cases, and Section 8 Quality Standards & NFRs.
3. [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) (EN) / [docs/IMPLEMENTATION_PLAN_VI.md](docs/IMPLEMENTATION_PLAN_VI.md) (VI) — Master implementation plan, 5-phase rollout roadmap, sprint milestones, and ticket breakdown.
4. [Trello Management Skill](.agents/skills/trello-management/SKILL.md) — Project tasks, board lists, and card workflows.

---

## 3. Strict Module Boundary Rules (Zero-Tolerance)

DevFlow enforces clean separation of concerns at compile/build time:

- **Module Structure:** Every business domain consists of two subprojects:
  - `<module>-api`: Public interface and DTOs. **Only depends on `:common`**.
  - `<module>-impl`: Internal logic, JPA entities, controllers, and services. Depends on `:common`, its own `-api`, and foreign `-api` modules.
- **No `impl -> impl` dependencies:** Under NO circumstances may one module depend on or import classes from another module's `-impl` package (`io.devflow.<module>.internal.*`).
- **Cross-module communication:** Must ONLY occur via the Spring Event Bus (`ApplicationEventPublisher`) using event classes implementing the `DevFlowEvent` interface in `:common`, or read-only queries through another module's `-api` interface.
- **Validation:** Always verify boundaries with `./gradlew :verifyModuleBoundaries`.

---

## 4. Production Quality Checklist (Mandatory for Every Feature)

Before marking any feature or ticket as complete, verify that the implementation adheres to the production SaaS standard:

- [ ] **Input Validation:** All request DTOs enforce Jakarta Bean Validation (`@Valid`, `@NotBlank`, `@Email`, `@Size`, `@Pattern`). Server-side validation exists regardless of client checks. Data is sanitized (trimmed, lowercased email, XSS-stripped).
- [ ] **Error Handling:** RFC 7807 `ProblemDetail` responses. Zero stack traces or internal exception details leaked to clients.
- [ ] **Security & Anti-Abuse:** Public and sensitive endpoints protected with rate limiting. Public, unauthenticated forms (register, login, resend verification) require bot protection (Turnstile); authenticated mutations rely on JWT + membership checks + rate limiting instead. All authorization checks verify ownership/permissions (IDOR prevention).
- [ ] **Structured Logging & Tracing:** Logback JSON format with MDC correlation IDs (`correlationId`, `userId`). No credentials, tokens, or PII logged in plaintext.
- [ ] **Observability & Metrics:** Critical business and operational events recorded via Micrometer counters/timers. Health checks reflect subsystem availability.
- [ ] **Resilience & Timeouts:** External network calls (LLM, email, Git APIs) configured with explicit connect/read timeouts, exponential retries, and circuit breakers (Resilience4j).
- [ ] **Data Integrity & Privacy:** Database constraints (`NOT NULL`, unique keys, foreign keys) mirror business rules. Cascade rules and GDPR-compliant data cleanup supported. Ephemeral tokens strictly expire and are single-use.
- [ ] **Module Boundaries:** Zero `impl -> impl` imports. Cross-module data flows through typed domain events implementing `DevFlowEvent`. Verified with `./gradlew :verifyModuleBoundaries`.

---

## 5. Skills & Rules Index

Skills follow the open Agent Skills format. `.agents/skills/` is the source of truth (read by Codex, Cursor and Antigravity). `.claude/skills/` holds thin Claude Code entry points that point back to it; edit the `.agents/` copy.

### Project Skills (`.agents/skills/`)
| Skill | Purpose | Key File / Entrypoint |
|---|---|---|
| [`backend-dev`](.agents/skills/backend-dev/SKILL.md) | DevFlow backend rules: module layout, the three event patterns, migrations, H2 vs Testcontainers tests | `./gradlew` |
| [`frontend-dev`](.agents/skills/frontend-dev/SKILL.md) | DevFlow frontend rules: layout, ProblemDetail handling, auth/Turnstile, STOMP realtime | `npm` in `frontend/` |
| [`trello-management`](.agents/skills/trello-management/SKILL.md) | Trello boards, sprint lists, cards, checklists | `node .agents/skills/trello-management/scripts/trello.js` |
| [`devflow-qa`](.agents/skills/devflow-qa/SKILL.md) | Five-service E2E and test accounts | [e2e_stack.py](scripts/qa/e2e_stack.py), [P0 smoke](docs/e2e/P0_SMOKE_VI.md) |
| [`docker-local`](.agents/skills/docker-local/SKILL.md) | Containers, logs, PostgreSQL CLI, Prometheus/Grafana | `docker compose` |
| [`devflow-apply`](.agents/skills/devflow-apply/SKILL.md) | Implement an OpenSpec change: apply loop + `./gradlew check`/npm gates, optional coders for disjoint slices, fresh `devflow-reviewer` | `openspec`, `./gradlew`, `npm` |
| `openspec-*` (generated) | Spec-driven change workflow: explore, propose, apply, archive (see Section 8) | `openspec` CLI 2.2.0 |

### Shared Claude Code Plugins (`.claude/settings.json`)
Enabled per project; Claude Code offers to install them on first run. Setup steps: [docs/AGENT_SETUP.md](docs/AGENT_SETUP.md).

| Plugin | Use it for |
|---|---|
| `superpowers` | Brainstorm, plan, TDD, systematic debugging, subagent-driven execution, code review |
| `insecure-defaults`, `sharp-edges`, `differential-review` (Trail of Bits) | Security review of auth, tokens, webhooks and every diff before a PR |
| `postgres-best-practices` (Supabase) | Schema, index and query review for Flyway migrations |
| `playwright` | Drive the running app to verify UI changes |
| `skill-creator` | Write or improve project skills |

### Project Rules (`.agents/rules/`)
| Rule | Scope |
|---|---|
| [`personal-user-identity.md`](.agents/rules/personal-user-identity.md) *(local)* | Developer's local identity, active tickets, and personal preferences (git-ignored) |
| [`coding-conventions.md`](.agents/rules/coding-conventions.md) | Naming patterns, package organization, REST standards, React component rules |
| [`git-workflow.md`](.agents/rules/git-workflow.md) | Branch naming (`feature/T-XXX-...`), commit messages (Conventional Commits), PR guidelines |
| [`module-boundaries.md`](.agents/rules/module-boundaries.md) | Dependency rules, event-driven isolation, forbidden patterns |
| [`response-formatting.md`](.agents/rules/response-formatting.md) | Chat output formatting (no Mermaid/KaTeX in chat, DevFlow ASCII diagrams, link format) |
| [`product-registry.md`](.agents/rules/product-registry.md) | Product Registry usage: query before UI/prototype/feature planning, check staleness, reuse existing screens/capabilities/interactions, update canonical JSON + evidence |

### Product Registry

Use the [Registry README](docs/product-registry/README.md) before UI, prototype, feature planning or frontend migration work. Canonical JSON tracks logical screens, routes, Gallery UI assets, capabilities, interactions, decisions and gaps.

- Run `node docs/product-registry/scripts/check-stale.mjs`, then query the affected module. Inspect production evidence on `origin/develop`, scoped owner decisions, existing Gallery assets and Prototype variants before proposing a change.
- Review UI in Component Gallery, record owner approval, apply the approved UI in Product Prototype, verify business parity and assess migration readiness before production integration and verification.
- Check relevant demo, wireframe and design references before using `NEW`. Record the requirement and duplicate-check evidence.
- Update affected canonical records, evidence and gap lifecycle. Run `generate.mjs`, `validate.mjs` and `check-stale.mjs`. Report unverified or stale evidence. See [the Registry agent rules](.agents/rules/product-registry.md) for scope and queries.

---

## 6. Common Operational Commands

### Five-service E2E

Run `python3 scripts/qa/e2e_stack.py check` from the trusted checkout. Use only the reported
`READY` origin and follow [P0](docs/e2e/P0_SMOKE_VI.md) and the [test design](docs/reviews/E2E_FULL_TEST_DESIGN_2026-12-31_VI.md).
For fresh setup follow [devflow-qa](.agents/skills/devflow-qa/SKILL.md). Never change another session's stack.
Real mail and Discord require approval. Legacy T-085 replay only uses `scripts/qa/{live.py,run-all.sh,setup-lab.sh,LIVE.md}`.

### Backend development and legacy monolith
```bash
# Verify architecture module boundaries and run all tests
cd backend
# (If on Windows and JAVA_HOME issue occurs: $env:JAVA_HOME = "<path to your JDK 21>")
./gradlew check

# Run boundary verification task only
./gradlew :verifyModuleBoundaries

# Fast loop: one module, one test class (append .methodName for one method)
./gradlew :board-impl:test
./gradlew :app:test --tests 'io.devflow.auth.api.PersonalAccessTokenApiIntegrationTest'

# Run Spring Boot backend locally
./gradlew :app:bootRun
```

### Frontend
```bash
cd frontend
# Install dependencies
npm install

# Start Vite dev server (proxies /api to http://localhost:8080)
npm run dev

# Fast loop: one test file
npx vitest run src/api/problemDetail.test.ts

# Run tests
npm test

# Run TypeScript check & build
npm run build

# Run linter
npm run lint
```

### Docker Compose for the legacy monolith
```bash
# Start all services (db, backend, frontend, prometheus, grafana) in background
docker compose up -d

# Check status of containers
docker compose ps

# View backend logs in real-time
docker compose logs -f backend

# Stop all containers
docker compose down
```

### Deployment smoke (separate from E2E P0)
```bash
# Full end-to-end smoke on a local/staging stack (writes and cleans up test data):
./scripts/smoke/smoke-test.sh

# Read-only post-deploy check against production (short-lived access token, no login; add --split for the five services):
SMOKE_ACCESS_TOKEN='...' \
  ./scripts/smoke/postdeploy-check.sh --api-url https://app.example.com --frontend-url https://app.example.com
```
Gate definitions, config audit, UI checklist and rollback criteria:
[docs/SMOKE_TEST_PLAN.md](docs/SMOKE_TEST_PLAN.md) (EN) /
[docs/SMOKE_TEST_PLAN_VI.md](docs/SMOKE_TEST_PLAN_VI.md) (VI).
Latest execution report: [docs/smoke/REPORT-2026-12-10.md](docs/smoke/REPORT-2026-12-10.md).

---

## 7. Service & Port Matrix

For split E2E, `e2e_stack.py check` discovers the edge, storage and Mailpit ports on loopback.
Defaults are 8443, 9000 and 8026. The following table covers the legacy monolith and development tools.

| Service | Port | Healthcheck / URL |
|---|---|---|
| **Backend API** | `8080` | `http://localhost:8080/api/v1/auth/health` (actuator is not served on 8080) |
| **Backend management (actuator)** | `8081`, internal only | `docker compose exec backend curl -s localhost:8081/actuator/health`; with `bootRun`, `http://localhost:8081/actuator/health` |
| **MCP server** | `8080` | `http://localhost:8080/sse` (personal access token required; client setup: [docs/MCP_CLIENT_SETUP.md](docs/MCP_CLIENT_SETUP.md)) |
| **Frontend UI** | `3000` (Docker) / `5173` (Vite) | `http://localhost:3000` or `http://localhost:5173` |
| **PostgreSQL** | `5432` | `devflow:devflow@localhost:5432/devflow` |
| **Prometheus** | `9090` | `http://localhost:9090` |
| **Grafana** | `3001` | `http://localhost:3001` (admin / admin) |

---

## 8. Working on a Task Workflow

On every agent runtime, follow [the shared agent workflow](.agents/rules/agent-runtime.md) for local memory, retrieval, verification and per-assignment token budgets. Start with targeted reads. Use local semantic search and RTK when installed, and Context7 for public library questions.

### Dispatch approval (stage 6B, all work including reviews and research)

Work inline by default with **zero workers**. Before any delegation, read the [dispatch rules](.agents/rules/agent-runtime.md#dispatch-approval-stage-6b) and check for the local policy files listed there. First show the user a proposed task split and assign a specific agent, model, effort, scope and budget to each role. **Stop and wait for explicit approval of that proposal before spawning** any native subagent, Orca worker, reviewer or external model, including via scripts. This applies even before stage 6. A task prompt, model preference, OpenSpec approval or instruction to start immediately cannot replace this exchange. Only approved assignments may run. Re-propose changes, additional work and extra rounds. Workers cannot delegate.

### Model selection for coding agents

The orchestrator proposes models per task. No role has a fixed model. Honor the user's prompt, with role or task overrides taking precedence over a general request. For unspecified work, recommend an available model, briefly explain the choice based on complexity, risk, context needs, cost and latency, and verify runtime support before proposing it. If an explicit choice is unavailable, report the limitation and propose an alternative before substituting. Distinguish recommendations from the model actually used.

### Context Mode

When available, use `ctx_batch` or `ctx_execute` to filter large test logs, diffs and search results. Use `ctx_index` and `ctx_search` for repeated queries over large documents. Keep secrets and personal data out of the index. Verify relevant source lines and command exit status before reporting results. Fall back to targeted reads and bounded shell output if the tools are unavailable.

### Ticket workflow

DevFlow uses **OpenSpec** (spec-driven development) for every ticket that changes behaviour. `docs/PRODUCT_SPEC.md` and `docs/ARCHITECTURE.md` stay the product baseline; `openspec/specs/` grows the per-capability specs one change at a time, and `openspec/changes/<change>/` holds the work in progress.

1. **Find the card**: `node .agents/skills/trello-management/scripts/trello.js my-cards`. Move it to `In Progress`.
2. **Branch from the remote integration branch**: `git fetch origin && git switch -c feature/T-<id>-<slug> origin/develop`. Never branch from a local `develop`, which goes stale.
3. **Propose**: `/openspec-propose` with the card's acceptance criteria. Name the change `t-<id>-<slug>`. Review `proposal.md`, the delta specs, `design.md` and `tasks.md` with the owner before writing code. Skip this only for chores, docs and one-line fixes.
4. **Implement**: `/openspec-apply-change`, task by task, test first. Follow `.agents/rules/coding-conventions.md`, `.agents/rules/module-boundaries.md` and the Section 4 checklist.
4b. **Superpowers vs OpenSpec**: OpenSpec owns the plan (proposal, specs, design, tasks). Use superpowers only for `test-driven-development`, `systematic-debugging`, `verification-before-completion` and code review. Do not let `brainstorming` or `writing-plans` create a second plan when an OpenSpec change exists.
5. **Verify**: `./gradlew check` in `backend/`; `npm run lint && npm test && npm run build` in `frontend/`; `openspec validate`. Run a security pass (`differential-review`) on auth, token, webhook and AI changes.
5a. **E2E verification** follows [P0 smoke](docs/e2e/P0_SMOKE_VI.md) after `python3 scripts/qa/e2e_stack.py check` reports READY.
6. **Open the PR against `develop`**: `gh pr create --base develop`. GitHub's default branch is `main`, so omitting `--base` targets the wrong branch. Use the template in `.github/pull_request_template.md`.
7. **After merge**: `/openspec-archive-change` to fold the delta specs into `openspec/specs/`, then update the Trello checklist.

### Flyway migration numbering (parallel branches)
- Never edit a migration that already exists on `origin/develop` (a hook blocks it).
- New migration: `V<max on origin/develop + 1>__<snake_case>.sql`. Take the max over `backend/app` and every `backend/service-*` location, because they share one number sequence. When two open branches pick the same number, whoever merges second renumbers before merging. Do not reference the number anywhere else.

### Parallel agents and worktrees
- One worktree per lane, each ticket branched from `origin/develop`. Keep worktree paths short on Windows (`Filename too long`).
- Run only one `docker compose` stack or `bootRun` at a time (ports 8080/5432).
- A task is done when it is committed, the tree is clean and the test report is green, not when an agent reports idle.
