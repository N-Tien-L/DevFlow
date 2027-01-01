# Tasks

## 1. Draft

- [x] 1.1 Add priority and checklist to output, validation and proposal; verify limits, missing fields and the token limit for the largest draft
- [x] 1.2 Move starter tasks out of finished columns; verify a draft with and without a TODO column and one with finished columns only
- [x] 1.3 Tell the model the broken rule on the second attempt; verify that the prompt holds the rule and not the refused answer
- [x] 1.4 Accept a time zone; verify the 01:00 case, an invalid zone and no zone

## 2. Save

- [x] 2.1 Accept priority and checklist in `from-draft`; verify with H2 API tests the saved items, rollback on an invalid item, a retry with the same key and an older client

## 3. Frontend

- [x] 3.1 Edit priority and checklist in the review; verify with vitest and a screen of 375 px
- [x] 3.2 Show elapsed time and cancel; verify with fake timers that a late answer is ignored

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-board-draft-quality --strict`; all pass
- [ ] 4.2 With the owner's OK for paid calls, make five drafts before and after; record time, tokens and second attempts
- [ ] 4.3 Update the affected Product Registry records and open the PR against `develop`
