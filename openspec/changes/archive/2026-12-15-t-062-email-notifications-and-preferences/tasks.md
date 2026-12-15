# Tasks

## 1. Contracts and data — integration owner

- [x] 1.1 Freeze source events, Board and Auth reads, settings DTOs and delivery semantics. Update event and API documentation and test serialization and module boundaries.
- [x] 1.2 Test the forward migration on existing inbox data before implementing constraints, receipt seeding, leases and retention. Verify uniqueness, account deletion and due indexes on PostgreSQL.
- [x] 1.3 Configure mail dependencies, TLS, limits and worker isolation. Verify production rejects unsafe SMTP and document Mailpit setup and rollback.

## 2. Backend slices

- [x] 2.1 Source owner implements approved read APIs, reassignment and linked failure events. Test bulk edits, no-op, rollback, duplicate webhook, multiple tasks, absent summary and wrong workspace.
- [x] 2.2 Notification owner tests and implements preferences, mutes and authorization. Verify invalid settings, concurrent saves, forged IDs, rate limits and persistent reads.
- [x] 2.3 Notification owner adds atomic receipts, inbox and outbox writes. Test all five categories, independent channels, watcher precedence, actor exclusion, rollback, replay and STOMP failure.
- [x] 2.4 Notification owner implements daily selection, preview and claims using fixed-clock tests for midnight, DST gaps and overlaps, concurrent schedulers, restart, timezone changes and empty runs.
- [x] 2.5 Mail owner implements leased delivery and safe multipart templates after the store contract is frozen. Verify retry, breaker, exhaustion, stale leases, correlation, PII redaction, post-enqueue opt-out, moved tasks and deletion.
- [x] 2.6 Mail owner verifies immediate and scheduled delivery against Mailpit, including escaped hostile input, no blocked request, suppressed recipients and a simulated outage. Document recovery and duplicate limitations.

## 3. Frontend slice — settings UI owner

- [x] 3.1 Test and implement settings, preview and inherited board/task mute controls. Verify validation, stale saves, throttling, cancellation and account isolation in Vitest.
- [x] 3.2 Verify persistence after reload and sign-in, accessible keyboard interaction and matching preview and captured digest in desktop and mobile browsers. Document controls and scheduling.

## 4. Integration and independent review

- [x] 4.1 Integration owner reconciles shared files and migration ordering against refreshed origin/develop, updates the event catalog and verifies both features together with the same failed attempt.
- [x] 4.2 Run strict OpenSpec validation, backend Gradle check and :verifyModuleBoundaries, frontend lint, tests and production build. Record command results and correct failures.
- [x] 4.3 Independent reviewers inspect the actual diff, security boundaries and reproducible evidence. Resolve confirmed issues and rerun affected and full gates before preparing a scoped commit and PR draft.

## Workflow follow-up

- With owner authorization, publish the branch and request review against develop. Verify review and merge before archive and checklist reconciliation.
