# Đợt 7 · Tích hợp đợt 6, phân tích CI và AI — REVIEW

## 1. Bối cảnh và phân tách bề mặt đánh giá

- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype`
- Branch: `feature/devflow-ui-prototype`
- HEAD: `8640b8d46e5ec6d4320ca647125d7c1d1d9de1f2`
- `origin/develop`: `e9cb0b396ec20572ac8d09a737fdb4fc4e831821`
- Chế độ: inline, 0 worker, không gọi reviewer subagent, không sửa `evidence/migration-readiness/`, không sửa production, không commit/push.
- **Trạng thái ghép đợt 6 + 7:** **ĐÃ GHÉP VÀO PROTOTYPE CHÍNH (`127.0.0.1:4180`)** sau khi Owner xác nhận Multiple Assignees hoàn tất và bàn giao quyền ghi file chung. Đã giữ nguyên Multiple Assignees và áp sạch [batch-7-integration.patch](patches/batch-7-integration.patch) trên 6 file (`Board.tsx`, `product/index.tsx`, `Runs.tsx`, `TaskDetail.tsx`, `WorkspaceSettings.tsx`, `TaskCollaborationPanel.tsx`).
- **Phân tách bề mặt:**
  - **Product tích hợp (`4180`):** Đã ghép đợt 6 (đã sửa lỗi) + **5/5 nhóm đợt 7** (GAP-042..046) + sửa lỗi `bulk assign` & `workload` đa người phụ trách. Giữ **GAP-041 `DEFERRED`**.
  - **Canonical JSON & tài liệu Registry:** Đã cập nhật `gaps.json` (GAP-035..040, GAP-042..046 → `PARTIALLY_RESOLVED` kèm `partialCriterion` và `symbol`; giữ `GAP-041` `DEFERRED`) và sinh lại markdown qua `generate.mjs`.
  - **Production:** Không chạm.

## 2. File mới đã đồng bộ vào repo

- `docs/component-gallery/src/product/ai-review/model.ts` (GAP-042..046, pure domain logic & deterministic UUID/fixture helpers)
- `docs/component-gallery/src/product/ai-review/CiProvenanceBar.tsx` (GAP-042 + badge GAP-041 DEFERRED)
- `docs/component-gallery/src/product/ai-review/TaskSummaryPanel.tsx` (GAP-043)
- `docs/component-gallery/src/product/ai-review/AiBoardDraftDialog.tsx` (GAP-044)
- `docs/component-gallery/src/product/ai-review/TaskAiFixPanel.tsx` (GAP-045)
- `docs/component-gallery/src/product/ai-review/AiChatPanel.tsx` (GAP-046, safe Markdown React renderer, không `dangerouslySetInnerHTML`)
- `docs/component-gallery/src/product/task-collaboration/sessionStore.ts` (fix mất state checklist/watcher/attachment/activity khi đóng/mở task)
- `docs/component-gallery/tests/batch-7-model.mjs`
- `docs/component-gallery/tests/batch-7-product.mjs`
- `docs/product-registry/evidence/batch-7/baseline-checksums.sha256`
- `docs/product-registry/evidence/batch-7/patches/batch-7-integration.patch`
- `docs/product-registry/evidence/batch-7/proposed-canonical-updates.md`

## 3. Sửa lỗi chuyển tiếp từ Review đợt 6 & việc chuyển tiếp đợt 5

### Đã sửa trong bản sao `4187` (gồm trong patch tích hợp)
1. **GAP-035/036/037 mất dữ liệu khi đóng/mở task:** Nâng state lên `sessionStore.ts` theo khóa `${workspaceId}::${boardId}::${taskId}`. Đã kiểm chứng cả unit test lẫn E2E Chromium (thêm `ReviewB7Persist` → Escape → mở lại `#product/board/task/T-201` không reload → vẫn còn).
2. **Scope & quyền thực trong `TaskDetail.tsx`:** Thay hardcode `boardArchived={false}` và `workspaceId="devflow"` bằng giá trị thật từ `work.state.boards` và `work.state.workspaces`.
3. **Presence lặp đôi & sai ID trên `Board.tsx`:** Gỡ bản render trùng thứ 2; truyền prop `boardId={board.id}` thay vì `boardName`.

### Đã sửa trong vòng tích hợp `4180` (Batch 5 carry-over)
- `docs/component-gallery/src/product/board-review/model.ts` (`case "assign"`): đồng bộ `task.assigneeIds = command.owner && command.owner !== "unassigned" ? [command.owner] : []` khi gán hàng loạt.
- `docs/component-gallery/src/product/board-review/reports.ts` (`computeBoardReport`): tính workload cho mọi phần tử duy nhất trong `task.assigneeIds` (fallback `task.owner || "unassigned"`).
- Xác minh: `BULK_ASSIGN_AND_WORKLOAD_FIX=OK {"owner":"AL","assigneeIds":["AL"],"tlCount":8,"xlCount":7}`.

## 7. Kết quả kiểm chứng trên Product tích hợp (`http://127.0.0.1:4180`)

| Lệnh | Exit | Kết quả |
|---|---|---|
| `npx vite build --outDir /tmp/b7_main_dist` | 0 | Built in **4.60s** |
| `node tests/batch-7-model.mjs` | 0 | **8/8 PASS** |
| `node tests/batch-6-model.mjs` | 0 | **13/13 PASS** |
| `node tests/batch-5-model.mjs` | 0 | **8/8 PASS** |
| `B7_URL=http://127.0.0.1:4180 node tests/batch-7-product.mjs` | 0 | **ALL BATCH-7 BROWSER E2E CHECKS PASSED** (0 console/page error, 0 external request, mobile overflow `0px`) |
| `B6_URL=http://127.0.0.1:4180 node tests/batch-6-product.mjs` | 0 | **ALL BATCH-6 BROWSER E2E CHECKS PASSED** |
| `node tests/batch-5-product.mjs` | 0 | **PASS** (T-323 E2E + 4 tổ hợp 1440×900/390×844 VI/EN light/dark) |
| `node tests/batch-4-e2e.mjs` | 0 | **PASS** (T-323 E2E + 4 tổ hợp 1440×900/390×844 VI/EN light/dark) |
| `node tests/ai-actions.mjs` | 0 | **PASS** (1440 & 390) |
| `node docs/product-registry/scripts/generate.mjs` | 0 | Sinh lại markdown (`changed: 1`) |
| `node docs/product-registry/scripts/validate.mjs` | 0 | `ok: true`, **0 errors, 0 warnings** |
| `node docs/product-registry/scripts/check-stale.mjs` | 0 | `NEEDS_REVERIFICATION` (revision fields changed 2, production paths changed 54, preview paths changed 46, stale evidence 72) — báo trung thực, không che hash |
| `node docs/product-registry/scripts/test.mjs` | 1 | Lỗi baseline dòng 64 (fingerprint lệch có sẵn từ trước) |
| `git diff --check` | 0 | Sạch |

## 4. Kết quả 5 nhóm đợt 7 + GAP-041

| GAP | Nguồn `origin/develop` đối chiếu | Hành vi đã triển khai & kiểm chứng (`4187`) | Quyền / Giới hạn |
|---|---|---|---|
| **GAP-041** | `FAILURE_OWNERSHIP.md`, `audit/12-DUPLICATION_REVIEW.md` | **Giữ `DEFERRED`.** Hiển thị badge `GAP-041: DEFERRED`, tách attribution commit/PR khỏi trách nhiệm xử lý lỗi. Không giả lập API ghi production, không đổi assignee task, không tự tạo ticket. | Không áp dụng ghi. |
| **GAP-042** | `GitCiReadController.java`, `TaskPullRequestController.java` | `CiProvenanceBar` gắn `repository`, `prNumber`, `headSha`, `runId`, `attempt`, `source` (`provider_sample` / `simulated_run`). Phân biệt 2 repo cùng PR `#142` (`repo-web#142` vs `repo-api#142`), `PENDING`, `MISSING_LOG`, chặn webhook muộn (`LATE_WEBHOOK_DROPPED`), nhận head mới, **chặn client tự ép `PASSED` (`CLIENT_OVERRIDE_BLOCKED`)**. | Đọc công khai trong scope board. |
| **GAP-043** | `TaskSummaryController.java`, `TaskSummarySection.tsx` | `TaskSummaryPanel` gọi cục bộ từ thread + Git đúng task; xử lý `AI_SUMMARY_NO_INPUT`, `TASK_ARCHIVED`, `WORKSPACE_ACCESS_DENIED`, `TIMEOUT` và lỗi Git degraded (`thread-only`). Chỉnh overview cục bộ, thêm/bỏ mục, discard không ghi task. Tách riêng khỏi phân tích CI. | Khóa khi `boardArchived=true`. |
| **GAP-044** | `BoardDraftController.java`, `AiBoardDraftModal.tsx` | `AiBoardDraftDialog` luồng prompt → sửa draft → bỏ hoặc xác nhận → tạo board. Thử `AI_SCHEMA_INVALID`, `TIMEOUT`, `WORKSPACE_ACCESS_DENIED` (MEMBER), idempotency chống bấm hai lần (`idempotencyKey`), và `WORKSPACE_MISMATCH` khi đổi workspace. Không tạo trước khi xác nhận. | Chỉ `OWNER`/`ADMIN`. |
| **GAP-045** | `SuggestedFixController.java`, `AiChecklistController.java`, `TaskAiFixSection.tsx`, `aiFixCommand.ts` | `TaskAiFixPanel` gắn đúng `taskId` và `attempt` (1/2). Xử lý đủ mã lỗi `CI_SUMMARY_NOT_FOUND` (`no-link`, `processing`, `summarizing`, `terminal`), `WORKSPACE_ACCESS_DENIED`, `CI_SUMMARY_EXPIRED`. Không tự dựng diff khi `diff === null`. Copy Markdown và lệnh MCP theo UUID (không thực thi). Chọn & lưu từng mục checklist, retry chỉ mục lỗi, chống nhân đôi, đồng bộ `sessionStore` qua đóng/mở task. | Khóa khi `boardArchived=true`. |
| **GAP-046** | `ChatGatewayController.java`, `ChatPanel.tsx`, `TaskProposalCard.tsx` | `AiChatPanel` mô phỏng stream, cancel, retry, trả lời có grounding theo `workspaceId`/`boardId`. Đề xuất task chỉnh được, xác nhận mới tạo task vào board, từ chối không ghi. Đổi workspace tự hủy stream cũ và bỏ chunk muộn. Safe Markdown render bằng React elements (không `dangerouslySetInnerHTML`, chặn `javascript:`/`data:`). | Tôn trọng scope workspace/board hiện tại. |

### Hai hành trình xuyên suốt (đã PASS trên Chromium `4187`)
1. `T-201` → tải đề xuất sửa (attempt #1) → lưu checklist một phần (mục #1 lưu, mục #2 lỗi) → bấm Retry mục lỗi → xác nhận xuất hiện trong `TaskCollaborationPanel` → Escape đóng → mở lại `T-201` không reload → vẫn còn mục đã lưu.
2. Mở `AI Chat` → gửi prompt chia task → sửa tiêu đề proposal #1 → bấm Xác nhận tạo → bấm Từ chối proposal #2 (không ghi).

## 5. Lệnh kiểm tra và kết quả thực tế

| Lệnh | Môi trường | Exit | Kết quả |
|---|---|---|---|
| `diff -u` checksum bản sao vs worktree | `/tmp/devflow-gallery-b7-4VjOmt` | 0 | `CHECKSUMS_MATCH=OK` |
| `npx vite build --outDir /tmp/b7_dist` | bản sao | 0 | Built in **4.47s** |
| `node tests/batch-7-model.mjs` | bản sao | 0 | **8/8 PASS** |
| `node tests/batch-6-model.mjs` | bản sao | 0 | **13/13 PASS** |
| `node tests/batch-5-model.mjs` | bản sao | 0 | **8/8 PASS** |
| `B7_URL=http://127.0.0.1:4187 node tests/batch-7-product.mjs` | bản sao (`4187`) | 0 | **ALL BATCH-7 BROWSER E2E CHECKS PASSED** (0 console error, 0 page error, 0 external request, mobile 390×844 overflow `0px`) |
| `B6_URL=http://127.0.0.1:4187 node tests/batch-6-product.mjs` | bản sao (`4187`) | 0 | **ALL BATCH-6 BROWSER E2E CHECKS PASSED** |
| `node tests/batch-5-product.mjs` | bản sao (`4187`) | 0 | **PASS** (T-323 E2E + 4 tổ hợp 1440×900/390×844 VI/EN light/dark) |
| `node tests/batch-4-e2e.mjs` | bản sao (`4187`) | 0 | **PASS** (T-323 E2E + 4 tổ hợp 1440×900/390×844 VI/EN light/dark) |
| `node tests/ai-actions.mjs` | bản sao (`4187`) | 0 | **PASS** (1440 & 390) |
| `node tests/settings-actions.mjs` | bản sao (`4187`) | 1 | Legacy locator tìm text `devflow/mobile` trong `<Repositories />` cũ đã được đợt 6 thay bằng `<RepositoryConnectionsPanel />` |
| `node tests/product-journeys.mjs` | bản sao (`4187`) | 1 | **PASS**: `keyboard-reduced-motion`, `touch`, `recovery`, `deep-links`. **FAIL legacy (do bố cục Task Detail tối giản đợt 5)**: `morning` (`Phụ trách`), `planning` (`Hạn chót`), `keyboard-search-settings` (`New comment`) |
| `patch -p1 --dry-run < batch-7-integration.patch` | worktree | 0 | `B7_PATCH_DRY_RUN=OK` (6 file, 394 dòng) |
| `git diff --check` | root | 0 | Sạch, không whitespace error |

## 6. Cách áp patch khi có bàn giao Multiple Assignees

```sh
cd docs/component-gallery
patch -p1 --dry-run < ../product-registry/evidence/batch-7/patches/batch-7-integration.patch
patch -p1 < ../product-registry/evidence/batch-7/patches/batch-7-integration.patch
```

Sau khi ghép, chạy lại `vite build`, `batch-5-*`, `batch-6-*`, `batch-7-*`, `batch-4-e2e`, `ai-actions`, cập nhật canonical JSON theo [proposed-canonical-updates.md](proposed-canonical-updates.md), rồi chạy `generate.mjs`, `validate.mjs`, `check-stale.mjs`, `test.mjs` và `git diff --check`.
