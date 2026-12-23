# Batch 3 · Tích hợp Product Prototype

Mở [Dashboard C](http://127.0.0.1:4180/#product/dashboard), [My Tasks](http://127.0.0.1:4180/#product/my-tasks), [Platform Kanban](http://127.0.0.1:4180/#product/board), [Platform Backlog](http://127.0.0.1:4180/#product/backlog) hoặc [Mobile Kanban](http://127.0.0.1:4180/#product/mobile/board). Tài liệu này cập nhật phần chờ tích hợp trong [kiểm chứng Gallery trước đó](REVIEW.md).

## Kiến trúc preview

- [Workspace](../../../component-gallery/src/product/index.tsx) dùng Board và Kibo Kanban hiện có cho thao tác thẻ, dùng TanStack TableSection hiện có cho danh sách, sort, phân trang và chọn hàng. Dashboard C giữ widget và có điểm vào My Tasks.
- [Phiên board](../../../component-gallery/src/product/board-review/session.ts) đọc task Platform từ GalleryProvider, lưu task của các board còn lại cạnh metadata board, và đọc quyền/default hiện tại từ Identity. Các trang, tìm kiếm và detail cùng đọc dữ liệu phiên. Luồng login/reset hiện có quyết định vòng đời dữ liệu. Vite và các thao tác chỉ dùng fixture cục bộ.
- [Điều khiển Product](../../../component-gallery/src/product/board-review/ProductControls.tsx) đặt cài đặt, bộ lọc và tiến độ trong dialog của board. Toolbar bulk nằm cạnh bộ chọn dòng sẵn có. [Gallery Batch 3](http://127.0.0.1:4180/#batch-3) có nhãn bản thử riêng và đường dẫn tới Product.

## Kiểm chứng theo GAP

| GAP | Kết quả trên Prototype và kiểm tra mẫu | Phạm vi còn lại |
| --- | --- | --- |
| 013 | Back/Forward, hủy hoặc bỏ nháp, lưu xong, quyền và beforeunload tiếp tục qua [Chromium desktop và mobile](product-final/batch-3-history.log). | Trình duyệt cũ thiếu Navigation API chưa được thử. |
| 017 | My Tasks xuyên Platform/Mobile qua Dashboard hoặc sidebar. Bộ lọc workspace, priority, status, khoảng hạn, sort và phân trang. Browser kiểm tra trở lại trang 2, focus/cuộn, mở đúng task và đọc dữ liệu sau bulk. [Hành trình Product](product-acceptance.log), [ca adapter](product-final/batch-3-model.log). | Dữ liệu là fixture tháng 12/2026. |
| 018 | Tiến độ thuộc board hiện tại với mốc dữ liệu mẫu, đếm task active và drill cùng tập. Lịch sử có cửa sổ ngày và trang. Sau partial/retry đối chiếu 14 rồi 13 task; Studio Design có trạng thái thiếu nguồn trong adapter và Gallery. [Hành trình Product](product-acceptance.log), [ma trận Gallery](gallery-after-integration.log). | Công thức tiến độ lịch sử, CI và AI vẫn thuộc giới hạn GAP-051. |
| 019 | Sửa board, thêm/sửa/xóa và đổi thứ tự cột, category, WIP mềm. Tạo QA, đưa lên, chuyển 2 task vào WIP 1, nhận cảnh báo và giữ cả task. Xóa Backlog đang có task trả lỗi. [Ca Product](product-board-acceptance.log), [ca adapter](product-final/batch-3-model.log). | Reorder cột dùng nút lên/xuống; chưa có ca mô phỏng gián đoạn giữa ghi cột và rerender. |
| 020 | Archive khóa tạo/move/bulk và đặt detail deep link ở trạng thái chỉ đọc. Restore cờ và giữ tên, xóa đúng tên chuyển sang Mobile. Adapter kiểm tra board cuối, tên sai và mất quyền. [Ca Product](product-board-acceptance.log), [ca adapter](product-final/batch-3-model.log). | Chưa chạy xóa board cuối qua UI Product. |
| 021 | Search, bộ lọc mở rộng và preset dùng chung qua các view thuộc board. Backlog thêm trường sort loại/điểm qua menu cột. Board preset yêu cầu ADMIN/OWNER; MEMBER có preset cá nhân. Mô phỏng đổi hạn cập nhật bảng còn giữ query. [Ca Product](product-board-acceptance.log), [ca adapter](product-final/batch-3-model.log). | Fixture dùng một nhãn, khóa assignee cục bộ và cập nhật hạn mô phỏng. Chưa nối STOMP hoặc DTO UUID nhiều nhãn production. |
| 022 | Chọn theo trang trên TableSection, preview số lượng, thao tác và board. Archive T-201 thành công, T-198 lỗi và giữ chọn; retry chỉ T-198. Adapter kiểm tra giới hạn 50, replay token và mất quyền sau preview. [Ca Product](product-acceptance.log), [ca adapter](product-final/batch-3-model.log), [đủ biến thể trên Gallery](product-final/batch-3-board.log). | Kiểm tra mất quyền giữa preview/submit và các biến thể move/assign/priority dựa vào adapter/Gallery. |
| 051 | Thể hiện rõ phạm vi board và ngày dữ liệu mẫu. Không suy diễn số liệu nguồn thiếu. | GAP tiếp tục hoãn theo quyết định trước. |

Quyền mock vẫn theo [ma trận đã đối chiếu nguồn production](REVIEW.md#phạm-vi-quyền). Mọi biến đổi board/column/bulk kiểm tra membership hiện tại tại adapter trước khi ghi. Bản tích hợp này chưa đánh giá migration và chưa chạy production.

## Chạy lại

- Từ root: `node docs/component-gallery/tests/batch-3-product.mjs` và `node docs/component-gallery/tests/batch-3-product-board.mjs`. Hành trình chính chạy Chromium 1440 EN sáng và 390 VI tối. Bài quản trị board chạy 1440 EN sáng.
- [Hồi quy](product-final/) gồm bốn script đợt 2, history và board/table/drag-anchor/card-open/dashboard-actions. [Product journeys cuối](product-journeys-final.log) giữ các kiểm tra cách ly dữ liệu và thay kiểm tra màn trống của Mobile bằng kiểm tra task Mobile hiển thị, task Platform ẩn, filter cách ly và thông báo trống. [Gallery cuối](gallery-after-integration.log) kiểm tra 8 tổ hợp. [Build riêng](prototype-build.log) và [Orca mở My Tasks](orca-product.log) cũng được lưu.
- [Registry và diff check](registry-prototype.log) chạy từ root theo quy trình. [Chênh lệch snapshot](product-drift.json) giữ nguồn so sánh. Evidence lịch sử giữ nguyên fingerprint.

## Registry và thay đổi

Sau tích hợp, snapshot nguồn IN_SYNC. Registry phát hiện 53 bản ghi evidence lịch sử lệch fingerprint, tăng 9 so với 44 đầu kỳ và tăng 1 so với vòng Gallery. Các bản ghi cũ giữ nguyên fingerprint. Kết quả mới có revision và hash riêng tại [prototype-results.json](prototype-results.json). Các tệp nguồn và test thuộc lượt tích hợp được liệt kê theo đường dẫn trong [product-drift.json](product-drift.json). Registry ghi phạm vi duyệt, tuyến My Tasks, assessment của các GAP, và trạng thái mock của màn/interaction liên quan.
