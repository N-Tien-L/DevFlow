# Đối chiếu prototype với develop

Đối chiếu ngày 28/12/2026, sau khi merge `origin/develop` tại `4f9d2ecc`. Căn cứ là code trong `frontend/src` và `backend`, không phải tài liệu.

- **KHỚP**: đã đọc code hai phía và script của prototype chạy xanh trên màn đó.
- **CHƯA KIỂM CHỨNG**: cần app thật, OAuth hoặc socket nên prototype không chứng minh được.
- Một dòng có thể gom nhiều mã C của [bảng hành vi 22/12](02-PRODUCTION_CAPABILITY_INVENTORY.md). Mã chữ là hành vi không có trong bảng đó.
- Số dòng app thật tính tại `4f9d2ecc`. Bản split được ghi riêng ở cuối, không tính vào số liệu.

## Số lượng

| Module | KHỚP | PROTOTYPE THIẾU | PROTOTYPE THỪA | KHÁC HÀNH VI | CHƯA KIỂM CHỨNG | Tổng |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Identity | 10 | 0 | 0 | 1 | 2 | 13 |
| Workspace | 5 | 0 | 0 | 3 | 0 | 8 |
| Shell | 6 | 2 | 0 | 2 | 0 | 10 |
| Productivity | 1 | 0 | 3 | 1 | 0 | 5 |
| Board | 14 | 5 | 1 | 6 | 0 | 26 |
| Task | 11 | 1 | 1 | 6 | 1 | 20 |
| GitCI | 2 | 1 | 1 | 2 | 1 | 7 |
| AI | 1 | 0 | 0 | 5 | 0 | 6 |
| Notifications | 3 | 0 | 2 | 1 | 1 | 7 |
| **Trước khi sửa** | 53 | 9 | 8 | 27 | 5 | 102 |

## Bảng đối chiếu

### Identity

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C001 | Đăng nhập mật khẩu + Turnstile | **KHỚP** | [LoginPage.tsx:16](../../../frontend/src/pages/LoginPage.tsx#L16) | [EmailForm.tsx:6](../src/product/auth/EmailForm.tsx#L6) | Cùng trường, 429/lỗi máy chủ/chưa xác minh. Prototype giả lập challenge. | — |
| C002 | Đăng ký, checklist mật khẩu | **KHỚP** | [validation.ts:8](../../../frontend/src/auth/validation.ts#L8) | [controls.tsx:155](../src/product/auth/controls.tsx#L155) | 8 ký tự, 72 byte, hoa/thường/số. | — |
| C003–C004 | GitHub authorize, callback, exchange | **CHƯA KIỂM CHỨNG** | [GitHubCallbackPage.tsx:19](../../../frontend/src/pages/GitHubCallbackPage.tsx#L19) | [EmailForm.tsx:23](../src/product/auth/EmailForm.tsx#L23) | OAuth thật không chạy trong prototype. | — |
| C005 | MFA TOTP 6 số | **KHỚP** | [MfaChallengeForm.tsx:99](../../../frontend/src/components/auth/MfaChallengeForm.tsx#L99) | [SecondFactor.tsx:36](../src/product/auth/SecondFactor.tsx#L36) | — | — |
| C006 | MFA mã khôi phục | **KHÁC HÀNH VI** | [MfaChallengeForm.tsx:99](../../../frontend/src/components/auth/MfaChallengeForm.tsx#L99) | [SecondFactor.tsx:73](../src/product/auth/SecondFactor.tsx#L73) | Production giới hạn 32 ký tự, prototype 64. | — |
| C007–C009 | Khởi động phiên, returnTo, đăng xuất | **CHƯA KIỂM CHỨNG** | [returnTo.ts:37](../../../frontend/src/auth/returnTo.ts#L37) | [session.tsx:34](../src/product/identity/session.tsx#L34) | Refresh xoay vòng và nhiều tab chỉ kiểm được ở app thật. | — |
| C010–C013 | Xác minh email, gửi lại, quên/đặt lại mật khẩu | **KHỚP** | [ResetPasswordPage.tsx:10](../../../frontend/src/pages/ResetPasswordPage.tsx#L10) | [PasswordFlow.tsx:9](../src/product/auth/PasswordFlow.tsx#L9) | Token lấy từ URL thật cần kiểm khi chuyển. | — |
| C014 | Xem hồ sơ | **KHỚP** | [AccountPage.tsx:73](../../../frontend/src/pages/AccountPage.tsx#L73) | [index.tsx:200](../src/product/account/index.tsx#L200) | Cả hai chỉ đọc. | — |
| C015 | Liên kết, ngắt GitHub | **KHỚP** | [ConnectedAccounts.tsx:114](../../../frontend/src/components/account/ConnectedAccounts.tsx#L114) | [index.tsx:105](../src/product/account/index.tsx#L105) | Không cho gỡ phương thức cuối cùng. | — |
| C016 | Xóa tài khoản | **KHỚP** | [DeleteAccountDialog.tsx:68](../../../frontend/src/components/account/DeleteAccountDialog.tsx#L68) | [AccountDialog.tsx:212](../src/product/account/AccountDialog.tsx#L212) | Xác minh lại và chặn khi còn sở hữu workspace. | — |
| C017–C018 | Bật TOTP, thay mã khôi phục | **KHỚP** | [MfaSettingsSection.tsx:132](../../../frontend/src/components/account/MfaSettingsSection.tsx#L132) | [AccountDialog.tsx:11](../src/product/account/AccountDialog.tsx#L11) | Deadline của enrollment chỉ kiểm được ở app thật. | — |
| C019 | Danh sách và thu hồi phiên | **KHỚP** | [BrowserSessionsSection.tsx:30](../../../frontend/src/components/account/BrowserSessionsSection.tsx#L30) | [index.tsx:16](../src/product/account/index.tsx#L16) | — | — |
| C020–C021 | Token truy cập (MCP) | **KHỚP** | [PersonalAccessTokenSection.tsx:158](../../../frontend/src/components/account/PersonalAccessTokenSection.tsx#L158) | [AccountDialog.tsx:200](../src/product/account/AccountDialog.tsx#L200) | 30/90/365/không hết hạn, hiện một lần, copy snippet. | — |

### Workspace

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C022–C025 | Chọn/tạo workspace và board | **KHỚP** | [WorkspaceCreatePage.tsx:84](../../../frontend/src/pages/WorkspaceCreatePage.tsx#L84) | [Workspaces.tsx:273](../src/product/onboarding/Workspaces.tsx#L273) | Tên workspace 100, board 255, mô tả 10.000. | — |
| C027 | Nhận lời mời | **KHỚP** | [InvitationAcceptPage.tsx:35](../../../frontend/src/pages/InvitationAcceptPage.tsx#L35) | [Invitation.tsx:30](../src/product/onboarding/Invitation.tsx#L30) | Prototype tách revoked, production gộp vào invalid. | — |
| C028–C029 | Quyền xem tích hợp theo vai trò | **KHỚP** | [WorkspaceShell.tsx:44](../../../frontend/src/components/layout/WorkspaceShell.tsx#L44) | [WorkspaceSettings.tsx:9](../src/sections/WorkspaceSettings.tsx#L9) | — | — |
| C030–C035 | Thành viên, lời mời, vai trò, chuyển quyền | **KHỚP** | [WorkspaceManagementPage.tsx:63](../../../frontend/src/pages/WorkspaceManagementPage.tsx#L63) | [Members.tsx:83](../src/product/workspace/Members.tsx#L83) | Lời mời 7 ngày. Vai trò lời mời của ADMIN chỉ là MEMBER. | — |
| C036 | Đổi tên, board mặc định | **KHỚP** | [WorkspaceSettingsPage.tsx:233](../../../frontend/src/pages/WorkspaceSettingsPage.tsx#L233) | [ReviewSettings.tsx:145](../src/product/workspace/ReviewSettings.tsx#L145) | — | — |
| C037 | Xóa workspace | **KHÁC HÀNH VI** | [WorkspaceSettingsPage.tsx:225](../../../frontend/src/pages/WorkspaceSettingsPage.tsx#L225) | [ReviewSettings.tsx:172](../src/product/workspace/ReviewSettings.tsx#L172) | Hành vi đúng, chữ trên nút là chữ demo. | — |
| C038 | Lọc và xem audit | **KHÁC HÀNH VI** | [WorkspaceAuditLogPage.tsx:24](../../../frontend/src/pages/WorkspaceAuditLogPage.tsx#L24) | [ReviewSettings.tsx:207](../src/product/workspace/ReviewSettings.tsx#L207) | Thiếu nút tải lại khi lỗi. | — |
| C039 | Xuất audit CSV/JSON | **KHÁC HÀNH VI** | [WorkspaceAuditLogPage.tsx:108](../../../frontend/src/pages/WorkspaceAuditLogPage.tsx#L108) | [ReviewSettings.tsx:288](../src/product/workspace/ReviewSettings.tsx#L288) | Thiếu thời gian chờ sau 429/503. Kịch bản xuất là công cụ demo. | — |

### Shell

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C040 | Tìm nhanh công việc | **KHÁC HÀNH VI** | [GlobalSearch.tsx:13](../../../frontend/src/components/search/GlobalSearch.tsx#L13) | [quick-actions.tsx:53](../src/product/shell/quick-actions.tsx#L53) | Production chỉ tìm từ 3 ký tự và báo điều đó. | — |
| C041–C042 | Deep link, Back/Forward | **KHỚP** | [App.tsx:101](../../../frontend/src/App.tsx#L101) | [routes.ts:43](../src/product/routes.ts#L43) | Task đã xóa hoặc board lưu trữ đều có thông báo. | — |
| C043 | Drawer di động | **KHỚP** | [WorkspaceShell.tsx:374](../../../frontend/src/components/layout/WorkspaceShell.tsx#L374) | [index.tsx:7](../src/product/shell/index.tsx#L7) | — | — |
| C044 | Phím / vào ô lọc board | **PROTOTYPE THIẾU** | [useBoardShortcuts.ts:148](../../../frontend/src/hooks/useBoardShortcuts.ts#L148) | — | Prototype không có phím này. | — |
| C045 | Phím 1–4 đổi view | **KHỚP** | [useBoardShortcuts.ts:166](../../../frontend/src/hooks/useBoardShortcuts.ts#L166) | [index.tsx:238](../src/product/index.tsx#L238) | Có chặn IME và ô nhập. | — |
| C046 | Phím N tạo task, ? trợ giúp | **PROTOTYPE THIẾU** | [useBoardShortcuts.ts:131](../../../frontend/src/hooks/useBoardShortcuts.ts#L131) | — | Thiếu cả phím và hộp trợ giúp. | — |
| C047–C048 | Đổi VI/EN, sáng/tối và ghi nhớ | **KHỚP** | [I18nProvider.tsx:29](../../../frontend/src/i18n/I18nProvider.tsx#L29) | [gallery.tsx:16](../src/gallery.tsx#L16) | — | — |
| C160 | Vùng chạm, tương phản, focus | **KHỚP** | [appearance.ts:7](../../../frontend/src/components/common/appearance.ts#L7) | [index.tsx:256](../src/product/index.tsx#L256) | Có script accessibility cho prototype. | — |
| C161–C162 | Chờ, rỗng, thử lại, lỗi trường | **KHÁC HÀNH VI** | [problemDetail.ts:193](../../../frontend/src/api/problemDetail.ts#L193) | [Review.tsx:224](../src/product/board-review/Review.tsx#L224) | Nhiều màn prototype in thẳng mã lỗi máy như VERSION_CONFLICT. | — |
| C163 | Trang lỗi route và quyền | **KHỚP** | [App.tsx:130](../../../frontend/src/App.tsx#L130) | [index.tsx:229](../src/product/index.tsx#L229) | — | — |

### Productivity

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C049–C050 | Việc của tôi: lọc, sắp xếp, phân trang | **KHỚP** | [MyTasksPage.tsx:23](../../../frontend/src/pages/MyTasksPage.tsx#L23) | [ProductControls.tsx:203](../src/product/board-review/ProductControls.tsx#L203) | Workspace, ưu tiên, trạng thái, hạn, 3 kiểu sắp xếp, 20/trang. Prototype lọc thêm board/nhãn, xem dòng dưới. | — |
| C049b | Lọc theo nhãn/người ở Việc của tôi | **PROTOTYPE THỪA** | [MyTasksPage.tsx:42](../../../frontend/src/pages/MyTasksPage.tsx#L42) | [ProductControls.tsx:221](../src/product/board-review/ProductControls.tsx#L221) | API /tasks/me không nhận các bộ lọc này. | — |
| C051–C052 | Tiến độ và hoạt động board | **KHÁC HÀNH VI** | [BoardInsightsPanel.tsx:34](../../../frontend/src/components/board/BoardInsightsPanel.tsx#L34) | [Review.tsx:207](../src/product/board-review/Review.tsx#L207) | Production chỉ có 7/14/30 ngày. | — |
| DASH | Dashboard tổng hợp (việc, CI, review, phân công) | **PROTOTYPE THỪA** | [App.tsx:97](../../../frontend/src/App.tsx#L97) | [DashboardViews.tsx:129](../src/sections/DashboardViews.tsx#L129) | Không có API tổng hợp toàn workspace. | — |
| DASH2 | Hàng chờ review, đánh dấu đã xem | **PROTOTYPE THỪA** | [taskPullRequestApi.ts:3](../../../frontend/src/api/taskPullRequestApi.ts#L3) | [DashboardViews.tsx:149](../src/sections/DashboardViews.tsx#L149) | API chỉ có review theo từng PR của task. | — |

### Board

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C053 | Sửa tên, mô tả board | **KHỚP** | [BoardSettingsModal.tsx:71](../../../frontend/src/components/board/BoardSettingsModal.tsx#L71) | [Review.tsx:171](../src/product/board-review/Review.tsx#L171) | — | — |
| C054–C056 | Cột: thêm, sửa, xóa, sắp xếp, WIP mềm | **KHỚP** | [BoardColumnView.tsx:146](../../../frontend/src/components/board/BoardColumnView.tsx#L146) | [Review.tsx:99](../src/product/board-review/Review.tsx#L99) | 100 cột, WIP 1–500, tên 100. | — |
| C057 | Lưu trữ, khôi phục board | **KHỚP** | [BoardSettingsModal.tsx:129](../../../frontend/src/components/board/BoardSettingsModal.tsx#L129) | [ProductControls.tsx:60](../src/product/board-review/ProductControls.tsx#L60) | — | — |
| C058 | Xóa board | **KHỚP** | [BoardSettingsModal.tsx:151](../../../frontend/src/components/board/BoardSettingsModal.tsx#L151) | [Review.tsx:156](../src/product/board-review/Review.tsx#L156) | Phải gõ đúng tên board. | — |
| C059–C060 | Bộ lọc chung và sắp xếp List | **KHỚP** | [BoardListView.tsx:299](../../../frontend/src/components/board/BoardListView.tsx#L299) | [Review.tsx:321](../src/product/board-review/Review.tsx#L321) | — | — |
| C061 | Bộ lọc đã lưu | **KHỚP** | [FilterPresetsBar.tsx:105](../../../frontend/src/components/board/FilterPresetsBar.tsx#L105) | [ProductControls.tsx:81](../src/product/board-review/ProductControls.tsx#L81) | Phạm vi cá nhân và board. | — |
| C062–C064 | Chọn nhiều, thao tác hàng loạt | **KHỚP** | [BulkActionToolbar.tsx:93](../../../frontend/src/components/board/BulkActionToolbar.tsx#L93) | [ProductControls.tsx:144](../src/product/board-review/ProductControls.tsx#L144) | Tối đa 50. Prototype có thêm bước xem trước. | — |
| C065–C069 | Backlog và vòng đời sprint | **KHỚP** | [BacklogSprintPage.tsx:975](../../../frontend/src/pages/BacklogSprintPage.tsx#L975) | [SprintsPage.tsx:303](../src/product/board-review/SprintsPage.tsx#L303) | — | — |
| C070 | Lịch tháng/tuần | **KHỚP** | [BoardCalendarView.tsx:306](../../../frontend/src/components/board/BoardCalendarView.tsx#L306) | [KiboCalendar.tsx:73](../src/sections/KiboCalendar.tsx#L73) | Prototype cho đặt hạn ngay tại danh sách chưa có hạn, dùng cùng API lịch. | — |
| C071 | Timeline: kỳ, thu phóng, WIP, việc chưa có lịch | **PROTOTYPE THIẾU** | [BoardTimelineView.tsx:458](../../../frontend/src/components/board/BoardTimelineView.tsx#L458) | [KiboRoadmap.tsx:57](../src/sections/KiboRoadmap.tsx#L57) | Prototype thiếu dải WIP và số việc chưa có lịch. Task không hạn bị vẽ như có hạn. | — |
| C072 | Sửa ngày bắt đầu/hạn trên Timeline | **PROTOTYPE THIẾU** | [BoardTimelineView.tsx:309](../../../frontend/src/components/board/BoardTimelineView.tsx#L309) | — | Prototype chỉ xem. | — |
| C073–C074 | Cycle time, lead time | **KHỚP** | [BoardReportsPage.tsx:180](../../../frontend/src/pages/BoardReportsPage.tsx#L180) | [ReportsPage.tsx:90](../src/product/board-review/ReportsPage.tsx#L90) | — | — |
| C075 | CFD | **KHÁC HÀNH VI** | [board.ts:591](../../../frontend/src/types/board.ts#L591) | [ReportsPage.tsx:106](../src/product/board-review/ReportsPage.tsx#L106) | Production trả chuỗi theo ngày, prototype chỉ có một điểm hiện tại. | — |
| C076 | Burndown | **KHÁC HÀNH VI** | [board.ts:599](../../../frontend/src/types/board.ts#L599) | [ReportsPage.tsx:155](../src/product/board-review/ReportsPage.tsx#L155) | Production có điểm và số task. Prototype chỉ có một thước đo. | — |
| C077 | Workload theo ngưỡng | **KHỚP** | [board.ts:631](../../../frontend/src/types/board.ts#L631) | [ReportsPage.tsx:122](../src/product/board-review/ReportsPage.tsx#L122) | — | — |
| C078 | Quy tắc tự động: tạo, bật/tắt, xóa | **KHÁC HÀNH VI** | [BoardAutomationPage.tsx:69](../../../frontend/src/pages/BoardAutomationPage.tsx#L69) | [automation.ts:5](../src/product/board-review/automation.ts#L5) | Thiếu 2 sự kiện, sai tên 2 enum, điều kiện phải gõ tay thay vì chọn. | — |
| C078b | Sửa quy tắc | **PROTOTYPE THIẾU** | [BoardAutomationPage.tsx:1054](../../../frontend/src/pages/BoardAutomationPage.tsx#L1054) | — | — | — |
| C079 | Lịch sử thực thi | **KHÁC HÀNH VI** | [BoardAutomationPage.tsx:101](../../../frontend/src/pages/BoardAutomationPage.tsx#L101) | [AutomationPage.tsx:299](../src/product/board-review/AutomationPage.tsx#L299) | Trạng thái khác tên, thiếu lý do dễ hiểu. | — |
| C080 | Mẫu task: tạo, xóa | **KHÁC HÀNH VI** | [board.ts:755](../../../frontend/src/types/board.ts#L755) | [AutomationPage.tsx:185](../src/product/board-review/AutomationPage.tsx#L185) | Thiếu mô tả, điểm và checklist. Production không có tiền tố tiêu đề và nhãn. | — |
| C080b | Sửa mẫu task | **PROTOTYPE THIẾU** | [BoardAutomationPage.tsx:1488](../../../frontend/src/pages/BoardAutomationPage.tsx#L1488) | — | — | — |
| C081 | Tạo task từ mẫu | **KHỚP** | [boardApi.ts:1215](../../../frontend/src/api/boardApi.ts#L1215) | [AutomationPage.tsx:214](../src/product/board-review/AutomationPage.tsx#L214) | — | — |
| C082 | Lịch lặp: tạo, bật/tắt, xóa | **KHÁC HÀNH VI** | [BoardAutomationPage.tsx:734](../../../frontend/src/pages/BoardAutomationPage.tsx#L734) | [AutomationPage.tsx:249](../src/product/board-review/AutomationPage.tsx#L249) | Thiếu cột, mẫu, loại, ưu tiên, người nhận, chu kỳ N, thứ/ngày. | — |
| C082b | Sửa lịch lặp | **PROTOTYPE THIẾU** | [BoardAutomationPage.tsx:1724](../../../frontend/src/pages/BoardAutomationPage.tsx#L1724) | — | — | — |
| AUTO | Nút chạy thử quy tắc, gửi lại sự kiện/tick | **PROTOTYPE THỪA** | [boardApi.ts:1132](../../../frontend/src/api/boardApi.ts#L1132) | [AutomationPage.tsx:146](../src/product/board-review/AutomationPage.tsx#L146) | Không có API chạy thử. Là công cụ demo. | — |
| C083–C084 | Trường tùy chỉnh và giá trị | **KHỚP** | [TaskCustomFieldsSection.tsx:53](../../../frontend/src/components/board/TaskCustomFieldsSection.tsx#L53) | [customFields.ts:145](../src/product/board-review/customFields.ts#L145) | — | — |
| C085 | Xuất CSV/PDF | **KHỚP** | [BoardExportMenu.tsx:182](../../../frontend/src/components/board/BoardExportMenu.tsx#L182) | [export.ts:81](../src/product/board-review/export.ts#L81) | — | — |

### Task

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C086 | Tạo task theo cột, dùng mẫu | **KHỚP** | [CreateTaskModal.tsx:322](../../../frontend/src/components/board/CreateTaskModal.tsx#L322) | [TaskOpsUi.tsx:129](../src/product/board-review/TaskOpsUi.tsx#L129) | — | — |
| C087 | Sửa tiêu đề | **KHÁC HÀNH VI** | [TaskDetailModal.tsx:801](../../../frontend/src/components/board/TaskDetailModal.tsx#L801) | [TaskDetail.tsx:277](../src/sections/TaskDetail.tsx#L277) | GAP-060: 160 so với 255. | — |
| C088–C091 | Mô tả, người nhận, ưu tiên, ngày | **KHỚP** | [TaskAssigneeMultiPicker.tsx:3](../../../frontend/src/components/board/TaskAssigneeMultiPicker.tsx#L3) | [TaskOpsUi.tsx:51](../src/product/board-review/TaskOpsUi.tsx#L51) | Tối đa 10 người. | — |
| UNSAVED | Cảnh báo khi đóng có thay đổi chưa lưu | **PROTOTYPE THIẾU** | [TaskDetailModal.tsx:2100](../../../frontend/src/components/board/TaskDetailModal.tsx#L2100) | [index.tsx:42](../src/product/workflows/index.tsx#L42) | Prototype đóng ngay và mất trường, bình luận, trường tùy chỉnh đang nhập. | — |
| C092–C096 | Mở thẻ, kéo chuột/chạm/phím, khóa khi lọc | **KHỚP** | [TaskCard.tsx:118](../../../frontend/src/components/board/TaskCard.tsx#L118) | [index.tsx:98](../src/product/index.tsx#L98) | — | — |
| C097 | Hoàn tác sau khi chuyển | **KHỚP** | [UndoToast.tsx:5](../../../frontend/src/components/board/UndoToast.tsx#L5) | [index.tsx:127](../src/product/index.tsx#L127) | 8 giây. | — |
| C098 | Xung đột phiên bản, task bị xóa từ xa | **KHỚP** | [TaskDetailModal.tsx:357](../../../frontend/src/components/board/TaskDetailModal.tsx#L357) | [TaskOpsUi.tsx:670](../src/product/board-review/TaskOpsUi.tsx#L670) | — | — |
| C099 | Kết nối lại và đồng bộ | **CHƯA KIỂM CHỨNG** | [BoardTopBar.tsx:248](../../../frontend/src/components/layout/BoardTopBar.tsx#L248) | — | Prototype không có socket. Cần kiểm khi chuyển. | — |
| C100–C101 | Lưu trữ, duyệt và khôi phục | **KHỚP** | [ArchivedCardsDrawer.tsx:124](../../../frontend/src/components/board/ArchivedCardsDrawer.tsx#L124) | [taskOps.ts:354](../src/product/board-review/taskOps.ts#L354) | — | — |
| C102 | Xóa task vĩnh viễn | **KHÁC HÀNH VI** | [TaskManagementService.java:403](../../../backend/board-impl/src/main/java/io/devflow/board/internal/TaskManagementService.java#L403) | [taskOps.ts:390](../src/product/board-review/taskOps.ts#L390) | Production: mọi thành viên, chỉ task đang mở, nút ở chi tiết task. Prototype: chỉ A/O, trong kho lưu trữ. | — |
| C103–C104 | Nhãn: danh mục, gán, gỡ | **KHÁC HÀNH VI** | [BoardLabelService.java:118](../../../backend/board-impl/src/main/java/io/devflow/board/internal/BoardLabelService.java#L118) | [labelsDeps.ts:150](../src/product/board-review/labelsDeps.ts#L150) | Thiếu giới hạn 50/board và 10/task. | — |
| C105 | Loại việc và story point | **KHỚP** | [TaskDetailModal.tsx:1892](../../../frontend/src/components/board/TaskDetailModal.tsx#L1892) | [taskOps.ts:67](../src/product/board-review/taskOps.ts#L67) | — | — |
| C106 | Phụ thuộc blocks/blocked by | **KHÁC HÀNH VI** | [TaskLinkService.java:156](../../../backend/board-impl/src/main/java/io/devflow/board/internal/TaskLinkService.java#L156) | [labelsDeps.ts:239](../src/product/board-review/labelsDeps.ts#L239) | Có chặn vòng lặp. Thiếu giới hạn 25 mỗi chiều và báo trùng. | — |
| C107–C109 | Bình luận, mention, sửa/xóa | **KHỚP** | [TaskDetailModal.tsx:984](../../../frontend/src/components/board/TaskDetailModal.tsx#L984) | [discussion.ts:113](../src/product/board-review/discussion.ts#L113) | 5.000 ký tự, quyền tác giả/quản trị. | — |
| REPLY | Trả lời lồng nhau trong bình luận | **PROTOTYPE THỪA** | [board.ts:238](../../../frontend/src/types/board.ts#L238) | [TaskOpsUi.tsx:1076](../src/product/board-review/TaskOpsUi.tsx#L1076) | Backend không có parentId. | — |
| C110 | Reaction | **KHÁC HÀNH VI** | [CommentReactionsBar.tsx:19](../../../frontend/src/components/board/CommentReactionsBar.tsx#L19) | [TaskOpsUi.tsx:1033](../src/product/board-review/TaskOpsUi.tsx#L1033) | Production có 6 loại, prototype 3. | — |
| C111–C113 | Checklist, theo dõi | **KHỚP** | [TaskChecklistSection.tsx:25](../../../frontend/src/components/board/TaskChecklistSection.tsx#L25) | [model.ts:9](../src/product/task-collaboration/model.ts#L9) | — | — |
| C114–C115 | Tải lên, xem trước, tải xuống tệp | **KHỚP** | [TaskAttachmentsSection.tsx:299](../../../frontend/src/components/board/TaskAttachmentsSection.tsx#L299) | [model.ts:11](../src/product/task-collaboration/model.ts#L11) | 10 tệp, 10 MB. | — |
| C116 | Xóa tệp đính kèm | **KHÁC HÀNH VI** | [TaskAttachmentsSection.tsx:391](../../../frontend/src/components/board/TaskAttachmentsSection.tsx#L391) | [TaskCollaborationPanel.tsx:701](../src/product/task-collaboration/TaskCollaborationPanel.tsx#L701) | Production cho mọi thành viên, prototype chỉ người tải hoặc A/O. | — |
| C117–C118 | Lịch sử task, người đang xem | **KHỚP** | [BoardPresenceBar.tsx:10](../../../frontend/src/components/board/BoardPresenceBar.tsx#L10) | [BoardPresenceStrip.tsx:9](../src/product/task-collaboration/BoardPresenceStrip.tsx#L9) | Tối đa 5 ảnh đại diện. | — |

### GitCI

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C119–C121 | Kết nối kho, xoay secret, hướng dẫn | **KHỚP** | [gitciApi.ts:123](../../../frontend/src/api/gitciApi.ts#L123) | [model.ts:161](../src/product/repository-review/model.ts#L161) | Secret hiện một lần, secret cũ còn 24 giờ. | — |
| C119b | Số lần gửi lỗi gần đây của kho | **PROTOTYPE THIẾU** | [gitci.ts:455](../../../frontend/src/types/gitci.ts#L455) | — | API có trả, prototype không hiện. | — |
| C122–C125 | PR, commit, review, check trên task | **KHỚP** | [TaskPullRequestPanel.tsx:69](../../../frontend/src/components/board/TaskPullRequestPanel.tsx#L69) | [TaskGitEvidencePanel.tsx:140](../src/product/repository-review/TaskGitEvidencePanel.tsx#L140) | — | — |
| C126 | Duyệt cụm lỗi CI | **KHÁC HÀNH VI** | [gitciApi.ts:26](../../../frontend/src/api/gitciApi.ts#L26) | [model.ts:13](../src/product/repository-review/model.ts#L13) | Prototype chặn ở trang 20, production ở 10.000. | — |
| C127 | Gửi lỗi để gom cụm | **KHÁC HÀNH VI** | [CiFailureClustersPanel.tsx:108](../../../frontend/src/components/board/CiFailureClustersPanel.tsx#L108) | [CiFailureClustersSection.tsx:245](../src/product/repository-review/CiFailureClustersSection.tsx#L245) | Production gửi từ một lần chạy lỗi có thật, không cho gõ chữ ký và log. | — |
| OWNER | Phân công người xử lý lỗi CI | **PROTOTYPE THỪA** | [gitciApi.ts:104](../../../frontend/src/api/gitciApi.ts#L104) | [FailureOwner.tsx:27](../src/sections/FailureOwner.tsx#L27) | GAP-041. Không có API. | — |
| M022 | Test kết nối và ngắt kết nối kho | **CHƯA KIỂM CHỨNG** | [GitHubRepositoryOnboardingController.java:60](../../../backend/gitci-impl/src/main/java/io/devflow/gitci/internal/GitHubRepositoryOnboardingController.java#L60) | — | API mới, chỉ OWNER. Web chưa dùng nên prototype chưa vẽ. | — |

### AI

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C132–C133 | Tạo, sửa tóm tắt task | **KHÁC HÀNH VI** | [ai.ts:34](../../../frontend/src/types/ai.ts#L34) | [model.ts:176](../src/product/ai-review/model.ts#L176) | Production: 600 ký tự, 6 mục, 240 mỗi mục. Prototype: 1.000/10/300. | — |
| C134 | Sinh bản nháp board | **KHÁC HÀNH VI** | [ai.ts:79](../../../frontend/src/types/ai.ts#L79) | [model.ts:286](../src/product/ai-review/model.ts#L286) | Production: mô tả 4.000, tối đa 6 cột, 12 task. Prototype: 1.000/8/20. | — |
| C135 | Quyền tạo board từ AI | **KHÁC HÀNH VI** | [TaskSummaryService.java:124](../../../backend/ai-impl/src/main/java/io/devflow/ai/internal/summary/TaskSummaryService.java#L124) | [model.ts:325](../src/product/ai-review/model.ts#L325) | Production cho mọi thành viên, prototype chặn MEMBER. | — |
| C136–C139 | Gợi ý sửa, diff, copy, checklist | **KHỚP** | [aiApi.ts:60](../../../frontend/src/api/aiApi.ts#L60) | [TaskAiFixPanel.tsx:31](../src/product/ai-review/TaskAiFixPanel.tsx#L31) | — | — |
| C140–C141 | Chat dự án | **KHÁC HÀNH VI** | [ChatPanel.tsx:295](../../../frontend/src/components/ChatPanel.tsx#L295) | [AiChatPanel.tsx:54](../src/product/ai-review/AiChatPanel.tsx#L54) | Thiếu trạng thái kết nối, cuộc trò chuyện mới, giới hạn 2.000 ký tự. Nút thử lại gửi sai câu hỏi. | — |
| C142 | Chat đề xuất và tạo task | **KHÁC HÀNH VI** | [MessageList.tsx:12](../../../frontend/src/components/chat/MessageList.tsx#L12) | [AiChatPanel.tsx:176](../src/product/ai-review/AiChatPanel.tsx#L176) | Thiếu chọn cột đích. | — |

### Notifications

| Mã | Màn, hành động | Trạng thái | App thật | Prototype | Ghi chú | Sau khi sửa |
| --- | --- | --- | --- | --- | --- | --- |
| C143–C145 | Chuông, inbox, đánh dấu đọc, phân trang | **KHỚP** | [notificationApi.ts:50](../../../frontend/src/api/notificationApi.ts#L50) | [Inbox.tsx:63](../src/sections/Inbox.tsx#L63) | 4 bộ lọc giống nhau. | — |
| C146 | Realtime và hồi phục | **CHƯA KIỂM CHỨNG** | [NotificationDropdown.tsx:28](../../../frontend/src/components/notification/NotificationDropdown.tsx#L28) | — | Prototype không có socket. | — |
| UNREAD | Đánh dấu lại chưa đọc | **PROTOTYPE THỪA** | [notificationApi.ts:40](../../../frontend/src/api/notificationApi.ts#L40) | [Inbox.tsx:431](../src/sections/Inbox.tsx#L431) | Không có API. | — |
| SEARCH | Tìm chữ trong inbox | **PROTOTYPE THỪA** | [notificationApi.ts:21](../../../frontend/src/api/notificationApi.ts#L21) | [Inbox.tsx:566](../src/sections/Inbox.tsx#L566) | API chỉ nhận bộ lọc và phân trang. | — |
| C149–C150 | Kênh nhận, giờ gửi tổng hợp, múi giờ, xem trước | **KHỚP** | [NotificationSettingsSection.tsx:45](../../../frontend/src/components/account/NotificationSettingsSection.tsx#L45) | [PreferencesPanel.tsx:191](../src/product/notifications-settings/PreferencesPanel.tsx#L191) | Có xử lý xung đột phiên bản. | — |
| C151–C152 | Tắt thông báo task, board | **KHỚP** | [NotificationMuteMenu.tsx:15](../../../frontend/src/components/notification/NotificationMuteMenu.tsx#L15) | [NotificationMuteMenu.tsx:6](../src/product/notifications-settings/NotificationMuteMenu.tsx#L6) | — | — |
| C153–C156 | Webhook Slack/Discord/Teams | **KHÁC HÀNH VI** | [WorkspaceWebhookSettingsPage.tsx:471](../../../frontend/src/pages/WorkspaceWebhookSettingsPage.tsx#L471) | [WebhookSettingsPanel.tsx:50](../src/product/notifications-settings/WebhookSettingsPanel.tsx#L50) | Thiếu giới hạn 10 đích. Kết quả gửi thử ở production không lưu lại sau khi tải trang. | — |

## Bản split (T-085)

Khi build với `VITE_SPLIT_STACK=true`, app thật ẩn sáu hành động dưới đây vì gateway chưa mở route. Bản monolith vẫn có đủ. Prototype vẽ theo monolith.

| Hành động bị ẩn | Cờ trong [features.ts](../../../frontend/src/config/features.ts) | Nơi dùng |
| --- | --- | --- |
| Xóa tài khoản | `accountDeletion` | [AccountPage.tsx:94](../../../frontend/src/pages/AccountPage.tsx#L94) |
| Xóa workspace | `workspaceDeletion` | [WorkspaceSettingsPage.tsx:21](../../../frontend/src/pages/WorkspaceSettingsPage.tsx#L21) |
| Xóa board | `boardDeletion` | [BoardSettingsModal.tsx:371](../../../frontend/src/components/board/BoardSettingsModal.tsx#L371) |
| Xóa cột | `columnDeletion` | [ColumnModal.tsx:399](../../../frontend/src/components/board/ColumnModal.tsx#L399) |
| Xóa task | `taskDeletion` | [TaskDetailModal.tsx:2124](../../../frontend/src/components/board/TaskDetailModal.tsx#L2124) |
| Nhật ký kiểm tra | `auditLog` | [App.tsx:118](../../../frontend/src/App.tsx#L118) |

Nếu client vẫn gọi, máy chủ trả `ROUTE_CLOSED` và app hiện thông báo riêng. Khi chuyển UI, mỗi nút trên phải giữ kiểm tra `isFeatureAvailable`.

## Kiểm lại lý do NO-GO ngày 22/12

| Lý do trong [01-EXECUTIVE_SUMMARY](01-EXECUTIVE_SUMMARY.md) | Hiện tại | Căn cứ |
| --- | --- | --- |
| Người mới không đi được từ đăng ký đến board đầu | **Đã hết** | Prototype có `auth/`, `onboarding/`, `identity/` |
| MEMBER chưa tách khỏi ADMIN/OWNER khi xem tích hợp | **Đã hết** | Dòng C028–C029 |
| Board thiếu cấu hình và vòng đời sprint | **Đã hết** | Dòng C053–C069 |
| Form task mất trường, cho kéo khi đang lọc, thiếu xử lý phiên bản | **Đã hết một phần** | Trường, khóa kéo và xung đột đã có. Dòng UNSAVED ghi phần còn lại |
| Chưa có chat toàn app | **Đã hết một phần** | Đã có chat. Dòng C140–C142 ghi phần còn lệch |
| CI, log, thông báo, hàng chờ review có phần chỉ là dữ liệu mẫu | **Còn đúng** | Các dòng PROTOTYPE THỪA |
| Chưa có bằng chứng split live | **Còn đúng** | Prototype không chạy với split. Kiểm ở app thật |
| 13 trên 21 màn chưa có trong prototype | **Đã hết** | Mọi route trong `App.tsx` đều có màn tương ứng |

[PRODUCT_GAPS](../PRODUCT_GAPS.md) ngày 16/12: các dòng "Cần đặc tả" (hàng chờ review, phân công lỗi CI, đánh dấu lại chưa đọc) vẫn đúng. Các dòng "Thiếu UI" nói về app thật và phần lớn đã được PR-0 đến PR-5 xử lý.

[FRONTEND_MIGRATION_PLAN](../FRONTEND_MIGRATION_PLAN.md) đối chiếu với `bcc136d`, trước PR-0 đến PR-5. Nguyên tắc còn dùng được, danh sách file và thứ tự pha đã cũ.

## Ghi nhận ở app thật, không sửa trong đợt này

- **Tiếng Anh chưa đầy đủ.** Khoảng 50 file trang và component còn chữ Việt viết cứng, không qua `useI18n`. Nhiều nhất là `BoardAutomationPage`, `TaskDetailModal`, `BacklogSprintPage`, `TaskAiFixSection`. Prototype có đủ VI/EN nên khi chuyển phải bổ sung catalog.
- **API kho mã mới chưa có trên web.** Test kết nối và ngắt kết nối kho chỉ có ở backend, `gitciApi.ts` chưa gọi.
