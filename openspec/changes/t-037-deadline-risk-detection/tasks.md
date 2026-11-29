# Tasks

## 1. Schema (D3, D4, D7)

- [ ] 1.1 Write a Testcontainers test asserting that the new migration creates:
  - `ai_task_completions` with its PK and the `(workspace_id, completed_at)` index.
  - `ai_deadline_risk_flags` with PK `(task_id, due_date)`, the severity CHECK and the `workspace_id` index.

  Verify it fails before the migration exists.
- [ ] 1.2 Add the migration as the next free number on `origin/develop`, after T-035's if that merged first, plus the JPA entities and repositories in `ai-impl`. Verify 1.1 passes and that `ddl-auto: validate` starts the app.

## 2. Board read method (D1, owner: Xuan reviews)

- [ ] 2.1 Write a `board-impl` test for `findOpenAssignedTasksDueBetween`:
  - It returns only assigned, non-DONE, non-deleted tasks in the range.
  - Results are ordered by due date ascending and the limit is respected.
  - Other workspaces' tasks appear with their own `workspaceId`.
- [ ] 2.2 Add `TaskDeadlineCandidate` and the method to `BoardApi`, implemented in `BoardService` with one indexed repository query. Verify 2.1 passes and `./gradlew :verifyModuleBoundaries` stays green.

## 3. Rule engine (D2)

- [ ] 3.1 Write table-driven unit tests for `DeadlineRiskRules` covering every spec scenario:
  - overdue → HIGH
  - TODO due in 20h → HIGH
  - IN_REVIEW due in 20h → MEDIUM
  - TODO due in 60h → MEDIUM
  - the slow-pace LOW case
  - the healthy-pace case: no flag
  - no pace history: LOW skipped
  - the boundaries exactly at the thresholds
  - null due date or category: no flag
- [ ] 3.2 Implement `DeadlineRiskRules`, `RiskReason` (fixed templates) and the `devflow.ai.risk.*` properties in `AiProperties`, with defaults in `application.yml`. Verify 3.1 passes.

## 4. Completion pace (D3)

- [ ] 4.1 Write tests:
  - A move into DONE records a completion. A move out of DONE removes it.
  - A rolled-back board transaction records nothing.
  - A failing write increments the failure metric and does not affect the board move.
  - The 30-day purge deletes old rows.
- [ ] 4.2 Change the `TaskStatusChangedEvent` handler in `AiEventListeners` to after-commit with a `REQUIRES_NEW` write, and add the purge job. Remove the pace TODOs. Verify 4.1 passes.

## 5. Flagging, de-duplication and publishing (D4)

- [ ] 5.1 Write Testcontainers tests:
  - The first HIGH publishes once; ten repeat runs publish nothing more.
  - LOW then HIGH publishes twice.
  - HIGH then MEDIUM publishes nothing.
  - A new due date publishes afresh.
  - Two concurrent flag attempts publish exactly once.
  - A failed insert publishes nothing.
- [ ] 5.2 Implement `DeadlineRiskFlagger` with the conditional upsert and publish-on-affected-row in one transaction. Verify 5.1 passes.
- [ ] 5.3 Write an integration test (`app`) that runs the scan with a task due in 20h in TODO. It asserts one "Deadline at risk" notification is delivered to the assignee after commit, and none to other members.

## 6. Scan job and bounds (D5)

- [ ] 6.1 Write tests:
  - The job is a no-op when disabled.
  - It stops at `max-tasks-per-run` and at the time budget with outcome `partial`.
  - A failing `BoardApi` gives outcome `failure` with no publish.
  - Overlapping runs are skipped.
  - The metrics `devflow.ai.risk_flagged{severity}`, `devflow.ai.risk_scan{outcome}` and the duration timer are recorded.
- [ ] 6.2 Implement `DeadlineRiskScanJob` (cron, `AI_RISK_SCAN_ENABLED`, overlap guard, budgets, metrics, logs with ids and counts only). Verify that 6.1 and 5.3 pass.

## 7. Cleanup listeners (D6)

- [ ] 7.1 Write tests:
  - `TaskReferencesRemovedEvent` deletes the flags and pace rows for those ids inside the board transaction, and a board rollback keeps them.
  - `WorkspaceDeletedEvent` deletes everything for that workspace after commit.
- [ ] 7.2 Implement the two listeners in `ai-impl`. Verify 7.1 passes.

## 8. Documentation

- [ ] 8.1 Update the docs:
  - ARCHITECTURE.md Section 4: producer, consumers and pattern of `risk.deadline_flagged`.
  - Section 6 (Data layer), DATABASE_DESIGN.md and the `ai` table ownership list in `.agents/rules/module-boundaries.md` Section 3: the two AI tables.
  - `.env.example`: `AI_RISK_SCAN_ENABLED`, with a one-line description of the rules.

  Verify the docs match the merged property names.

## 9. Verification and PR

- [ ] 9.1 Run `./gradlew check` in `backend/`, including `:verifyModuleBoundaries`. Verify it passes.
- [ ] 9.2 Run `npm run lint && npm test && npm run build` in `frontend/`. Verify they pass.
- [ ] 9.3 Run `openspec validate t-037-deadline-risk-detection --strict`. Verify it passes.
- [ ] 9.4 Start the stack with `docker compose up` and seed a task due in 20h. Verify one notification shows in the bell after the scan, triggered by a short cron in `.env`.
- [ ] 9.5 Run the `devflow-reviewer` subagent on the diff and resolve its findings. Ask Xuan to review the `BoardApi` addition.
- [ ] 9.6 Open the PR with `gh pr create --base develop`, titled `[T-037] Detect deadline risk and publish risk.deadline_flagged`. Verify CI is green.

## Workflow follow-up

- After the merge to `develop`, archive with `/openspec-archive-change`, tick the Trello checklist and move T-037 to Done.
