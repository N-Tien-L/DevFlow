# 02 · Production capability inventory

**Baseline** là code trên origin/develop tại 91d6d5c. “Đã có” nói về handler hoặc UI đã merge. Không xác nhận phiên bản đang deploy. Tra đường dẫn bằng `git show 91d6d5c:frontend/src/App.tsx` hoặc `git grep -n <symbol> 91d6d5c -- frontend/src backend`. Tên lớp, file, hàm trong bảng là khóa tra cứu, không dùng bản cũ cùng tên ở HEAD.

## Bản đồ route

| # | Route | Page | Guard | Đối ứng #product/ | Visual screen | Chi tiết |
|---|---|---|---|---|---|---|
| 1 | `/login` | LoginPage | guest | — | MISSING | [GAP-001](04-GAP_REGISTER.md#gap-001), [GAP-002](04-GAP_REGISTER.md#gap-002), [GAP-003](04-GAP_REGISTER.md#gap-003), [GAP-004](04-GAP_REGISTER.md#gap-004) |
| 2 | `/register` | RegisterPage | guest | — | MISSING | [GAP-001](04-GAP_REGISTER.md#gap-001) |
| 3 | `/oauth/github/callback` | GitHubCallbackPage | public callback/link | — | MISSING | [GAP-002](04-GAP_REGISTER.md#gap-002), [GAP-003](04-GAP_REGISTER.md#gap-003) |
| 4 | `/verify-email` | EmailVerificationPage | public callback/link | — | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| 5 | `/forgot-password` | ForgotPasswordPage | public callback/link | — | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| 6 | `/reset-password` | ResetPasswordPage | public callback/link | — | MISSING | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| 7 | `/invitations/accept` | InvitationAcceptPage | public callback/link | — | MISSING | [GAP-010](04-GAP_REGISTER.md#gap-010) |
| 8 | `/workspaces` | WorkspaceSelectionPage | auth | Switcher trong shell | PARTIAL | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| 9 | `/workspaces/new` | WorkspaceCreatePage | auth | — | MISSING | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| 10 | `/workspaces/:workspaceId/members` | WorkspaceManagementPage | auth | settings → Members | PARTIAL | [GAP-011](04-GAP_REGISTER.md#gap-011), [GAP-012](04-GAP_REGISTER.md#gap-012) |
| 11 | `/workspaces/:workspaceId/settings` | WorkspaceSettingsPage | auth | — | MISSING | [GAP-013](04-GAP_REGISTER.md#gap-013) |
| 12 | `/workspaces/:workspaceId/audit-logs` | WorkspaceAuditLogPage | auth | — | MISSING | [GAP-014](04-GAP_REGISTER.md#gap-014) |
| 13 | `/account` | AccountPage | auth | settings → Preferences | PARTIAL | [GAP-006](04-GAP_REGISTER.md#gap-006), [GAP-007](04-GAP_REGISTER.md#gap-007), [GAP-008](04-GAP_REGISTER.md#gap-008), [GAP-049](04-GAP_REGISTER.md#gap-049) |
| 14 | `/boards` | BoardPage | auth | board selector | PARTIAL | [GAP-009](04-GAP_REGISTER.md#gap-009), [GAP-019](04-GAP_REGISTER.md#gap-019) |
| 15 | `/boards/:boardId` | BoardPage | auth | board, backlog (List), calendar, sprint, task | PARTIAL | [GAP-015](04-GAP_REGISTER.md#gap-015), [GAP-016](04-GAP_REGISTER.md#gap-016), [GAP-018](04-GAP_REGISTER.md#gap-018), [GAP-019](04-GAP_REGISTER.md#gap-019), [GAP-020](04-GAP_REGISTER.md#gap-020), [GAP-021](04-GAP_REGISTER.md#gap-021), [GAP-022](04-GAP_REGISTER.md#gap-022), [GAP-024](04-GAP_REGISTER.md#gap-024), [GAP-027](04-GAP_REGISTER.md#gap-027), [GAP-028](04-GAP_REGISTER.md#gap-028), [GAP-029](04-GAP_REGISTER.md#gap-029), [GAP-030](04-GAP_REGISTER.md#gap-030), [GAP-031](04-GAP_REGISTER.md#gap-031), [GAP-032](04-GAP_REGISTER.md#gap-032), [GAP-033](04-GAP_REGISTER.md#gap-033), [GAP-034](04-GAP_REGISTER.md#gap-034), [GAP-035](04-GAP_REGISTER.md#gap-035), [GAP-036](04-GAP_REGISTER.md#gap-036), [GAP-037](04-GAP_REGISTER.md#gap-037), [GAP-039](04-GAP_REGISTER.md#gap-039), [GAP-040](04-GAP_REGISTER.md#gap-040), [GAP-043](04-GAP_REGISTER.md#gap-043), [GAP-044](04-GAP_REGISTER.md#gap-044), [GAP-045](04-GAP_REGISTER.md#gap-045) |
| 16 | `/boards/:boardId/backlog` | BacklogSprintPage | auth | — | MISSING | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| 17 | `/boards/:boardId/reports` | BoardReportsPage | auth | — | MISSING | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| 18 | `/boards/:boardId/automation` | BoardAutomationPage | auth | — | MISSING | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| 19 | `/workspaces/:workspaceId/repositories` | RepositoryConnectionsPage | auth | settings → Repos | PARTIAL | [GAP-011](04-GAP_REGISTER.md#gap-011), [GAP-038](04-GAP_REGISTER.md#gap-038) |
| 20 | `/workspaces/:workspaceId/webhooks` | WorkspaceWebhookSettingsPage | auth | settings → Channels | PARTIAL | [GAP-011](04-GAP_REGISTER.md#gap-011), [GAP-050](04-GAP_REGISTER.md#gap-050) |
| 21 | `/my-tasks` | MyTasksPage | auth | dashboard → Việc của tôi | PARTIAL | [GAP-017](04-GAP_REGISTER.md#gap-017) |

Wildcard chuyển DEFAULT_AFTER_LOGIN. Hai đường boards cùng BoardPage với initialView list. /boards chọn ngữ cảnh hoặc vào trạng thái rỗng, /boards/:boardId nhận query workspace và task (BoardPage L211–212). Modal, overlay và tab tính ở cấp capability, không đếm thêm route. Guard auth chỉ là lớp ngoài. GuestOnly có redirect nếu đã login. GlobalSearch nổi khi user ở ngoài workspace shell, ChatPanel lazy với khóa user/scope (App). Top bar, nav, profile, đăng xuất, theme, notification và search trong WorkspaceShell/BoardTopBar. Prototype dùng breadcrumb, switcher, sidebar/drawer, command search và history hash (product/shell, routes.ts). Avatar không thay thế trang account.

## Quyền và cách đọc

- U là người dùng đã đăng nhập, M là thành viên workspace bất kỳ kể cả ADMIN và OWNER, A là ADMIN hoặc OWNER, O chỉ OWNER. Guest/link có kiểm tra riêng. Chữ M trong cột effort là kích thước công việc.
- WorkspaceRole chỉ có OWNER/ADMIN/MEMBER. Người tạo PR, người xem, assignee, watcher, người nhận handoff, persona Trưởng nhóm và tài khoản Demo không cấp quyền. M có thể quản lý board theo board-crud-ui. Archived, offline, pending, syncBlocked thu hẹp khả năng ghi (BoardPage L2160,2909–3075).
- workspace-member-management giới hạn invite ADMIN, đổi role, remove và transfer cho O. A có pending/revoke và mời MEMBER. WorkspaceSettingsController và workspace-settings-and-audit-log yêu cầu A cho settings/audit, O khớp owner_id cho delete. ChatWebhookService.requireManager và GitHubRepositoryOnboardingService chặn cả list cho M thông thường. TaskCommentService và TaskDetailModal phân biệt tác giả và moderator.
- Các dòng cùng GAP dùng chung màn, quyền và nguồn. Đọc cùng [đồ thị JSX và API client](evidence/surfaces.md), [HTTP và DTO](evidence/http.md), [spec và lớp integration test](evidence/contracts.md). N là quyết định ngoài mẫu số web, X là mở rộng prototype, GAP-058 là kiểm tra riêng profile. Danh mục phía production dưới đây chỉ gồm web hiện hành.

| Mã | Module · vai và màn | Nghiệp vụ / chuyển trạng thái | Component, dữ liệu, contract | Chiếu sang gap |
|---|---|---|---|---|
| C001 | Identity · Khách · login/register | Login mật khẩu + Turnstile | LoginPage RegisterPage TurnstileField AuthController | [GAP-001](04-GAP_REGISTER.md#gap-001) |
| C002 | Identity · Khách · login/register | Register + checklist mật khẩu + chống enumeration | LoginPage RegisterPage TurnstileField AuthController | [GAP-001](04-GAP_REGISTER.md#gap-001) |
| C003 | Identity · Khách · GitHub | Khám phá provider và authorize | GitHubSignIn GitHubCallbackPage GitHubOAuthController | [GAP-002](04-GAP_REGISTER.md#gap-002) |
| C004 | Identity · Khách · GitHub | Callback và exchange handoff | GitHubSignIn GitHubCallbackPage GitHubOAuthController | [GAP-002](04-GAP_REGISTER.md#gap-002) |
| C005 | Identity · Khách đã qua bước một · login/callback | Challenge TOTP | MfaChallengeForm MfaChallengeController MfaSignInApiIntegrationTest | [GAP-003](04-GAP_REGISTER.md#gap-003) |
| C006 | Identity · Khách đã qua bước một · login/callback | Recovery code một lần | MfaChallengeForm MfaChallengeController MfaSignInApiIntegrationTest | [GAP-003](04-GAP_REGISTER.md#gap-003) |
| C007 | Identity · U · toàn app | Bootstrap me và refresh xoay vòng | AuthProvider App RequireAuth returnTo RefreshTokenRotationPostgresIntegrationTest | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C008 | Identity · U · toàn app | Expired và returnTo an toàn | AuthProvider App RequireAuth returnTo RefreshTokenRotationPostgresIntegrationTest | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C009 | Identity · U · toàn app | Sign out và xóa phiên | AuthProvider App RequireAuth returnTo RefreshTokenRotationPostgresIntegrationTest | [GAP-004](04-GAP_REGISTER.md#gap-004) |
| C010 | Identity · Khách · verify/forgot/reset | Verify email | EmailVerificationPage ResendVerification ForgotPasswordPage ResetPasswordPage AuthController | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C011 | Identity · Khách · verify/forgot/reset | Resend verification | EmailVerificationPage ResendVerification ForgotPasswordPage ResetPasswordPage AuthController | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C012 | Identity · Khách · verify/forgot/reset | Forgot password | EmailVerificationPage ResendVerification ForgotPasswordPage ResetPasswordPage AuthController | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C013 | Identity · Khách · verify/forgot/reset | Reset password | EmailVerificationPage ResendVerification ForgotPasswordPage ResetPasswordPage AuthController | [GAP-005](04-GAP_REGISTER.md#gap-005) |
| C014 | Identity · U · account | Xem profile | AccountPage ConnectedAccounts DeleteAccountDialog GitHubOAuthController | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C015 | Identity · U · account | Link và unlink GitHub | AccountPage ConnectedAccounts DeleteAccountDialog GitHubOAuthController | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C016 | Identity · U · account | Xác nhận xóa tài khoản | AccountPage ConnectedAccounts DeleteAccountDialog GitHubOAuthController | [GAP-006](04-GAP_REGISTER.md#gap-006) |
| C017 | Identity · U · security | Bật TOTP có xác minh | MfaSettingsSection RecoveryCodes BrowserSessionsSection SessionList MfaController BrowserSessionController | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C018 | Identity · U · security | Xem và thay mã dự phòng | MfaSettingsSection RecoveryCodes BrowserSessionsSection SessionList MfaController BrowserSessionController | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C019 | Identity · U · security | Xem phiên và revoke từng phiên | MfaSettingsSection RecoveryCodes BrowserSessionsSection SessionList MfaController BrowserSessionController | [GAP-007](04-GAP_REGISTER.md#gap-007) |
| C020 | Identity · U · Account/MCP | Liệt kê và tạo PAT | PersonalAccessTokenSection PersonalAccessTokenController | [GAP-008](04-GAP_REGISTER.md#gap-008) |
| C021 | Identity · U · Account/MCP | Copy snippet một lần và revoke | PersonalAccessTokenSection PersonalAccessTokenController | [GAP-008](04-GAP_REGISTER.md#gap-008) |
| C022 | Workspace · U/M · workspaces/new/boards | Chọn và tìm workspace | WorkspaceSelectionPage WorkspaceCreatePage BoardPage CreateBoardModal WorkspaceController BoardController | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C023 | Workspace · U/M · workspaces/new/boards | Tạo workspace | WorkspaceSelectionPage WorkspaceCreatePage BoardPage CreateBoardModal WorkspaceController BoardController | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C024 | Workspace · U/M · workspaces/new/boards | Chọn board theo workspace | WorkspaceSelectionPage WorkspaceCreatePage BoardPage CreateBoardModal WorkspaceController BoardController | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C025 | Workspace · U/M · workspaces/new/boards | Tạo board và khởi tạo cột | WorkspaceSelectionPage WorkspaceCreatePage BoardPage CreateBoardModal WorkspaceController BoardController | [GAP-009](04-GAP_REGISTER.md#gap-009) |
| C027 | Workspace · Người nhận · invitations/accept | Accept sau xác thực | InvitationAcceptPage WorkspaceController preview acceptInvitation | [GAP-010](04-GAP_REGISTER.md#gap-010) |
| C028 | Workspace · M/A/O · settings | Tách quyền xem tích hợp | WorkspaceRole WorkspaceManagementPage ChatWebhookService.requireManager GitHubRepositoryOnboardingService | [GAP-011](04-GAP_REGISTER.md#gap-011) |
| C029 | Workspace · M/A/O · settings | Ngữ cảnh ADMIN trung gian | WorkspaceRole WorkspaceManagementPage ChatWebhookService.requireManager GitHubRepositoryOnboardingService | [GAP-011](04-GAP_REGISTER.md#gap-011) |
| C030 | Workspace · M đọc, A/O mời, O quản trị · members | Roster và tìm kiếm | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C031 | Workspace · M đọc, A/O mời, O quản trị · members | Mời theo email và role | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C032 | Workspace · M đọc, A/O mời, O quản trị · members | Xem và revoke lời mời | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C033 | Workspace · M đọc, A/O mời, O quản trị · members | Promote và demote | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C034 | Workspace · M đọc, A/O mời, O quản trị · members | Remove | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C035 | Workspace · M đọc, A/O mời, O quản trị · members | Transfer ownership | WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest | [GAP-012](04-GAP_REGISTER.md#gap-012) |
| C036 | Workspace · A/O · settings | Đổi tên và board mặc định | WorkspaceSettingsPage WorkspaceSettingsController WorkspaceSettingsAndAuditApiH2IntegrationTest | [GAP-013](04-GAP_REGISTER.md#gap-013) |
| C037 | Workspace · A/O · settings | Xóa workspace chỉ O | WorkspaceSettingsPage WorkspaceSettingsController WorkspaceSettingsAndAuditApiH2IntegrationTest | [GAP-013](04-GAP_REGISTER.md#gap-013) |
| C038 | Workspace · A/O · audit-logs | Lọc và xem audit | WorkspaceAuditLogPage WorkspaceAuditController | [GAP-014](04-GAP_REGISTER.md#gap-014) |
| C039 | Workspace · A/O · audit-logs | Export audit CSV/JSON | WorkspaceAuditLogPage WorkspaceAuditController | [GAP-014](04-GAP_REGISTER.md#gap-014) |
| C040 | Shell · M · toàn app | Search workspace | GlobalSearch WorkspaceShell BoardTopBar BoardPage TaskDiscoveryController | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C041 | Shell · M · toàn app | Deep link từ ngoài | GlobalSearch WorkspaceShell BoardTopBar BoardPage TaskDiscoveryController | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C042 | Shell · M · toàn app | Mở detail rồi Back/Forward giữ ngữ cảnh | GlobalSearch WorkspaceShell BoardTopBar BoardPage TaskDiscoveryController | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C043 | Shell · M · toàn app | Mở và đóng drawer di động | GlobalSearch WorkspaceShell BoardTopBar BoardPage TaskDiscoveryController | [GAP-015](04-GAP_REGISTER.md#gap-015) |
| C044 | Shell · M · board | Focus bộ lọc và chống IME | I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C045 | Shell · M · board | 1–4 đổi view | I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C046 | Shell · M · board | Trợ giúp và phím tạo | I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C047 | Shell · M · board | VI/EN và lưu lựa chọn | I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C048 | Shell · M · board | Theme và lưu lựa chọn | I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal | [GAP-016](04-GAP_REGISTER.md#gap-016) |
| C049 | Productivity · U · my-tasks | Việc của tôi | MyTasksPage listMyTasks TaskDiscoveryController | [GAP-017](04-GAP_REGISTER.md#gap-017) |
| C050 | Productivity · U · my-tasks | Lọc, sắp xếp và phân trang liên board | MyTasksPage listMyTasks TaskDiscoveryController | [GAP-017](04-GAP_REGISTER.md#gap-017) |
| C051 | Productivity · M · insights | Progress và chuỗi ngày | BoardProgress BoardInsightsPanel BoardAnalyticsController | [GAP-018](04-GAP_REGISTER.md#gap-018) |
| C052 | Productivity · M · insights | Feed phân trang | BoardProgress BoardInsightsPanel BoardAnalyticsController | [GAP-018](04-GAP_REGISTER.md#gap-018) |
| C053 | Board · M · board settings/column | Sửa tên/mô tả board | BoardSettingsModal ColumnModal BoardController ColumnController | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C054 | Board · M · board settings/column | CRUD cột và status category | BoardSettingsModal ColumnModal BoardController ColumnController | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C055 | Board · M · board settings/column | Reorder cột | BoardSettingsModal ColumnModal BoardController ColumnController | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C056 | Board · M · board settings/column | WIP mềm | BoardSettingsModal ColumnModal BoardController ColumnController | [GAP-019](04-GAP_REGISTER.md#gap-019) |
| C057 | Board · M · settings và archive | Archive/restore board | BoardSettingsModal BoardPage BoardController | [GAP-020](04-GAP_REGISTER.md#gap-020) |
| C058 | Board · M · settings và archive | Delete board có xác nhận | BoardSettingsModal BoardPage BoardController | [GAP-020](04-GAP_REGISTER.md#gap-020) |
| C059 | Board · M/A · filter/list | Bộ lọc chung | BoardPage FilterPresetsBar BoardListView BoardFilterPresetController | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C060 | Board · M/A · filter/list | Sắp xếp List | BoardPage FilterPresetsBar BoardListView BoardFilterPresetController | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C061 | Board · M/A · filter/list | Preset lưu, áp dụng, xóa | BoardPage FilterPresetsBar BoardListView BoardFilterPresetController | [GAP-021](04-GAP_REGISTER.md#gap-021) |
| C062 | Board · M · List | Preview hàng | BoardTaskPreview BulkActionToolbar BoardBulkActionController | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C063 | Board · M · List | Chọn nhiều | BoardTaskPreview BulkActionToolbar BoardBulkActionController | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C064 | Board · M · List | Bulk move/assign/priority/archive | BoardTaskPreview BulkActionToolbar BoardBulkActionController | [GAP-022](04-GAP_REGISTER.md#gap-022) |
| C065 | Board · M · backlog/sprints | Rank backlog | BacklogSprintPage BacklogController SprintController | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C066 | Board · M · backlog/sprints | Tạo/sửa sprint | BacklogSprintPage BacklogController SprintController | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C067 | Board · M · backlog/sprints | Phân bổ và loại việc | BacklogSprintPage BacklogController SprintController | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C068 | Board · M · backlog/sprints | Start | BacklogSprintPage BacklogController SprintController | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C069 | Board · M · backlog/sprints | Complete và chuyển việc dở | BacklogSprintPage BacklogController SprintController | [GAP-023](04-GAP_REGISTER.md#gap-023) |
| C070 | Board · M · lịch | Calendar tháng/tuần và ngày đông | BoardTimelineView BoardCalendarView BoardScheduleController TaskController | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C071 | Board · M · lịch | Timeline | BoardTimelineView BoardCalendarView BoardScheduleController TaskController | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C072 | Board · M · lịch | Sửa schedule trên Timeline | BoardTimelineView BoardCalendarView BoardScheduleController TaskController | [GAP-024](04-GAP_REGISTER.md#gap-024) |
| C073 | Board · M · reports | Cycle time | BoardReportsPage ReportCharts BoardReportsController | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C074 | Board · M · reports | Lead time | BoardReportsPage ReportCharts BoardReportsController | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C075 | Board · M · reports | CFD | BoardReportsPage ReportCharts BoardReportsController | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C076 | Board · M · reports | Burndown | BoardReportsPage ReportCharts BoardReportsController | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C077 | Board · M · reports | Workload theo ngưỡng | BoardReportsPage ReportCharts BoardReportsController | [GAP-025](04-GAP_REGISTER.md#gap-025) |
| C078 | Board · M đọc, A sửa · automation | Rule CRUD và toggle | BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C079 | Board · M đọc, A sửa · automation | Lịch sử thực thi | BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C080 | Board · M đọc, A sửa · automation | Quản lý template | BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C081 | Board · M đọc, A sửa · automation | Tạo task từ template | BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C082 | Board · M đọc, A sửa · automation | Recurring CRUD | BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController | [GAP-026](04-GAP_REGISTER.md#gap-026) |
| C083 | Board · M đọc/nhập, A định nghĩa · fields | Schema custom fields | BoardCustomFieldsModal TaskCustomFieldsSection BoardCustomFieldController | [GAP-027](04-GAP_REGISTER.md#gap-027) |
| C084 | Board · M đọc/nhập, A định nghĩa · fields | Giá trị trên task | BoardCustomFieldsModal TaskCustomFieldsSection BoardCustomFieldController | [GAP-027](04-GAP_REGISTER.md#gap-027) |
| C085 | Board · M · export | Export CSV/PDF | BoardExportMenu BoardExportController | [GAP-028](04-GAP_REGISTER.md#gap-028) |
| C086 | Task · M · create/detail | Tạo theo cột | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C087 | Task · M · create/detail | Sửa title | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C088 | Task · M · create/detail | Sửa description và preview | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C089 | Task · M · create/detail | Tìm/gán hoặc gỡ assignee | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C090 | Task · M · create/detail | Chọn priority | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C091 | Task · M · create/detail | Sửa start/due | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C092 | Task · M · create/detail | Mở từ thân thẻ | CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController | [GAP-029](04-GAP_REGISTER.md#gap-029) |
| C093 | Task · M · board và detail | Kéo pointer chuyển cột khi không lọc | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C094 | Task · M · board và detail | Kéo touch khi không lọc | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C095 | Task · M · board và detail | Kéo bằng phím và Esc khi không lọc | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C096 | Task · M · board và detail | Sắp thứ tự và khóa kéo khi lọc/chưa tải đủ | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C097 | Task · M · board và detail | Undo sau ghi | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C098 | Task · M · board và detail | Conflict và remote delete | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C099 | Task · M · board và detail | Board reconnect/reconcile | BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal | [GAP-030](04-GAP_REGISTER.md#gap-030) |
| C100 | Task · M · archive/detail | Archive | ArchivedCardsDrawer TaskDetailModal TaskController | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C101 | Task · M · archive/detail | Duyệt và restore | ArchivedCardsDrawer TaskDetailModal TaskController | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C102 | Task · M · archive/detail | Xóa vĩnh viễn | ArchivedCardsDrawer TaskDetailModal TaskController | [GAP-031](04-GAP_REGISTER.md#gap-031) |
| C103 | Task · M · labels | Catalog label | BoardLabelsModal TaskLabelPicker BoardLabelController | [GAP-032](04-GAP_REGISTER.md#gap-032) |
| C104 | Task · M · labels | Gán và gỡ nhiều label | BoardLabelsModal TaskLabelPicker BoardLabelController | [GAP-032](04-GAP_REGISTER.md#gap-032) |
| C105 | Task · M · estimation và links | Issue type và story points | TaskDependenciesSection TaskLinkController patchTaskEstimation TaskResponse | [GAP-033](04-GAP_REGISTER.md#gap-033) |
| C106 | Task · M · estimation và links | Blocks/blocked by và điều hướng | TaskDependenciesSection TaskLinkController patchTaskEstimation TaskResponse | [GAP-033](04-GAP_REGISTER.md#gap-033) |
| C107 | Task · M, tác giả, A · discussion | Đọc và gửi comment | TaskDetailModal TaskCommentService CommentReactionsBar TaskCommentReactionController | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C108 | Task · M, tác giả, A · discussion | Mention có metadata | TaskDetailModal TaskCommentService CommentReactionsBar TaskCommentReactionController | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C109 | Task · M, tác giả, A · discussion | Sửa/xóa theo quyền | TaskDetailModal TaskCommentService CommentReactionsBar TaskCommentReactionController | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C110 | Task · M, tác giả, A · discussion | Reaction | TaskDetailModal TaskCommentService CommentReactionsBar TaskCommentReactionController | [GAP-034](04-GAP_REGISTER.md#gap-034) |
| C111 | Task · M · checklist/watch | Tick và progress checklist | TaskChecklistSection TaskChecklistController TaskWatcherController | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C112 | Task · M · checklist/watch | CRUD và reorder item | TaskChecklistSection TaskChecklistController TaskWatcherController | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C113 | Task · M · checklist/watch | Xem và bật/tắt watch | TaskChecklistSection TaskChecklistController TaskWatcherController | [GAP-035](04-GAP_REGISTER.md#gap-035) |
| C114 | Task · M · file | Upload có quota | TaskAttachmentsSection TaskAttachmentController uploadTaskAttachment | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C115 | Task · M · file | Danh sách, preview và download | TaskAttachmentsSection TaskAttachmentController uploadTaskAttachment | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C116 | Task · M · file | Xóa attachment | TaskAttachmentsSection TaskAttachmentController uploadTaskAttachment | [GAP-036](04-GAP_REGISTER.md#gap-036) |
| C117 | Task · M · history/presence | Task activity | TaskActivityHistorySection BoardPresenceBar BoardPresenceController BoardAnalyticsController useBoardSync | [GAP-037](04-GAP_REGISTER.md#gap-037) |
| C118 | Task · M · history/presence | Presence board | TaskActivityHistorySection BoardPresenceBar BoardPresenceController BoardAnalyticsController useBoardSync | [GAP-037](04-GAP_REGISTER.md#gap-037) |
| C119 | GitCI · A · repositories | Danh sách và đăng ký kho | RepositoryConnectionsPage SecretPanel GitHubRepositoryOnboardingController | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C120 | GitCI · A · repositories | Rotate | RepositoryConnectionsPage SecretPanel GitHubRepositoryOnboardingController | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C121 | GitCI · A · repositories | Secret panel và hướng dẫn | RepositoryConnectionsPage SecretPanel GitHubRepositoryOnboardingController | [GAP-038](04-GAP_REGISTER.md#gap-038) |
| C122 | GitCI · M · task Git/PR | Badge và tương quan task | TaskGitBadges TaskGitActivitySection TaskPullRequestPanel GitCiReadController TaskPullRequestController | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C123 | GitCI · M · task Git/PR | Danh sách commit và branch | TaskGitBadges TaskGitActivitySection TaskPullRequestPanel GitCiReadController TaskPullRequestController | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C124 | GitCI · M · task Git/PR | PR page và review | TaskGitBadges TaskGitActivitySection TaskPullRequestPanel GitCiReadController TaskPullRequestController | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C125 | GitCI · M · task Git/PR | CI run và check/log link | TaskGitBadges TaskGitActivitySection TaskPullRequestPanel GitCiReadController TaskPullRequestController | [GAP-039](04-GAP_REGISTER.md#gap-039) |
| C126 | GitCI · M · task Git | Duyệt cluster | CiFailureClustersPanel CiFailureClusterController | [GAP-040](04-GAP_REGISTER.md#gap-040) |
| C127 | GitCI · M · task Git | Yêu cầu phân cụm | CiFailureClustersPanel CiFailureClusterController | [GAP-040](04-GAP_REGISTER.md#gap-040) |
| C132 | AI · M · detail | Tạo summary | TaskSummarySection TaskSummaryController | [GAP-043](04-GAP_REGISTER.md#gap-043) |
| C133 | AI · M · detail | Sửa và bỏ bản tóm tắt | TaskSummarySection TaskSummaryController | [GAP-043](04-GAP_REGISTER.md#gap-043) |
| C134 | AI · M · tạo board | Sinh draft | AiBoardDraftModal BoardDraftController createBoardFromDraft | [GAP-044](04-GAP_REGISTER.md#gap-044) |
| C135 | AI · M · tạo board | Duyệt và tạo board | AiBoardDraftModal BoardDraftController createBoardFromDraft | [GAP-044](04-GAP_REGISTER.md#gap-044) |
| C136 | AI · M · task/triage | Request fix và lý do rỗng | TaskAiFixSection aiFixCommand.ts SuggestedFixController AiChecklistController | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C137 | AI · M · task/triage | Xem diff khi có | TaskAiFixSection aiFixCommand.ts SuggestedFixController AiChecklistController | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C138 | AI · M · task/triage | Copy Markdown và MCP | TaskAiFixSection aiFixCommand.ts SuggestedFixController AiChecklistController | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C139 | AI · M · task/triage | Sinh checklist và thêm có xác nhận | TaskAiFixSection aiFixCommand.ts SuggestedFixController AiChecklistController | [GAP-045](04-GAP_REGISTER.md#gap-045) |
| C140 | AI · M · overlay chat | Mở chat và stream | App ChatPanel MessageList MarkdownRenderer ChatInput TaskProposalCard ChatGatewayController | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C141 | AI · M · overlay chat | Hỏi đáp dự án | App ChatPanel MessageList MarkdownRenderer ChatInput TaskProposalCard ChatGatewayController | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C142 | AI · M · overlay chat | Breakdown và duyệt tạo task | App ChatPanel MessageList MarkdownRenderer ChatInput TaskProposalCard ChatGatewayController | [GAP-046](04-GAP_REGISTER.md#gap-046) |
| C143 | Notifications · U · bell/inbox | Mở bell và đánh dấu đọc | NotificationBell NotificationDropdown NotificationItem NotificationController useNotificationSync | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C144 | Notifications · U · bell/inbox | Mark all và unread count | NotificationBell NotificationDropdown NotificationItem NotificationController useNotificationSync | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C145 | Notifications · U · bell/inbox | Danh sách phân trang | NotificationBell NotificationDropdown NotificationItem NotificationController useNotificationSync | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C146 | Notifications · U · bell/inbox | Realtime và hồi phục | NotificationBell NotificationDropdown NotificationItem NotificationController useNotificationSync | [GAP-047](04-GAP_REGISTER.md#gap-047) |
| C149 | Notifications · U · preferences/mute | In-app và email theo category | NotificationSettingsSection NotificationMuteMenu NotificationPreferences NotificationSettingsController | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C150 | Notifications · U · preferences/mute | Digest time/zone và preview | NotificationSettingsSection NotificationMuteMenu NotificationPreferences NotificationSettingsController | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C151 | Notifications · U · preferences/mute | Mute task | NotificationSettingsSection NotificationMuteMenu NotificationPreferences NotificationSettingsController | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C152 | Notifications · U · preferences/mute | Mute board | NotificationSettingsSection NotificationMuteMenu NotificationPreferences NotificationSettingsController | [GAP-049](04-GAP_REGISTER.md#gap-049) |
| C153 | Notifications · A · webhooks | Tạo đích Slack/Discord/Teams | WorkspaceWebhookSettingsPage ChatWebhookController ChatWebhookService | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C154 | Notifications · A · webhooks | Chỉnh event và enabled | WorkspaceWebhookSettingsPage ChatWebhookController ChatWebhookService | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C155 | Notifications · A · webhooks | Xóa đích | WorkspaceWebhookSettingsPage ChatWebhookController ChatWebhookService | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C156 | Notifications · A · webhooks | Test lỗi rồi thử lại | WorkspaceWebhookSettingsPage ChatWebhookController ChatWebhookService | [GAP-050](04-GAP_REGISTER.md#gap-050) |
| C160 | Shell · M · List/detail | Hit area, contrast và focus qua lớp phủ | BoardListView TaskDetailModal PageBoundary | [GAP-053](04-GAP_REGISTER.md#gap-053) |
| C161 | Shell · U · lỗi liên màn | Chờ/rỗng/retry | PageBoundary problemDetail.ts retryDelay.ts UiPrimitives | [GAP-054](04-GAP_REGISTER.md#gap-054) |
| C162 | Shell · U · lỗi liên màn | Field errors và rate limit | PageBoundary problemDetail.ts retryDelay.ts UiPrimitives | [GAP-054](04-GAP_REGISTER.md#gap-054) |
| C163 | Shell · U · lỗi liên màn | Fallback lỗi route và quyền | PageBoundary problemDetail.ts retryDelay.ts UiPrimitives | [GAP-054](04-GAP_REGISTER.md#gap-054) |


## Hợp đồng phải giữ

| Biên | Ý nghĩa khi migrate |
|---|---|
| AuthProvider, SecurityConfig, BrowserSessionsApiIntegrationTest, MfaSignInApiIntegrationTest | me/refresh phải theo family, không mở session khi mới challenge. Reuse/revoke khác logout chủ động. Protected redirect bỏ hash nhạy cảm. Các form login, register, resend, forgot dùng Turnstile. Không đưa token vào ảnh, URL quay về hoặc telemetry. |
| TaskResponse, TaskController, TaskDependenciesConcurrencyPostgresIntegrationTest | UUID khác taskKey. columnId, position, statusCategory, assigneeId, labels[], issueType, storyPoints, blockedByCount, checklistCompleted/Total, attachmentCount, sprintId, backlogRank, startDate/dueDate, archived và version đến từ server. Kiểm tra ETag cho mutation có If-Match. Rank khác position. |
| useBoardSync, boardMutation, boardPresence | /topic/boards/{boardId} và /topic/boards/{boardId}/presence, snapshot sau reconnect, phân biệt event tự ghi và remote. BoardPage cập nhật riêng comments, checklist, attachment, Git, links, insights, schedule, archive và presence. UndoToast chỉ cho SINGLE_MOVE, SINGLE_ARCHIVE, BULK_MOVE, BULK_ARCHIVE. |
| GitCiReadApiAndRealtimeIntegrationTest, GitPrOpenedEvent, GitPrMergedEvent, GitCommitLinkedEvent, TaskGitActivityChangedEvent | Liên kết commit/PR với task và thay đổi board theo rule từ backend, không suy ra owner. Check head theo prId. Không bật merge/checkout từ UI. |
| CiFailureDetectedEvent, CiFailureRecordedEvent, CiFailureSummarizedEvent, CiTaskFailedEvent, RiskDeadlineFlaggedEvent | Đây là event domain, không phải topic UI tự đăng ký. Risk đánh giá deadline nền. Dữ liệu run/summary có thể đến lệch nhịp. Xem SuggestedFixApiIntegrationTest, DeadlineRiskPostgresIntegrationTest. |
| ChatGatewayController, useChatWebSocket | /app/chat, /app/chat/cancel → /user/queue/chat riêng. TaskProposalCard gọi createTask sau xác nhận. Không tự ghi khi stream trả lời. |
| TaskAssignedEvent, TaskCommentedEvent, TaskWatcherSubscribedEvent, useNotificationSync | /user/queue/notifications, list và unread-count riêng. NotificationResponse có id, eventId, workspaceId, referenceId, type, title/content, isRead, timestamps. Không có sẵn full task/PR. |
| Error model | problemDetail.ts, retryDelay.ts, PageBoundary, api-error-codes. Dùng code, fieldErrors, retryAfter, AbortSignal và lỗi an toàn. Không đưa exception, raw log, secret vào toast. |

## Diễn giải tài liệu

Đối chiếu PRODUCT_SPEC §§5–8 (phạm vi, non-goals, NFR), ARCHITECTURE §§2–6,9–10 (module, event, API, ownership), IMPLEMENTATION_PLAN §§2,4–5 (kế hoạch và gate). Ưu tiên source khi plan và code khác nhau. Đã rà tiêu đề yêu cầu của 32 spec chính và 21 delta đang mở, kiểm tra sâu các quyền và transition nêu trên. Không lấy trạng thái checkbox làm bằng chứng live.

| Change chưa archive | Đã tick | Đối chiếu |
|---|---|---|
| devflow-redesign-c | 9/9 | WorkspaceShell, BoardPage, AccountPage và các overlay hiện hành |
| t-077 | 9/10 | I18nProvider, useBoardShortcuts, presence, reaction có code. Mục mở 4.4 là PR/Trello |
| t-080 | 17/17 | budget/reducer summary, cluster signature/vector và fallback. Không tạo màn log thô |
| t-081 | 16/16 | TaskBreakdownController, schema và feedback retry nội bộ, routing theo feature |
| t-082 | 19/19 | ProjectQueryController và chat intent, grounding, chống prompt injection. Không cấp quyền mới |
| m-003 | 23/23 | mobile PKCE, profile/session, invite preview, push/DND và mute. Không mặc định SPA expose |
| t-085 | 0/47 | planning split, 5 service/5 DB, không thay baseline monolith |
