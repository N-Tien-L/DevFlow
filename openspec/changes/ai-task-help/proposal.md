## Why

The assistant asks a model what blocks a task although the board already knows, makes the same summary again for every reader, refuses a task that only has a description, and proposes checklist items that already exist.

## What Changes

- "What is blocking this?" is answered by code from task links, CI, pull requests, due date and assignee. No model call.
- One summary for each task and language, shared by everybody who can see the task, with a hash of its input. Unchanged input is read back without a model call. Changed input is shown as old until somebody asks for a new one. Two requests at the same time cost one model call.
- A task that only has a description can be summarized.
- The checklist prompt gets the description, comments and existing items, and code drops repeated items.
- The panel of "Ask the project" gets a third scope, the open task. The scope is visible and can be changed.
- New flag `devflow.ai.task-help.enabled` (`DEVFLOW_AI_TASK_HELP_ENABLED`). Off keeps today's assistant.

## Capabilities

### New Capabilities
- `task-assistant`: facts, the shared summary and the checklist proposal of one task.

### Modified Capabilities

## Impact

- New table `ai_task_summaries` (V91 monolith, V92 AI service), erased with the task and the workspace.
- New private Board read `ai-checklist`. Three new AI routes in Appendix D.
- The CI failure analysis and the team fix are not changed.
