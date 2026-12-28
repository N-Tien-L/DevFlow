# Từ prototype đến DevFlow

> **Cập nhật 28/12/2026.** Bảng này phản ánh ngày 16/12. Đối chiếu mới nằm ở [13-DEVELOP_PARITY](audit/13-DEVELOP_PARITY.md).

Đối chiếu tĩnh tại nhánh `feature/devflow-redesign-c` ngày 16/12/2026. Căn cứ vào [sản phẩm](../PRODUCT_SPEC.md), [kiến trúc](../ARCHITECTURE.md), [kế hoạch](../IMPLEMENTATION_PLAN.md), [router](../../frontend/src/App.tsx) và các tệp dưới đây. Chưa chạy ứng dụng thật, gọi API hay thay đổi hợp đồng. Không tạo ticket.

- **Đã có** nghĩa là tìm thấy luồng nghiệp vụ tương ứng trong ứng dụng. Layout, phím tắt và cách diễn đạt có thể khác.
- **Thiếu UI** nghĩa là có dữ liệu hoặc thao tác API để thực hiện trong phạm vi đã tải. Cần thêm giao diện hoặc ghép các truy vấn. Không mặc định API hỗ trợ tổng hợp toàn bộ workspace.
- **Cần đặc tả** nghĩa là có thay đổi hành vi, quyền, vòng đời hoặc dữ liệu cần ticket và OpenSpec trước khi đưa vào sản phẩm thật.

| Thao tác trong bản duyệt | Phân loại | Căn cứ và giới hạn |
| --- | --- | --- |
| Chọn workspace, board và đi đến màn có quyền | Đã có | [WorkspaceShell](../../frontend/src/components/layout/WorkspaceShell.tsx), [chọn workspace](../../frontend/src/pages/WorkspaceSelectionPage.tsx), [boardApi](../../frontend/src/api/boardApi.ts) có danh sách theo phạm vi. Phải kiểm tra lại quyền ở máy chủ. |
| Tìm task, mở sâu, trở về board, phản hồi task lưu trữ | Đã có | [GlobalSearch](../../frontend/src/components/search/GlobalSearch.tsx), [BoardPage](../../frontend/src/pages/BoardPage.tsx). Khi di trú giữ route thật và tham số task. |
| Ctrl/Cmd K tìm cả lệnh điều hướng và task, modal giữ bộ lọc của nhiều màn, sidebar và drawer dùng chung | Thiếu UI | Dùng `searchWorkspaceTasks`, router và trạng thái từng view. Khi đổi phạm vi cần cô lập bộ nhớ đệm và hủy yêu cầu cũ. |
| VI/EN, đổi giao diện, phím tắt board, chỉ báo hiện diện | Đã có | [I18nProvider](../../frontend/src/i18n/I18nProvider.tsx), [phím tắt](../../frontend/src/hooks/useBoardShortcuts.ts), [BoardPage](../../frontend/src/pages/BoardPage.tsx). Trạng thái online trong mẫu là cố định. |
| Xem việc cá nhân, tiến độ, hoạt động, chi tiết PR, CI của task | Đã có | [MyTasks](../../frontend/src/pages/MyTasksPage.tsx), [BoardInsights](../../frontend/src/components/board/BoardInsightsPanel.tsx), [PR](../../frontend/src/api/taskPullRequestApi.ts), [GitCI](../../frontend/src/api/gitciApi.ts). |
| Dashboard C trên một board, bố cục Developer/Trưởng nhóm, lọc theo người hoặc trạng thái, ghim và ẩn từng khối trong phiên | Thiếu UI | Ghép các truy vấn trên theo người dùng và board. Thay đổi bố cục không cấp quyền. |
| Lưu tùy chỉnh qua thiết bị, hàng chờ PR thực sự yêu cầu tôi review, trạng thái đã xem theo người, KPI liên board | Cần đặc tả | Chốt nguồn reviewer, quyền, cách tổng hợp, các trạng thái thiếu dữ liệu và vòng đời tùy chọn. Xem [nghiên cứu Dashboard](DASHBOARD_RESEARCH.md). |
| Tạo task, sửa tiêu đề, hạn, kéo hoặc chọn cột, bình luận, reaction, sửa checklist | Đã có | [boardApi](../../frontend/src/api/boardApi.ts) có create/move/update, comments, reactions và checklist. Giữ kiểm soát phiên bản, WIP và phục hồi sau lỗi theo [BoardPage](../../frontend/src/pages/BoardPage.tsx). |
| Kanban kéo từ thân thẻ, neo con trỏ, bàn phím và cảm ứng, mở modal trừ các nút riêng | Thiếu UI | Tái dùng thao tác di chuyển. Giữ phân biệt click và kéo, hoàn tác khi Esc, focus và vị trí cuộn. |
| Xem List, Backlog, Calendar, Timeline và sprint | Đã có | [BoardPage](../../frontend/src/pages/BoardPage.tsx) và [BacklogSprintPage](../../frontend/src/pages/BacklogSprintPage.tsx). Bảng mẫu liệt kê mọi task trong sprint, không thay thế quy trình phân bổ backlog vào sprint thật. |
| Danh sách đủ cột, ẩn cột, chọn dòng, lọc, sort và phân trang trên mẫu, lịch ô vuông và Sprint B | Thiếu UI | [boardApi](../../frontend/src/api/boardApi.ts) trả task, sprint và backlog. Danh sách thu gọn trên điện thoại và đổi ngày giữ ngữ cảnh đều là thay đổi trình bày. Muốn lọc/sort toàn bộ ở server cần đối chiếu phân trang. |
| Mở PR, kiểm tra checks, yêu cầu gợi ý AI, thử lại, chép MCP và Markdown, thêm checklist | Đã có | [TaskAiFixSection](../../frontend/src/components/board/TaskAiFixSection.tsx), [aiApi](../../frontend/src/api/aiApi.ts) và [PR](../../frontend/src/api/taskPullRequestApi.ts). Chỉ sao chép theo thao tác người dùng. |
| Gom tóm tắt pipeline và AI, đổi bố cục diff, chọn hoặc bỏ qua đề xuất trước khi thêm | Thiếu UI | Trình bày dữ liệu đã trả về, đối chiếu thao tác lưu từng mục với contract checklist. Không tự áp dụng diff. |
| Thu log STOMP theo mili giây, hiển thị log thô theo từng job hoặc suy ra tương quan với CI trực tiếp | Cần đặc tả | Bằng chứng thời gian và log trong mẫu được viết sẵn. Cần xác định nguồn thu, mức che dữ liệu, quyền và thời hạn lưu trước khi đưa log thật vào UI. |
| Tự chọn người xử lý theo PR, nhận lỗi, nhờ hỗ trợ, chuyển giao hai bên, từ chối, hủy, chờ lần chạy mới và lịch sử | Cần đặc tả | [Phân công lỗi](FAILURE_OWNERSHIP.md). Tách khỏi assignee của task. Chốt xử lý cạnh tranh, định danh lần chạy, xác nhận bởi CI và sự kiện thông báo. |
| Chuông, số chưa đọc, đọc một hoặc tất cả, tắt theo task, đồng bộ lại | Đã có | [NotificationDropdown](../../frontend/src/components/notification/NotificationDropdown.tsx), [notificationApi](../../frontend/src/api/notificationApi.ts), [đồng bộ](../../frontend/src/hooks/useNotificationSync.ts). |
| Inbox hai ngăn, preview tại chỗ, tìm và lọc trong dữ liệu đã tải | Thiếu UI | `listNotifications` phân trang. Tìm trên toàn lịch sử phải xác minh hỗ trợ bên server. |
| Đánh dấu lại chưa đọc và phát thông báo mới theo vòng đời xử lý CI | Cần đặc tả | Client hiện có `markAsRead` và `markAllAsRead`. Chưa thấy hợp đồng đảo trạng thái và đồng bộ bộ đếm nhiều phiên. |
| Bật kênh CI, xem đích đã che, gửi thử, retry | Đã có | [WorkspaceWebhookSettingsPage](../../frontend/src/pages/WorkspaceWebhookSettingsPage.tsx) và [workspaceWebhookApi](../../frontend/src/api/workspaceWebhookApi.ts). Lịch sử mẫu không chứng minh có API lịch sử gửi lâu dài. |
| Mời, thu hồi lời mời, thay quyền, kết nối GitHub và xoay khóa | Đã có | [Thành viên](../../frontend/src/pages/WorkspaceManagementPage.tsx) và [kho mã](../../frontend/src/pages/RepositoryConnectionsPage.tsx). Mẫu chỉ có lựa chọn giả và xác nhận UI. |
| Bật tắt theo loại thông báo, chọn kênh email, giờ, múi giờ và xem digest | Đã có | [NotificationSettingsSection](../../frontend/src/components/account/NotificationSettingsSection.tsx). Mẫu chỉ phát thử lượt nhắc và sự kiện cục bộ, không lập lịch gửi. |
| Gom quản trị workspace và tùy chọn tài khoản trong một màn | Thiếu UI | Tách quyền và khóa lưu theo phạm vi. Tùy chọn cá nhân không chuyển thành cài đặt của cả nhóm. |

**Giới hạn bản duyệt**. Menu Demo, đổi vai, dữ liệu trống, reset, giả lập timeout và phản hồi HTTP chỉ phục vụ kiểm thử. Không chuyển các điều khiển này sang giao diện vận hành. Xem [kế hoạch di trú](FRONTEND_MIGRATION_PLAN.md) trước khi thiết kế tích hợp.
