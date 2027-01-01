# System Database Architecture & ERD Specification — DevFlow

> **Project:** DevFlow — Intelligent Developer Coordination Platform for Software Teams  
> **Course:** Service-Oriented Program Design  
> **Architecture:** Modular Monolith (Java 21, Spring Boot 3.4.5, PostgreSQL 17)  
> **Schema Baseline:** Flyway `V1`–`V24` (35 tables across 5 modules)
> **Cross-Reference:** [docs/DATABASE_DESIGN_VI.md](DATABASE_DESIGN_VI.md) (Vietnamese version) | [docs/ARCHITECTURE.md](ARCHITECTURE.md)

---

## 1. Architectural Overview & Service-Oriented Principles

### 1.1. Context & Design Objectives
**DevFlow** integrates 5 core functional domains:
1. **Auth & Identity:** Manages user credentials, authentication sessions, project workspaces, and role-based access control (RBAC).
2. **Board & Task Management:** Manages visual Kanban workflows, progress columns, tasks, comments, and tagging taxonomy.
3. **Git & CI/CD Integration:** Tracks version control systems (GitHub/GitLab), commits, pull requests, webhook events, and CI/CD pipeline failure logs.
4. **AI Engine:** Contextual assistant providing automated root-cause failure analysis, sprint risk assessments, and interactive developer queries.
5. **Notification:** Real-time in-app notification pipeline (supporting WebSocket push and REST query history).

To optimize operational overhead and maintain lean infrastructure during the MVP phase, DevFlow runs on a single shared **PostgreSQL 17** database. However, in terms of logical data modeling, DevFlow strictly enforces the **Logical Database-per-Module** pattern:
- Every business module exclusively owns its tables.
- Cross-module physical foreign keys (`FOREIGN KEY ... REFERENCES`) are forbidden by default (with one explicit GDPR cascade exception in `V11`: `notifications.recipient_id` references `users(id) ON DELETE CASCADE`).
- All other inter-module relationships are normalized into **Soft References via UUID** coupled with **Public API Interfaces** and **Domain Event Bus** for data synchronization.

---

### 1.2. In-Depth Analysis: Hard Foreign Keys vs Soft Reference UUIDs

In traditional monolith applications, engineers often rely on database-level hard foreign keys for all entity associations. From a **Service-Oriented Architecture (SOA)** perspective, this introduces tight database coupling, preventing any future extraction into independent microservices.

```
[Server 1 — PostgreSQL Instance A]          [Server 2 — PostgreSQL Instance B]
        Module Auth                                  Module Board
       ┌───────────┐                                ┌───────────┐
       │   users   │                                │   tasks   │
       │ (id: u1)  │ < - - - - - - - - - - - - - -  │(assignee) │
       └───────────┘         IMPOSSIBLE!            └───────────┘
                 RDBMS CANNOT ENFORCE FOREIGN KEYS
                   ACROSS NETWORKS (HTTP / RPC)
```

#### A. Under the Hood of the RDBMS Engine:
1. **Data Insertion / Updates (`INSERT / UPDATE` on Child Table):**
   - **Soft Reference (`UUID`):** PostgreSQL writes 16 bytes directly into the table data page and updates the index. Execution completes in microseconds with zero dependency on the parent table.
   - **Hard Foreign Key (`REFERENCES`):** The RDBMS engine suspends the write operation, triggers an internal index lookup on the parent table, and acquires a **Shared Lock (`FOR KEY SHARE`)** on the parent row. Under high concurrency, this creates lock contention and degrades write throughput.
2. **Parent Record Deletion / Modification (`DELETE / UPDATE`):**
   - **Soft Reference:** The parent row is deleted immediately. Child tables experience zero locking and zero index scans.
   - **Hard Foreign Key (`CASCADE / RESTRICT`):** The engine scans the child table. Under `CASCADE`, extensive `Row-Exclusive Locks` are acquired on child rows, creating severe **Deadlock Risks** when multiple developers are modifying board tasks concurrently.
3. **Encapsulation Breakdown with ORMs (Hibernate / JPA):**
   - Physical foreign keys encourage developers to define `@ManyToOne private UserEntity assignee;` inside `TaskEntity`.
   - Consequence: The Board module can directly access `task.getAssignee().getPasswordHash()`, violating data encapsulation and security boundaries.

---

### 1.3. Foreign Key Strategy Matrix

| Criteria | Soft Reference (UUID) | Hard Foreign Key (`REFERENCES`) |
|---|---|---|
| **Nature** | **Passive Data (16-byte value)** | **Active Constraint Enforcement + Internal Locks** |
| **Storage Overhead** | 16 bytes (UUID) | 16 bytes (UUID) + `pg_constraint` catalog entry |
| **Write Performance** | Maximum; independent writes | Slower; requires parent lookup + `FOR KEY SHARE` |
| **Deadlock Risk** | None; transactions are decoupled | High under concurrent write workloads |
| **Microservice Readiness**| 100% extractable to a separate database | Impossible without rewriting schema and application logic |
| **DevFlow Application** | **Inter-module relationships** | **Intra-module relationships (internal only)** |
| **Integrity Mechanism** | **Public API + Domain Events (Eventual Consistency)** | **RDBMS ACID Engine** |

---

## 2. System Entity-Relationship Diagram (ERD)

The complete DevFlow platform comprises **35 tables** (`V1`–`V24`) distributed across the 5 modules (Auth: 10, Board: 10, Git & CI: 11, AI: 3, Notification: 1):

### 2.1. High-Level Domain Boundary Diagram

The diagram below highlights module data ownership, intra-module hard FKs, and cross-module soft UUID reference links:

```mermaid
graph TD
    subgraph AuthDomain["1. Auth Module (10 tables)"]
        USERS["users"]
        WORKSPACES["workspaces"]
        MEMBERS["workspace_members"]
        VTOKENS["verification_tokens"]
        INVITES["workspace_invitations"]
        PATS["personal_access_tokens"]
        UIDS["user_identities"]
        UEMAILS["user_identity_emails"]
        OFLOWS["oauth_flows"]
        OMCOMP["oauth_mobile_completions"]
        DEL_AUDIT["account_deletion_audit"]
    end

    subgraph BoardDomain["2. Board Module (10 tables)"]
        BOARDS["boards"]
        COLUMNS["columns"]
        TASKS["tasks"]
        COMMENTS["task_comments"]
        TAGS["task_tags"]
        TAG_MAPS["task_tag_mappings"]
        BOARD_AUDIT["board_audit_events"]
        CLEANUP_JOBS["board_account_cleanup_jobs"]
        KEY_COUNTERS["board_task_key_counters"]
        GIT_RECEIPTS["board_git_event_receipts"]
    end

    subgraph GitCiDomain["3. Git & CI Module (12 tables)"]
        REPOS["repositories"]
        COMMITS["git_commits"]
        PRS["pull_requests"]
        PIPELINES["ci_pipelines"]
        FAILURES["ci_failures"]
        WH_RECEIPTS["github_webhook_receipts"]
        COMMIT_LINKS["git_commit_task_links"]
        PR_LINKS["git_pull_request_task_links"]
        GIT_OUTBOX["git_domain_event_outbox"]
        CI_LOG_JOBS["ci_log_fetch_jobs"]
        CI_OUTBOX["ci_failure_event_outbox"]
        CI_RESOLUTIONS["ci_failure_resolutions"]
    end

    subgraph AiDomain["4. AI Engine (3 tables)"]
        AI_CI["ai_ci_summaries"]
        AI_COMP["ai_task_completions"]
        AI_RISK["ai_deadline_risk_flags"]
    end

    subgraph NotifDomain["5. Notification Module (1 table)"]
        NOTIFS["notifications"]
    end

    %% Auth Internal Hard FKs
    WORKSPACES -->|"Hard FK: owner_id"| USERS
    MEMBERS -->|"Hard FK: workspace_id"| WORKSPACES
    MEMBERS -->|"Hard FK: user_id"| USERS
    VTOKENS -->|"Hard FK: user_id"| USERS
    INVITES -->|"Hard FK: workspace_id"| WORKSPACES
    PATS -->|"Hard FK: user_id"| USERS
    UIDS -->|"Hard FK: user_id"| USERS
    UEMAILS -->|"Hard FK: identity_id"| UIDS
    OFLOWS -->|"Hard FK: user_id"| USERS

    %% Board Internal Hard FKs
    COLUMNS -->|"Hard FK: board_id"| BOARDS
    TASKS -->|"Hard FK: column_id"| COLUMNS
    COMMENTS -->|"Hard FK: task_id"| TASKS
    TAGS -->|"Hard FK: board_id"| BOARDS
    TAG_MAPS -->|"Hard FK: task_id"| TASKS
    TAG_MAPS -->|"Hard FK: tag_id"| TAGS
    GIT_RECEIPTS -->|"Hard FK: task_id"| TASKS

    %% Git & CI Internal Hard FKs
    COMMITS -->|"Hard FK: repository_id"| REPOS
    PRS -->|"Hard FK: repository_id"| REPOS
    PIPELINES -->|"Hard FK: repository_id"| REPOS
    FAILURES -->|"Hard FK: pipeline_id"| PIPELINES
    WH_RECEIPTS -->|"Hard FK: repository_id"| REPOS
    COMMIT_LINKS -->|"Hard FK: commit_id"| COMMITS
    PR_LINKS -->|"Hard FK: pull_request_id"| PRS
    GIT_OUTBOX -->|"Hard FK: repository_id"| REPOS
    CI_LOG_JOBS -->|"Hard FK: pipeline_id, failure_id"| FAILURES
    CI_OUTBOX -->|"Hard FK: pipeline_id, failure_id"| FAILURES

    %% Cross-module References
    BOARDS -.->|"Soft Ref: workspace_id"| WORKSPACES
    TASKS -.->|"Soft Ref: assignee_id"| USERS
    COMMENTS -.->|"Soft Ref: author_id"| USERS
    REPOS -.->|"Soft Ref: workspace_id"| WORKSPACES
    COMMIT_LINKS -.->|"Soft Ref: task_id"| TASKS
    PR_LINKS -.->|"Soft Ref: task_id"| TASKS
    FAILURES -.->|"Soft Ref: related_task_id"| TASKS
    AI_CI -.->|"Soft Ref: workspace_id"| WORKSPACES
    AI_COMP -.->|"Soft Ref: task_id"| TASKS
    AI_RISK -.->|"Soft Ref: task_id"| TASKS
    NOTIFS -->|"FK CASCADE (V11): recipient_id"| USERS
    NOTIFS -.->|"Soft Ref: workspace_id"| WORKSPACES
```

---

### 2.2. Detailed Schema & Attributes (Mermaid Code)
The complete Mermaid ERD source code with all attributes, data types, indexes, and constraints is maintained at:  
👉 **[docs/diagrams/database-erd.mmd](diagrams/database-erd.mmd)**

---

## 3. Comprehensive Data Dictionary (Tables Across 5 Modules)

### 3.1. Module 1: Auth & Identity (`auth`)

#### Table `users`
Stores user accounts, credentials, and profile information.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Unique user identifier |
| `email` | `VARCHAR(255)` | UK, NOT NULL | Unique login email (`uq_users_email`) |
| `password_hash`| `VARCHAR(255)` | NULL | BCrypt hashed password (`$2a$10$...`). NULL for accounts created through GitHub until the owner sets a password with forgot-password; password login then fails with the generic error *(V21, T-049)* |
| `full_name` | `VARCHAR(255)` | NOT NULL | User's full display name |
| `avatar_url` | `VARCHAR(512)` | NULL | Avatar URL hosted on CDN or Gravatar |
| `status` | `VARCHAR(32)` | NOT NULL, DEFAULT `'PENDING_VERIFICATION'` | Account lifecycle: `PENDING_VERIFICATION`, `ACTIVE` (`ck_users_status`). Only `ACTIVE` accounts can log in. *(V7, T-004A)* |
| `email_verified_at` | `TIMESTAMPTZ` | NULL | When the email address was confirmed *(V7, T-004A)* |
| `password_changed_at` | `TIMESTAMPTZ` | NULL | Last password change (reset), informational *(V10, T-008)* |
| `token_version` | `INTEGER` | NOT NULL, DEFAULT `0`, CHECK `>= 0` | Embedded in every access and refresh JWT (claim `tv`); a password reset increments it, so every earlier token is rejected regardless of issue time (`ck_users_token_version`, *V10, T-008*) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Account creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last profile update timestamp |

- **Indexes:** `idx_users_email` on `(email)` (B-Tree, fast login lookup); `idx_users_status_created_at` on `(status, created_at)` (purge of abandoned sign-ups).
- **Migration note:** accounts that existed before V7 were backfilled as `ACTIVE`.

---

#### Table `refresh_tokens` (Auth, V45)

Only signed refresh JWT identifiers are stored. Each successful sign-in starts a separate family.

| Column | PostgreSQL type | Constraint and purpose |
|---|---|---|
| `id` | UUID | Primary key, JWT `jti` |
| `family_id` | UUID | Required, indexed, equal to the root identifier even after root expiry |
| `user_id` | UUID | Required, indexed FK to `users(id)` with `ON DELETE CASCADE` |
| `expires_at` | TIMESTAMPTZ | Required, indexed, matches JWT `exp` at second precision |
| `used_at` | TIMESTAMPTZ | Nullable first use, starts the retry grace window |
| `revoked_at` | TIMESTAMPTZ | Nullable family revocation time |
| `created_at` | TIMESTAMPTZ | Required, defaults to `now()` |

Rotation and revocation lock the owner before reading family state. The daily purge removes expired rows and retains used, unexpired rows for replay detection.

#### Table `verification_tokens` *(V7, V10, V21)*
Single-use, expiring tokens delivered by email. Only the SHA-256 digest is stored; the raw token exists solely in the emailed link.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Token record ID |
| `user_id` | `UUID` | FK, NOT NULL | Internal FK referencing `users(id)` ON DELETE CASCADE |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | Hex SHA-256 of the 256-bit raw token; for `OAUTH_HANDOFF`, SHA-256 of `code + "." + binding`, so the code only works with the browser's handoff cookie (`uq_verification_tokens_hash`) |
| `type` | `VARCHAR(32)` | NOT NULL | Purpose: `EMAIL_VERIFICATION` (TTL 24h), `PASSWORD_RESET` (TTL 30 min, *T-008*), `OAUTH_HANDOFF` (TTL 60 s, the single-use code the SPA trades for JWTs after GitHub sign-in) or `OAUTH_REAUTH` (TTL 5 min, the GitHub re-authentication grant for account deletion) (*T-049*) (`ck_verification_tokens_type`). Issuing an email token invalidates the user's unused tokens of the same type |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Expiry (default TTL 24h) |
| `used_at` | `TIMESTAMPTZ` | NULL | Set when consumed or superseded by a resend; non-null tokens are rejected |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Issue timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last modification timestamp |

- **Indexes:** `idx_verification_tokens_user_type` on `(user_id, type)`; `idx_verification_tokens_expires_at` on `(expires_at)`; `uq_verification_tokens_open_password_reset` partial UNIQUE on `(user_id) WHERE type = 'PASSWORD_RESET' AND used_at IS NULL` (at most one usable reset link per user; issuance also locks the user row, *T-008*).
- **Retention:** a nightly job deletes tokens expired/used more than 7 days ago, and `PENDING_VERIFICATION` accounts older than 7 days (tokens cascade).

---

#### Table `workspaces`
Project spaces and organizational boundaries.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Unique workspace identifier |
| `name` | `VARCHAR(255)` | NOT NULL | Display name (e.g. "DevFlow Core Team") |
| `slug` | `VARCHAR(100)` | UK, NOT NULL | Unique URL slug (`uq_workspaces_slug`, e.g. `devflow-core`) |
| `owner_id` | `UUID` | FK, NOT NULL | Internal FK referencing `users(id)` ON DELETE RESTRICT |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Workspace creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last modification timestamp |

- **Indexes:**
  - `idx_workspaces_slug` on `(slug)`.
  - `idx_workspaces_owner_id` on `(owner_id)`.

---

#### Table `workspace_members`
Association table managing workspace memberships and assigned roles.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Membership record ID |
| `workspace_id`| `UUID` | FK, NOT NULL | Internal FK referencing `workspaces(id)` ON DELETE CASCADE |
| `user_id` | `UUID` | FK, NOT NULL | Internal FK referencing `users(id)` ON DELETE CASCADE |
| `role` | `VARCHAR(50)` | NOT NULL, DEFAULT `'MEMBER'` | Role: `OWNER`, `ADMIN`, `MEMBER` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Timestamp when user joined |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Role modification timestamp |

- **Constraints:** `uq_workspace_member UNIQUE (workspace_id, user_id)`.
- **Indexes:**
  - `idx_workspace_members_workspace` on `(workspace_id)`.
  - `idx_workspace_members_user` on `(user_id)`.

---

#### Table `workspace_invitations` *(V8, T-007)*
Single-use, expiring invitations to join a workspace. Only the SHA-256 digest of the token is stored; the raw token exists solely in the emailed link.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Invitation ID |
| `workspace_id` | `UUID` | FK, NOT NULL | References `workspaces(id)` ON DELETE CASCADE |
| `email` | `VARCHAR(254)` | NOT NULL | Invitee email, lower case (`ck_workspace_invitations_email_lower`) |
| `role` | `VARCHAR(16)` | NOT NULL, DEFAULT `'MEMBER'` | Role granted on accept: `ADMIN`, `MEMBER` (`ck_workspace_invitations_role`; `OWNER` is never invited) |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | Hex SHA-256 of the 256-bit raw token (`uq_workspace_invitations_token_hash`) |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `ACCEPTED`, `REVOKED` (`ck_workspace_invitations_status`); expiry is derived from `expires_at` |
| `invited_by` | `UUID` | FK, NULL | References `users(id)` ON DELETE SET NULL |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Expiry (default TTL 7 days) |
| `accepted_at` / `accepted_by` | `TIMESTAMPTZ` / `UUID` | NULL | Set on accept; `accepted_at` is non-null exactly when `status = 'ACCEPTED'` |
| `revoked_at` | `TIMESTAMPTZ` | NULL | Set on revoke; non-null exactly when `status = 'REVOKED'` |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Indexes:** `uq_workspace_invitations_open` partial UNIQUE on `(workspace_id, email) WHERE status = 'PENDING'` (one open invitation per email; also serves the pending listing); `idx_workspace_invitations_expires_at` on `(expires_at)`.
- **Retention:** the nightly auth cleanup job deletes invitations expired or revoked more than 7 days ago.

---

#### Table `personal_access_tokens` *(V9, T-038)*
Long-lived, revocable tokens used by AI coding agents (Cursor, Claude Code) on the MCP endpoints (`/sse`, `/mcp/**`) only. The raw token (`dfp_` + 12 hex lookup key + 43-char secret) is shown once at creation; only its SHA-256 digest is stored.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Token ID |
| `user_id` | `UUID` | FK, NOT NULL | Owner; references `users(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(100)` | NOT NULL | Owner-chosen label, sanitised, 1-100 visible chars (`ck_personal_access_tokens_name`) |
| `token_prefix` | `VARCHAR(16)` | UK, NOT NULL | Public lookup key `dfp_` + 12 hex (`uq_personal_access_tokens_prefix`, `ck_personal_access_tokens_prefix`); shown in listings |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | Hex SHA-256 of the whole raw token, compared in constant time (`uq_personal_access_tokens_hash`) |
| `expires_at` | `TIMESTAMPTZ` | NULL | Optional expiry (1-365 days); NULL never expires; must be after `created_at` (`ck_personal_access_tokens_expiry`) |
| `last_used_at` | `TIMESTAMPTZ` | NULL | Last MCP use, written at most once per 5 minutes per token |
| `revoked_at` | `TIMESTAMPTZ` | NULL | Set on revoke; a revoked token is rejected on the next request |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Indexes:** `idx_personal_access_tokens_user_live` partial on `(user_id) WHERE revoked_at IS NULL` (owner listing, per-user quota of 10 live tokens).
- **Retention:** the nightly auth cleanup job deletes tokens revoked or expired more than 30 days ago.

---

#### Table `user_identities` *(V21, T-049)*
Verified external sign-in identities. Provider-generic; only GitHub is accepted today. A user has at most one identity per provider and a provider account belongs to at most one user. GitHub access tokens are never stored.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Identity ID |
| `user_id` | `UUID` | FK, NOT NULL | References `users(id)` ON DELETE CASCADE |
| `provider` | `VARCHAR(16)` | NOT NULL | `GITHUB` (`ck_user_identities_provider`) |
| `provider_user_id` | `VARCHAR(64)` | NOT NULL | GitHub's numeric account id, as text; never the login, which can change |
| `provider_login` | `VARCHAR(64)` | NULL | Last GitHub login seen, shown in account settings |
| `linked_at` | `TIMESTAMPTZ` | NOT NULL | When the identity was linked or created |
| `last_sign_in_at` | `TIMESTAMPTZ` | NULL | Last GitHub round trip (sign-in, link or re-auth) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Constraints:** `uq_user_identities_provider_user UNIQUE (provider, provider_user_id)`; `uq_user_identities_user_provider UNIQUE (user_id, provider)`.
- Read by Git & CI only through `AuthApi.findUserIdByGitHubId` (PR actor attribution).

---

#### Table `user_identity_emails` *(V21, T-049)*
The verified emails GitHub reported at the identity's last round trip (normalised lower case), replaced as a whole each time. Used only to accept workspace invitations sent to any of them.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `identity_id` | `UUID` | PK, FK, NOT NULL | References `user_identities(id)` ON DELETE CASCADE |
| `email` | `VARCHAR(255)` | PK, NOT NULL | Verified email |

- **Constraints / indexes:** `pk_user_identity_emails PRIMARY KEY (identity_id, email)`. Lookups always start from the user's identity, so there is no index on `email` alone.

---

#### Table `oauth_flows` *(V21, T-049)*
In-flight GitHub authorization requests. Single use and live for 10 minutes. Only SHA-256 digests of `state` and of the browser-binding cookie nonce are stored.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Flow ID |
| `state_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 of the random `state` (`uq_oauth_flows_state_hash`) |
| `binding_hash` | `VARCHAR(64)` | NOT NULL | SHA-256 of the HttpOnly cookie value; the callback must present the same cookie (login CSRF protection). For a web `LINK` or `REAUTH` the value also names the session and token version that must still be live |
| `intent` | `VARCHAR(16)` | NOT NULL | `LOGIN`, `LINK`, `REAUTH` (`ck_oauth_flows_intent`) |
| `user_id` | `UUID` | FK, NULL | NULL exactly for `LOGIN` (`ck_oauth_flows_user`); references `users(id)` ON DELETE CASCADE |
| `code_verifier` | `VARCHAR(128)` | NOT NULL | PKCE verifier GitHub needs at code exchange; overwritten when the flow is consumed |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Creation + 10 minutes |
| `consumed_at` | `TIMESTAMPTZ` | NULL | Set atomically by the callback; a consumed flow is never honoured again |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Indexes:** `idx_oauth_flows_expires_at` on `(expires_at)`; partial `idx_oauth_flows_user_id` on `(user_id) WHERE user_id IS NOT NULL` for the cascade from `users`.
- **Retention:** the nightly auth cleanup job deletes flows that have expired or been consumed.
- **Mobile flows:** `client_type = 'MOBILE'` rows carry the app's PKCE challenge, deep link and state, and allow the intents `LOGIN`, `LINK` and `REAUTH` (`ck_oauth_flows_mobile_fields`, V65).

---

#### Table `oauth_mobile_completions` *(V65, M-022)*
GitHub identities proven by a mobile `LINK` or `REAUTH` callback and waiting for the app that started the flow to confirm them. Rows live 60 seconds, are deleted on use, and are purged by the nightly auth cleanup job.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Row ID |
| `user_id` | `UUID` | FK, NOT NULL | User who started the flow; references `users(id)` ON DELETE CASCADE |
| `intent` | `VARCHAR(16)` | NOT NULL | `LINK` or `REAUTH` (`ck_oauth_mobile_completions_intent`) |
| `completion_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 of the one-time code joined with the PKCE challenge |
| `provider_user_id` | `BIGINT` | NOT NULL | GitHub's numeric user id |
| `provider_login` / `avatar_url` | `VARCHAR` | login NOT NULL | GitHub profile to store when linking |
| `verified_emails` | `TEXT` | NOT NULL | GitHub's verified emails to store when linking |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Creation + 60 seconds |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Indexes:** `idx_oauth_mobile_completions_expires_at` on `(expires_at)`, `idx_oauth_mobile_completions_user_id` on `(user_id)`.

---

#### Table `account_deletion_audit` *(V12, T-009)*
Records that an account was erased (GDPR right to erasure) without keeping who it was: no email, no name, no full IP.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Record ID |
| `user_id` | `UUID` | UK, NOT NULL | Id of the erased account (`uq_account_deletion_audit_user`); deliberately no FK, the `users` row no longer exists |
| `deleted_at` | `TIMESTAMPTZ` | NOT NULL | When the account was erased |
| `client_ip_masked` | `VARCHAR(45)` | NULL | Caller IP truncated to the IPv4 /24 or IPv6 /48 (e.g. `203.0.113.0`); NULL if not an IP literal |
| `workspaces_deleted` | `INT` | NOT NULL, DEFAULT `0` | Sole-owned workspaces deleted with the account (`ck_account_deletion_audit_workspaces` >= 0) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Erasure flow:** `DELETE /api/v1/auth/me` re-checks the password (or consumes a GitHub re-authentication grant for a password-less account, *T-049*), refuses (409) while the user owns a workspace with other members, deletes sole-owned workspaces, invitations addressed to the user's email and the `users` row (memberships, verification tokens, personal access tokens, GitHub identities and OAuth flows cascade; invitation `invited_by` / `accepted_by` become NULL), then publishes `workspace.deleted` / `user.account_deleted` inside the transaction; Board records durable cleanup jobs from them (`board_account_cleanup_jobs`, ARCHITECTURE.md Section 4).

---

### 3.2. Module 2: Board & Task Management (`board`)

#### Table `boards`
Kanban boards owned by a workspace.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Board identifier |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `name` | `VARCHAR(255)` | NOT NULL | Board name (e.g. "Sprint 1 — Core Features") |
| `description` | `TEXT` | NULL | Board purpose and objectives |
| `is_archived` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | Soft archive flag |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last update timestamp |

- **Indexes:** `idx_boards_workspace` on `(workspace_id)`.

---

#### Table `columns`
Workflow status columns within a Kanban board.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Column identifier |
| `board_id` | `UUID` | FK, NOT NULL | Internal FK referencing `boards(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(100)` | NOT NULL | Column name (e.g. "To Do", "In Progress") |
| `position` | `INT` | NOT NULL | Order index from left to right (0-indexed) |
| `status_category`| `VARCHAR(50)`| NOT NULL | Status bucket: `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last modification timestamp |

- **Indexes:** `idx_columns_board_position` on `(board_id, position)`.

---

#### Table `tasks`
Work items / tickets managed within Kanban columns.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Task identifier |
| `column_id` | `UUID` | FK, NOT NULL | Internal FK referencing `columns(id)` ON DELETE CASCADE |
| `title` | `VARCHAR(255)` | NOT NULL | Concise task title |
| `description` | `TEXT` | NULL | Detailed specifications (Markdown supported) |
| `position` | `INT` | NOT NULL | Order within column for drag-and-drop sorting |
| `priority` | `VARCHAR(50)` | NOT NULL, DEFAULT `'MEDIUM'` | Priority level: `LOW`, `MEDIUM`, `HIGH`, `URGENT` |
| `assignee_id` | `UUID` | NULL | **Soft Reference** pointing to `users.id` (Auth) |
| `due_date` | `TIMESTAMPTZ` | NULL | Target deadline timestamp |
| `version` | `BIGINT` | NOT NULL, DEFAULT `0` | Optimistic lock counter for `PUT /api/v1/tasks/{taskId}` ETag (`If-Match`) *(V5, T-017)* |
| `key_workspace_id` | `UUID` | NOT NULL | Immutable workspace namespace for human-readable task keys; assigned/guarded by `board_task_key` trigger *(V15, T-022)* |
| `task_number` | `INT` | NOT NULL, CHECK `1..9999` | Monotonic per-workspace task number rendered as `T-001`..`T-9999` (`ck_tasks_number`, `uq_tasks_workspace_number`, *V15*) |
| `last_manual_status_changed_at` | `TIMESTAMPTZ` | NULL | Watermark for manual column changes; prevents stale Git events from overriding newer manual transitions *(V18, T-024)* |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last modification timestamp |

- **Constraints & Triggers:** `uq_tasks_workspace_number UNIQUE (key_workspace_id, task_number)`, `ck_tasks_number CHECK (task_number BETWEEN 1 AND 9999)`, `board_task_key` trigger (allocates immutable `(key_workspace_id, task_number)` atomically on insert; `boards` and `columns` carry `board_key_parent` / `column_key_parent` triggers preventing cross-workspace moves).
- **Indexes:**
  - `idx_tasks_column_position` on `(column_id, position)`.
  - `idx_tasks_assignee` on `(assignee_id)`.
  - `idx_tasks_due_date` on `(due_date)`.

---

#### Table `task_comments`
Discussion threads on individual tasks.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Comment identifier |
| `task_id` | `UUID` | FK, NOT NULL | Internal FK referencing `tasks(id)` ON DELETE CASCADE |
| `author_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `users.id` (Auth) |
| `content` | `TEXT` | NOT NULL | Markdown comment text |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Timestamp posted |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Timestamp edited |

- **Indexes:** `idx_task_comments_task_created` on `(task_id, created_at ASC)`.

---

#### Table `task_comment_mentions`
Validated mention references for a task comment (T-056). Ranges index the stored comment content in UTF-16 units; user ids stay soft references to Auth.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Mention identifier |
| `comment_id` | `UUID` | FK, NOT NULL | Internal FK referencing `task_comments(id)` ON DELETE CASCADE |
| `user_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `users.id` (Auth) |
| `start_offset` | `INT` | NOT NULL | UTF-16 start offset of the `@` token |
| `end_offset` | `INT` | NOT NULL | UTF-16 exclusive end offset |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Timestamp created |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Timestamp updated |

- **Constraints:** `uq_task_comment_mentions_comment_user UNIQUE (comment_id, user_id)`, `ck_task_comment_mentions_offsets CHECK (start_offset >= 0 AND end_offset > start_offset)`.
- **Indexes:** `idx_task_comment_mentions_comment` on `(comment_id)`, `idx_task_comment_mentions_user` on `(user_id)`.

---

#### Table `task_tags`
Tag taxonomy managed per board.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Tag identifier |
| `board_id` | `UUID` | FK, NOT NULL | Internal FK referencing `boards(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(50)` | NOT NULL | Tag label (e.g. `bug`, `feature`, `backend`) |
| `color` | `VARCHAR(20)` | NOT NULL | Hex color or palette key (e.g. `#EF4444`) |

- **Indexes:** `idx_task_tags_board` on `(board_id)`.

---

#### Table `task_tag_mappings`
Many-to-many link between tasks and tags.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `task_id` | `UUID` | FK, NOT NULL | Internal FK referencing `tasks(id)` ON DELETE CASCADE |
| `tag_id` | `UUID` | FK, NOT NULL | Internal FK referencing `task_tags(id)` ON DELETE CASCADE |

- **Constraints:** `PRIMARY KEY (task_id, tag_id)`.
- **Indexes:** `idx_tag_mappings_tag` on `(tag_id)`.

---

#### Table `board_audit_events` *(V3, V4, V18)*
Durable, privacy-conscious audit trail written by `BoardAuditService` for Board, Column, and Task mutations (including manual moves and Git-triggered automated moves). Also powers paginated activity history endpoints (`T-052`).

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Audit record ID |
| `actor_id` | `UUID` | NULL | **Soft Reference** to `users.id` (Auth); required when `cause = 'MANUAL'`, NULL when `cause = 'GIT'`; replaced by `DeletedUser.ID` on GDPR erasure |
| `action` | `VARCHAR(32)` | NOT NULL | `CREATE`, `UPDATE`, `ARCHIVE`, `RESTORE`, `DELETE`, `REORDER`, `MOVE` (`ck_board_audit_action`) |
| `resource_type` | `VARCHAR(16)` | NOT NULL | `BOARD`, `COLUMN`, `TASK` (`ck_board_audit_resource_type`) |
| `resource_id` | `UUID` | NOT NULL | Target board, column, or task UUID |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** to `workspaces.id` (Auth) |
| `correlation_id` | `UUID` | NOT NULL | Request or event correlation ID (omitted from public activity API responses) |
| `client_ip` | `VARCHAR(45)` | NULL | Client IP address for security audit (omitted from public activity API responses) |
| `changed_fields` | `TEXT` | NOT NULL | JSON summary of mutated field names / metadata |
| `source_column_id` | `UUID` | NULL | Soft UUID of source column; non-null iff `action = 'MOVE' AND resource_type = 'TASK'` (`ck_board_audit_task_move_columns`) *(V4)* |
| `destination_column_id` | `UUID` | NULL | Soft UUID of destination column; non-null iff `action = 'MOVE' AND resource_type = 'TASK'` (`ck_board_audit_task_move_columns`) *(V4)* |
| `cause` | `VARCHAR(16)` | NOT NULL, DEFAULT `'MANUAL'` | `MANUAL` or `GIT` (`ck_board_audit_cause_actor`) *(V18)* |
| `source_event_id` | `UUID` | NULL | Git domain event UUID; required when `cause = 'GIT'`, NULL when `cause = 'MANUAL'` *(V18)* |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Audit timestamps |

- **Constraints:** `ck_board_audit_cause_actor` enforces `(cause = 'MANUAL' AND actor_id IS NOT NULL AND source_event_id IS NULL) OR (cause = 'GIT' AND action = 'MOVE' AND resource_type = 'TASK' AND actor_id IS NULL AND source_event_id IS NOT NULL)`.
- **Indexes:** `idx_board_audit_workspace_created` on `(workspace_id, created_at DESC)`; `idx_board_audit_resource_created` on `(resource_type, resource_id, created_at DESC)`.

---

#### Table `board_task_key_counters` *(V15, T-022)*
Per-workspace monotonic counter backing human-readable task keys (`T-001`..`T-9999`). Retains namespace tombstones so deleted task numbers are never recycled.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `workspace_id` | `UUID` | PK, NOT NULL | **Soft Reference** to `workspaces.id` (Auth) |
| `last_number` | `INT` | NOT NULL, CHECK `1..9999` | Highest allocated task number for the workspace |

---

#### Table `board_git_event_receipts` *(V18, T-024)*
Idempotency receipt ledger for Git-driven automatic task transitions. Prevents replay even after manual task reopen and detects conflicting payloads for the same `event_id`.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `event_id` | `UUID` | PK, NOT NULL | Stable event UUID from `git_domain_event_outbox.id` |
| `task_id` | `UUID` | FK, NOT NULL | Internal FK referencing `tasks(id)` ON DELETE CASCADE |
| `repository_id` | `UUID` | NOT NULL | **Soft Reference** to `repositories.id` (GitCI) |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** to `workspaces.id` (Auth) |
| `event_type` | `VARCHAR(32)` | NOT NULL | `git.commit_linked`, `git.pr_opened`, `git.pr_merged` |
| `fingerprint` | `VARCHAR(64)` | NOT NULL | Canonical payload digest for conflict detection |
| `outcome` | `VARCHAR(32)` | NOT NULL | `APPLIED`, `NOOP`, `STALE_MANUAL`, `ARCHIVED`, `SKIPPED_TARGET_MISSING`, `SKIPPED_TARGET_AMBIGUOUS`, `SKIPPED_TARGET_FULL` (split stack only) |
| `received_at` | `TIMESTAMPTZ` | NOT NULL | Event occurrence/receipt timestamp |
| `processed_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Processing commit timestamp |

- **Indexes:** `idx_board_git_receipt_task` on `(task_id)`.

---

#### Table `board_account_cleanup_jobs` *(V12, T-009)*
Durable Board cleanup still to do after an account or workspace deletion. Board writes the row from its `user.account_deleted` / `workspace.deleted` listener inside Auth's deletion transaction, so the work commits or rolls back with the deletion; it deletes the row in the transaction that performs the cleanup.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Job ID |
| `kind` | `VARCHAR(16)` | NOT NULL | `USER` (unassign tasks, anonymise comments/audit) or `WORKSPACE` (delete boards and audit) (`ck_board_account_cleanup_jobs_kind`) |
| `subject_id` | `UUID` | NOT NULL | Deleted user or workspace (soft reference); `uq_board_account_cleanup_jobs_subject UNIQUE (kind, subject_id)` |
| `lock_user_id` | `UUID` | NOT NULL | Deleted account whose in-flight Board writes the cleanup waits for (per-user advisory lock) |
| `attempts` | `INT` | NOT NULL, DEFAULT `0` | Failed attempts so far (`ck_board_account_cleanup_jobs_attempts` >= 0) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | When the scheduled retry may run it next (backoff 30 s doubling, capped at 1 h) |
| `last_error` | `VARCHAR(100)` | NULL | Exception type of the last failure (never its message) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Audit timestamps |

- **Indexes:** `idx_board_account_cleanup_jobs_due` on `(next_attempt_at)`.
- **Processing:** run right after Auth commits; a failure is recorded on the row and retried every minute for due rows (`FOR UPDATE SKIP LOCKED`, safe with several instances) until it succeeds. Metrics `devflow.board.account_cleanup{kind,result}` and gauge `devflow.board.account_cleanup.pending`.

---

### 3.3. Module 3: Git & CI Integration (`gitci`)

**Implemented schema contract (`V6`, `V13`, `V16`–`V19`, `V22`, `V24`):** 11 tables owned by `gitci`. Core tables have UUID primary keys and `created_at`/`updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`. Writers update `updated_at`; there is no update trigger. Required names/identifiers are nonblank. SHA values are canonical lowercase 40/64 hex characters, excluding all-zero sentinels. Workspace/task references remain soft UUIDs, not authorization checks.

#### Table `repositories`
VCS repositories linked to a workspace.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Repository identifier |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `provider` | `VARCHAR(50)` | NOT NULL | VCS Provider: `GITHUB`, `GITLAB` |
| `remote_repo_id`| `VARCHAR(100)`| NOT NULL | Stable opaque provider ID; not a mutable name/slug |
| `name` | `VARCHAR(255)` | NOT NULL | Display repository name |
| `repository_url` | `VARCHAR(2048)` | NOT NULL | Canonical provider URL; ingestion validates host and rejects embedded credentials |
| `webhook_secret_ref`| `VARCHAR(255)`| NOT NULL | Opaque reference to deployment-managed key material, never the plaintext HMAC key |
| `disconnected_at` | `TIMESTAMPTZ` | NULL | Set when an OWNER disconnects the repository (V66). `ck_repositories_secret_source` requires every stored secret to be NULL then; the row stays so its commits, pull requests and CI runs do too |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last updated timestamp |

- **Unique:** `uq_repositories_workspace_provider_remote(workspace_id, provider, remote_repo_id)`. Its prefix supports workspace lookup; no redundant single-column index. The same remote repository can be registered in multiple workspaces; webhook routing must select and authenticate the correct integration.

---

#### Table `git_commits`
Commit records synced via webhook deliveries.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Commit record identifier |
| `repository_id`| `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `sha` | `VARCHAR(64)` | NOT NULL | Unique within repository, never globally |
| `message` | `TEXT` | NOT NULL | Empty allowed; at most 65,536 UTF-8 bytes |
| `author_name` | `VARCHAR(255)` | NULL | Missing/anonymized author allowed; nonblank when supplied |
| `author_email`| `VARCHAR(255)` | NULL | Unverified Git metadata; nonblank when supplied |
| `task_id` | `UUID` | NULL | **Soft Reference** pointing to `tasks.id` (Board); compatibility mirror populated only when there is exactly one association (`git_commit_task_links` is authoritative, *V16*) |
| `committed_at`| `TIMESTAMPTZ` | NOT NULL | Timestamp recorded on developer machine |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Ingestion timestamp |

`updated_at` has the common audit definition above. `uq_git_commits_repo_sha UNIQUE(repository_id, sha)` permits shared commits across forks/workspaces.

- **Indexes:**
  - Repository lookup uses the composite unique index prefix.
  - `idx_git_commits_task_id` on `(task_id)`.

---

#### Table `pull_requests`
Pull request status and review tracking.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Pull request identifier |
| `repository_id`| `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `pr_number` | `INT` | NOT NULL, CHECK > 0 | Remote PR number (e.g. `#12`) |
| `title` | `VARCHAR(255)` | NOT NULL | PR title |
| `source_branch`| `VARCHAR(255)` | NOT NULL | Head branch name (e.g. `feature/T-002`) |
| `target_branch`| `VARCHAR(255)` | NOT NULL | Base branch name (e.g. `main`) |
| `head_sha` | `VARCHAR(64)` | NULL | Validated lowercase 40-char SHA-1 or 64-char SHA-256 of the PR head commit (V24, T-026); non-zero check constraint `ck_pull_requests_head_sha` |
| `head_sha_updated_at` | `TIMESTAMPTZ` | NULL | Provider timestamp when `head_sha` was first stored or advanced (V24, T-026); unchanged by metadata-only edits |
| `status` | `VARCHAR(50)` | NOT NULL | Status: `OPEN`, `MERGED`, `CLOSED` |
| `task_id` | `UUID` | NULL | **Soft Reference** pointing to `tasks.id` (Board); compatibility mirror populated only when there is exactly one association (`git_pull_request_task_links` is authoritative, *V16*) |
| `source_fingerprint` | `VARCHAR(64)` | NULL | Digest of PR title/branch inputs for idempotent task-link resolution *(V16)* |
| `pr_url` | `VARCHAR(512)` | NOT NULL | Direct web link to PR |
| `provider_updated_at` | `TIMESTAMPTZ` | NULL | Source version time for future stale-event handling |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Creation timestamp |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Last status update timestamp |

- **Constraints:** `uq_pr_repo_number UNIQUE (repository_id, pr_number)`, `ck_pull_requests_head_sha`.
- **Indexes:**
  - `idx_pull_requests_task_id` on `(task_id)`.
  - `idx_pull_requests_repo_status` on `(repository_id, status)`.
  - `idx_pull_requests_repo_head_sha` partial index on `(repository_id, head_sha) WHERE head_sha IS NOT NULL` (V24).

---

#### Table `ci_pipelines`
Continuous integration test suite executions.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Pipeline run identifier |
| `repository_id`| `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `pipeline_id` | `VARCHAR(100)` | NOT NULL | External CI runner ID (GitHub Actions Run ID) |
| `run_attempt` | `INT` | NOT NULL, DEFAULT 1, CHECK > 0 | One row per run attempt; unique with repository and external run ID |
| `commit_sha` | `VARCHAR(64)` | NOT NULL | Target commit hash |
| `branch` | `VARCHAR(255)` | NULL | Git branch trigger; nullable from V19 (`ck_ci_pipelines_branch` rejects blank strings) |
| `workflow_id` | `BIGINT` | NULL | GitHub workflow of the run (V83). NULL on older runs, which therefore never count as fixed |
| `status` | `VARCHAR(50)` | NOT NULL | `PENDING`, `RUNNING`, `SUCCESS`, `FAILED`, `CANCELLED`, `SKIPPED`, `TIMED_OUT`, `ACTION_REQUIRED`, `NEUTRAL`, `STALE`, `UNKNOWN` |
| `provider_status`, `provider_conclusion` | `VARCHAR(50)` each | NULL | Preserve original provider state independently of normalized status |
| `failure_event_enqueued` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | Guard flag ensuring at most one CI failure outbox entry per attempt *(V19, T-025)* |
| `started_at` | `TIMESTAMPTZ` | NULL | Execution start timestamp |
| `finished_at` | `TIMESTAMPTZ` | NULL | Execution completion timestamp |
| `provider_updated_at` | `TIMESTAMPTZ` | NULL | Source version time |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Ingestion timestamp |

- **Indexes:**
  - `idx_ci_pipelines_repo_status` on `(repository_id, status)`.
  - `idx_ci_pipelines_repo_commit` on `(repository_id, commit_sha)`.

`updated_at` uses the common audit definition. `uq_ci_pipelines_repo_run_attempt UNIQUE(repository_id, pipeline_id, run_attempt)` preserves reruns. `finished_at >= started_at` when both exist. `commit_sha` has no FK: CI may arrive before the commit webhook. Its lookup must include the repository.

---

#### Table `ci_failures`
Detailed breakdown of failed test stages and jobs for AI root-cause analysis.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Failure record identifier |
| `pipeline_id` | `UUID` | FK, NOT NULL | Internal FK referencing `ci_pipelines(id)` ON DELETE CASCADE |
| `failure_key` | `VARCHAR(200)` | NOT NULL | Stable per-attempt key, e.g. `job:<provider-job-id>` or `run`; not a display name |
| `stage_name` | `VARCHAR(100)` | NOT NULL | Failed stage name (e.g. `unit-test`) |
| `job_name` | `VARCHAR(100)` | NOT NULL | Specific failing job name |
| `error_summary`| `TEXT` | NULL | At most 8,192 bytes |
| `raw_log_snippet`| `TEXT` | NULL | At most 16,384 bytes; ingestion must redact secrets before writing |
| `raw_log_reference` | `VARCHAR(2048)` | NULL | Opaque log storage reference, not a persisted expiring signed URL |
| `ai_summary` | `TEXT` | NULL | At most 16,384 bytes; GitCI-owned projection populated through domain events, not cross-module SQL |
| `related_task_id`| `UUID` | NULL | **Soft Reference** pointing to `tasks.id` (Board) |
| `log_status` | `VARCHAR(24)` | NOT NULL, DEFAULT `'LEGACY'` | Log ingestion lifecycle: `LEGACY`, `PENDING`, `FETCHING`, `READY`, `RETRY_WAIT`, `FAILED`, `PERMISSION_DENIED`, `UNAVAILABLE`, `EXPIRED` (`ck_ci_log_status`, *V19*) |
| `log_error_code` | `VARCHAR(48)` | NULL | Uppercase machine error code when log fetch fails (`ck_ci_log_error_code`, *V19*) |
| `log_ready_at` / `log_expires_at` | `TIMESTAMPTZ` | NULL | When the redacted log excerpt became ready and when it expires (`log_expires_at > log_ready_at` when `READY`, *V19*) |
| `log_truncated` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | True when raw provider log exceeded the bounded excerpt cap *(V19)* |
| `log_bytes` | `INTEGER` | NULL | Exact UTF-8 byte length of `raw_log_snippet` when `READY` *(V19)* |
| `log_digest` | `VARCHAR(64)` | NULL | SHA-256 hex digest of the redacted snippet when `READY` *(V19)* |
| `log_event_id` | `UUID` | UK, NULL | Stable event UUID tying the `READY` log excerpt to `ci.failure_detected` provenance *(V19)* |
| `evidence` | `TEXT` | NULL | JSON, at most 16,384 bytes: errors, failed tests and their places from the full redacted log. Written only with `DEVFLOW_GITCI_EVIDENCE_ENABLED=true`, cleared when the log expires *(V95)* |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Ingestion timestamp |

- **Constraints & Indexes:**
  - `uq_ci_failures_pipeline_key UNIQUE(pipeline_id, failure_key)` and `uq_ci_failure_attempt_id UNIQUE(pipeline_id, id)` *(V19)*.
  - `ck_ci_log_ready` enforces full snippet/reference/digest/expiry invariants whenever `log_status = 'READY'`.
  - `idx_ci_failures_related_task` on `(related_task_id)`.
  - `idx_ci_log_expiry` partial index on `(log_expires_at, id) WHERE log_status = 'READY'` *(V19)*.

---

#### Table `github_webhook_receipts` *(V13, T-021)*
Metadata-only idempotency ledger for authenticated GitHub webhook deliveries. Payloads, signatures, and secrets are never persisted.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Receipt ID |
| `repository_id` | `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `delivery_id` | `VARCHAR(128)` | NOT NULL | GitHub `X-GitHub-Delivery` header (`uq_github_receipt_delivery` with `repository_id`) |
| `payload_sha256` | `VARCHAR(64)` | NOT NULL | SHA-256 hex digest of raw body (`uq_github_receipt_payload` with `repository_id`) |
| `event_name` | `VARCHAR(64)` | NOT NULL | Normalized GitHub event name (e.g. `push`, `pull_request`, `workflow_run`) |
| `status` | `VARCHAR(16)` | NOT NULL | `PROCESSING` (`completed_at IS NULL`) or `COMPLETED` (`completed_at IS NOT NULL`) (`ck_github_receipt_status`) |
| `completed_at` | `TIMESTAMPTZ` | NULL | Set when processing finishes |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Audit timestamps |

- **Indexes:** `idx_github_receipt_created_at` on `(created_at)`.

---

#### Table `git_commit_task_links` *(V16, T-022)*
Authoritative many-to-many association between Git commits and Board tasks.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `commit_id` | `UUID` | PK (1/2), FK, NOT NULL | Internal FK referencing `git_commits(id)` ON DELETE CASCADE |
| `task_id` | `UUID` | PK (2/2), NOT NULL | **Soft Reference** to `tasks.id` (Board) |
| `source_kind` | `VARCHAR(16)` | NOT NULL | Provenance: `MESSAGE`, `BRANCH`, `LEGACY` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Link creation timestamp |

- **Indexes:** `idx_git_commit_links_task` on `(task_id)`.

---

#### Table `git_pull_request_task_links` *(V16, T-022)*
Authoritative many-to-many association between pull requests and Board tasks.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `pull_request_id` | `UUID` | PK (1/2), FK, NOT NULL | Internal FK referencing `pull_requests(id)` ON DELETE CASCADE |
| `task_id` | `UUID` | PK (2/2), NOT NULL | **Soft Reference** to `tasks.id` (Board) |
| `source_kind` | `VARCHAR(16)` | NOT NULL | Provenance: `TITLE`, `BRANCH`, `LEGACY` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Link creation timestamp |

- **Indexes:** `idx_git_pr_links_task` on `(task_id)`.

---

#### Table `git_domain_event_outbox` *(V17, V18, V22)*
Transactional outbox for durable at-least-once publishing of `git.commit_linked`, `git.pr_opened`, and `git.pr_merged` events.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL | Stable `eventId` published on the event bus |
| `repository_id` | `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** snapshot of tenant workspace *(V18)* |
| `task_id` | `UUID` | NOT NULL | **Soft Reference** to `tasks.id` (Board) |
| `event_type` | `VARCHAR(32)` | NOT NULL | `git.commit_linked`, `git.pr_opened`, `git.pr_merged` |
| `git_object_key` | `VARCHAR(64)` | NOT NULL | Commit SHA or PR key (`uq_git_domain_event UNIQUE (repository_id, event_type, git_object_key, task_id)`) |
| `repo` | `VARCHAR(512)` | NOT NULL | Canonical `owner/name` repository identifier |
| `pr_url` | `VARCHAR(1024)` | NULL | Required for PR events; NULL for `git.commit_linked` |
| `author` | `VARCHAR(39)` | NULL | Validated GitHub username for commit events; NULL for PR events |
| `actor_github_id` | `BIGINT` | NULL | Webhook `sender.id` (human `User` only) for PR events; resolved via `AuthApi` at publish time, never exposed externally *(V22, T-049)* |
| `occurred_at` | `TIMESTAMPTZ` | NOT NULL | Provider event timestamp |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Delivery attempt counter (`>= 0`) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Next eligible poll time |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Worker lease fencing; both non-null iff `status = 'PROCESSING'` |
| `created_at` / `published_at` | `TIMESTAMPTZ` | `created_at` NOT NULL | `published_at` non-null iff `status = 'PUBLISHED'` |

- **Indexes:** partial indexes `ix_git_outbox_pending`, `ix_git_outbox_lease`, `ix_git_outbox_published`, `ix_git_outbox_claim_token` *(V18)*, and `ix_git_outbox_task` on `(task_id)`.

---

#### Table `ci_log_fetch_jobs` *(V19, T-025)*
Background job queue for downloading and redacting GitHub Actions failure logs outside the webhook database transaction.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `pipeline_id` | `UUID` | PK, FK, NOT NULL | Internal FK `(pipeline_id, failure_id)` referencing `ci_failures(pipeline_id, id)` ON DELETE CASCADE |
| `failure_id` | `UUID` | FK, NOT NULL | Paired with `pipeline_id` in composite FK to `ci_failures` |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `DONE`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Retry count (`0..8`) |
| `not_found_attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Bounded 404 retry count (`0..3`) for eventual log availability |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Next eligible poll time |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Worker lease fencing; both non-null iff `status = 'PROCESSING'` |
| `error_code` | `VARCHAR(48)` | NULL | Last machine error code (`^[A-Z0-9_]+$`) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Enqueue timestamp |

- **Indexes:** partial indexes `idx_ci_log_fetch_pending`, `idx_ci_log_fetch_leases`, `idx_ci_log_fetch_active`.

---

#### Table `ci_failure_event_outbox` *(V19, T-025)*
Transactional outbox committed atomically with a `READY` redacted CI log excerpt to deliver `ci.failure_detected` at least once to the AI module.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Stable `eventId` for `ci.failure_detected` |
| `pipeline_id` | `UUID` | UK, FK, NOT NULL | Composite FK `(pipeline_id, failure_id)` referencing `ci_failures(pipeline_id, id)` ON DELETE CASCADE |
| `failure_id` | `UUID` | FK, NOT NULL | Target `ci_failures.id` |
| `repository_id` | `UUID` | FK, NOT NULL | Internal FK referencing `repositories(id)` ON DELETE CASCADE |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** to `workspaces.id` (Auth) |
| `provider_run_id` | `VARCHAR(100)` | NOT NULL | Numeric provider run ID (`^[1-9][0-9]*$`) |
| `run_attempt` | `INTEGER` | NOT NULL, CHECK `> 0` | Provider run attempt number |
| `repo` | `VARCHAR(255)` | NOT NULL | Repository `owner/name` |
| `commit_sha` | `VARCHAR(64)` | NOT NULL | Validated 40/64 lowercase hex SHA |
| `occurred_at` | `TIMESTAMPTZ` | NOT NULL | Failure occurrence timestamp |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Retry count (`0..8`) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Next eligible poll time |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Worker lease fencing; both non-null iff `status = 'PROCESSING'` |
| `published_at` / `created_at` | `TIMESTAMPTZ` | `created_at` NOT NULL | `published_at` non-null iff `status = 'PUBLISHED'` |

- **Indexes:** partial indexes `idx_ci_event_pending`, `idx_ci_event_leases`, `idx_ci_event_published`, `idx_ci_event_active`.

---

#### Table `ci_failure_resolutions` *(V79, V80 in the split)*
How the team fixed a CI failure. Since V83 it needs no approval and there is one current fix per repository and failure group. Off unless
`DEVFLOW_GITCI_RESOLUTIONS_ENABLED=true`. Group, repository, workspace and task are joined through the failure.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `failure_id` | `UUID` | PK, FK, NOT NULL | Internal FK referencing `ci_failures(id)` ON DELETE CASCADE |
| `summary` | `VARCHAR(1000)` | NOT NULL, not blank | Text after redaction with the rules for CI logs |
| `sign` / `cause` / `reference` | `VARCHAR(200)` / `(500)` / `(200)` | NULL | How to recognise the failure, its cause and a commit or pull request (V83) |
| `verified_at` | `TIMESTAMPTZ` | NULL | Set when CI had already passed at the time of saving (V83) |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | Not read since V83, like `approved_by` and `approved_at` |
| `confirmed_by` | `UUID` | NULL | **Soft Reference** to `users.id` (Auth). Set to NULL when the account is deleted |
| `confirmed_at` | `TIMESTAMPTZ` | NOT NULL | Time of the current text |
| `approved_by` | `UUID` | NULL | **Soft Reference** to `users.id` (Auth). Set to NULL when the account is deleted |
| `approved_at` | `TIMESTAMPTZ` | NULL | Non-null iff `status = 'APPROVED'` |
| `version` | `SERIAL` | NOT NULL | Each write takes the next number of one sequence, so a number never names two texts, also after a deletion |

---

#### Table `ci_fix_prompt_dismissals` *(V83, V84 in the split)*
The team is asked once whether to save the fix after CI passes again. A row means the question was answered. No user is stored.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `failure_id` | `UUID` | PK, FK, NOT NULL | `ci_failures(id)` ON DELETE CASCADE |
| `dismissed_at` | `TIMESTAMPTZ` | NOT NULL | When it was answered |

---

### 3.4. Module 4: AI Engine (`ai`)

> **Scope note:** Persistent per-user chat conversation history is deferred to **Future / Phase 2 (not yet implemented in MVP)**. Chat Q&A currently runs statelessly over STOMP `/app/chat` → `/user/queue/chat` and REST `/api/v1/ai/project-query`.

#### Table `board_plan_receipts` *(V93, V94 in `service-board`)*
One row for each reviewed plan whose tasks were created, so that sending it again creates nothing twice.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `board_id` | `UUID` | PK (1/3), FK `boards(id)` ON DELETE CASCADE | Board that got the tasks |
| `actor_id` | `UUID` | PK (2/3), NOT NULL | **Soft Reference** pointing to `users.id` (Auth); deleted with the account |
| `plan_id` | `UUID` | PK (3/3), NOT NULL | Chosen by the browser for one reviewed plan |
| `fingerprint` | `VARCHAR(64)` | NOT NULL | SHA-256 of the content; the same id with other content gets a `409` |
| `task_ids` | `UUID[]` | NOT NULL | The created tasks |
| `created_at` | `TIMESTAMPTZ` | NOT NULL | Rows older than 24 hours are purged every hour |

#### Table `ai_ci_summaries` *(V14, V20 — T-031, T-035)*
Stores summarized CI failure logs for idempotency and workspace-scoped MCP `lookupCiFailure` retrieval.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Summary record ID |
| `pipeline_id` | `VARCHAR(255)` | UK, NOT NULL | Internal GitCI pipeline attempt ID (`UNIQUE`) |
| `repo` | `VARCHAR(255)` | NULL | Repository `owner/name` |
| `commit_sha` | `VARCHAR(64)` | NULL | Target commit SHA |
| `summary_markdown` | `TEXT` | NOT NULL | LLM or fallback Markdown root-cause summary |
| `source` | `VARCHAR(20)` | NOT NULL, DEFAULT `'LLM'` | Generation source: `LLM` or `FALLBACK` (`ck_ai_ci_summaries_source`) |
| `workspace_id` | `UUID` | NULL | **Soft Reference** to `workspaces.id` (Auth); required for MCP serving *(V20)* |
| `provider_run_id` | `VARCHAR(255)` | NULL | External CI provider run ID (e.g. GitHub Actions run ID) *(V20)* |
| `run_attempt` | `INT` | NULL | External CI run attempt number *(V20)* |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Audit timestamps |

- **Indexes:** `UNIQUE(pipeline_id)`; `idx_ai_ci_summaries_workspace_run` on `(workspace_id, provider_run_id, run_attempt DESC, created_at DESC)` *(V20)*.

---

#### Table `ai_task_completions` *(V23, T-037)*
Completion pace per workspace: one row per task currently in a DONE column, as observed from committed `task.status_changed` events. A move into DONE inserts the row or moves `completed_at` forward (never back); a move out of DONE deletes it. Both re-check Board's current state first, so handlers finishing out of order cannot leave a wrong row.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `task_id` | `UUID` | PK, NOT NULL | **Soft Reference** pointing to `tasks.id` (Board) |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `completed_at` | `TIMESTAMPTZ` | NOT NULL | When the task entered DONE (event time) |

- **Indexes:** `idx_ai_task_completions_workspace_completed` on `(workspace_id, completed_at)` (pace count over the trailing 14 days).
- **Retention:** rows older than 30 days are purged daily. Rows are deleted with their task (`task.references_removed`) and workspace (`workspace.deleted`), both inside the deleting transaction.

---

#### Table `ai_deadline_risk_flags` *(V23, T-037)*
De-duplication of `risk.deadline_flagged`: the highest severity already published for a task, due date and assignee. The scan runs `INSERT … ON CONFLICT (task_id, due_date, assignee_id) DO UPDATE … WHERE severity_rank < EXCLUDED.severity_rank` and publishes only when a row was inserted or raised, so concurrent scans publish at most once and a severity never de-escalates.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `task_id` | `UUID` | PK (1/3), NOT NULL | **Soft Reference** pointing to `tasks.id` (Board) |
| `due_date` | `TIMESTAMPTZ` | PK (2/3), NOT NULL | Due date the flag was raised for; a new due date is evaluated afresh |
| `assignee_id` | `UUID` | PK (3/3), NOT NULL | **Soft Reference** pointing to `users.id` (Auth): the assignee the flag was raised for; a reassigned task alerts its new assignee |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `severity` | `VARCHAR(10)` | NOT NULL | `LOW`, `MEDIUM` or `HIGH` |
| `severity_rank` | `SMALLINT` | NOT NULL | 1, 2 or 3; must match `severity` (`ck_ai_deadline_risk_flags_severity`) |
| `flagged_at` | `TIMESTAMPTZ` | NOT NULL | When the current severity was published |

- **Indexes:** `idx_ai_deadline_risk_flags_workspace` on `(workspace_id)` (workspace cleanup).
- Rows are deleted with their task (`task.references_removed`) and workspace (`workspace.deleted`), both inside the deleting transaction.
- **Retention:** the daily purge deletes flags whose `due_date` is older than the scan's overdue lookback (3 days) plus a one-day margin; the scan never reads those tasks again, and the margin keeps flags a running scan may still evaluate. This also clears rows left by due-date changes, reassignments (including ids of later-deleted accounts) or by a scan that raced a deletion.

---

#### Table `ai_task_summaries` *(V91, V92 in `service-ai`)*
One shared AI summary for each task and language. `input_hash` says what it was made from, so a changed task shows it as old.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `task_id` | `UUID` | PK (1/2), NOT NULL | **Soft Reference** pointing to `tasks.id` (Board) |
| `language` | `VARCHAR(2)` | PK (2/2), NOT NULL | `vi` or `en` |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `input_hash`, `content`, `created_at` | `VARCHAR(64)`, `TEXT`, `TIMESTAMPTZ` | All NULL or all set | What it was made from, the text and when |
| `claim_id`, `claimed_until` | `UUID`, `TIMESTAMPTZ` | Both NULL or both set | The model call in progress; ends by itself after a crash |

- **Indexes:** `idx_ai_task_summaries_workspace` on `(workspace_id)`.
- Rows are deleted with their task and workspace.

#### Table `ai_answer_outcomes` *(V81 in `app`, V82 in `service-ai`)*
What became of one suggested fix or AI checklist. Filled only while `devflow.ai.outcomes.enabled` is true (off by default). It holds no prompt, answer, task, failure or user.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL | Random `answerId`, given only to the person who asked |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `feature` | `VARCHAR(32)` | NOT NULL | `suggested_fix` or `ai_checklist` |
| `model` | `VARCHAR(255)` | NOT NULL | Name of the model that answered |
| `outcome` | `VARCHAR(16)` | NOT NULL, DEFAULT `'SHOWN'` | `SHOWN`, then the latest report: `ACCEPTED`, `CHANGED` or `REJECTED` |
| `shown_at` | `TIMESTAMPTZ` | NOT NULL | When the answer was given |
| `reported_at` | `TIMESTAMPTZ` | NULL | Set exactly when the outcome is not `SHOWN` (`ck_ai_answer_outcomes_reported`) |

- **Indexes:** `idx_ai_answer_outcomes_shown` on `(shown_at)` (daily purge).
- **Retention:** 90 days, also while the record is off. Rows are deleted with their workspace.
- The outcome is what a person reported. It does not prove that a fix worked.

---

#### Table `ai_ci_analyses` *(V85, V86 in `service-ai`)*
One analysis for each failed run, shared by the workspace. Runs of one failure group reuse the text of the first.

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `pipeline_id` | `UUID` | PK | **Soft Reference** to `ci_pipelines.id` (GitCI) |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** to `workspaces.id` (Auth) |
| `failure_id` / `group_id` | `UUID` | NULL | **Soft Reference** to GitCI |
| `state` / `reason` | `VARCHAR(16)` / `VARCHAR(32)` | `state` NOT NULL | `WAITING`, `RUNNING`, `READY`, `TEAM_FIX`, `SKIPPED`, `FAILED`. `reason` says why it was skipped |
| `source_pipeline_id` | `UUID` | FK, NULL | Row that holds the text for this group |
| `content` / `model` | `TEXT` / `VARCHAR(255)` | NULL | Analysis as JSON and the model that wrote it. With `DEVFLOW_AI_CI_LEVELS_ENABLED` the JSON also holds the level (`FIX`, `LOCATE`, `HANDOFF`), places and hypotheses. Model `rules` means that no AI was asked |
| `last_attempt_failed` / `attempts` | `BOOLEAN` / `INTEGER` | NOT NULL | Result and number of attempts |
| `due_at` / `lease_until` | `TIMESTAMPTZ` | NULL | Next step and lease of the worker |

- **Indexes:** `idx_ai_ci_analyses_due`, `idx_ai_ci_analyses_group`.
- `ai_ci_analysis_settings` holds `enabled`, `daily_limit` (1 to 500) and `language` for a workspace. `ai_ci_analysis_days` counts the calls of a workspace per day.

---

### 3.5. Module 5: Notification (`notification`)

#### Table `deadline_risk_pending` *(V97, V98 in `service-notification`)*
LOW and MEDIUM deadline alerts wait here for the digest time of their recipient. Primary key `(recipient_id, task_id, due_date)`, with `workspace_id`, `severity`, `assigned` (assignee or watcher) and `reasons` (codes and hours, no text). A HIGH alert deletes the row of its task. Rows go with the task, the workspace and the user, and after three days at the latest. In the split stack the row of a deleted task goes at the next digest.

#### Table `ci_held_alerts` and `ci_analysis_results` *(V89, V90 in `service-notification`)*
Alerts about a failed run wait here for the analysis, so that people are told once. `ci_held_alerts` holds one row per event with `payload` and `due_at`. `ci_analysis_results` holds a result that arrived before the alert and is deleted after a day.

---

#### Table `notifications` *(V11, T-040A)*
In-app alerts and activity notifications dispatched to developers (persisted and pushed over STOMP `/user/queue/notifications`).

| Column Name | Data Type | Attributes | Description & Constraints |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Notification identifier |
| `event_id` | `UUID` | NOT NULL | Stable domain event UUID for idempotent delivery (`uq_notifications_event_recipient` with `recipient_id`) |
| `recipient_id` | `UUID` | FK, NOT NULL | References `users(id) ON DELETE CASCADE` (explicit GDPR erasure cascade exception in `V11`) |
| `workspace_id` | `UUID` | NULL | **Soft Reference** pointing to `workspaces.id` (Auth) |
| `type` | `VARCHAR(64)` | NOT NULL | Source event type (e.g. `task.created`, `task.status_changed`, `git.pr_opened`, `git.pr_merged`, `ci.failure_summarized`, `risk.deadline_flagged`) |
| `title` | `VARCHAR(255)` | NOT NULL | Short non-blank alert title (`CHECK (length(trim(title)) > 0)`) |
| `content` | `VARCHAR(4000)` | NOT NULL | Detailed message body |
| `reference_id` | `UUID` | NULL | **Soft Reference** pointing to target task or pipeline UUID |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Dispatch timestamp |
| `read_at` | `TIMESTAMPTZ` | NULL | Read timestamp; `NULL` indicates unread |
| `details` | `JSONB` | NULL | Reason codes with hours of a deadline alert, or up to 10 tasks (ID, workspace, key, title, reasons) and the total of a collected one *(V97)* |

- **Constraints:** `uq_notifications_event_recipient UNIQUE (event_id, recipient_id)`.
- **Indexes:**
  - `idx_notifications_recipient_read_created` on `(recipient_id, read_at, created_at DESC, id DESC)`.
  - `idx_notifications_recipient_created` on `(recipient_id, created_at DESC, id DESC)`.
  - `idx_notifications_retention` on `(created_at, id)`.

---

## 4. Inter-Module Data Boundary & Exchange Matrix

Golden Rule: **Zero direct SQL JOINs across module boundaries in Spring Data repositories.** Data composition is achieved via **Public API Interfaces** or **Spring Application Events**.

| Source Table | Reference Field | Target Entity (Module) | Reference Type | Integrity Mechanism & Event Protocol |
|---|---|---|---|---|
| `boards` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Board checks membership synchronously via `workspace.membership_check_requested` event / `AuthApi.isWorkspaceMember`. |
| `tasks` | `assignee_id` | `users` (Auth) | **Soft UUID** | Profile enrichment calls `AuthApi.findUser(assigneeId)`. On account deletion (`user.account_deleted`), `board_account_cleanup_jobs` sets `assignee_id = NULL`. |
| `task_comments` | `author_id` | `users` (Auth) | **Soft UUID** | Author display resolved via `AuthApi.findUser(authorId)`; anonymized to `DeletedUser.ID` on `user.account_deleted`. |
| `board_audit_events` | `actor_id` / `workspace_id` | `users` / `workspaces` (Auth) | **Soft UUID** | `actor_id` anonymized to `DeletedUser.ID` on `user.account_deleted`; workspace audit rows deleted on `workspace.deleted`. |
| `board_git_event_receipts` | `repository_id` / `workspace_id` | `repositories` (GitCI) / `workspaces` (Auth) | **Soft UUID** | Written atomically when Board consumes `git.commit_linked`, `git.pr_opened`, `git.pr_merged`. |
| `repositories` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Deleted synchronously inside `workspace.deleted` transaction (cascading Git rows, links, receipts, outbox). |
| `git_commit_task_links` / `git_pull_request_task_links` | `task_id` | `tasks` (Board) | **Soft UUID** | Resolved synchronously via `task.references_resolve_requested`; cleaned up synchronously on `task.references_removed`. |
| `ci_failures` | `related_task_id` | `tasks` (Board) | **Soft UUID** | GitCI updates projections via `ci.failure_summarized`; AI never writes GitCI-owned tables directly. |
| `ci_failure_resolutions` | `confirmed_by` / `approved_by` | `users` (Auth) | **Soft UUID** | Set to NULL on account deletion (`user.account_deleted`, or the erasure call of Auth in the split). The text stays. |
| `ai_ci_summaries` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Populated from `ci.failure_detected`; MCP `lookupCiFailure` checks workspace membership before serving. |
| `ai_task_completions` / `ai_deadline_risk_flags` | `task_id` / `workspace_id` / `assignee_id` | `tasks` (Board) / `workspaces`, `users` (Auth) | **Soft UUID** | Cleaned synchronously on `task.references_removed` and `workspace.deleted`; daily purge removes expired rows. |
| `notifications` | `recipient_id` | `users` (Auth) | **FK CASCADE (V11)** | Explicit GDPR cascade exception; Notification consumes `task.created`, `task.status_changed`, `git.pr_opened`, `git.pr_merged`, `ci.failure_summarized`, `risk.deadline_flagged`. |
| `notifications` | `workspace_id` / `reference_id` | `workspaces` (Auth) / `tasks`, `ci_pipelines` | **Soft UUID** | Used for workspace scoping and client deep-linking to task modals or CI failure details. |

---

## 5. Indexing & Query Performance Strategy

To ensure sub-100ms response times without physical relational joins across boundaries:

### 5.1. Unique & Partial Unique Indexes
- `users(email)`, `workspaces(slug)`, `workspace_members(workspace_id, user_id)`: Auth identity and membership uniqueness.
- `verification_tokens(token_hash)` and partial `uq_verification_tokens_open_password_reset`: Single-use token lookup and one open reset link per user.
- `workspace_invitations(token_hash)` and partial `uq_workspace_invitations_open`: One pending invitation per `(workspace_id, email)`.
- `personal_access_tokens(token_prefix)` & `(token_hash)`: Fast constant-time PAT lookup.
- `user_identities(provider, provider_user_id)` & `(user_id, provider)`: 1:1 provider-account binding.
- `tasks(key_workspace_id, task_number)`: Workspace-scoped human-readable task keys (`T-001`..`T-9999`).
- `repositories(workspace_id, provider, remote_repo_id)`, `git_commits(repository_id, sha)`, `pull_requests(repository_id, pr_number)`, `ci_pipelines(repository_id, pipeline_id, run_attempt)`, `ci_failures(pipeline_id, failure_key)`: Git & CI idempotency keys.
- `github_webhook_receipts(repository_id, delivery_id)` & `(repository_id, payload_sha256)`: Webhook deduplication.
- `notifications(event_id, recipient_id)`: Idempotent notification delivery.

### 5.2. Hierarchy, Activity & Outbox Polling Indexes
- `columns(board_id, position)` & `tasks(column_id, position)`: Ordered Kanban rendering and drag-and-drop reordering.
- `task_comments(task_id, created_at ASC)`: Sequential task discussion timeline.
- `board_audit_events(workspace_id, created_at DESC)` & `(resource_type, resource_id, created_at DESC)`: Paginated board/task activity feeds (`T-052`).
- `pull_requests(repository_id, head_sha) WHERE head_sha IS NOT NULL`: Accurate CI-to-PR head commit correlation (`V24`).
- `ci_pipelines(repository_id, status)` & `(repository_id, commit_sha)`: CI status triage and commit correlation.
- Partial outbox/job polling indexes on `git_domain_event_outbox`, `ci_log_fetch_jobs`, `ci_failure_event_outbox`, and `board_account_cleanup_jobs`: Keep `FOR UPDATE SKIP LOCKED` scans small regardless of historical `PUBLISHED` volume.

### 5.3. Soft Reference & Read-Path Indexes
- `tasks(assignee_id)` & `tasks(due_date)`: Assignee lookup and hourly deadline-risk scanning.
- `git_commit_task_links(task_id)`, `git_pull_request_task_links(task_id)`, `ci_failures(related_task_id)`: Batched task Git/CI summaries (`T-026`).
- `ai_ci_summaries(workspace_id, provider_run_id, run_attempt DESC, created_at DESC)`: MCP `lookupCiFailure` lookup (`V20`).
- `ai_task_completions(workspace_id, completed_at)` & `ai_deadline_risk_flags(workspace_id)`: Workspace pace calculation and cleanup (`V23`).
- `notifications(recipient_id, read_at, created_at DESC, id DESC)`: Unread count and cursor/paginated notification inbox (`V11`).

---

## 6. Selected Flyway migrations (V1–V27 and V45)

All migrations live in `backend/app/src/main/resources/db/migration/` and are immutable once merged to `develop`. Version numbers are claimed in merge order (`V<max on origin/develop + 1>__<snake_case>.sql`).

| Version | Script | Module(s) | Summary of Changes |
|---|---|---|---|
| `V1` | `V1__init_schema.sql` | Auth | `pgcrypto`, `users`, `workspaces`, `workspace_members` |
| `V2` | `V2__board_schema.sql` | Board | `boards`, `columns`, `tasks`, `task_comments`, `task_tags`, `task_tag_mappings` |
| `V3` | `V3__board_audit_events.sql` | Board | `board_audit_events` for Board & Column mutations |
| `V4` | `V4__task_audit_events.sql` | Board | Extends `board_audit_events` for `TASK`, `MOVE`, `source_column_id`, `destination_column_id` |
| `V5` | `V5__task_version_for_optimistic_updates.sql` | Board | Adds `tasks.version` for ETag (`If-Match`) optimistic locking |
| `V6` | `V6__gitci_schema.sql` | GitCI | `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures` |
| `V7` | `V7__auth_email_verification.sql` | Auth | `users.status`, `users.email_verified_at`, `verification_tokens` |
| `V8` | `V8__auth_workspace_invitations.sql` | Auth | `workspace_invitations` |
| `V9` | `V9__auth_personal_access_tokens.sql` | Auth | `personal_access_tokens` (MCP auth) |
| `V10` | `V10__auth_password_reset_token_type.sql` | Auth | `PASSWORD_RESET` token type, `users.token_version`, `users.password_changed_at` |
| `V11` | `V11__notification_schema.sql` | Notification | `notifications` (with `event_id`, `read_at`, recipient FK `ON DELETE CASCADE`) |
| `V12` | `V12__account_deletion.sql` | Auth, Board | `account_deletion_audit`, `board_account_cleanup_jobs` |
| `V13` | `V13__github_webhook_receipts.sql` | GitCI | `github_webhook_receipts` |
| `V14` | `V14__ai_ci_summaries.sql` | AI | `ai_ci_summaries` |
| `V15` | `V15__board_task_keys.sql` | Board | `board_task_key_counters`, `tasks.key_workspace_id`, `tasks.task_number`, immutability triggers |
| `V16` | `V16__git_task_associations.sql` | GitCI | `git_commit_task_links`, `git_pull_request_task_links`, `pull_requests.source_fingerprint` |
| `V17` | `V17__git_domain_event_outbox.sql` | GitCI | `git_domain_event_outbox` |
| `V18` | `V18__git_task_transitions.sql` | GitCI, Board | `git_domain_event_outbox.workspace_id`, `tasks.last_manual_status_changed_at`, `board_git_event_receipts`, `board_audit_events.cause` & `source_event_id` |
| `V19` | `V19__ci_failure_ingestion.sql` | GitCI | Nullable `ci_pipelines.branch`, `failure_event_enqueued`, `ci_failures.log_*`, `ci_log_fetch_jobs`, `ci_failure_event_outbox` |
| `V20` | `V20__ai_ci_summaries_workspace.sql` | AI | `ai_ci_summaries.workspace_id`, `provider_run_id`, `run_attempt` |
| `V21` | `V21__auth_github_identity.sql` | Auth | Nullable `users.password_hash`, `user_identities`, `user_identity_emails`, `oauth_flows`, `OAUTH_HANDOFF`/`OAUTH_REAUTH` token types |
| `V22` | `V22__gitci_outbox_actor_github_id.sql` | GitCI | `git_domain_event_outbox.actor_github_id` |
| `V23` | `V23__ai_deadline_risk.sql` | AI | `ai_task_completions`, `ai_deadline_risk_flags` |
| `V24` | `V24__pull_request_head_sha.sql` | GitCI | `pull_requests.head_sha`, `pull_requests.head_sha_updated_at` |
| `V27` | `V27__task_comment_mentions.sql` | Board | `task_comment_mentions` (comment FK cascade, unique comment/user ranges) |
| `V45` | `V45__refresh_tokens.sql` | Auth | `refresh_tokens` (single-use refresh-token rotation, family revocation, daily expiry purge) |
| `V65` | `V65__auth_mobile_oauth_link_reauth.sql` | Auth | Mobile `LINK`/`REAUTH` flows, `oauth_mobile_completions` |
| `V66` | `V66__gitci_repository_disconnect.sql` | GitCI | `repositories.disconnected_at`, relaxed `ck_repositories_secret_source` |
| `V79` | `V79__gitci_failure_resolutions.sql` | GitCI | `ci_failure_resolutions` |
| `V81` | `V81__ai_answer_outcomes.sql` (service-ai: `V82`) | AI | `ai_answer_outcomes` |
| `V83` | `V83__gitci_ci_failure_context_and_team_fixes.sql` (service-gitci: `V84`) | GitCI | `ci_pipelines.workflow_id`, `ci_failure_resolutions.sign/cause/reference/verified_at`, `ci_fix_prompt_dismissals` |
| `V85` | `V85__ai_ci_analyses.sql` (service-ai: `V86`) | AI | `ai_ci_analyses`, `ai_ci_analysis_settings`, `ai_ci_analysis_days` |
| `V87` | `V87__board_comment_attachments.sql` (service-board: `V88`) | Board | `task_attachments.comment_id` |
| `V89` | `V89__notification_ci_held_alerts.sql` (service-notification: `V90`) | Notification | `ci_held_alerts`, `ci_analysis_results` |
| `V91` | `V91__ai_task_summaries.sql` (service-ai: `V92`) | AI | `ai_task_summaries` |
| `V93` | `V93__board_plan_receipts.sql` (service-board: `V94`) | Board | `board_plan_receipts` |
| `V95` | `V95__gitci_failure_evidence.sql` (service-gitci: `V96`) | GitCI | `ci_failures.evidence` |
| `V97` | `V97__notification_deadline_digest.sql` (service-notification: `V98`) | Notification | `deadline_risk_pending`, `notifications.details` |

---

## 7. Tables covered by the selected migrations

| Module | Applied Migrations | Owned Tables | Count |
|---|---|---|---|
| **Auth** | `V1`, `V7`, `V8`, `V9`, `V10`, `V12`, `V21`, `V45`, `V65` | `users`, `workspaces`, `workspace_members`, `verification_tokens`, `workspace_invitations`, `personal_access_tokens`, `user_identities`, `user_identity_emails`, `oauth_flows`, `account_deletion_audit`, `refresh_tokens`, `oauth_mobile_completions` | 12 |
| **Board** | `V2`, `V3`, `V4`, `V5`, `V12`, `V15`, `V18`, `V27`, `V93` | `boards`, `columns`, `tasks`, `task_comments`, `task_comment_mentions`, `task_tags`, `task_tag_mappings`, `board_audit_events`, `board_account_cleanup_jobs`, `board_task_key_counters`, `board_git_event_receipts`, `board_plan_receipts` | 12 |
| **Git & CI** | `V6`, `V13`, `V16`, `V17`, `V18`, `V19`, `V22`, `V24`, `V66`, `V79`, `V83`, `V95` | `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures`, `github_webhook_receipts`, `git_commit_task_links`, `git_pull_request_task_links`, `git_domain_event_outbox`, `ci_log_fetch_jobs`, `ci_failure_event_outbox`, `ci_failure_resolutions`, `ci_fix_prompt_dismissals` | 13 |
| **AI** | `V14`, `V20`, `V23`, `V81`, `V85`, `V91` | `ai_ci_summaries`, `ai_task_completions`, `ai_deadline_risk_flags`, `ai_answer_outcomes`, `ai_ci_analyses`, `ai_ci_analysis_settings`, `ai_ci_analysis_days`, `ai_task_summaries` | 8 |
| **Notification** | `V11`, `V89`, `V97` | `notifications`, `ci_held_alerts`, `ci_analysis_results`, `deadline_risk_pending` | 4 |
| **Total** | **V1–V27, V45, V79, V81, V83, V85, V89, V91, V93, V95 and V97** | **Tables listed above** | **48** |
