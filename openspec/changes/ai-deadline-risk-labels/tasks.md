# Tasks

## 1. Rules

- [x] 1.1 Introduce `RiskInput` and reason codes; verify that the existing `DeadlineRiskRulesTest` and scan tests pass without edits to their expectations
- [x] 1.2 Add size, priority, block and CI rules with configuration; verify the T-017 case from the first minute of 31 December in Asia/Ho_Chi_Minh, each boundary, one raise for two causes and no risk for a blocked task that is on time

## 2. Backend answer

- [x] 2.1 Add the flag, `riskLabels` in `AiFeatures`, the route and its row in the route matrix; verify gateway route tests, 403, 404 and 429
- [x] 2.2 Compute labels from `AskFacts` and the stored pace; verify unassigned, unreadable Git, unreadable pace and a workspace that is too large
- [x] 2.3 Add tasks at risk to `ProjectHome` and order `ProjectDigest.atRisk` by severity first; verify `ProjectAskServiceTest` and that no model is called

## 3. Frontend

- [ ] 3.1 Check the Product Registry and get the owner's OK for the label in the Component Gallery; record the decision
- [x] 3.2 Show the label on `TaskCard` with reasons in Vietnamese and English; verify with vitest for each code, a screen reader name and dark mode
- [x] 3.3 Load risks after the board and after changes, at most every 30 seconds; verify with fake timers and a failing request
- [x] 3.4 Show tasks at risk in `AskHome`; verify the empty case and the link to a task

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-deadline-risk-labels --strict`; all pass
- [ ] 4.2 On the split stack, show T-017 with its label, finish it and see the label go; record the share of labelled tasks and paired screenshots
- [ ] 4.3 Turn the flag on by default, update the Product Registry and `docs/PRODUCT_SPEC.md`, and open the PR against `develop`
