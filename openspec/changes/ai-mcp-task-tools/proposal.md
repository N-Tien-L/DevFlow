# Proposal

## Why

Coding assistants use DevFlow over MCP, but `getMyTasks` leaves out the task key that a commit needs, no tool reads what a task is about, and `queryProject` always sends the whole board to a model, even for questions that rules answer exactly.

## What Changes

- `getMyTasks` adds the task key, priority and whether the task is blocked.
- New read-only tool `getTask` returns one task with description, checklist, blocking tasks and pull request. It uses no model.
- `queryProject` asks the rules first. Only a question that they do not understand goes to the earlier project QA.
- `queryProject` accepts an optional time zone.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` section 3.9.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `mcp-server`: fields of `getMyTasks`, rules first in `queryProject`, new tool `getTask`

## Impact

- `ai-api` (`MyTask`), `ai-impl` (`mcp`, `tasks`, `ask`), `service-ai` (`AiMcpReads`): owner Tien.
- `docs/MCP_CLIENT_SETUP.md`.
- No migration, event or change in Board.

Out of scope: tools that write, `lookupCiFailure`, `lookupTaskFailure`, removal of the earlier project QA. Needs `findTaskChecklistItems` from `ai-task-context`.
