# Overnight Turn 5/5 · Đồng bộ Registry & Đánh giá Migration Cuối — REVIEW

## 1. Bối cảnh và tuân thủ giới hạn

- Thời gian bắt đầu: `2026-12-22T18:04:04Z` · Hoàn thành: `2026-12-22T18:06:00Z`.
- Checkpoint 80%: `2026-12-22T18:28:02Z` · Dừng cứng: `2026-12-22T18:34:02Z` (dừng sớm vì đã hoàn tất).
- Chế độ: trực tiếp inline, **0 worker**, không gọi agent/subagent khác.
- Model xác minh: `Gemini Helium (Medium)` (`gemini-helium medium`).
- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` (bảo toàn nguyên vẹn worktree bẩn và evidence cũ).
- Phạm vi ghi: **chỉ `docs/product-registry/`** (`data/gaps.json`, `data/metadata.json`, `GAP_BACKLOG.md` sinh tự động qua `generate.mjs`, và thư mục mới `docs/product-registry/evidence/overnight-5/`).
- Không sửa production (`backend/`, `frontend/`), không sửa `docs/component-gallery/`, không đổi nhánh, không commit/push/PR/Trello/dịch vụ thật, không tự phê duyệt thiết kế, không nới test.
- Tài liệu đã đọc: `AGENTS.md`, `docs/product-registry/README.md`, `OWNER_APPROVALS.md`, `evidence/overnight-1..4/REVIEW.md`, `evidence/batch-6/FOLLOW_UP.md`, `evidence/batch-7/proposed-canonical-updates.md`, `MIGRATION_READINESS_PROMPT.md`, `audit-overnight4-results.json`, `scripts/check-stale.mjs`, `scripts/test.mjs`, `scripts/validate.mjs`.

## 2. Đối chiếu `origin/develop` và trạng thái Prototype

- Revision Registry baseline (`metadata.json`): `origin/develop` = **`91d6d5c1f8c4d4921d3f214111c8d407b7891747`**, `head` = **`1882cb94066bdf7a251b9a5e0447ef9c1e0a0770`**.
- Revision hiện tại: `origin/develop` = **`e9cb0b396ec20572ac8d09a737fdb4fc4e831821`** (`feat(board,frontend): support multiple assignees per task (#120)`), `head` = **`8640b8d46e5ec6d4320ca647125d7c1d1d9de1f2`** (merge `origin/develop` vào `feature/devflow-ui-prototype`).
- Contract drift `origin/develop`: **54 đường dẫn production** thay đổi (toàn bộ thuộc PR `#120` multiple assignees). Chưa rà soát lại toàn bộ 54 file backend/frontend với mọi capability nên **giữ nguyên `baseline.originDevelop` = `91d6d5c1...`** để giữ cảnh báo drift trung thực.
- Trạng thái Prototype sau `overnight-4`:
  - `npm run build` (`tsc -b && vite build`): **PASS** (`0` lỗi TS, sửa 6 lỗi ở `overnight-4`).
  - Workload `reports.ts`: đã khớp `BoardReportsService.java` (`#120` — loại `DONE`, tách `unassigned`).
  - A11y sau sửa: `32/32` route×viewport + `10` spot-check có `axeRoutes=0`, `totalAxe=0`, `overflowRoutes=0`, `H1=32/32`, `focusReturnedToConfig=true`.
  - Multiple assignees trên `T-198` (`board`): hoạt động trong phiên, reset sau reload (by design, state trong bộ nhớ; đã ghi chú rõ trong modal `Cấu hình`).

## 3. Phân biệt smoke `ok: false` trong `audit-overnight4-results.json` và test chưa chạy

> **Lưu ý hiệu đính:** `overnight-4/REVIEW.md` mục 5 viết *"2 smoke check báo `ok: false`"* nhưng liệt kê 3 ID. Kiểm tra trực tiếp `audit-overnight4-results.json` xác nhận có **3 mục `ok: false`**:

| ID smoke check | Giá trị thực tế | Nguyên nhân gốc | Kết luận |
|---|---|---|---|
| `invalid-route-guard` | `ok: false` (`snippet: "Đang mở DevFlow…"`) | Script đọc `body.innerText` sớm trước khi chờ toast portal `sonner` (`"Liên kết không còn khả dụng"`). `repro-behaviors.log` đã xác nhận app có hiện toast. | Lỗi selector/thời điểm của script audit, **không** phải mất guard. |
| `cross-workspace-url-guard` | `ok: false` (đã redirect về `#product/board`) | App redirect đúng và hiện toast portal `sonner`; script chỉ đọc `main.innerText` nên bỏ sót toast. | Lỗi selector của script audit, **không** phải lỗi chặn cross-workspace. |
| `workspace-isolation-board-tasks` | `ok: false` (`coreCount: 15`, `studioCount: 0`, `overlap: []`) | Fixture `design` trong workspace `studio` chủ đích rỗng (`workspace/model.ts:183`, `product/index.tsx:196`). | Theo thiết kế fixture (**by design**). |
| `multi-assignee-persist-after-reload` | `persisted: false` (`TL XL TL, XL` → `TL TL`) | Prototype lưu state board/task trong React memory của phiên, không dùng `localStorage`. | Theo thiết kế (**by design**); đã ghi chú UI ở `overnight-4`. |
| `inbox-controls-present` | `hasLoadMore: true`, `hasLocalUnread: false` | Script audit chỉ mở `#product/notifications` mà không kiểm tra action row của notification; `batch-8-product.mjs` đã xác nhận luồng local unread. | Chưa phủ trong script audit tổng; đã PASS ở `batch-8-product.mjs`. |

### Test chưa chạy lại trong lượt 1–5 (giữ stale / chưa đưa vào fingerprint xác minh)
1. `docs/component-gallery/tests/review-axe.mjs` — `overnight-4` đổi port mặc định từ `4183` sang `4180`, chưa chạy lại vì `finally` ghi đè `evidence/review/after/mobile-axe.json` (bảo toàn evidence cũ).
2. `docs/component-gallery/tests/batch-4-e2e.mjs` — chưa chạy lại sau khi `reports.ts`/`ReportsPage.tsx` sửa theo `#120` (vì vậy **giữ nguyên** `resolutionEvidence` lịch sử của `GAP-025` ở trạng thái `STALE_EVIDENCE`).
3. `docs/component-gallery/tests/batch-4-product.mjs`, `batch-5-product.mjs` — chưa chạy lại trong `overnight-1..4`.
4. Test backend/frontend production thật (`Auth/OAuth/MFA`, `STOMP/WebSocket`, webhook/email gửi thật, PostgreSQL/Docker) và screen reader vật lý (NVDA/VoiceOver/TalkBack).

## 4. Cập nhật canonical Registry đã thực hiện

### `docs/product-registry/data/gaps.json` (+ sinh lại `GAP_BACKLOG.md`)
- **Batch 8 (`GAP-047`, `GAP-048`, `GAP-049`, `GAP-050`, `GAP-054`):** `NEEDS_REVERIFICATION` → **`PARTIALLY_RESOLVED`** (*chỉ trong phạm vi mock Prototype `4180`, không phải production integration*), bổ sung `partialCriterion`, `assessment`, `prototypeReferences`, `symbol` bắt buộc (`GAP-048`, `GAP-050`) và `currentEvidence` trỏ tới `overnight-2/REVIEW.md`, `overnight-2/batch-8-product.log`, `overnight-4/audit-overnight4-results.json`.
- **Batch 6 & 7 (`GAP-035..GAP-040`, `GAP-042..GAP-046`):** giữ `PARTIALLY_RESOLVED`, **giữ nguyên `blockingCapabilityIds`** (`GAP-040`, `GAP-044`, `GAP-046`), gắn thêm bằng chứng `overnight-4/audit-overnight4-results.json` (và `overnight-1/REVIEW.md` cho `GAP-035`).
- **`GAP-025`:** giữ `RESOLVED`, giữ nguyên `resolutionEvidence` lịch sử (stale), ghi chú đối chiếu `#120` `BoardReportsService.java` từ `overnight-4/REVIEW.md`.
- **`GAP-051`, `GAP-052`, `GAP-041`:** giữ **`DEFERRED`** (gắn ghi chú `[data-dashboard-scope-note]` cho `GAP-051`/`GAP-052`).
- **`GAP-053`:** giữ `RESOLVED`, gắn thêm `overnight-4/audit-overnight4-results.json`.
- **`GAP-059`, `GAP-060`:** giữ **`OPEN`** và giữ nguyên `blockingCapabilityIds`.

### `docs/product-registry/data/metadata.json`
- Cập nhật `baseline.workingTreeFingerprints` cho **15 file sửa đổi** và **40 file mới** đã được kiểm chứng trong `overnight-1..4`.
- **Không** cập nhật `baseline.originDevelop` (`91d6d5c1...`), `baseline.head` (`1882cb94...`).
- **Không** cập nhật 4 file test chưa chạy lại (`tests/review-axe.mjs`, `batch-4-e2e.mjs`, `batch-4-product.mjs`, `batch-5-product.mjs`) → `check-stale.mjs` báo đúng `preview paths changed 4`.
- **Không** sửa bất kỳ `verificationEvidence`/`resolutionEvidence` fingerprints lịch sử nào → `STALE_EVIDENCE` (72 records) giữ nguyên trung thực.
- **Không** tự phê duyệt bất kỳ `DEC-*` nào (`DEC-013`, `DEC-015`, `DEC-016`, `DEC-017`, `DEC-018`, `DEC-019`, `DEC-021`, `DEC-022`, `DEC-023` vẫn nguyên trạng).

## 5. Kết quả lệnh, exit code & số lượng Migration

Log đầy đủ: [registry-checks.log](registry-checks.log).

| Lệnh | Exit | Kết quả thực |
|---|---:|---|
| `node docs/product-registry/scripts/generate.mjs` | 0 | Sinh lại thành công `GAP_BACKLOG.md` (`changed: 1`, 47 screens, 73 capabilities, 81 interactions, 25 decisions, 60 gaps) |
| `node docs/product-registry/scripts/validate.mjs` | 0 | `ok: true`, `errors: []`, `warnings: []` (sau khi bổ sung `symbol` cho `GAP-048`, `GAP-050`) |
| `node docs/product-registry/scripts/check-stale.mjs` | 0 | `NEEDS_REVERIFICATION · revision fields changed 2 · Production paths changed 54 · preview paths changed 4 · Evidence STALE_EVIDENCE · affected evidence records 72` |
| `node docs/product-registry/scripts/test.mjs` | **1** | Dừng đúng tại dòng `64`: SHA256 mismatch trên `docs/component-gallery/tests/review-axe.mjs` (file sửa ở `overnight-4`, cố ý chưa chạy lại & chưa cập nhật fingerprint; không nới test) |
| `git diff --check` | 0 | Sạch, không lỗi whitespace |

### Tổng hợp trạng thái GAP sau đồng bộ (`query.mjs --stats --json`)
- `RESOLVED`: `24` · `PARTIALLY_RESOLVED`: `26` (+5 từ Batch 8) · `NEEDS_REVERIFICATION`: `1` (`GAP-002` OAuth) · `DEFERRED`: `7` (`6` full-product + `GAP-058` restricted demo) · `OPEN`: `2` (`GAP-059`, `GAP-060`).

### Trạng thái Migration Readiness & Blocker thật
- **`READY`: `0`**
- **`BLOCKED`: `8`**
- **`NOT_ASSESSED`: `65`**

| Capability | Module | Blocker GAP | Trạng thái | Nguyên nhân thật |
|---|---|---|---|---|
| `CAP-AUTH-001` | `auth` | `GAP-059` | `BLOCKED` | Chờ quyết định owner `DEC-017` (responsive auth illustration). |
| `CAP-TASK-001` | `task` | `GAP-060` | `BLOCKED` | Chờ quyết định owner `DEC-023` (title `160` vs `255` chars). |
| `CAP-TASK-003` | `task` | `GAP-060` | `BLOCKED` | Chờ quyết định owner `DEC-023` (comment `1500` vs `5000` chars). |
| `CAP-GITCI-003` | `gitci` | `GAP-040` | `BLOCKED` | Mới có mock parity Batch 6+7; chưa nối API backend thật & chưa duyệt component scope. |
| `CAP-AI-001` | `ai` | `GAP-046` | `BLOCKED` | Mới có mock parity Batch 7; chưa nối SSE/STOMP `ChatGatewayController` thật. |
| `CAP-AI-002` | `ai` | `GAP-046` | `BLOCKED` | Mới có mock parity Batch 7; chưa nối proposal API thật. |
| `CAP-AI-004` | `ai` | `GAP-044` | `BLOCKED` | Mới có mock parity Batch 7; chưa nối `BoardDraftController` thật. |
| `CAP-RT-004` | `realtime` | `GAP-046` | `BLOCKED` | Mới có mock streaming; chưa nối realtime WebSocket/SSE thật. |

## 6. Kế hoạch PR Production (chưa áp UI vào production)

1. **PR-0 — Design Tokens, Typography & Shared Primitives (ít phụ thuộc nhất, đề xuất bắt đầu trước)**
   - **Scope:** đồng bộ token `--df-*`, Manrope, semantic colors (`success/warning/destructive` sau khi chốt `DEC-018`), dark-theme avatar contrast (`#0369a1`/`#047857`), `<h1>` ngữ nghĩa và focus-return dialog.
   - **Điều kiện:** owner chốt `DEC-013` (primitives) & `DEC-018` (semantic tokens).
   - **Test:** `frontend`: `npm run lint && npm test && npm run build`, axe Light/Dark + VI/EN.
   - **Rollback:** revert 1 PR CSS/token, không đổi API hay state.
2. **PR-1 — Shell, Workspace Settings, Audit & Webhooks UI**
   - **Scope:** tích hợp layout đã duyệt (`OWNER_APPROVALS.md` Batch 2 + `WebhookSettingsPanel`, `PreferencesPanel`, `RepositoryConnectionsPanel` UI) nối trực tiếp API production (`workspaceWebhookApi`, `notificationApi`, `repositoryApi`). **Bỏ toàn bộ mock/fixture/persona switcher.**
   - **Điều kiện:** PR-0 merged; xác minh API DTO khớp `origin/develop`.
   - **Test:** Vitest CRUD/403/503/masking + Playwright smoke trên stack local.
   - **Rollback:** revert PR hoặc feature flag route settings mới.
3. **PR-2 — Board Views, Workload Reports & Multiple Assignees UI**
   - **Scope:** áp UI Board/Backlog/Sprint/Reports/Automation, **giữ nguyên `@dnd-kit/react` production** (không thay bằng `@dnd-kit/core` của Gallery theo `DEC-022`), bảo toàn contract `#120` (`MAX_TASK_ASSIGNEES = 10`, active workload loại `DONE`, tách `unassigned`).
   - **Điều kiện:** PR-0 merged; chốt `DEC-022` (giữ `@dnd-kit/react`).
   - **Test:** unit + `BulkActionToolbar`/`CreateTaskModal`/`TaskAssigneeMultiPicker` tests + `BoardReports` parity check + drag/keyboard/touch E2E.
   - **Rollback:** revert PR; schema backend `#120` không bị ảnh hưởng.
4. **PR-3 — Task Detail tối giản & Collaboration (Checklist, Files, Presence, Git Evidence)**
   - **Scope:** áp bố cục Task Detail chỉ đọc + modal `Cấu hình` (theo `OWNER_APPROVALS.md` sau Đợt 5) nối API checklist/watcher/attachment/presence/git.
   - **Điều kiện:** PR-2 merged; **chốt `DEC-023`** (ưu tiên giữ limit production `255`/`5000`).
   - **Test:** giới hạn 255/5000, persistence DB qua reload, focus `Escape`, quyền IDOR.
   - **Rollback:** revert component `TaskDetailModal`.
5. **PR-4 — Inbox, Mute & ProblemDetail/Retry**
   - **Scope:** áp UI `Inbox` (load more, `eventId` dedupe, local-vs-server clarity, mute menu `BOARD`/`TASK`) nối STOMP/REST thật.
   - **Điều kiện:** PR-1 merged; kiểm chứng STOMP reconnect thật.
   - **Test:** unit `retryDelay`/`notificationApi` + E2E reconnect dedupe + 503 retry.
   - **Rollback:** revert PR; API backend giữ nguyên.
6. **PR-5 — AI & CI Panels (sau khi bỏ mock hoàn toàn)**
   - **Scope:** `CiProvenanceBar`, `CiFailureClustersSection`, `TaskSummaryPanel`, `AiBoardDraftDialog`, `TaskAiFixPanel`, `AiChatPanel` nối API/SSE thật (`GAP-040`, `GAP-044`, `GAP-046`).
   - **Điều kiện:** chốt `DEC-015` (giữ `GAP-041` tách attribution), `DEC-016` (giữ `ChatPanel` production), kiểm bảo mật Markdown/XSS và `differential-review`.
   - **Test:** Vitest SSE/cancel/retry/null-diff/MEMBER 403 + security review.
   - **Rollback:** feature flag ẩn từng AI panel.

### Quyết định Owner tối thiểu cần chốt để mở khóa PR
1. **`DEC-018` + `DEC-013`:** duyệt semantic CSS tokens & chiến lược shared primitives (mở khóa **PR-0**).
2. **`DEC-022`:** xác nhận giữ `@dnd-kit/react` trên production (mở khóa **PR-2**).
3. **`DEC-023` (`GAP-060`):** giữ limit production `255` / `5000` ký tự (mở khóa **PR-3**, gỡ 2/8 `BLOCKED`).
4. **`DEC-017` (`GAP-059`):** chốt responsive auth illustration (gỡ 1/8 `BLOCKED`).
5. **`DEC-015` / `DEC-016`:** giữ `GAP-041` deferred & dùng `ChatPanel` production (mở khóa **PR-5**).

## 7. File thay đổi & hướng tái hiện

### File đã sửa/tạo trong lượt 5 (chỉ `docs/product-registry/`)
- `docs/product-registry/data/gaps.json`
- `docs/product-registry/data/metadata.json`
- `docs/product-registry/GAP_BACKLOG.md` (sinh tự động bởi `generate.mjs`)
- `docs/product-registry/evidence/overnight-5/REVIEW.md`
- `docs/product-registry/evidence/overnight-5/registry-checks.log`

### Hướng tái hiện
```bash
node docs/product-registry/scripts/generate.mjs
node docs/product-registry/scripts/validate.mjs
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/test.mjs
node docs/product-registry/scripts/query.mjs --stats --json
git diff --check
```

## Kiểm tra cuối của coordinator · 23/12/2026

Kết quả này cập nhật các mục còn thiếu bên trên. Đã chạy lại [batch-4-e2e](recheck/batch-4-e2e.log), [batch-4-product](recheck/batch-4-product.log), [batch-5-product](recheck/batch-5-product.log) và [review-axe](recheck/mobile-axe.json) trên 4180, đều exit 0. Axe chạy từ thư mục tạm riêng, 44 tổ hợp không có violation tự động, còn các mục incomplete. Kiểm tra Chromium độc lập thấy toast “Liên kết không còn khả dụng” cho cả hai URL sai và quay về dashboard hoặc board. Hai assertion cũ chưa được sửa.

Cập nhật 4 fingerprint test và bổ sung danh sách thay đổi Gallery để fixture Registry có thể dựng lại toàn bộ source/test đã kiểm tra. Không sửa logic test. [23/23 regression Registry đạt](recheck/test.log), generate và validate exit 0. [Freshness](recheck/check-stale.log) còn 54 đường dẫn production thay đổi và 72 evidence stale, 0 đường dẫn preview thay đổi. Không suy ra sẵn sàng migration từ test này.
