# Overnight Turn 1/5 · Batch 6 & 7 Integration Regression — REVIEW

## 1. Bối cảnh và tuân thủ giới hạn

- Thời gian bắt đầu: `2026-12-22T17:45:55Z` · Hoàn thành: `2026-12-22T17:48:28Z`
- Checkpoint 80%: `2026-12-22T18:09:45Z` · Dừng cứng: `2026-12-22T18:15:45Z` (kết thúc sớm vì đã đạt mục tiêu).
- Chế độ: trực tiếp inline, **0 worker**, không gọi subagent/agent khác.
- Model xác minh: `Gemini Helium (Medium)` (`gemini-helium medium`).
- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` (bảo toàn worktree bẩn và evidence cũ).
- Phạm vi ghi: chỉ `docs/component-gallery/tests/product-journeys.mjs` và thư mục evidence mới `docs/product-registry/evidence/overnight-1/`.
- Không sửa production, không sửa Registry canonical chung, không đổi nhánh, không commit/push/PR/Trello/dịch vụ thật, không tự phê duyệt thiết kế.
- Server chính: `http://127.0.0.1:4180` (`HTTP 200`).

## 2. Tái hiện & sửa 3 ca legacy `product-journeys.mjs` (không nới assertion)

### Tái hiện trước khi sửa (`product-journeys-before.log`, exit `1`)
- `PASS`: `keyboard-reduced-motion` (1), `touch` (2), `recovery` (2), `deep-links` (1)
- `FAIL`:
  1. `morning`: chờ `dt` `"Phụ trách"` + `dd` chứa `"Tien Lam"` (exact). Thực tế bố cục Task Detail tối giản đã được owner duyệt (`OWNER_APPROVALS.md`) dùng `TaskMetaSummary` hiển thị avatar + mã viết tắt `ids.join(", ")` (`TL`).
  2. `planning`: chờ nút `/Hạn chót|Due date/` ngay trên thân Task Detail. Thực tế bố cục tối giản đã gom toàn bộ form sửa vào nút `Cấu hình` (`[data-open-task-config]`) mở modal `[data-task-config-dialog]` với input `date` nhãn `Hạn chót`/`Due` và nút `Lưu thuộc tính`/`Save fields`.
  3. `keyboard-search-settings`:
     - Bước 1: chờ textbox `"New comment"`. Thực tế `TaskDiscussionPanel` dùng `aria-label` `"Comment body"` (`"Nội dung bình luận"`).
     - Bước 3 (phát hiện khi chạy lại sau khi sửa bước 1, xem `product-journeys-3cases-attempt1.log`): chờ nút `Connect repository` bị `disabled`. Thực tế Batch 6 thay `<Repositories />` bằng `<RepositoryConnectionsPanel />`, với `MEMBER` thì hiển thị badge `"Read-only (MEMBER)"` và ẩn hoàn toàn nút `Connect repository`.

### Thay đổi đã áp dụng (chỉ file test `docs/component-gallery/tests/product-journeys.mjs`)
- `assignDue(page, day)`: mở modal `Cấu hình`, điền `2026-12-DD` vào ô `Hạn chót`/`Due`, bấm `Lưu thuộc tính`/`Save fields`, nhấn `Escape` đóng modal, xác nhận `[data-task-meta-summary]` hiện ngày mới.
- `morning` (bước 2 & 4): kiểm tra chính xác `span` cuối trong `dd[data-task-assignees]` bằng `"TL"` (không nới lỏng — giữ exact match cho Tien Lam).
- `keyboard-search-settings` (bước 1): đổi locator sang textbox `"Comment body"`.
- `keyboard-search-settings` (bước 3): kiểm tra `"Read-only (MEMBER)"` hiển thị và nút `"Connect repository"` bị `hidden` (chặt hơn `isDisabled`).
- Diff lưu tại: [product-journeys.diff](product-journeys.diff). (Các dòng thay đổi trên `Mobile`/`T-301`/`Studio` trong `git diff` là trạng thái dirty có sẵn từ trước phiên này.)

## 3. Kiểm tra lưu checklist, bulk nhiều assignee & workload

- **Lưu checklist qua đóng/mở task (Batch 6 follow-up & Batch 7 Journey 1):** Đạt cả unit test (`batch-7-model.mjs`) lẫn E2E Chromium thật trên `4180` (`batch-7-product.mjs`: `PASS E2E: Batch-6 checklist persists across close/reopen`, `PASS E2E: Journey 1 (Suggested Fix -> partial save -> retry -> reopen)`).
- **Bulk assign nhiều assignee & workload:** Chạy kiểm chứng trực tiếp trên `model.ts` và `reports.ts` (`bulk-workload-check.log`, exit `0`):
  - `T-201` có `assigneeIds: ["TL", "XL"]` (`points: 3`), `T-202` có `["TL", "TL"]` (`points: 5`, dedupe), `T-203` legacy `owner: "XL"` (`points: 2`).
  - Delta workload: `TL` = `+2 task / +8 pts`, `XL` = `+2 task / +5 pts`.
  - Bulk assign `T-201` sang `"AL"` → `owner: "AL"`, `assigneeIds: ["AL"]`.
  - Bulk unassign `T-201` (`""`) → `owner: ""`, `assigneeIds: []`.
  - Kết quả: `BULK_MULTI_ASSIGNEE_AND_WORKLOAD=OK`.

## 4. Bảng lệnh, exit code và kết quả thực

| Lệnh | Exit | Kết quả | Log |
|---|---:|---|---|
| `node docs/product-registry/scripts/check-stale.mjs` | 0 | `NEEDS_REVERIFICATION` (revision 2, prod 54, preview 46, stale 72) — có sẵn từ baseline, không sửa Registry chung | chạy trực tiếp |
| `node docs/product-registry/scripts/query.mjs --module board` | 0 | 10 screens, 12 capabilities, 15 interactions, 11 decisions, 14 gaps | chạy trực tiếp |
| `node tests/product-journeys.mjs` (trước khi sửa) | 1 | 4 PASS, 3 FAIL (`morning`, `planning`, `keyboard-search-settings`) | [product-journeys-before.log](product-journeys-before.log) |
| `node tests/product-journeys.mjs morning planning keyboard-search-settings` (lần 1) | 1 | `morning` PASS (5), `planning` PASS (4), `keyboard-search-settings` FAIL bước 3 (`Connect repository`) | [product-journeys-3cases-attempt1.log](product-journeys-3cases-attempt1.log) |
| `node tests/batch-5-model.mjs` + `batch-6-model.mjs` + `batch-7-model.mjs` | 0 | **8/8 + 13/13 + 8/8 PASS** | [model-tests.log](model-tests.log) |
| Inline Node check bulk multi-assignee & workload | 0 | `BULK_MULTI_ASSIGNEE_AND_WORKLOAD=OK` | [bulk-workload-check.log](bulk-workload-check.log) |
| `npx vite build --outDir /tmp/overnight1_dist` | 0 | Built in **4.58s** | [vite-build.log](vite-build.log) |
| `node tests/product-journeys.mjs` (sau khi sửa, toàn bộ 7 ca trên `4180`) | 0 | **7/7 PASS** (`morning` 5, `planning` 4, `keyboard-search-settings` 3, `keyboard-reduced-motion` 1, `touch` 2, `recovery` 2, `deep-links` 1) | [product-journeys-after.log](product-journeys-after.log) |
| `B6_URL=http://127.0.0.1:4180 node tests/batch-6-product.mjs` | 0 | **ALL BATCH-6 BROWSER E2E CHECKS PASSED** | [b6-b7-product.log](b6-b7-product.log) |
| `B7_URL=http://127.0.0.1:4180 node tests/batch-7-product.mjs` | 0 | **ALL BATCH-7 BROWSER E2E CHECKS PASSED** | [b6-b7-product.log](b6-b7-product.log) |
| `git diff --check` | 0 | Sạch, không lỗi whitespace | chạy trực tiếp |

## 5. Hướng tái hiện & file đã thay đổi

- Tái hiện toàn bộ từ `docs/component-gallery`:
  - `node tests/product-journeys.mjs`
  - `B6_URL=http://127.0.0.1:4180 node tests/batch-6-product.mjs`
  - `B7_URL=http://127.0.0.1:4180 node tests/batch-7-product.mjs`
  - `npx vite build --outDir /tmp/overnight1_dist`
- File thay đổi:
  - `docs/component-gallery/tests/product-journeys.mjs`
- Evidence mới tạo (không ghi đè evidence cũ):
  - `docs/product-registry/evidence/overnight-1/REVIEW.md`
  - `docs/product-registry/evidence/overnight-1/product-journeys-before.log`
  - `docs/product-registry/evidence/overnight-1/product-journeys-3cases-attempt1.log`
  - `docs/product-registry/evidence/overnight-1/product-journeys-after.log`
  - `docs/product-registry/evidence/overnight-1/product-journeys.diff`
  - `docs/product-registry/evidence/overnight-1/model-tests.log`
  - `docs/product-registry/evidence/overnight-1/bulk-workload-check.log`
  - `docs/product-registry/evidence/overnight-1/vite-build.log`
  - `docs/product-registry/evidence/overnight-1/b6-b7-product.log`

## 6. Ghi chú còn mở (ngoài phạm vi lượt 1)

- `tests/settings-actions.mjs` (đã ghi ở `batch-7/REVIEW.md`) vẫn còn legacy locator `devflow/mobile` của `<Repositories />` cũ.
- Registry ở trạng thái `NEEDS_REVERIFICATION` (dành cho lượt cuối cập nhật canonical JSON, sinh lại markdown và chạy `validate.mjs`/`test.mjs`).
