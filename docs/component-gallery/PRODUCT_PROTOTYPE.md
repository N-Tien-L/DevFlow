# Duyệt DevFlow trong một ngày làm việc

[Mở Dashboard](http://127.0.0.1:4180/#product/dashboard) · [Kết quả kiểm thử và ảnh](evidence/product/README.md) · [Đối chiếu nghiệp vụ](PRODUCT_GAPS.md) · [Gallery gốc](http://127.0.0.1:4180/#board) · [Danh mục màn hình](PROTOTYPE_REGISTRY.md)

Dữ liệu mẫu là 15 công việc của **DevFlow → Platform**, Sprint 14 từ 16 đến 30/12/2026. Ngày hiện tại trong lịch là 16/12/2026. Tien Lam là người xem. CI #882 thuộc PR #142 trên T-201. Xuan Le là tác giả PR và là người đầu tiên được đề nghị xử lý lỗi. Mọi dữ liệu và hành động đều cục bộ.

Khi cần khởi động lại, chạy trong `docs/component-gallery/` với dependency của gallery đã cài sẵn.

```sh
npm run dev -- --strictPort
```

## Bắt đầu từ một URL

Chọn **Demo** trên Dashboard để đổi tình huống. Phần truy cập nằm trên cùng, sau đó là vai trò, sự kiện và phiên đăng nhập. Persona trên Dashboard, vai CI và quyền thành viên là ba điều khiển riêng. Nút **Về thư viện thành phần** kết thúc phiên mẫu. Từ gallery, chọn **Mở prototype** hoặc **Prototype** trên điện thoại.

| Mục tiêu | Lối vào và kết quả cần quan sát |
|---|---|
| Đăng nhập | Demo → Đăng nhập → điền mẫu và xác nhận challenge. Dùng tùy chọn mô phỏng để thử MFA hoặc lỗi. |
| Onboarding | Demo → Người dùng mới → đăng ký → xác minh → tạo workspace → tạo board. Kiểm tra mẫu cột, bảng trống và lỗi tạo một phần. Thêm thẻ, đổi tiêu đề, chuyển cột rồi thử Back và Forward với hai board. |
| Lời mời | Demo → Nhận lời mời → xác thực → quay về lời mời. Kiểm tra thao tác lặp không nhân đôi thành viên. |
| Tài khoản | Menu cá nhân → Tài khoản. Xem liên kết GitHub, MFA, phiên, PAT giả lập, hủy xóa và điều hướng tới cài đặt thông báo. |
| Khôi phục phiên | Demo → Hết phiên sau 8 giây → mở task → đăng nhập lại. Kiểm tra đúng task. Thử thêm gia hạn sau 3 giây. |

Board vừa tạo dùng chung Kanban với board mẫu. Dữ liệu và thao tác nằm trong phiên của từng workspace và board. Trên board mới, chọn tiêu đề để sửa hoặc dùng nút ⇄ để chuyển cột. Dùng [board mẫu](http://127.0.0.1:4180/#product/board) khi muốn duyệt chi tiết đầy đủ, PR và CI. Xem [kết quả đợt 1.5](audit/11-BATCH_1_5_REVIEW.md).

Mỗi phiên mô phỏng một danh tính tại một thời điểm. Đăng xuất khóa truy cập. Đăng nhập lại tiếp tục với cùng dữ liệu và MFA của danh tính đó. Để bắt đầu lại, chọn **Đặt lại demo**. Reload xóa thay đổi trong bộ nhớ nhưng không xóa khóa đăng xuất của tab. Tên và mật khẩu nhập thử chỉ nên dùng dữ liệu giả.

## Ba vòng duyệt

### 1. Nhận ca CI và theo dõi đến khi đạt

1. Ở **Tổng quan**, thử **Trưởng nhóm**, lọc theo một cột, rồi trở về **Lập trình viên**. Trong **Tuỳ chỉnh**, ẩn hoặc hiện hàng chờ review và hoạt động nhóm.
2. Mở chuông, chọn **CI #882 thất bại trên PR #142**. Số chưa đọc giảm từ 4 xuống 3. Chọn các bước của pipeline và bung **Nhật ký kết nối STOMP**. So sánh hai mốc 119 ms và 207 ms.
3. **Nhận xử lý** bằng vai CI Xuan Le. Nhờ Anh Ly hỗ trợ rồi **Chuyển giao** cho Minh Khoa. Trước khi có xác nhận, Xuan Le vẫn chịu trách nhiệm. Vào **Demo → Thao tác CI với vai → Minh Khoa**, chọn **Đồng ý nhận**. Mở **Xem công việc** để đối chiếu Tien Lam vẫn phụ trách T-201.
4. Chọn **Phân tích bằng AI**. Dùng **Demo → AI quá thời gian**, đợi báo lỗi rồi **Thử lại**. Xem diff, chọn một đề xuất và thêm vào checklist. Nút sao chép dùng clipboard của trình duyệt, có văn bản để chọn thủ công nếu bị chặn. Lệnh MCP chỉ là chuỗi mẫu.
5. Mở **Xem thông báo**, tìm “checklist”, chọn dòng mới rồi **Xem công việc**. Đánh dấu một mục, thử trả lời, đóng bằng Esc. Hộp thư giữ truy vấn. Trên màn hẹp, nội dung mở dưới dòng đã chọn.
6. Quay lại **Phân tích AI → Chờ CI xác nhận**. Chọn **Demo → CI thất bại** cho #883. Gửi lại bằng **Chờ CI xác nhận**, rồi **Demo → CI đạt** cho #884. Đối chiếu lịch sử, Dashboard và thông báo. Dòng cũ ghi sự kiện tại thời điểm phát sinh.

### 2. Từ Kanban đến lịch

1. Vào **Bảng Kanban**. Nhấn N hoặc **Tạo công việc**, nhập tiêu đề. Kéo thân thẻ sang **Đang làm**. Có thể giữ phần mã trên thiết bị cảm ứng, dùng nút chuyển cột hoặc nhấn Space, phím mũi tên, Space. Esc huỷ kéo.
2. Bấm thân thẻ, đặt hạn 22/12. Task mới chưa có PR. Đóng rồi tìm theo mã hoặc tiêu đề trong **Danh sách công việc**. Thử sắp xếp và bật tắt cột.
3. Trong **Lịch**, chọn ngày 22, mở task, sửa tiêu đề rồi đóng. Kiểm tra ngày, vị trí và focus. Đổi hạn sang ngày 23 để thấy task chuyển ngày. Mở **Sprint** để xem thời gian dự kiến. Trên điện thoại, Sprint dùng danh sách.

### 3. Kiểm tra phạm vi và thông báo

- Ctrl/Cmd K tìm T-198 hoặc tên màn hình. Tại Kanban, / đưa focus vào ô lọc, 1–4 chuyển Kanban, danh sách, Sprint, lịch và ? mở trợ giúp. Phím tắt bỏ qua ô nhập và sự kiện đang ghép ký tự.
- Đặt bộ lọc rồi chọn bảng **Mobile**, sau đó workspace **Studio → Design**. Hai phạm vi này có trạng thái trống, không có thông báo hay thao tác quản trị mẫu. Quay lại Platform để tiếp tục. Trên điện thoại mở menu góc trái.
- **Cài đặt → Thông báo cá nhân**. Bỏ chọn nhắc tên trong app, lưu rồi chọn **Demo → Phát lượt nhắc · T-204**. Bật lại và lưu để nhận lần kế tiếp. Nếu đã tắt theo T-204, bật lại ở hộp thư trước.
- **Demo → Đổi sang thành viên** giới hạn thay đổi kênh, thành viên và kho mã. Vai này độc lập với vai thao tác CI và bố cục Trưởng nhóm. Đổi lại chủ workspace để thử mời, thay quyền, kết nối kho và xoay khoá giả.
- **Demo → Gây lỗi lần gửi thử CI tiếp theo**, chọn kênh đang bật, **Gửi thử** rồi **Thử lại** để xem 503 và 200. **Demo → Mất kết nối hộp thư** giữ dữ liệu đang đọc. Chọn liên kết lưu trữ T-208, thử đồng bộ lại và kiểm tra cảnh báo.

## Đường dẫn và phiên

| Màn hình | Đường dẫn |
| --- | --- |
| Tổng quan C | [dashboard](http://127.0.0.1:4180/#product/dashboard) |
| Kanban A | [board](http://127.0.0.1:4180/#product/board) |
| Chi tiết A trên màn nguồn | [board/task/T-201](http://127.0.0.1:4180/#product/board/task/T-201) |
| Danh sách A | [backlog](http://127.0.0.1:4180/#product/backlog) |
| Kế hoạch | [calendar](http://127.0.0.1:4180/#product/calendar) · [sprint](http://127.0.0.1:4180/#product/sprint) |
| CI và AI | [triage](http://127.0.0.1:4180/#product/triage) |
| Thông báo | [notifications](http://127.0.0.1:4180/#product/notifications) |
| Cài đặt | [settings](http://127.0.0.1:4180/#product/settings) |
| Phạm vi phụ | [Mobile](http://127.0.0.1:4180/#product/mobile/board) · [Studio](http://127.0.0.1:4180/#product/studio/board) |

- Một phiên dùng chung tồn tại khi chuyển giữa các route sản phẩm. Back/Forward đi theo trang và modal. Bộ lọc và thao tác chỉnh sửa không tạo bước lịch sử riêng. Đường dẫn trực tiếp có dạng `#product/<trang>/task/<mã>`. Khi không còn phần tử mở, focus trở về ngày, tìm kiếm hoặc vùng nội dung.
- Đóng link dán trực tiếp giữ trang nguồn. ID không tồn tại hoặc không thuộc bảng trả về trang nguồn kèm cảnh báo. Route lạ về Dashboard. Mã task mới chỉ tồn tại trong phiên.
- **Demo → Đặt lại phiên mẫu** khôi phục Platform, 15 task và 4 thông báo chưa đọc, giữ ngôn ngữ và giao diện. Rời sản phẩm về gallery cũng kết thúc phiên dữ liệu. Tải lại khởi tạo mẫu ở route hiện tại, tiếng Việt mặc định. Theme dùng chung với gallery và được lưu trên trình duyệt.
- Đây là mô phỏng UI, không có xác thực, bảo mật phân quyền, đồng bộ nhiều người, gửi thật, lưu phía máy chủ hay phân tích AI thật. Phạm vi trống dùng để kiểm tra điều hướng và cách ly. Không nhập dữ liệu nhạy cảm.

## Nội dung cần duyệt

Kiểm tra cảm giác liền mạch giữa các màn, cách quay lại nguồn, độ rõ của hai vai xử lý CI và phụ trách task, cùng việc đặt hai chế độ lịch trong nhóm Kế hoạch. Các phương án A/B gốc vẫn có trong gallery.

### Duyệt PR và phản hồi bình luận

Phân tích AI mặc định lọc PR có CI thất bại theo lần chạy mới nhất. Chọn [PR #142](http://127.0.0.1:4180/#product/triage/142) để xem log và xử lý lỗi. Bộ lọc Đạt có PR #138 và #139 với tóm tắt thay đổi. Khi chạy lại, mục Tất cả hiển thị cả CI đang chạy.

Trong T-201, thử thêm 👀 vào bình luận của Xuan Le rồi di chuột lên số đếm để xem người phản hồi. Bấm lại để gỡ phần của mình.

### Lịch sử CI và bản sửa

Ở PR #142, phân tích CI #882, thêm một mục vào checklist rồi chọn **Nhận xử lý** và **Chờ CI xác nhận**. Mở **Demo** để chọn kết quả. Nếu #883 thất bại, có thể phân tích lại riêng cho #883. Khi CI đạt, mở lại PR từ bộ lọc **Đạt**.

Mỗi lần gửi sửa lưu người gửi, thời điểm, trạng thái phân tích, các quyết định về checklist và kết quả CI kế tiếp trong phiên demo. Mở từng dòng lịch sử để đối chiếu. Các lần thất bại dùng cùng tình huống STOMP mô phỏng. Diff minh họa đề xuất AI, chưa có dữ liệu thay đổi mã thực tế. Tải lại trang sẽ đặt lại phiên.
