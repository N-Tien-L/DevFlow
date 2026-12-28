# 06 · Prototype completion plan

> **Ảnh chụp trước đợt 1.** Tra [quyết định hiện tại theo GAP](12-DUPLICATION_REVIEW.md) và [registry](../PROTOTYPE_REGISTRY.md) trước khi giao việc. Các trạng thái và checkbox bên dưới được giữ để đối chiếu lịch sử.

Đây là backlog đề xuất, chưa phê duyệt hoặc triển khai. Mỗi checkbox là một gói xử lý nguyên nhân chung. Kích thước tương đối cho thiết kế, prototype, state và QA của gói. XS là thay đổi cục bộ, S một control, M một flow, L nhiều bước/role, XL xuyên hệ thống. Không quy đổi thành thời gian cá nhân. Riêng D ước lượng phần UX và chứng cứ demo, không ước lượng migration hạ tầng. Không tính phần xây API mới vào các gói điều kiện.

**Thứ tự** — A0 và A1 có thể bắt đầu bằng fixture, A2 cần scope và task mẫu. D chạy theo readiness của T-085, không biến toàn bộ A thành điều kiện release demo. B0–B2 có thể thiết kế ngay nếu có capacity, chỉ đấu nối khi hợp đồng tương ứng mở và môi trường sẵn sàng. Không đưa endpoint đóng vào smoke demo. P0 và P1 giữ nguyên mức ưu tiên cho full product, kể cả nếu defense đến trước.

Trong mục file, vế trái là điểm mở rộng dự kiến ở gallery src/product, src/sections, src hoặc tests. Với màn mới tạo module cùng tên page tương ứng dưới product, khai báo routes.ts, tránh dồn vào router. Vế phải là component hoặc symbol đối chiếu khi migrate, không phải yêu cầu sửa source trong phiên này. Số ở phần điều kiện là hậu tố GAP. Mỗi dòng cần thêm ca hồi quy ghi ở dòng cuối vào bộ journey hoặc matrix và lưu evidence đã lọc.

## A0 · Trước T-085 · khóa nghĩa dữ liệu và vai

4 gói · 3 M, 1 S

- [ ] [GAP-041](04-GAP_REGISTER.md#gap-041) **Phân biệt attribution với trách nhiệm xử lý** · P0 · M
  - Điểm sửa dự kiến — FailureOwner.tsx failure.ts FAILURE_OWNERSHIP.md → TaskGitActivityResponse. Cần quyết định CI.
  - Nghiệm thu — Tách nhãn mô phỏng và ẩn hành động trong bản tích hợp. Nếu duyệt ticket mới, thử hai người nhận đồng thời, giữ owner cũ đến accept, không đổi task assignee.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-042](04-GAP_REGISTER.md#gap-042) **Phân biệt bằng chứng provider với mô phỏng run** · P0 · M
  - Điểm sửa dự kiến — PipelineEvidence.tsx Runs.tsx FailureOwner.tsx → GitCiReadController. Cần 41.
  - Nghiệm thu — Gắn nguồn và attempt, giữ demo sandbox riêng. Production chỉ hiển thị check/status/link có thật, không tạo run hay chuyển đạt tại client. Thử pending, log thiếu và webhook muộn.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-051](04-GAP_REGISTER.md#gap-051) **Đặt đúng phạm vi số liệu và hàng đợi** · P0 · M
  - Điểm sửa dự kiến — DashboardViews.tsx L65–79,161,208 Runs.tsx L13–21 → MyTasksPage. Cần phạm vi dữ liệu.
  - Nghiệm thu — Chốt phạm vi board đã tải, công thức và độ mới. Khi thiếu nguồn hiển thị chưa đủ dữ liệu, drill-down khớp tập đếm, không xưng toàn workspace hoặc chờ tôi nếu thiếu căn cứ.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-055](04-GAP_REGISTER.md#gap-055) **Tách regression legacy khỏi product** · P2 · S
  - Điểm sửa dự kiến — tests/table.mjs review-axe.mjs triage-matrix.mjs → BoardPage. Cần bằng chứng QA.
  - Nghiệm thu — Đối chiếu route/heading, locale và hình học với quyết định đã duyệt trước khi sửa test hoặc UI. Chạy 3 lượt cô lập và lưu kết quả từng script.
  - Kiểm tra — Chạy lại riêng rồi cả bộ.

**Điều kiện ra pha** — Không gắn nhãn live cho số hoặc hành động demo. Mỗi test đỏ có phân loại và cách tái hiện.

## A1 · Trước T-085 · vào app và workspace

7 gói · 5 L, 2 M

- [ ] [GAP-001](04-GAP_REGISTER.md#gap-001) **Đăng nhập và đăng ký an toàn** · P0 · L
  - Điểm sửa dự kiến — routes.ts → LoginPage. Cần baseline đã ghim.
  - Nghiệm thu — Tách guest shell. Thử challenge hỏng, email trùng cho phản hồi trung tính, 429 đếm lùi, đăng nhập hợp lệ chuyển đúng đích.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-002](04-GAP_REGISTER.md#gap-002) **Đăng nhập OAuth và quay về an toàn** · P0 · M
  - Điểm sửa dự kiến — routes.ts → GitHubSignIn. Cần 01.
  - Nghiệm thu — Dựng nút theo provider, callback hủy/hết hạn và exchange một lần. Provider tắt không có đường vào, từ chối vẫn về login.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-003](04-GAP_REGISTER.md#gap-003) **Chặn truy cập cho tới khi hoàn tất MFA** · P0 · L
  - Điểm sửa dự kiến — routes.ts → MfaChallengeForm. Cần 01–02.
  - Nghiệm thu — Mô phỏng TOTP và mã dự phòng. Sai, hết hạn, dùng lại hoặc hết lượt đều không mở app. Thành công mới trở về đích.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-004](04-GAP_REGISTER.md#gap-004) **Giữ phiên, kết thúc và quay lại đúng ngữ cảnh** · P0 · L
  - Điểm sửa dự kiến — product/index.tsx routes.ts → AuthProvider. Cần 01,03.
  - Nghiệm thu — Dựng pending refresh, expiry, logout. Thử URL ngoài và fragment nhạy cảm bị loại, URL task nội bộ phục hồi, đổi user xóa cache và subscription.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.
- [ ] [GAP-009](04-GAP_REGISTER.md#gap-009) **Vào workspace và board đầu tiên** · P0 · L
  - Điểm sửa dự kiến — product/index.tsx contract.ts → WorkspaceSelectionPage. Cần 04 hoặc mock U.
  - Nghiệm thu — Dựng picker tìm workspace, tạo workspace rồi board và seed cột từ rỗng. Tên trùng giữ form, đổi scope không rò dữ liệu.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-010](04-GAP_REGISTER.md#gap-010) **Nhận và duyệt lời mời** · P0 · M
  - Điểm sửa dự kiến — routes.ts → InvitationAcceptPage. Cần 04,09.
  - Nghiệm thu — Dựng accept sau login, sai tài khoản, expired/revoked, nhận đúng một lần vào workspace, bỏ dữ liệu nhạy cảm khỏi URL.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-011](04-GAP_REGISTER.md#gap-011) **Áp đúng quyền đọc và ghi từng vai** · P0 · L
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Demo.tsx → WorkspaceRole. Cần 09.
  - Nghiệm thu — Dựng ba fixture role. M chỉ đọc roster và cài đặt riêng, không tải repo/kênh. A quản lý tích hợp và mời MEMBER, không nâng quyền. O có quyền owner. Hạ quyền đóng panel cũ.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.

**Điều kiện ra pha** — Có thể đi từ guest đến board đầu. Role âm và link không hợp lệ được kiểm tra.

## A2 · Trước T-085 · thao tác lõi

5 gói · 5 L

- [ ] [GAP-019](04-GAP_REGISTER.md#gap-019) **Quản lý cấu trúc board** · P0 · L
  - Điểm sửa dự kiến — Board.tsx gallery.tsx → BoardSettingsModal. Cần 09.
  - Nghiệm thu — Dựng sửa board, thêm sửa xóa và kéo cột, category và WIP mềm. Vượt ngưỡng cảnh báo vẫn cho di chuyển, lỗi xóa không mất task.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-029](04-GAP_REGISTER.md#gap-029) **Tạo và chỉnh sửa đầy đủ task** · P0 · L
  - Điểm sửa dự kiến — Board.tsx TaskDetail.tsx → CreateTaskModal. Cần 19.
  - Nghiệm thu — Bổ sung chọn cột, gán/tắt gán, priority kể cả URGENT, mô tả Markdown và start/due. Thử tiêu đề 255/256, ngày đảo, giữ draft và confirm bỏ sửa.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-030](04-GAP_REGISTER.md#gap-030) **Giữ đúng thứ tự và dữ liệu khi có thay đổi đồng thời** · P0 · L
  - Điểm sửa dự kiến — components/kibo-ui/kanban/index.tsx L71,240,337 TaskDetail.tsx → BoardPage. Cần 29.
  - Nghiệm thu — Khóa kéo khi có filter hoặc cột chưa tải đủ, mở sau clear/load. Mô phỏng If-Match/version cũ, conflict giữ draft, tải lại hoặc bỏ, remote delete khóa lưu. Reconnect nạp snapshot và loại event lặp. Kiểm tra undo move/archive đơn và bulk.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.
- [ ] [GAP-023](04-GAP_REGISTER.md#gap-023) **Xếp hạng và điều hành sprint** · P0 · L
  - Điểm sửa dự kiến — TableSection.tsx SprintReview.tsx → BacklogSprintPage. Cần 19,29.
  - Nghiệm thu — Bổ sung route độc lập. Kéo rank, sửa planned, add/remove, start chặn hai active, complete chọn backlog hoặc sprint kế, lịch sử completed và refresh khi conflict.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-046](04-GAP_REGISTER.md#gap-046) **Hỏi đáp dự án và breakdown qua chat** · P0 · L
  - Điểm sửa dự kiến — product/index.tsx shell → App. Cần 09,29.
  - Nghiệm thu — Dựng chat theo scope, stream/cancel/retry, Q&A có grounding, proposal chỉnh được. Chỉ create khi đồng ý, từ chối không ghi. Đổi workspace ngắt stream cũ.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.

**Điều kiện ra pha** — Duyệt được board mới, giao việc, xung đột, sprint và chat có xác nhận bằng fixture. Không cần backend split để review.

## D · Chỉ T-085 · trước demo restricted

1 gói · 1 L

- [ ] [GAP-058](04-GAP_REGISTER.md#gap-058) **Khóa route theo release profile** · P0 · L
  - Điểm sửa dự kiến — product/index.tsx Demo.tsx → t-085-five-service-migration/design.md. Cần manifest split và môi trường tách.
  - Nghiệm thu — Áp ma trận 68/12/114 ở bản thử split, không gọi route đóng lúc boot, từ chối không side effect ở hai biên. Chứng minh signed Git/CI → summary → một inbox web/Expo, revoke, replay và recovery.
  - Kiểm tra — E2E gateway + service + Expo, replay có đối soát.

**Điều kiện ra pha** — Có báo cáo độc lập server, gateway, web và Expo. Gate này không xóa P0 sản phẩm.

## B0 · Sau T-085 · khung và quản trị

9 gói · 5 M, 4 L

- [ ] [GAP-054](04-GAP_REGISTER.md#gap-054) **Khôi phục lỗi và trạng thái chờ nhất quán** · P1 · M
  - Điểm sửa dự kiến — product/index.tsx Demo.tsx → PageBoundary. Cần 04,11.
  - Nghiệm thu — Dùng token đã duyệt cho busy, empty, fieldErrors, 403/404/409/429/503. Thử Retry-After, retry không ghi hai lần, focus về lỗi và giữ dữ liệu cũ có nhãn.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-005](04-GAP_REGISTER.md#gap-005) **Xác minh email và khôi phục mật khẩu** · P1 · M
  - Điểm sửa dự kiến — routes.ts → EmailVerificationPage. Cần 01.
  - Nghiệm thu — Dựng link hợp lệ, dùng lại, hết hạn, resend/forgot có Turnstile và cooldown. Reset thành công về login, lỗi giữ form an toàn.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-006](04-GAP_REGISTER.md#gap-006) **Quản lý hồ sơ và phương thức đăng nhập** · P1 · L
  - Điểm sửa dự kiến — WorkspaceSettings.tsx → AccountPage. Cần 04.
  - Nghiệm thu — Thêm lối Account, xem profile, liên kết và ngắt GitHub có reauth, chặn mất phương thức cuối, xóa có xác nhận và xử lý ràng buộc owner.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-007](04-GAP_REGISTER.md#gap-007) **Thiết lập MFA và thu hồi phiên** · P1 · L
  - Điểm sửa dự kiến — WorkspaceSettings.tsx → MfaSettingsSection. Cần 03–04.
  - Nghiệm thu — Dựng xác minh lại bằng mật khẩu/GitHub, confirm enrollment, thay bộ mã chỉ xem một lần, cursor phiên, revoke phiên hiện tại quay login, phiên khác biến khỏi danh sách.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-008](04-GAP_REGISTER.md#gap-008) **Quản lý PAT cho MCP** · P1 · M
  - Điểm sửa dự kiến — Triage.tsx → PersonalAccessTokenSection. Cần 04.
  - Nghiệm thu — Dựng create theo tên, copy token và snippet giả một lần, list không lộ bí mật, hủy và xác nhận revoke có lỗi thử lại.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-012](04-GAP_REGISTER.md#gap-012) **Quản lý đầy đủ vòng đời thành viên** · P1 · L
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Members → WorkspaceManagementPage. Cần 10–11.
  - Nghiệm thu — Bổ sung tìm/phân trang, email và role hợp lệ, duplicate/expired, xác nhận revoke/remove/transfer, bảo toàn một owner và nạp lại quyền.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-013](04-GAP_REGISTER.md#gap-013) **Cấu hình và xóa workspace có kiểm soát** · P1 · M
  - Điểm sửa dự kiến — WorkspaceSettings.tsx scopes → WorkspaceSettingsPage. Cần 11.
  - Nghiệm thu — Thêm form tên/default board và trạng thái chưa lưu, O nhập đúng tên mới xóa, erasure unavailable ở lại và thử lại, thành công ra picker.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-014](04-GAP_REGISTER.md#gap-014) **Điều tra và xuất nhật ký** · P1 · M
  - Điểm sửa dự kiến — routes.ts → WorkspaceAuditLogPage. Cần 11,13.
  - Nghiệm thu — Dựng phân trang lọc nguồn AUTH/BOARD, action, actor, thời gian. CSV và JSON theo filter, không export page, có busy/limit/403.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-015](04-GAP_REGISTER.md#gap-015) **Tìm task qua workspace và mở sâu từ mọi trang** · P1 · L
  - Điểm sửa dự kiến — product/routes.ts product/index.tsx shell → GlobalSearch. Cần 04,09.
  - Nghiệm thu — Giữ /boards/:boardId?task=… và ?workspace=…, map UUID với taskKey, hủy query cũ khi đổi scope. Back giữ lọc và focus, archived/404 có lối về.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.

**Điều kiện ra pha** — Không có route auth/admin bị mất. Session và quyền âm được kiểm tra với profile hỗ trợ.

## B1 · Sau T-085 · board, lịch và công việc

16 gói · 9 M, 6 L, 1 S

- [ ] [GAP-020](04-GAP_REGISTER.md#gap-020) **Quản lý vòng đời board** · P1 · M
  - Điểm sửa dự kiến — Board.tsx → BoardSettingsModal. Cần 19.
  - Nghiệm thu — Dựng archived read-only, restore chỉ đổi cờ, delete yêu cầu tên chính xác, khi xóa chọn đích còn quyền.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-021](04-GAP_REGISTER.md#gap-021) **Dùng cùng điều kiện lọc và preset** · P1 · L
  - Điểm sửa dự kiến — Board.tsx TableSection.tsx → BoardPage. Cần 19,29.
  - Nghiệm thu — Đồng bộ text, assignee, priority, label, due, type, blocked và sort key/title/column/priority/assignee/type/points/due. M preset cá nhân, A thêm/xóa preset board. STOMP giữ sort.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-022](04-GAP_REGISTER.md#gap-022) **Preview và thực hiện thao tác hàng loạt** · P1 · M
  - Điểm sửa dự kiến — TableSection.tsx → BoardTaskPreview. Cần 21,30.
  - Nghiệm thu — Thêm preview, chọn theo trang, move/assign/priority/archive, xác nhận phạm vi, xử lý lỗi từng kết quả và giữ chọn hợp lệ.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-024](04-GAP_REGISTER.md#gap-024) **Điều chỉnh lịch theo khoảng ngày** · P1 · L
  - Điểm sửa dự kiến — KiboCalendar.tsx SprintReview.tsx → BoardTimelineView. Cần 29.
  - Nghiệm thu — Giữ tháng và danh sách mobile, thêm tuần và điều hướng theo production, zoom Timeline, chỉnh start/due hợp lệ, xử lý overflow ngày và task không hạn.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-016](04-GAP_REGISTER.md#gap-016) **Bảo toàn shortcut, theme và ngôn ngữ** · P1 · M
  - Điểm sửa dự kiến — Board.tsx product/index.tsx → I18nProvider. Cần 15,24.
  - Nghiệm thu — Đưa 3 về Timeline, 4 Calendar, tách điều hướng Sprint, thử N và / khi IME, kiểm tra giữ locale/theme sau tải lại và chuỗi lỗi dài.
  - Kiểm tra — axe, phím, zoom và đọc màn hình trên 5 cỡ.
- [ ] [GAP-025](04-GAP_REGISTER.md#gap-025) **Phân tích hiệu suất và tải** · P1 · L
  - Điểm sửa dự kiến — DashboardViews.tsx → BoardReportsPage. Cần 23.
  - Nghiệm thu — Dựng từng chart theo range/sprint, chỉnh ngưỡng task/point, empty và lỗi tải lại giữ bộ lọc.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-026](04-GAP_REGISTER.md#gap-026) **Quản trị quy tắc, mẫu và lịch lặp** · P1 · L
  - Điểm sửa dự kiến — routes.ts Board.tsx → BoardAutomationPage. Cần 11,19,29.
  - Nghiệm thu — Dựng CRUD/toggle rule và execution log, mẫu built-in và custom, recurring cadence bật/tắt. M tạo task từ mẫu nhưng không sửa định nghĩa.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-027](04-GAP_REGISTER.md#gap-027) **Dùng custom fields đúng kiểu** · P1 · M
  - Điểm sửa dự kiến — TaskDetail.tsx → BoardCustomFieldsModal. Cần 11,29.
  - Nghiệm thu — Dựng TEXT NUMBER SELECT DATE, A thêm/sửa/xóa field, M cập nhật giá trị, reject sai kiểu và field vừa mất.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-028](04-GAP_REGISTER.md#gap-028) **Xuất board theo phạm vi** · P1 · S
  - Điểm sửa dự kiến — TableSection.tsx → BoardExportMenu. Cần 19.
  - Nghiệm thu — Thêm CSV/PDF, lựa chọn include archived, trạng thái busy, lỗi giới hạn và retry không tải trùng.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-031](04-GAP_REGISTER.md#gap-031) **Lưu trữ, phục hồi và xóa task** · P1 · M
  - Điểm sửa dự kiến — Inbox.tsx product/index.tsx → ArchivedCardsDrawer. Cần 30.
  - Nghiệm thu — Thêm archive, drawer paging, restore, delete có xác nhận, kiểm tra deep link đã xóa và archive không còn trong active.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-032](04-GAP_REGISTER.md#gap-032) **Quản lý và gán nhiều nhãn** · P1 · M
  - Điểm sửa dự kiến — TableSection.tsx fixtures.ts → BoardLabelsModal. Cần 29.
  - Nghiệm thu — Thêm CRUD tên/màu, attach/detach idempotent, tên trùng hoặc 429 giữ dữ liệu, board archive chặn ghi.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-033](04-GAP_REGISTER.md#gap-033) **Quản lý loại việc, ước lượng và phụ thuộc** · P1 · M
  - Điểm sửa dự kiến — TaskDetail.tsx → TaskDependenciesSection. Cần 29.
  - Nghiệm thu — Hiện issue type, point và blocked count. Thêm/gỡ hai chiều, mở task liên quan, từ chối self/cycle và cập nhật badge.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-034](04-GAP_REGISTER.md#gap-034) **Bảo toàn vòng đời bình luận và reaction** · P1 · L
  - Điểm sửa dự kiến — TaskDetail.tsx CommentReactions.tsx → TaskDetailModal. Cần 11,29.
  - Nghiệm thu — Thử 5.000 và 5.001 ký tự, dựng mention theo workspace, phân trang, gửi lỗi giữ draft, tác giả sửa/xóa, A xóa nhưng không sửa của người khác, phản ứng thêm bỏ đúng count, thử edit conflict.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-035](04-GAP_REGISTER.md#gap-035) **Checklist thủ công và theo dõi** · P1 · M
  - Điểm sửa dự kiến — TaskDetail.tsx suggestions.ts → TaskChecklistSection. Cần 29.
  - Nghiệm thu — Dựng add/edit/reorder/remove/toggle và badge, thử mục 51, subscribe/unsubscribe chính mình và hiển thị danh sách.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-036](04-GAP_REGISTER.md#gap-036) **Quản lý tệp an toàn** · P1 · L
  - Điểm sửa dự kiến — TaskDetail.tsx → TaskAttachmentsSection. Cần 29.
  - Nghiệm thu — Dựng chọn/kéo tệp, quota/type, presign → upload → confirm, retry khi URL hết hạn, preview tải xuống và xác nhận xóa, không giữ URL tạm.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-037](04-GAP_REGISTER.md#gap-037) **Lịch sử thay đổi và người đang xem** · P1 · M
  - Điểm sửa dự kiến — Board.tsx TaskDetail.tsx → TaskActivityHistorySection. Cần 30.
  - Nghiệm thu — Dựng lịch sử theo trang, presence snapshot và event vào/rời, mất kết nối đánh dấu cũ, đổi board bỏ người cũ.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.

**Điều kiện ra pha** — Tất cả thao tác giữ ngữ cảnh sau refresh, edit conflict và retry. Chạy dữ liệu nhiều trang.

## B2 · Sau T-085 · tín hiệu và cá nhân

13 gói · 8 M, 4 L, 1 S

- [ ] [GAP-017](04-GAP_REGISTER.md#gap-017) **Xem việc được giao trên nhiều board** · P1 · M
  - Điểm sửa dự kiến — DashboardViews.tsx → MyTasksPage. Cần 09,15.
  - Nghiệm thu — Giữ My Tasks có workspace, priority, status, due range, sort, page và link board. Hai board, overdue, done và không được giao cho đúng kết quả.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-018](04-GAP_REGISTER.md#gap-018) **Đọc tiến độ và lịch sử board** · P1 · M
  - Điểm sửa dự kiến — DashboardViews.tsx DashboardChart.tsx → BoardProgress. Cần 09,51.
  - Nghiệm thu — Dùng progress theo cửa sổ, activity phân trang, hiện phạm vi và thời điểm, thiếu một nguồn không biến thành 0, drill-down đúng task.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-038](04-GAP_REGISTER.md#gap-038) **Kết nối kho và bàn giao secret một lần** · P1 · M
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Repositories → RepositoryConnectionsPage. Cần 11.
  - Nghiệm thu — Chọn board cùng workspace, nhập repo hợp lệ, lỗi trùng, show/copy URL và secret giả một lần, xoay có xác nhận và hướng dẫn cập nhật, quay lại không lộ.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-039](04-GAP_REGISTER.md#gap-039) **Đọc đúng bằng chứng Git và CI theo task** · P1 · L
  - Điểm sửa dự kiến — TaskDetail.tsx Runs.tsx PipelineEvidence.tsx → TaskGitBadges. Cần 38 hoặc mock Git.
  - Nghiệm thu — Map task-summaries theo batch, activity và PR page, check theo prId. Thử nhiều PR, head mới, provider down, stale, không liên kết, URL không tin cậy.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.
- [ ] [GAP-040](04-GAP_REGISTER.md#gap-040) **Phân cụm lỗi theo repository** · P1 · M
  - Điểm sửa dự kiến — Runs.tsx → CiFailureClustersPanel. Cần 39.
  - Nghiệm thu — Thêm browse theo repository, phân trang, submit failure, hiển thị phương pháp và fallback, chặn sai scope.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-043](04-GAP_REGISTER.md#gap-043) **Tóm tắt task từ thread và Git** · P1 · M
  - Điểm sửa dự kiến — TaskDetail.tsx Triage.tsx → TaskSummarySection. Cần 34,39.
  - Nghiệm thu — Dựng generate/retry, no-input, Git thiếu, chỉnh overview và thêm/bỏ mục cục bộ, discard không ghi task.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-044](04-GAP_REGISTER.md#gap-044) **Đề xuất board và xác nhận lưu** · P1 · L
  - Điểm sửa dự kiến — Board.tsx routes.ts → AiBoardDraftModal. Cần 09.
  - Nghiệm thu — Dựng prompt, sửa và bỏ draft, lỗi schema/timeout, chỉ tạo từ draft sau xác nhận và mở board đúng scope.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-045](04-GAP_REGISTER.md#gap-045) **Suggested fix và checklist đúng attempt** · P1 · L
  - Điểm sửa dự kiến — Triage.tsx suggestions.ts → TaskAiFixSection. Cần 35,39,42.
  - Nghiệm thu — Chọn task/attempt, hiển thị missing/denied/expired và retry theo code, diff null không tạo diff, copy Markdown/MCP theo UUID, checklist đề xuất độc lập và xác nhận ghi từng item, retry chỉ mục lỗi.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-047](04-GAP_REGISTER.md#gap-047) **Đồng bộ inbox của chính user** · P1 · M
  - Điểm sửa dự kiến — Inbox.tsx notices.ts → NotificationBell. Cần 15,30.
  - Nghiệm thu — Dựng load more, retry mark lỗi, unread authoritative, reconnect không trùng eventId. Link referenceId cũ/khác workspace có fallback an toàn.
  - Kiểm tra — Playwright hai phiên, mất mạng và event đảo thứ tự.
- [ ] [GAP-048](04-GAP_REGISTER.md#gap-048) **Chỉ cung cấp hành động lưu được** · P1 · S
  - Điểm sửa dự kiến — Inbox.tsx Triage.tsx → NotificationController. Cần 47.
  - Nghiệm thu — Bỏ hoặc ghi rõ local, không tự tăng server count. Nếu cần persistence, chốt semantics và test đa thiết bị trước khi mở.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-049](04-GAP_REGISTER.md#gap-049) **Điều khiển kênh và phạm vi mute** · P1 · M
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Preferences Inbox.tsx → NotificationSettingsSection. Cần 47.
  - Nghiệm thu — Dựng menu board và task, test mute/unmute, zone sai, preview rỗng, version cũ yêu cầu reload, lưu không làm mất trường push/DND từ M-003.
  - Kiểm tra — Journey cả phím và touch, mock empty/429/5xx và đối chiếu dữ liệu sau mở lại.
- [ ] [GAP-050](04-GAP_REGISTER.md#gap-050) **Quản lý đích và loại sự kiện** · P1 · L
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Channels → WorkspaceWebhookSettingsPage. Cần 11.
  - Nghiệm thu — Thêm label, provider, URL mask và thay URL, chọn CI_FAILURE/PR_OPENED/PR_MERGED/DEADLINE_RISK, disable và delete confirm. Test lỗi không lộ URL, thử lại đúng đích.
  - Kiểm tra — Journey đúng/sai quyền, lỗi và retry, kiểm tra log không chứa secret.
- [ ] [GAP-053](04-GAP_REGISTER.md#gap-053) **Đóng kiểm tra accessibility còn mở** · P2 · M
  - Điểm sửa dự kiến — TableSection.tsx index.css → BoardListView. Cần 55 và UI tương ứng.
  - Nghiệm thu — Đo hit area và khoảng cách, kiểm tra contrast thực và aria-hidden-focus theo từng state. Test Tab ngược, zoom 200%, tooltip, screen reader và reduced motion trên dialog/menu.
  - Kiểm tra — axe, phím, zoom và đọc màn hình trên 5 cỡ.

**Điều kiện ra pha** — Các drill-down đối soát được, API lỗi không tạo thành công giả, kiểm tra tay accessibility có kết luận.

## C · Sau defense · quyết định mở rộng

3 gói · 1 S, 2 M

- [ ] [GAP-052](04-GAP_REGISTER.md#gap-052) **Chốt phạm vi lưu tuỳ biến** · P2 · S
  - Điểm sửa dự kiến — DashboardViews.tsx usePreference → MyTasksPage. Cần 51.
  - Nghiệm thu — Ghi rõ trạng thái cục bộ, tách seen khỏi decision provider. Đổi persona không đổi quyền, đổi account reset tùy chọn.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-056](04-GAP_REGISTER.md#gap-056) **Quyết định đưa API M-003 lên web** · P3 · M
  - Điểm sửa dự kiến — routes.ts WorkspaceSettings.tsx → AuthController. Cần 06–07.
  - Nghiệm thu — Chốt web hay mobile cho từng thao tác. Nếu chọn web, test reauth và không thay đổi phiên ngoài mục tiêu. Preview xem ở luồng mời.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.
- [ ] [GAP-057](04-GAP_REGISTER.md#gap-057) **Chọn phạm vi mobile và inbox mở rộng** · P3 · M
  - Điểm sửa dự kiến — WorkspaceSettings.tsx Inbox.tsx → NotificationDeviceController. Cần 49.
  - Nghiệm thu — Đối chiếu Expo và nhu cầu web. Nếu mở web, test mask device, qua nửa đêm, bypass, scope mute và delete của chính user.
  - Kiểm tra — Owner duyệt ma trận dữ liệu, negative test không phát write ngoài contract.

**Điều kiện ra pha** — Owner chấp nhận local, loại bỏ hoặc duyệt ticket và delta riêng. Không tự bật chức năng mới.

## Điều kiện bàn giao

Mỗi thay đổi được phép sau review cần bằng chứng before/after tích hợp, test keyboard, light/dark, VI/EN, ít nhất desktop và mobile, chạy lại ma trận khi thay shell. Giữ các hành vi COMPLETE trong 03 làm regression. Trước chuyển traffic cần so khớp HTTP và realtime, kiểm tra quyền bằng phiên khác, lỗi từng dịch vụ, feature flag và rollback theo FRONTEND_MIGRATION_PLAN. Không đưa reset seed, impersonation, địa chỉ giả hoặc Demo vào bundle production.
