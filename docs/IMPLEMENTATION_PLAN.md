# DevFlow — Master Implementation Plan

> 🌐 **Language:** **English** (Authoritative Agent Best-Practice Guide) | [Bản Tiếng Việt (Dành cho Developer)](IMPLEMENTATION_PLAN_VI.md)
>
> **Source-of-Truth References:**
> - Product Specification: [docs/PRODUCT_SPEC.md](PRODUCT_SPEC.md)
> - System Architecture: [docs/ARCHITECTURE.md](ARCHITECTURE.md)
> - Scaffold Audit Report: [2026-09-09_SCAFFOLD_AUDIT_REPORT.md](archive/2026-09-09_SCAFFOLD_AUDIT_REPORT.md) (archived)
> - Task Tracker: [Trello Development Board](https://trello.com/b/CKoJR2cC/development)
>
> **Target Scope:** 1 Semester (10–12 weeks)  
> **Team Size:** 2 Developers  
> **Core Objective:** Deliver a production-grade, deployed, working software artifact adhering to strict Modular Monolith and Service-Oriented architecture principles.

---

## 1. Execution Strategy & Architectural Ground Rules

DevFlow is implemented as a **Modular Monolith** using Spring Boot 3.4.5 (Java 21) and React 19 (TypeScript, Vite, TailwindCSS v4). All contributors (humans and AI coding agents) must strictly adhere to:

1. **Strict Module Boundary Isolation (Zero Tolerance):**
   - No inter-module `impl -> impl` package imports (`io.devflow.<module>.internal.*`).
   - Cross-module communication **MUST** occur exclusively via the In-Process Event Bus (`DevFlowEvent` catalog in `:common`) or exported API interfaces (`:X-api`).
   - Every commit must pass `./gradlew :verifyModuleBoundaries`.
2. **Phase-Gated Incremental Delivery:**
   - Develop in sequential phases: Foundation & Auth → Core Kanban Board → Git/CI Integration → AI & MCP → Observability & Production Deploy → Core Usability & Production Parity → Competitive SaaS & Dev Intelligence → Scale, Automation & Polish.
   - Each phase delivers verified end-to-end functionality (Database migration + Backend API + Frontend UI + Automated tests).
3. **Database Migration Standard:**
   - Replace `hibernate.ddl-auto: update` with Flyway versioned SQL migrations (`V1__...`, `V2__...`).
   - Each module strictly owns its database tables.

```mermaid
gantt
    title DevFlow Project Rollout Roadmap
    dateFormat  YYYY-MM-DD
    section Phase 1: Foundation & Identity
    Database Migration (Flyway) & Base Entities :p1_1, 2026-09-15, 5d
    Auth Module & JWT Security                :p1_2, after p1_1, 5d
    Workspace & User Management UI            :p1_3, after p1_2, 4d
    section Phase 2: Core Kanban Board (MVP)
    Board, Column, Task Entities & API        :p2_1, 2026-09-29, 6d
    Kanban Board Drag & Drop UI               :p2_2, after p2_1, 6d
    WebSocket STOMP Real-time Board Sync      :p2_3, after p2_2, 4d
    section Phase 3: Git & CI Integration
    Webhook Ingestion & Signature Verify      :p3_1, 2026-10-15, 5d
    Task Linking & Auto Status Transition     :p3_2, after p3_1, 5d
    CI Failure Ingestion & Events             :p3_3, after p3_2, 4d
    section Phase 4: AI Engine & MCP Server
    Spring AI Setup & Prompt Engineering      :p4_1, 2026-10-29, 5d
    CI Failure Summarizer & Task Breakdown    :p4_2, after p4_1, 5d
    Chat Gateway & In-Editor MCP Server       :p4_3, after p4_2, 5d
    section Phase 5: Hardening & Cloud Deploy
    In-App Notifications & Observability      :p5_1, 2026-11-13, 5d
    End-to-End Testing & Performance Polish   :p5_2, after p5_1, 5d
    Production Deployment (Render/Cloudflare) :p5_3, after p5_2, 4d
```

---

## 2. Phase Breakdown & Engineering Specifications

### 📌 Phase 1: Foundation & Identity (Sprint 1)
- **Primary Goal:** Establish persistent database versioning via Flyway, replace stubs in `auth-impl` with production-grade Spring Security 6 stateless JWT authentication, and build frontend login/workspace onboarding.
- **Duration:** 2 weeks
- **Technical Scope:**
  1. **Flyway Migration (`:app`):**
     - Add `org.flywaydb:flyway-core` and `org.flywaydb:flyway-database-postgresql`.
     - Create `backend/app/src/main/resources/db/migration/V1__init_schema.sql` defining:
       - `users` (id UUID PRIMARY KEY, email VARCHAR UNIQUE, password_hash VARCHAR, full_name VARCHAR, avatar_url VARCHAR, created_at, updated_at).
       - `workspaces` (id UUID PRIMARY KEY, name VARCHAR, slug VARCHAR UNIQUE, owner_id UUID REFERENCES users, created_at, updated_at).
       - `workspace_members` (id UUID PRIMARY KEY, workspace_id UUID REFERENCES workspaces, user_id UUID REFERENCES users, role VARCHAR, created_at, updated_at).
  2. **Auth Service (`auth-impl`):**
     - Map JPA entities: `UserEntity`, `WorkspaceEntity`, `WorkspaceMemberEntity`.
     - Implement `JwtTokenProvider` (HS256 or RS256, access token expiration 1h, refresh token 7d).
     - Configure `SecurityFilterChain`: `/api/v1/auth/**` and public endpoints permitted; `/api/v1/**` requires authenticated JWT.
     - Implement `AuthApi` contract (`findUser(UUID)`, `isWorkspaceMember(UUID, UUID)`).
  3. **Frontend Client & UI (`frontend/`):**
     - Fetch-based `AuthProvider` (`src/auth/AuthProvider.tsx`): Bearer token on every request, single-flight refresh on 401, session in `sessionStorage`, sign-out on refresh failure. No Axios.
     - Shared RFC 7807 helper exposing `code` / `errors` / `Retry-After` for the auth pages.
     - UI: Polished [LoginPage.tsx](../frontend/src/pages/LoginPage.tsx) and `RegisterPage.tsx` with validation and dark-mode aesthetic.
- **Verification Commands:**
  - Backend: `./gradlew :auth-impl:test :app:test`
  - Boundaries: `./gradlew :verifyModuleBoundaries`
  - Frontend: `npm run build && npm run lint`

---

### 📌 Phase 2: Core Kanban Board & Real-Time Sync (Sprint 2 - MVP)
- **Primary Goal:** Implement full Kanban board and task lifecycle, task assignment, status updates, drag-and-drop UI, and multi-client WebSocket STOMP broadcasting.
- **Duration:** 2.5 weeks
- **Technical Scope:**
  1. **Flyway Migration (`V2__board_schema.sql`):**
     - Tables: `boards`, `columns`, `tasks`, `task_comments`, `task_tags`.
  2. **Board Engine (`board-impl`):**
     - Map JPA entities: `BoardEntity`, `ColumnEntity`, `TaskEntity`, `CommentEntity`.
     - Endpoints:
       - `GET /api/v1/workspaces/{workspaceId}/boards`
       - `POST /api/v1/boards`, `GET /api/v1/boards/{boardId}`
       - `POST /api/v1/boards/{boardId}/columns`, `PATCH /api/v1/columns/{columnId}/reorder`
       - `POST /api/v1/columns/{columnId}/tasks`, `PATCH /api/v1/tasks/{taskId}/move`
     - Event Publishing:
       - Publish `TaskCreatedEvent` when task is created.
       - Publish `TaskStatusChangedEvent` when task moves to a new column or status.
     - WebSocket STOMP: Broadcast board mutations to destination `/topic/boards/{boardId}`.
     - Implement `BoardApi` contract (`findTasksByProject(UUID)`, `findTask(UUID)`).
  3. **Frontend Kanban Board UI (`frontend/`):**
     - Refactor [BoardPage.tsx](../frontend/src/pages/BoardPage.tsx): dynamic columns (Backlog, To Do, In Progress, In Review, Done).
     - Drag-and-drop card movements with optimistic UI updates.
     - Task detail modal with Markdown description editor, priority tags, and assignee picker.
     - STOMP WebSocket hook (`useBoardSync`): auto-update board state without browser reload.
- **Verification Commands:**
  - Open two browser tabs on the same board; dragging a card in tab 1 immediately updates tab 2.
  - `./gradlew :board-impl:test`

---

### 📌 Phase 3: Git & CI/CD Pipeline Automation (Sprint 3 - MVP)
- **Primary Goal:** Automate developer workflows by connecting Git commits and Pull Requests directly to task statuses, and intercepting CI/CD failure logs.
- **Duration:** 2 weeks
- **Technical Scope:**
  1. **Flyway Migration (`V6__gitci_schema.sql`; historical ticket title used V3, now allocated to Board audit):**
     - Tables: `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures`.
  2. **Git & CI Service (`gitci-impl`):**
     - Webhook Controller: `POST /api/v1/gitci/webhook/github` (HMAC SHA-256 header validation) and `/gitlab`.
     - Parser: Extract task IDs from commit messages and branch names using regex `(T-\d{3,4})` or `(#T-\d{3,4})`.
     - Event Dispatch:
       - Commit linked -> Publish `GitCommitLinkedEvent`.
       - PR opened -> Publish `GitPrOpenedEvent`.
       - PR merged -> Publish `GitPrMergedEvent`.
       - Pipeline failed -> Store log snippet, publish `CiFailureDetectedEvent`.
  3. **Automated Status Progression (`board-impl/GitActivityEventListener`):**
     - On `GitCommitLinkedEvent`: If task is in `To Do`, transition automatically to `In Progress`.
     - On `GitPrOpenedEvent`: Transition task to `In Review`.
     - On `GitPrMergedEvent`: Transition task to `Done`.
  4. **Frontend Integration:**
     - Display Git branch badge, commit counts, and PR links directly on Kanban cards.
     - Display warning indicator if related CI run failed.
- **Verification Commands:**
  - Dispatch mock GitHub webhook push payload with `feat(board): T-010 add drag drop`; verify task `T-010` moves to `In Progress`.
  - Dispatch PR merge payload; verify task `T-010` moves to `Done`.

---

### 📌 Phase 4: AI Engine & In-Editor MCP Server (Sprint 4)
- **Primary Goal:** Deliver a unified Spring AI backend powering both in-app conversational assistant and external AI coding agent access via Model Context Protocol (MCP).
- **Duration:** 2 weeks
- **Technical Scope:**
  1. **Spring AI Configuration (`ai-impl`):**
     - Configure `ChatClient` with the provider selected by `AI_PROVIDER` (OpenAI, or Gemini through its OpenAI-compatible endpoint; see ARCHITECTURE.md 9.3); register a deterministic fallback `ChatModel` when no key is configured so CI and offline demos work.
     - Timeouts, Resilience4j retry + circuit breaker, `max-tokens` limits and request/latency/token metrics on every LLM call.
     - Structured prompt templates for Project Q&A, CI Failure Triage, and Task Decomposition.
  2. **Core AI Capabilities:**
     - **CI Failure Summarization (`summarizeCiFailure`):** Consumes `CiFailureDetectedEvent`, deduplicates by event ID and attempt, and requests the bounded, sanitized excerpt via the synchronous `CiFailureLogReadRequestedEvent`. It applies its own redaction and truncation before calling the LLM, generates a 3-bullet remediation summary, and publishes `CiFailureSummarizedEvent`.
     - **Task Breakdown (`proposeTaskBreakdown`):** Structured output (`TaskBreakdownProposal`) with 3–5 validated subtasks; a proposal only, never auto-created.
     - **Natural Language Q&A (`answerProjectQuery(userId, projectId, question)`):** Checks workspace membership first, then answers only from `BoardApi` data (grounded; task content is treated as data, not instructions).
     - **Deadline Risk Detection (`risk.deadline_flagged`):** Scans approaching due dates and flags slipping tasks.
  3. **Chat Gateway (`ChatGatewayController`):**
     - Per-user streaming STOMP chat: the client sends to `/app/chat` and replies reach only the caller on `/user/queue/chat` (never a shared `/topic`), with membership checks and per-user rate limits.
     - Actionable cards: AI suggested subtasks include a "Create Cards" button to batch-insert tasks.
  4. **MCP Server (`ai-impl`):**
     - Authenticated with personal access tokens (T-038); every tool is scoped to the caller's workspaces.
     - Transport: Spring AI 1.0.0 WebMVC SSE (`/sse` + `/mcp/message`).
     - Expose tools via `@Tool`:
       - `queryProject(projectId, question)`
       - `lookupCiFailure(pipelineId)`
       - `getMyTasks()` (caller resolved from the token)
     - Verified integration with Cursor and Claude Code.
  5. **Frontend Chat Panel (`frontend/src/components/ChatPanel.tsx`):**
     - Markdown rendering, code snippets, copy buttons, and interactive task creation cards.
- **Verification Commands:**
  - Send failing CI log; verify AI summary attaches to corresponding task card.
  - Connect Cursor/Claude Code to the `/sse` endpoint with a personal access token; execute `queryProject` successfully.

---

### 📌 Phase 5: Hardening, Observability & Cloud Deployment (Sprint 5)
- **Primary Goal:** Add real-time notification delivery, configure Prometheus/Grafana observability dashboards, run end-to-end multi-module tests, and deploy to Cloud infrastructure.
- **Duration:** 1.5 weeks
- **Technical Scope:**
  1. **Notification Module (`notification-impl`):**
     - Listen to domain events: `TaskCreatedEvent`, `TaskStatusChangedEvent`, `GitPrOpenedEvent`, `GitPrMergedEvent`, `CiFailureSummarizedEvent`, `RiskDeadlineFlaggedEvent` (deduplicated by `eventId`; the actor is not notified).
     - In-app notification store + real-time delivery to the recipient only on `/user/queue/notifications` (a guessable `/topic/notifications/{userId}` would leak notifications).
     - Frontend notification bell dropdown and unread counter badge.
  2. **Observability & Health:**
     - Spring Actuator metrics exported at `/actuator/prometheus`.
     - Grafana dashboard monitoring JVM memory, HTTP response latency (P95), DB connection pool, and Event Bus throughput.
  3. **Cloud Production Deployment:**
     - **Backend & Database:** Deploy single JAR/Docker image to Render, Railway, or Fly.io with managed PostgreSQL 17.
     - **Frontend:** Build production bundle (`npm run build`) and deploy to Cloudflare Pages with HTTPS and custom reverse proxy routing.
     - **Domain & SSL:** Configure Cloudflare CDN, DNS, and SSL certificates.
  4. **Academic Project Defense Package:**
     - Complete test suite (`./gradlew check`, integration tests with Testcontainers).
     - Technical documentation, architecture slides, demo video walkthrough.

---

### 📌 Phase 6: Core Usability & Production Parity (Sprint 6 - P0)

- **Primary Goal:** Complete everyday board workflows and let teams manage workspace access, MCP credentials, and GitHub webhook setup from the application.
- **Duration:** To be scheduled
- **Technical Scope:**
  1. **Board Labels & Filters (T-053):** Map the existing `task_tags` and task-label join table from `V2__board_schema.sql` to JPA entities. The migration names the join table `task_tag_mappings` (called `task_tag_links` in the ticket brief). Add board-scoped colored label CRUD and task attach/detach REST operations, STOMP updates, label chips, and filters for label, due date (overdue, today, this week), and unassigned cards.
  2. **Card Archive & Comment Management (T-054):** Soft-archive cards with `is_archived` and `archived_at`, preserve the audit trail, hide archived cards from the default Kanban view, and allow users to view and restore them from an archive drawer. Support comment edit and delete with author/admin checks and record `edited_at` on edits.
  3. **Workspace Search & My Tasks (T-055):** Add paginated cross-board search by `T-###`, title, or description with workspace membership enforcement. Provide a `Ctrl/Cmd+K` quick-search modal and a dedicated My Tasks page backed by a cross-board assigned-task query aligned with MCP `getMyTasks`.
  4. **Comment Notifications & Mentions (T-056):** Publish `TaskCommentedEvent` (`DevFlowEvent`) from `TaskCommentService` after commit, carrying validated workspace-member mention IDs. Deduplicate by `eventId` in `notification-impl` and notify the assignee and mentioned members, excluding the actor, in-app and through `/user/queue/notifications`. Add `@mention` autocomplete to the comment box.
  5. **Workspace Access & PAT Management (T-057):** Build UI for sending, viewing, and revoking pending invitations, listing members, changing roles, removing members, and transferring ownership. Support creating, copying at creation, and revoking Personal Access Tokens (PATs) for MCP. Verify the `auth-impl` API contracts during OpenSpec review. Role changes and member removal need contracts because the current checkout has no corresponding routes.
  6. **GitHub Webhook Onboarding (T-058):** Replace deployment-property-only setup with database-backed repository registration. Let workspace admins enter `owner/repo`, map it to a board, generate and rotate an encrypted per-repository webhook secret, and see the webhook URL, setup instructions, and latest delivery status/health. Full GitHub App installation is planned for the second phase of onboarding.

---

### 📌 Phase 7: Competitive SaaS & Dev Intelligence (Sprint 7–8 - P1)

- **Primary Goal:** Expand CI triage and developer notifications while giving teams the planning and task management tools they need to run work in DevFlow.
- **Duration:** To be scheduled
- **Technical Scope:**
  1. **CI Failure Clustering (T-059):** Group recurring CI failures by embedding similarity with `pgvector` and fall back to a normalized stack trace hash when embeddings or vector search are unavailable. Use the next free migration for schema changes and show related failures in the UI.
  2. **AI Suggested Fixes & Card Checklists (T-060):** Show AI fix suggestions with a one-click handoff to the MCP fix flow. Let users review AI-generated checklist items before adding them to a card.
  3. **PR Review & CI Checks (T-061):** Show review state and individual CI check results for linked pull requests in the task detail modal, with links to the provider for more detail.
  4. **Email Notifications & Digest (T-062):** Send workspace notifications through Resend or Brevo SMTP. Let users configure notification preferences and choose digest delivery.
  5. **Chat Webhook Alerts (T-063):** Let workspace admins configure Slack, Discord, and Teams destinations for CI, PR, and deadline-risk alerts. Protect webhook credentials and retry transient delivery failures.
  6. **Workspace Settings & Security Audit (T-064):** Build a workspace settings page and let authorized users view, filter, and export security audit events.
  7. **Subtasks, Checklists & Watchers (T-065):** Track checklist and subtask completion on cards. Let workspace members subscribe to and unsubscribe from card updates.
  8. **Task Dependencies & Estimation (T-066):** Link cards with `blocks` and `blocked by` relationships, reject dependency cycles, and support issue type and story points.
  9. **Task Attachments (T-067):** Upload and view file and image attachments using Cloudflare R2 in production and MinIO locally. Check task access for uploads and downloads and enforce file limits.
  10. **List View, Saved Filters & Bulk Actions (T-068):** Add a list/table view and saved filters. Let users apply changes to selected cards and undo supported bulk actions.
  11. **Backlog, Sprints & Reporting (T-069):** Plan sprints from the backlog and report sprint progress and workload by assignee.

---

### 📌 Phase 8: Scale, Automation & Polish (Sprint 9–10 - P2)

- **Primary Goal:** Expand Git and CI integrations, strengthen account security, and improve board automation and everyday usability.
- **Duration:** To be scheduled
- **Technical Scope:**
  1. **GitHub App & AI Draft PR Preview (T-070):** Add the GitHub App installation and repository selection flow to extend Phase 6 onboarding. Let users opt in to preview an AI-generated draft pull request and review it before submission.
  2. **GitLab/Bitbucket CI & Public Integrations (T-071):** Extend CI event processing to GitLab and Bitbucket, add outbound webhooks, and document public REST API authentication, endpoints, and errors.
  3. **MFA & Session Management (T-072):** Add TOTP enrollment and verification and let users list and revoke active sessions.
  4. **AI Summaries & Board Generation (T-073):** Summarize cards and comment threads and let users review a proposed board generated from a prompt before creating it.
  5. **Timeline, Calendar & WIP Limits (T-074):** Show scheduled tasks in Gantt and calendar views and let teams set work-in-progress limits per column.
  6. **Board Automation, Templates & Recurrence (T-075):** Add Butler-lite trigger/action rules, reusable task templates, and scheduled creation of recurring tasks.
  7. **Custom Fields & Board Export (T-076):** Support lightweight custom task fields and export board data in CSV and PDF.
  8. **Frontend UX Polish (T-077):** Add Vietnamese and English localization, keyboard shortcuts, realtime presence for board collaborators, and reactions.

**Non-Goals for Phases 7 and 8.** Direct Trello/Jira import, board-level permissions and guest links, a Jira-style custom workflow engine, a marketplace and Power-Ups, enterprise SSO/SAML, native mobile apps, and offline support.

---

## 3. Sprint Matrix & Team Allocation

| Sprint | Timeline | Module Focus | Primary Deliverables | Primary Owner |
|---|---|---|---|---|
| **Sprint 1** | Weeks 1–2 | `auth`, `common` | Flyway V1, Spring Security JWT, Login/Register UI | Member A (Backend) & Member B (Frontend) |
| **Sprint 2** | Weeks 3–5 | `board`, `common` | Board/Task CRUD, Drag-and-Drop, WebSocket Sync | Member A (Board Engine) & Member B (Kanban UI) |
| **Sprint 3** | Weeks 6–7 | `gitci`, `board` | Webhook Parser, Auto-move cards, CI log ingest | Member A (Webhook & Events) & Member B (Git Badges) |
| **Sprint 4** | Weeks 8–9 | `ai`, `common` | Spring AI, CI Summarizer, Chat UI, MCP Server | Member A (Spring AI/MCP) & Member B (Chat Drawer) |
| **Sprint 5** | Weeks 10–11 | `notification`, `infra` | In-app Alerts, Prometheus/Grafana, Cloud Release | Joint Team |
| **Sprint 6** | To be scheduled | `board`, `common`, `notification`, `auth`, `gitci`, `frontend` | P0 board workflows, workspace access and PAT UI, self-serve GitHub webhooks | Xuan Le (T-053–T-055) & Tien Lam (T-056–T-058) |
| **Sprint 7–8** | To be scheduled | `infra`, `gitci`, `ai`, `notification`, `auth`, `board`, `common`, `frontend` | CI triage, notifications, workspace audit, task management, list view, sprint planning and reporting | Tien Lam (T-059–T-064, ~23d) & Xuan Le (T-065–T-069, ~24d) |
| **Sprint 9–10** | To be scheduled | `gitci`, `ai`, `auth`, `board`, `common`, `frontend`, `docs` | Git provider integrations, MFA, AI planning, board automation and views, exports and UX polish | Tien Lam (T-070–T-073, ~18d) & Xuan Le (T-074–T-077, ~18d) |

---

## 4. Master Ticket Catalog (Trello Backlog Seed)

All work must be tracked with tickets using the format `T-XXX` and mapped to GitHub feature branches `feature/T-XXX-<description>`.

### Phase 1: Foundation & Identity
- `T-000`: System Database Architecture, ERD Specification & Inter-Module Data Boundaries (`docs/DATABASE_DESIGN.md`)
- `T-001`: Setup Flyway Database Migration & Base Schema (`V1__init_schema.sql`)
- `T-002`: Implement JPA Entities for User, Workspace, WorkspaceMember with Repositories
- `T-003`: Configure Stateless JWT Authentication, Token Provider & SecurityFilterChain
- `T-004`: Implement Core Auth REST Endpoints (`/login`, `/me`, `/workspaces`, `AuthApi`, RFC 7807 ProblemDetail, Rate Limiting)
- `T-004A`: Implement Registration Workflow & Email Verification (`verification_tokens` table, Async Email Service, `/register`, `/verify-email`, `/resend-verification`)
- `T-004B`: Implement Registration Anti-Abuse & Bot Protection (Cloudflare Turnstile verification, disposable email filter, DNS MX check)
- `T-005`: Harden Frontend AuthProvider (Session Expiry UX, Shared ProblemDetail Parser, Return-To Redirect)
- `T-006`: Build Responsive LoginPage, RegisterPage (Turnstile), EmailVerificationPage & Workspace Selection UI
- `T-007`: Implement Workspace Creation & Member Invitation (`POST /workspaces`, `/workspaces/{id}/invitations`)
- `T-008`: Implement Forgot Password & Password Reset Flow (email token, Turnstile, session revocation)
- `T-009`: Implement Account Deletion (GDPR right to erasure) with cross-module cleanup via `user.account_deleted`

### Phase 2: Core Kanban Board
- `T-010`: Setup Flyway Migration for Board Schema (`V2__board_schema.sql`)
- `T-011`: Implement Entities & Repositories for Board, Column, Task, and Comment
- `T-012`: Implement REST Endpoints for Board and Column CRUD with Permission Checks
- `T-013`: Implement REST Endpoints for Task CRUD & Reorder / Move Operations
- `T-014`: Implement Event Publisher for `TaskCreatedEvent` & `TaskStatusChangedEvent`
- `T-015`: Configure WebSocket STOMP Broadcaster for Board State Synchronization
- `T-016`: Refactor Frontend BoardPage with Drag-and-Drop Column & Card Interactions
- `T-017`: Build Task Detail Modal (Markdown description, priority, assignee, due date)
- `T-018`: Implement Frontend STOMP Client Hook for Multi-Client Real-Time Board Sync

### Phase 3: Git & CI Integration
- `T-020`: Setup Flyway Migration for Git & CI Schema (`V6__gitci_schema.sql`; V3 in the original ticket title is historical)
- `T-021`: Implement Webhook Ingestion Controller with HMAC SHA-256 Signature Validation
- `T-022`: Build Regex Parser to Link Git Commits & Branch Names to Task IDs
- `T-023`: Implement Domain Event Publishing (`git.commit_linked`, `git.pr_opened`, `git.pr_merged`)
- `T-024`: Implement `GitActivityEventListener` in `board-impl` to Auto-Transition Task Columns
- `T-025`: Implement CI Failure Webhook Receiver and Publish `CiFailureDetectedEvent`
- `T-026`: Render Git Badges, Commit Links, and CI Status Indicators on Frontend Task Cards

### Phase 4: AI Engine & In-Editor MCP Server
- `T-030`: Configure Spring AI ChatClient (OpenAI + Deterministic Fallback ChatModel) with Resilience & Metrics
- `T-031`: Implement CI Failure Log Summarizer and Publish `CiFailureSummarizedEvent`
- `T-032`: Implement AI Task Breakdown Proposal (`proposeTaskBreakdown`)
- `T-033`: Implement Grounded Project Q&A (`answerProjectQuery`) with Membership Checks
- `T-034`: Implement Per-User Streaming ChatGatewayController over STOMP
- `T-035`: Configure Authenticated Spring AI MCP Server Exposing `@Tool` Functions
- `T-036`: Build Frontend ChatPanel with Streaming Responses & 1-Click Task Creation
- `T-037`: Implement Deadline Risk Detection and Publish `risk.deadline_flagged`
- `T-038`: Implement Personal Access Tokens for MCP Clients

### Phase 5: Hardening, Observability & Cloud Deployment
- `T-040A`: Implement Notification Service (Event Consumers, Persistence, Per-User Realtime Delivery)
- `T-040B`: Build Frontend NotificationBell & In-App Notification Dropdown
- `T-041`: Author Multi-Module Integration Test Suite Validating In-Process Event Bus
- `T-042`: Build Provisioned Grafana Dashboard for JVM, DB Pool, and HTTP Metrics
- `T-043`: Deploy Backend & PostgreSQL to PaaS (Render/Railway) with Production Configuration
- `T-044`: Deploy Frontend to Cloudflare Pages with Custom Domain, API Routing & SSL
- `T-045`: Compile Course Final Defense Deliverables (Demo Video, Architecture Slides, DoD Report)

### Phase 6: Core Usability & Production Parity (P0)

- `T-053`: Implement Board Labels/Tags (`task_tags`) & Advanced Board Filters. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Branch `feature/T-053-board-labels-and-filters`, OpenSpec `t-053-board-labels-and-filters`. [Trello](https://trello.com/c/BdGbgVeQ/72-t-053-implement-board-labels-tags-tasktags-advanced-board-filters)
- `T-054`: Implement Card Archive/Restore & Comment Edit/Delete. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Branch `feature/T-054-card-archive-and-comment-edit-delete`, OpenSpec `t-054-card-archive-and-comment-edit-delete`. [Trello](https://trello.com/c/BYKbBO2M/73-t-054-implement-card-archive-restore-comment-edit-delete)
- `T-055`: Implement Workspace Global Search & My Tasks View. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Branch `feature/T-055-workspace-search-and-my-tasks`, OpenSpec `t-055-workspace-search-and-my-tasks`. [Trello](https://trello.com/c/GJbXthny/74-t-055-implement-workspace-global-search-my-tasks-view)
- `T-056`: Implement Comment Notifications & `@mention` Support. Tien Lam (@tienlam15), `common`, `board-impl`, `notification-impl`, `frontend`. Branch `feature/T-056-comment-notifications-and-mentions`, OpenSpec `t-056-comment-notifications-and-mentions`. [Trello](https://trello.com/c/ctujkJPV/75-t-056-implement-comment-notifications-mention-support)
- `T-057`: Build Workspace Member/Invitation & Personal Access Token (PAT) Management UI. Tien Lam (@tienlam15), `frontend` and `auth-impl` endpoint verification. Branch `feature/T-057-workspace-members-and-pat-ui`, OpenSpec `t-057-workspace-members-and-pat-ui`. [Trello](https://trello.com/c/ukEqGV45/76-t-057-build-workspace-member-invitation-personal-access-token-pat-management-ui)
- `T-058`: Build GitHub Repository Connection & Webhook Onboarding UI (Phase 1 Self-Serve). Tien Lam (@tienlam15), `gitci-api`, `gitci-impl`, `frontend`. Branch `feature/T-058-github-repo-onboarding-ui`, OpenSpec `t-058-github-repo-onboarding-ui`. [Trello](https://trello.com/c/YPdG2pDb/77-t-058-build-github-repository-connection-webhook-onboarding-ui-phase-1-self-serve)

---

### Phase 7: Competitive SaaS & Dev Intelligence (P1)

- `T-059`: Implement CI Failure Clustering (`pgvector` + Stacktrace Hash Fallback). Tien Lam (@tienlam15), `infra`, `gitci`, `ai`, `frontend`. Effort L (5d). Branch `feature/T-059-ci-failure-clustering`, OpenSpec `t-059-ci-failure-clustering`. [Trello](https://trello.com/c/jCCpHxv2/84-t-059-implement-ci-failure-clustering-pgvector-stacktrace-hash-fallback)
- `T-060`: Build AI Suggested Fix UI, 1-Click MCP Fix Flow & AI Card Checklist. Tien Lam (@tienlam15), `ai`, `frontend`. Effort M (4d). Branch `feature/T-060-ai-suggested-fix-and-card-checklist`, OpenSpec `t-060-ai-suggested-fix-and-card-checklist`. [Trello](https://trello.com/c/49s97CyY/85-t-060-build-ai-suggested-fix-ui-1-click-mcp-fix-flow-ai-card-checklist)
- `T-061`: Add PR Review & CI Checks Detail Panel in Task Detail Modal. Tien Lam (@tienlam15), `gitci`, `frontend`. Effort M (3d). Branch `feature/T-061-pr-review-ci-checks-panel`, OpenSpec `t-061-pr-review-ci-checks-panel`. [Trello](https://trello.com/c/6Jdem5C3/86-t-061-add-pr-review-ci-checks-detail-panel-in-task-detail-modal)
- `T-062`: Implement Email Notifications (SMTP Resend/Brevo) & Notification Preferences / Digest. Tien Lam (@tienlam15), `notification`, `frontend`. Effort L (5d). Branch `feature/T-062-email-notifications-and-preferences`, OpenSpec `t-062-email-notifications-and-preferences`. [Trello](https://trello.com/c/8szjbcjJ/89-t-062-implement-email-notifications-smtp-resend-brevo-notification-preferences-digest)
- `T-063`: Add Slack / Discord / Teams Webhook Alerts for CI, PR & Deadline Risk. Tien Lam (@tienlam15), `notification`, `gitci`, `frontend`. Effort M (3d). Branch `feature/T-063-chat-webhook-alerts`, OpenSpec `t-063-chat-webhook-alerts`. [Trello](https://trello.com/c/zQr3POsZ/90-t-063-add-slack-discord-teams-webhook-alerts-for-ci-pr-deadline-risk)
- `T-064`: Build Workspace Settings & Security Audit Log Viewer / Export UI. Tien Lam (@tienlam15), `auth`, `board-api`, `frontend`. Effort M (3d). Branch `feature/T-064-workspace-settings-and-audit-log-ui`, OpenSpec `t-064-workspace-settings-and-audit-log-ui`. [Trello](https://trello.com/c/SV1gebF6/91-t-064-build-workspace-settings-security-audit-log-viewer-export-ui)
- `T-065`: Implement Task Subtasks / Checklist & Watcher Subscriptions. Xuan Le (@xuanle2), `board`, `common`, `frontend`. Effort L (5d). Branch `feature/T-065-subtasks-checklist-and-watchers`, OpenSpec `t-065-subtasks-checklist-and-watchers`. [Trello](https://trello.com/c/4HezCWI2/92-t-065-implement-task-subtasks-checklist-watcher-subscriptions)
- `T-066`: Implement Task Dependencies (`blocks`/`blocked by` + Cycle Detection) & Issue Type / Story Points. Xuan Le (@xuanle2), `board`, `frontend`. Effort M (4d). Branch `feature/T-066-task-dependencies-and-estimation`, OpenSpec `t-066-task-dependencies-and-estimation`. [Trello](https://trello.com/c/TxFBh2wo/93-t-066-implement-task-dependencies-blocks-blocked-by-issue-type-story-points)
- `T-067`: Implement Task File/Image Attachments (Cloudflare R2 + MinIO Local). Xuan Le (@xuanle2), `board`, `infra`, `frontend`. Effort L (5d). Branch `feature/T-067-task-attachments-object-storage`, OpenSpec `t-067-task-attachments-object-storage`. [Trello](https://trello.com/c/CObUx3FY/94-t-067-implement-task-file-image-attachments-cloudflare-r2-minio-local)
- `T-068`: Build List/Table View, Saved Filters, Bulk Actions & Undo. Xuan Le (@xuanle2), `board`, `frontend`. Effort L (5d). Branch `feature/T-068-list-view-saved-filters-bulk-undo`, OpenSpec `t-068-list-view-saved-filters-bulk-undo`. [Trello](https://trello.com/c/e1xiZiGG/95-t-068-build-list-table-view-saved-filters-bulk-actions-undo)
- `T-069`: Implement Backlog, Sprint Planning & Advanced Progress/Workload Reports. Xuan Le (@xuanle2), `board`, `frontend`. Effort L (5d). Branch `feature/T-069-backlog-sprints-and-advanced-reports`, OpenSpec `t-069-backlog-sprints-and-advanced-reports`. [Trello](https://trello.com/c/8RNulbvL/96-t-069-implement-backlog-sprint-planning-advanced-progress-workload-reports)

### Phase 8: Scale, Automation & Polish (P2)

- `T-070`: Implement GitHub App Installation Flow (Phase 2) & Opt-In AI Draft PR Preview. Tien Lam (@tienlam15), `gitci`, `ai`, `frontend`. Effort L (6d). Branch `feature/T-070-github-app-and-ai-draft-pr`, OpenSpec `t-070-github-app-and-ai-draft-pr`. [Trello](https://trello.com/c/wcpUPq1o/80-t-070-implement-github-app-installation-flow-phase-2-opt-in-ai-draft-pr-preview)
- `T-071`: Extend GitLab/Bitbucket CI Support & Outbound Webhooks / Public REST API Docs. Tien Lam (@tienlam15), `gitci`, `common`, `docs`. Effort L (5d). Branch `feature/T-071-gitlab-bitbucket-and-outbound-webhooks`, OpenSpec `t-071-gitlab-bitbucket-and-outbound-webhooks`. [Trello](https://trello.com/c/5EEBUXDn/87-t-071-extend-gitlab-bitbucket-ci-support-outbound-webhooks-public-rest-api-docs)
- `T-072`: Implement 2FA / MFA (TOTP) & Active Session Management. Tien Lam (@tienlam15), `auth`, `frontend`. Effort M (4d). Branch `feature/T-072-mfa-and-session-management`, OpenSpec `t-072-mfa-and-session-management`. [Trello](https://trello.com/c/IFFSQCcd/83-t-072-implement-2fa-mfa-totp-active-session-management)
- `T-073`: Build AI Card/Comment Summarizer & AI Board Generator from Prompt. Tien Lam (@tienlam15), `ai`, `board-api`, `frontend`. Effort M (3d). Branch `feature/T-073-ai-summarizer-and-board-generator`, OpenSpec `t-073-ai-summarizer-and-board-generator`. [Trello](https://trello.com/c/dWcJRSiY/79-t-073-build-ai-card-comment-summarizer-ai-board-generator-from-prompt)
- `T-074`: Build Timeline (Gantt), Calendar View & Column WIP Limits. Xuan Le (@xuanle2), `board`, `frontend`. Effort L (5d). Branch `feature/T-074-timeline-calendar-and-wip-limits`, OpenSpec `t-074-timeline-calendar-and-wip-limits`. [Trello](https://trello.com/c/RMk2fjJS/81-t-074-build-timeline-gantt-calendar-view-column-wip-limits)
- `T-075`: Implement Board Automation Rules (Butler-lite), Task Templates & Recurring Tasks. Xuan Le (@xuanle2), `board`, `frontend`. Effort L (6d). Branch `feature/T-075-board-automation-and-templates`, OpenSpec `t-075-board-automation-and-templates`. [Trello](https://trello.com/c/4cVNRAjv/82-t-075-implement-board-automation-rules-butler-lite-task-templates-recurring-tasks)
- `T-076`: Implement Lightweight Custom Fields & CSV/PDF Board Export. Xuan Le (@xuanle2), `board`, `frontend`. Effort M (3d). Branch `feature/T-076-custom-fields-and-export`, OpenSpec `t-076-custom-fields-and-export`. [Trello](https://trello.com/c/JmRwG3po/88-t-076-implement-lightweight-custom-fields-csv-pdf-board-export)
- `T-077`: Frontend UX Polish — i18n (VI/EN), Keyboard Shortcuts, Realtime Presence & Reactions. Xuan Le (@xuanle2), `board`, `frontend`. Effort M (4d). Branch `feature/T-077-ux-polish-i18n-shortcuts-presence`, OpenSpec `t-077-ux-polish-i18n-shortcuts-presence`. [Trello](https://trello.com/c/tYLoOAOG/78-t-077-frontend-ux-polish-i18n-vi-en-keyboard-shortcuts-realtime-presence-reactions)

---

## 5. Definition of Done (DoD) & Quality Gates

A ticket is considered **Done** (eligible to move to `Done` column and merge to `develop`) only when:

1. **Zero Boundary Violations:** `./gradlew :verifyModuleBoundaries` passes with 0 violations.
2. **Automated Test Coverage:**
   - Unit tests written for all new business logic methods in `-impl`.
   - Integration tests written for REST controllers and Event Listeners.
   - Root `./gradlew check` passes completely.
3. **Frontend Validation:** `npm run build` (`tsc -b && vite build`) and `npm run lint` pass with 0 errors and 0 warnings.
4. **Clean Code Standards:** Conforms to `.agents/rules/coding-conventions.md`.
5. **Gitflow Discipline:** Branch named `feature/T-XXX-...`, Conventional Commits followed, squash-merged into `develop`.
