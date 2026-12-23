# Verification Report

## PR-0 merged, 2026-12-23

[Source verification and PR-1 mapping](evidence/pr-0/frontend/MERGE.md) · 7/7 frontend hashes matched develop 56f6f647. The 64 prior changed paths remain recorded and 72 historical evidence entries still need verification. Earlier sections describe their original snapshots.

## Batch 2 accepted, 2026-12-22

The owner closed Batch 2 for the Product Prototype. GAP-011 through GAP-016 are resolved within the local fixture scope. The integrated settings and audit checks, Gallery build, product regressions and Registry validation passed. [Owner sign-off](OWNER_APPROVALS.md#2026-12-22--chốt-đợt-2) · [Integrated verification](evidence/batch-2/prototype-approval/README.md).

## Batch 2 Prototype workspace settings and audit

The owner approved the Gallery designs in DEC-024. The two screens now share the Prototype workspace session. GAP-013 and GAP-014 passed integrated Chromium scenarios at 1440×900 and 390×844 and are resolved for the local Prototype. Production migration remains outside this review. [Integrated verification](evidence/batch-2/prototype-approval/README.md).

## Batch 2 Gallery visual follow-up

Aligned the audit table on desktop and tablet, grouped each event on narrow screens, and reorganized the General Settings form. Layout checks passed in Chromium from 320 to 1440 px, with an RTL mirror and 200% CSS zoom. Settings and audit workflow regressions passed at 390 and 1440 px. The older source fingerprints remain in the record. [Before and after checks](evidence/batch-2/ui-polish/results.json).

## Historical Batch 2 acceptance before settings and audit integration, 2026-12-22

GAP-011, GAP-012, GAP-015 and GAP-016 passed in the Product Prototype. GAP-013 and GAP-014 passed their local Gallery checks and remain partially resolved pending approval to apply them to the Prototype.

The Gallery build, scope-specific Chromium runs, onboarding, identity, product journeys, settings and Registry regressions passed. Standalone Orca speech output was checked for the English desktop command palette and task detail. The source baseline is in sync. Historical evidence drift affects 26 records. [Technical handoff](evidence/batch-2/REVIEW.md) · [Run manifest](evidence/batch-2/results.json).

## Batch 1.5 accessibility recheck, 2026-12-22

[Technical acceptance](evidence/batch-1-5/GAP-053.md) · [Post-fix results](evidence/batch-1-5/gap-053.json).

GAP-053 moved from OPEN to RESOLVED for the local Prototype. All 16 task-dialog focus combinations passed. Independent measurements covered the 68 contrast combinations left inconclusive by axe. Six list checkboxes, menu and dialog keyboard behavior, reduced motion, accessible names, Orca speech output and browser zoom at 200% were checked. This does not approve the design, certify WCAG conformance or change migration readiness.

The current inventory has 9 open, 14 partial, 29 needing reverification, 7 deferred and 1 resolved gap. The prior acceptance report and its original failures are retained below.

## Historical Batch 1.5 acceptance follow-up, 2026-12-22

**Keyboard acceptance failed.** [Report and reproduction](evidence/batch-1-5/README.md) · [Run evidence](evidence/batch-1-5/results.json).

Build passed. The initial 45-script run reproduced the three known failures. Each corrected test passed three isolated runs. The separate reverse-tab probe found focus behind the task dialog in all 16 combinations. GAP-053 is open. Contrast checks remain pending in 68 matrix cells.

Current evidence covers 25 scoped test passes, 148 source reviews, 27 test definitions and one unverified capability. The 25 superseded historical entries remain in the run evidence. No current fingerprint drift was detected. The gap inventory now has 10 open, 14 partial, 29 needing reverification and 7 deferred. No migration or owner approval changed.

## Historical post-merge Registry correction

The numbers and current-state statements below refer to the earlier correction capture before the Batch 1.5 rerun.

| Baseline | Initial capture | Post-merge capture |
|---|---|---|
| Branch | `feature/devflow-ui-prototype` | `feature/devflow-ui-prototype` |
| HEAD | `a20a597715ab81f264e39ea872e0e7e6154540de` | `1882cb94066bdf7a251b9a5e0447ef9c1e0a0770` |
| origin/develop | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` |
| Merge base | `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` |
| Ahead / behind develop | 1 / 25 | 3 / 0 |

`git fetch origin` retained the audited production revision. The merge parents are `d4f5e29` and `91d6d5c`. The Gallery and Registry trees have no content delta between the prototype commit and merge. The merged frontend, backend and OpenSpec trees match `origin/develop`. All 77 captured Gallery files are tracked. All 61 historically hashed files have identical content, and 16 previously existence-only PNG files now have SHA-256 hashes. The new snapshot fingerprints 276 relevant files. The current baseline excludes Registry changes and the unrelated pre-existing `.commandcode/` directory.

The current source baseline is `IN_SYNC`. Batch 1.5 evidence still has seven different source fingerprints in Kibo Kanban, FirstBoard, identity views, and onboarding Boards, Invitation, Presentation and Workspaces. All seven fingerprints are now represented across 25 records with historical runtime claims. Their original revisions and evidence remain available. The correction did not repeat the product test suite, browser matrix or backend checks.

| Metric | Initial | Corrected |
|---|---:|---:|
| Logical screens | 47 | 47 |
| Canonical UI assets | 0 | 26 |
| Capabilities | 73 | 73 |
| Interactions | 81 | 81 |
| Approved design decisions | 13 | 13 scoped decisions |
| Open / partially resolved gaps | 2 / 51 | 9 / 14 |
| Deferred gaps, including GAP-058 | 7 | 7 |
| Gaps needing reverification | 0 | 30 |
| Records flagged for stale evidence | 0 | 25 |
| Records explicitly marked NOT_VERIFIED | 1 | 1 |
| Source-only records / test definitions without a recorded scoped pass | 6 / 51 historical claims | 148 / 27 |
| Migration ready / blocked | Untracked | 0 / 12 |

The revised evidence inventory has 148 source-only records, 27 test definitions and 25 records with stale evidence. The restricted T-085 capability remains `NOT_VERIFIED`. No record currently claims a scoped test or runtime pass. Some 35 surface entries across 33 records remain `UNKNOWN`. An UNKNOWN surface indicates insufficient checked-scope evidence. The prior report used broader inherited evidence for runtime and test classifications.

## Correction findings

| Finding | Disposition |
|---|---|
| REV-001 Routes | 124 canonical records across five contexts. Source coverage checks compare the 21 production App paths plus wildcard and the prototype page declarations. Handler evidence covers redirects, overlays and dynamic patterns. |
| REV-002 Gallery fidelity | 26 assets, including 25 Gallery previews and the first-board prototype variant. Source links identify the shared board, task detail, dashboard views, triage, inbox and settings. |
| REV-003 Evidence | Historical result evidence preserved and scoped. INT-A11Y-004 entry assertions cover entry and navigation, with render-error recovery still unverified. |
| REV-004 Nested schema | Explicit bindings on all surface entries, including backend `SERVER_MANAGED` and local fixture bindings. Validation checks nested types, enums and required fields. |
| REV-005 Gap lifecycle | Nine open gaps, 14 with evidence for a partial criterion, 30 needing verification and seven historical deferrals. GAP-058 retains restricted scope. |
| REV-006 Approval | DEC-012 scopes Manrope and terracotta to Direction C's identity. DEC-014 cites the owner workflow instruction. Individual screen approvals require a scoped decision. |
| REV-007 Chat entry | Authenticated App mounts ChatPanel. Workspace and socket readiness gate sending. The `!inWorkspace` check belongs to floating GlobalSearch. |
| REV-008 Stale check | Compares origin/develop source and preview fingerprints independently. Includes directly affected records and one hop of linked records, including Gallery assets. Reports historical evidence freshness independently. |
| REV-009 References | Canonical relationship edges drive reverse links. Validation checks interaction, capability and screen consistency. |
| REV-010 Negative evidence | Confirmed absences cite scoped route or component review. Records with insufficient negative evidence use UNKNOWN. |
| REV-011 Terminology | Separate production routes, prototype hashes, embedded MFA, first-board variants, task deep links, overlays and Gallery previews. |
| REV-012 Image hashes | Captured hashes for the 16 previously unhashed PNGs and other referenced binary evidence. |

## Independent review follow-up

- BoardDemo A is shared through Board. Only the comparison frame and alternate B remain Gallery-specific. Roadmap, AI Elements and Team Review remain unapplied.
- GAP-012 needs reverification. GAP-016 has source evidence for theme persistence only. The gaps now identify the capabilities they block separately from related capabilities.
- The entry test definition is pinned to the merge revision. Historical stale counts use recorded dependencies, including Presentation imported by the onboarding views. They do not measure exhaustive runtime coverage.
- Calendar-to-chat remapping, one-sided blocker removal and unrelated component approval are rejected in regenerated fixtures. Approval interpretation and product acceptance still require human review.

## Current automation checks

- `validate.mjs` passes with zero errors and warnings. `generate.mjs --check` passes and a second generation produces zero changes.
- The initial correction recorded 50 query invocations. The follow-up checked targeted queries, including full module JSON and cross-module gap lookup.
- `test.mjs` passes all 23 isolated Registry scenarios: nested types, missing surfaces, duplicate IDs, references, routes, approvals, runtime and test claims, gap resolution, NEW evidence, migration blockers, fingerprints, stale evidence on a fresh baseline, Markdown drift, revision-only changes, affected production and Gallery records, and source-identical untracked-to-tracked changes.
- Route checks extract declared production and prototype pages and validate explicit canonical handler patterns. Source-scope accuracy, contract equivalence and owner acceptance still require review.

## Historical initial Registry report

The following captures the original pre-merge audit and its historical claims.

Captured at `2026-12-22` during the Product Registry engineering session. This report records the baseline, how evidence was collected, validation results, and what remains `UNKNOWN` / `NOT_VERIFIED` / `STALE`.

## Baseline

| Field | Value |
|---|---|
| Current branch | `feature/devflow-ui-prototype` |
| HEAD SHA | `a20a597715ab81f264e39ea872e0e7e6154540de` |
| origin/develop SHA | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` |
| Merge base | `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` |
| Ahead / Behind | `1 ahead · 25 behind` |
| Captured at | `2026-12-22T06:42:51Z` |
| Working tree | dirty: 10 modified, 68 untracked (all under `docs/component-gallery/`, mostly batch 1/1.5 implementation + audits + evidence screenshots) |

Working-tree source files under `docs/component-gallery/src/` and `docs/component-gallery/tests/` are part of the prototype baseline and were **not** ignored. `data/metadata.json` records their SHA-256 fingerprints plus the baseline snapshot path list (including audit/evidence files used to seed the registry) so `check-stale.mjs` can detect later modifications.

Production baseline was read from `origin/develop` objects only (`git show`, `git grep`, `git ls-tree`, `git cat-file`). Branch prototype `frontend/` and `backend/` were **not** used as production baseline.

## Sources inspected (seed + selective verification)

- Production at `origin/develop`: `docs/PRODUCT_SPEC.md`, `docs/ARCHITECTURE.md`, `frontend/src/App.tsx`, page/component/api/hook structure, all backend `@RestController` endpoint mappings (55 controller files enumerated), `openspec/specs/` (32 specs) and non-archived changes (`devflow-redesign-c`, `m-003-mobile-backend-prereqs`, `t-077`, `t-080`, `t-081`, `t-082`, `t-085`), archived changes list, `frontend/demo/` fixtures/server, existing frontend/backend test file inventory.
- Prototype at current worktree: `docs/component-gallery/src/App.tsx`, `Board.tsx`, `product/**` (routes, session, auth, account, onboarding, identity, shell, workflows, Demo), `sections/**` (Triage, FailureOwner, Inbox, WorkspaceSettings, TableSection, DashboardViews, TaskDetail, KiboCalendar, SprintReview, PipelineEvidence, AiSection, KiboRoadmap), `tests/product-*.mjs`, `package.json`.
- Gallery/design docs: `PROTOTYPE_REGISTRY.md`, `PRODUCT_PROTOTYPE.md`, `PRODUCT_GAPS.md`, `COMPONENT_DECISIONS.md`, `DESIGN_SYSTEM.md`, `FRONTEND_MIGRATION_PLAN.md`, `SCENARIOS.md`, `FAILURE_OWNERSHIP.md`, `docs/design-review/README.md|coverage.md|follow-up.md`, `docs/wireframes/README.md|GAP-ANALYSIS.md`, `docs/component-gallery/README.md`.
- Audit reports (uncommitted, under `docs/component-gallery/audit/`): `01`–`12` and their evidence JSON/logs; specifically deep read of `09-UI_INTERACTION_REAUDIT.md`, `10-BATCH_1_REVIEW.md`, `11-BATCH_1_5_REVIEW.md`, `12-DUPLICATION_REVIEW.md`, `02-PRODUCTION_CAPABILITY_INVENTORY.md`, `07-BACKEND_AND_SPEC_DEPENDENCIES.md`.
- Existing local runtime evidence reused as seed: `audit/evidence/batch-1/checks.json`, `audit/evidence/batch-1-5/checks.json`, `product-journeys.json`, `product-matrix.json`, `identity-matrix.jsonl`, `entry.jsonl`, `board.jsonl`, and `audit/evidence/viewport.jsonl`. **Existing evidence was checked for fingerprint mismatch** against current worktree: 7 previously recorded source hashes differ from current files (kanban, FirstBoard, identity/views, onboarding Boards/Invitation/Presentation/Workspaces), reflecting batch-1/1.5 changes after the earlier snapshot; current fingerprints are recorded in `metadata.json`.

## Validation and script testing

| Check | Command | Result |
|---|---|---|
| JSON + schema + refs + evidence + enums + Markdown drift | `node docs/product-registry/scripts/validate.mjs` | `ok: true`, 0 errors, 0 warnings (after fixes from initial run) |
| Markdown generation determinism | `node docs/product-registry/scripts/generate.mjs` twice; second run `changed: 0`; `--check` passes | PASS |
| Query CLI | Manual runs of `--stats`, `--module auth`, `--screen SCR-AUTH-001`, `--capability CAP-AI-001`, `--interaction INT-AUTH-001`, `--decision DEC-017`, `--gap GAP-059`, `--search "task detail"`, `--missing prototype`, `--action REUSE`, `--unverified`, `--gaps P0`, `--json` | PASS |
| Stale check | `node docs/product-registry/scripts/check-stale.mjs` -> `IN_SYNC`; creating a temporary new source file under `docs/component-gallery/src/` -> `NEEDS_REVERIFICATION` with the new file listed; removing it -> `IN_SYNC` | PASS |
| Script independence | All scripts use Node.js built-ins (`node:fs`, `node:path`, `node:crypto`, `node:child_process`, `node:url`) only; no backend/database | PASS |
| Scope guard | No changes to `frontend/`, `backend/`, `openspec/`, prototype source under `docs/component-gallery/src/**`, `docs/component-gallery/tests/**`, existing historical docs; only allowed files created/updated (see `git status` at end) | PASS (see CHANGELOG and final diff) |

No full test suite, browser matrix, screenshot batch, backend/DB or production API call was executed for this registry. `openspec validate` were not re-run on product changes (none made).

## Counts

| Registry | Count |
|---|---:|
| Logical screens | 47 |
| Capabilities | 73 |
| Interactions | 81 |
| Design decisions | 23 |
| Gaps | 60 (59 full-product + GAP-058 T-085 restricted) |

### Screens by surface (all 47)

| Surface | Status distribution |
|---|---|
| Backend | 37 IMPLEMENTED, 4 PARTIAL, 6 NOT_APPLICABLE |
| Production frontend | 41 IMPLEMENTED, 3 PARTIAL, 1 NOT_IMPLEMENTED, 2 NOT_APPLICABLE |
| Frontend demo | 8 IMPLEMENTED, 14 PARTIAL, 13 NOT_IMPLEMENTED, 12 NOT_APPLICABLE |
| Gallery | 3 IMPLEMENTED, 4 PARTIAL, 40 NOT_APPLICABLE |
| Prototype | 24 IMPLEMENTED, 11 PARTIAL, 10 NOT_IMPLEMENTED, 2 NOT_APPLICABLE |

### Capabilities by surface

| Surface | Status distribution |
|---|---|
| Backend | 65 IMPLEMENTED, 2 PARTIAL, 1 SPEC_ONLY, 5 NOT_APPLICABLE |
| Production frontend | 65 IMPLEMENTED, 4 PARTIAL, 2 NOT_IMPLEMENTED, 2 NOT_APPLICABLE |
| Frontend demo | 1 IMPLEMENTED, 7 PARTIAL, 65 NOT_APPLICABLE |
| Gallery | 1 PARTIAL, 72 NOT_APPLICABLE |
| Prototype | 25 IMPLEMENTED, 32 PARTIAL, 15 NOT_IMPLEMENTED, 1 NOT_APPLICABLE |

### Interactions by surface

| Surface | Status distribution |
|---|---|
| Backend | 67 IMPLEMENTED, 5 PARTIAL, 2 NOT_IMPLEMENTED, 7 NOT_APPLICABLE |
| Production frontend | 75 IMPLEMENTED, 2 PARTIAL, 4 NOT_IMPLEMENTED |
| Frontend demo | 1 IMPLEMENTED, 3 PARTIAL, 77 NOT_APPLICABLE |
| Gallery | 81 NOT_APPLICABLE |
| Prototype | 48 IMPLEMENTED, 17 PARTIAL, 15 NOT_IMPLEMENTED, 1 NOT_APPLICABLE |

### Design decisions

| Status | Count |
|---|---:|
| APPROVED | 13 |
| NEEDS_REVIEW | 7 |
| PROPOSED | 2 |
| SUPERSEDED | 1 |

### Gaps

| Lifecycle | Count |
|---|---:|
| PARTIALLY_RESOLVED | 51 |
| DEFERRED | 7 |
| OPEN | 2 (GAP-059, GAP-060 registry-discovered design drift) |
| RESOLVED | 0 |
| INVALIDATED | 0 |

No historical GAP finding was invalidated (earlier audit already reconciled findings; this registry preserved all 58 existing GAP-IDs and added 2 drift gaps).

## UNKNOWN / NOT_VERIFIED / STALE

| Axis | UNKNOWN | NOT_VERIFIED | STALE |
|---|---:|---:|---:|
| Screens | 0 | 0 | 0 |
| Capabilities | 0 | 1 (`CAP-PLAT-001` T-085 five-service restricted release — `SPEC_ONLY`) | 0 |
| Interactions | 0 | 0 | 0 |

Arbitrary `UNKNOWN` was not fabricated to inflate coverage; every surface has an explicit status/evidence or `NOT_APPLICABLE`. However, **verification confidence is bounded**:

- `RUNTIME_VERIFIED` for prototype (62 interactions) reuses local Chromium fixture evidence from 2026-12-22; it does not verify production backend, real auth/Turnstile/OAuth/MFA/tokens, realtime STOMP, or T-085 live stack.
- `TEST_VERIFIED` for production capabilities/interactions refers to existing test files found in `origin/develop` source; **tests were not re-run** in this session.
- Verification distribution: screens — 33 RUNTIME_VERIFIED, 12 TEST_VERIFIED, 2 SOURCE_VERIFIED; capabilities — 48 RUNTIME_VERIFIED, 21 TEST_VERIFIED, 3 SOURCE_VERIFIED, 1 NOT_VERIFIED; interactions — 62 RUNTIME_VERIFIED, 18 TEST_VERIFIED, 1 SOURCE_VERIFIED. `SOURCE_VERIFIED` items were inspected in source only; no runtime/test check was performed for them in this session.
- 7 of 58 historical gaps that were already deferred by prior audits remain `DEFERRED`; 51 remain `PARTIALLY_RESOLVED` (prototype mock exists, but production/full parity is not complete). `check-stale.mjs` currently says `IN_SYNC` against the captured dirty baseline; it will report `NEEDS_REVERIFICATION` after later source edits.

## Findings corrected from earlier assumptions

- **Workspace members, Workspace settings lifecycle, Workspace audit logs, Board reports, Board automation, custom fields, attachments, dependencies, CI failure clustering, AI chat, AI task breakdown, AI board draft, task summary** were once assessed as missing in prototype-era audits; in fact production implementations exist on `origin/develop` (or production ChatPanel/AiBoardDraftModal etc.). They are recorded as production `IMPLEMENTED` + prototype `NOT_IMPLEMENTED`/`PARTIAL`, not global missing.
- **Prototype already has UI interactions** previously assumed missing: notification mark-unread/pin/seen representation, claim/handoff, CI pass/fail demo controls, dashboard aggregation sample, settings Members/Repos/Channels/Preferences tabs. These are recorded as `LOCAL_STATE`/`PARTIAL` mock, with contract restrictions (GAP-041/042/048/051/052).
- **Two production routes added after prototype fork**: `/workspaces/:workspaceId/settings` and `/workspaces/:workspaceId/audit-logs` exist in `frontend/src/App.tsx` on develop; mapped to SCR-WORK-004/005 with `REUSE` next action.
- **Duplicated implementations** identified (see `DESIGN_DECISIONS.md` and gap records): Kanban drag (production `@dnd-kit/react` vs gallery `@dnd-kit/core`; two board renderers), AuthLayout vs AuthCard (two auth layout implementations with responsive drift), TableSection (TanStack) vs production BoardListView (HTML), KiboCalendar vs BoardCalendarView, SprintReview vs BacklogSprintPage, Dashboard/MyTasks/Reports split vs dashboard sample, notification bell/dropdown vs Inbox, chat Triage AI vs production ChatPanel (not duplicates — different capabilities), workspace settings tabs vs production per-page settings, custom field/label/dependency/archive UI missing on prototype (reuse production), TaskDetail prototype vs production TaskDetailModal (two detail implementations with field/limit drift).

## Design drift discovered (owner review required; not fixed here)

1. **DEC-017 / GAP-059** — Auth illustration responsive behavior: production `AuthLayout` renders `BranchIllustration` as an `h-28` top strip on mobile and side panel from `md`; prototype `AuthCard` hides it below `55rem`. Audit 11 explicitly says the prototype responsive adjustment is not pixel-confirmed against `AuthLayout`.
2. **DEC-018** — `DESIGN_SYSTEM.md` documents success/warning/destructive/chart tokens; production `frontend/src/index.css` defines shared `--df-*` tokens matching gallery but not the extra success/warning/destructive custom properties (gallery adds semantic tokens). Verify before migration.
3. **DEC-023 / GAP-060** — Prototype `TaskDetail` title input `maxLength=160` and comment textarea `maxLength=1500` vs production `TASK_TITLE_MAX_LENGTH=255` (code points, backend `TaskManagementService.MAX_TITLE_CODE_POINTS=255`) and comment `maxLength=5000` in `TaskDetailModal`. Prototype quick-create already validates 255 code points.
4. **Navigation IA difference** (DEC-003) — Production `WorkspaceShell` sidebar groups Workspace/My tasks/Boards/Members/Repositories + bottom profile link; prototype sidebar groups Work/Planning/Operations with fixed fixture scope switchers and dropdown personal menu. Prototype also defaults `#product` entry to Dashboard while production has no dashboard route.
5. **Prototype comment limit / missing fields** — many task fields present in production `TaskDetailModal` are absent/read-only in prototype `TaskDetail` (documented as interactions missing states).

## Known gaps / not completed

- No UI/prototype/backend changes were made (as required). Design drift items are recorded only; owner must decide.
- Production source runtime was not exercised; backend endpoints were enumerated statically. Existing tests referenced in `testReferences` were not executed.
- Gallery scripts `table.mjs`, `review-axe.mjs`, `triage-matrix.mjs` remain known legacy failures per audit 11/12 (GAP-055) — not re-run.
- T-085 restricted release profile remains `SPEC_ONLY` (CAP-PLAT-001, GAP-058) with 0/47 tasks; not verified.
- Some prototype `RUNTIME_VERIFIED` records reuse evidence captured before 7 source fingerprint changes (see baseline section); they remain useful review evidence but should be re-run before decision freeze.
- Wireframes `GAP-ANALYSIS.md` references older checkout `615ee37`/`757eac7`; kept as historical reference only (DEC-019).
