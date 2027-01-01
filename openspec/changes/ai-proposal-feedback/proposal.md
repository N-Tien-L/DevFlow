# Proposal

## Why

Nobody knows whether members keep what the AI proposes. The record for it exists, but the assistant drops the answer ID and the web sends no report. A task with only a title still gets an invented checklist, and the shared summary can suggest steps that are already ticked.

## What Changes

- A checklist from the assistant carries its answer ID, and the web reports whether it was saved as proposed, changed or discarded.
- For a task with nothing but a title, the member is asked to add a description or to go on with the title. No AI turn is used for asking.
- The shared summary knows the checklist with ticked state, the due date and the unfinished blocking tasks.
- A checklist request for a missing, foreign or archived task no longer uses an AI turn.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` sections 3.4 and 3.5.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `ai-answer-outcomes`: the web reports again
- `task-assistant`: tasks without content, and the input of the summary

## Impact

- `ai-api`, `ai-impl` (`assistant`, `fix`, `summary`, `taskhelp`): owner Tien.
- Frontend: assistant cards in `ChatPanel`, `aiApi.ts`.
- No migration: the table accepts `ai_checklist` already. No route, no event.

Out of scope: `DRAFT_FIX`, suggested fixes and CI prompts; reports about comments and summaries. Needs `findTaskChecklistItems` from `ai-task-context`.
