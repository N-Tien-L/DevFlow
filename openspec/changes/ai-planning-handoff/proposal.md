# Proposal

## Why

The reviewed planning table is good, but members are often sent past it. A planning request typed in the project panel goes to the earlier breakdown, a greeting leaves the panel stuck in the earlier chat, and splitting a task sends only its title while telling the model not to repeat that same task.

## What Changes

- A planning request typed in the project panel opens the planning table with the typed text. No AI turn is used until the member submits it.
- A greeting is answered inside the panel, before any project data is read. The next question stays on the rules-first path.
- A chat message sent for the board or workspace no longer carries the ID of the task that was open before.
- Splitting a task sends the task ID. The server reads its description and checklist, and leaves the task out of the list of tasks not to repeat.
- Existing tasks given to the model must be near enough to the request and carry their status.
- When only part of a very large workspace was searched, the reply says so.
- Counters show how many proposed tasks were created, edited and dropped.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` sections 3.2 and 3.6.

Acceptance, from that review: a typed request reaches the same table as the button; a greeting does not change how later questions are answered; a split uses the content of the task.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `work-planning`: where a typed request goes, what a split knows, what existing tasks the model sees. Introduced by the merged change `ai-planning`, which has to be archived first.
- `project-assistant`: greetings and planning requests in the panel

## Impact

- `ai-api`, `ai-impl` (`ask`, `plan`): owner Tien.
- `board-api`, `board-impl` (`planned-tasks` counters only): owner Xuan, needs his OK.
- Frontend: `ChatPanel.tsx`, `AskPanelBody.tsx`, `PlanTasksModal.tsx`, `planningApi.ts`.
- No migration, no new route, no new event.

Out of scope: the rules and the trained model of the chat intent (`feature/chat-intent-model`), removal of `TaskBreakdownService` and of the flags, similarity by meaning.
