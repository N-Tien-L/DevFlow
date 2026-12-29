diagram('team',[
 [['Tiên · Xác định mục tiêu','Chọn ticket, chốt đầu ra và quyết định phạm vi được giao cho AI.','human']],
 [['Agent điều phối','Lập phương án chia việc và chỉ phân công khi được duyệt.','lead']],
 [['Backend','Triển khai logic nghiệp vụ và test trong module được giao.','work','Dữ liệu và nghiệp vụ'],
  ['Frontend','Triển khai giao diện theo hợp đồng API đã thống nhất.','work','Giao diện và tương tác'],
  ['QA','Đối chiếu hành vi thực tế với tiêu chí nghiệm thu.','work','Kịch bản kiểm thử']],
 [['Điều phối · Tích hợp','Kiểm tra thay đổi trên đĩa, ghép các phần và chạy kiểm tra toàn bộ.','lead']],
 [['Reviewer độc lập','Đọc yêu cầu, diff và cách tái hiện, sau đó ghi nhận vấn đề cần sửa.','test']],
 [['Tiên · Nghiệm thu','Kiểm tra bằng chứng và quyết định bước bàn giao.','human']]
],[
 [0,1,'Tiên giao mục tiêu và giới hạn quyền thực hiện.'],
 [1,2,'Giao file backend được sửa và lệnh kiểm thử phù hợp.','split'],
 [1,3,'Chia phần giao diện sau khi chốt hợp đồng dữ liệu.','split'],
 [1,4,'Xác định môi trường và luồng người dùng cần thử.','split'],
 [2,5,'Trả danh sách thay đổi và bằng chứng kiểm thử phía máy chủ.','join'],
 [3,5,'Trả kết quả kiểm tra giao diện, lint và build.','join'],
 [4,5,'Bàn giao các phát hiện cùng bước tái hiện.','join'],
 [5,6,'Cung cấp mã đã tích hợp, đặc tả và lệnh kiểm tra cho reviewer.'],
 [6,7,'Sau khi xử lý các phát hiện, Tiên xem kết quả kiểm chứng cuối cùng.']
])
diagram('context',[
 [['Quy ước của dự án','Repository chứa kiến trúc, quy tắc Git, module và hướng dẫn kiểm thử dùng chung.','work','Code, tài liệu và kỹ năng'],
 ['Cấu hình cá nhân','Giới hạn và lịch sử thực hiện được lưu riêng trên máy Tiên.','human','Quyền hạn và tiến trình']],
 [['Agent điều phối','Đối chiếu cả hai nguồn với ticket hiện tại và trạng thái thật của nhánh.','lead']],
 [['Phạm vi của ticket','Agent cần biết đầu ra, file được sửa, phần cần tránh và điều kiện dừng.','test','Việc cần làm · Giới hạn · Cách kiểm tra']]
],[
 [0,2,'Dùng tài liệu chung để xác định yêu cầu và các ràng buộc kỹ thuật.','join'],
 [1,2,'Đối chiếu quyền được cấp và các quyết định trước đó.','join'],
 [2,3,'Chuyển yêu cầu thành phần việc cụ thể có thể kiểm chứng.']
])
function chain(id,steps,transitions){
 diagram(id,steps.map(item=>[item]),transitions.map((info,i)=>[i,i+1,info]))
}
const stages=[
 ['Nhận ticket Trello','Xác nhận mã ticket, chủ thẻ và kết quả mong đợi.','human'],
 ['1 · Kiểm tra điều kiện bắt đầu','Kiểm tra nhánh, PR, worktree và phần đã hoàn thành để tránh làm trùng.','lead'],
 ['2 · Phân tích yêu cầu','Đối chiếu mục tiêu với sản phẩm, kiến trúc và các ticket phụ thuộc.','lead'],
 ['3 · Đề xuất OpenSpec','Ghi lý do thay đổi, thiết kế, hành vi mong đợi và danh sách công việc.','lead'],
 ['4 · Rà soát đề xuất','Kiểm tra mâu thuẫn trong yêu cầu, thiếu sót trong thiết kế và tình huống chưa có test.','test'],
 ['5 · Tiên duyệt phương án','Quyết định các lựa chọn về sản phẩm, kiến trúc và bảo mật.','human'],
 ['6 · Chia đầu việc','Giao phần độc lập theo file và tiêu chí kiểm thử. Giữ phần phụ thuộc chung cho người điều phối.','lead'],
 ['6B · Tiên duyệt phân công','Khi cần nhiều agent, trình rõ vai trò, model, mức suy luận, phạm vi và giới hạn từng việc.','human','Chỉ khi cần giao thêm agent'],
 ['7 · Viết code và test','Agent điều phối hoặc các agent được duyệt triển khai theo OpenSpec trong phạm vi cho phép.','work'],
 ['Kiểm tra bản tích hợp','Chạy kiểm tra backend, frontend và OpenSpec theo phạm vi. Nếu lỗi, sửa rồi chạy lại trước khi bàn giao.','test'],
 ['Rà soát độc lập','Reviewer kiểm tra thay đổi thực tế, đối chiếu đặc tả và ghi các phát hiện có thể tái hiện.','test'],
 ['Đạt tiêu chí?','Cần có đủ bằng chứng và không còn vấn đề chặn nghiệm thu.','test decision'],
 ['Tiên nghiệm thu','Xem kết quả, rủi ro còn lại và quyết định bàn giao.','human'],
 ['Commit và mở PR','Kiểm tra file sẽ commit. Chỉ push và mở PR vào develop trong phạm vi đã được cho phép.','lead']
]
const handoffs=[
 'Kiểm tra thông tin thẻ trước khi bắt đầu.',
 'Xác nhận công việc chưa được người khác triển khai.',
 'Chuyển các yêu cầu có thể kiểm tra thành nội dung đề xuất.',
 'Đưa đặc tả sang rà soát trước khi triển khai.',
 'Trình những vấn đề cần con người quyết định.',
 'Khi phương án được duyệt, xác định thứ tự thực hiện.',
 'Nếu chia việc cho nhiều agent, trình phân công để Tiên duyệt.',
 'Chỉ khởi chạy đúng các phần việc đã được cho phép.',
 'Kiểm tra lại toàn bộ phần thay đổi trên phiên bản tích hợp.',
 'Chuyển bản đã qua kiểm tra cho reviewer.',
 'Tổng hợp kết quả test và phát hiện của reviewer.'
]
diagram('ticket',stages.map(item=>[item]),[
 ...handoffs.map((text,i)=>[i,i+1,text]),
 [6,8,'Với công việc nhỏ, agent điều phối xử lý trực tiếp, không cần giao thêm agent.','inline'],
 [11,8,'Trả lỗi cho người thực hiện rồi kiểm tra lại. Nếu vượt giới hạn hoặc sai phạm vi, dừng và báo Tiên.','retry'],
 [11,12,'Chuyển bằng chứng kiểm thử và phần còn hạn chế cho Tiên.','pass'],
 [12,13,'Bàn giao đúng quyền đã cấp. Nghiệm thu local không tự cấp quyền push hay merge.']
])
diagram('trees',[
 [['Kho Git dùng chung','Các worktree dùng chung lịch sử Git nhưng có thư mục làm việc và vùng chuẩn bị commit riêng.','lead']],
 [['Thư mục chính · Điều phối','Kiểm tra ticket và chọn mốc origin/develop. Tạo worktree cho từng phần việc độc lập, giữ nguyên nhánh thư mục chính.','lead']],
 [['Worktree A','Nhánh và thư mục riêng cho ticket thứ nhất.','work','Nhánh tính năng A'],['Worktree B','Nhánh và thư mục riêng cho ticket thứ hai.','work','Nhánh tính năng B']],
 [['Code và test A','Chạy kiểm thử hẹp cho ticket A trong đúng thư mục của nó.','work'],['Code và test B','Ticket B có thể tiến hành độc lập nếu không thay đổi cùng hợp đồng hoặc tài nguyên.','work']],
 [['Điều phối tích hợp','Kiểm tra sự phụ thuộc và thứ tự đưa từng nhánh về develop. Mỗi ticket giữ PR và bằng chứng kiểm thử riêng.','test','Kiểm tra lần lượt · PR riêng cho từng nhánh']]
],[
 [0,1,'Xác định phiên bản nền chung của hai ticket.'],
 [1,2,'Tạo nhánh A từ origin/develop trong thư mục A.'],[1,3,'Tạo nhánh B từ origin/develop trong thư mục B.'],
 [2,4,'Thực hiện đúng phạm vi ticket A.'],[3,5,'Thực hiện đúng phạm vi ticket B.'],
 [4,6,'Đối chiếu thay đổi A và chạy kiểm tra tích hợp.'],[5,6,'Đồng bộ nếu nhánh đích đã thay đổi trước khi tích hợp B.']
])
chain('checks',[
 ['Tiên đặt giới hạn','Xác định mục tiêu, phạm vi cho phép và các điểm cần xin quyết định.','human'],
 ['Chốt đặc tả và test','Viết kiểm thử trước, xác nhận test phát hiện hành vi còn thiếu rồi triển khai.','lead'],
 ['Kiểm tra tự động','Chạy build, lint, kiểm thử và kiểm tra ranh giới module phù hợp với thay đổi.','test'],
 ['Review độc lập','Người rà soát đối chiếu diff và thử lại các bước quan trọng.','test'],
 ['Tiên xác nhận kết quả','Quyết định dựa trên kết quả có thể kiểm chứng của phiên bản cuối.','human']
],['Chuyển phạm vi thành yêu cầu kiểm chứng được.','Dùng test làm bằng chứng cho hành vi cần đạt.','Gửi bản tích hợp và hướng dẫn tái hiện để rà soát.','Tổng hợp lỗi đã sửa, rủi ro còn lại và công việc chưa thực hiện.'])
diagram('tools',[
 [['Tiên','Chọn công cụ theo vai trò, môi trường và phạm vi công việc.','human']],
 [['Môi trường phát triển','Nơi Tiên theo dõi phiên làm việc và kiểm tra thay đổi.','lead']],
 [['Thực thi','Codex và OpenCode hỗ trợ thực thi. Claude Code cũng có quy trình cấu hình riêng.','work','Codex · OpenCode · Claude Code'],
 ['Điều phối','Orca quản lý phiên. Git Worktree tách thư mục theo nhánh.','lead','Orca · Git Worktree'],
 ['Tra cứu và lọc','Tra tài liệu thư viện, lọc kết quả tìm kiếm và thu gọn log.','test','Context7 · Context Mode · RTK']],
 [['DevFlow','Mã nguồn, đặc tả và kết quả kiểm thử là cơ sở để nghiệm thu.','test','Mã nguồn · Đặc tả · Kiểm thử']]
],[
 [0,1,'Tiên chọn môi trường và quyết định quyền thao tác.'],
 [1,2,'Sử dụng agent phù hợp với công việc.','split'],[1,3,'Tổ chức phiên và thư mục độc lập.','split'],[1,4,'Lấy đúng tài liệu và kết quả cần kiểm tra.','split'],
 [2,5,'Đối chiếu thay đổi của agent với repo thực tế.','join'],[3,5,'Tập hợp kết quả theo từng nhánh.','join'],[4,5,'Dùng thông tin đã kiểm tra để hỗ trợ triển khai và rà soát.','join']
])
