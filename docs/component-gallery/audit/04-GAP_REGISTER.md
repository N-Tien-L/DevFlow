# 04 · Gap register

> **Ảnh chụp trước đợt 1.** Tra [quyết định hiện tại theo GAP](12-DUPLICATION_REVIEW.md) và [registry](../PROTOTYPE_REGISTRY.md) trước khi giao việc. Các trạng thái và checkbox bên dưới được giữ để đối chiếu lịch sử.

57 nhóm sản phẩm và một gate demo độc lập. Xem quyền, đường dẫn và lớp dữ liệu trong [PRODUCTION CAPABILITY INVENTORY](02-PRODUCTION_CAPABILITY_INVENTORY.md). Tên prototype rút gọn theo src/, src/product/, src/sections/ hoặc tests/. Mỗi mục dùng symbol chính xác để tra trong baseline đã ghim. Dòng “Hiện trạng” nêu cả phần thiếu hoặc sai. Đối chiếu từng hành vi trong [COVERAGE MATRIX](03-COVERAGE_MATRIX.md) và log ở [runtime](evidence/runtime.md). Độ tin cậy mô tả bằng chứng gap, không xác nhận hệ thống thật chạy đúng.

<a id="gap-001"></a>
### GAP-001 · P0 · Đăng nhập và đăng ký an toàn

**Identity · Khách · login/register** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Đăng nhập và đăng ký an toàn.
- **Hiện trạng** — Đi thẳng vào dữ liệu mẫu, login rơi về dashboard. **Hệ quả** — Không thể duyệt cửa vào, dễ lộ trạng thái tài khoản.
- **Production** — `LoginPage RegisterPage TurnstileField AuthController`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Tách guest shell. Thử challenge hỏng, email trùng cho phản hồi trung tính, 429 đếm lùi, đăng nhập hợp lệ chuyển đúng đích.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe) + source.

<a id="gap-002"></a>
### GAP-002 · P0 · Đăng nhập OAuth và quay về an toàn

**Identity · Khách · GitHub** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Đăng nhập OAuth và quay về an toàn.
- **Hiện trạng** — GitHub chỉ có ở kết nối repo, thiếu callback. **Hệ quả** — Nhầm kết nối kho với danh tính.
- **Production** — `GitHubSignIn GitHubCallbackPage GitHubOAuthController`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Dựng nút theo provider, callback hủy/hết hạn và exchange một lần. Provider tắt không có đường vào, từ chối vẫn về login.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-003"></a>
### GAP-003 · P0 · Chặn truy cập cho tới khi hoàn tất MFA

**Identity · Khách đã qua bước một · login/callback** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Chặn truy cập cho tới khi hoàn tất MFA.
- **Hiện trạng** — Thiếu challenge ở cả hai phương thức. **Hệ quả** — Có thể thiết kế sai thời điểm tạo phiên.
- **Production** — `MfaChallengeForm MfaChallengeController MfaSignInApiIntegrationTest`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Mô phỏng TOTP và mã dự phòng. Sai, hết hạn, dùng lại hoặc hết lượt đều không mở app. Thành công mới trở về đích.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-004"></a>
### GAP-004 · P0 · Giữ phiên, kết thúc và quay lại đúng ngữ cảnh

**Identity · U · toàn app** · L · FRONTEND_INTEGRATION · MISSING

- **Kỳ vọng** — Giữ phiên, kết thúc và quay lại đúng ngữ cảnh.
- **Hiện trạng** — Reset seed và hash cục bộ, không có logout hay expiry. **Hệ quả** — Mất deep link hoặc để lại dữ liệu của người trước.
- **Production** — `AuthProvider App RequireAuth returnTo RefreshTokenRotationPostgresIntegrationTest`. **Prototype** — `product/index.tsx routes.ts`.
- **Xử lý và nghiệm thu** — Dựng pending refresh, expiry, logout. Thử URL ngoài và fragment nhạy cảm bị loại, URL task nội bộ phục hồi, đổi user xóa cache và subscription.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-009"></a>
### GAP-009 · P0 · Vào workspace và board đầu tiên

**Workspace · U/M · workspaces/new/boards** · L · PROTOTYPE_UI · PARTIAL / MISSING

- **Kỳ vọng** — Vào workspace và board đầu tiên.
- **Hiện trạng** — Ba scope cố định, bảng trống chỉ dẫn về Platform. **Hệ quả** — Người dùng mới không thể bắt đầu.
- **Production** — `WorkspaceSelectionPage WorkspaceCreatePage BoardPage CreateBoardModal WorkspaceController BoardController`. **Prototype** — `product/index.tsx contract.ts`.
- **Xử lý và nghiệm thu** — Dựng picker tìm workspace, tạo workspace rồi board và seed cột từ rỗng. Tên trùng giữ form, đổi scope không rò dữ liệu.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe, keyboard-search-settings) + source.

<a id="gap-010"></a>
### GAP-010 · P0 · Nhận và duyệt lời mời

**Workspace · Người nhận · invitations/accept** · M · PROTOTYPE_UI · MISSING / NOT_APPLICABLE

- **Kỳ vọng** — Nhận và duyệt lời mời.
- **Hiện trạng** — Chỉ mô phỏng bên gửi. **Hệ quả** — Thành viên không thể gia nhập.
- **Production** — `InvitationAcceptPage WorkspaceController preview acceptInvitation`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Dựng accept sau login, sai tài khoản, expired/revoked, nhận đúng một lần vào workspace, bỏ dữ liệu nhạy cảm khỏi URL.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-011"></a>
### GAP-011 · P0 · Áp đúng quyền đọc và ghi từng vai

**Workspace · M/A/O · settings** · L · FRONTEND_INTEGRATION · INCONSISTENT / MISSING

- **Kỳ vọng** — Áp đúng quyền đọc và ghi từng vai.
- **Hiện trạng** — Chỉ Owner/Member. Member thấy tên repo và kênh read-only, không có nhánh Admin. **Hệ quả** — Thiết kế có thể làm lộ cấu hình quản trị.
- **Production** — `WorkspaceRole WorkspaceManagementPage ChatWebhookService.requireManager GitHubRepositoryOnboardingService`. **Prototype** — `WorkspaceSettings.tsx Demo.tsx · probe`.
- **Xử lý và nghiệm thu** — Dựng ba fixture role. M chỉ đọc roster và cài đặt riêng, không tải repo/kênh. A quản lý tích hợp và mời MEMBER, không nâng quyền. O có quyền owner. Hạ quyền đóng panel cũ.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe, keyboard-search-settings) + source.

<a id="gap-019"></a>
### GAP-019 · P0 · Quản lý cấu trúc board

**Board · M · board settings/column** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý cấu trúc board.
- **Hiện trạng** — Cột đóng sẵn, không có CRUD, reorder hoặc WIP. **Hệ quả** — Không thể tổ chức quy trình thực tế.
- **Production** — `BoardSettingsModal ColumnModal BoardController ColumnController`. **Prototype** — `Board.tsx gallery.tsx`.
- **Xử lý và nghiệm thu** — Dựng sửa board, thêm sửa xóa và kéo cột, category và WIP mềm. Vượt ngưỡng cảnh báo vẫn cho di chuyển, lỗi xóa không mất task.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (planning) + source.

<a id="gap-023"></a>
### GAP-023 · P0 · Xếp hạng và điều hành sprint

**Board · M · backlog/sprints** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Xếp hạng và điều hành sprint.
- **Hiện trạng** — Backlog là List, Sprint chỉ biểu diễn khoảng thời gian mẫu. **Hệ quả** — Mất planning và close sprint.
- **Production** — `BacklogSprintPage BacklogController SprintController`. **Prototype** — `TableSection.tsx SprintReview.tsx`.
- **Xử lý và nghiệm thu** — Bổ sung route độc lập. Kéo rank, sửa planned, add/remove, start chặn hai active, complete chọn backlog hoặc sprint kế, lịch sử completed và refresh khi conflict.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (extra, planning) + source.

<a id="gap-029"></a>
### GAP-029 · P0 · Tạo và chỉnh sửa đầy đủ task

**Task · M · create/detail** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Tạo và chỉnh sửa đầy đủ task.
- **Hiện trạng** — Create chỉ title 100, gán sẵn người/cột/priority. Edit 160 trong khi production 255. Assignee/start chỉ đọc, mô tả mẫu. **Hệ quả** — Không giao được việc hoặc nhập tiêu đề hợp lệ.
- **Production** — `CreateTaskModal TaskDetailModal boardValidation.ts TaskResponse TaskController`. **Prototype** — `Board.tsx L158–189 TaskDetail.tsx L227–260 · probe`.
- **Xử lý và nghiệm thu** — Bổ sung chọn cột, gán/tắt gán, priority kể cả URGENT, mô tả Markdown và start/due. Thử tiêu đề 255/256, ngày đảo, giữ draft và confirm bỏ sửa.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe, planning) + source.

<a id="gap-030"></a>
### GAP-030 · P0 · Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời

**Task · M · board và detail** · L · FRONTEND_INTEGRATION · INCONSISTENT / MISSING

- **Kỳ vọng** — Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời.
- **Hiện trạng** — Lọc còn một thẻ vẫn kéo được từ review sang progress. Thiếu khóa khi lọc, tải chưa đủ cột, version, undo và reconcile. **Hệ quả** — Ghi đè người khác hoặc báo thành công sai.
- **Production** — `BoardPage L2948 UndoToast useBoardSync boardMutation TaskController TaskDetailModal`. **Prototype** — `components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx · planning và filtered drag`.
- **Xử lý và nghiệm thu** — Khóa kéo khi có filter hoặc cột chưa tải đủ, mở sau clear/load. Mô phỏng If-Match/version cũ, conflict giữ draft, tải lại hoặc bỏ, remote delete khóa lưu. Reconnect nạp snapshot và loại event lặp. Kiểm tra undo move/archive đơn và bulk.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (planning, touch, keyboard-reduced-motion) + source.

<a id="gap-041"></a>
### GAP-041 · P0 · Phân biệt attribution với trách nhiệm xử lý

**GitCI · M · incident** · M · BACKEND_REQUIRED · PROTOTYPE_ONLY

- **Kỳ vọng** — Git actor và assignee không tạo quyền nhận ca. Không lưu handoff ngoài hợp đồng.
- **Hiện trạng** — Claim, help, handoff, nhận/từ chối và lịch sử là state local tách assignee. Chưa có owner entity/API. **Hệ quả** — Hai người có thể tin mình đã nhận cùng lỗi.
- **Production** — `TaskGitActivityResponse TaskGitCiSummary GitPrOpenedEvent CiFailureDetectedEvent`. **Prototype** — `FailureOwner.tsx failure.ts FAILURE_OWNERSHIP.md · morning`.
- **Xử lý và nghiệm thu** — Tách nhãn mô phỏng và ẩn hành động trong bản tích hợp. Nếu duyệt ticket mới, thử hai người nhận đồng thời, giữ owner cũ đến accept, không đổi task assignee.
- **Backend** — Cần backend nếu thành chức năng thật. **OpenSpec** — SPEC_REQUIRED cho ownership, không cần để cách ly demo.
- **Xác minh** — Cao · Playwright một phần (morning, ownership) + source.

<a id="gap-042"></a>
### GAP-042 · P0 · Phân biệt bằng chứng provider với mô phỏng run

**GitCI · M · triage** · M · PRODUCT_DECISION · PROTOTYPE_ONLY

- **Kỳ vọng** — Chỉ coi run và check do provider xác nhận là bằng chứng.
- **Hiện trạng** — Log STOMP chi tiết, thời gian và gửi fix/chạy lại/CI đạt do fixture và Demo điều khiển. **Hệ quả** — Có thể hiểu đã gửi code hoặc đã có bằng chứng thật.
- **Production** — `GitCiReadController TaskPullRequestController TaskGitCiSummary GitHubWebhookController`. **Prototype** — `PipelineEvidence.tsx Runs.tsx FailureOwner.tsx · morning`.
- **Xử lý và nghiệm thu** — Gắn nguồn và attempt, giữ demo sandbox riêng. Production chỉ hiển thị check/status/link có thật, không tạo run hay chuyển đạt tại client. Thử pending, log thiếu và webhook muộn.
- **Backend** — Không cần nếu giới hạn ở dữ liệu có thật, cần API nếu mở rộng. **OpenSpec** — SPEC_REQUIRED nếu thay hợp đồng hoặc thêm trạng thái lưu.
- **Xác minh** — Cao · Playwright một phần (morning) + source.

<a id="gap-046"></a>
### GAP-046 · P0 · Hỏi đáp dự án và breakdown qua chat

**AI · M · overlay chat** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Hỏi đáp dự án và breakdown qua chat.
- **Hiện trạng** — Không có overlay ngoài Triage. **Hệ quả** — Mất entry point AI xuyên ứng dụng.
- **Production** — `App ChatPanel MessageList MarkdownRenderer ChatInput TaskProposalCard ChatGatewayController`. **Prototype** — `product/index.tsx shell`.
- **Xử lý và nghiệm thu** — Dựng chat theo scope, stream/cancel/retry, Q&A có grounding, proposal chỉnh được. Chỉ create khi đồng ý, từ chối không ghi. Đổi workspace ngắt stream cũ.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-051"></a>
### GAP-051 · P0 · Đặt đúng phạm vi số liệu và hàng đợi

**Productivity · M · dashboard và triage** · M · PRODUCT_DECISION · PROTOTYPE_ONLY

- **Kỳ vọng** — Bộ đếm và drill-down cùng phạm vi, không suy ra lời mời review từ reviewer.
- **Hiện trạng** — Hôm nay, team feed, PR chờ tôi, CI và tổng sprint dựa trên seed và danh sách gán cứng. **Hệ quả** — Quyết định sai khi thiếu trang hoặc provider lỗi.
- **Production** — `MyTasksPage BoardAnalyticsController GitCiReadController TaskPullRequestController`. **Prototype** — `DashboardViews.tsx L65–79,161,208 Runs.tsx L13–21`.
- **Xử lý và nghiệm thu** — Chốt phạm vi board đã tải, công thức và độ mới. Khi thiếu nguồn hiển thị chưa đủ dữ liệu, drill-down khớp tập đếm, không xưng toàn workspace hoặc chờ tôi nếu thiếu căn cứ.
- **Backend** — Không cần nếu giới hạn ở dữ liệu có thật, cần API nếu mở rộng. **OpenSpec** — SPEC_REQUIRED nếu thay hợp đồng hoặc thêm trạng thái lưu.
- **Xác minh** — Cao · Playwright một phần (extra, morning) + source.

<a id="gap-005"></a>
### GAP-005 · P1 · Xác minh email và khôi phục mật khẩu

**Identity · Khách · verify/forgot/reset** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Xác minh email và khôi phục mật khẩu.
- **Hiện trạng** — Không có trang xử lý liên kết. **Hệ quả** — Tài khoản mới hoặc quên mật khẩu bị kẹt.
- **Production** — `EmailVerificationPage ResendVerification ForgotPasswordPage ResetPasswordPage AuthController`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Dựng link hợp lệ, dùng lại, hết hạn, resend/forgot có Turnstile và cooldown. Reset thành công về login, lỗi giữ form an toàn.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-006"></a>
### GAP-006 · P1 · Quản lý hồ sơ và phương thức đăng nhập

**Identity · U · account** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý hồ sơ và phương thức đăng nhập.
- **Hiện trạng** — Chỉ có tùy chọn thông báo cá nhân. **Hệ quả** — Người dùng mất kiểm soát tài khoản.
- **Production** — `AccountPage ConnectedAccounts DeleteAccountDialog GitHubOAuthController`. **Prototype** — `WorkspaceSettings.tsx`.
- **Xử lý và nghiệm thu** — Thêm lối Account, xem profile, liên kết và ngắt GitHub có reauth, chặn mất phương thức cuối, xóa có xác nhận và xử lý ràng buộc owner.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe) + source.

<a id="gap-007"></a>
### GAP-007 · P1 · Thiết lập MFA và thu hồi phiên

**Identity · U · security** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Thiết lập MFA và thu hồi phiên.
- **Hiện trạng** — Không có khu bảo mật. **Hệ quả** — Không thể ứng phó mất thiết bị.
- **Production** — `MfaSettingsSection RecoveryCodes BrowserSessionsSection SessionList MfaController BrowserSessionController`. **Prototype** — `WorkspaceSettings.tsx`.
- **Xử lý và nghiệm thu** — Dựng xác minh lại bằng mật khẩu/GitHub, confirm enrollment, thay bộ mã chỉ xem một lần, cursor phiên, revoke phiên hiện tại quay login, phiên khác biến khỏi danh sách.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-008"></a>
### GAP-008 · P1 · Quản lý PAT cho MCP

**Identity · U · Account/MCP** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý PAT cho MCP.
- **Hiện trạng** — Chỉ có copy lệnh truy vấn mẫu. **Hệ quả** — Không thể thiết lập hoặc ngắt quyền MCP.
- **Production** — `PersonalAccessTokenSection PersonalAccessTokenController`. **Prototype** — `Triage.tsx`.
- **Xử lý và nghiệm thu** — Dựng create theo tên, copy token và snippet giả một lần, list không lộ bí mật, hủy và xác nhận revoke có lỗi thử lại.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-012"></a>
### GAP-012 · P1 · Quản lý đầy đủ vòng đời thành viên

**Workspace · M đọc, A/O mời, O quản trị · members** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Quản lý đầy đủ vòng đời thành viên.
- **Hiện trạng** — 4 người cố định, email chọn sẵn, đổi role và thu hồi cục bộ. Thiếu chuyển chủ và loại người. **Hệ quả** — Không thể bàn giao an toàn.
- **Production** — `WorkspaceManagementPage WorkspaceController WorkspaceInvitationAndTransferAuditIntegrationTest`. **Prototype** — `WorkspaceSettings.tsx Members`.
- **Xử lý và nghiệm thu** — Bổ sung tìm/phân trang, email và role hợp lệ, duplicate/expired, xác nhận revoke/remove/transfer, bảo toàn một owner và nạp lại quyền.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (settings-actions và confirm) + source.

<a id="gap-013"></a>
### GAP-013 · P1 · Cấu hình và xóa workspace có kiểm soát

**Workspace · A/O · settings** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Cấu hình và xóa workspace có kiểm soát.
- **Hiện trạng** — Bốn tab không có tên và board mặc định hoặc xóa. **Hệ quả** — Sai điểm vào mặc định, thiếu đường xóa.
- **Production** — `WorkspaceSettingsPage WorkspaceSettingsController WorkspaceSettingsAndAuditApiH2IntegrationTest`. **Prototype** — `WorkspaceSettings.tsx scopes`.
- **Xử lý và nghiệm thu** — Thêm form tên/default board và trạng thái chưa lưu, O nhập đúng tên mới xóa, erasure unavailable ở lại và thử lại, thành công ra picker.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-014"></a>
### GAP-014 · P1 · Điều tra và xuất nhật ký

**Workspace · A/O · audit-logs** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Điều tra và xuất nhật ký.
- **Hiện trạng** — Không có trang audit. Feed không phải nhật ký bảo mật. **Hệ quả** — Quản trị mất khả năng truy dấu.
- **Production** — `WorkspaceAuditLogPage WorkspaceAuditController`. **Prototype** — `routes.ts`.
- **Xử lý và nghiệm thu** — Dựng phân trang lọc nguồn AUTH/BOARD, action, actor, thời gian. CSV và JSON theo filter, không export page, có busy/limit/403.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-015"></a>
### GAP-015 · P1 · Tìm task qua workspace và mở sâu từ mọi trang

**Shell · M · toàn app** · L · FRONTEND_INTEGRATION · PARTIAL

- **Kỳ vọng** — Tìm task qua workspace và mở sâu từ mọi trang.
- **Hiện trạng** — Ctrl K và hash chỉ cho fixture, không mang workspace, board ID và query task thật. **Hệ quả** — Link từ bên ngoài có thể mở nhầm board.
- **Production** — `GlobalSearch WorkspaceShell BoardTopBar BoardPage TaskDiscoveryController`. **Prototype** — `product/routes.ts product/index.tsx shell · deep-links`.
- **Xử lý và nghiệm thu** — Giữ /boards/:boardId?task=… và ?workspace=…, map UUID với taskKey, hủy query cũ khi đổi scope. Back giữ lọc và focus, archived/404 có lối về.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (deep-links, touch, morning) + source.

<a id="gap-016"></a>
### GAP-016 · P1 · Bảo toàn shortcut, theme và ngôn ngữ

**Shell · M · board** · M · PROTOTYPE_INTERACTION · INCONSISTENT / PARTIAL

- **Kỳ vọng** — Bảo toàn shortcut, theme và ngôn ngữ.
- **Hiện trạng** — Từ Kanban phím 3 mở Sprint thay Timeline, sau phím 2 không chuyển tiếp bằng 3. Reload từ EN/dark trở lại VI/dark (App.tsx L414). **Hệ quả** — Phím quen thuộc dẫn sai chức năng.
- **Production** — `I18nProvider ThemeToggle useBoardShortcuts KeyboardShortcutsHelpModal`. **Prototype** — `Board.tsx product/index.tsx · keyboard`.
- **Xử lý và nghiệm thu** — Đưa 3 về Timeline, 4 Calendar, tách điều hướng Sprint, thử N và / khi IME, kiểm tra giữ locale/theme sau tải lại và chuỗi lỗi dài.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (keyboard-reduced-motion, keyboard-search-settings, reload) + source.

<a id="gap-017"></a>
### GAP-017 · P1 · Xem việc được giao trên nhiều board

**Productivity · U · my-tasks** · M · PROTOTYPE_UI · PARTIAL / MISSING

- **Kỳ vọng** — Xem việc được giao trên nhiều board.
- **Hiện trạng** — Lọc theo initials mẫu, bỏ done, hạn so với ngày cố định. **Hệ quả** — Bỏ sót việc và đánh giá sai tải.
- **Production** — `MyTasksPage listMyTasks TaskDiscoveryController`. **Prototype** — `DashboardViews.tsx · L65–79`.
- **Xử lý và nghiệm thu** — Giữ My Tasks có workspace, priority, status, due range, sort, page và link board. Hai board, overdue, done và không được giao cho đúng kết quả.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe) + source.

<a id="gap-018"></a>
### GAP-018 · P1 · Đọc tiến độ và lịch sử board

**Productivity · M · insights** · M · FRONTEND_INTEGRATION · PARTIAL

- **Kỳ vọng** — Đọc tiến độ và lịch sử board.
- **Hiện trạng** — Đếm mảng hiện có, feed tĩnh, không có cửa sổ dữ liệu và tải thêm. **Hệ quả** — Số liệu cục bộ dễ bị hiểu là toàn board.
- **Production** — `BoardProgress BoardInsightsPanel BoardAnalyticsController`. **Prototype** — `DashboardViews.tsx DashboardChart.tsx`.
- **Xử lý và nghiệm thu** — Dùng progress theo cửa sổ, activity phân trang, hiện phạm vi và thời điểm, thiếu một nguồn không biến thành 0, drill-down đúng task.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-020"></a>
### GAP-020 · P1 · Quản lý vòng đời board

**Board · M · settings và archive** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý vòng đời board.
- **Hiện trạng** — Không có board archive, restore, delete. **Hệ quả** — Có thể cho sửa board đã khóa.
- **Production** — `BoardSettingsModal BoardPage BoardController`. **Prototype** — `Board.tsx`.
- **Xử lý và nghiệm thu** — Dựng archived read-only, restore chỉ đổi cờ, delete yêu cầu tên chính xác, khi xóa chọn đích còn quyền.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-021"></a>
### GAP-021 · P1 · Dùng cùng điều kiện lọc và preset

**Board · M/A · filter/list** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Dùng cùng điều kiện lọc và preset.
- **Hiện trạng** — Ô tìm riêng, có sort và ẩn cột nhưng thiếu predicate chung, type và point. **Hệ quả** — Kết quả khác khi đổi view.
- **Production** — `BoardPage FilterPresetsBar BoardListView BoardFilterPresetController`. **Prototype** — `Board.tsx TableSection.tsx`.
- **Xử lý và nghiệm thu** — Đồng bộ text, assignee, priority, label, due, type, blocked và sort key/title/column/priority/assignee/type/points/due. M preset cá nhân, A thêm/xóa preset board. STOMP giữ sort.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (extra, planning) + source.

<a id="gap-022"></a>
### GAP-022 · P1 · Preview và thực hiện thao tác hàng loạt

**Board · M · List** · M · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Preview và thực hiện thao tác hàng loạt.
- **Hiện trạng** — Chọn dòng và bỏ chọn, không có toolbar thực thi hoặc preview tương đương. **Hệ quả** — Không thể xử lý danh sách lớn.
- **Production** — `BoardTaskPreview BulkActionToolbar BoardBulkActionController`. **Prototype** — `TableSection.tsx · extra`.
- **Xử lý và nghiệm thu** — Thêm preview, chọn theo trang, move/assign/priority/archive, xác nhận phạm vi, xử lý lỗi từng kết quả và giữ chọn hợp lệ.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (extra) + source.

<a id="gap-024"></a>
### GAP-024 · P1 · Điều chỉnh lịch theo khoảng ngày

**Board · M · lịch** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Điều chỉnh lịch theo khoảng ngày.
- **Hiện trạng** — Lịch hạn tháng và thanh khoảng sprint, thiếu zoom/editor và mode đầy đủ. **Hệ quả** — Khó cập nhật lịch ngoài sprint mẫu.
- **Production** — `BoardTimelineView BoardCalendarView BoardScheduleController TaskController`. **Prototype** — `KiboCalendar.tsx SprintReview.tsx`.
- **Xử lý và nghiệm thu** — Giữ tháng và danh sách mobile, thêm tuần và điều hướng theo production, zoom Timeline, chỉnh start/due hợp lệ, xử lý overflow ngày và task không hạn.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (planning, sprint-view) + source.

<a id="gap-025"></a>
### GAP-025 · P1 · Phân tích hiệu suất và tải

**Board · M · reports** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Phân tích hiệu suất và tải.
- **Hiện trạng** — Chỉ có đếm sprint và phân công. **Hệ quả** — Không thể báo cáo theo bộ lọc và ngưỡng.
- **Production** — `BoardReportsPage ReportCharts BoardReportsController`. **Prototype** — `DashboardViews.tsx`.
- **Xử lý và nghiệm thu** — Dựng từng chart theo range/sprint, chỉnh ngưỡng task/point, empty và lỗi tải lại giữ bộ lọc.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe) + source.

<a id="gap-026"></a>
### GAP-026 · P1 · Quản trị quy tắc, mẫu và lịch lặp

**Board · M đọc, A sửa · automation** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản trị quy tắc, mẫu và lịch lặp.
- **Hiện trạng** — Không có automation hoặc tạo từ mẫu. **Hệ quả** — Mất tác vụ lặp và khả năng kiểm tra rule.
- **Production** — `BoardAutomationPage BoardAutomationController BoardTaskTemplateController BoardRecurringTaskController`. **Prototype** — `routes.ts Board.tsx`.
- **Xử lý và nghiệm thu** — Dựng CRUD/toggle rule và execution log, mẫu built-in và custom, recurring cadence bật/tắt. M tạo task từ mẫu nhưng không sửa định nghĩa.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (probe) + source.

<a id="gap-027"></a>
### GAP-027 · P1 · Dùng custom fields đúng kiểu

**Board · M đọc/nhập, A định nghĩa · fields** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Dùng custom fields đúng kiểu.
- **Hiện trạng** — Không có định nghĩa hoặc giá trị. **Hệ quả** — Mất dữ liệu riêng của team.
- **Production** — `BoardCustomFieldsModal TaskCustomFieldsSection BoardCustomFieldController`. **Prototype** — `TaskDetail.tsx`.
- **Xử lý và nghiệm thu** — Dựng TEXT NUMBER SELECT DATE, A thêm/sửa/xóa field, M cập nhật giá trị, reject sai kiểu và field vừa mất.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-028"></a>
### GAP-028 · P1 · Xuất board theo phạm vi

**Board · M · export** · S · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Xuất board theo phạm vi.
- **Hiện trạng** — Không có export. **Hệ quả** — Không thể lấy báo cáo ngoại tuyến.
- **Production** — `BoardExportMenu BoardExportController`. **Prototype** — `TableSection.tsx`.
- **Xử lý và nghiệm thu** — Thêm CSV/PDF, lựa chọn include archived, trạng thái busy, lỗi giới hạn và retry không tải trùng.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-031"></a>
### GAP-031 · P1 · Lưu trữ, phục hồi và xóa task

**Task · M · archive/detail** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Lưu trữ, phục hồi và xóa task.
- **Hiện trạng** — Có thông báo task đã lưu trữ nhưng không thao tác lifecycle. **Hệ quả** — Không thể dọn hoặc tìm lại task.
- **Production** — `ArchivedCardsDrawer TaskDetailModal TaskController`. **Prototype** — `Inbox.tsx product/index.tsx`.
- **Xử lý và nghiệm thu** — Thêm archive, drawer paging, restore, delete có xác nhận, kiểm tra deep link đã xóa và archive không còn trong active.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (recovery) + source.

<a id="gap-032"></a>
### GAP-032 · P1 · Quản lý và gán nhiều nhãn

**Task · M · labels** · M · PROTOTYPE_INTERACTION · MISSING

- **Kỳ vọng** — Quản lý và gán nhiều nhãn.
- **Hiện trạng** — Tag fixture lọc được, không quản lý catalog. **Hệ quả** — Không thể phân loại như hiện tại.
- **Production** — `BoardLabelsModal TaskLabelPicker BoardLabelController`. **Prototype** — `TableSection.tsx fixtures.ts`.
- **Xử lý và nghiệm thu** — Thêm CRUD tên/màu, attach/detach idempotent, tên trùng hoặc 429 giữ dữ liệu, board archive chặn ghi.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-033"></a>
### GAP-033 · P1 · Quản lý loại việc, ước lượng và phụ thuộc

**Task · M · estimation và links** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý loại việc, ước lượng và phụ thuộc.
- **Hiện trạng** — Thiếu type, points và đồ thị chặn. **Hệ quả** — Lập kế hoạch không biết blocker.
- **Production** — `TaskDependenciesSection TaskLinkController patchTaskEstimation TaskResponse`. **Prototype** — `TaskDetail.tsx`.
- **Xử lý và nghiệm thu** — Hiện issue type, point và blocked count. Thêm/gỡ hai chiều, mở task liên quan, từ chối self/cycle và cập nhật badge.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-034"></a>
### GAP-034 · P1 · Bảo toàn vòng đời bình luận và reaction

**Task · M, tác giả, A · discussion** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Bảo toàn vòng đời bình luận và reaction.
- **Hiện trạng** — Có reply và reaction mẫu, giới hạn 1.500 thay vì 5.000 ký tự (L335 và TaskDetailModal L1678), thiếu paging, edit, moderation và mention picker. **Hệ quả** — Thiếu thông báo đúng đích và kiểm soát nội dung.
- **Production** — `TaskDetailModal TaskCommentService CommentReactionsBar TaskCommentReactionController`. **Prototype** — `TaskDetail.tsx CommentReactions.tsx`.
- **Xử lý và nghiệm thu** — Thử 5.000 và 5.001 ký tự, dựng mention theo workspace, phân trang, gửi lỗi giữ draft, tác giả sửa/xóa, A xóa nhưng không sửa của người khác, phản ứng thêm bỏ đúng count, thử edit conflict.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (reply) + source.

<a id="gap-035"></a>
### GAP-035 · P1 · Checklist thủ công và theo dõi

**Task · M · checklist/watch** · M · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Checklist thủ công và theo dõi.
- **Hiện trạng** — Tick tiêu chí demo hoặc mục AI, thiếu biên tập danh sách và watcher. **Hệ quả** — Không thể quản lý tiến độ độc lập AI.
- **Production** — `TaskChecklistSection TaskChecklistController TaskWatcherController`. **Prototype** — `TaskDetail.tsx suggestions.ts · morning`.
- **Xử lý và nghiệm thu** — Dựng add/edit/reorder/remove/toggle và badge, thử mục 51, subscribe/unsubscribe chính mình và hiển thị danh sách.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (morning) + source.

<a id="gap-036"></a>
### GAP-036 · P1 · Quản lý tệp an toàn

**Task · M · file** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Quản lý tệp an toàn.
- **Hiện trạng** — Không có file panel. **Hệ quả** — Mất tài liệu gắn task.
- **Production** — `TaskAttachmentsSection TaskAttachmentController uploadTaskAttachment`. **Prototype** — `TaskDetail.tsx`.
- **Xử lý và nghiệm thu** — Dựng chọn/kéo tệp, quota/type, presign → upload → confirm, retry khi URL hết hạn, preview tải xuống và xác nhận xóa, không giữ URL tạm.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-037"></a>
### GAP-037 · P1 · Lịch sử thay đổi và người đang xem

**Task · M · history/presence** · M · FRONTEND_INTEGRATION · PARTIAL / MISSING

- **Kỳ vọng** — Lịch sử thay đổi và người đang xem.
- **Hiện trạng** — Online cố định, lịch sử CI không phải activity của task. **Hệ quả** — Dễ hiểu sai ai đang làm việc.
- **Production** — `TaskActivityHistorySection BoardPresenceBar BoardPresenceController BoardAnalyticsController useBoardSync`. **Prototype** — `Board.tsx TaskDetail.tsx`.
- **Xử lý và nghiệm thu** — Dựng lịch sử theo trang, presence snapshot và event vào/rời, mất kết nối đánh dấu cũ, đổi board bỏ người cũ.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-038"></a>
### GAP-038 · P1 · Kết nối kho và bàn giao secret một lần

**GitCI · A · repositories** · M · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Kết nối kho và bàn giao secret một lần.
- **Hiện trạng** — Kho/board chọn sẵn, sau connect hoặc rotate chỉ báo trạng thái. **Hệ quả** — Không hoàn tất cấu hình webhook ở GitHub.
- **Production** — `RepositoryConnectionsPage SecretPanel GitHubRepositoryOnboardingController`. **Prototype** — `WorkspaceSettings.tsx Repositories · settings-actions`.
- **Xử lý và nghiệm thu** — Chọn board cùng workspace, nhập repo hợp lệ, lỗi trùng, show/copy URL và secret giả một lần, xoay có xác nhận và hướng dẫn cập nhật, quay lại không lộ.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (settings-actions (gallery)) + source.

<a id="gap-039"></a>
### GAP-039 · P1 · Đọc đúng bằng chứng Git và CI theo task

**GitCI · M · task Git/PR** · L · FRONTEND_INTEGRATION · PARTIAL / MISSING

- **Kỳ vọng** — Đọc đúng bằng chứng Git và CI theo task.
- **Hiện trạng** — Vài PR/branch/run cố định, thiếu lịch sử commit, reviewer/check chi tiết theo head và stale. **Hệ quả** — Chọn nhầm attempt hoặc nhầm trạng thái duyệt.
- **Production** — `TaskGitBadges TaskGitActivitySection TaskPullRequestPanel GitCiReadController TaskPullRequestController`. **Prototype** — `TaskDetail.tsx Runs.tsx PipelineEvidence.tsx`.
- **Xử lý và nghiệm thu** — Map task-summaries theo batch, activity và PR page, check theo prId. Thử nhiều PR, head mới, provider down, stale, không liên kết, URL không tin cậy.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-040"></a>
### GAP-040 · P1 · Phân cụm lỗi theo repository

**GitCI · M · task Git** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Phân cụm lỗi theo repository.
- **Hiện trạng** — Chỉ lọc failed/passed, không có cluster. **Hệ quả** — Không phát hiện các lỗi lặp.
- **Production** — `CiFailureClustersPanel CiFailureClusterController`. **Prototype** — `Runs.tsx`.
- **Xử lý và nghiệm thu** — Thêm browse theo repository, phân trang, submit failure, hiển thị phương pháp và fallback, chặn sai scope.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-043"></a>
### GAP-043 · P1 · Tóm tắt task từ thread và Git

**AI · M · detail** · M · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Tóm tắt task từ thread và Git.
- **Hiện trạng** — Chỉ có phân tích CI, không có summary riêng. **Hệ quả** — Không thể bắt kịp thảo luận dài.
- **Production** — `TaskSummarySection TaskSummaryController`. **Prototype** — `TaskDetail.tsx Triage.tsx`.
- **Xử lý và nghiệm thu** — Dựng generate/retry, no-input, Git thiếu, chỉnh overview và thêm/bỏ mục cục bộ, discard không ghi task.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-044"></a>
### GAP-044 · P1 · Đề xuất board và xác nhận lưu

**AI · M · tạo board** · L · PROTOTYPE_UI · MISSING

- **Kỳ vọng** — Đề xuất board và xác nhận lưu.
- **Hiện trạng** — Không có AI draft. **Hệ quả** — Mất luồng khởi tạo có trợ giúp.
- **Production** — `AiBoardDraftModal BoardDraftController createBoardFromDraft`. **Prototype** — `Board.tsx routes.ts`.
- **Xử lý và nghiệm thu** — Dựng prompt, sửa và bỏ draft, lỗi schema/timeout, chỉ tạo từ draft sau xác nhận và mở board đúng scope.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-045"></a>
### GAP-045 · P1 · Suggested fix và checklist đúng attempt

**AI · M · task/triage** · L · PROTOTYPE_INTERACTION · PARTIAL

- **Kỳ vọng** — Suggested fix và checklist đúng attempt.
- **Hiện trạng** — Có timeout, diff và chọn item. Dữ liệu gắn incident mẫu, chưa phân biệt summary unavailable/expired, lỗi ghi từng mục. **Hệ quả** — Áp dụng nhầm hoặc thêm trùng checklist.
- **Production** — `TaskAiFixSection aiFixCommand.ts SuggestedFixController AiChecklistController`. **Prototype** — `Triage.tsx suggestions.ts · morning`.
- **Xử lý và nghiệm thu** — Chọn task/attempt, hiển thị missing/denied/expired và retry theo code, diff null không tạo diff, copy Markdown/MCP theo UUID, checklist đề xuất độc lập và xác nhận ghi từng item, retry chỉ mục lỗi.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (morning) + source.

<a id="gap-047"></a>
### GAP-047 · P1 · Đồng bộ inbox của chính user

**Notifications · U · bell/inbox** · M · FRONTEND_INTEGRATION · PARTIAL

- **Kỳ vọng** — Đồng bộ inbox của chính user.
- **Hiện trạng** — Badge đọc được, search local, không có tải thêm và reconcile hàng đợi thật. **Hệ quả** — Có thể mất hoặc đếm đôi thông báo.
- **Production** — `NotificationBell NotificationDropdown NotificationItem NotificationController useNotificationSync`. **Prototype** — `Inbox.tsx notices.ts · morning, recovery`.
- **Xử lý và nghiệm thu** — Dựng load more, retry mark lỗi, unread authoritative, reconnect không trùng eventId. Link referenceId cũ/khác workspace có fallback an toàn.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (morning, recovery) + source.

<a id="gap-048"></a>
### GAP-048 · P1 · Chỉ cung cấp hành động lưu được

**Notifications · U · inbox** · S · PRODUCT_DECISION · PROTOTYPE_ONLY

- **Kỳ vọng** — Server hỗ trợ chuyển sang đã đọc, chưa có chiều ngược hoặc thông báo checklist tương ứng.
- **Hiện trạng** — Đánh dấu chưa đọc đảo cờ local, thêm checklist sinh notice mẫu. Không thấy write unread hoặc event chuyên biệt. **Hệ quả** — Reload làm mất trạng thái đã hứa.
- **Production** — `NotificationController NotificationResponse NotificationSettingsController`. **Prototype** — `Inbox.tsx Triage.tsx`.
- **Xử lý và nghiệm thu** — Bỏ hoặc ghi rõ local, không tự tăng server count. Nếu cần persistence, chốt semantics và test đa thiết bị trước khi mở.
- **Backend** — Không cần nếu giới hạn ở dữ liệu có thật, cần API nếu mở rộng. **OpenSpec** — SPEC_REQUIRED nếu thay hợp đồng hoặc thêm trạng thái lưu.
- **Xác minh** — Cao · Playwright một phần (inbox-actions (gallery), morning) + source.

<a id="gap-049"></a>
### GAP-049 · P1 · Điều khiển kênh và phạm vi mute

**Notifications · U · preferences/mute** · M · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Điều khiển kênh và phạm vi mute.
- **Hiện trạng** — Có năm nhóm, giờ và preview mẫu, mute tại inbox. Thiếu board/task menu đúng chỗ, version và lỗi lịch. **Hệ quả** — Dễ ghi đè tùy chọn hoặc hiểu sai suppression.
- **Production** — `NotificationSettingsSection NotificationMuteMenu NotificationPreferences NotificationSettingsController`. **Prototype** — `WorkspaceSettings.tsx Preferences Inbox.tsx`.
- **Xử lý và nghiệm thu** — Dựng menu board và task, test mute/unmute, zone sai, preview rỗng, version cũ yêu cầu reload, lưu không làm mất trường push/DND từ M-003.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (keyboard-search-settings, inbox-actions) + source.

<a id="gap-050"></a>
### GAP-050 · P1 · Quản lý đích và loại sự kiện

**Notifications · A · webhooks** · L · PROTOTYPE_INTERACTION · PARTIAL / MISSING

- **Kỳ vọng** — Quản lý đích và loại sự kiện.
- **Hiện trạng** — Ba kênh sẵn chỉ CI, bật/tắt và test giả. Thiếu CRUD, URL, event khác. **Hệ quả** — Không cấu hình được cảnh báo thật.
- **Production** — `WorkspaceWebhookSettingsPage ChatWebhookController ChatWebhookService`. **Prototype** — `WorkspaceSettings.tsx Channels · recovery`.
- **Xử lý và nghiệm thu** — Thêm label, provider, URL mask và thay URL, chọn CI_FAILURE/PR_OPENED/PR_MERGED/DEADLINE_RISK, disable và delete confirm. Test lỗi không lộ URL, thử lại đúng đích.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao · Playwright một phần (settings-actions, recovery) + source.

<a id="gap-054"></a>
### GAP-054 · P1 · Khôi phục lỗi và trạng thái chờ nhất quán

**Shell · U · lỗi liên màn** · M · DESIGN_SYSTEM · PARTIAL / MISSING

- **Kỳ vọng** — Khôi phục lỗi và trạng thái chờ nhất quán.
- **Hiện trạng** — Có fallback lazy, timeout và offline cục bộ. Thiếu model lỗi permission, 429 và stale xuyên màn. **Hệ quả** — Lặp request hoặc mất draft khi dịch vụ lỗi.
- **Production** — `PageBoundary problemDetail.ts retryDelay.ts UiPrimitives`. **Prototype** — `product/index.tsx Demo.tsx`.
- **Xử lý và nghiệm thu** — Dùng token đã duyệt cho busy, empty, fieldErrors, 403/404/409/429/503. Thử Retry-After, retry không ghi hai lần, focus về lỗi và giữ dữ liệu cũ có nhãn.
- **Backend** — Dùng hợp đồng hiện hữu. **OpenSpec** — Không cho mock parity. Rà delta trước ticket đổi hành vi.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-052"></a>
### GAP-052 · P2 · Chốt phạm vi lưu tuỳ biến

**Productivity · U · dashboard** · S · PRODUCT_DECISION · PROTOTYPE_ONLY

- **Kỳ vọng** — Phân tách lựa chọn trình bày khỏi vai và quyết định review.
- **Hiện trạng** — Ghim, PR đã xem, persona và widget lưu cục bộ. **Hệ quả** — Có thể bị hiểu là approval GitHub hoặc quyền quản trị.
- **Production** — `MyTasksPage BoardAnalyticsController NotificationPreferences`. **Prototype** — `DashboardViews.tsx usePreference · extra`.
- **Xử lý và nghiệm thu** — Ghi rõ trạng thái cục bộ, tách seen khỏi decision provider. Đổi persona không đổi quyền, đổi account reset tùy chọn.
- **Backend** — Không cần nếu giới hạn ở dữ liệu có thật, cần API nếu mở rộng. **OpenSpec** — SPEC_REQUIRED nếu thay hợp đồng hoặc thêm trạng thái lưu.
- **Xác minh** — Cao · Playwright một phần (dashboard-actions, extra) + source.

<a id="gap-053"></a>
### GAP-053 · P2 · Đóng kiểm tra accessibility còn mở

**Shell · M · List/detail** · M · UX_ACCESSIBILITY · NOT_VERIFIED

- **Kỳ vọng** — Đóng kiểm tra accessibility còn mở.
- **Hiện trạng** — 6 checkbox 16×16 ở List, 52 lượt axe cần kiểm tra tay. Chưa kết luận vi phạm. **Hệ quả** — Nguy cơ khó chạm hoặc focus bị che.
- **Production** — `BoardListView TaskDetailModal PageBoundary`. **Prototype** — `TableSection.tsx index.css · matrix/extra`.
- **Xử lý và nghiệm thu** — Đo hit area và khoảng cách, kiểm tra contrast thực và aria-hidden-focus theo từng state. Test Tab ngược, zoom 200%, tooltip, screen reader và reduced motion trên dialog/menu.
- **Backend** — Không. **OpenSpec** — Không cho QA thuần.
- **Xác minh** — Cao · Playwright một phần (matrix, extra) + source.

<a id="gap-055"></a>
### GAP-055 · P2 · Tách regression legacy khỏi product

**Shell · QA · gallery cũ** · S · UX_ACCESSIBILITY · NOT_APPLICABLE

- **Kỳ vọng** — Tách regression legacy khỏi product.
- **Hiện trạng** — Ba script vẫn đỏ ở hai lượt. Một lần đổi role timeout rồi xanh. **Hệ quả** — Không có gate hồi quy ổn định.
- **Production** — `BoardPage TaskAiFixSection (bề mặt đối chiếu)`. **Prototype** — `tests/table.mjs review-axe.mjs triage-matrix.mjs · runtime`.
- **Xử lý và nghiệm thu** — Đối chiếu route/heading, locale và hình học với quyết định đã duyệt trước khi sửa test hoặc UI. Chạy 3 lượt cô lập và lưu kết quả từng script.
- **Backend** — Không. **OpenSpec** — Không cho QA thuần.
- **Xác minh** — Cao · Playwright một phần (retest) + source.

<a id="gap-056"></a>
### GAP-056 · P3 · Quyết định đưa API M-003 lên web

**Identity · U · account web** · M · PRODUCT_DECISION · NOT_APPLICABLE

- **Kỳ vọng** — Quyết định đưa API M-003 lên web.
- **Hiện trạng** — Có PATCH me, change-password, revokeOthers và preview phía API, thiếu điều khiển tương ứng trên SPA cho ba thao tác đầu. **Hệ quả** — Không phân biệt parity với mở rộng web.
- **Production** — `AuthController BrowserSessionController.revokeOthers WorkspaceController`. **Prototype** — `routes.ts WorkspaceSettings.tsx`.
- **Xử lý và nghiệm thu** — Chốt web hay mobile cho từng thao tác. Nếu chọn web, test reauth và không thay đổi phiên ngoài mục tiêu. Preview xem ở luồng mời.
- **Backend** — Đã có API, web chưa expose hết. **OpenSpec** — Owner duyệt và delta nếu mở UX web.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

<a id="gap-057"></a>
### GAP-057 · P3 · Chọn phạm vi mobile và inbox mở rộng

**Notifications · U · account web** · M · PRODUCT_DECISION · NOT_APPLICABLE

- **Kỳ vọng** — Chọn phạm vi mobile và inbox mở rộng.
- **Hiện trạng** — Thiếu quản lý device, quiet hours/snooze, workspace mute/list và xóa notice trên SPA hiện tại. **Hệ quả** — Nguy cơ nhầm API mobile thành yêu cầu cho web.
- **Production** — `NotificationDeviceController NotificationSettingsController NotificationController`. **Prototype** — `WorkspaceSettings.tsx Inbox.tsx`.
- **Xử lý và nghiệm thu** — Đối chiếu Expo và nhu cầu web. Nếu mở web, test mask device, qua nửa đêm, bypass, scope mute và delete của chính user.
- **Backend** — Đã có API, web chưa expose hết. **OpenSpec** — Owner duyệt và delta nếu mở UX web.
- **Xác minh** — Cao về source · runtime NOT_VERIFIED.

## Chỉ demo T-085

<a id="gap-058"></a>
### GAP-058 · P0 · Khóa route theo release profile

**Demo T-085 · Danh tính được duyệt · web/Expo** · L · DEMO_ONLY · NOT_VERIFIED

- **Kỳ vọng** — Chỉ route cho phép được sử dụng, có bằng chứng ở hai biên và hai client.
- **Hiện trạng** — Không có profile gateway/service, demo còn mời, đổi role, rotate và gọi AI mẫu. **Hệ quả** — Có thể trình diễn sai quyền hoặc nhầm fixture thành chứng cứ.
- **Production** — `t-085-five-service-migration/design.md §6 và Appendix D`. **Prototype** — `product/index.tsx Demo.tsx`.
- **Xử lý và nghiệm thu** — Áp ma trận 68/12/114 ở bản thử split, không gọi route đóng lúc boot, từ chối không side effect ở hai biên. Chứng minh signed Git/CI → summary → một inbox web/Expo, revoke, replay và recovery.
- **Backend** — Split gateway + 5 services + Expo, chưa xác minh. **OpenSpec** — T-085 đã có, thay đổi phạm vi phải duyệt.
- **Xác minh** — Trung bình · NOT_VERIFIED trên split.
