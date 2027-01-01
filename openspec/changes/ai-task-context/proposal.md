# Proposal

## Why

A free question about a task cannot be answered from facts that DevFlow has: the model never gets the assignee, priority, points, sprint, checklist or the names of the blocking tasks. The same panel knows the blockers in its "what blocks this" card, so it contradicts itself.

## What Changes

- The assistant gets the assignees, priority, points, sprint, checklist with ticked state, and the blocking tasks by key and title.
- The due date and the current time are given in the reader's time zone instead of the UTC day.
- When Git, CI, comments or the checklist cannot be read, the model is told that they are unknown.
- An answer that names a task key or pull request that was not in the data is refused and asked for once more.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` section 3.3.

Acceptance, from that review: "ai làm thẻ này?", "còn bước nào?" and "thẻ nào đang chặn?" are answered correctly from the data of the task.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `task-assistant`: what a question about a task is answered from, and what is checked. Introduced by the merged change `ai-task-help`, which has to be archived first.

## Impact

- `ai-api`, `ai-impl` (`assistant`), `service-ai` (`AiOwnerReads`): owner Tien.
- `board-api`, `board-impl`, `service-board` (one new internal read: checklist items with ticked state): owner Xuan, needs his OK.
- Frontend: the time zone in the action request.
- No migration, no public route, no event.

Out of scope: `EXPLAIN_MORE`, `DRAFT_FIX`, CI analysis and every CI prompt. They keep their behaviour; they only receive the fuller task block. Answering simple facts without a model is also left out, because the trained intent model decides that.
