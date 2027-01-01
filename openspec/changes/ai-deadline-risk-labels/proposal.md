# Proposal

## Why

Deadline risk is computed but never shown, and the rules know only the due date and the status. An urgent task of eight points that is in progress is flagged one day before its due date. This is the first half of the approved group 4 in `docs/reviews/AI_REDESIGN_DESIGN_2027-01-01_VI.md`.

## What Changes

- The rules also use points, priority, unfinished blocking tasks and failed CI. They stay rules: no model, no AI turn.
- A label with its reason is shown on the task card and among "what matters" in the project panel. It is computed when it is read, so it disappears with the risk.
- Unassigned tasks get a label.
- The sprint outlook orders tasks at risk by the same severity.
- New flag `devflow.ai.risk-labels.enabled` (`DEVFLOW_AI_RISK_LABELS_ENABLED`), off until the demo and tests pass, then on by default in the same PR.

Trello card: none yet. Author: Tien Lam (@tienlam15). Acceptance, from the approved design: T-017 (urgent, 8 points, in progress, due 3 January) has a warning from 31 December; the label shows why; it disappears when the risk is gone.

## Capabilities

### New Capabilities

- `deadline-risk-labels`: shows which open tasks may miss their due date, and why

### Modified Capabilities

None. The existing scan keeps its rules and alerts until `ai-deadline-risk-alerts`.

## Impact

- `ai-api`, `ai-impl` (`risk`, `ask`), `service-ai`: owner Tien.
- `backend/split` route matrix: one new AI route.
- Frontend: `TaskCard`, `AskHome`, board page, translations.
- No migration, no event, no change in Board.

Out of scope: notifications (`ai-deadline-risk-alerts`); pull requests and the total open work of an assignee as inputs. The approved design lists those two without a rule, so the owner has to choose one first.
