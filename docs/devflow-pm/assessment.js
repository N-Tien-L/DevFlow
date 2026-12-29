strip('trace',[
 ['Trello','Ghi yêu cầu, người phụ trách và trạng thái.','Chuyển yêu cầu thành hành vi có thể kiểm tra.'],
 ['OpenSpec','Lưu đặc tả và các quyết định thiết kế.','Gắn đặc tả với phần triển khai qua mã ticket.'],
 ['Git và PR','Ghi lại các thay đổi và phiên bản tích hợp.','Đối chiếu PR với kết quả kiểm tra trên đúng commit.'],
 ['CI và kiểm thử','Lưu kết quả kiểm tra tự động và kịch bản thực tế.','So sánh hành vi đã xác minh với mục tiêu của ticket.'],
 ['Nghiệm thu','Ghi nhận kết quả đạt và phần cần xử lý thêm.']
])
branches('improve',['Rà soát cuối kỳ','Đối chiếu số liệu với mã nguồn và tình trạng thực tế của sản phẩm.','purple'],['Chọn vấn đề cần xử lý','Ưu tiên các chênh lệch ảnh hưởng tiến độ, chất lượng và khả năng bàn giao.','gold'],[
 ['Tiến độ','Checklist theo đầu ra','Tách ticket lớn thành từng phần có thể xác nhận.','Chọn phần việc khó theo dõi trên Trello.','Đối chiếu kết quả kiểm thử với từng đầu ra.'],
 ['Chất lượng','Review có bằng chứng','Ghi rõ nhận xét trên phiên bản mã đã kiểm tra.','Xác định PR cần phê duyệt của đồng đội.','Kiểm tra tình trạng xử lý phản hồi.'],
 ['Bàn giao','Phiên bản có thể dựng lại','Lưu bản dựng và kết quả kiểm tra tương ứng.','Chọn phiên bản dự kiến dùng để demo.','Thử dựng lại và diễn tập phục hồi.']
],['Đánh giá lại ở kỳ sau','So sánh kết quả mới với các hạn chế đã ghi nhận ở kỳ trước.','green'])
strip('learn',[
 ['Cam kết','Xem mục tiêu và tiêu chí đã thống nhất trong sprint.','Xác định những gì cần chứng minh.'],
 ['Kết quả thực tế','Đối chiếu phiên bản chạy được với cam kết.','Tìm phần chưa đáp ứng hoặc chưa có bằng chứng.'],
 ['Chênh lệch','Ghi rõ việc chưa xong và trở ngại liên quan.','Chọn hành động và giao người chịu trách nhiệm.'],
 ['Điều chỉnh kế hoạch','Cập nhật ưu tiên, kế hoạch kiểm tra và thời điểm rà soát lại.']
])
