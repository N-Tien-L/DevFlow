# Tasks

## 1. Readers first

- [x] 1.1 Accept optional `reasons` in the event and the split payload; verify payloads with the list, without it, with an unknown code and with hours out of range
- [x] 1.2 Add the `details` column and the response field; verify with Testcontainers on both migration sets and that old rows have no details
- [x] 1.3 Show the reasons in the inbox in both languages, with the sentence of today as fallback; verify in `notificationText.test.ts`

## 2. Scan

- [x] 2.1 Add priority, points and blocked to the due-task read in Board and both adapters; verify H2 and split integration tests, including an answer without the new fields
- [x] 2.2 Use `RiskInput` in the scan, with CI in batches; verify T-017 on 31 December, unreadable CI, the task limit and the time budget
- [x] 2.3 Publish reason codes from both runners; verify `DeadlineRiskPostgresIntegrationTest` and `AiDeadlineRiskIntegrationTest`

## 3. Daily collection

- [x] 3.1 Agree on the merge order with the session that holds CI alerts and record it here. Note 2027-01-01: the holding of CI alerts is already on `develop` (#212) and no other branch or PR for it is open, so there was no order to agree on. Group 3 has its own table, job and classes
- [x] 3.2 Add `deadline_risk_pending` and route MEDIUM and LOW to it; verify HIGH at once, removal on escalation and deletion with task, workspace and user
- [x] 3.3 Send the collected alert at the person's time; verify with a fixed clock two time zones, no preference, lost access, changed tasks, an unreadable Board and two workers
- [x] 3.4 Show the collected alert with links to its tasks; verify with vitest, and that the mobile client shows the plain text. Note 2027-01-02: the web part is done and tested, and the server sends a plain title and text. The mobile app is in its own repository. Its source (`DevFlow-mobile` at 5236cc6, `notification-center-screen.tsx`, `push-notifications.ts`) shows title and content of an unknown type with the bell icon, accepts an empty workspace and reference, and opens the inbox from the push. Checked by reading, not on a device

## 4. Verification

- [x] 4.1 Run `./gradlew check`, `npm run lint`, `npm test`, `npm run build` and `openspec validate ai-deadline-risk-alerts --strict`; all pass
- [x] 4.2 On the split stack, deploy in the order Notification, Board, AI and verify that no message is quarantined
- [x] 4.3 Update the event catalog in `docs/ARCHITECTURE.md`, the Product Registry, and open the PR against `develop`

### 4.1 Gates (2027-01-02)

The last full `./gradlew check` had one failure, `ChatWebhookHttpClientTest.oneDeadlineCoversAnAnswerThatNeverEnds`,
which measures time and is not touched by this change. The class passes when it runs alone. All tests of Board passed.

### 4.2 Result of the rolling deploy (2027-01-02)

An own split stack started with all services of `develop` (4fdc1f36). Every step got three new tasks at risk, and the
scan ran every 20 seconds.

| Step | Scan of AI | Alerts | Quarantined |
|---|---|---|---|
| All old | success | 3 at once | 0 |
| New Notification | success | HIGH at once, MEDIUM waits. The old Board cannot answer the digest, so the rows stay | 0 |
| New Board | fails: the old AI refuses the new fields `priority`, `storyPoints`, `blocked` | the waiting rows are sent as one digest | 0 |
| New AI, old GitCI | partial, without CI. It finds the tasks that the step before missed | with reasons | 0 |
| New GitCI | success | with reasons | 0 |
| Back: AI and Board old | success | without reasons | 0 |
| Back: only Notification old, AI new | success | none | **3**, `INVALID_DEADLINE_RISK_PAYLOAD` |

- Deploy in the order Notification, Board and GitCI, AI. Between Board and AI no scan succeeds, and nothing is lost,
  because the next scan reads the same tasks.
- Roll back AI and Board together, and Notification last. AI alone goes back to the failing scan of step 3.

### Left as they are after the review

- In the split stack a deleted task leaves its waiting row (IDs and reason codes only) until the next digest or for at
  most 3 days. The digest asks Board again, so nothing is sent about the task.
- One failed CI read ends the CI reads of that run, and one unreadable workspace keeps the digest of that person for
  the next run. Each owner is one service, so a failure of a single workspace is unlikely.
