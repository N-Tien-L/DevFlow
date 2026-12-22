# Verification Report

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
