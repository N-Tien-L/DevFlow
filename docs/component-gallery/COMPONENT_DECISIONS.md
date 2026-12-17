# Quyết định component · Direction C

**Đã duyệt bố cục 8/8 màn hình.** Dashboard C · Hybrid, Kanban A, Task Detail A, Backlog A, Calendar tháng kèm Sprint B, Phân tích AI, Thông báo và Cài đặt. Calendar và Sprint thuộc cùng một màn hình. Các tình huống mô phỏng cần kiểm tra hợp đồng dữ liệu trước khi triển khai.

**Lựa chọn chi tiết** · [Sprint Timeline B — Vừa sprint](http://127.0.0.1:4180/#sprint), [Task Detail A — bản gốc](http://127.0.0.1:4180/#team), [Kanban A](http://127.0.0.1:4180/#board) và [Backlog A](http://127.0.0.1:4180/#backlog). Thẻ giữ ngày hạn, bảng giữ đủ cột. Giữ B trong chế độ so sánh.

**Đã chốt Calendar** · [Lịch tháng](http://127.0.0.1:4180/#calendar) có ô vuông, ngày đã chọn và công việc bên trái khi đủ rộng. Trên điện thoại, danh sách nằm dưới lưới. [Ảnh desktop](evidence/review/choices/month-1840.png) · [Ảnh mobile](evidence/review/choices/month-390.png) · [Kéo thẻ](evidence/review/choices/drag.png).

**Đề xuất cho DevFlow** — giữ List mặc định ở route board, thẻ có hạn khi chuyển sang Kanban, backlog đủ cột, lịch tháng trên desktop và điện thoại. Giữ phần tóm tắt toàn hàng trong modal. Điểm số phản ánh đánh giá ban đầu, quyết định sau khi thử kịch bản nhóm là A.

[Thử Kanban](http://127.0.0.1:4180/#compare/board) · [Thử bảng](http://127.0.0.1:4180/#compare/table) · [Thử lịch](http://127.0.0.1:4180/#compare/calendar) · [Đổi Bản gốc / Hai ngăn](http://127.0.0.1:4180/#detail)

## Cách quyết định

Điểm chuyên gia cho mẫu đã sửa. Xếp từng tiêu chí 1–5, theo thứ tự **UX 30%, thẩm mỹ 25%, phù hợp 20%, accessibility và responsive 15%, hiệu năng và bảo trì 10%**. 5 đáp ứng tốt ca chính, 4 còn đánh đổi nhỏ, 3 cần điều chỉnh, 2 cản trở, 1 không dùng được. Tổng = 6U + 5T + 4P + 3A + 2H. Không chọn phương án có P0/P1 mở dù tổng cao. Mỗi điểm gắn với mục đích sử dụng, ví dụ lịch B được đánh giá cho ca tra hạn trên điện thoại. Đây là đánh giá thiết kế, chưa có thử nghiệm người dùng đủ để suy ra tốc độ làm việc.

**Áp dụng** nghĩa là đủ để đưa vào thiết kế triển khai qua API app hiện có. **Pilot** cần thử trên một route với dữ liệu thật được phép. **Chờ duyệt** liên quan lựa chọn thẩm mỹ hoặc mặc định. **Tham khảo** chỉ lấy hành vi. Tất cả vẫn phải qua [kiểm thử migration](FRONTEND_MIGRATION_PLAN.md). Không dùng provider mock trong production.

| Nhóm hiện tại | U/T/P/A/H | /100 | Chọn và primitive | Lý do | Đánh đổi và dự phòng | Mức sẵn sàng và tùy chỉnh |
|---|---|---:|---|---|---|---|
| Nút, input, badge, form · UiPrimitives | 5/5/4/4/5 | 93 | Giữ API cũ, skin Direction C · HTML + Tailwind | Ít phụ thuộc, dễ đọc khi dùng nhiều giờ | Cần quản lý variant tập trung, dự phòng shadcn từng control | Áp dụng · thêm disabled, invalid, busy và mô tả |
| Overlay, sheet, tooltip · dialog hiện hành | 4/4/5/5/4 | 87 | Một wrapper Dialog/Popover · Radix khi cần | Trả focus, đóng Escape và giữ nhãn | Chi phí portal và chồng lớp, dự phòng dialog native | Pilot · thử IME, nested menu, 360 px cao |
| Workspace · shell và KPI | 4/5/5/4/3 | 87 | Sidebar thu gọn + KPI, Recharts tải riêng | Tên đích và icon trùng nhau, nhãn tối 8,11:1 | Chart chunk lớn, dự phòng số và bảng dữ liệu | Pilot · thêm mô tả dữ liệu bằng chữ, skeleton cùng chiều cao |
| Kanban A · hạn trên thẻ | 5/5/5/4/4 | 95 | Chọn A · giao diện Kibo, driver @dnd-kit/react hiện có | So hạn giữa các cột, menu và kéo cùng đích | Cuộn ngang trên mobile, dự phòng List + menu | Pilot · bảo toàn WIP, rollback, quyền, overlay và ID |
| Kanban B · chuyển nhanh | 4/3/4/4/3 | 73 | Dự phòng cho ca đổi trạng thái liên tiếp · Kibo | Đích thao tác có chữ | Mất hạn và không mở chi tiết trong compare, dùng A cho lập sprint | Tham khảo · thử nhãn Chuyển trên A nếu cần |
| Table A · BoardListView | 5/4/5/4/4 | 90 | Chọn A · HTML table, thử TanStack headless | ID ghim, còn owner, lọc giữ tổng chọn | Cần vuốt bằng tay, dự phòng bảng cũ | Pilot · selection theo ID, kiểm sort server, bulk và undo |
| Table B · ưu tiên | 4/4/4/4/4 | 80 | Preset phân loại của A · cùng table | Giảm thao tác sort trong buổi triage | Ẩn owner gây thiếu ngữ cảnh, dự phòng A | Tham khảo · chỉ mở theo yêu cầu |
| Calendar A · BoardCalendarView | 4/5/5/4/4 | 89 | Đã chốt · lưới tháng kiểu Kibo | So mật độ ngày, chuyển năm dễ | Phải chọn ngày để đọc task, dự phòng danh sách hạn | Pilot · khóa ngày lịch, đồng bộ mini calendar |
| Calendar B · 5 ngày | 5/4/4/5/4 | 89 | Dự phòng · thanh 5 ngày Kibo | Đọc việc ngay dưới ngón tay, còn bộ chọn tháng | Dễ bỏ sót tuần xa, giữ nút Tháng về A | Tham khảo · giữ ngày chọn khi đổi kiểu |
| Deadline · date popup | 4/5/5/4/4 | 89 | Popover + DayPicker, nhãn ngày dạng chữ | Đổi và xoá hạn tại chỗ, VI/EN | Phụ thuộc locale và timezone, dự phòng date native | Pilot · kiểm ngày nhuận, quy tắc start/due và quyền |
| Timeline A · Gantt gốc | 3/3/4/3/3 | 64 | Giữ timeline thật, học jump, zoom và mốc hôm nay từ Kibo | Có thể tìm theo ID | Sidebar chật, cuộn hai trục, dự phòng agenda | Tham khảo · tránh nhập Gantt nguyên cây, kiểm thanh một ngày |
| Task detail A · bản gốc | 4/4/4/4/5 | 82 | Đã chốt · header toàn hàng, thảo luận trước Git | Quen với tác vụ thiên về bình luận | CI nằm thấp, dự phòng B | Áp dụng · modal trên bảng |
| Task detail B · hai ngăn | 5/5/5/4/4 | 95 | So sánh · CSS grid, Git cạnh tóm tắt | Thấy lỗi CI sớm, giữ tiêu đề và hạn | Đẩy bình luận xuống trên mobile, trở về A được | Chỉ giữ trong gallery |
| Presence, avatar, reaction | 4/4/5/4/4 | 84 | Avatar + button aria-pressed, nhận snapshot app | Có tên, trạng thái và phản hồi ngay | Chữ cái có thể trùng, dự phòng danh sách tên | Pilot · ghi rõ offline và rollback lỗi |
| Git, AI, diff và checklist | 4/5/5/4/3 | 87 | Panel theo task, diff inline + split, checkbox native | Phân biệt bằng +/− và chữ, phải chọn mới ghi | Highlight nặng, dự phòng pre và copy | Pilot · xác nhận, lỗi từng mục, retry và read-only theo #100 |
| Inbox, toast · notificationStore | 5/4/5/4/5 | 92 | Danh sách bền + một toast tạm, icon theo loại lỗi | Đã đọc vẫn thấy lỗi, mở lại task | Toast có thể đè nội dung, dự phòng inbox | Pilot · khóa đích bằng ID, dedup STOMP, resync |
| Tìm kiếm, command palette | 4/4/5/4/4 | 84 | Giữ palette app và Ctrl/⌘ K, học Spotlight | Dùng phím được xuyên view | Hai bộ quản lý focus dễ xung đột, dự phòng tìm kiếm thường | Áp dụng · một listener, loại IME và modal |
| Settings · webhook | 4/4/5/4/4 | 84 | Form từng kênh, badge và lịch sử test · primitive app | Phân biệt lỗi, thử lại và quyền | Demo chỉ một sự kiện, dự phòng form thật | Pilot · giữ URL masked, 429, breaker và role thật |
| Tree, tags và attachment | 4/4/4/4/3 | 78 | Tree keyboard, tag xoá bằng phím · Kibo chọn lọc | Duyệt file, lọc nhãn và gỡ tệp có phản hồi | Tốn state focus, dự phòng list + input | Tham khảo · tên nút gắn tệp, roving focus, giới hạn file |
| Loading, empty, error | 4/4/5/4/5 | 86 | Skeleton theo khung + status, alert và thao tác phục hồi | Phân biệt không dữ liệu và không khớp lọc | Reload chunk làm mất mẫu, dự phòng điều hướng an toàn | Áp dụng · giữ draft khi API lỗi, không lặp mutation |

## Điểm quyết định khác vòng trước

- A và B của board cùng dùng một thao tác chọn cột. B có nhãn rõ nhưng không rút bớt số bước chọn và mất hạn. A giữ thông tin cần khi đọc theo hàng ngang. Với 60 thẻ, [không cắt tiêu đề](evidence/review/after/density.json) nhưng chỉ khoảng hai thẻ đầy đủ trên màn đầu điện thoại.
- A của bảng nhận ưu tiên vì thao tác phân công cần owner. B có giá trị như preset sắp xếp. Dùng chung một renderer và một mô hình lựa chọn. Hành vi đã thử ở [compare](evidence/review/regression/compare.json) và [table](evidence/review/regression/table-ui.json).
- Lịch A và B cùng có thể đi qua năm mới. A trả lời ngày nào quá tải, B trả lời hôm nay làm gì. Trên điện thoại, B dành chỗ cho danh sách, đổi lại phải chuyển từng nhóm năm ngày. Giữ lối chuyển sang tháng và không tự đổi ngày khi xoay thiết bị.
- B của chi tiết giữ nguyên dữ liệu khi đổi bố cục. Tại 1440 px, CI lên ngang tóm tắt. Tại 390 px, CI đứng trước bình luận. Đánh giá bằng [desktop](evidence/review/after/split-1440.png) và [mobile](evidence/review/after/split-390.png), đối chiếu với [bản gốc](evidence/review/after/390-dark-vi-detail.png).

## Chi phí phụ thuộc

Theo [build](evidence/review/build.txt), chunk JS nén riêng của TableSection khoảng 18,8 kB, KiboRoadmap 11,8 kB, MantineSection 60,6 kB, CartesianChart 103,7 kB và AiCodeHighlight 65,1 kB. Đây là số đo chunk sau tách mã, không thể cộng thành chi phí nhập một package. CSS Mantine được nạp ở đầu gallery. Giữ code highlight, chart và công cụ nặng ngoài đường tải board. [Nguồn, giấy phép và đối chiếu thư viện](UX_REVIEW.md#nguon) · [Phiên bản gallery](README.md).



### Đã chốt tiến độ B

[Thử A và B](http://127.0.0.1:4180/#sprint) với Sprint 14. A là Gantt theo tháng. B hiển thị 15 ngày theo lịch của sprint mẫu, lọc trạng thái và đọc ngày bắt đầu đến hạn theo hàng. Thanh thể hiện khoảng thời gian dự kiến, không đo phần trăm hoàn thành. Trên màn hình hẹp B dùng danh sách. Bản này chỉ thử cách đọc lịch, chưa có thao tác đổi ngày bằng kéo thả. Giữ tính năng tuần, tháng và điều chỉnh lịch hiện có khi tích hợp.


### Phạm vi mẫu Tổng quan

Điểm cho shell và KPI đánh giá thành phần giao diện. Đã chốt C · Hybrid làm mặc định cho Tổng quan workspace. [Mẫu hiện tại](src/sections/Dashboard.tsx) dùng T-201 để minh hoạ cả PR và CI. [Biểu đồ](src/sections/DashboardChart.tsx) dùng lịch sử giả lập và dữ liệu của một sprint. Không dùng các số này làm chỉ số toàn workspace. [Định tuyến hiện tại](../../frontend/src/App.tsx) tách trang chọn workspace, việc cá nhân, bảng và báo cáo theo bảng.

[Ba bố cục dashboard đã so sánh](DASHBOARD_RESEARCH.md#ba-bản-để-duyệt) dùng chung một board mẫu. Chọn C, giữ bản gốc và A/B để đối chiếu.

### Phân tích AI · đã chốt bố cục

Giữ CI và người phụ trách cạnh nhau khi đủ rộng. Bên dưới là khối AI toàn chiều ngang. Sau phân tích đặt chẩn đoán và diff bên trái, checklist và sao chép hướng dẫn bên phải. [Ảnh duyệt](evidence/review/triage-layout/1440-light-ready.png). Phân công xử lý failure là [nghiệp vụ đề xuất riêng](FAILURE_OWNERSHIP.md). Bộ đổi vai và nút giả lập kết quả không đưa vào production.

### Thông báo · đã chốt bố cục

Giữ danh sách và khung đọc cạnh nhau, mở nội dung ngay dưới hàng được chọn khi vùng hiển thị hẹp. Đối chiếu [API](../../frontend/src/api/notificationApi.ts) và [kiểu dữ liệu](../../frontend/src/types/notification.ts). Đánh dấu đã đọc, đọc tất cả và tắt thông báo theo task đã có API. Đánh dấu lại chưa đọc là đề xuất UX. Tìm kiếm và lọc chỉ áp dụng trên dữ liệu mẫu đã tải. Trước khi tích hợp cần xử lý phân trang, kiểm tra quyền theo referenceId và xác định nguồn cho chi tiết PR, log CI, người xử lý và nội dung nhắc tên. Không suy ra ID từ văn bản khi tích hợp.

### Cài đặt · đã chốt bố cục

Giữ điều hướng chung cho [kênh CI](../../frontend/src/pages/WorkspaceWebhookSettingsPage.tsx), [thành viên](../../frontend/src/pages/WorkspaceManagementPage.tsx), [GitHub](../../frontend/src/pages/RepositoryConnectionsPage.tsx) và [thông báo cá nhân](../../frontend/src/components/account/NotificationSettingsSection.tsx). Màn hình rộng có thanh bên, màn hình hẹp dùng lưới hai cột. Mẫu chỉ so sánh góc nhìn chủ sở hữu và thành viên. Khi di trú cần giữ riêng quyền ADMIN, OWNER, MEMBER theo từng API. Không đưa bộ đổi vai, kho mã mẫu, địa chỉ mẫu hay điều khiển mô phỏng lỗi lên production. Quyền đọc dữ liệu thật phải theo API. Xem trước email trong mẫu chỉ liệt kê loại sự kiện, không gọi dịch vụ digest.
