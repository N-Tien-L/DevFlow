# DevFlow · Danh mục prototype

**[Mở bản review](http://127.0.0.1:4180/#product/dashboard)** · [Hướng dẫn](PRODUCT_PROTOTYPE.md) · [Đối chiếu từng GAP](audit/12-DUPLICATION_REVIEW.md)

Đối chiếu ngày 22/12/2026 trước khi hợp nhất giao diện. Nhánh prototype `a20a597` cộng đợt 1, production `origin/develop@91d6d5c`. Bảng ghi quyết định xử lý, xem [kết quả sau tích hợp](audit/11-BATCH_1_5_REVIEW.md) để biết phần đã kiểm tra.

> **Chuyển tiếp (2026-12-22):** Trạng thái chuẩn liên tục của toàn sản phẩm (screens, capabilities, interactions, decisions, gaps, bằng chứng và kiểm tra lỗi thời) đã chuyển sang **[DevFlow Product Registry](../product-registry/README.md)** (JSON canonical tại `docs/product-registry/data/`, Markdown sinh từ JSON, script `query.mjs`/`validate.mjs`/`check-stale.mjs`). Tài liệu này được giữ làm bản đối chiếu lịch sử của nhánh prototype — không xóa lịch sử; khi cần trạng thái hiện tại hoặc quyết định reuse/new, tra Registry trước. Các mục ở đây có thể chậm hơn Registry.

## Dùng đúng nguồn

- Review tương tác tại `#product`. [Gallery](http://127.0.0.1:4180/#board) giữ mẫu đơn lẻ và các phương án so sánh. Không đếm một màn lần hai chỉ vì có hash riêng.
- [Quyết định thiết kế C](../design-review/README.md#L14) giữ minh họa đăng nhập của B và sidebar A. [Wireframes](../wireframes/README.md) là lịch sử chỉ có ở nhánh prototype trong hai mốc này. Cột ảnh là tham chiếu hình, không xác nhận interaction.
- So sánh hai bản `frontend/src/App.tsx` bằng `git show <ref>:frontend/src/App.tsx`. Dùng trang và thành phần thật trên develop khi migration. [frontend/demo](../../frontend/demo/README.md) chạy SPA với API giả lập, không đủ để xác nhận auth. Trạng thái MFA và sessions trên develop phải kiểm tra thêm trong BrowserSessionsSection, MfaSettingsSection và MfaChallengeForm.
- Xem [hợp đồng](audit/evidence/contracts.md), [inventory](audit/02-PRODUCTION_CAPABILITY_INVENTORY.md) và [kế hoạch migration](FRONTEND_MIGRATION_PLAN.md). Mọi interaction trong bảng là mock cục bộ hoặc chưa có. Không route nào ở đây chứng minh đã tích hợp server, permission hay realtime.
- Trước khi mở việc, tra đường dẫn, component, trạng thái, quyết định cũ và bằng chứng runtime. Giữ nguyên (PRESERVE), tái dùng (REUSE), khôi phục (RESTORE), đồng bộ (ALIGN), hợp nhất (MERGE), mở rộng (EXTEND) hoặc hoãn (DEFER). Chỉ dùng NEW khi đã loại trừ các nguồn hiện hữu và có yêu cầu sản phẩm.

## 21 route và một fallback

Đường dẫn rút gọn ở cột prototype có tiền tố `#product/`. J là hành trình đã chạy trong [đợt 1](audit/10-BATCH_1_REVIEW.md). Các hàng không có J mô tả source và [kiểm tra chọn lọc](audit/09-UI_INTERACTION_REAUDIT.md), không suy ra đã test toàn bộ. Một số link yêu cầu mở từ Demo hoặc chọn workspace trước.

| Route develop | Component | Hình lịch sử | Prototype | Tương tác và bằng chứng | Xử lý | Khác biệt hoặc điều cần giữ |
|---|---|---|---|---|---|---|
| `/login` | `LoginPage` | [login](../wireframes/devflow-wireframe-preview/shots-v2/login.jpg) | [login](http://127.0.0.1:4180/#product/login) | auth/EmailForm · J02 | RESTORE | Khôi phục minh họa của B theo phương án C, giữ form và challenge |
| `/register` | `RegisterPage` | [register](../wireframes/devflow-wireframe-preview/shots-v2/register.jpg) | [register](http://127.0.0.1:4180/#product/register) | auth/EmailForm · J01 | RESTORE | Cùng AuthLayout, giữ phản hồi trung tính |
| `/oauth/github/callback` | `GitHubCallbackPage` | [github-callback](../wireframes/devflow-wireframe-preview/shots-v2/github-callback.jpg) | [oauth/github/callback](http://127.0.0.1:4180/#product/oauth/github/callback) | auth/index · J03 | ALIGN | Mô phỏng exchange, không nhận mã thật |
| `/verify-email` | `EmailVerificationPage` | [verify-email-no-token](../wireframes/devflow-wireframe-preview/shots-v2/verify-email-no-token.jpg) | [verify-email](http://127.0.0.1:4180/#product/verify-email) | auth/ · J01 | ALIGN | Thử link lỗi và resend trong mô phỏng |
| `/forgot-password` | `ForgotPasswordPage` | [forgot-password](../wireframes/devflow-wireframe-preview/shots-v2/forgot-password.jpg) | [forgot-password](http://127.0.0.1:4180/#product/forgot-password) | auth/PasswordFlow · J06 | ALIGN | Giữ phản hồi chống dò tài khoản |
| `/reset-password` | `ResetPasswordPage` | [reset-password-no-token](../wireframes/devflow-wireframe-preview/shots-v2/reset-password-no-token.jpg) | [reset-password](http://127.0.0.1:4180/#product/reset-password) | auth/PasswordFlow · J06 | ALIGN | Dùng link mẫu, giữ trường hợp hết hạn |
| `/invitations/accept` | `InvitationAcceptPage` | [invitation-no-token](../wireframes/devflow-wireframe-preview/shots-v2/invitation-no-token.jpg) | [invitations/accept](http://127.0.0.1:4180/#product/invitations/accept) | onboarding/Invitation · J08–09 | PRESERVE | Giữ bước đăng nhập rồi quay về lời mời |
| `/workspaces` | `WorkspaceSelectionPage` | [workspaces](../wireframes/devflow-wireframe-preview/shots-v2/workspaces.jpg) | [workspaces](http://127.0.0.1:4180/#product/workspaces) | onboarding/Workspaces · J02 | PRESERVE | Chọn workspace trước board |
| `/workspaces/new` | `WorkspaceCreatePage` | [workspace-new](../wireframes/devflow-wireframe-preview/shots-v2/workspace-new.jpg) | [workspaces/new](http://127.0.0.1:4180/#product/workspaces/new) | onboarding/Workspaces · J07 | PRESERVE | Tạo trên dữ liệu phiên |
| `/workspaces/:workspaceId/members` | `WorkspaceManagementPage` | [workspace-members](../wireframes/devflow-wireframe-preview/shots-v2/workspace-members.jpg) | [settings](http://127.0.0.1:4180/#product/settings) | WorkspaceSettings · Members | EXTEND | Có mời và đổi vai, thiếu transfer và ADMIN đầy đủ |
| `/workspaces/:workspaceId/settings` | `WorkspaceSettingsPage` | — | [settings](http://127.0.0.1:4180/#product/settings) | WorkspaceSettings · thiếu quản trị chung | REUSE | Ghép rename, default board, delete từ trang thật |
| `/workspaces/:workspaceId/audit-logs` | `WorkspaceAuditLogPage` | — | — | Chưa có màn tương đương | REUSE | Dùng trang audit log đã implement, giữ quyền export |
| `/account` | `AccountPage` | [account](../wireframes/devflow-wireframe-preview/shots-v2/account.jpg) | [account](http://127.0.0.1:4180/#product/account) | account/ · J11–15 | ALIGN | Giữ GitHub, MFA, session, PAT và xóa có xác minh |
| `/boards` | `BoardPage` | [create-board-modal](../wireframes/devflow-wireframe-preview/shots-v2/create-board-modal.jpg) | [boards](http://127.0.0.1:4180/#product/boards) | onboarding/Boards · J02, J07 | MERGE | Danh sách chọn board trong prototype khác BoardPage List |
| `/boards/:boardId` | `BoardPage` | [board-kanban](../wireframes/devflow-wireframe-preview/shots-v2/board-kanban.jpg) | [board](http://127.0.0.1:4180/#product/board) | Board, identity/FirstBoard · J07 | MERGE | Dùng chung Kanban, giữ List mặc định khi migrate |
| `/boards/:boardId/backlog` | `BacklogSprintPage` | [backlog](../wireframes/devflow-wireframe-preview/shots-v2/backlog.jpg) | [backlog](http://127.0.0.1:4180/#product/backlog) | TableSection, SprintReview | EXTEND | Bảng danh sách, chưa vận hành sprint |
| `/boards/:boardId/reports` | `BoardReportsPage` | [reports](../wireframes/devflow-wireframe-preview/shots-v2/reports.jpg) | — | DashboardChart không thay thế Reports | REUSE | Giữ biểu đồ và điều kiện của trang thật |
| `/boards/:boardId/automation` | `BoardAutomationPage` | [automation](../wireframes/devflow-wireframe-preview/shots-v2/automation.jpg) | — | Chưa có trình quản lý quy tắc | REUSE | Dùng trang automation đã có |
| `/workspaces/:workspaceId/repositories` | `RepositoryConnectionsPage` | [repositories](../wireframes/devflow-wireframe-preview/shots-v2/repositories.jpg) | [settings](http://127.0.0.1:4180/#product/settings) | WorkspaceSettings · Repositories | EXTEND | Đã có kết nối mẫu, còn secret và phục hồi |
| `/workspaces/:workspaceId/webhooks` | `WorkspaceWebhookSettingsPage` | — | [settings](http://127.0.0.1:4180/#product/settings) | WorkspaceSettings · Channels | EXTEND | Đã có thử gửi, thiếu CRUD đích và loại sự kiện |
| `/my-tasks` | `MyTasksPage` | [my-tasks](../wireframes/devflow-wireframe-preview/shots-v2/my-tasks.jpg) | [dashboard](http://127.0.0.1:4180/#product/dashboard) | DashboardViews · widget | EXTEND | Thêm phân trang và lọc đa board từ trang thật |
| `*` | `Navigate` | — | [dashboard](http://127.0.0.1:4180/#product/dashboard) | routes.parseRoute · fallback | ALIGN | Demo về Dashboard, production về /workspaces |

## Các trạng thái không tương ứng 1–1 với URL

- `mfa` ở prototype là bước login (J04–05). Phiên hết hạn và quay lại task dùng J10, J16. Không đề xuất thêm route production.
- `first-board` là đích tạm sau khi tạo bảng. So sánh với `board`, không thêm loại board thứ hai. `calendar`, `sprint`, `backlog` và `…/task/T-201` chia sẻ nghiệp vụ board.
- Dashboard, triage, notifications và settings gom nhiều thành phần của shell và detail. Tách đề xuất sở hữu lỗi, metric, trạng thái chưa đọc khỏi hợp đồng thực theo [07](audit/07-BACKEND_AND_SPEC_DEPENDENCIES.md). Demo, persona và reset không phải quyền production.
