# Migration Readiness Review — DevFlow UI → Production Frontend

- **Run ID:** `run-20261222T1724Z`
- **Timestamp (UTC):** `2026-12-22T17:24:47Z` → `2026-12-22T17:26Z`
- **Mode:** Inline, 0 workers (no delegation, no subagents, no canonical edits)
- **Model verified:** `Gemini Helium (Medium)` (per session runtime setting)
- **Scope:** Read-only assessment against `origin/develop` (`91d6d5c1f8c4d4921d3f214111c8d407b7891747`) and worktree `HEAD` (`1882cb94066bdf7a251b9a5e0447ef9c1e0a0770`) with uncommitted preview/registry changes.

## 0. Baseline, Refs & Integrity Checksums

| Field | Value |
| --- | --- |
| `pwd` | `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` |
| Branch | `feature/devflow-ui-prototype` |
| `HEAD` | `1882cb94066bdf7a251b9a5e0447ef9c1e0a0770` |
| `origin/develop` | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` (ahead 3, behind 0 vs `mergeBase`) |
| `FRONTEND_MIGRATION_PLAN.md` stale ref | References `feeedca` / `bcc136d`. `bcc136d` **is an ancestor** of `91d6d5c1`. Since then `origin/develop` added PR #108 (T-081), #111 (T-082), #113 (auth hardening/refresh rotation), #116 (M-003), #117 (T-072 MFA/sessions), #119 (T-085 5-service migration plan). All claims below are re-verified on `91d6d5c1`. |
| Worktree dirty count | `97` entries from `git status --short` (only Gallery/Prototype & Product Registry changes; zero `frontend/` or `backend/` drift vs `91d6d5c1` per `git diff --stat 91d6d5c1 -- frontend/ backend/`). |

### Surveyed Registry Checksums (SHA-256)

| File | SHA-256 |
| --- | --- |
| `docs/product-registry/data/metadata.json` | `cc783846b84284497c2aa8dd50538d503a8758b110af794b430396b821e64042` |
| `docs/product-registry/data/capabilities.json` | `a77b8aac1ef4bc556c51ec818058a29bf097ec3eec2e7f39ae8ecc3d6933984a` |
| `docs/product-registry/data/screens.json` | `5d1adbe192b5642652b155e64592c3a8600d34d157260fe35778f43cb7e2e376` |
| `docs/product-registry/data/interactions.json` | `54aa46a873f6d288efeb27fcda62f2d3a74435277733d884c0139deebf62d1c5` |
| `docs/product-registry/data/decisions.json` | `1f488139a6a7514469a3fc8fa2f5e1aee3075c30172830f21f03aa95b39bcd94` |
| `docs/product-registry/data/gaps.json` | `62220dbe5f6f4782333e10844f6c7a02a0137a2134c7b4f2dcaec0bd00790854` |
| `docs/product-registry/data/routes.json` | `d7e25b0e857e4bfe01bf653a8917743261e08f068480c93749e1fc2d621df7de` |
| `docs/product-registry/data/ui-assets.json` | `77af2416f2267d45076c0498809dababb973ae16557fc3c15a0e450b3c7cfb2d` |

Full machine-readable output is saved in [checksums.txt](checksums.txt).

---

## 1. Capability Inventory by Actual Status

Total canonical records: **73 capabilities**, **47 screens**, **81 interactions**, **25 decisions**, **60 gaps**, **147 routes**, **29 UI assets**.

### Migration Readiness Breakdown (73 Capabilities)

| Category | Count | Meaning |
| --- | ---: | --- |
| **Ready (`migrationReadiness: READY`)** | **0** | Zero capabilities have completed scoped approval + verified business parity + contract compatibility + resolved blockers. |
| **Blocked (`migrationReadiness: BLOCKED`)** | **8** | Explicitly blocked by unresolved gaps: `CAP-AUTH-001` (`GAP-059`), `CAP-TASK-001` (`GAP-060`), `CAP-TASK-003` (`GAP-060`), `CAP-GITCI-003` (`GAP-040`), `CAP-AI-001` (`GAP-046`), `CAP-AI-002` (`GAP-046`), `CAP-AI-004` (`GAP-044`), `CAP-RT-004` (`GAP-046`). |
| **Not assessed (`migrationReadiness: NOT_ASSESSED`)** | **65** | Not yet evaluated for production migration. Of these: `businessParity` is `NOT_VERIFIED` (60), `MISSING` (2: `CAP-WORK-002`, `CAP-WORK-007`), `PARTIAL` (2), `NOT_APPLICABLE` (1). |
| **Business mismatch (`businessParity: MISMATCH`)** | **2** | `CAP-TASK-001` and `CAP-TASK-003` (both also in `BLOCKED`, linked to `GAP-060` / `DEC-023`). |
| **Gap counts (NOT a readiness %)** | 60 total | `RESOLVED`: 24, `PARTIALLY_RESOLVED`: 10, `NEEDS_REVERIFICATION`: 14, `DEFERRED`: 7 (`6` full-product), `OPEN`: 5. **Do not convert closed GAP counts into a migration-readiness percentage.** |

### `test.mjs` Line 64 Failure Diagnosis

- Command: `node docs/product-registry/scripts/test.mjs` → **EXIT 1**
- Failure: `AssertionError` at `docs/product-registry/scripts/test.mjs:64:12` comparing `digest(bytes)` against `parent.workingTreeFingerprints[file]`.
- Exact mismatching file: `docs/component-gallery/src/sections/TaskDetail.tsx`
  - Expected (baseline snapshot in `metadata.json`): `b8c928c9b13b6598fd7ca64fa9c230ee45d4f8d67d218d276b0be039938c1f5f`
  - Actual (worktree): `96f7c37563cbda03cce64c65babd9cca10ccc41f6887448a4f7d7b3f7ddba3df`
- Root cause: **Source fingerprint drift**, NOT a schema corruption. `TaskDetail.tsx` was modified in the worktree after the Registry baseline was captured (during Task Detail redesign / Batch 5–6 iterations).

### Source Drift vs Historical Evidence Freshness

- `check-stale.mjs` reports:
  - `Baseline NEEDS_REVERIFICATION · revision fields changed 0`
  - `Production paths changed 0 · preview paths changed 33`
  - `Evidence STALE_EVIDENCE · affected evidence records 72`
  - Affected counts: `screens: 12`, `capabilities: 26`, `interactions: 29`, `decisions: 10`, `gaps: 29`, `routes: 30`, `uiAssets: 6`.
- Note: `query.mjs --stale-evidence` returns **0 of 0** because historical records have not yet been flagged stale individually in canonical JSON even though `check-stale.mjs` detects 72 fingerprint-affected records. Updating baseline fingerprints will NOT re-verify those 72 historical evidence claims.

---

## 2. Priority Candidate Comparison (`origin/develop` vs Worktree)

1. **Tokens, Typography, Theme (`DEC-012`, `DEC-018`)**
   - Production `frontend/src/index.css` (`91d6d5c1`) already uses the warm Manrope / terracotta `--df-*` palette (`#fcfbf8`, `#ffffff`, `#ad370d`, dark mode `#191816`, `#ff9d70`).
   - Differences to reconcile:
     - Font declaration: Production uses `font-family: manrope` from `/fonts/manrope-*.woff2`; Gallery uses `font-family: "Manrope"` from `/manrope-*.woff2`.
     - Semantic CSS vars: Gallery `index.css` adds shadcn-compatible tokens (`--background`, `--foreground`, `--primary`, `--secondary`, `--muted`, `--accent`, `--destructive`, `--chart-1..5`, `--sidebar*`), plus `@mantine/*/styles.layer.css`, `tw-animate-css`, and `shadcn/tailwind.css`. Production does **not** have `@mantine/*` or `tw-animate-css`.
     - Theme storage key: Production `frontend/src/components/common/appearance.ts` uses `devflow.appearance` (with `prefers-color-scheme` fallback and try/catch). Gallery `src/theme.tsx` uses `devflow-gallery-theme`. **Must keep `devflow.appearance` in production.**
   - `DEC-018` remains `NEEDS_REVIEW` (semantic tokens parity unapproved).

2. **Primitives & Shell (`CAP-SHELL-001..005`, `DEC-003`, `DEC-013`)**
   - Production `frontend/src/components/common/UiPrimitives.tsx` uses Tailwind utility classes directly with zero Radix/Mantine dependency.
   - Production `frontend/src/components/layout/workspace.css` already implements Direction C hybrid sidebar rail (`--rail-width: 220px`, breakpoint `1100px`), mobile drawer dialog, subnav, and utilities.
   - Production `frontend/package.json` has **zero** Radix, `lucide-react`, `cmdk`, `sonner`, `@mantine/*`, `@tanstack/react-table`, `recharts`, `shiki`, `jotai`, or `next-themes`. Any new dependency requires explicit PR-level justification, license/bundle budget check, and owner sign-off.

3. **Workspace Settings & Audit (`CAP-WORK-002`, `CAP-WORK-007`, `DEC-024`)**
   - **Owner approval status:** Both screens have scoped **Gallery + Prototype** approval (`DEC-024` / `OWNER_APPROVALS.md` 2026-12-22: *"Xác nhận này chỉ áp dụng cho môi trường xem thử bằng dữ liệu mẫu"*).
   - **Production baseline (`91d6d5c1`):** Full real pages exist at `frontend/src/pages/WorkspaceSettingsPage.tsx` (`/workspaces/:workspaceId/settings`) and `frontend/src/pages/WorkspaceAuditLogPage.tsx` (`/workspaces/:workspaceId/audit-logs`), backed by `frontend/src/api/workspaceSettingsApi.ts`, RBAC, NFC length validation (`NAME_MAX = 100`), ProblemDetail error handling, `Retry-After` countdown, abort controllers, and real export download.
   - **Gap:** Prototype approval ≠ production migration readiness. Both still list `parity: MISSING` and explicit blockers `GAP-013` (`CAP-WORK-002`) / `GAP-014` (`CAP-WORK-007`) in canonical JSON, and Batch 2 `FOLLOW_UP.md` noted browser Back draft-loss (fixed later in Batch 3 history check).

4. **Board & Kanban (`CAP-BOARD-001`, `CAP-BOARD-002`, `DEC-022`)**
   - **CRITICAL DnD library divergence:** Production uses **`@dnd-kit/react` `^0.5.0`** (`BoardPage.tsx`, `BoardColumnView.tsx`, `TaskCard.tsx`, mocked in 9 Vitest test files). Gallery Kibo Kanban (`src/components/kibo-ui/kanban/index.tsx`) uses **`@dnd-kit/core` `^6.3.1`**.
   - **Rule:** Do NOT copy Kibo Kanban's `@dnd-kit/core` provider into production or install both DnD packages in parallel. Restyle cards/columns on top of `@dnd-kit/react` instead.

5. **Task Detail (`CAP-TASK-001..003`, `DEC-023`, `GAP-060`)**
   - **Active mismatch (`DEC-023`):** `docs/component-gallery/src/sections/TaskDetail.tsx` still enforces `maxLength={160}` (line 258) for title and `maxLength={1500}` (line 384) for comments. Production `origin/develop:frontend/src/components/board/TaskDetailModal.tsx` enforces `255` (line 1382) and `5000` (line 1678), matching `boardValidation.ts:9` (`TASK_TITLE_MAX_LENGTH = 255`). Prototype `taskOps.ts:4` has `255`, so Prototype is internally inconsistent with Gallery.

6. **Batch 6 Isolation Status**
   - Per `docs/product-registry/evidence/batch-6/FOLLOW_UP.md`, Batch 6 is **NOT merged** into the 4 shared files in this worktree (`WorkspaceSettings`, `Runs`, `TaskDetail`, `Board`). Only a dry-runnable patch exists at `docs/product-registry/evidence/batch-6/patches/batch-6-integration.patch`.
   - Known defect: `GAP-035` loses newly added checklist items when closing and reopening a task in the same tab because `TaskCollaborationPanel.tsx:66` initializes state on mount.

7. **Multiple Assignees Contract Status (Both Sides)**
   - **Production Backend (`origin/develop` `91d6d5c1`):** **NOT IMPLEMENTED.** Zero occurrences of `task_assignees` table/migration, `MAX_TASK_ASSIGNEES`, `ASSIGNEE_LIMIT_EXCEEDED`, or DTO `assigneeIds` field. The only hits for `assigneeIds` are local Java `Set`/`List` variable names in `BoardExportService.java:297` and `BoardReportsService.java:554` collecting single `task.assigneeId()`.
   - **Production Frontend (`origin/develop` `91d6d5c1`):** **NOT IMPLEMENTED.** Zero occurrences of `assigneeIds`, `MAX_TASK_ASSIGNEES`, or `ASSIGNEE_LIMIT_EXCEEDED` in `frontend/src/`.
   - **Prototype (worktree):** **PARTIAL.** Implemented in `docs/component-gallery/src/product/board-review/` (`model.ts:18`, `taskOps.ts:7,15`, `TaskOpsUi.tsx:50`, `session.ts:143`, `export.ts:81`) with `MAX_TASK_ASSIGNEES = 10` and `normalizeAssigneeIds()`. Per Batch 5 `FOLLOW_UP.md`, bulk assign (`model.ts:219`) still only writes `owner` leaving stale `assigneeIds`, and workload (`reports.ts:114`) only counts `owner`.
   - **Conclusion:** Multiple Assignees cannot be migrated as UI-only. It requires a separate backend + frontend contract PR matching `MULTI_ASSIGNEE_PROD_PROMPT.md`.

---

## 3. Recommended Smallest Valuable First PR & Rollout Order

### Recommended PR #1: **Visual Token & Primitive Alignment (CSS-only, Zero Behavior/Dep Changes)**
- **Why first:** Lowest dependency, zero route/API/DnD/permission risk, zero new npm dependencies, unblocks every subsequent UI slice (`WorkspaceSettings`, `WorkspaceAuditLog`, `Board`, `TaskDetail`).
- **Scope (files):**
  - `frontend/src/index.css` — align semantic CSS custom properties (`--df-success`, `--df-warning`, `--df-destructive` + light/dark pairs) only after owner resolves `DEC-018`. Keep `devflow.appearance` storage key and `/fonts/manrope-*.woff2` paths untouched.
  - `frontend/src/components/common/UiPrimitives.tsx` — optional token-only swap if needed for `Badge` / `PriorityBadge` contrast verification.
- **Preconditions (start gates):**
  1. Owner resolves **`DEC-018`** (approve exact semantic CSS token names/values for light & dark).
  2. Fix/re-baseline `docs/product-registry/scripts/test.mjs` line 64 (`TaskDetail.tsx` fingerprint) in a separate Registry maintenance commit (not in the frontend PR).
  3. Confirm baseline production build/lint/test metrics on `origin/develop` (`npm run lint && npm test && npm run build`) in an isolated copy.
- **Tests before/after:**
  - Before: Record `npm run build` JS/CSS gzip sizes for login and board shell + run existing `ThemeToggle.test.tsx`, `PageBoundary.test.tsx`.
  - After: Contrast check (≥4.5:1 text, ≥3:1 focus/controls) in light/dark at 390/768/1280/1440 px, VI/EN; verify CSS gzip delta ≤ `+10 KiB` or `+10%`; verify zero behavior/storage-key changes.
- **Limited rollout & Rollback:** Pure CSS/token PR behind standard `develop` CI gate. Rollback is a single `git revert` with zero data/API migration risk.

### Next PRs Ordered by Dependency (No time estimates without data)
1. **PR #1:** Token & semantic color alignment (`DEC-018` resolved first).
2. **PR #2:** `WorkspaceSettingsPage` visual layout alignment (`CAP-WORK-002`, after `GAP-013` parity verification & `DEC-024` production scope extension). Keep real `workspaceSettingsApi.ts`, RBAC, NFC validation, abort/retry, and back-navigation draft guard.
3. **PR #3:** `WorkspaceAuditLogPage` visual layout alignment (`CAP-WORK-007`, after `GAP-014` parity verification & `DEC-024` production scope extension). Keep URL param validation, real export download, `Retry-After`.
4. **PR #4:** Shell polish (`CAP-SHELL-001/003/004`, keep `useBoardShortcuts.ts`, `I18nProvider`, `appearance.ts`, `PageBoundary`).
5. **PR #5:** Board Card & Column **visual skin only** on existing `@dnd-kit/react` (`CAP-BOARD-002`, keep `DragDropProvider`, zero `@dnd-kit/core`).
6. **PR #6:** Task Detail read-only layout redesign (`CAP-TASK-002`, after `DEC-023` / `GAP-060` resolved so limits stay `255`/`5000` and Batch 6 `GAP-035` persistence is fixed if included).
7. **Separate track (Backend + Frontend):** Multiple Assignees (`MULTI_ASSIGNEE_PROD_PROMPT.md`) — Flyway `task_assignees` migration + DTO + service + frontend `TaskAssigneeMultiPicker`, independent from visual migration.

**Explicitly excluded from production migration:** Demo pages, fixtures, role switcher, sample event triggers, `@dnd-kit/core`, `@mantine/*` global provider, `jotai`, eager `shiki`, second toast library, `next-themes`.

---

## 4. Artifacts in This Run
- [REVIEW.md](REVIEW.md) — This technical review
- [MATRIX.md](MATRIX.md) — Capability & route comparison matrix
- [REGISTRY_UPDATES.md](REGISTRY_UPDATES.md) — Proposed Registry updates for integration session
- [check-stale.json](check-stale.json) — Raw `check-stale.mjs --json` output
- [checksums.txt](checksums.txt) — Exact SHA-256 checksums of surveyed Registry files
