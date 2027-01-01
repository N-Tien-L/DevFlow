# Design

## Context

The scan reads `TaskDeadlineCandidate` from Board, decides, and stores a flag with the event in one transaction. Notification writes one inbox item with a fixed sentence and sends push, e-mail and webhook by preference. In the split stack the payload `DeadlineFlagged` is parsed strictly, so an unknown field is refused. People already have `zoneId` and `digestTime` in their notification preferences.

## Goals / Non-Goals

**Goals:** the alert and the label never disagree about the reason; at most one collected alert a day.

**Non-Goals:** a general collection of all alert types.

## Decisions

- **Input of the scan.** `TaskDeadlineCandidate` gets priority, points and blocked. CI comes from `GitCiApi.findTaskGitSummaries` in batches per workspace, only for tasks that already have a severity. A failed read leaves CI out for that run.
- **Same rules:** `RiskInput` from `ai-deadline-risk-labels`. The early window uses the installation time zone, because the scan has no reader.
- **Event `risk.deadline_flagged`:** producer AI, consumer Notification, existing patterns (after commit in the monolith, outbox in the split stack). It gets an optional list `reasons` of code and hours. The sentence `reason` stays for webhooks and older consumers. The consumer accepts the payload with and without the list.
- **Rollout:** Notification first, then AI, because the old consumer refuses the new field. Board comes before AI; missing new fields are read as unknown.
- **Inbox:** nullable JSON column `details` on `notifications` and the same field in `NotificationResponse`. It holds codes, hours and, for a collected alert, up to 10 task IDs with key and title plus the total. The client builds the sentence; without `details` it shows the text of today. Titles are already part of other alerts of the same recipient.
- **Daily collection in Notification**, because preferences, mutes and membership live there. Table `deadline_risk_pending` (recipient, task, due date, severity, reasons, created) with a unique key on recipient, task and due date. A job sends at the person's digest time and zone, 09:00 in the installation zone without a preference. It claims rows with `FOR UPDATE SKIP LOCKED`, and writes the alert and deletes the rows in one transaction.
- **Checks when sending:** still a member, still assigned, not done, not archived, same due date, not muted. Entries that fail are dropped. A HIGH alert removes the pending entry of that task. Nothing left means no alert.
- **The collected alert** has type `risk.deadline_digest`, which is a notification type and not a new domain event. Push follows the preference for deadline risk and is not critical in quiet hours. Webhooks get HIGH at once and the other levels as today, because a channel is not a person.

Schema: two migrations with the next free number, for `backend/app` and `backend/service-notification`, table owner Notification. Rows go with the task, the workspace and the user, like other notification data.

Security: no new route. Payload codes come from a fixed set and hours from a bounded range. Logs hold IDs and counts. Metrics: `devflow.notification.deadline_digest{result}` and the existing scan counters. Resilience: a failing Board read while sending keeps the rows for the next run; rows older than 3 days are deleted.

## Risks / Trade-offs

- [Overlap with the holding of CI alerts in the same package] → own table, job and class; agree on the merge order before task 3.
- [A MEDIUM task becomes overdue before the digest] → it turns HIGH and is sent at once.
- [Rollback] → switch off collection by configuration; pending rows expire.
