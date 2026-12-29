chain('mono',[
 ['Ứng dụng khách','Giao diện gửi yêu cầu đến một ứng dụng backend.','Mọi miền nghiệp vụ chạy trong cùng một tiến trình.','blue'],
 ['backend/app','Năm module có ranh giới rõ ràng trong một ứng dụng Spring Boot.','Mỗi module quản lý các bảng được giao.','purple','5 module nghiệp vụ'],
 ['PostgreSQL','Dữ liệu của năm module nằm trong một database chung.',null,'green','1 database']
])
chain('split',[
 ['Web và mobile','Hai nền tảng cùng truy cập một điểm vào.','Gateway tiếp nhận yêu cầu của ứng dụng khách.','blue'],
 ['Gateway','Định tuyến yêu cầu đến dịch vụ phụ trách.','Chuyển tiếp yêu cầu qua mạng đến đúng dịch vụ.','purple','Điểm vào chung'],
 ['5 dịch vụ độc lập','Mỗi dịch vụ chạy riêng và quản lý một database.',null,'green','5 database PostgreSQL']
])
branches('services',['Web và mobile','Hai ứng dụng cùng sử dụng hệ thống backend.','blue'],['Gateway','Chuyển yêu cầu tới dịch vụ sở hữu nghiệp vụ.','purple'],[
 ['Auth','DB Auth','Quản lý tài khoản, xác thực, phiên và quyền thành viên.','Chuyển yêu cầu xác thực đến Auth.'],
 ['Board','DB Board','Quản lý bảng, cột và thẻ công việc.','Chuyển thao tác trên bảng đến Board.'],
 ['GitCI','DB GitCI','Quản lý tích hợp Git và dữ liệu bản dựng.','Định tuyến yêu cầu tích hợp Git đến GitCI.'],
 ['AI','DB AI','Quản lý trợ lý và dữ liệu xử lý AI.','Chuyển yêu cầu trợ lý đến AI.'],
 ['Notification','DB Notification','Quản lý hộp thư, thông báo và trạng thái đã đọc.','Chuyển yêu cầu hộp thư đến Notification.']
])
strip('sync',[
 ['Dịch vụ cần đọc','Cần kết quả để tiếp tục xử lý.','Gọi API của dịch vụ đang quản lý thông tin.'],
 ['HTTP nội bộ','Yêu cầu qua mạng có giới hạn thời gian chờ.','Chuyển truy vấn đến đúng dịch vụ.'],
 ['Dịch vụ sở hữu','Kiểm tra quyền truy cập và đọc dữ liệu cục bộ.','Gửi phản hồi về bên gọi.'],
 ['Trả kết quả','Bên gọi nhận dữ liệu hoặc xử lý lỗi theo hợp đồng.']
])
strip('async',[
 ['Dịch vụ phát','Ghi nhận thay đổi nghiệp vụ.','Lưu sự kiện cùng giao dịch với thay đổi cần thông báo.'],
 ['Outbox','Nơi lưu sự kiện đang chờ chuyển đi.','Tiến trình phát gửi những sự kiện đã lưu sang broker.'],
 ['RabbitMQ','Tiếp nhận thông điệp và chuyển đến hàng đợi.','Dịch vụ đăng ký nhận thông điệp để xử lý.'],
 ['Dịch vụ nhận','Xử lý theo nghiệp vụ riêng và kiểm soát thông điệp trùng.']
])
