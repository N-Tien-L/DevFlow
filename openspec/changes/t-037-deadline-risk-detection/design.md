# Design

## Context

What is on `origin/develop` today:

- **Event.** `RiskDeadlineFlaggedEvent(taskId, sprintId, reason, severity, occurredAt)` is a record in `common`, typed `risk.deadline_flagged`.
- **Notification consumer.** `NotificationEventListeners.on(RiskDeadlineFlaggedEvent)` is `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`.
  - It resolves the task through `BoardApi.findTask`, delivers to the assignee if they are still a member, and shows a fixed text.
  - Its de-dup id comes from `legacyEventId(event)`, which includes `occurredAt`. Two publishes for the same task therefore create two notifications, so de-duplication has to happen in the producer.
- **AI listeners.** `AiEventListeners` already listens to `TaskCreatedEvent` and `TaskStatusChangedEvent`. The status event carries `workspaceId`, `newStatusCategory`, `oldStatusCategory` and `eventId`. Both handlers are TODOs.
- **Board data.** `BoardApi` offers `findTasksByProject(workspaceId)` and `findTask(taskId)`. `tasks.due_date` is `TIMESTAMPTZ` with an index (`idx_tasks_due_date`). `TaskSummary.dueDate` is a `LocalDate` (UTC).
- **Board events.** Board publishes no event when a due date changes, so the AI module cannot keep its own due-date projection.
- **Deletion events.** Board publishes `TaskReferencesRemovedEvent` inside the deleting transaction, and its consumers must join that transaction (gitci does this in `GitTaskReferenceCleanup`). `WorkspaceDeletedEvent` exists.
- **Scheduling.** `@EnableScheduling` is already active (auth and board configs). The app runs as a single instance.

## Goals / Non-Goals

**Goals:**
- Deterministic, unit-testable rules.
- At most one alert per task, severity and due date, even across restarts and concurrent runs.
- A bounded job cost.

**Non-Goals:**
- An LLM in the loop.
- Sprint risk.
- Changing the notification consumer or the event shape.

## Decisions

### D1. Read candidates through one new BoardApi method (Pattern B)
Add `List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit)` to `board-api`. The DTO `TaskDeadlineCandidate` is a record in `board-api` with `taskId`, `workspaceId`, `assigneeId`, `dueDate` (Instant) and `statusCategory`. It has no title, because the rules never need user text.
- `board-impl` implements it with one indexed query. The filters are: `due_date` in range, `assignee_id IS NOT NULL`, column category `<> 'DONE'`, the task is not deleted, and the order is `due_date ASC` with a limit.
- **Why a new method:** `findTasksByProject` per workspace would scan every workspace's tasks every hour. Due dates have no change event, so an AI-side projection would go stale.
- **Ownership:** this is an additive read-only change in Xuan's module. Xuan reviews it, and the PR calls it out.

Alternatives considered:
- Iterating workspaces through `AuthApi` plus `findTasksByProject`: O(all tasks) per run. Rejected.
- Adding a `task.updated` event with the due date: a larger board change. Rejected for this ticket.

### D2. Rule engine is a pure function
`DeadlineRiskRules.evaluate(candidate, now, workspacePace, openDueInWindow) → Optional<Severity>` is a pure function: no I/O and an injected `Clock`. That keeps the acceptance criterion "risk rules have unit tests" trivial and exhaustive.

The thresholds live in `devflow.ai.risk.*`:

| Property | Default |
|---|---|
| `high-within` | 24h |
| `medium-within-todo` | 72h |
| `look-ahead` | 7d |
| `overdue-lookback` | 3d |
| `pace-window` | 14d |

The LOW rule applies when `openDueInWindow > completions(paceWindow) × lookAhead / paceWindow`, and only if `completions > 0`. The `reason` comes from an enum of fixed templates, so it never holds user text.

### D3. Completion pace table
The new table `ai_task_completions(task_id UUID PK, workspace_id UUID NOT NULL, completed_at TIMESTAMPTZ NOT NULL)` has an index on `(workspace_id, completed_at)`.
- `on(TaskStatusChangedEvent)` upserts the row when `newStatusCategory = DONE`, and deletes it when the old category was DONE and the new one is not.
- A daily purge removes rows older than 30 days.
- The pace is `count(*) WHERE workspace_id = ? AND completed_at > now - paceWindow`. It is computed once per workspace per run and cached in a map for that run.

**Listener phase:** the `TaskStatusChangedEvent` handler moves from a plain `@EventListener` to `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`. Its write runs in a `REQUIRES_NEW` transaction, so only committed board moves count.
- A failed write is caught and counted (`devflow.task.events.consume{consumer=ai,outcome=failure}`). It can never affect the board move.
- A crash between the board commit and the pace write loses one completion. The pace is then slightly low, which only makes LOW less likely. That loss is acceptable, so no outbox is used.

Alternative considered: keeping the plain `@EventListener` with `REQUIRES_NEW`. Rejected: the pace row would commit even if the board transaction later rolled back.

### D4. Flag de-duplication table and publish ordering
The new table `ai_deadline_risk_flags(task_id UUID, due_date TIMESTAMPTZ, workspace_id UUID NOT NULL, severity VARCHAR(10) NOT NULL, severity_rank SMALLINT NOT NULL, flagged_at TIMESTAMPTZ NOT NULL)` has `PRIMARY KEY (task_id, due_date)`, an index on `workspace_id`, and a CHECK on the severity values.

For each candidate that is at risk, one short transaction does the following:
1. Run `INSERT … ON CONFLICT (task_id, due_date) DO UPDATE SET severity = EXCLUDED.severity, severity_rank = EXCLUDED.severity_rank, flagged_at = now() WHERE ai_deadline_risk_flags.severity_rank < EXCLUDED.severity_rank`.
2. Publish `RiskDeadlineFlaggedEvent` only if a row was inserted or updated (affected rows = 1).
3. Commit. Notification's `AFTER_COMMIT` listener then delivers.

**Guarantees:**
- The database decides the race, so two concurrent runs publish at most once.
- After a crash between commit and delivery, the notification is lost, but it is never duplicated.
- That loss is accepted: this event is advisory and its loss corrupts no other module's state. So no outbox is used (module-boundaries Pattern A, not the durable variant).

Alternative considered: an in-memory set of flagged tasks. It is lost on restart, which causes duplicate alerts. Rejected.

### D5. Scheduling and bounds
`DeadlineRiskScanJob` runs `@Scheduled(cron = "${devflow.ai.risk.cron:0 15 * * * *}", zone = "UTC")`, behind `devflow.ai.risk.enabled` (env `AI_RISK_SCAN_ENABLED`, default `true`).
- It reads at most `max-tasks-per-run` (default 500) candidates in one call.
- It checks the time budget (`time-budget`, default 30s) between tasks.
- An `AtomicBoolean` guard skips a run if the previous one is still going.
- It runs on the scheduler thread with no `SecurityContext`. That is fine: Notification's `currentActor()` returns null, and `actorId` is not set.

### D6. Events (all existing, none changed)
| Event | Producer | Consumer(s) | Pattern |
|---|---|---|---|
| `RiskDeadlineFlaggedEvent` (`risk.deadline_flagged`) | `ai-impl` scan job (new producer) | `notification-impl` (existing) | after-commit (`@TransactionalEventListener AFTER_COMMIT`) |
| `TaskStatusChangedEvent` | `board-impl` | `ai-impl` pace tracking (existing listener, now after-commit) | after-commit + `REQUIRES_NEW` write |
| `TaskReferencesRemovedEvent` | `board-impl` | `ai-impl` (new): deletes flags and pace rows for the ids | synchronous, joins the deleting transaction (as gitci does) |
| `WorkspaceDeletedEvent` | `auth-impl` | `ai-impl` (new): deletes flags and pace rows of the workspace | after-commit |

### D7. Schema
- **Migration:** one migration with the "next free number" (`V<max on origin/develop + 1>__ai_deadline_risk.sql`). If T-035's migration merges first, take the number after it.
- **Contents:** both tables, owned by `ai` (ARCHITECTURE.md Section 6, DATABASE_DESIGN.md and the `ai` table ownership list in `.agents/rules/module-boundaries.md` Section 3 get the two tables added). They use raw UUIDs and have no foreign keys to board or auth tables (module-boundaries 3.2).

## Security, observability, resilience
- **Authn/authz and IDOR:** there is no user-facing endpoint. The job reads board data across workspaces only through `BoardApi`, and it publishes only task ids. Notification re-checks that the recipient is still a workspace member before delivering. Nothing is exposed over MCP or chat.
- **Input validation:** the inputs are board-owned values. The rules guard against a null due date or category and skip them (fail closed: no flag).
- **Observability:**
  - `devflow.ai.risk_flagged{severity}` (counter)
  - `devflow.ai.risk_scan{outcome}` (counter)
  - `devflow.ai.risk_scan.duration` (timer)
  - `devflow.ai.risk_scan.candidates` (summary)
  - Logs show counts and task ids only. No titles, assignee names or reasons beyond the template id.
- **Resilience:**
  - A `BoardApi` failure aborts the run (`failure`), and the next run retries.
  - The time and task budgets bound each run, and the overlap guard prevents pile-ups.
  - No outbound network calls, so no circuit breaker is needed.

## Risks / Trade-offs
- **Alert storm on the first deployment**, when many tasks are already due soon. → The overdue lookback is limited to 3 days, the LOW rule needs pace history, and the run cap is 500. Flags are recorded, so the storm happens once.
- **Pace undercounts after deployment** (no history). → LOW is skipped until completions exist (spec scenario "No pace history").
- **The BoardApi addition touches Xuan's module.** → It is additive, read-only and has its own test. It is called out in the PR for Xuan's review.
- **Hourly granularity:** a task can cross a threshold up to an hour before it is flagged. → This is acceptable for deadline alerts, and the cron is configurable.

## Migration Plan
1. Ship the migration and the code with `AI_RISK_SCAN_ENABLED=true`. The tables start empty.
2. **Rollback:** set `AI_RISK_SCAN_ENABLED=false`, or redeploy the previous jar. The tables are harmless when unused.
