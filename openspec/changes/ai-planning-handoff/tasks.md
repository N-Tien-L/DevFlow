# Tasks

## 1. Greeting and planning in the panel

- [x] 1.1 Expose the three-way intent in `ProjectQuestions`, add kinds `GREETING` and `PLAN`, and return a greeting after the membership check and before facts are read; verify with `ProjectAskServiceTest` that the board is never read for a greeting, that an outsider gets 403 and that `PLAN` becomes `CHAT` with planning off
- [x] 1.2 Show the greeting as a turn in `AskPanelBody` and open the planning table for `PLAN` with the typed text; verify with vitest that the next question still calls `/project-questions` and that closing keeps the text
- [x] 1.3 Leave `contextTaskId` out of a STOMP frame when the scope is the board or workspace; verify with a `ChatPanel` test for a widened task

## 2. Splitting a task

- [x] 2.1 Add optional `taskId` to `TaskPlanRequest` and load title, description and checklist after the membership check; verify 404 for a foreign task, 409 for an archived one and 503 for unreadable content, each without an AI turn, in `PlanServiceTest`
- [x] 2.2 Add the `TASK TO SPLIT` block and its instruction, and take the task out of similar and closest; verify in a prompt test that the description is present, secrets are removed and the title is absent from `EXISTING TASKS`
- [x] 2.3 Send `taskId` from the split button; verify in `PlanTasksModal.test.tsx`

## 3. Better context and counters

- [x] 3.1 Set the floor for closest titles from `title-pairs.txt`, add the status to each line; verify that the test states the kept pairs and that an unrelated title is not listed
- [x] 3.2 Return and show that only part of a large workspace was searched; verify with 2,001 tasks in `PlanServiceTest` and a vitest case
- [x] 3.3 Count created, edited and dropped tasks in Board once per plan; verify with an H2 API test that a retry does not count and that a value of 7 gives 400

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-planning-handoff --strict`; all pass
- [ ] 4.2 On the split stack, type a greeting, a lookup and a planning request, and split a task with a description; record AI turns used and screenshots
- [ ] 4.3 With the owner's OK for paid calls, split 10 tasks before and after the change and record how many proposals cover the description and how many repeat the source task
- [ ] 4.4 Update the affected Product Registry records, run its three scripts and open the PR against `develop`
