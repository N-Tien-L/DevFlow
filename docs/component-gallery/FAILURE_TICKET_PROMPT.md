# Prompt tạo ticket phân công xử lý lỗi CI

Dùng skill Trello Management của DevFlow để tạo **một ticket mới** trên board development, trong danh sách Backlog theo quy ước hiện tại. Trước khi ghi, kiểm tra ticket trùng, quy ước đặt tên, mã T-xxx tiếp theo và danh sách đích. Nếu đã có thẻ tương đương, trả link và chỉ rõ khác biệt, không tạo trùng. Không thay đổi thẻ khác, không tự gán thành viên hay deadline, không viết code hoặc sửa OpenSpec. Sau khi tạo, trả mã, URL và checklist đã ghi.

Đọc docs/component-gallery/FAILURE_OWNERSHIP.md và đối chiếu các spec git-actor-attribution, task-pull-request-details, ci-failure-clustering, ai-suggested-fix-and-checklist. Viết mô tả bằng tiếng Việt, dùng tiêu đề và checklist sau.

**Tiêu đề** — [P1] Implement CI Failure Ownership, Handoff & Resolution Workflow

**Mục tiêu** — Khi CI thất bại, nhóm biết ai đang chịu trách nhiệm, ai hỗ trợ và kết quả nào xác nhận đã sửa. Tránh nhận việc trùng hoặc bỏ sót lỗi. GitCI quản lý vòng đời, phối hợp Board, Auth, Notification và frontend. Tách người xử lý khỏi assignee của task. Ví dụ Tien Lam phụ trách T-201, Xuan Le mở PR #142 và được đề nghị xử lý lỗi CI #882.

**Checklist nghiệm thu**

- [ ] Lưu phân công theo workspace, repository và failure cụ thể, liên kết lần chạy gốc. Nhiều task liên kết cùng lỗi dùng chung một trạng thái. Không gán chung cả cluster.
- [ ] Đề xuất theo thứ tự tác giả PR đã xác minh → tác giả commit đã xác minh → assignee đủ quyền → hàng đợi nhóm. Ghi rõ lý do. Nếu nhiều ứng viên ngang nhau, đưa vào hàng đợi. Không tự ghi đè người đã nhận.
- [ ] Phân biệt chưa phân công, chờ tiếp nhận, đang xử lý, chờ CI xác nhận và đã giải quyết. Cho thành viên đủ quyền nhận ca trống. Khi hai người cùng nhận chỉ một người thành công, người còn lại thấy trạng thái mới.
- [ ] Người phụ trách có thể yêu cầu hỗ trợ hoặc đề nghị chuyển giao. Hỗ trợ không đổi chủ. Người cũ vẫn chịu trách nhiệm tới khi người mới đồng ý. Cho từ chối hoặc huỷ đề nghị, kiểm tra đúng tác nhân.
- [ ] Chỉ xác nhận đã giải quyết khi có kết quả mới hơn, đúng repository, PR hoặc nhánh, commit sửa và check liên quan. Nếu thất bại tiếp thì quay lại đang xử lý. Bỏ qua webhook cũ, trùng, bị huỷ, skipped hoặc check khác. Không tự đóng task.
- [ ] Kiểm tra membership và quyền ghi phía server ở mỗi thao tác. Không cấp thêm quyền Git hoặc MCP. Lưu lịch sử tác nhân, thời điểm, lý do, trạng thái trước và sau. Không lưu log CI nhạy cảm vào lịch sử.
- [ ] Sau commit, gửi thông báo đúng đối tượng, chống trùng và đồng bộ STOMP. Dashboard, chi tiết task, tab AI và inbox hiển thị nhất quán sau reconnect.
- [ ] UI theo gallery. Trên desktop đặt CI và Phụ trách xử lý cùng hàng, phần phân tích AI bên dưới. Mobile xếp dọc. Hỗ trợ VI/EN, Light/Dark, bàn phím, loading, lỗi, retry, chỉ đọc và xung đột. Không đưa bộ đổi vai, chọn nguồn hay nút giả lập CI vào production.
- [ ] Kiểm thử quyền chéo workspace, tranh chấp, chuyển giao, webhook sai thứ tự, thông báo, realtime và luồng đầu cuối. Giữ nguyên checklist AI, sao chép MCP và Markdown.

**Liên quan** — T-059 gom nhóm lỗi, T-060 đề xuất AI, T-061 thông tin PR/check, T-080 xử lý log, M-006 inbox mobile. Liên kết các thẻ từ mô tả ticket mới. Không mở rộng phạm vi các thẻ cũ.

**Cần chốt trong OpenSpec trước khi triển khai** — quyền can thiệp của trưởng nhóm, xử lý khi người phụ trách rời workspace, thời hạn chờ tiếp nhận và cách đối chiếu lần chạy xác nhận khi PR có nhiều workflow. Ghi rõ đây là đề xuất, chưa triển khai production.
