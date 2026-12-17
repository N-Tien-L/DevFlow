# Triển khai Component Gallery

Bạn phụ trách frontend. Triển khai [PLAN.md](PLAN.md) trong docs/component-gallery/ trên nhánh feature/devflow-redesign-c. Đọc plan từ đĩa, kiểm thử và bàn giao bằng tiếng Việt.

## Quyền và giới hạn

Chỉ thay đổi nội dung gallery độc lập trong `docs/component-gallery/`. Đọc hướng dẫn repo và phần liên quan của plan. Giữ nguyên Direction C và toàn bộ công việc có sẵn. Gallery đang untracked, workspace có nhiều thay đổi riêng. Ghi nhận trạng thái ban đầu, bảo toàn phần người khác đang sửa. Không thay đổi `frontend/`, `frontend/demo`, backend, cấu hình repo hoặc tài liệu ngoài gallery. Không checkout, reset, stash, clean, xoá file người khác, stage, commit, push, merge, tạo PR, sửa Trello hay triển khai ra ngoài. Không gọi dịch vụ thật từ demo.

## Phạm vi điều phối

1. Mặc định tự làm trong phiên hiện tại, 0 worker. Theo mục 8 của AGENTS.md, trước khi gọi agent kể cả reviewer, trình bảng chia task, phạm vi file, agent, model, effort và giới hạn từng phần rồi dừng chờ người dùng duyệt. Các nhóm dưới đây chỉ mô tả công việc.
2. Nếu đã duyệt dùng Orca, chạy local trên worktree hiện tại vì gallery chưa được Git theo dõi. Một file chỉ có một người ghi tại một thời điểm. Tránh trùng cổng hoặc build đồng thời trên cùng output.
3. Giao từng worker một brief ngắn gồm mục tiêu, mã finding, file được phép sửa, hợp đồng dùng chung, tiêu chí nghiệm thu và lệnh kiểm tra. Không nhân bản cả cuộc hội thoại, toàn bộ plan, diff hay log. Dùng Context Mode hoặc kết quả đã lọc cho dữ liệu dài. Giới hạn báo cáo mỗi lượt khoảng 200–300 từ kèm đường dẫn bằng chứng. Chỉ gửi thêm ngữ cảnh khi có câu hỏi cụ thể.
4. Người điều phối quản lý quyền ghi, kiến trúc, UX, P0, xung đột và nghiệm thu. Theo dõi các phần đã giao đến khi có kết quả.

## Thứ tự giao việc đề xuất

| Đợt | Nhóm A | Nhóm B | Nhóm C | Tích hợp |
|---|---|---|---|---|
| 1 | Khảo sát ReUI, Dice UI và nguồn khác, chọn mẫu có giấy phép phù hợp | Tái hiện P0, ghi baseline và test kéo thả, chỉ ghi file test được giao | Đọc chọn lọc #91, #100, #101, đối chiếu UX Trello, Linear, GitHub và soạn ma trận kịch bản | Chốt kiểu dữ liệu, API mock, token, quy ước phím tắt, file dùng chung và danh sách người sở hữu |
| 2 | Calendar, mini calendar, Gantt, Tree, Tags và responsive Kibo | Table, sort, selection, visibility, pagination và biến thể so sánh | Dialog, Sheet, form, Sonner, Mantine, DonutChart và theme adapter | Xử lý Kanban P0, điều phối sửa P1. Chốt và bàn giao giao diện component dùng chung |
| 3 | Board, lịch, presence, reaction và các phương án Kanban/Calendar | Dữ liệu dùng chung, VI/EN, Task detail, Backlog và Dashboard | AI triage, diff, checklist, thông báo và workspace settings | Duyệt thiết kế, ghép bốn chế độ xem, xử lý phần giao nhau và chi phí tải trang |
| 4 | README, nguồn, giấy phép và bảng so sánh | Regression test, browser, ảnh, accessibility, bundle và build | Kiểm tra chéo tương tác, mobile và đối chiếu 18 finding | Giao sửa phần còn lỗi, đối chiếu bằng chứng, duyệt bản cuối và báo cáo |

Trước đợt 2, dựng fixture và chuỗi ngôn ngữ tối thiểu theo hợp đồng đã chốt. Phần mở rộng ở đợt 3 phải tương thích. Người điều phối giữ quyền ghi App.tsx, index.css, manifest và lockfile. Tách Kanban khỏi Kibo trước khi sửa song song hoặc ghép tuần tự vào KiboSection.tsx.

## Bàn giao

Thực hiện đủ 5 phần trong PLAN.md. Không hạ tiêu chí để vượt qua kiểm thử. Không dùng ảnh tĩnh thay component tương tác. Giữ 8 màn hình mẫu trong cùng một trang, có thể mở trực tiếp gallery trên máy để duyệt. Chỉ dừng các server do nhóm khởi động sau khi kiểm tra.

Kết thúc bằng báo cáo ngắn gồm cách chạy, kết quả 18 finding, các phương án được khuyến nghị và lý do, ảnh theo viewport/theme, lệnh đã chạy cùng exit code, bundle trước/sau, hạn chế còn lại và phạm vi file thay đổi. Nêu model và effort thực tế từng worker, công việc đã giao và số liệu token nếu runtime có cung cấp. Không tự ước lượng tỷ lệ tiết kiệm khi thiếu dữ liệu.
