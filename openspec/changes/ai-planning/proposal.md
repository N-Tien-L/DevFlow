## Why

A breakdown repeats tasks that the board already has, plans vague requests as if they were clear, and its checklist ends up as text in the description. Tasks are saved one by one, so a retry can create them twice.

## What Changes

- Similar tasks are found by code before any model call. The user opens one or plans anyway.
- The model gets at most five similar tasks. It returns one to six tasks, or up to three questions for a vague request. It never guesses points.
- One table to review: choose tasks, edit title, person, due date, sprint, priority. All chosen tasks are created together, once.
- A board draft takes an optional team size and deadline.
- New flag `devflow.ai.planning.enabled` (`DEVFLOW_AI_PLANNING_ENABLED`). Off keeps today's breakdown.

## Capabilities

### New Capabilities
- `work-planning`: from a request to reviewed tasks without repeats

## Impact

`ai-impl` (`plan`), `board-impl` (`planned-tasks`, table `board_plan_receipts`), route matrix, frontend panel, board and task dialog.
