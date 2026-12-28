# DevFlow Frontend — Gap Analysis: wireframe preview vs. current code

> **Mục đích:** tài liệu này là đầu vào cho việc dựng lại `docs/wireframes/devflow-wireframe-preview/index.html`
> để khớp đúng DevFlow hiện tại trước khi polish UI/UX.
>
> **Đối tượng đọc:** AI agent (chính) + người review. Viết theo dạng dữ kiện, không văn xuôi.
> Mọi kết luận dưới đây đọc từ source thật hoặc từ ảnh chụp app đang chạy, không suy đoán.
>
> **Ngày khảo sát:** 2026-12-15
> **Mốc code:** local `develop` @ `615ee37` (chậm 3 commit so với `origin/develop` @ `757eac7`)
> **Ảnh thật:** `docs/wireframes/shots-current/` (37 ảnh, chụp trên stack Docker thật, 1440×900 trừ khi ghi khác)

---

## 0. Cách đọc tài liệu này

Mỗi mục theo form:

```
### <Tên surface>
- PREVIEW: <trạng thái trong wireframe cũ>
- CODE:    <trạng thái thật, kèm file:line>
- GAP:     <thiếu/sai gì>
- ACTION:  <cần làm gì để preview khớp>
- SHOT:    <ảnh tham chiếu nếu có>
```

Nhãn ưu tiên:
- `[P0]` preview đang **sai** so với app (người xem sẽ hiểu nhầm sản phẩm)
- `[P1]` preview **thiếu** surface có thật trong app
- `[P2]` preview thiếu **trạng thái/biến thể** (empty, error, loading, dark, mobile)
- `[P3]` chỉ là chi tiết copy/label lệch

---

## 1. Tóm tắt điều hành

| Metric | Preview cũ | Code hiện tại |
|---|---|---|
| Số screen/khung | 21 (18 thật + 3 MISSING) | 19 route + ~30 overlay/modal + 4 board view mode |
| Route | 12 | 19 |
| Trang có trong app nhưng preview **không có** | — | 7 |
| Khung "MISSING" trong preview đã có thật | — | 2 / 3 |
| Component board mới chưa có khung | — | 25+ |
| Dark mode | không có | có (`dark:` classes, `@media prefers-color-scheme`) |
| i18n | không có | có, đang ở nhánh `feature/T-077` (PR #91, chưa merge) |

**Ba kết luận lớn:**

1. **Preview bỏ sót toàn bộ nửa sau của sản phẩm** — Backlog/Sprint, Reports, Automation, My Tasks,
   Repository Connections, Workspace Members đều chưa có khung nào. Đây là `[P0]`/`[P1]`.
2. **Hai khung "MISSING" đã lỗi thời**: Workspace Settings & Members và MCP PAT UI đều đã có thật và
   chạy được — đang bị vẽ như "chưa có UI".
3. **BoardPage thật lớn hơn khung vẽ rất nhiều**: 4 view mode, insights panel, filter presets, bulk actions,
   archived drawer, labels, custom fields, export — mỗi thứ cần một khung riêng.

---

## 2. Bảng route thật vs. preview

Nguồn: `frontend/src/App.tsx:70-94`.

| Route | Page component | Preview có? | Ghi chú |
|---|---|---|---|
| `/login` | `LoginPage` | ✅ | khớp |
| `/register` | `RegisterPage` | ✅ | khớp |
| `/oauth/github/callback` | `GitHubCallbackPage` | ❌ | **thiếu hoàn toàn** |
| `/verify-email` | `EmailVerificationPage` | ✅ | có 1 khung, thiếu 4 state |
| `/forgot-password` | `ForgotPasswordPage` | ✅ | có 1 khung, thiếu màn "Kiểm tra hộp thư" |
| `/reset-password` | `ResetPasswordPage` | ✅ | có 1 khung, thiếu 3 màn kết thúc |
| `/invitations/accept` | `InvitationAcceptPage` | ✅ | có 1 khung, thiếu 4 state |
| `/workspaces` | `WorkspaceSelectionPage` | ✅ | khớp |
| `/workspaces/new` | `WorkspaceCreatePage` | ✅ | khớp |
| `/workspaces/:workspaceId/members` | `WorkspaceManagementPage` | ❌ (đang vẽ là MISSING) | **[P0] đã có thật** |
| `/account` | `AccountPage` | ✅ | thiếu 3 section mới |
| `/boards` | `BoardPage` (chưa chọn board) | ✅ | khớp |
| `/boards/:boardId` | `BoardPage` | ✅ | khung vẽ nghèo hơn thực tế rất nhiều |
| `/boards/:boardId/backlog` | `BacklogSprintPage` | ❌ | **[P0] thiếu hoàn toàn** |
| `/boards/:boardId/reports` | `BoardReportsPage` | ❌ | **[P0] thiếu hoàn toàn** |
| `/boards/:boardId/automation` | `BoardAutomationPage` | ❌ | **[P0] thiếu hoàn toàn** |
| `/workspaces/:workspaceId/repositories` | `RepositoryConnectionsPage` | ❌ | **[P0] thiếu hoàn toàn** |
| `/my-tasks` | `MyTasksPage` | ❌ | **[P0] thiếu hoàn toàn** |
| `*` | redirect `/workspaces` | — | — |

## 2.1 Overlay toàn cục (mount trong `App.tsx:96-97`, có trên **mọi** route đã đăng nhập)

| Surface | File | Preview có? |
|---|---|---|
| `GlobalSearch` (Ctrl/⌘ K) | `components/search/GlobalSearch.tsx` | ✅ (gộp trong khung ChatPanel) — nên tách khung riêng |
| `ChatPanel` (drawer AI) | `components/ChatPanel.tsx` | ✅ | 
| `NotificationBell` + dropdown | `components/notification/*` | ✅ (gộp) — nhưng **chỉ có trên BoardPage** vì nó nằm trong `BoardTopBar` |

---

## 3. Gap chi tiết — theo nhóm

### 3.1 [P0] Khung "MISSING" đã lỗi thời

#### Workspace Settings & Members
- PREVIEW: `missing-workspace-settings` — "MISSING · /workspaces/:id/settings · Chưa có UI".
- CODE: route thật là `/workspaces/:workspaceId/members` → `WorkspaceManagementPage.tsx` (274 dòng).
  Có: mời thành viên (email + role), danh sách thành viên có phân trang + search, đổi role,
  xoá thành viên, chuyển owner, danh sách lời mời đang chờ + thu hồi, dialog xác nhận.
- GAP: route sai (`/settings` vs `/members`), và trạng thái "MISSING" sai hoàn toàn.
- ACTION: thay khung MISSING bằng khung thật, dùng route `/workspaces/:id/members`.
- SHOT: `shots-current/workspace-members.png`
- Ghi chú: trang **không có** sidebar/settings tabs — chỉ 1 card `AuthLayout wide`. Không có
  "security audit log viewer" (T-064 vẫn ở Backlog).

#### MCP Personal Access Tokens UI
- PREVIEW: `missing-mcp-pat` — "MISSING · /account (PAT Section)".
- CODE: đã có trong `AccountPage` → `components/account/PersonalAccessTokenSection.tsx`.
  Có: tạo token (tên + hạn 30/90/365/không hết hạn), hiển thị secret 1 lần, copy token,
  copy MCP snippet JSON, danh sách token kèm tiền tố/hạn/lần dùng cuối, thu hồi + dialog.
- GAP: trạng thái "MISSING" sai.
- ACTION: xoá khung MISSING, vẽ section thật bên trong khung `/account`.
- SHOT: `shots-current/account.png`

#### AI Risk & CI Triage Center
- PREVIEW: `missing-ai-risk-triage` — "MISSING · Chưa có route/panel".
- CODE: **vẫn đúng là không có trang riêng**, nhưng rải rác:
  - `BoardInsightsPanel` có KPI "Cần chú ý" (quá hạn · chưa gán).
  - `NotificationItem` type `risk.deadline_flagged` + `ci.failure_summarized`.
  - `CiFailureClustersPanel.tsx` (có ở `origin/develop`, chưa có ở local HEAD) — cụm CI failure.
- ACTION: đổi khung MISSING thành "planned" kèm ghi chú surface thật đang rải ở đâu, hoặc giữ MISSING
  nhưng bổ sung 2 bullet trên.

### 3.2 [P0] Trang thiếu hoàn toàn — phải vẽ khung mới

#### Backlog & Sprint — `/boards/:boardId/backlog`
- CODE: `pages/BacklogSprintPage.tsx` (1.335 dòng).
- Cấu trúc: header sticky (breadcrumb + `BoardSubNav` + "Làm mới") → alert lỗi → banner thành công →
  section **Quản lý Sprint** (card ACTIVE/PLANNED, progress bar, danh sách task trong sprint) →
  section **Product Backlog** (row kéo thả LexoRank, select gán sprint, nút lên/xuống).
- Modal: **Create/Edit Sprint** (tên, mục tiêu, startDate, endDate), **Complete Sprint** (radio
  chuyển về backlog / sang sprint kế, select sprint đích).
- Empty: "Chưa có sprint nào đang chạy hoặc trong kế hoạch.", "Product Backlog đang trống…".
- ACTION: 2 khung (trang + 2 modal), route đúng.
- SHOT: `shots-current/backlog.png`

#### Báo cáo nâng cao — `/boards/:boardId/reports`
- CODE: `pages/BoardReportsPage.tsx` (475) + `components/board/ReportCharts.tsx` (684).
- Cấu trúc: filter bar 4 control (khoảng thời gian 7/14/30/60/90 ngày · phạm vi sprint · ngưỡng
  workload · story points tối đa + "Áp dụng") → 4 khối chart xếp dọc:
  **Sprint Burndown** (toggle Story Points / Số công việc), **Cycle Time** + **Lead Time** (2 cột,
  mỗi cái có 3 KPI Trung bình/P50/P85), **Cumulative Flow Diagram**, **Phân bổ khối lượng công việc**.
- Empty: mỗi chart có empty riêng ("Chưa có sprint nào để vẽ biểu đồ Burndown."…).
- ACTION: 1 khung trang + ghi rõ 4 chart, không cần vẽ SVG chi tiết — vẽ khung + label là đủ.
- SHOT: `shots-current/reports.png`

#### Tự động hóa — `/boards/:boardId/automation`
- CODE: `pages/BoardAutomationPage.tsx` (1.946 dòng).
- Cấu trúc: banner chỉ-xem (MEMBER) / banner board lưu trữ → **tablist 3 tab có đếm**:
  `Quy tắc tự động (n)`, `Mẫu công việc (n)`, `Công việc định kỳ (n)`.
- Tab 1: form **inline** (không modal) tạo/sửa rule — trigger (6 loại) + action (5 loại) + field phụ
  động; danh sách rule có badge Đang bật/Đã tắt + nút Tắt/Bật/Sửa/Xoá; bảng **Lịch sử thực thi**
  5 cột (Thời gian · Quy tắc · Độ sâu · Trạng thái · Chi tiết).
- Tab 2: grid card template (mặc định Bug/Feature + tùy chỉnh), form inline, **không có empty state**
  (điểm cần note khi polish).
- Tab 3: form inline lịch định kỳ (chu kỳ ngày/tuần/tháng, ngày trong tuần/tháng, gắn mẫu, người
  phụ trách, lần chạy kế tiếp), danh sách có badge Đang chạy/Tạm dừng + cadence.
- ACTION: 1 khung trang với 3 tab (vẽ tab 1 chi tiết, 2 tab kia tóm tắt) — hoặc 3 khung riêng.
- SHOT: `shots-current/automation.png`

#### Công việc của tôi — `/my-tasks`
- CODE: `pages/MyTasksPage.tsx` (368).
- Cấu trúc: header thường (không sticky, không BoardSubNav, không topbar) → filter grid 6 control
  (Workspace · Độ ưu tiên · Trạng thái · Sắp xếp + chiều · Hạn từ ngày · Hạn đến ngày) +
  nút "Xoá bộ lọc" → danh sách card (taskKey + title + board · workspace · dueDate + 2 badge)
  + phân trang.
- Empty: 2 biến thể ("Bạn chưa có công việc nào" / "Không có công việc phù hợp").
- ACTION: 1 khung trang.
- SHOT: `shots-current/my-tasks.png`

#### Kết nối GitHub repository — `/workspaces/:workspaceId/repositories`
- CODE: `pages/RepositoryConnectionsPage.tsx` (454).
- Cấu trúc: eyebrow "Git & CI" + h1 + mô tả → chip Workspace + RoleBadge → form đăng ký
  (`Repository (owner/name)` + Board select + "Kết nối") → **SecretPanel** (secret + payload URL,
  hiện 1 lần, hướng dẫn 4 bước GitHub) → danh sách ConnectionCard (badge trạng thái Chờ ping /
  Đã xác minh / Có lỗi gần đây, dl 3 dòng, nút Xoay secret / Mở trên GitHub).
- ACTION: 1 khung trang + 1 khung SecretPanel (trạng thái "vừa tạo secret").
- SHOT: `shots-current/repositories.png`

#### GitHub OAuth callback — `/oauth/github/callback`
- CODE: `GitHubCallbackPage.tsx` (64). Chỉ 1 state: spinner "Đang hoàn tất đăng nhập…".
- ACTION: 1 khung nhỏ. Ưu tiên thấp nhưng phải có để route list đủ.

### 3.3 [P0] BoardPage — khung hiện tại vẽ sai/thiếu nặng

Khung `board-active` trong preview chỉ có: topbar + 4 cột + card + insights panel.

**Thực tế `BoardPage.tsx` (3.015 dòng) có thêm:**

| Vùng | Chi tiết | Preview |
|---|---|---|
| Topbar | brand, workspace select, **RoleBadge**, board select, "Tạo board", **4 trạng thái sync pill** (Realtime/Ngoại tuyến/Mất đồng bộ/Đang đồng bộ…), NotificationBell, account menu 8 item | chỉ vẽ 1 phần |
| Title header | h1 + badge archived + RoleBadge + description + **BoardSubNav 4 tab** + **9 control** bên phải (view switcher, progress pill, badge quá hạn, đếm cột/việc, Tiến độ & Hoạt động, Thẻ đã lưu trữ, Nhãn, Trường tùy chỉnh, Xuất dữ liệu, Cài đặt board) | thiếu gần hết |
| Filter toolbar | search + "Việc của tôi" + 4 select + "Đang bị chặn" + **label chips** + "Xoá lọc (n)" + **FilterPresetsBar** + dòng đếm | thiếu |
| Board area | **4 view mode**: Kanban / Danh sách / Timeline / Lịch | chỉ có Kanban |
| Overlay | BulkActionToolbar (list view only), UndoToast, ArchivedCardsDrawer | thiếu |
| Dialog | TaskDetailModal, BoardSettingsModal, BoardLabelsModal, BoardCustomFieldsModal, ColumnModal, CreateTaskModal, CreateBoardModal | chỉ 6 khung, thiếu Labels/CustomFields |
| Trạng thái | skeleton, empty workspace, empty board, empty column (4 biến thể), offline, reconnect, sync error, WIP exceeded, read-only, gitci-degraded, partial load | thiếu gần hết |

**ACTION tối thiểu cho preview:**
1. Vẽ lại khung `board-active` với đủ 3 tầng: topbar → title header + sub-nav + toolbar → filter bar → board.
2. Thêm 3 khung view mode: `board-list-view`, `board-timeline`, `board-calendar`.
3. Thêm khung `board-insights-panel` (đang bị gộp vào khung active).
4. Thêm khung `archived-drawer`, `filter-presets`, `bulk-action-toolbar`.
5. Thêm khung `board-empty-column` / `board-offline` / `board-wip-exceeded` như biến thể trạng thái.
- SHOT: `shots-current/board-kanban.png`, `board-list-view.png`, `board-timeline.png`,
  `board-calendar.png`, `insights-panel.png`, `archived-drawer.png`, `mobile-board.png`

### 3.4 [P0] TaskDetailModal — thiếu 8 section

- PREVIEW: 1 khung `modal-task-detail` vẽ: title, description, priority/assignee, comments.
- CODE: `components/board/TaskDetailModal.tsx` — 2 tab (`Chi tiết` / `Pull Request`),
  cột trái 6 section, cột phải 4 section.

| Cột | Section (đúng thứ tự) | Preview |
|---|---|---|
| Trái | Tiêu đề công việc | ✅ |
| Trái | Mô tả Markdown (toggle Viết/Xem trước, 10.000 ký tự) | ✅ nhưng thiếu toggle |
| Trái | **Danh sách công việc con** (checklist, progress %, reorder, inline edit) | ❌ |
| Trái | **Phụ thuộc (Dependencies)** — Bị chặn bởi / Đang chặn | ❌ |
| Trái | **Tệp đính kèm** (dropzone, ảnh preview, quota workspace) | ❌ |
| Trái | Bình luận (mention @, Ctrl+Enter, sửa/xoá, phân trang) | ✅ một phần |
| Phải | **Thuộc tính** — priority, issue type, story points, assignee search, ngày bắt đầu, hạn, **Labels picker**, **Custom fields**, metadata (trạng thái/phiên bản/tạo/cập nhật) | chỉ priority/assignee |
| Phải | **Hoạt động Git & CI** — CI Pipelines / Pull Requests / Commits | ❌ |
| Phải | **Lịch sử hoạt động** — timeline, phân trang | ❌ |
| Header | **Watcher toggle** ("Đang theo dõi 1") | ❌ |
| Header badges | taskKey, status, priority, issue type, story points, Blocked, Đã lưu trữ, Chỉ xem, Chưa lưu | thiếu |
| Footer | "Lưu trữ thẻ" / "Xoá" / "Đóng" / "Lưu thay đổi" + trạng thái đồng bộ | vài nút |
| Dialog con | "Bỏ nội dung chưa lưu?" + "Xoá công việc này?" | ❌ |

- ACTION: 1 khung lớn (hoặc 2: tab Chi tiết + tab Pull Request) + 2 khung dialog con.
- SHOT: `shots-current/task-detail.png`

### 3.5 [P1] AccountPage — thiếu 3 section

- PREVIEW: khung `account` chỉ có "Hồ sơ" + "Xoá tài khoản".
- CODE: `pages/AccountPage.tsx` (122) gồm: `Hồ sơ` → **`Tài khoản liên kết`** (`ConnectedAccounts`:
  GitHub link/unlink, trạng thái, confirm inline) → **`Personal access token (MCP)`**
  (`PersonalAccessTokenSection`) → `Xoá tài khoản` (`DeleteAccountDialog` với 4 gạch đầu dòng hậu quả,
  reauth password hoặc GitHub, chặn nếu còn owner workspace) → footer 2 nút.
- GAP: thiếu section "Tài khoản liên kết" và toàn bộ PAT section.
- ACTION: vẽ lại khung account đủ 4 section.
- SHOT: `shots-current/account.png`
- Lưu ý môi trường test: GitHub OAuth đang tắt (`/auth/providers` → `{"github":{"enabled":false}}`),
  nên section "Tài khoản liên kết" **không render**. Preview vẫn phải vẽ vì production có bật.

### 3.6 [P1] Auth pages — thiếu state

| Page | Preview | Code thật có thêm |
|---|---|---|
| Login | 1 khung | 5 alert phiên (passwordReset/accountDeleted/expired/githubUnlinked/urlError), khối "Email chưa xác minh" + ResendVerification, rate-limit countdown, nút GitHub |
| Register | 1 khung | 2 màn: form (Turnstile + PasswordChecklist 0/4 + lỗi 409) và màn **"Kiểm tra hộp thư"** + "Dùng email khác" |
| Verify email | 1 khung | 5 state: verifying / verified / expired / invalid / retryable |
| Forgot password | 1 khung | 2 màn: form (Turnstile) và màn **"Kiểm tra hộp thư"** (copy trung tính không tiết lộ email tồn tại) |
| Reset password | 1 khung | form + 4 màn kết thúc: invalid / expired / unconfirmed / **"Không tìm thấy liên kết"** |
| Invitation accept | 1 khung | 5 state: loading / đã chấp nhận / không có token / chưa đăng nhập / đã đăng nhập chờ xác nhận; thêm `emailMismatch` với nút "Đăng xuất để đổi tài khoản" |
| GitHub callback | ❌ | 1 state spinner |

- ACTION: mỗi page 1 khung chính + liệt kê state dưới dạng sub-box trong khung, không cần 20 khung.
  Riêng Register / Forgot / Reset nên 2 khung (màn A + màn B).
- SHOT: `login.png`, `register.png`, `forgot-password.png`, `reset-password-no-token.png`,
  `verify-email-no-token.png`, `invitation-no-token.png`, `workspaces-light.png`, `workspace-new.png`

### 3.7 [P2] Dark mode — preview hoàn toàn không có

- Code: `index.css:58` `@media (prefers-color-scheme: dark)` + **127 chỗ** dùng class `dark:`.
- App theo **theme của OS**, không có toggle trong UI.
- ACTION: thêm note vào preview "surface có dark variant", và tối thiểu 2 ảnh đối chiếu
  (light + dark) cho BoardPage. Không cần vẽ lại toàn bộ.
- SHOT hiện có chụp dark trước khi chuyển media: `workspaces.png` (dark) vs `workspaces-light.png`.

### 3.8 [P1] i18n — có code nhưng chưa merge

- `origin/feature/T-077-ux-polish-i18n-shortcuts-presence` (PR #91, **OPEN, CONFLICTING**) thêm:
  `src/i18n/I18nProvider.tsx`, `messages.vi.ts`, `messages.en.ts`,
  `components/board/BoardPresenceBar.tsx`, `CommentReactionsBar.tsx`,
  `KeyboardShortcutsHelpModal.tsx`, `hooks/useBoardShortcuts.ts`.
- Trello T-077 đang ở list **In Review**, checklist AC đã tick hết, nhưng PR chưa merge.
- ACTION: **không vẽ** vào preview bây giờ (chưa nằm trong sản phẩm đang chạy), nhưng ghi một mục
  "Planned UI — T-077" ở cuối preview để không bị bỏ sót khi merge.

### 3.9 [P1] Local checkout chậm 3 commit so với origin/develop

`origin/develop` @ `757eac7` có thêm UI mà local HEAD **chưa có**:

| Commit | UI mới |
|---|---|
| #97 T-062 | `components/account/NotificationSettingsSection.tsx` (preferences + digest), `components/notification/NotificationMuteMenu.tsx` |
| #96 T-059 | `components/board/CiFailureClustersPanel.tsx` (panel cụm CI failure trong task detail), `TaskGitActivitySection` cập nhật |
| #98 | archive specs |

- ACTION: **pull `origin/develop` trước khi dựng preview**, rồi bổ sung 3 surface trên.
  Đây là lý do ảnh `account.png` hiện tại **thiếu** section "Tùy chọn thông báo".

### 3.10 [P3] Chi tiết copy / label cần sửa trong preview

- `BoardSubNav` label thật: `Bảng Kanban` / `Backlog & Sprint` / `Báo cáo nâng cao` / `Tự động hóa`
  (preview chỉ có 1 tab).
- Topbar sync pill: `Realtime` / `Ngoại tuyến` / `Mất đồng bộ` / `Đang đồng bộ…` / `Kết nối lại…`.
  Không phải "Live" hay "Online".
- RoleBadge: `Chủ sở hữu` / `Quản trị` / `Thành viên`.
- Priority: `Thấp` / `Trung bình` / `Cao` / `Khẩn cấp`.
- Status category: `Cần làm` / `Đang làm` / `Chờ duyệt` / `Hoàn thành`.
- Issue type: `Task` / `Bug` / `Feature` / `Chore`.
- Nút tạo việc trong cột là **`Thêm công việc`** (không phải "+ Add card").
- Search placeholder: `Tìm theo mã T-###, tiêu đề hoặc mô tả…`; trigger `Ctrl K`.
- Chat placeholder: `Hỏi về dự án hoặc nhờ chia task…`; trạng thái `Sẵn sàng` / `Đang kết nối…` / `Mất kết nối`.
- Preview đang ghi "BoardPage · Empty Board (0 cột)" — copy thật là **`Board này chưa có cột nào`**.

---

## 4. Bug thật phát hiện khi đi qua app (ngoài phạm vi preview)

Ghi lại vì sẽ ảnh hưởng ảnh chụp dùng trong preview.

### 4.1 [ĐÃ FIX 2026-12-15] Board header bị bóp còn 0px ở desktop ≥1280px

- Triệu chứng: h1 "Nền tảng thanh toán" xuống dòng từng chữ, sub-nav 4 tab xếp dọc thành cột hẹp
  64px, đẩy filter bar xuống giữa màn hình.
- Nguyên nhân: `BoardPage.tsx:2282` `<section className="… lg:flex-row lg:items-end lg:justify-between">`
  là flex row, gồm `<div className="min-w-0 flex-1">` (title + sub-nav) và
  `<div className="flex flex-wrap items-center gap-2 text-xs">` (toolbar).
  Toolbar có `flex: 0 1 auto` với `min-width: auto` nên **không co** dưới 1351px tổng bề rộng nội dung;
  `flex-1` của cột title vì thế bị bóp về 0.
- Đo thật: section 1361px, cột title **0px** (scrollWidth 102), toolbar 1351px.
- **Fix đã áp dụng:** bỏ `lg:flex-row lg:items-end lg:justify-between` → section luôn stacked
  (`flex flex-col`); cột title đổi `min-w-0 flex-1` → `min-w-0`. Toolbar tự wrap xuống dòng.
- Verify: h1 width 224px đều ở 1024/1280/1440/1920 (trước đó 0 ở 3 mức đầu).
- Ảnh sau fix: `shots-v2/board-kanban.png`, `board-list-view.png`, `board-timeline.png`,
  `board-calendar.png`, `insights-panel.png`

### 4.1b [ĐÃ FIX 2026-12-15] Filter bar bóp ô tìm kiếm còn 69px ở 1280

- Nguyên nhân: cùng cơ chế — `flex lg:flex-row lg:items-center` với cụm filter `1172px` không co.
- **Fix:** `lg:flex-row` → `lg:flex-row lg:flex-wrap`; ô search `flex-1` → `flex-1 lg:basis-[280px]`;
  cụm filter thêm `min-w-0`.
- Verify: search width = 924 / 1180 / 1340 / 1515 px ở 1024/1280/1440/1920.

### 4.1c [ĐÃ FIX 2026-12-15] Menu "Xuất dữ liệu" tràn mép trái ở 1440

- Nguyên nhân: `BoardExportMenu.tsx` dùng `absolute right-0 w-64`, nhưng nút trigger nằm lệch
  trái trong toolbar wrap nhiều dòng → menu (256px) vượt viewport 117px.
- **Fix:** đổi `right-0` → `left-0` cho cả menu và khối lỗi.
- Verify: menu x=32, right=288, không tràn ở 390/768/1024/1280/1440/1920.

### 4.2 Không phải bug — ghi để tránh nhầm khi review ảnh

- `custom-fields` API dùng key `fieldType` (không phải `type`); gửi `type` bị 400 `UNKNOWN_FIELDS`.
- `filter-presets` dùng `criteria` với key `text`/`due`/`scope: USER|BOARD`
  (không phải `query`/`dueFilter`/`PERSONAL`).
- PATCH task bắt buộc `If-Match: "task-<id>-v<version>"`, thiếu → 428 `PRECONDITION_REQUIRED`.
- Task template dùng `defaultIssueType`/`defaultPriority`/`defaultStoryPoints`/`descriptionTemplate`/`checklistItems`.
- Recurring task dùng `intervalValue` (không phải `intervalCount`) và `dayOfWeek` 1=Thứ 2.

### 4.3 AI chat trả lời tiếng Anh trên UI tiếng Việt

- Prompt tiếng Việt "Dự án còn bao nhiêu task chưa hoàn thành?" → trả lời
  "7 of 10 tasks are not done yet (to do: 3, in progress: 2, in review: 2; done: 3)."
- Số liệu **đúng** (khớp board 3/10 done). Chỉ lệch ngôn ngữ.
- SHOT: `shots-current/chat-response.png`
- ACTION (preview): không ảnh hưởng khung, nhưng nên note vào mục "Biết rồi — không phải gap UI".

### 4.4 Notification seed hiển thị tiếng Anh

- Notification `Deadline at risk` / "Your task has a deadline risk. Open the task to review it."
  — nội dung do backend sinh, tiếng Anh.
- SHOT: `shots-current/notifications-dropdown.png`
- ACTION: note riêng, không sửa preview.

### 4.5 Trang Workspace Members không có loading / empty state

- Trong lúc tải: danh sách rỗng hoàn toàn (không skeleton). Khi 0 lời mời: tiêu đề
  "Lời mời đang chờ" vẫn hiện với khoảng trắng bên dưới.
- SHOT: `shots-current/workspace-members.png`
- ACTION: khi polish, thêm 2 state này; preview nên vẽ đúng như thực tế (có khoảng trắng).

---

## 5. Checklist cho lần dựng lại preview — ĐÃ HOÀN THÀNH 2026-12-15

- [x] **B0.** `git pull origin/develop` → `757eac7` (nhanh 3 commit, ff-only, không đụng file local).
- [x] **B1.** Fix bug layout trước khi chụp:
  - `BoardPage.tsx` title header: bỏ `lg:flex-row`, luôn stacked → cột tiêu đề hết bị bóp 0px.
  - `BoardPage.tsx` filter bar: `lg:flex-wrap` + `lg:basis-[280px]` → ô tìm kiếm không còn 0px ở 1024–1440.
  - `BoardExportMenu.tsx`: `right-0` → `left-0` cho menu và khối lỗi → hết tràn mép trái ở 1440.
  - Verify: lint sạch, 31 test board pass, đo lại ở 1024/1280/1440/1920.
- [x] **B2.** Chụp lại 40 ảnh thật → `devflow-wireframe-preview/shots-v2/`.
- [x] **B3.** `index.html` dựng lại: **41 khung / 9 nhóm** (39 thật + 2 planned).
  - Thêm 7 route còn thiếu, 4 board view mode, 3 trang con, 11 modal/drawer, 3 overlay,
    3 khung trạng thái, 2 khung planned.
  - Xoá 2 khung MISSING sai (Workspace Members, MCP PAT) — nay là khung thật.
- [x] **B4.** Serve `http://127.0.0.1:4173/`, soát bằng mắt ở cả 2 chế độ, 0 lỗi console,
  40/40 ảnh load.
- [x] **B5.** Cập nhật `docs/wireframes/README.md`.

### Còn lại / nên làm tiếp

- [ ] Commit `docs/wireframes/` (hiện untracked, ~32 MB) và 3 file source đã fix layout.
- [ ] Khi PR #91 (T-077) merge: thêm 4 khung i18n/presence/reactions/shortcuts.
- [ ] Khi T-064 (Workspace settings & audit log) làm xong: thêm khung tương ứng.
- [ ] Cân nhắc xoá `shots/` (ảnh bản cũ 2026-11) sau khi đã đối chiếu xong.

---

## 6. Phụ lục — mapping ảnh ↔ surface

| Ảnh | Surface |
|---|---|
| `login.png`, `mobile-login.png` | LoginPage desktop + mobile |
| `register.png` | RegisterPage màn A |
| `forgot-password.png` | ForgotPasswordPage màn A |
| `reset-password-no-token.png` | ResetPasswordPage state "Không tìm thấy liên kết" |
| `verify-email-no-token.png` | EmailVerificationPage state invalid |
| `invitation-no-token.png` | InvitationAcceptPage state không có token |
| `workspaces.png`, `workspaces-light.png` | WorkspaceSelectionPage dark + light |
| `workspace-new.png` | WorkspaceCreatePage |
| `workspace-members.png` | WorkspaceManagementPage |
| `account.png` | AccountPage (thiếu NotificationSettings vì chậm commit) |
| `board-kanban.png`, `mobile-board.png` | BoardPage kanban desktop + mobile |
| `board-list-view.png` | BoardPage list view |
| `board-timeline.png` | BoardPage timeline |
| `board-calendar.png` | BoardPage calendar |
| `insights-panel.png` | BoardInsightsPanel |
| `archived-drawer.png` | ArchivedCardsDrawer (empty) |
| `backlog.png` | BacklogSprintPage |
| `reports.png` | BoardReportsPage |
| `automation.png` | BoardAutomationPage tab rules |
| `my-tasks.png` | MyTasksPage |
| `repositories.png` | RepositoryConnectionsPage |
| `create-board-modal.png` | CreateBoardModal |
| `create-task-modal.png` | CreateTaskModal (có template chips) |
| `column-modal.png` | ColumnModal |
| `board-settings-modal.png` | BoardSettingsModal |
| `labels-modal.png` | BoardLabelsModal |
| `custom-fields-modal.png` | BoardCustomFieldsModal |
| `task-detail.png` | TaskDetailModal tab Chi tiết |
| `global-search.png`, `global-search-results.png` | GlobalSearch trống + có kết quả |
| `chat-panel.png`, `chat-response.png` | ChatPanel empty + đang trả lời |
| `notifications-dropdown.png` | NotificationDropdown |
| `account-menu.png` | Account menu trong BoardTopBar |
| `after-logout.png` | LoginPage sau đăng xuất (không alert) |

---

## 7. Môi trường test đã dùng (để tái lập)

```bash
# Stack
docker compose -f docker-compose.yml -f /tmp/opencode/devflow-compose.override.yml up -d --build
# override chỉ đổi: backend 18080:8080, REGISTRATION_MX_CHECK_ENABLED=false, AI_RISK_SCAN_CRON mỗi phút
# App:   http://localhost:3000  (nginx + Spring Boot, 37 migration applied)
# Mail:  http://localhost:8025  (Mailpit)
# MinIO: http://localhost:9001  (devflow-minio / devflow-minio-secret)

# Tài khoản
demo.owner@devflow.dev / Devflow123!   # OWNER, đã verify email
# Workspace: DevFlow Core Engineering (8d7d55d4-4862-4fed-bc60-dfba9e2dc56a)
# Board:     Nền tảng thanh toán (4ef0d3cb-83c5-4bca-b804-6a2d5486993e) — 10 task, 4 cột,
#            5 nhãn, 3 custom field, 1 sprint đang chạy, 1 automation rule, 1 template,
#            1 recurring task, 2 filter preset, 1 dependency, checklist + comment + watcher
# Board 2:   Mobile App 2026 (5aa2aa76-99bc-4f55-8dd4-ddb038825919) — rỗng
```
