# Đợt 6 · Cộng tác trên task và Git/CI — REVIEW

## 1. Bối cảnh và nguyên tắc chạy song song

- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype`
- Branch: `feature/devflow-ui-prototype`
- HEAD: `1882cb94066bdf7a251b9a5e0447ef9c1e0a0770`
- `origin/develop`: `91d6d5c1f8c4d4921d3f214111c8d407b7891747`
- Chế độ: inline, 0 worker, không gọi reviewer subagent, không sửa file chung khi phiên Multiple Assignees đang chạy.
- Bản sao Gallery riêng: `/tmp/devflow-gallery-b6-kvAIJy` (checksum 218 file khớp 100% trước khi sửa, xem [baseline-checksums.sha256](baseline-checksums.sha256)).
- Server xem thử riêng: `http://127.0.0.1:4186/` (`--strictPort`, không đụng cổng `4180`).
- **Tách bề mặt đánh giá:**
  - **Bản xem thử riêng (4186):** đã chạy và kiểm chứng đủ 6/6 nhóm.
  - **Product tích hợp (worktree chung / 4180):** **chưa ghép**, chờ xác nhận bàn giao từ phiên Multiple Assignees.
  - **Canonical JSON & tài liệu Registry sinh tự động:** **chưa cập nhật** (chỉ ghi đề xuất bên dưới).
  - **Production:** chưa đụng.

## 2. File mới đã đồng bộ vào repo

- `docs/component-gallery/src/product/repository-review/model.ts` (GAP-038, GAP-039, GAP-040)
- `docs/component-gallery/src/product/repository-review/RepositoryConnectionsPanel.tsx` (GAP-038)
- `docs/component-gallery/src/product/repository-review/TaskGitEvidencePanel.tsx` (GAP-039)
- `docs/component-gallery/src/product/repository-review/CiFailureClustersSection.tsx` (GAP-040)
- `docs/component-gallery/src/product/task-collaboration/model.ts` (GAP-035, GAP-036, GAP-037)
- `docs/component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx` (GAP-035, GAP-036, GAP-037)
- `docs/component-gallery/src/product/task-collaboration/BoardPresenceStrip.tsx` (GAP-037)
- `docs/component-gallery/tests/batch-6-model.mjs`
- `docs/component-gallery/tests/batch-6-product.mjs`
- `docs/product-registry/evidence/batch-6/patches/batch-6-integration.patch` (121 dòng, áp dụng sạch `--dry-run`)
- `docs/product-registry/evidence/batch-6/baseline-check-stale.txt`
- `docs/product-registry/evidence/batch-6/baseline-queries.txt`
- `docs/product-registry/evidence/batch-6/baseline-checksums.sha256`

## 3. Patch tích hợp và thứ tự ghép

File patch: [batch-6-integration.patch](patches/batch-6-integration.patch) (đường dẫn tương đối từ `docs/component-gallery/`).

1. `src/sections/WorkspaceSettings.tsx`: gắn `<RepositoryConnectionsPanel />` vào tab `repos`.
2. `src/product/workflows/Runs.tsx`: gắn `<CiFailureClustersSection />` vào cuối danh sách triage CI.
3. `src/sections/TaskDetail.tsx`: gắn `<TaskCollaborationPanel />` dưới discussion và `<TaskGitEvidencePanel />` thay khối Git/CI tĩnh khi `isProductBoard`.
4. `src/Board.tsx`: gắn `<BoardPresenceStrip />` phía trên thanh chuyển view board.

- Kết quả `patch -p1 --dry-run` trên bản gốc: **PASS (`PATCH_DRY_RUN=OK`)**.
- Đối chiếu worktree mới nhất: cả 4 file `WorkspaceSettings.tsx`, `Runs.tsx`, `TaskDetail.tsx`, `Board.tsx` hiện vẫn **UNCHANGED** so với mốc chụp đầu phiên.
- Không sửa `model.ts`/`reports.ts` của `board-review`, không sửa logic assignee, bulk assign, workload hay filter.

## 4. Kết quả từng nhóm GAP (đối chiếu `origin/develop`)

| GAP | Nguồn production đối chiếu | Hành vi đã triển khai & kiểm chứng (bản riêng 4186) | Trạng thái đề xuất khi ghép |
|---|---|---|---|
| **GAP-038** | `GitHubRepositoryOnboardingController.java`, `GitHubRepositoryOnboardingService.java`, `RepositoryConnectionsPage.tsx` | Chọn board cùng workspace, validate `owner/repo`, chặn trùng lặp, chặn board archived, quyền OWNER/ADMIN/MEMBER. Sinh URL + secret giả (`df_mock_whsec_*`) hiển thị **1 lần**, có copy, hướng dẫn cập nhật GitHub, xác nhận trước khi xoay, xoá khi đóng/unmount/đổi workspace/hạ quyền. Không ghi vào URL hay `localStorage`. | Chờ ghép (đã đạt bản riêng) |
| **GAP-039** | `GitCiReadController.java`, `TaskGitBadges.tsx`, `TaskGitActivitySection.tsx`, `TaskPullRequestPanel.tsx` | Batch summary giới hạn `MAX_BATCH_TASK_IDS=50` + dedupe. Phân trang commit/PR. Định danh PR theo `repositoryId#prNumber` (hỗ trợ 2 PR cùng số `#142` khác repo). Chuyển head SHA, chặn check cũ về muộn (`applyHeadChecks`), thử lỗi provider + retry, gắn nhãn `Dữ liệu cũ`, chặn URL không tin cậy (`javascript:alert(1)`). Phân biệt `Provider mẫu` và `Run mô phỏng`. Không đụng GAP-041/042. | Chờ ghép (đã đạt bản riêng) |
| **GAP-040** | `CiFailureClusterController.java`, `CiFailureClustersPanel.tsx` | Duyệt và phân trang cụm lỗi theo repository (`CI_FAILURE_CLUSTER_MAX_PAGE=20`), chặn sai scope workspace, gửi lỗi mẫu chống trùng bằng `clientRequestId`, hiển thị phương pháp (`EXACT_SIGNATURE`, `EMBEDDING_SIMILARITY`, `LEXICAL_FALLBACK`) và lý do fallback, sequence token bỏ kết quả cũ khi đổi repo. | Chờ ghép (đã đạt bản riêng) |
| **GAP-035** | `TaskChecklistController.java`, `TaskWatcherController.java`, `TaskChecklistSection.tsx` | Thêm/sửa/đổi thứ tự/bật-tắt/xóa + badge `done/total`. Giới hạn 50 mục (`CHECKLIST_LIMIT_REACHED` ở mục 51). Rollback khi lỗi lưu, bảo toàn mục `AI`, khóa khi board archived. Watch/unwatch chính mình và hiển thị danh sách, độc lập với assignee. | Chờ ghép (đã đạt bản riêng) |
| **GAP-036** | `TaskAttachmentController.java`, `TaskAttachmentService.java`, `TaskAttachmentsSection.tsx` | Kiểm tra allowlist MIME, chặn thực thi/`.html`/`.svg`, kiểm tra 10 MB, 10 tệp/task và quota 50 MB workspace. Mô phỏng `presign → upload → confirm`, fault injection từng bước + URL hết hạn, retry idempotent theo `clientUploadId`. Preview text an toàn, tải xuống và xác nhận xóa, thu hồi `objectURL` khi đổi task/unmount. | Chờ ghép (đã đạt bản riêng) |
| **GAP-037** | `BoardPresenceController.java`, `TaskActivityHistorySection.tsx`, `BoardPresenceBar.tsx` | Lịch sử hoạt động phân trang đúng `taskId` (`PAGE_SIZE=10`). Presence đúng phạm vi `boardId`: snapshot, join/leave dedupe theo `eventId`, disconnect đánh dấu cũ (`stale`), reconnect nạp lại, đổi board/mất quyền xoá người cũ và bỏ snapshot đến muộn (`requestSeq`). Không suy ra người xem từ assignee. | Chờ ghép (đã đạt bản riêng) |

## 5. Lệnh kiểm tra và kết quả

| Lệnh | Môi trường | Exit | Kết quả |
|---|---|---|---|
| `node docs/product-registry/scripts/check-stale.mjs` | root (chỉ đọc) | 0 | Baseline `NEEDS_REVERIFICATION`, 24 preview path thay đổi, 72 bản ghi evidence cũ |
| `node docs/product-registry/scripts/query.mjs ...` | root (chỉ đọc) | 0 | Đã lưu [baseline-queries.txt](baseline-queries.txt) |
| `npm run build` (`tsc -b && vite build`) | bản sao baseline | 1 (tsc) | **2 lỗi TS baseline có sẵn trước đợt 6**: `src/product/board-review/automation.ts:435` và `src/product/index.tsx:180` |
| `npx vite build --outDir /tmp/b6_dist_baseline` | bản sao baseline | 0 | Built in 4.88s |
| `npx vite build --outDir /tmp/b6_dist_after` | bản sao sau khi nối đợt 6 | 0 | Built in 4.60s |
| `node tests/batch-6-model.mjs` | bản sao | 0 | **13/13 PASS** |
| `B6_URL=http://127.0.0.1:4186 node tests/batch-6-product.mjs` | bản sao (4186) | 0 | **ALL BATCH-6 BROWSER E2E CHECKS PASSED** (0 console error, 0 page error, 0 external request, desktop 1440×900 & mobile 390×844 light/dark) |
| `node tests/batch-5-model.mjs` | bản sao | 0 | **8/8 PASS** |
| `node tests/batch-5-product.mjs` | bản sao (4186) | 0 | **PASS** (desktop E2E + 4 tổ hợp 1440×900 / 390×844 VI/EN light/dark) |
| `node tests/batch-4-e2e.mjs` | bản sao (4186) | 0 | **PASS** (chuỗi T-323 + 4 tổ hợp 1440×900 / 390×844 VI/EN light/dark) |
| `node tests/product-journeys.mjs` | bản sao (4186) | 1 | **PASS**: `keyboard-reduced-motion`, `touch`, `recovery`. **FAIL legacy (do bố cục Task Detail tối giản đợt 5)**: `morning` (`Phụ trách`), `planning` (`Hạn chót`), `keyboard-search-settings` (`New comment`), `deep-links` (`[data-demo]`) |
| `patch -p1 --dry-run < batch-6-integration.patch` | bản gốc tạm | 0 | `PATCH_DRY_RUN=OK` |

## 6. Cách áp dụng khi phiên Multiple Assignees bàn giao

```sh
cd docs/component-gallery
git diff --stat -- src/sections/WorkspaceSettings.tsx src/product/workflows/Runs.tsx src/sections/TaskDetail.tsx src/Board.tsx
patch -p1 --dry-run < ../product-registry/evidence/batch-6/patches/batch-6-integration.patch
patch -p1 < ../product-registry/evidence/batch-6/patches/batch-6-integration.patch
```

Sau khi ghép, chạy lại build, regression (`batch-5-*`, `batch-6-*`, `batch-4-e2e`, `product-journeys`, `settings-actions`), cập nhật JSON canonical Registry rồi chạy `generate.mjs`, `validate.mjs`, `check-stale.mjs`, `test.mjs` và `git diff --check`.
