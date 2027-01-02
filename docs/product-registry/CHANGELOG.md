# Registry Changelog

Manual history of the DevFlow Product Registry. Canonical data lives in `data/*.json`; this file records registry engineering sessions.

## 2027-01-02: Deadline alerts with reasons

- Updated CAP-NOTIF-001 for the change [ai-deadline-risk-alerts](../../openspec/changes/archive/2027-01-02-ai-deadline-risk-alerts/proposal.md): a deadline alert gives its reasons in the reader's language, HIGH is sent at once and the rest once a day in one alert with links to the tasks. The Gallery and the Prototype were not changed. The baseline was not refreshed

## 2027-01-02: Task tools for coding agents

- Updated CAP-MCP-001 for the change [ai-mcp-task-tools](../../openspec/changes/archive/2027-01-02-ai-mcp-task-tools/proposal.md): `getMyTasks` gives key, priority and blocked, the new `getTask` reads one task, and `queryProject` asks the rules before the model. There is no screen for it, so the Gallery and the Prototype were not changed. The baseline was not refreshed

## 2027-01-02: Follow-ups and explanations in Ask the project

- Updated CAP-AI-001 for the change [ai-project-ask-follow-ups](../../openspec/changes/ai-project-ask-follow-ups/proposal.md): an unusual follow-up keeps the previous conditions, one question uses one AI turn, explanations with unknown numbers are refused and unanswered questions are counted by reason. The Gallery and the Prototype were not changed. The baseline was not refreshed

## 2027-01-02: Checklist reports and what a summary knows

- Updated CAP-AI-005, CAP-AI-003 for the change [ai-proposal-feedback](../../openspec/changes/ai-proposal-feedback/proposal.md): the web reports what became of a proposed checklist, a task with only a title is asked about first, a refused checklist costs no AI turn and the shared summary knows ticked items, the due date and blockers. The Gallery and the Prototype were not changed. The baseline was not refreshed

## 2027-01-01: Task context in the assistant

- Updated CAP-AI-001 and CAP-AI-003 for the change [ai-task-context](../../openspec/changes/ai-task-context/proposal.md): a question about a task and the assistant actions get the task's assignees, priority, points, sprint, checklist with ticked state, blocking tasks by key and title, due date and current time in the reader's time zone; unreadable sources are named and invented task keys or pull request numbers are refused once and counted. The Gallery and the Prototype were not changed. The baseline was not refreshed.

## 2027-01-01: Planning handoff

- Updated CAP-AI-001, CAP-AI-002 and DEC-030 for the change [ai-planning-handoff](../../openspec/changes/ai-planning-handoff/proposal.md): typed planning requests open the planning table, greetings stay in the panel, splits read the task content, near existing tasks carry status and reviewed plans count created, edited and dropped tasks. The Gallery and the Prototype were not changed. The baseline was not refreshed.

## 2027-01-01: Board draft quality

- Updated CAP-AI-004, SCR-BOARD-010 and INT-AI-004 for the change [ai-board-draft-quality](../../openspec/changes/ai-board-draft-quality/proposal.md): starter tasks carry an optional priority and up to five checklist items, a retry names the broken rule, finished columns are avoided, deadlines use the member's day, and waiting shows elapsed seconds and cancel. No design decision, Gallery or Prototype change; owner approval was not requested. The baseline was not refreshed.

## 2027-01-01: Planning

- Added DEC-030, approved by the owner on the running demo, and updated CAP-AI-002 for the change [ai-planning](../../openspec/changes/ai-planning/proposal.md). The Gallery and the Prototype were not changed.

## 2027-01-01: Help in a task

- Added DEC-029, approved by the owner on the running demo, and updated CAP-AI-003 for the change [ai-task-help](../../openspec/changes/ai-task-help/proposal.md). The Gallery and the Prototype were not changed.

## 2027-01-01: Ask the project

- Added DEC-028 and updated CAP-AI-001 and SCR-AI-001 for the change [ai-project-ask](../../openspec/changes/ai-project-ask/proposal.md): project questions are answered with task lists and conditions, by rules first. The Gallery and the Prototype were not changed. The baseline was not refreshed.

## 2026-12-31: CI and AI flow

- Added DEC-027, which supersedes DEC-006: task data on top, then the tabs AI, Comments, Git and CI, and Activity. DEC-016 now covers the assistant opened from a task.
- Updated CAP-GITCI-005 for the change [ci-ai-flow-redesign](../../openspec/changes/archive/2026-12-31-ci-ai-flow-redesign/proposal.md): fixes need no approval and belong to one repository and failure group. The Gallery and the Prototype were not changed. The baseline was not refreshed.

## 2026-12-29: Chat answers with sprints and previous turns

- Updated CAP-AI-001 for the change [chat-sprint-and-follow-up-answers](../../openspec/changes/chat-sprint-and-follow-up-answers/proposal.md): time zone of the reader, task keys, sprints, points, completion dates and up to three previous turns. The prototype does not show previous turns. The baseline was not refreshed.

## 2026-12-29: How a CI failure was solved

- Added CAP-GITCI-005 for the change [closed-loop-ci-memory](../../openspec/changes/archive/2026-12-31-closed-loop-ci-memory/proposal.md): a member writes down how a failure was solved, an owner or admin approves it, and similar failures show it. It is off by default. The baseline was not refreshed.

## 2026-12-28: Prototype parity reconciliation

- Recorded the product prototype as brought in line with `origin/develop` 0cb7ff9f, based on source review and [13-DEVELOP_PARITY](../component-gallery/audit/13-DEVELOP_PARITY.md). Updated prototype status on affected capabilities, interactions and screens, including reports, automation, timeline, bulk actions, CI failure clusters, AI chat, AI board draft and chat webhooks.
- GAP-060 moved from OPEN to RESOLVED: the Batch 5 model test passed (title 255 and comment 5,000 code points) and the detail title edit was reviewed in source. The changed controls were not run in a browser. The non-product gallery reply demo is still capped at 1,500.
- New baseline at HEAD 7d3df893 and origin/develop 22acd6ba. All 68 gallery scripts passed on the final source, 13 of them on a rerun after network changes on the machine aborted page loads. 25 records regained TEST_PASSED from [these results](evidence/parity-2026-12-28/results.json). 12 records stay `STALE_EVIDENCE` because their batch 2 runtime checks were not repeated.
- [Owner decisions](evidence/parity-2026-12-28/OWNER_DECISIONS.md): DEC-017 approved with option A and GAP-059 resolved in the prototype. DEC-026 keeps four features hidden until a backend exists and drops two.
- No migration readiness was advanced. DEC-019 and DEC-021 stay open.

## Batch 4 sign-off and follow-up

- Owner closed the local Prototype batch. [Independent review](evidence/batch-4/FOLLOW_UP.md) confirmed the overdue fix and recorded PDF truncation, Registry drift and an intermittent browser test. [Batch 5 handoff](BATCH_5_PROMPT.md) covers these issues and GAP-029 through GAP-034.

## Batch 3 follow-up

- [Independent review](evidence/batch-3/FOLLOW_UP.md) reproduced completed tasks in the overdue filter despite six passing suites. [Batch 4 handoff](BATCH_4_PROMPT.md) covers the regression and GAP-023 through GAP-028.

## Batch 3 sign-off

- Closed the local Product Prototype batch with five resolved groups and the workspace draft regression verified. GAP-018 remains partially resolved and GAP-051 remains deferred for historical progress definitions. [Owner sign-off](OWNER_APPROVALS.md#chốt-batch-3-trong-product-prototype) · [Final verification](evidence/batch-3/polish.cfbkeD/REVIEW.md).

## Batch 2 sign-off and follow-up

- Owner approved both screens and closed GAP-011 through GAP-016 in the local Prototype. [Follow-up review](evidence/batch-2/FOLLOW_UP.md) reproduced draft loss on browser Back outside the original test scope. [Batch 3 handoff](BATCH_3_PROMPT.md) includes this regression.

## Batch 2 workspace administration and navigation

- Verified local permission changes, member management, task search and board keyboard navigation in the Product Prototype.
- Added Gallery previews for general settings and audit export pending owner approval. Recorded the scoped results and kept historical evidence. [Technical handoff](evidence/batch-2/REVIEW.md).

## Batch 1.5 technical recheck

- [GAP-053](evidence/batch-1-5/GAP-053.md) moved from OPEN to RESOLVED after the dialog, profile-menu focus and initial theme fixes. Retained the previous failure record.
- Recorded contrast measurements separately from automatic axe results. No production code or approval state changed.

## Batch 1.5 acceptance follow-up

- [Recorded the Chromium rerun](evidence/batch-1-5/README.md), preserved superseded fingerprints and refreshed 25 scoped test results.
- Corrected three Gallery tests after reproducing the original failures. Opened GAP-053 for the reproduced reverse-tab failure behind the task dialog.

## Independent review follow-up

- Corrected BoardDemo reuse, gap ownership and lookup, partial criteria, scoped absence evidence, task fallback descriptions and evidence revisions.
- Linked shared onboarding fingerprints, validated migration blockers in both directions and added semantic route and approval regressions. No product code or owner approvals changed.

## Post-merge Registry correction

- Captured HEAD `1882cb9` and `origin/develop`/merge base `91d6d5c`. The previous dirty capture is preserved as `previousBaseline` in metadata.
- Canonicalized route and state inventory and derived reverse links. Added Gallery asset records and independent parity and migration assessments.
- Scoped approvals and evidence claims, separated source and historical evidence freshness, and reconciled all 60 gap records including the restricted T-085 gate.
- Added a Registry-only regression suite using an isolated temporary Git fixture. See [Verification Report](VERIFICATION_REPORT.md).

## 2026-12-22 — Initial Product Registry (inventory + registry engineering + documentation only)

### Baseline
- Branch `feature/devflow-ui-prototype` at HEAD `a20a597715ab81f264e39ea872e0e7e6154540de` plus captured uncommitted worktree changes; `origin/develop` at `91d6d5c1f8c4d4921d3f214111c8d407b7891747`, merge base `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` (`1 ahead, 25 behind`).
- Fingerprints captured for 61 non-binary worktree snapshot files (modified + untracked source, tests and audit evidence). 7 previously recorded batch-1.5 source hashes differed from current worktree and were refreshed into the baseline fingerprint list.

### Added
- Canonical JSON data: `docs/product-registry/data/metadata.json`, `screens.json`, `capabilities.json`, `interactions.json`, `decisions.json`, `gaps.json`.
- JSON schemas under `docs/product-registry/schemas/`.
- Node.js built-in scripts: `lib.mjs`, `validate.mjs`, `generate.mjs` (with `--check`), `query.mjs`, `check-stale.mjs`.
- Generated Markdown: `PRODUCT_MAP.md`, `SCREEN_REGISTRY.md`, `FEATURE_REGISTRY.md`, `INTERACTION_REGISTRY.md`, `DESIGN_DECISIONS.md`, `IMPLEMENTATION_MATRIX.md`, `GAP_BACKLOG.md`.
- Hand-written docs: `README.md`, `CHANGELOG.md`, `VERIFICATION_REPORT.md`.
- Project rule `.agents/rules/product-registry.md` and short AGENTS.md section (usage guidance for agents).
- Links added to `docs/component-gallery/README.md` and transition status added to `docs/component-gallery/PROTOTYPE_REGISTRY.md` (history preserved; no historical file deleted/overwritten).

### Counts
- 47 logical screens; 73 capabilities; 81 interactions; 23 design decisions; 60 gap records (58 existing GAP-001..GAP-058 + 2 registry-discovered GAP-059/GAP-060, with GAP-058 T-085 restricted demo kept separate).
- 21 production routes + wildcard mapped; 26 prototype routes/states mapped; 4 frontend demo route behaviors mapped; gallery/design-review/wireframes explicitly excluded as non-product surfaces.

### Registry-discovered gaps / drift
- `GAP-059` (P1, OPEN) + `DEC-017`: auth illustration responsive behavior drift (`AuthLayout` mobile `h-28` strip + `md` split vs prototype hidden below `55rem`).
- `GAP-060` (P1, OPEN) + `DEC-023`: prototype task title `maxLength=160` and comment `1500` vs production `255`/`5000`.
- `DEC-018`: status/chart CSS token parity between `DESIGN_SYSTEM.md`/gallery and production `index.css` needs review.

### Validation
- `node docs/product-registry/scripts/validate.mjs` → ok, 0 errors, 0 warnings.
- `generate.mjs` deterministic (second run `changed: 0`).
- `check-stale.mjs` → `IN_SYNC` against captured baseline; probe with temporary new source file detected as `NEEDS_REVERIFICATION`, then restored to `IN_SYNC`.
- No product UI, prototype source, backend, OpenSpec or database was modified.
