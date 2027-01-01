# Tasks

## 1. Checklist with ticked state

- [x] 1.1 Add `findTaskChecklistItems` to `BoardApi` and `BoardService`; verify order, ticked state and a foreign workspace in an H2 test
- [x] 1.2 Add the internal read in `service-board` and the adapter in `AiOwnerReads`; verify in the split integration tests that a missing read gives "unknown" and not an error

## 2. Fuller task block

- [x] 2.1 Write assignees, priority, points, sprint, blockers and checklist within the limits; verify in `TaskAiContextLoaderTest` with a full task, an empty task and a workspace over 2,000 tasks
- [x] 2.2 Say which data is unknown for each failing read; verify one test per source
- [x] 2.3 Take the time zone from the chat message and the action request, and send it from the web; verify the 06:00 case, an invalid zone and no zone

## 3. Check of references

- [x] 3.1 Refuse unknown task keys and pull request numbers for free questions and drafted comments, and count refusals; verify a given key, an invented key, a key from the question and unchanged CI actions

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-task-context --strict`; all pass
- [ ] 4.2 With the owner's OK for paid calls, ask 12 labelled questions about 4 tasks on the split stack before and after; record correct answers, tokens and time
- [ ] 4.3 Update the affected Product Registry records, run its three scripts and open the PR against `develop`
