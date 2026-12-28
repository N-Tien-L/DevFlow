# Fix what the live end-to-end run of the split stack found

## Why

The run before the first deployment passed, but showed defects that real users would meet at once: opening ten cards used up the AI limit, notifications and emails were English in a Vietnamese app, English mode left most screens Vietnamese, and the assistant could not answer questions about priorities.

## What Changes

- The task view asks for a suggested fix only when the task has a failed CI run.
- Notifications follow the language of the app. Notification emails follow a stored language per user and name the task. Account emails (verification, password, invitation) follow the language of the page that asked for them.
- English mode covers every screen. The notification bell is on every signed-in page.
- The assistant sees priorities and blocked tasks, and answers list questions on large boards from the tasks that fit.
- GitCI fetches GitHub App tokens ahead of the first pull request read.

## Impact

- Backend: `auth`, `notification`, `ai`, `gitci` and `board` modules and their split services. One append-only migration for the email language.
- Frontend: message catalogs and most screens.
- `TaskSummary` in `board-api` gains `priority` and `blocked`. The AI service rejects unknown owner fields, so upgrade AI together with or before Board.
