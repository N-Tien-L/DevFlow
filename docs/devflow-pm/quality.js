strip('accept',[
 ['Ticket','Thẻ nêu mục tiêu, người phụ trách và kết quả cần đạt.','Làm rõ điều kiện chấp nhận cùng người phụ trách.'],
 ['Đặc tả','OpenSpec mô tả hành vi và các trường hợp cần kiểm tra.','Chuyển tiêu chí thành thao tác và kết quả mong đợi.'],
 ['Ca kiểm thử','Xác định đầu vào, thao tác, kết quả mong đợi và tình huống lỗi.','Chạy kiểm thử trên đúng phiên bản cần đánh giá.'],
 ['Bằng chứng','Lưu lại kết quả thực tế, phiên bản và những kiểm tra chưa chạy.','Đối chiếu kết quả với yêu cầu ban đầu.'],
 ['Nghiệm thu','Người phụ trách xác nhận phạm vi đạt yêu cầu hoặc trả lại để sửa.']
])
branches('localTests',['Thay đổi mã nguồn','Xác định chức năng, dữ liệu và các thành phần có thể bị ảnh hưởng.','purple'],['Kiểm thử phần vừa sửa','Chạy các ca thử liên quan trước khi kiểm tra phạm vi rộng hơn.','blue'],[
 ['Backend','Logic và dữ liệu','Kiểm tra dịch vụ, ràng buộc và tính nhất quán dữ liệu.','Chọn bộ test của module bị ảnh hưởng.','Đối chiếu lỗi và kết quả kiểm thử tích hợp.'],
 ['Kiến trúc','Ranh giới module','Kiểm tra phụ thuộc giữa các dự án Gradle và quy tắc truy cập.','Xác định module và hợp đồng liên quan.','Sửa các phụ thuộc sai trước khi tích hợp.'],
 ['Frontend','Giao diện và bản dựng','Kiểm tra thao tác người dùng và cách xử lý lỗi từ API.','Chọn các luồng giao diện liên quan.','Tập hợp kết quả lint, test và build.']
],['Đối chiếu kết quả','Kiểm tra lại những phần bị ảnh hưởng sau khi sửa và ghi kết quả trên cùng phiên bản.','green'])
diagram('reviewFlow',[
 [['Code và kiểm thử local','Nếu cần sửa, cập nhật nhánh hiện tại và chạy lại test.','purple']],
 [['Pull request vào develop','PR nêu thay đổi, rủi ro, ticket và cách kiểm tra.','blue']],
 [['CI tự động','Chạy kiểm tra bằng GitHub Actions theo phạm vi.','blue'],['Code review','Đọc thay đổi và xác nhận các vấn đề cần xử lý.','gold']],
 [['Đạt yêu cầu?','Xem kết quả CI, phản hồi và tiêu chí nghiệm thu.','decision']],
 [['Gộp vào develop','Bản tích hợp sẽ được kiểm tra tiếp trước khi bàn giao.','green']]
],[[0,1,'Đẩy commit lên nhánh và mở hoặc cập nhật PR.'],[1,2,'GitHub Actions chạy trên phiên bản mới.'],[1,3,'Đồng đội xem diff và bằng chứng kiểm thử.'],[2,4,'Kiểm tra các job bắt buộc và phần bị bỏ qua.'],[3,4,'Xác nhận phản hồi đã được giải quyết.'],[4,0,'Sửa lỗi và chạy lại kiểm tra trên cùng nhánh.','retry'],[4,5,'Gộp phiên bản đáp ứng yêu cầu.','pass']])
strip('release',[
 ['Bản tích hợp','Chốt mã commit và môi trường sẽ thử.','Dựng môi trường với đúng cấu hình dự kiến.'],
 ['Smoke test','Kiểm tra nhanh các chức năng thiết yếu.','Nếu hệ thống sẵn sàng, thử luồng người dùng đầy đủ.'],
 ['E2E','Đi qua giao diện, API và các dịch vụ liên quan.','Sau khi có thay đổi, chạy lại các luồng quan trọng.'],
 ['Hồi quy','Xác nhận tính năng cũ vẫn hoạt động.','Ghi lại các lỗi còn mở và giới hạn kiểm thử.'],
 ['Bàn giao','Người phụ trách xem xét kết quả trước khi quyết định phát hành.']
])
