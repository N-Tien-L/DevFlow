# Tasks

Each group starts with failing tests. Groups 2 to 5 use only the frozen contracts of design.md and can run side by side.

## 1. Contracts and schema

- [x] 1.1 Add `CiAnalysisFinishedEvent`, its type and its split classification (`ai` to `notification`); contract tests pass
- [x] 1.2 Add `CiFailureContext` to `gitci-api` and the changed DTOs of Board and AI; all modules compile
- [x] 1.3 Add the migrations for GitCI, AI, Board and Notification to the monolith and the owners; both migrate from empty
- [x] 1.4 Add and remove the routes in the route matrix; its count tests pass

## 2. GitCI and Board

- [x] 2.1 Store `workflow_id` of a run; ingestion test with and without the field
- [x] 2.2 Compute the failure context, with the private read of the split; tests for superseded, repeated, failed fix, no group
- [x] 2.3 Save, update and delete a fix without approval, one per group; tests for version conflict, rights and secrets
- [x] 2.4 Compute recovery and verification; tests for another workflow, unknown workflow and another branch
- [x] 2.5 Add CI status, dismissal and groups per board; tests for outsider, no repository and failures without a group
- [x] 2.6 Link files to comments and delete them together; tests for a foreign file, ten files and an empty text

## 3. AI

- [x] 3.1 Store analyses and claim them with a lease; tests for the order of rules in D1 and for a lost lease
- [x] 3.2 Start a row when a summary is stored, in both runners; tests for each
- [x] 3.3 Read, request and list analyses; tests for sharing, two requests at once, outsider and personal limit
- [x] 3.4 Add settings and the daily count; tests for role, range, UTC day and parallel use of the last unit
- [x] 3.5 Publish `ci.analysis_finished`; tests for outbox and after-commit
- [x] 3.6 Add the seven actions and the chat context; tests for unknown action, untrusted input and invalid output
- [x] 3.7 Erase the new rows with the workspace; test with a late result

## 4. Notification

- [x] 4.1 Hold `ci.task_failed` and send on result, repetition or timeout; tests for both orders of the events in both runners
- [x] 4.2 Point the notification at the AI tab; test of the link

## 5. Frontend

- [x] 5.1 Add API clients with checks of the answers; tests for each state and error
- [x] 5.2 Split the task dialog into data and four tabs; tests for first tab, link, keyboard and kept edits
- [x] 5.3 Build the AI tab with all states, the menu and the question after recovery; tests for each state
- [x] 5.4 Open the assistant with context, three actions and cards to confirm; tests for partial saving and discard
- [x] 5.5 Move files into comments and show earlier ones; tests for paste, refused file and failed list
- [x] 5.6 Replace the page "AI analysis" with "CI failures" and add the settings; tests for filter, role and AI states missing
- [x] 5.7 Remove unused components and texts; lint and build pass

## 6. Integration and verification

- [x] 6.1 Turn the flag on in the demo stack and adapt the demo scripts; the scripts end with exit code 0
- [x] 6.2 Run `./gradlew check` including `:verifyModuleBoundaries`
- [x] 6.3 Run `npm run lint`, `npm test` and `npm run build`
- [x] 6.4 Go through failure, shared analysis, fix, recovery and known failure in the browser; compare with the mockup
- [x] 6.5 Security pass and independent review of the diff; no blocking finding is open
- [ ] 6.6 Update the Product Registry (`DEC-006`, `DEC-016`, screens) and docs; its three scripts pass
  (Updated. `validate.mjs` reports "missing canonical production route" on `develop` too, so this stays open.)
- [x] 6.7 Run `openspec validate ci-ai-flow-redesign --strict`

## Workflow follow-up

- Open the pull request against `develop` when the owner says so.
- Archive `closed-loop-ci-memory` before this change.
