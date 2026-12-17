# Phân công xử lý lỗi CI

**Đề xuất ticket mới · GitCI · chưa tạo.** Một người chịu trách nhiệm cho một lỗi cụ thể, kể cả khi có nhiều task liên kết. Đề nghị chuyển giao cần được người nhận xác nhận. Không đổi assignee của task.

## Duyệt trong gallery

Mở [Phân tích AI](http://127.0.0.1:4180/#triage), tìm **Phụ trách xử lý** cạnh CI trên desktop hoặc dưới log khi màn hình hẹp. T-201 giao Tien Lam. Trong tình huống mặc định, Xuan Le mở PR #142 và được đề nghị xử lý CI #882.

1. Chọn **Nhận xử lý**, nhờ Anh Ly hỗ trợ. Kiểm tra người phụ trách vẫn là Xuan Le.
2. Chuyển giao cho Tien Lam. Đổi **Thao tác với vai trò** sang Tien Lam. Thử từ chối, quay về Xuan Le để gửi lại hoặc đồng ý nhận ngay. Trong lúc chờ, người cũ vẫn chịu trách nhiệm.
3. Chọn **Chờ CI xác nhận** và thử CI thất bại. Gửi lại rồi chọn CI đạt. Mở lịch sử, [Dashboard C](http://127.0.0.1:4180/#dashboard) và [thông báo](http://127.0.0.1:4180/#notifications) trong cùng tab. Log #882 là bằng chứng gốc, lần chạy xác nhận có số mới.
4. **Thử lại tình huống** chỉ đặt lại phân công và lịch sử tại khối này. Thông báo cũ vẫn còn. Chọn nguồn khác để giả lập chỉ biết tác giả commit, chỉ biết assignee hoặc chưa tìm được người phù hợp. Trường hợp cuối, đổi vai rồi nhận từ hàng đợi.

Dữ liệu mẫu của một failure chia sẻ trong phiên. Đổi vai chỉ đổi tác nhân tại khối mô phỏng. Hộp thư chung ghi sự kiện để duyệt, chưa định tuyến theo tài khoản. Không gọi GitHub, MCP hoặc phát sự kiện thật. Nút kết quả CI chỉ dùng trong demo. Chưa kiểm chứng tranh chấp nhiều phiên, phân quyền thật, tính đúng đắn khi đối chiếu webhook và danh tính.

## Vì sao tách ticket

| Phạm vi liên quan | Ranh giới |
| --- | --- |
| [T-059](https://trello.com/c/jCCpHxv2) · [spec](../../openspec/specs/ci-failure-clustering/spec.md) | Gom các lỗi tương tự vào cluster. Một cluster có thể liên quan nhiều PR và nhiều người. |
| [T-060](https://trello.com/c/49s97CyY) · [spec](../../openspec/specs/ai-suggested-fix-and-checklist/spec.md) | Đề xuất sửa, checklist, MCP. Có thể nhận việc trước khi có AI. |
| [T-061](https://trello.com/c/6Jdem5C3) · [spec](../../openspec/specs/task-pull-request-details/spec.md) | Tra cứu review và checks. Có thể hiển thị người phụ trách sau khi có API. |
| [M-006](https://trello.com/c/ebtK4Nse) | Inbox mobile là nơi nhận và mở sự kiện. |
| [T-080](https://trello.com/c/ahV3zlIs) | Chất lượng log, tóm tắt và clustering. |

Đối chiếu bằng tìm kiếm Trello và spec trong repo, chưa khẳng định bao phủ mọi thẻ. [Git actor attribution](../../openspec/specs/git-actor-attribution/spec.md) cung cấp cơ sở nhận diện người mở PR. Cần kiểm tra riêng khả năng truy xuất lịch sử và ánh xạ tác giả commit. Người merge hoặc người bấm chạy lại CI không mặc nhiên là người sửa.

## Tiêu chí đề xuất cho OpenSpec

- GitCI lưu trách nhiệm theo workspace, repository, failure và liên kết tới lần chạy gốc. Ưu tiên tác giả PR đã xác minh, tiếp đến tác giả commit xác minh được, assignee đủ điều kiện rồi hàng đợi. Khi có nhiều ứng viên ngang nhau, đưa vào hàng đợi. Ghi lý do đề xuất, không ghi đè lựa chọn thủ công.
- Thành viên đủ quyền nhận ca trống. Người phụ trách yêu cầu hỗ trợ, chuyển giao hoặc huỷ đề nghị. Chỉ người nhận mới đồng ý hay từ chối. Xác định quyền điều phối của trưởng nhóm và xử lý khi chủ cũ rời workspace trước khi triển khai.
- Hai người cùng nhận chỉ một người thành công. Kiểm tra phiên bản khi ghi, chống lặp thao tác, lưu lịch sử tác nhân, thời gian và trạng thái. Thông báo đúng người và đồng bộ STOMP sau commit.
- Chỉ kết quả mới hơn của đúng repo, PR, nhánh sửa và check liên quan mới được xác nhận. CI thất bại trả về đang xử lý. Bỏ qua sự kiện cũ, trùng, huỷ, bỏ qua hoặc khác check. Không tự đóng task khi CI đạt.
- Phân biệt rõ người phụ trách task, tác giả PR, người hỗ trợ và người xử lý. Hỗ trợ trạng thái chỉ đọc và xung đột. Không trao thêm quyền Git hoặc MCP do nhận việc.
- Tách giao diện web và mobile thành việc con dùng chung hợp đồng. Chốt trước khi làm thật việc có cho phép chuyển giao trước khi nhận, ai được can thiệp và khi nào cần báo trưởng nhóm.

[Kiểm thử](tests/ownership.mjs) · [Desktop](evidence/review/ownership/1440.png) · [Mobile](evidence/review/ownership/390.png)

[Prompt tạo ticket](FAILURE_TICKET_PROMPT.md) · [Trước phân tích](evidence/review/triage-layout/1440-light-initial.png) · [Sau phân tích](evidence/review/triage-layout/1440-light-ready.png)
