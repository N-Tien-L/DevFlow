# Proposal

## Why

A board made from a description has poorer tasks than a plan: no priority and no checklist. A refused answer is asked for again without saying what was wrong, a starter task can land in a finished column, and the member waits about 12 seconds with one line of text.

## What Changes

- Starter tasks have an optional priority and up to five checklist items, which can be edited and are saved with the board.
- A second attempt tells the model which rule was broken.
- Starter tasks are never placed in a column of finished work.
- "Today" is a day in the time zone of the member.
- While waiting, the dialog shows the time passed and what the member will get, and can be cancelled.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` section 3.7.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `ai-task-summary-and-board-generation`: content of a board draft and waiting for it

## Impact

- `ai-api`, `ai-impl` (`draft`): owner Tien.
- `board-api`, `board-impl` (`from-draft`): owner Xuan, needs his OK.
- Frontend: `AiBoardDraftModal.tsx`.
- No migration, route or event.

Out of scope: comparing with existing boards, points, people, and streaming of partial drafts.
