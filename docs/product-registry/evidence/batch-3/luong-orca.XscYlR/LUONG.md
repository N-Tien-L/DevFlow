# Batch 3 qua 14 ảnh trên Product Prototype

Ảnh chụp trực tiếp từ Orca, giao diện EN. Hành trình dùng dữ liệu mẫu. Platform bắt đầu với 15 task đang hoạt động.

## Tìm việc và mở đúng board

### 1. Dashboard C

Bấm **View my tasks** để mở danh sách việc của mình. Widget **My work** vẫn ở Dashboard để xem nhanh.

![Dashboard C với nút View my tasks](01-dashboard.png)

### 2. My Tasks

Trang này gom việc được giao cho mình từ các board có quyền truy cập. Dùng Workspace, Priority, Status và khoảng hạn để thu hẹp. Bấm tên task để xem chi tiết, hoặc bấm tên board bên phải để mở Kanban của board đó.

![Danh sách My Tasks có liên kết board](02-my-tasks.png)

### 3. Chi tiết T-201

Bấm **T-201** để kiểm tra đúng task. Bấm **Back** của trình duyệt để trở lại My Tasks. Focus quay về dòng T-201, giúp tiếp tục bằng bàn phím từ đúng chỗ. Sau đó bấm **Platform** ở dòng này.

![Chi tiết T-201 mở từ My Tasks](03-task-detail.png)

### 4. Platform Kanban

Task được chia theo cột. Từ đây có thể di chuyển từng thẻ hoặc bấm **List** để chuyển sang Backlog và thao tác nhiều thẻ.

![Kanban của Platform trong shell Prototype](04-kanban.png)

## Hai điều khiển ngay trên board

### 5. Board settings

Ở đây có tên và mô tả board, quản lý cột và thao tác vòng đời. WIP là giới hạn mềm. Di chuyển vào cột đã đủ WIP vẫn được thực hiện và có cảnh báo. Lưu trữ board khóa các thao tác ghi. Xóa board yêu cầu nhập đúng tên.

![Hộp thoại cài đặt board](05-board-settings.png)

### 6. Filters

Dùng tiêu chí chung cho Kanban và Backlog của cùng board. Lưu bộ lọc cá nhân nếu cần dùng lại. Preset **Board** là bộ lọc dùng chung và yêu cầu ADMIN hoặc OWNER.

![Hộp thoại bộ lọc và preset](06-board-filters.png)

## Xử lý nhiều task và kiểm tra kết quả

### 7. Chọn task trong Backlog

Trong **List**, tìm T-201 và chọn dòng đó. Đổi tìm kiếm sang T-198 rồi chọn thêm T-198. Bảng lúc này chỉ hiện một dòng khớp bộ lọc, nhưng bộ đếm toàn bảng vẫn ghi **2 task đã chọn**.

![Backlog đang lọc T-198 và có hai task được chọn](07-backlog-selection.png)

### 8. Xem trước phạm vi

Chọn **Archive → Preview**. Hộp thoại ghi rõ **Platform · 2 · archive** và liệt kê T-201, T-198. Bật **Simulate one task failing** để tái hiện lỗi ở mục thứ hai. Dữ liệu thay đổi khi bấm **Confirm**.

![Hộp thoại xác nhận lưu trữ hai task](08-bulk-preview.png)

### 9. Thành công một phần

**T-201 · Succeeded** cho biết T-201 đã được lưu trữ. **T-198 · TEMPORARILY_UNAVAILABLE** cho biết T-198 chưa đổi. Chỉ T-198 còn được chọn để có thể gửi lại riêng.

![Kết quả từng task sau lượt đầu](09-partial-result.png)

### 10. Đối chiếu tiến độ và lịch sử

Mở **Progress and activity**. Platform còn **14 task đang hoạt động**, giảm một so với lúc bắt đầu. Lịch sử có dòng archive T-201. Khoảng thời gian dùng để lọc lịch sử của board này.

![Platform còn 14 task đang hoạt động](10-progress-after-partial.png)

### 11. Xem tập task được đếm

Bấm **View tasks**. Backlog hiển thị tập **14 task** đứng sau con số vừa xem. **Return to filters** đưa bảng về bộ lọc trước đó.

![Danh sách làm nguồn cho bộ đếm 14 task](11-drill-down.png)

### 12. Gửi lại mục lỗi

Bấm **Preview** lần nữa. Phạm vi còn **Platform · 1 · archive**, chỉ có T-198. Bấm **Confirm** để gửi lại đúng mục này.

![Preview retry chỉ có T-198](12-retry-preview.png)

### 13. Kết quả cuối trên Platform

Sau retry, Platform còn **13 task đang hoạt động**. Lịch sử ghi cả T-198 và T-201 đã được lưu trữ.

![Tiến độ và lịch sử sau retry](13-progress-after-retry.png)

### 14. Quay lại My Tasks

Mở lại **My Tasks** từ sidebar. T-201 và T-198 đã ra khỏi danh sách việc đang hoạt động. Các task được giao khác từ Platform và Mobile vẫn xuất hiện theo bộ lọc và trang đang chọn.

![My Tasks sau khi hai task được lưu trữ](14-return-my-tasks.png)
