# Batch 4 · Lập kế hoạch, quản trị và báo cáo board — Review

Thực hiện inline (0 worker, không gọi reviewer) trên nhánh `feature/devflow-ui-prototype` tại `HEAD 1882cb94066bdf7a251b9a5e0447ef9c1e0a0770`, đối chiếu `origin/develop 91d6d5c1f8c4d4921d3f214111c8d407b7891747`. Chỉ chỉnh sửa `docs/component-gallery/` và `docs/product-registry/`; giữ nguyên worktree và evidence cũ, không commit/push/stash/đổi nhánh.

## 1. Baseline thực tế

- Registry đầu kỳ (`check-stale.mjs`): `Baseline IN_SYNC · revision fields changed 0`, `Production paths changed 0 · preview paths changed 0`, `Evidence STALE_EVIDENCE · affected evidence records 57`.
- Sau khi triển khai và chạy `generate.mjs`, `validate.mjs`, `check-stale.mjs`:
  - `validate.mjs`: `ok: true` (`0` errors, `0` warnings) sau khi đăng ký 9 route mới (`RTE-139..147`) cho `#product/sprints`, `#product/reports`, `#product/automation` (cùng `mobile/` và `studio/`) vào `data/routes.json`.
  - `check-stale.mjs`: `Baseline NEEDS_REVERIFICATION · preview paths changed 22`, `Evidence STALE_EVIDENCE · affected evidence records 59` (tăng 2 so với 57 đầu kỳ). Không chỉnh fingerprint để che thay đổi.
  - `test.mjs`: fail tại line 64 (`AssertionError` do `workingTreeFingerprints` trong `metadata.json` phản ánh bản snapshot cũ trước khi sửa `src/product/`).

## 2. Kết quả từng nhóm

| Nhóm | Phạm vi trên Product Prototype | File chính | Test & bằng chứng |
|---|---|---|---|
| **GAP-021 (hồi quy)** | Sửa `filter()` và `list()` để loại task thuộc cột `status === "DONE"` (kể cả cột tự tạo) khỏi bộ lọc `OVERDUE`. Giữ nguyên `TODAY`, `THIS_WEEK`, My Tasks. | `src/product/board-review/model.ts` | Trước: `[ ['T-165', '2026-12-16'], ['T-160', '2026-12-16'] ]`. Sau: `[]` (còn 4 task chưa xong quá hạn). Log: [batch-4-model.log](batch-4-model.log). |
| **GAP-023 · Backlog & Sprint** | Trang độc lập `#product/sprints` (giữ `#product/backlog` TanStack). Kéo đổi rank (kèm nút ↑/↓), tạo/sửa sprint, gán/bỏ task, chặn 2 sprint `ACTIVE`, hoàn tất chọn đích `BACKLOG` hoặc sprint `PLANNED`, lịch sử `COMPLETED` bất biến, kiểm tra `CONFLICT` version. | `src/product/board-review/planning.ts`, `SprintsPage.tsx` | Adapter + Chromium 1440×900 / 390×844. Log: [batch-4-model.log](batch-4-model.log), [batch-4-product.log](batch-4-product.log). |
| **GAP-024 · Calendar & Timeline** | `KiboCalendar`: giữ tháng & danh sách, thêm chế độ **Tuần**, mục task chưa đặt hạn với chọn ngày nhanh. `SprintReview`: thêm zoom (`7d`/`15d`/`30d`), điều hướng ±7 ngày/Hôm nay, sửa `start`/`due` inline chặn khoảng ngược (`INVALID_DATE_RANGE`) qua cùng `BoardWorkProvider`. | `src/sections/KiboCalendar.tsx`, `src/sections/SprintReview.tsx`, `planning.ts` | Adapter + Chromium + `calendar-spacing.mjs` + `sprint-view.mjs`. Log: [batch-4-product.log](batch-4-product.log), [calendar-spacing.log](calendar-spacing.log), [sprint-view.log](sprint-view.log). |
| **GAP-027 · Custom fields** | Kiểu `TEXT`/`NUMBER`/`SELECT`/`DATE`, giới hạn theo `BoardCustomFieldService` (max 20 field/board, scale 4, options ≤ 30). `OWNER`/`ADMIN` quản lý định nghĩa; `MEMBER` nhập giá trị. Chấp nhận `0`, rỗng xóa field không bắt buộc, reject sai kiểu/option hết hiệu lực/field đã xóa mà không ghi đè giá trị hợp lệ. | `src/product/board-review/customFields.ts`, `CustomFieldsUi.tsx`, `ProductControls.tsx`, `TaskDetail.tsx` | Adapter + modal trên Board. Log: [batch-4-model.log](batch-4-model.log), [batch-4-product.log](batch-4-product.log). |
| **GAP-026 · Automation** | Trang `#product/automation` gồm 4 tab: Rules (CRUD, bật/tắt, mô phỏng sự kiện idempotent), Templates (2 built-in chỉ đọc + custom CRUD, `MEMBER` tạo task từ mẫu), Recurring (`DAILY`/`WEEKLY`/`MONTHLY`, math cuối tháng, tick idempotent), Execution Log (tối đa 50/board). Ghi rõ là mô phỏng cục bộ (không chạy scheduler thật). | `src/product/board-review/automation.ts`, `AutomationPage.tsx` | Adapter + Chromium 1440×900 / 390×844. Log: [batch-4-model.log](batch-4-model.log), [batch-4-product.log](batch-4-product.log). |
| **GAP-025 · Reports** | Trang `#product/reports`: CFD (snapshot hiện tại, không suy diễn lịch sử), Cycle/Lead time, Workload với ngưỡng `maxTasks`/`maxPoints`, Sprint Burndown. Phân biệt thiếu nguồn (`design` → `available: false`) với `0`. Lỗi + Thử lại giữ nguyên bộ lọc đã chọn. | `src/product/board-review/reports.ts`, `ReportsPage.tsx` | Adapter + Chromium (Platform & Studio Design). Log: [batch-4-model.log](batch-4-model.log), [batch-4-product.log](batch-4-product.log). |
| **GAP-028 · Board Export** | Hộp thoại **Xuất board** trong `BoardControls`: công bố phạm vi toàn board & `includeArchived` (không bị lọc bởi UI/phân trang/selection), khóa `busy` tránh tải trùng, hủy khi đổi board. CSV có UTF-8 BOM, RFC 4180, chống formula injection (`=`, `+`, `-`, `@`, `\t`, sau khoảng trắng đầu); PDF 1.4 hợp lệ có `xref` và `%%EOF`. | `src/product/board-review/export.ts`, `ExportMenu.tsx`, `ProductControls.tsx` | Adapter + tải file thật trong Chromium, kiểm byte BOM & header PDF. Log: [batch-4-model.log](batch-4-model.log), [batch-4-product.log](batch-4-product.log). |

## 3. Ma trận quyền (adapter & UI)

- `OWNER`/`ADMIN`: đầy đủ CRUD sprint, lịch, giá trị & định nghĩa custom field, automation/template/recurring, báo cáo, xuất file.
- `MEMBER`: xem & dùng template tạo task, nhập giá trị custom field, chạy mô phỏng rule; bị chặn `FORBIDDEN` khi tạo/sửa/xóa định nghĩa custom field, rule, template, recurring.
- Board `archived`: chặn mọi mutation (`BOARD_ARCHIVED`), chỉ đọc.
- Mất quyền workspace (`role = undefined`): trả `NOT_FOUND` tại adapter.

## 4. Lệnh kiểm chứng & exit code

- `node docs/component-gallery/tests/batch-4-model.mjs` → `0` (8/8 pass) · [batch-4-model.log](batch-4-model.log)
- `node docs/component-gallery/tests/batch-4-product.mjs` → `0` (desktop 1440×900 + mobile 390×844, CSV/PDF download) · [batch-4-product.log](batch-4-product.log)
- `node docs/component-gallery/tests/batch-4-e2e.mjs` → `0` (full E2E chain `T-323`: template → custom field `0`/invalid/valid → sprint assign/conflict/complete → timeline month-boundary → GAP-021 OVERDUE → reports overload → real CSV/PDF byte verification → archive read-only + 4 appearance matrix combos `1440×900 VI light`, `1440×900 EN dark`, `390×844 VI dark`, `390×844 EN light` + keyboard Tab focus) · [batch-4-e2e.log](batch-4-e2e.log)
- `npx tsc --noEmit && npx vite build --outDir /tmp/devflow-gallery-batch4-dist --emptyOutDir` → `0` (`0` TS errors, built in 4.79s)
- `batch-3-model.mjs` → `0` · [batch-3-model.log](batch-3-model.log)
- `batch-3-history.mjs` → `0` · [batch-3-history.log](batch-3-history.log)
- `batch-3-product.mjs` → `0` · [batch-3-product.log](batch-3-product.log)
- `batch-3-product-board.mjs` → `0` · [batch-3-product-board.log](batch-3-product-board.log)
- `batch-3-gallery.mjs` → `0` · [batch-3-gallery.log](batch-3-gallery.log)
- `batch-3-board.mjs` → `0` · [batch-3-board.log](batch-3-board.log)
- `sprint-view.mjs` → `0` · [sprint-view.log](sprint-view.log)
- `calendar-spacing.mjs` → `0` · [calendar-spacing.log](calendar-spacing.log)
- `product-journeys.mjs` → `0` (`PASS recovery`, `PASS deep-links`) · [product-journeys.log](product-journeys.log)
- `generate.mjs` → `0`, `validate.mjs` → `0` (`ok: true`, 0 errors, 0 warnings), `check-stale.mjs` → `0` (59 stale historical records), `test.mjs` → `1` (do snapshot `workingTreeFingerprints` cũ trong `metadata.json` chưa cập nhật).
- `git diff --check` → `0`.

## 5. Giới hạn & sẵn sàng sang Batch 5

- **Canonical Registry đã cập nhật**: `GAP-021`, `GAP-023`..`GAP-028` có `resolutionEvidence` trỏ tới [results.json](results.json) (giữ nguyên toàn bộ evidence cũ); `CAP-BOARD-008` và `CAP-BOARD-009` đã gỡ `blockerGapIds` (`migrationReadiness: NOT_ASSESSED`); 9 route mới (`RTE-139..147`) đã đăng ký. `GAP-018` (`PARTIALLY_RESOLVED`) và `GAP-051` (`DEFERRED`) giữ nguyên.
- Tất cả luồng chạy trên fixture và adapter cục bộ tại `http://127.0.0.1:4180` (server đang chạy). Không nối backend/STOMP/scheduler thật, không đánh giá migration production.
- CFD trong prototype chỉ xuất snapshot hiện tại (không dựng lịch sử transition quá khứ từ Dashboard fixture). Lead time tạm lấy cùng khoảng `start → due/asOf` vì fixture không có timestamp transition riêng.
- PDF export tạo tài liệu 1 trang ASCII-safe (transliterate tiếng Việt có dấu sang không dấu cho Helvetica Type1 chuẩn).
- `orca` CLI `1.4.315` chỉ cung cấp `browser identity get|set` (không có lệnh điều khiển trang), nên kiểm chứng trình duyệt thực hiện bằng Playwright Chromium (`1440×900` và `390×844`, đủ VI/EN sáng/tối).
