# Overnight Turn 3/5 · Batch 9 Independent Acceptance Review (Full Prototype Batch 1–8)

## 1. Bối cảnh và tuân thủ giới hạn

- Thời gian bắt đầu: `2026-12-22T17:55:31Z` (`2026-12-23T00:55:31+07:00`) · Hoàn thành: `2026-12-22T17:59:00Z`.
- Checkpoint 80%: `2026-12-22T18:43:29Z` · Dừng cứng: `2026-12-22T18:55:29Z` (dừng sớm vì đã hoàn tất nghiệm thu độc lập).
- Chế độ: trực tiếp inline, **0 worker**, không gọi agent/subagent khác.
- Model xác minh: `Gemini Helium (Medium)` (`gemini-helium medium`).
- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` (bảo toàn nguyên vẹn worktree bẩn và evidence cũ).
- Phạm vi ghi: **chỉ đọc code và Registry**, chỉ ghi evidence mới vào `docs/product-registry/evidence/overnight-3/` và tệp tạm `/tmp/overnight3_*`.
- Không sửa production (`backend/`, `frontend/`), không sửa code Prototype/Gallery, không sửa Registry canonical (`data/*.json`), không đổi nhánh, không commit/push/PR/Trello/dịch vụ thật, không tự phê duyệt thiết kế.
- Server chính: `http://127.0.0.1:4180` (`HTTP 200`).
- Tham chiếu đã đọc: `AGENTS.md`, `docs/product-registry/README.md`, `docs/product-registry/OWNER_APPROVALS.md`, `evidence/overnight-1/REVIEW.md`, `evidence/overnight-2/REVIEW.md`, `check-stale.mjs`, `query.mjs --stats --json`, `query.mjs --module board`, `query.mjs --gaps P0/P1 --open`.

## 2. Đối chiếu contract `origin/develop` hiện tại

- Revision `origin/develop` hiện tại: **`e9cb0b396ec20572ac8d09a737fdb4fc4e831821`** (`feat(board,frontend): support multiple assignees per task (#120)`).
- Revision Registry metadata baseline: **`91d6d5c1f8c4d4921d3f214111c8d407b7891747`** (`54` files thay đổi, `+2017 / -241` dòng kể từ baseline — toàn bộ thuộc `#120`).
- `check-stale.mjs`: `Baseline NEEDS_REVERIFICATION · revision fields changed 2 · Production paths changed 54 · preview paths changed 57 · Evidence STALE_EVIDENCE · affected evidence records 72`.
- Kết quả đối chiếu `#120` giữa `origin/develop` và Prototype (`docs/component-gallery/src/product/board-review/`):
  - **Khớp:** `MAX_TASK_ASSIGNEES = 10`, dedupe giữ thứ tự, `assigneeIds` ưu tiên hơn legacy `owner`/`assigneeId`, `owner = assigneeIds[0] ?? ""`, lọc theo `assigneeIds.includes(...)`, `BoardBulkActionRequest` hỗ trợ `assigneeIds[]`.
  - **Sai lệch thực tế:** `BoardReportsService.java` trên `origin/develop` (`e9cb0b39`) lọc **`c.status_category <> 'DONE'`** cho workload đang hoạt động và tách **`unassigned`** vào `totalsSql` (không đẩy thành 1 dòng thành viên). Trong khi đó `docs/component-gallery/src/product/board-review/reports.ts:111-130` **gộp cả task `DONE` vào workload** và **trộn `"unassigned"` vào mảng `workload`**, làm lệch số liệu và cảnh báo quá tải.

## 3. Tổng hợp lệnh, exit code và kết quả thực

| Nhóm | Lệnh | Exit | Kết quả | Log |
|---|---|---:|---|---|
| Registry | `node docs/product-registry/scripts/check-stale.mjs` | 0 | `NEEDS_REVERIFICATION` (revision 2, prod 54, preview 57, stale 72) | chạy trực tiếp |
| TypeScript | `npx tsc -b --noEmit` | **1** | **FAIL — 6 lỗi TS** (`automation.ts:435`, `product/index.tsx:184,310,382×2,384`) | [tsc.log](tsc.log) |
| Vite Build | `npx vite build --outDir /tmp/overnight3_dist` | 0 | Built cleanly (**4.65s**) — che khuất lỗi `tsc -b` khi không chạy `npm run build` | [vite-build.log](vite-build.log) |
| Unit / Model | `tests/batch-2..8-model.mjs` (7 suite) | 0 | **4 + 7 + 8 + 8 + 13 + 8 + 15 = 63/63 PASS** | [all-models.log](all-models.log) |
| Browser E2E (legacy) | `node tests/product-journeys.mjs` | 0 | **7/7 PASS** (`morning`, `planning`, `keyboard-search-settings`, `keyboard-reduced-motion`, `touch`, `recovery`, `deep-links`) | [journeys-and-settings.log](journeys-and-settings.log) |
| Browser E2E (settings) | `node tests/settings-actions.mjs` | 0 | **1440 passed, 390 passed** | [journeys-and-settings.log](journeys-and-settings.log) |
| Browser E2E (Batch 6–8) | `batch-6-product.mjs`, `batch-7-product.mjs`, `batch-8-product.mjs` | 0 | **PASS toàn bộ 3 suite** (kể cả mobile `390×844` overflow=0) | [b6-b7-b8-product.log](b6-b7-b8-product.log) |
| Browser A11y (legacy) | `node tests/review-axe.mjs` | 0* | **Lỗi kết nối** (`ERR_CONNECTION_REFUSED` do hardcode port `4183`, không nhận env override) | [review-axe.log](review-axe.log) |
| **Nghiệm thu độc lập** | `node docs/product-registry/evidence/overnight-3/audit-batch9.mjs` | 0 | 16 route × Desktop VI/Light & Mobile EN/Dark (`32` lượt) + spot-check VI/Dark & EN/Light + smoke/focus/persist/isolation; `overflow=0`, `consoleErrors=0`, `pageErrors=0`, `failedRequests=0`; phát hiện **3 route×viewport lỗi axe `color-contrast`**, **`32/32` thiếu `<h1>`**, **`focusReturnedToConfig=false`**, **`multi-assignee` mất sau reload**, **`studio/board` 0 task**, **redirect âm thầm** | [audit-batch9.log](audit-batch9.log), [audit-batch9-results.json](audit-batch9-results.json) |
| Kiểm chứng chi tiết | `node /tmp/overnight3_verify.mjs` | 0 | Tái xác nhận không false-positive cho `INVALID_ROUTE`, `CROSS_WS_URL`, `STUDIO_BOARD`, `FOCUS_AFTER_CFG_ESC`, màu contrast `board` & `triage` | [verify-details.log](verify-details.log) |

*\*`review-axe.log` ghi `REVIEW_AXE_EXIT=0` do dùng `|| true` trong shell pipeline; tiến trình Node thực tế ném `ERR_CONNECTION_REFUSED`.*

## 4. Phân biệt Đã kiểm / Chưa kiểm / Deferred / Sai lệch thực tế

### Đã kiểm (Verified)
- Toàn bộ 16 route chính trên Prototype: `dashboard`, `my-tasks`, `board`, `backlog`, `sprints`, `calendar`, `timeline`, `sprint`, `reports`, `automation`, `triage`, `notifications`, `settings`, `settings/general`, `settings/audit`, `studio/board`.
- Viewport: Desktop `1440×900` & Mobile `390×844` — **`0` lỗi tràn ngang (`scrollWidth === clientWidth`)**.
- Giao diện: VI/Light, EN/Dark (toàn bộ 16 route), VI/Dark & EN/Light (spot-check 5 màn cốt lõi: `dashboard`, `board`, `triage`, `notifications`, `settings`).
- Lỗi runtime trình duyệt: `0` console error, `0` page error, `0` failed network request.
- `Settings / Webhooks`: 3 card webhook, **không lộ raw secret URL** trong DOM; `MEMBER` bị chặn quyền (`403`, ẩn nút tạo/sửa).
- `Inbox`: render `[data-inbox]` đúng trên `#product/notifications` với `4 chưa đọc (server)`, `Load more`, `Tắt thông báo board`, `Đồng bộ lại` (Batch 8 E2E xác nhận retry `503` + local unread).
- `Dashboard`: `[data-dashboard-scope-note]` hiển thị rõ phạm vi fixture, nguồn CI/PR chưa kết nối, ghim/đã xem chỉ lưu cục bộ và đổi persona không đổi quyền workspace.
- `CI / AI`: `batch-7-product.mjs` xác nhận `Suggested Fix`, `null-diff`, `Task Summary`, `provenance`, `AI Board Draft`, `Chat proposal`.

### Chưa kiểm (Not checked)
- Các luồng Auth/OAuth/MFA/Invite backend thật (`GAP-001`..`GAP-007`, `GAP-010`) — chỉ kiểm mock/source trong phạm vi Prototype.
- Realtime WebSocket/STOMP thật, webhook/email gửi ra ngoài, rate limit thật, PostgreSQL/Docker stack.
- Đọc màn hình bằng assistive technology thật (NVDA/VoiceOver/TalkBack); lượt này dùng `axe-core 4.14.1` (`wcag2a`, `wcag2aa`, `wcag21aa`) + kiểm tra bàn phím/focus qua Playwright.
- `tests/review-axe.mjs` cũ (do hardcode port `4183`; đã thay bằng `audit-batch9.mjs` chạy trên `4180`).
- `tests/board.mjs`, `tests/table.mjs`, `tests/triage-matrix.mjs` không chạy lại riêng vì `product-journeys.mjs` + `batch-6/7/8-product.mjs` + `audit-batch9.mjs` đã phủ luồng cốt lõi; nên đưa vào vòng hồi quy đầy đủ sau khi sửa các mục P0/P1.

### Deferred (Owner đã hoãn — không coi là regression)
- **`GAP-051` / `GAP-052` (Dashboard):** tiếp tục `DEFERRED`, đã gắn `[data-dashboard-scope-note]` làm rõ phạm vi.
- **`GAP-041` (AI/CI deferred scope):** tiếp tục `DEFERRED` (đã qua check trong `batch-7-product.mjs`).
- **`DEC-017` / `DEC-018` / `DEC-023`:** drift thiết kế vẫn chờ quyết định owner, không tự phê duyệt.

### Sai lệch thực tế ngoài test xanh (xếp hạng P0 / P1 / P2)

#### P0 — Chặn build chính thức
1. **`npm run build` hỏng do 6 lỗi TypeScript (`tsc -b --noEmit` exit `1`)**
   - Vị trí:
     - `docs/component-gallery/src/product/board-review/automation.ts:435` (`status: string` không khớp `"SUCCESS" | "SKIPPED" | "FAILED"`).
     - `docs/component-gallery/src/product/index.tsx:184` (`"sprints" | "automation" | "reports"` không thuộc union `"dashboard" | "triage" | "notifications" | "settings"`).
     - `docs/component-gallery/src/product/index.tsx:310` (`workspaceId` không tồn tại trên `BoardFixture`).
     - `docs/component-gallery/src/product/index.tsx:382` (2 lỗi) và `:384` (truy cập `.status` / `.id` trên `string`).
   - Bước tái hiện: `cd docs/component-gallery && npx tsc -b --noEmit`
   - Kết quả kỳ vọng: exit `0`, 0 lỗi TS để `npm run build` (`tsc -b && vite build`) pass sạch.

#### P1 — Sai lệch hành vi, parity, focus & WCAG AA `serious`
2. **Workload Prototype lệch contract `origin/develop` (`#120` `BoardReportsService.java`)**
   - Vị trí: `docs/component-gallery/src/product/board-review/reports.ts:111-130`.
   - Hiện trạng: tính cả task `DONE` vào workload thành viên và đưa `"unassigned"` thành một dòng thành viên trong `workload`.
   - Bước tái hiện: tạo/có task ở cột `DONE` và task chưa giao (`owner: ""`, `assigneeIds: []`), gọi báo cáo workload trong `reports.ts`.
   - Kết quả kỳ vọng: khớp `origin/develop` (`e9cb0b39`) — chỉ tính task **chưa `DONE`** vào active workload, và tách `unassigned` sang phần tổng hợp riêng thay vì coi là 1 thành viên bị quá tải.

3. **Chỉnh sửa multiple assignees trên `board` mất sau khi reload trang**
   - Vị trí: lưu trữ task ops trong `docs/component-gallery/src/product/board-review/` (`T-198`).
   - Bước tái hiện: mở `#product/board` → bấm `T-198` → mở `Cấu hình` → chọn 2 người phụ trách (`TL`, `XL`) → bấm `Lưu thuộc tính` (`dd[data-task-assignees]` hiện `TL XL TL, XL`) → nhấn `Escape` → reload trình duyệt (`page.reload()`) → mở lại `T-198`.
   - Kết quả thực tế: quay về **`TL TL`** (`persisted: false`).
   - Kết quả kỳ vọng: hoặc lưu bền vào `localStorage`/`sessionStorage` (nếu cam kết giữ qua reload), hoặc ghi rõ nhãn UI `"Chỉ lưu trong bộ nhớ phiên, reload sẽ reset"`.

4. **Mất focus bàn phím sau khi nhấn `Escape` đóng modal `Cấu hình` (`[data-task-config-dialog]`)**
   - Vị trí: `docs/component-gallery/src/product/board-review/TaskOpsUi.tsx` (dialog cấu hình task).
   - Bước tái hiện: mở `#product/board` → bấm `T-198` → bấm `[data-open-task-config]` (focus vào trong dialog) → nhấn `Escape`.
   - Kết quả thực tế: dialog đóng nhưng `document.activeElement` rơi về **`BODY`**.
   - Kết quả kỳ vọng: trả focus về nút `[data-open-task-config]` đã mở modal (WCAG 2.1 SC 2.4.3).

5. **`#product/studio/board` hiển thị `0` task (`data-task` = 0)**
   - Bước tái hiện: mở `http://127.0.0.1:4180/#product/studio/board`.
   - Kết quả thực tế: hiển thị `"Design · 16–30/12/2026 · 0 công việc"`, `dataTaskCount: 0`.
   - Kết quả kỳ vọng: có fixture task riêng cho board `Studio Design` để kiểm chứng tương tác cô lập workspace trực tiếp trên Kanban (hoặc ghi rõ đây là trạng thái rỗng có chủ đích và có CTA tạo task).

6. **Route không hợp lệ & lệch workspace redirect âm thầm không thông báo**
   - Bước tái hiện: mở `#product/nonexistent-xyz` hoặc `#product/boards/devflow-core?workspace=studio`.
   - Kết quả thực tế: lần lượt chuyển thẳng về `#product/dashboard` và `#product/board` mà không hiển thị thông báo lỗi/từ chối.
   - Kết quả kỳ vọng: hiện banner/alert thông báo rõ (route không tồn tại / board không thuộc workspace `studio`) trước hoặc sau khi đưa về màn an toàn.

7. **Lỗi `axe-core` `color-contrast` (`serious`) trên `board` và `triage`**
   - **`board` (cả 4 tổ hợp VI/EN × Light/Dark):**
     - `.bg-sky-600` (chữ trắng `"XL"` trên `oklch(0.588 0.158 241.966)`, `10px` bold).
     - `.bg-emerald-600` (chữ trắng `"MK"` trên `oklch(0.596 0.145 163.225)`, `10px` bold).
   - **`triage` (VI/Light & EN/Light):**
     - `[data-variant="default"] > .opacity-80` (nhãn `a#1`, `opacity: 0.8`, `rgb(255,250,243)` trên `rgb(173,55,13)`, `12px`).
   - Bước tái hiện: chạy `node docs/product-registry/evidence/overnight-3/audit-batch9.mjs`.
   - Kết quả kỳ vọng: tối màu nền avatar (ví dụ `sky-700`, `emerald-700`) hoặc tăng độ tương phản đạt tối thiểu `4.5:1`; bỏ `opacity-80` trên text `a#1` (dùng token màu đủ contrast).

#### P2 — Hoàn thiện Accessibility & bảo trì test
8. **Thiếu thẻ `<h1>` ngữ nghĩa trên toàn bộ `32/32` lượt kiểm tra (`16` route × `2` viewport)**
   - Kết quả kỳ vọng: mỗi route chính có đúng một `<h1>` mô tả màn hiện tại để hỗ trợ điều hướng screen reader.
9. **Nhân đôi văn bản initials trong `dd[data-task-assignees]`**
   - Khi chọn `TL` và `XL`, `innerText` đọc thành `"TL XL TL, XL"`.
   - Kết quả kỳ vọng: thêm `aria-hidden="true"` cho avatar initials nếu danh sách text kế bên đã đọc đầy đủ.
10. **`tests/review-axe.mjs` hardcode port `4183`**
    - Kết quả kỳ vọng: hỗ trợ biến môi trường URL (giống `B6_URL`/`B7_URL`/`B8_URL`) mặc định `http://127.0.0.1:4180`.

## 5. Evidence đã lưu & xác nhận phạm vi

Thư mục `docs/product-registry/evidence/overnight-3/`:
- `REVIEW.md` (báo cáo này)
- `audit-batch9.mjs` (kịch bản nghiệm thu độc lập tái chạy được)
- `audit-batch9.log`
- `audit-batch9-results.json`
- `verify-details.log`
- `tsc.log`
- `vite-build.log`
- `all-models.log`
- `journeys-and-settings.log`
- `b6-b7-b8-product.log`
- `review-axe.log`

Tệp tạm (ngoài repo): `/tmp/overnight3_dist/`, `/tmp/overnight3_verify.mjs`.
**Không có bất kỳ file code, test cũ, Registry canonical hay evidence cũ nào bị sửa đổi trong lượt 3/5 này.**
