# Đợt 5 · Báo cáo kiểm chứng (REVIEW.md)

- **Worktree:** `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype`
- **Nhánh:** `feature/devflow-ui-prototype`
- **HEAD:** `1882cb94066bdf7a251b9a5e0447ef9c1e0a0770`
- **Đối chiếu production:** `origin/develop` (`91d6d5c1f8c4d4921d3f214111c8d407b7891747`)
- **Phạm vi:** Product Prototype (`http://127.0.0.1:4180/#product/board`), mock parity với fixture và adapter cục bộ. Không sửa production, demo hay OpenSpec. Không commit/push.
- **Trạng thái:** 6/6 nhóm đạt trên Prototype (mock parity). Server Gallery cổng 4180 vẫn đang chạy.

## 1. Ba việc chuyển tiếp

| Việc | Trước | Sau | Bằng chứng |
|---|---|---|---|
| **GAP-028 · PDF nhiều trang** | `export.ts` cắt ở 45 dòng (`T-145` bị thiếu khi có 46 task). | Phân trang đầy đủ 45 dòng/trang (`PDF_ROWS_PER_PAGE = 45`), header lặp mỗi trang, footer `Page X of Y`, nhãn `[Archived]`. Đã kiểm tra bằng `pdfinfo` + `pdftotext` thật tại 45 (1 trang), 46 (2 trang), 120 không/có archived (3 trang) — khớp 100% ID với CSV và chặn > 5000 (`EXPORT_LIMIT_EXCEEDED`). Giới hạn còn lại: font Type1 Helvetica chuyển tiếng Việt sang ASCII. | `docs/component-gallery/src/product/board-review/export.ts`, `batch-5-model.log` |
| **Ổn định `batch-4-e2e.mjs` & `batch-4-product.mjs`** | Thư mục tải tạm cố định `/tmp/devflow-batch4-*` với `rmSync`; dòng 110 dùng `waitForTimeout(150)` và locator `Bộ lọc` không exact. | Dùng `fs.mkdtempSync` riêng mỗi lần và dọn đúng thư mục đó trong `finally`. Dùng `exact: true` và `waitFor({ state: "hidden" })` / `visible`. Chạy lặp **3 lần liên tiếp** đều pass 100%. | `docs/component-gallery/tests/batch-4-e2e.mjs`, `batch-4-product.mjs`, `batch-4-e2e.log` |
| **Registry `test.mjs` dòng 64** | Fail do 8 tệp trong `metadata.json -> baseline.workingTreeFingerprints` đã đổi so với snapshot đầu kỳ. | Đã kiểm kê đủ 8 tệp thay đổi, cập nhật lại `workingTreeFingerprints` ở cuối đợt sau khi test xanh; giữ nguyên toàn bộ `verificationEvidence` lịch sử (không che stale). | `baseline/`, `registry-stale.log`, `registry-test.log` |

## 2. Sáu nhóm nghiệm thu

| Nhóm | Module & UI | Tiêu chí đã kiểm chứng | Trạng thái |
|---|---|---|---|
| **GAP-029 · Tạo và sửa** | `taskOps.ts`, `CreateTaskFullDialog`, `TaskExtrasPanel` | Cột, gán/bỏ gán (`""`), đủ priority gồm `urgent`, Markdown an toàn (lọc `<script>`, `javascript:`, HTML), start/due không ngược, tiêu đề 255/256 code points (emoji-safe), mô tả 10.000/10.001, giữ draft khi lỗi, xác nhận bỏ nháp khi đóng khi dirty. | `RESOLVED` (mock) |
| **GAP-030 · Thứ tự và xung đột** | `taskOps.ts`, `product/index.tsx`, `TaskExtrasPanel` | Khóa kéo khi có filter (`data-drag-locked="FILTERED"`), partial load, hoặc board archive; mở sau clear filter. Kiểm tra `If-Match` version conflict giữ draft + nút `Tải bản mới`. Remote-delete khóa lưu. Reconnect bỏ qua event sai board, trùng `eventId`, version cũ. Undo move/archive toast. | `RESOLVED` (mock) |
| **GAP-031 · Vòng đời** | `taskOps.ts`, `ArchivedCardsDrawer` | Archive loại khỏi active views, drawer phân trang, restore, xác nhận xóa vĩnh viễn chỉ cho `ADMIN`/`OWNER` (`MEMBER` bị chặn `FORBIDDEN`). Deep link phân biệt `ACTIVE`/`ARCHIVED`/`DELETED`/`NOT_FOUND`/`FORBIDDEN` theo đúng board. Undo **không** hồi sinh task đã xóa vĩnh viễn. | `RESOLVED` (mock) |
| **GAP-032 · Nhiều nhãn** | `labelsDeps.ts`, `BoardLabelsManager`, `TaskExtrasPanel` | CRUD tên và màu hex, chặn trùng tên không phân biệt hoa/thường (`LABEL_NAME_CONFLICT`), mô phỏng lỗi 429 (`RATE_LIMITED`) giữ nguyên form, gắn/gỡ nhiều nhãn idempotent theo ID, lọc **OR** giữa các nhãn và **AND** với điều kiện khác. | `RESOLVED` (mock) |
| **GAP-033 · Loại, điểm & phụ thuộc** | `labelsDeps.ts`, `TaskExtrasPanel` | Phân biệt story points `0` với chưa nhập (`null`), từ chối giá trị ngoài `{0,1,2,3,5,8,13,21}`. Liên kết hai chiều `blockedBy`/`blocking`, click mở task liên quan, chặn tự liên kết (`SELF_DEPENDENCY`), chu trình trực tiếp & bắc cầu (`DEPENDENCY_CYCLE`), chặn xuyên board (`FORBIDDEN`), đồng bộ `blocked` badge/filter. | `RESOLVED` (mock) |
| **GAP-034 · Thảo luận** | `discussion.ts`, `TaskDiscussionPanel` | Phân trang, reply, `@mention` đúng workspace (`devflow` vs `studio`), 5.000/5.001 code points (emoji-safe), chống gửi trùng qua `clientRequestId`, lỗi gửi giữ nguyên nháp, sửa chỉ cho tác giả (kể cả `ADMIN` không sửa được của người khác), xung đột phiên bản khi sửa, xóa cho tác giả hoặc `ADMIN`/`OWNER`, reaction đếm chính xác. | `RESOLVED` (mock) |

## 3. Ma trận quyền

| Thao tác | `OWNER`/`ADMIN` | `MEMBER` | Board archived |
|---|---|---|---|
| Tạo/sửa task | Cho phép | Cho phép | Bị chặn (`BOARD_ARCHIVED`) |
| Archive/Restore task | Cho phép | Cho phép | Bị chặn (`BOARD_ARCHIVED`) |
| Xóa vĩnh viễn task | Cho phép | Bị chặn (`FORBIDDEN`) | Bị chặn (`BOARD_ARCHIVED`) |
| CRUD nhãn & phụ thuộc | Cho phép | Cho phép | Bị chặn (`BOARD_ARCHIVED`) |
| Sửa bình luận người khác | Bị chặn (`FORBIDDEN`) | Bị chặn (`FORBIDDEN`) | Bị chặn |
| Xóa bình luận người khác | Cho phép | Bị chặn (`FORBIDDEN`) | Bị chặn |

## 4. Quy lỗi baseline & quyết định mở

- **`DEC-023` / `GAP-060` (chưa chốt):** Theo `OWNER_APPROVALS.md`, owner chưa phê duyệt đổi giới hạn ở `TaskDetail.tsx` cũ (`maxLength={160}` / `maxLength={1500}`). Vì vậy:
  - Giữ nguyên `GAP-060` ở trạng thái `OPEN`.
  - Code Đợt 5 mới (`CreateTaskFullDialog`, `TaskDiscussionPanel`, `taskOps.ts`, `discussion.ts`) tuân thủ giới hạn production `255` code points tiêu đề / `5.000` ký tự bình luận.
  - Đề nghị owner chốt một lượt áp dụng `255` / `5.000` cho cả `TaskDetail.tsx` cũ.
- **`tsc -b` baseline:** 2 lỗi có sẵn từ Đợt 4 (`src/product/board-review/automation.ts:435`, `src/product/index.tsx:180`). Không phát sinh lỗi TS mới trong toàn bộ tệp Đợt 5. `vite build` ra thư mục tạm hoàn tất trong `6.40s`.

## 5. Kết quả kiểm thử & lệnh tái hiện

Mọi log lưu trong `docs/product-registry/evidence/batch-5/`.

- `batch-5-model.mjs` — `EXIT=0` (7/7 nhóm, gồm `pdfinfo` + `pdftotext` kiểm chứng PDF 45/46/120).
- `batch-5-product.mjs` — `EXIT=0` (E2E desktop + 4 tổ hợp `1440x900`/`390x844` × VI/EN × light/dark, 0 overflow, 0 console/page error).
- `batch-4-model.mjs` — `EXIT=0` (8/8).
- `batch-4-product.mjs` — `EXIT=0`.
- `batch-4-e2e.mjs` — `EXIT=0` (ổn định 3/3 lần lặp + 1 lượt ghi log cuối).
- `batch-3-model.mjs`, `batch-3-product.mjs`, `batch-3-product-board.mjs`, `card-open.mjs`, `drag-anchor.mjs`, `product-journeys.mjs` — tất cả `EXIT=0`.
- Registry: `generate.mjs` (`EXIT=0`), `validate.mjs` (`EXIT=0`, 0 lỗi, 0 cảnh báo), `check-stale.mjs` (`EXIT=0`, **21** đường dẫn preview thay đổi so với mốc 23 đầu kỳ, **0** đường dẫn production thay đổi, **65** bản ghi evidence lịch sử giữ nguyên trạng thái stale).
- `docs/product-registry/scripts/test.mjs` — xem `registry-test.log`.

## 6. Lỗi thật đã phát hiện & sửa trong đợt

1. `batch-5-model.mjs` bắt lỗi `ops.deleted[taskId]` không gắn `boardId`, khiến xóa `T-201` trên `platform` trả nhầm `DELETED` trên `mobile` thay vì `NOT_FOUND` -> đã sửa `isDeletedOnBoard` trong `taskOps.ts`.
2. `batch-5-product.mjs` bắt lỗi `BoardLabelsManager` gọi `throw` bên trong React functional updater `setState(prev => ...)` làm `try/catch` không bắt được lỗi `LABEL_NAME_CONFLICT` -> đã chuyển toàn bộ `BoardLabelsManager`, `TaskExtrasPanel`, `TaskDiscussionPanel` sang tính toán đồng bộ trước khi `setState`.
3. `seedLabelsDeps` và `batch-5-model.mjs` ban đầu dùng `T-202`/`T-203` (không có trong `initialTasks`) -> đã đổi sang `T-198`/`T-189`.
4. `mentionCandidates` ban đầu giả định `mobile` thuộc workspace khác `devflow` -> kiểm tra thực tế cả `platform` và `mobile` đều thuộc `devflow`, `design` thuộc `studio` -> đã cập nhật test đúng phạm vi workspace.
