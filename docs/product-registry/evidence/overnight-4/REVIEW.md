# Overnight Turn 4/5 · Sửa lỗi từ Batch 9 Independent Review (`overnight-3`)

## 1. Bối cảnh và tuân thủ giới hạn

- Thời gian bắt đầu: `2026-12-22T17:59:14Z` (`2026-12-23T00:59:14+07:00`) · Hoàn thành: `2026-12-22T18:03:21Z`.
- Checkpoint 80%: `2026-12-22T18:35:12Z` · Dừng cứng: `2026-12-22T18:44:12Z` (dừng sớm vì đã hoàn tất các sửa lỗi và xác minh).
- Chế độ: trực tiếp inline, **0 worker**, không gọi agent/subagent khác.
- Model xác minh: `Gemini Helium (Medium)` (`gemini-helium medium`).
- Worktree: `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype` (bảo toàn worktree bẩn và evidence cũ).
- Phạm vi ghi: chỉ sửa các tệp trong `docs/component-gallery/` và ghi evidence mới vào `docs/product-registry/evidence/overnight-4/` (cùng thư mục build tạm `/tmp/overnight4_dist`).
- Không sửa `backend/`, `frontend/`, Registry canonical (`data/*.json`, Markdown sinh tự động), không đổi nhánh, không commit/push/PR/Trello/dịch vụ thật, không tự phê duyệt thiết kế.
- Server chính: `http://127.0.0.1:4180` (`HTTP 200`).
- Tài liệu đã đọc: `AGENTS.md`, `docs/product-registry/README.md`, `docs/product-registry/OWNER_APPROVALS.md`, `docs/product-registry/evidence/overnight-3/REVIEW.md`, `check-stale.mjs`, `query.mjs --module board`.

## 2. Kết quả đối chiếu từng finding từ `overnight-3/REVIEW.md`

| # | Mức | Finding | Phân loại | Chi tiết & Bằng chứng |
|---:|---|---|---|---|
| 1 | P0 | 6 lỗi TypeScript làm hỏng `npm run build` | **Đã sửa** | `automation.ts`: `status: "SUCCESS" as const`. `product/index.tsx`: bổ sung guard `sprints`/`reports`/`automation` khi `!board`, dùng `boardState?.workspaceId ?? workspaceFor(scope)` và `boardState?.columns[0]` (đồng thời sửa lỗi runtime khi AI Chat tạo task mới). Không tắt type-checking. `tsc -b` + `vite build` exit `0` (`build-final.log`). |
| 2 | P1 | Workload Prototype lệch `origin/develop` (`BoardReportsService.java`) | **Đã sửa** | Đã đối chiếu `origin/develop:backend/board-impl/src/main/java/io/devflow/board/internal/BoardReportsService.java` (`computeWorkload`). Cập nhật `reports.ts` loại task `DONE` khỏi active workload, tách `unassigned` sang `unassignedTaskCount` / `unassignedStoryPoints` / `unassignedOverdueCount` + thêm `totalActiveTasks`, `totalActiveStoryPoints`, `overloadedMemberCount`, `overdueCount`. Cập nhật `ReportsPage.tsx` hiển thị summary riêng. Bổ sung assertion hồi quy trong `tests/batch-4-model.mjs` (`models.log`: PASS 8/8). |
| 3 | P1 | Chỉnh sửa multiple assignees (`T-198`) mất sau reload | **Theo thiết kế (By design)** | Toàn bộ state board/task trong `src/product/` là React state tạm trong bộ nhớ phiên (chỉ `identity/session.tsx` lưu cờ `expiredKey` vào `sessionStorage`). Không tự đổi quy tắc session hay thêm `localStorage`/`sessionStorage` lâu dài. Đã bổ sung ghi chú rõ trong `DialogDescription` của `TaskConfigButton`: dữ liệu mẫu chỉ lưu trong phiên hiện tại, reload sẽ đặt lại. |
| 4 | P1 | Mất focus bàn phím sau khi nhấn `Escape` đóng modal `Cấu hình` (`[data-task-config-dialog]`) | **Đã sửa** | Tái hiện: `activeTag=BUTTON, activeAttr=null` (`repro-behaviors.log`). Thêm `triggerRef` + `onCloseAutoFocus` trong `TaskConfigButton` (`TaskOpsUi.tsx`) trả focus về `[data-open-task-config]`. Sau sửa: `focusReturnedToConfig: true` (`audit-overnight4-results.json`). |
| 5 | P1 | `#product/studio/board` hiển thị `0` task | **Theo thiết kế (By design)** | Quy ước fixture: `workspace/model.ts:183` khai báo `{ id: "design", name: "Design", sample: "studio", columns: [] }`, `product/index.tsx:196` đặt `empty = scope !== "core"`, `reports.ts:89` chủ động trả `MISSING_SOURCE` cho `design`. Không tự bịa dữ liệu task mẫu. |
| 6 | P1 | Route không hợp lệ & lệch workspace redirect âm thầm | **Đã kiểm / Cải thiện một phần** | Tái hiện thực tế (`repro-behaviors.log`) cho thấy app **có** gọi `toast.error("Liên kết không còn khả dụng")` qua `sonner` ở cả 2 trường hợp (ở `overnight-3`, script đọc `main.innerText` nên bỏ sót toast portal). Đã tăng `duration: 5000` cho toast `invalid-route` (`product/index.tsx`) để dễ đọc hơn. |
| 7 | P1 | Lỗi `axe-core` `color-contrast` (`serious`) trên `board` và `triage` | **Đã sửa** | Nguyên nhân sâu: trong `src/index.css:255,261` dark theme remap `--color-sky-700: #80cfff` và `--color-emerald-700: #7bdfb7` (màu sáng), làm chữ trắng trên avatar presence `XL`/`MK` chỉ đạt tương phản `1.7:1` / `1.6:1`. Sửa `task-collaboration/model.ts` dùng `bg-[#0369a1]` và `bg-[#047857]` (và `bg-indigo-700`) đảm bảo tương phản cao ở cả Light/Dark. Bỏ `opacity-80` trên badge `a#1` ở `CiProvenanceBar.tsx`. Kết quả audit cuối: **`axeRoutes=0, totalAxe=0` trên toàn bộ 32/32 lượt + 10 spot-check**. |
| 8 | P2 | Thiếu thẻ `<h1>` ngữ nghĩa (`32/32`) | **Đã sửa** | Thêm `<h1 className="sr-only">{currentPageLabel} — {currentBoardName}</h1>` trong `<main>` của `src/product/shell/index.tsx` (theo đúng pattern `src/App.tsx:339`). Kết quả audit cuối: **`H1_COUNT: 32/32`**. |
| 9 | P2 | Nhân đôi văn bản initials trong `dd[data-task-assignees]` | **Đã sửa (A11y tree)** | Thêm `aria-hidden="true"` cho wrapper avatar initials trong `TaskOpsUi.tsx`. Lưu ý: `innerText` của Playwright vẫn đọc chữ hiển thị `"TL XL TL, XL"`, nhưng screen reader chỉ đọc danh sách text `"TL, XL"`. |
| 10 | P2 | `tests/review-axe.mjs` hardcode port `4183` | **Đã sửa (chưa chạy lại script cũ)** | Đổi mặc định sang `"http://127.0.0.1:4180/"` (giữ env `GALLERY_URL`). Chưa chạy riêng `tests/review-axe.mjs` cũ vì `audit-overnight4.mjs` đã phủ toàn bộ 16 route Prototype + 4 tổ hợp giao diện. |

## 3. Tệp đã thay đổi (chỉ trong `docs/component-gallery/` và `evidence/overnight-4/`)

- `docs/component-gallery/src/product/board-review/automation.ts`
- `docs/component-gallery/src/product/index.tsx`
- `docs/component-gallery/src/product/board-review/reports.ts`
- `docs/component-gallery/src/product/board-review/ReportsPage.tsx`
- `docs/component-gallery/src/product/board-review/TaskOpsUi.tsx`
- `docs/component-gallery/src/product/task-collaboration/model.ts`
- `docs/component-gallery/src/product/ai-review/CiProvenanceBar.tsx`
- `docs/component-gallery/src/product/shell/index.tsx`
- `docs/component-gallery/tests/batch-4-model.mjs`
- `docs/component-gallery/tests/review-axe.mjs`

## 4. Lệnh, exit code và kết quả thực

| Nhóm | Lệnh | Exit | Kết quả | Log |
|---|---|---:|---|---|
| Tái hiện TS | `npx tsc -b --noEmit` (trước sửa) | **1** | 6 lỗi TS khớp `overnight-3` | [repro-tsc.log](repro-tsc.log) |
| Tái hiện behavior | Playwright probe (`invalid-route`, `cross-ws`, `Esc` focus) | 0 | Có toast `Liên kết không còn khả dụng`; focus rơi sang button khác (`activeAttr: null`) | [repro-behaviors.log](repro-behaviors.log) |
| TS sau P0 | `npx tsc -b --noEmit` | 0 | 0 lỗi TS | [tsc-after-p0.log](tsc-after-p0.log) |
| Build cuối | `npm run build -- --outDir /tmp/overnight4_dist` | 0 | `tsc -b` + `vite build` sạch (`4.54s`) | [build-final.log](build-final.log) |
| Model tests | `tests/batch-2..8-model.mjs` | 0 | **ALL PASS** (bao gồm assertion workload mới trong `batch-4-model.mjs`) | [models.log](models.log) |
| Journeys + Batch 6–8 E2E | `product-journeys.mjs` + `batch-6/7/8-product.mjs` trên `4180` | 0 | **7/7 journeys PASS**, **Batch 6/7/8 PASS** (kể cả mobile `390×844` overflow=0) | [journeys-and-batches.log](journeys-and-batches.log) |
| Audit độc lập cuối | `node docs/product-registry/evidence/overnight-4/audit-overnight4.mjs` | 0 | `routes=32, overflowRoutes=0, axeRoutes=0, totalAxe=0, consoleErrors=0, pageErrors=0, failedRequests=0`, `H1_COUNT: 32/32`, `focusReturnedToConfig: true` | [audit-overnight4-final.log](audit-overnight4-final.log), [audit-overnight4-results.json](audit-overnight4-results.json) |
| Registry check | `node docs/product-registry/scripts/check-stale.mjs` | 0 | `NEEDS_REVERIFICATION` (revision 2, prod 54, preview 59, stale 72) — không sửa Registry | chạy trực tiếp |

## 5. Lưu ý còn lại / Chưa kiểm

- `tests/review-axe.mjs` (suite Gallery legacy) đã sửa default port sang `4180` nhưng chưa chạy lại trong lượt này.
- `audit-overnight4-results.json` có 2 smoke check báo `ok: false` do assertion của script cũ (`invalid-route-guard` và `cross-workspace-url-guard` kiểm tra text trong `body` thay vì toast portal; `workspace-isolation-board-tasks` yêu cầu `studioCount > 0` trong khi `design` rỗng theo thiết kế).
- Các luồng backend thật (Auth/OAuth/MFA/STOMP/webhook/DB), screen reader vật lý (NVDA/VoiceOver) không thuộc phạm vi Prototype mock.
- Không sửa Registry canonical (`data/*.json`); các trạng thái `STALE_EVIDENCE` / `NEEDS_REVERIFICATION` và quyết định `DEC-017`/`DEC-018`/`DEC-023` giữ nguyên chờ owner.
