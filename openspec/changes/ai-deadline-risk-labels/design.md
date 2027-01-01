# Design

## Context

`DeadlineRiskRules.evaluate` takes a `TaskDeadlineCandidate` (due date, status, assignee). `ProjectFacts` holds due instant, status, priority, points and blockers of up to 2,000 tasks, and `AskFacts` adds Git data. `ProjectDigest.atRisk` orders tasks by its own rule.

## Goals / Non-Goals

**Goals:** one set of rules for labels, the panel and later the alerts.

**Non-Goals:** learning from history; storing labels.

## Decisions

- **Compute on read, no table.** The facts are already loaded for the panel. A stored label would need removal on every task, link and CI change. Alternative: show `ai_deadline_risk_flags`. Rejected: they hold assigned tasks only, never go down and have no reason.
- **`RiskInput` record** (due, status, priority, points, blocked, ciFailed) becomes the input of the rules. The scan builds it with the new fields empty, so its results do not change in this change; its tests must pass unedited.
- **Rules**, all values in `devflow.ai.risk`:
  1. The existing rules give a first severity.
  2. A task in progress or in review that has at least `large-points` (5) or priority URGENT and is due within `early-days` (3) calendar days is at least MEDIUM. Calendar days in the reader's zone, so that a task due late on 3 January is labelled all day on 31 December; the other limits stay in hours.
  3. An unfinished blocking task or a failed CI run raises an existing severity by one level, once, up to HIGH. Neither creates a risk for a task that is otherwise on time. This reading of "raises by one level" is an assumption to confirm in review.
- **Reasons are codes with a number of hours:** `OVERDUE`, `NOT_STARTED`, `NOT_FINISHED`, `SLOW_PACE`, `LARGE`, `URGENT`, `BLOCKED`, `CI_FAILED`. The client writes the sentence in the reader's language. The first code is the time reason.
- **A label has no overdue limit.** The scan stops after three days so that it does not repeat itself; a label on an overdue task stays true.
- **Route:** `GET /api/v1/ai/deadline-risks?workspaceId=&boardId=&timeZone=` returns `{gitKnown, items: [{taskId, severity, reasons: [{code, hours}]}]}`, only tasks at risk, most severe first. It needs a row in `AppendixDRouteMatrix` with new expected counts. `AiFeatures` gets `riskLabels`.
- **Panel:** `ProjectHome` gets `atRisk` (count) and up to five tasks with severity and reasons. It uses the facts that are already loaded.
- **Client:** the board asks once after it has loaded and again after a task change, at most every 30 seconds. An error or 404 shows no label and no message. The label is text with an icon, not colour alone.
- **Pace** uses the stored completions. When they cannot be read, only `SLOW_PACE` is left out.

Security: membership before any read; a board of another workspace is 404. Limit: the existing 60 lookups per user and minute, in its own bucket so that labels cannot use up questions. Logs hold counts and IDs only. Metrics: `devflow.ai.risk_labels{severity}` and the HTTP timer.

Resilience: unreadable Git gives `gitKnown=false` and labels without `CI_FAILED`. Unreadable Board gives 503.

## Risks / Trade-offs

- [Too many labels make them worthless] → record the share of open tasks with a label on the demo data; above 30% the values are reviewed with the owner.
- [Each board view reads the facts of the workspace] → the 30 second limit; measured 0.1 s before.
- [Label and alert differ until the second change] → alerts come later than labels, never the other way round.
