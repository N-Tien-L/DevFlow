# Overnight Turn 2/5 · Batch 8 Notifications, Inbox, Settings & Dashboard — REVIEW

## 1. Bối cảnh và tuân thủ giới hạn

- Thời gian bắt đầu: `2026-12-22T17:49:00Z` · Hoàn thành: `2026-12-22T17:55:00Z`
- Checkpoint 80%: `2026-12-22T18:36:57Z` · Dừng cứng: `2026-12-22T18:48:57Z` (kết thúc sớm vì đã đạt mục tiêu).
- Chế độ: trực tiếp inline, **0 worker**, không gọi agent/subagent khác.
- Model xác minh: `Gemini Helium (Medium)` (`gemini-helium medium`).
- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` (bảo toàn worktree bẩn và evidence cũ).
- Phạm vi ghi: chỉ `docs/component-gallery/` và `docs/product-registry/evidence/overnight-2/`.
- Không sửa production (`backend/`, `frontend/`), không đổi nhánh, không commit/push/PR/Trello/dịch vụ thật, không tự phê duyệt thiết kế, không sửa canonical JSON Registry chung (để dành lượt 5).
- Server chính: `http://127.0.0.1:4180` (`HTTP 200`).

## 2. Đối chiếu `origin/develop` & `acceptanceCriteria`

Đã đọc contract từ `origin/develop`:
- `frontend/src/types/notification.ts` (`NotificationResponse`, `NotificationPreferences`, `NotificationMuteTarget/State`)
- `frontend/src/types/webhook.ts` (`CHAT_WEBHOOK_PLATFORMS`, `CHAT_WEBHOOK_EVENT_FAMILIES`, `isMaskedWebhookUrl`)
- `frontend/src/api/notificationApi.ts`, `frontend/src/api/workspaceWebhookApi.ts`, `frontend/src/api/retryDelay.ts`

Triển khai Batch 8 (`docs/component-gallery/src/product/notifications-settings/` + nối vào Gallery & Prototype):
- **GAP-054 (Lỗi & chờ nhất quán):** `model.ts` có `computeRetryDelayMs` (khớp `retryDelay.ts`, `Retry-After` làm sàn + jitter), `createIdempotencyGuard` chống ghi trùng khi retry, `formatProblemMessage` chuẩn hóa lỗi `400/403/404/409/429/503` kèm focus vào `role="alert"`.
- **GAP-047 (Inbox sync):** `Inbox.tsx` hỗ trợ `Load more` (tải thêm `SECOND_PAGE_FIXTURES` dedupe theo `eventId`), bộ đếm `authoritative` từ server/fixture, `mark-read` lỗi 503 + retry idempotent giữ nguyên số chưa đọc, mô phỏng reconnect dedupe `eventId`, fallback an toàn cho link `ARCHIVED` / `CROSS_WORKSPACE` / `MISSING`.
- **GAP-048 (Local vs server):** Nút `Đánh dấu chưa đọc (cục bộ)` gắn nhãn rõ `Chỉ lưu cục bộ · không đổi server`, không làm thay đổi `authoritativeUnread` hoặc `isRead`.
- **GAP-049 (Preferences, timezone, version, push/DND, mute):** `PreferencesPanel.tsx` kiểm tra IANA `zoneId`, preview rỗng khi không có email `DAILY`, xung đột version `409` yêu cầu reload, lưu form lược bỏ field M-003 nhưng vẫn **bảo toàn `pushEnabled`/`dndEnabled`/`dndStart`/`dndEnd`** (`22:00–07:00`). `NotificationMuteMenu.tsx` hỗ trợ mute `BOARD` (cascade sang `TASK`) và `TASK`, đã gắn vào `BoardControls`, `TaskDetail` và `Inbox`.
- **GAP-050 (Webhook CRUD):** `WebhookSettingsPanel.tsx` thay thế `<Channels />` cũ: CRUD đầy đủ cho `SLACK`/`DISCORD`/`TEAMS`, URL giả được che dạng `https://<host>/…/****abcd` (để trống khi sửa để giữ URL đã lưu), chọn 4 loại sự kiện (`CI_FAILURE`, `PR_OPENED`, `PR_MERGED`, `DEADLINE_RISK`), bật/tắt, xác nhận xoá, lỗi `503`/`429` được làm sạch không lộ URL gốc, thử lại đúng đích, kiểm tra quyền `MEMBER` chỉ đọc (`403`) và cô lập theo workspace (`devflow` vs `studio`).
- **GAP-051 / GAP-052 (Dashboard):** Giữ nguyên **`DEFERRED`**. Chỉ thêm `[data-dashboard-scope-note]` làm rõ phạm vi fixture trên board đang tải, thiếu dữ liệu CI/PR thật, trạng thái ghim/đã xem chỉ lưu cục bộ và đổi persona không thay đổi quyền workspace.

## 3. Lỗi phát hiện & khắc phục trong phiên

1. **`batch-8-model.mjs` (TDD):** `vm.runInContext` strict prototype check cho `{}`/`[]` → đổi sang kiểm tra length. Test disable webhook trả `400` đúng contract trước khi test `503` → bật lại rồi mới mô phỏng `503`.
2. **`batch-8-product.mjs`:** Strict mode do DOM có cả preview mobile và `<aside>` desktop → scope selector vào `aside`. Assertion xoá webhook đếm cả dòng log lịch sử → lọc theo `[data-webhook-card]`.
3. **Lỗi thực từ hồi quy `product-journeys.mjs`:**
   - `recovery`: `onSimulateExternalFailure` chưa được tiêu thụ sau lần lỗi đầu khiến lần `Thử lại` vẫn fail `503` → bổ sung `onConsumeExternalFailure` trong `WorkspaceSettings.tsx` và gọi trong `WebhookSettingsPanel.tsx`.
   - `keyboard-search-settings`: Banner `data-webhook-readonly` lặp lại đúng chuỗi `"Read-only for members."` dưới banner của `WorkspaceSettings` → tinh gọn nội dung thành `"HTTP 403 · Owner or Admin role is required to manage webhooks."`.
4. **`settings-actions.mjs` legacy:** Cập nhật selector theo `WebhookSettingsPanel`, `RepositoryConnectionsPanel` (thay fixture `devflow/mobile` cũ) và `PreferencesPanel`, giữ nguyên toàn bộ business assertions (lỗi 503 → retry, disabled channel, member read-only, invite/revoke/role, preferences suppress mention).

## 4. Bảng lệnh, exit code và kết quả thực

| Lệnh | Exit | Kết quả | Log |
|---|---:|---|---|
| `node tests/batch-8-model.mjs` (trước khi có `model.ts`) | 1 | Fails đúng kỳ vọng TDD (`Missing model file`) | chạy trực tiếp |
| `node tests/batch-8-model.mjs` (sau khi triển khai) | 0 | **15/15 PASS** | [batch-8-model.log](batch-8-model.log) |
| `node tests/batch-5-model.mjs && batch-6-model.mjs && batch-7-model.mjs` | 0 | **PASS** toàn bộ hồi quy model | [regression-models.log](regression-models.log) |
| `npx vite build --outDir /tmp/overnight2_dist` | 0 | Built cleanly (**4.54s**) | [vite-build.log](vite-build.log) |
| `node tests/settings-actions.mjs` | 0 | **1440 passed, 390 passed** | [settings-actions.log](settings-actions.log) |
| `B8_URL=http://127.0.0.1:4180 node tests/batch-8-product.mjs` | 0 | **ALL BATCH-8 BROWSER E2E CHECKS PASSED** (Desktop VI/Light + Mobile 390×844 EN/Dark) | [batch-8-product.log](batch-8-product.log) |
| `node tests/product-journeys.mjs` (lần đầu) | 1 | 5 PASS, 2 FAIL (`keyboard-search-settings`, `recovery`) — tìm ra lỗi thật đã sửa ở mục 3 | [product-journeys.log](product-journeys.log) |
| `node tests/product-journeys.mjs keyboard-search-settings recovery` (sau sửa) | 0 | **PASS** `keyboard-search-settings` (3), **PASS** `recovery` (2) | [product-journeys-recheck.log](product-journeys-recheck.log) |
| `git diff --check` | 0 | Sạch | chạy trực tiếp |

*Ghi chú `npx tsc -b --noEmit`:* Các file mới/sửa trong lượt 2 đều **0 lỗi TypeScript**. 5 lỗi còn lại nằm sẵn trong worktree bẩn ngoài phạm vi (`automation.ts`, `product/index.tsx`), không tự ý sửa.

## 5. Hướng tái hiện & file đã thay đổi

Từ `docs/component-gallery`:
- `node tests/batch-8-model.mjs`
- `node tests/settings-actions.mjs`
- `B8_URL=http://127.0.0.1:4180 node tests/batch-8-product.mjs`
- `node tests/product-journeys.mjs keyboard-search-settings recovery`
- `npx vite build --outDir /tmp/overnight2_dist`

File mới/sửa trong lượt 2:
- `docs/component-gallery/src/product/notifications-settings/model.ts` (mới)
- `docs/component-gallery/src/product/notifications-settings/WebhookSettingsPanel.tsx` (mới)
- `docs/component-gallery/src/product/notifications-settings/PreferencesPanel.tsx` (mới)
- `docs/component-gallery/src/product/notifications-settings/NotificationMuteMenu.tsx` (mới)
- `docs/component-gallery/src/sections/Inbox.tsx` (sửa)
- `docs/component-gallery/src/sections/WorkspaceSettings.tsx` (sửa)
- `docs/component-gallery/src/sections/DashboardViews.tsx` (sửa)
- `docs/component-gallery/src/sections/TaskDetail.tsx` (sửa)
- `docs/component-gallery/src/product/board-review/ProductControls.tsx` (sửa)
- `docs/component-gallery/tests/batch-8-model.mjs` (mới)
- `docs/component-gallery/tests/batch-8-product.mjs` (mới)
- `docs/component-gallery/tests/settings-actions.mjs` (sửa)

## 6. Đề xuất canonical cho Lượt 5 (chưa ghi vào `data/*.json`)

- `GAP-047`, `GAP-048`, `GAP-049`, `GAP-050`, `GAP-054`: đề xuất cập nhật bằng chứng Runtime/Mock Prototype (`TEST_PASSED` với log `overnight-2/`) khi owner duyệt UI mới và xác nhận scope. Vẫn tách biệt `mock parity` khỏi `production integration`.
- `GAP-051`, `GAP-052`: **giữ `DEFERRED`**, chỉ ghi nhận bổ sung `[data-dashboard-scope-note]` làm rõ dữ liệu mẫu/thiếu dữ liệu/persona cục bộ.
