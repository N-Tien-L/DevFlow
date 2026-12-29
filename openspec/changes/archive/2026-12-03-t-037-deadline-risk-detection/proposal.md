# Proposal

- **Author:** Tien Lam (@tienlam15)
- **Trello:** [T-037: Implement Deadline Risk Detection and Publish risk.deadline_flagged](https://trello.com/c/Gp24d8ku)

## Why

PRODUCT_SPEC 5.2b promises proactive deadline risk alerts, a Should-have, but nothing produces them yet:

- `risk.deadline_flagged` (`RiskDeadlineFlaggedEvent`) already exists in `common`.
- Notification already consumes it (T-040A).
- `AiEventListeners` still has only TODOs where the risk tracking should go.

All dependencies are merged (T-030, T-040A), so the alert pipeline only lacks its producer.

Acceptance criteria from the card:
- A task that is close to its due date without progress is flagged with an appropriate severity.
- The same task at the same severity is never flagged twice.
- The risk rules have unit tests.

## What Changes

- **Periodic scan.** A scan in the AI module finds open tasks with a due date inside the look-ahead window. It assigns a severity using deterministic rules: time left, the task's status category, and the workspace's recent completion pace. It publishes `RiskDeadlineFlaggedEvent` for each newly flagged task.
- **Completion pace.** The AI module tracks recent completions per workspace from `task.status_changed` events.
- **De-duplication.** Each task is flagged once per assignee, severity and due date. A task may escalate to a higher severity, never de-escalate, and is re-evaluated when its due date or assignee changes.
- **Rules first, no LLM.** The `reason` text is a deterministic template. Notification does not display `reason` today, so an LLM-written reason would only add cost.
- **Bounded run.** Each scan run is bounded in time and task count, and is observable through `devflow.ai.risk_flagged{severity}` and a scan timer and outcome counter.
- **Cleanup.** The AI module's risk and pace data is deleted when tasks or workspaces are deleted.

## Capabilities

### New Capabilities
- `deadline-risk-detection`: which open tasks count as at risk, how severity is assigned, de-duplication and escalation, the scan's limits, and the `risk.deadline_flagged` event it emits.

### Modified Capabilities
_None._ `openspec/specs/` is empty. Notification's consumption of the event already exists and does not change.

## Impact

**Modules and owners** (AGENTS.md 1.1):

| Module | Change | Owner |
|---|---|---|
| `ai-impl` | Scan job, rule engine, completion-pace tracking from `TaskStatusChangedEvent`, flag de-duplication, cleanup listeners, metrics | Tien |
| `board-api` / `board-impl` | One additive read method on `BoardApi`: open tasks due before a cutoff, bounded. Xuan reviews it. No board behaviour changes. | **Xuan** |
| `common` | No change. `RiskDeadlineFlaggedEvent` and `EventTypes.RISK_DEADLINE_FLAGGED` are reused as they are. | — |
| `notification-impl` | No change. The existing consumer delivers to the task's assignee. | Tien |

**Other impact:**
- **Schema:** one Flyway migration adds two tables owned by AI. The number is the next free number at merge.
- **Config:** new `devflow.ai.risk.*` properties (enabled flag, cron, thresholds, limits).

**Out of scope:**
- Sprint-level risk: there is no sprint model. `sprintId` stays `null`.
- LLM-generated explanations.
- Showing `reason` in the notification UI.
- Email or push delivery.
- A per-user opt-out.
- Risk shown on task cards in the frontend.
