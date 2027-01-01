# Proposal

## Why

The deadline alert says only "your task has a deadline risk", and every level is sent on its own. This is the second half of the approved group 4 in `docs/reviews/AI_REDESIGN_DESIGN_2027-01-01_VI.md`; the first half is `ai-deadline-risk-labels`.

## What Changes

- The hourly scan uses the same rules as the labels: points, priority, blocking tasks and failed CI.
- The alert carries reason codes and hours. The inbox shows the reason in the reader's language.
- A HIGH alert is sent at once. MEDIUM and LOW are collected and sent to each person once a day.
- Unassigned tasks still get no alert.

Trello card: none yet. Author: Tien Lam (@tienlam15). Acceptance, from the approved design: the reason is shown in the reader's language; high at once, the rest once a day for each person; written apart from the holding of CI alerts.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `deadline-risk-detection`: new inputs, reason codes and daily collection

## Impact

- `ai-impl` (`risk`), `service-ai`, `notification-impl`, `notification-api`, `service-notification`: owner Tien.
- `board-api`, `board-impl`, `service-board` (due-task read with priority, points and blocked): owner Xuan, needs his OK.
- `common` (`RiskDeadlineFlaggedEvent`), `backend/split` payload, two migrations, inbox in the frontend.

Out of scope: holding of CI alerts, which another session designs; digest e-mail; pull requests and total open work as inputs. Start after the defence on 2027-01-04 and after `ai-deadline-risk-labels`.
