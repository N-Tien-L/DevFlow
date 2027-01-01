# Tasks

## 1. Readers first

- [ ] 1.1 Accept optional `reasons` in the event and the split payload; verify payloads with the list, without it, with an unknown code and with hours out of range
- [ ] 1.2 Add the `details` column and the response field; verify with Testcontainers on both migration sets and that old rows have no details
- [ ] 1.3 Show the reasons in the inbox in both languages, with the sentence of today as fallback; verify in `notificationText.test.ts`

## 2. Scan

- [ ] 2.1 Add priority, points and blocked to the due-task read in Board and both adapters; verify H2 and split integration tests, including an answer without the new fields
- [ ] 2.2 Use `RiskInput` in the scan, with CI in batches; verify T-017 on 31 December, unreadable CI, the task limit and the time budget
- [ ] 2.3 Publish reason codes from both runners; verify `DeadlineRiskPostgresIntegrationTest` and `AiDeadlineRiskIntegrationTest`

## 3. Daily collection

- [ ] 3.1 Agree on the merge order with the session that holds CI alerts and record it here
- [ ] 3.2 Add `deadline_risk_pending` and route MEDIUM and LOW to it; verify HIGH at once, removal on escalation and deletion with task, workspace and user
- [ ] 3.3 Send the collected alert at the person's time; verify with a fixed clock two time zones, no preference, lost access, changed tasks, an unreadable Board and two workers
- [ ] 3.4 Show the collected alert with links to its tasks; verify with vitest, and that the mobile client shows the plain text

## 4. Verification

- [ ] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-deadline-risk-alerts --strict`; all pass
- [ ] 4.2 On the split stack, deploy in the order Notification, Board, AI and verify that no message is quarantined
- [ ] 4.3 Update the event catalog in `docs/ARCHITECTURE.md`, the Product Registry, and open the PR against `develop`
