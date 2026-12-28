# Proposed Product Registry Updates (For Integration Session)

> **Do NOT apply in this run.** This file records exact proposals for the Registry integration session after batch work stabilizes. No canonical JSON or generated Markdown was edited by this review.

1. **Refresh baseline & separate stale evidence (`metadata.json`, `scripts/test.mjs`):**
   - `node docs/product-registry/scripts/test.mjs` fails at line `64` because `docs/component-gallery/src/sections/TaskDetail.tsx` changed SHA-256 from `b8c928c9b13b6598fd7ca64fa9c230ee45d4f8d67d218d276b0be039938c1f5f` to `96f7c37563cbda03cce64c65babd9cca10ccc41f6887448a4f7d7b3f7ddba3df`.
   - After Batch 6 integration and Multiple Assignees settle, capture a new baseline snapshot and mark the 72 fingerprint-affected historical evidence records explicitly as `STALE_EVIDENCE` (so `query.mjs --stale-evidence` reflects the actual count instead of `0 of 0`).

2. **Re-baseline `FRONTEND_MIGRATION_PLAN.md` references:**
   - Replace stale `feeedca` / `bcc136d` citations with the current `origin/develop` SHA (at time of review: `91d6d5c1f8c4d4921d3f214111c8d407b7891747`) and note PR #108, #111, #113, #116, #117, #119.

3. **Decision review items requiring owner sign-off (before production PRs):**
   - **`DEC-018`:** Approve exact semantic light/dark CSS tokens (`--df-success`, `--df-warning`, `--df-destructive`) to unlock **PR #1**.
   - **`DEC-022`:** Reaffirm keeping `@dnd-kit/react` in production and explicitly forbid installing `@dnd-kit/core` alongside it.
   - **`DEC-023` / `GAP-060`:** Fix Gallery `TaskDetail.tsx` (`maxLength={160}` → `255` and `1500` → `5000`) to match production `TaskDetailModal.tsx` and `taskOps.ts`.
   - **`DEC-024`:** Record separate production migration approval scope for `CAP-WORK-002` and `CAP-WORK-007` (current `OWNER_APPROVALS.md` explicitly limits approval to mock preview).

4. **Track Multiple Assignees contract gap explicitly:**
   - Record that `origin/develop` (`91d6d5c1`) has **zero** backend or frontend implementation for `assigneeIds` / `task_assignees` / `MAX_TASK_ASSIGNEES` / `ASSIGNEE_LIMIT_EXCEEDED`, while Prototype has partial support (bulk assign bug at `model.ts:219`, workload at `reports.ts:114`).

5. **Batch 6 status:**
   - Do not promote Batch 6 capabilities (`GAP-035` etc.) until `patches/batch-6-integration.patch` is merged into shared files and the checklist remount state-loss defect (`TaskCollaborationPanel.tsx:66`) is fixed and re-verified.
