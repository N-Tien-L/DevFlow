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
- At most one alert per task, assignee, severity and due date, even across restarts and concurrent runs.
- A bounded job cost.

**Non-Goals:**
- An LLM in the loop.
- Sprint risk.
- Changing the notification consumer or the event shape.

## Decisions

### D1. Read candidates through one new BoardApi method (Pattern B)
Add `List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit)` to `board-api`. The DTO `TaskDeadlineCandidate` is a record in `board-api` with `taskId`, `workspaceId`, `assigneeId`, `dueDate` (Instant) and `statusCategory`. It has no title, because the rules never need user text.
- `board-impl` implements it with one indexed query. The filters are: `due_date` in range (both bounds inclusive), `assignee_id IS NOT NULL`, column category `<> 'DONE'`, the board is not archived (`boards.is_archived = false`), and the order is `due_date ASC, id ASC` with a limit. Tasks are hard-deleted, so "not deleted" needs no column. The method rejects a null or inverted range and a limit outside 1..5000.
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
| `pace-retention` | 30d (age of the pace rows the daily purge deletes) |
| `pace-purge-cron` | `0 40 3 * * *` UTC (the daily purge of old pace rows and expired flags) |

The LOW rule applies when `openDueInWindow > completions(paceWindow) × lookAhead / paceWindow`, and only if `completions > 0`. The `reason` comes from an enum of fixed templates, so it never holds user text.

`openDueInWindow` is counted per workspace from the candidates read in the same run: assigned, open tasks due between `now` and `now + lookAhead`, within the per-run cap. Unassigned tasks and tasks beyond the cap are not counted. That undercount only makes LOW less likely, and it avoids a second Board query.

### D3. Completion pace table
The new table `ai_task_completions(task_id UUID PK, workspace_id UUID NOT NULL, completed_at TIMESTAMPTZ NOT NULL)` has an index on `(workspace_id, completed_at)`.
- `on(TaskStatusChangedEvent)` records the row when `newStatusCategory = DONE`, and deletes it when the old category was DONE and the new one is not. A move that does neither (most moves) returns before any transaction is opened, so it never borrows a second pooled connection.
- The record is portable SQL: `INSERT … ON CONFLICT DO NOTHING`, then `UPDATE … SET completed_at = ? WHERE task_id = ? AND completed_at < ?`. Concurrent inserts of one task never fail, and a late handler of an older completion never moves the timestamp back.
- Both directions re-read the task with `BoardApi.findTask` inside the write's own transaction. A completion is recorded only if Board still shows the task in DONE, and deleted only if Board no longer does. Handlers of two quick moves of the same task run on separate request threads and can finish out of order: without the check, a late "into DONE" handler running after the reopen would leave a reopened task counted as done, and a late "out of DONE" handler running after a re-completion would delete a valid row. The check also skips a task that was deleted meanwhile. The read must not run in the after-commit callback itself: there it would join Board's committed persistence context and see the cached entity, not a later move. The remaining window (a move committed between the check and the write) is a few milliseconds and only misstates the pace by one.
- A daily purge removes rows older than `pace-retention` (30 days).
- The pace is `count(*) WHERE workspace_id = ? AND completed_at > now - paceWindow`, with a 10 s timeout. It is read only when LOW could still apply (a TODO task that no stronger rule matched), at most once per workspace per run, and cached in a map for that run. A failed read skips LOW for that workspace and makes the run `partial`. HIGH and MEDIUM never depend on it.

**Listener phase:** the `TaskStatusChangedEvent` handler moves from a plain `@EventListener` to `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`. Its write runs in a `REQUIRES_NEW` transaction, so only committed board moves count.
- A failed write is caught and counted (`devflow.task.events.consume{consumer=ai,outcome=failure}`). It can never affect the board move.
- A crash between the board commit and the pace write loses one completion. The pace is then slightly low, which only makes LOW less likely. That loss is acceptable, so no outbox is used.

Alternative considered: keeping the plain `@EventListener` with `REQUIRES_NEW`. Rejected: the pace row would commit even if the board transaction later rolled back.

### D4. Flag de-duplication table and publish ordering
The new table `ai_deadline_risk_flags(task_id UUID, due_date TIMESTAMPTZ, assignee_id UUID, workspace_id UUID NOT NULL, severity VARCHAR(10) NOT NULL, severity_rank SMALLINT NOT NULL, flagged_at TIMESTAMPTZ NOT NULL)` has `PRIMARY KEY (task_id, due_date, assignee_id)`, an index on `workspace_id`, and a CHECK on the severity values.
- The assignee is part of the key so that a reassigned task alerts its new assignee: Board publishes no event on reassignment, and Notification delivers to the current assignee. Each assignee is alerted at most once per severity, so a task passed back and forth alerts each person once.

For each candidate that is at risk:
1. In one short `REQUIRES_NEW` transaction (10 s timeout), run `INSERT … ON CONFLICT (task_id, due_date, assignee_id) DO UPDATE SET severity = EXCLUDED.severity, severity_rank = EXCLUDED.severity_rank, flagged_at = EXCLUDED.flagged_at WHERE ai_deadline_risk_flags.severity_rank < EXCLUDED.severity_rank`.
2. Commit, which returns the connection to the pool.
3. Only if a row was inserted or updated (affected rows = 1), publish `RiskDeadlineFlaggedEvent` outside any transaction. Notification's listener (`AFTER_COMMIT, fallbackExecution = true`) delivers at once. Its own `REQUIRES_NEW` delivery transaction therefore never waits for a second pooled connection while the flag's connection is held.

**Guarantees:**
- The database decides the race, so two concurrent runs publish at most once.
- After a crash between commit and delivery, the notification is lost, but it is never duplicated.
- That loss is accepted: this event is advisory and its loss corrupts no other module's state. So no outbox is used (module-boundaries Pattern A, not the durable variant).

**Retention:** the daily purge job also deletes flags with `due_date < now − overdue-lookback − 1 day`. The scan's lower bound is `now − overdue-lookback`, so such a flag can no longer de-duplicate anything. The one-day margin keeps any flag that a scan still running (or started just before the purge) may evaluate, so a purge overlapping a scan cannot let the same alert go out twice. This bounds the table: it clears rows left by due-date changes and reassignments (including the id of an assignee whose account was later deleted) and rows written by a scan that raced a task or workspace deletion (Notification drops those alerts, because the task or membership is gone).

Alternative considered: an in-memory set of flagged tasks. It is lost on restart, which causes duplicate alerts. Rejected.

### D5. Scheduling and bounds
`DeadlineRiskScanJob` runs `@Scheduled(cron = "${devflow.ai.risk.cron:0 15 * * * *}", zone = "UTC")`, behind `devflow.ai.risk.enabled` (env `AI_RISK_SCAN_ENABLED`, default `true`).
- It reads at most `max-tasks-per-run` (default 500) candidates in one call. It asks for one extra row, so a run that hit the cap (`partial`) can be told apart from one that read exactly the cap (`success`).
- It checks the time budget (`time-budget`, default 30s) between tasks. The Board candidate read has its own 10 s timeout, so a stuck query cannot hold the scan (and its overlap guard) forever.
- An `AtomicBoolean` guard skips a run if the previous one is still going.
- `@Scheduled` falls back to the application's single shared scheduler thread, which also drives the Git and CI outbox pollers. So the trigger only hands the run to the job's own single worker thread, which has no queue. A trigger that arrives while a run is going is skipped and counted as outcome `skipped`.
- Each flag transaction has a 10 s timeout, row-lock wait included. A timeout fails only that task, and the run records `partial`.
- On shutdown it stops before the next task and waits up to 15 s for the current one (one flag and its delivery) before interrupting, so a flag that just committed still reaches Notification.
- Each run puts a fresh `correlationId` in the MDC, so its per-task and Notification logs can be joined.
- It runs on its own worker thread with no `SecurityContext`. That is fine: Notification's `currentActor()` returns null, and `actorId` is not set.

### D6. Events (all existing, none changed)
| Event | Producer | Consumer(s) | Pattern |
|---|---|---|---|
| `RiskDeadlineFlaggedEvent` (`risk.deadline_flagged`) | `ai-impl` scan job (new producer) | `notification-impl` (existing) | published after the flag committed, outside a transaction; `@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)` runs at once |
| `TaskStatusChangedEvent` | `board-impl` | `ai-impl` pace tracking (existing listener, now after-commit) | after-commit + `REQUIRES_NEW` write |
| `TaskReferencesRemovedEvent` | `board-impl` | `ai-impl` (new): deletes flags and pace rows for the ids | synchronous, joins the deleting transaction (as gitci does) |
| `WorkspaceDeletedEvent` | `auth-impl` | `ai-impl` (new): deletes flags and pace rows of the workspace | synchronous, joins Auth's deleting transaction (as gitci's repository cleanup does), so a crash cannot leave the rows behind |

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
  - `devflow.ai.risk_scan.failures{stage=flag|pace}` (counter), so a run that fails every task is not mistaken for a healthy capped run
  - `devflow.ai.risk_purge{data=completions|flags, outcome}` (counter); each purge runs and fails on its own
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
2. **Rollback:** set `AI_RISK_SCAN_ENABLED=false`, or redeploy the previous jar. The switch stops the scan, so no flags and no alerts. Pace tracking and the daily purge keep running on purpose. Stopping pace tracking would undercount completions after re-enabling, which makes LOW fire *more*, and the purge is retention. Pace tracking touches the database only on moves into or out of DONE. The tables are harmless when unused.
