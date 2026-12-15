# DevFlow · Duyệt hướng thiết kế

Mở [index.html](index.html) trực tiếp trong trình duyệt. Chọn A, B hoặc C ở góc trên. Nút mặt trời hoặc mặt trăng đổi giao diện. Nút mũi tên ngay cạnh A/B mở bản thử đăng nhập. Để mở từ đường dẫn local trên máy chạy dự án, có thể dùng lệnh sau từ thư mục gốc.

```sh
python3 -m http.server 4174 --bind 127.0.0.1 --directory docs/design-review
```

| Hướng | Bảng làm việc | Đăng nhập | Đánh đổi |
|---|---|---|---|
| A · Geist, xanh ngọc, nền than | [Kanban](http://127.0.0.1:4174/?v=a) | [Cảnh núi](http://127.0.0.1:4174/?v=a&screen=login) | Nhìn rõ phân bổ việc, chuyển dự án từ thanh bên. Muốn xem CI đầy đủ phải mở thẻ. |
| B · Manrope, cam đất, nền giấy | [Danh sách](http://127.0.0.1:4174/?v=b) | [Đường nhánh](http://127.0.0.1:4174/?v=b&screen=login) | Duyệt việc liên tiếp thuận tiện. Chi tiết chiếm một phần chiều ngang và thanh điều hướng trên sẽ khó mở rộng khi có nhiều dự án. |

**Hướng đã chọn** là [C](http://127.0.0.1:4174/?v=c), dùng nhận diện, danh sách hai ngăn và đăng nhập của B cùng thanh bên của A. Đây là bản mặc định. Dùng một bộ màu xuyên suốt, cho phép đổi chế độ sáng tối độc lập với cách xem. Chỉ dùng minh họa ở điểm vào app và nơi có khoảng trống. Hình núi trên thanh bên là đề xuất nhận diện, cần kiểm tra thêm với workspace có nhiều bảng.

## Thử trong hai phút

1. Ở A, tìm việc theo mã T-006 bằng Ctrl hoặc Cmd + K rồi Enter. Kiểm tra PR, chuyển trạng thái, đóng bằng Esc và xem lại tiến độ. Tìm kiếm mẫu hỗ trợ tiếng Việt không dấu.
2. Chọn B. Chuyển từ T-006 sang T-007 để so sánh CI thành công và thất bại. Dùng mũi tên trong chi tiết, sau đó thử lọc lỗi và sắp theo hạn.
3. Tạo một việc tiêu đề dài. Đổi sáng tối và thử ở chiều rộng điện thoại. Bảng cho chọn từng trạng thái, danh sách mở chi tiết toàn màn hình.
4. Mở đăng nhập, đổi A/B và thử chuyển sang tạo tài khoản. Không cần nhập dữ liệu. Tải lại để đặt lại công việc mẫu.

Đây là bản thử độc lập, dữ liệu trong bộ nhớ. Xác thực, cấp quyền, đồng bộ, kéo thả, nghiệp vụ Git/CI và báo cáo thật chưa được nối. Mẫu chỉ minh họa một phần trường dữ liệu, bộ lọc và thao tác. Các nút A/B/C chỉ phục vụ duyệt mẫu. Mã thử không phải component production.

## Audit và quyết định cần duyệt

[Ma trận độ phủ](coverage.md) đối chiếu 18 đường dẫn, 41 khung và các trạng thái còn thiếu. Đọc cùng [bộ ảnh hiện tại](../wireframes/devflow-wireframe-preview/index.html). Các nhận xét trực quan dựa trên ảnh đã chụp. Chưa đo thời gian thao tác với người dùng thật.

| Mức | Quan sát và ảnh gốc | Đề xuất áp dụng cho bản thật |
|---|---|---|
| Cao | [Kanban](../wireframes/devflow-wireframe-preview/shots-v2/board-kanban.jpg) dành khoảng 576 px phía trên thẻ đầu cho điều hướng, thiết lập, bộ lọc và tên cột. [Mobile](../wireframes/devflow-wireframe-preview/shots-v2/mobile-board.jpg) gần hết khung trước khi đọc được việc. | Tách điều hướng workspace, chế độ xem và thao tác quản trị. Giữ bộ lọc đang dùng, đưa bộ lọc chi tiết và danh sách đã lưu vào bảng chọn. Duy trì truy cập lịch, timeline, quản lý nhãn, trường, xuất và kho lưu trữ. A có thẻ đầu ở 248 px tại 1440 × 900 với dữ liệu mẫu rút gọn. |
| Cao | [Chi tiết](../wireframes/devflow-wireframe-preview/shots-v2/task-detail.jpg) và [PR](../wireframes/devflow-wireframe-preview/shots-v2/task-detail-pull-request.jpg) tách ngữ cảnh. Mỗi thẻ dành riêng một hàng chuyển cột. | Giữ nơi đọc chi tiết ổn định khi chuyển việc. Có đường đổi trạng thái bằng bàn phím. Bản thật cần giữ kéo thả, kiểm soát WIP, liên kết sâu, hoàn tác, cảnh báo chưa lưu và khôi phục focus. |
| Cao | [Tài khoản](../wireframes/devflow-wireframe-preview/shots-v2/account.jpg) có nhiều nhóm trong một khung hẹp. [Thành viên](../wireframes/devflow-wireframe-preview/shots-v2/workspace-members.jpg) và [repository](../wireframes/devflow-wireframe-preview/shots-v2/repositories.jpg) thiếu điều hướng xuyên suốt. | Dùng chung khung cài đặt có mục cá nhân và workspace riêng. Hiện vai trò, hậu quả và xác nhận ngay tại thao tác nhạy cảm. Phân biệt quyền xem với quyền sửa. |
| Vừa | [Đăng nhập](../wireframes/devflow-wireframe-preview/shots-v2/login.jpg) và [chọn workspace](../wireframes/devflow-wireframe-preview/shots-v2/workspaces.jpg) đều giống một hộp thoại nổi giữa vùng trống lớn. | Dành nhận diện mạnh cho lần vào đầu tiên. Sau đăng nhập đưa lựa chọn workspace, lời mời và tạo mới vào cùng luồng. Dành chỗ cho Turnstile, lỗi từng trường và gửi lại email. |
| Vừa | [Backlog](../wireframes/devflow-wireframe-preview/shots-v2/backlog.jpg), [báo cáo](../wireframes/devflow-wireframe-preview/shots-v2/reports.jpg), [tự động hóa](../wireframes/devflow-wireframe-preview/shots-v2/automation.jpg) thay đổi cấu trúc đầu trang. | Giữ ngữ cảnh board và sprint khi chuyển trang. Backlog ưu tiên thứ tự và chọn nhiều, báo cáo ưu tiên việc cần xử lý kèm liên kết, tự động hóa ưu tiên trạng thái chạy và lỗi gần nhất khi dữ liệu cho phép. |
| Vừa | Thanh tìm kiếm, trợ lý và thông báo cạnh tranh vị trí. Một số ảnh như [Chat](../wireframes/devflow-wireframe-preview/shots-v2/chat-response.jpg) và [tạo board](../wireframes/devflow-wireframe-preview/shots-v2/create-board-modal.jpg) không cho thấy panel tương ứng. | Tổ chức điểm vào ổn định trên mọi trang. Xác minh lại ảnh, phân biệt trạng thái chưa tải, rỗng, lỗi, không có quyền và mất mạng. Giữ trợ lý truy cập được khi thu gọn thanh bên. |

## Cơ sở thiết kế

- [Linear](https://linear.app/now/how-we-redesigned-the-linear-ui) gợi ý cách căn các mép thanh bên và phân cấp tiêu đề. [GitHub Projects](https://docs.github.com/en/issues/planning-and-tracking-with-projects/customizing-views-in-your-project/filtering-projects) gợi ý gom bộ lọc theo thuộc tính và lưu chế độ xem.
- [Raycast](https://manual.raycast.com/action-panel) gợi ý đưa lệnh về đúng ngữ cảnh. [Vercel Geist](https://vercel.com/geist/typography) gợi ý phân vai chữ giao diện và chữ đơn cách cho mã kỹ thuật.
- Đã cài [better-layout, better-interface, better-typography](https://github.com/jakubkrehel/skills/tree/f8457b0f6c786ae1342d20ecd85ef8e332d652a2/skills) ở cấp người dùng để rà bố cục, tương tác, dấu tiếng Việt và kích thước nhỏ. Cũng đã xem xét [Impeccable](https://github.com/pbakaus/impeccable) và [Taste Skill](https://github.com/Leonxlnx/taste-skill). Ba skill hẹp đủ cho bước này và không cần thêm bộ tài nguyên lớn vào dự án.
- Font Geist, Manrope và biểu tượng Lucide có giấy phép đi kèm trong [assets](assets/). Các minh họa, avatar và dấu hiệu nhận diện trong mẫu được vẽ bằng SVG.

## Phạm vi kiểm tra

Chromium với Playwright trên bản thử ở 320, 390, 640, 768, 1024, 1040, 1221, 1280 và 1440 px. Kiểm tra tràn ngang, chuyển sáng tối, đăng nhập mẫu, đăng ký mẫu, chi tiết và đổi cách xem. Tại 390 và 1280 px kiểm tra thêm phím tìm kiếm, chọn kết quả, đổi trạng thái, lọc, sắp xếp, tạo tiêu đề dài và báo cáo. axe-core trên trang mặc định và đăng nhập ở 390 và 1440 px, cả hai hướng và hai chế độ màu, không ghi nhận vi phạm tự động trong 16 tổ hợp.

Chưa kiểm tra Safari, Firefox, thiết bị cảm ứng thật, trình đọc màn hình, zoom trình duyệt 200% hoặc RTL. Chưa chạy kiểm thử tích hợp frontend và backend. Phạm vi trên chỉ áp dụng cho prototype.

## Bản React đã triển khai

Hướng C được chọn cho [frontend](../../frontend/). Xem [thay đổi OpenSpec](../../openspec/changes/devflow-redesign-c/design.md). Mở bảng để xem danh sách và nhấn vào tiêu đề để đọc nhanh trên màn hình rộng. Mã công việc mở cửa sổ chỉnh sửa. Màn hình hẹp mở trực tiếp chi tiết. Các thiết lập bảng nằm trong **Công cụ**. Mở **Lọc** để quản lý bộ lọc đã lưu. Đổi chế độ màu từ thanh điều hướng. Bộ chuyển A/B/C chỉ có trong prototype.

Đã kiểm tra bản build bằng Chromium với phản hồi API mô phỏng, bao gồm 12 route tài khoản và xác thực, 4 trang lập kế hoạch và 4 kiểu xem bảng. Kiểm tra bàn phím và hiển thị danh sách ở 320, 390, 1280, 1440 và 2048 px. Kiểm tra tự động với axe-core ở 320 và 1440 px cho phần nội dung tài khoản và xác thực cùng các chế độ xem bảng. Chưa kiểm thử đầu cuối với OAuth, Turnstile, WebSocket và API thật.
