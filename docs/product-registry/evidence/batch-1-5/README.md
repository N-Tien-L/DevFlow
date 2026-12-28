# Nghiệm thu kỹ thuật Batch 1.5 ngày 22/12/2026

**Đã có [kết quả nghiệm thu lại GAP-053](GAP-053.md).** Phần dưới đây lưu lần chạy trước khi sửa.

## Trạng thái trước khi sửa

**Chưa đạt nghiệm thu bàn phím.** Có thể tiếp tục duyệt giao diện trên máy cục bộ. GAP-053 còn mở. Chưa có quyết định chốt thiết kế hay xác nhận sẵn sàng deploy.

## Phạm vi và cách chạy

Source tại `1882cb9`, production tham chiếu `91d6d5c`. Node 26.14.0, Chromium 160.0.8195.19. Vite 4180 dùng workspace hiện tại. Build, dev 4182, preview 4183 và các script chạy trong bản sao tạm để giữ ảnh và kết quả cũ. Ba file test có thay đổi sau khi tái hiện lỗi. Mã UI và API giữ nguyên.

[Kết quả máy đọc được](results.json) lưu mã thoát, hash của script, thời điểm chạy lại, các trường hợp cần xem thêm và kết quả kiểm tra focus. Xem [báo cáo gốc](../../../component-gallery/audit/11-BATCH_1_5_REVIEW.md) để đối chiếu lần chạy trước.

| Kiểm tra | Kết quả |
|---|---|
| Build TypeScript và Vite | Đạt |
| 45 script trong danh sách gốc | 42 đạt lần đầu. Ba script còn lại đều đạt ba lần sau khi sửa test. Không chạy lại cả 45 trong một lượt sau sửa. |
| Entry, board, history, auth-return | 4/4 script đạt. Entry 5 độ rộng, board 1440 và 390 px |
| Identity và account | J01–J16 và 4 regression trên 1440 và 390 px. J01 và J07 chạy chung, J11–J15 chạy bằng product-account |
| Product journeys | 7/7 |
| Identity | 260/260 tổ hợp, 0 vi phạm axe tự động, 32 tổ hợp cần xem độ tương phản |
| Product | 160/160 tổ hợp, 0 lỗi điều hướng, tràn ngang, sai giao diện hoặc vi phạm axe tự động. 52 tổ hợp cần xem thêm |
| Kiểm tra riêng Shift+Tab | 16/16 lỗi, tái hiện 16/16 khi chờ thêm 750 ms |

Danh sách 45 script giữ nguyên phạm vi lịch sử, loại `drag.mjs` và helper `product-harness.mjs`. Chạy ma trận identity riêng bằng `node tests/product-identity-e2e.mjs --matrix`. Bốn probe nằm trong `docs/component-gallery/audit/evidence/batch-1-5`. Các phép thử dùng fixture, chưa đánh giá backend, Safari, thiết bị cảm ứng thật, trình đọc màn hình hoặc zoom 200%.

## GAP-053 còn mở

1. Mở `#product/dashboard`, chuyển đến `#product/dashboard/task/T-201` và chờ hộp thoại hiện ra.
2. Focus ban đầu nằm ở H2 có `tabIndex=-1`. Nhấn Shift+Tab một lần.
3. Focus sang nút Dashboard phía sau hộp thoại, trong cây có `aria-hidden=true`. Kết quả vẫn như vậy sau khi giao diện ổn định. Mong đợi focus luôn ở trong hộp thoại khi nó còn mở.

Đã kiểm tra 1440, 1280, 768 và 390 px, VI/EN, sáng/tối. Khi Gallery đang chạy trên 4180, thực hiện từ gốc repo bằng `node docs/product-registry/evidence/batch-1-5/focus-check.mjs`. Trước khi sửa, script dừng ở assertion lỗi đầu tiên. Hai lượt chẩn đoán ghi riêng từng tổ hợp trong `focus.initial` và `focus.after750ms`.

Cần kiểm tra lại cả hai chiều Tab từ tiêu đề, Escape và trả focus khi đóng. Những vị trí cần xem gồm [TaskDetail](../../../component-gallery/src/sections/TaskDetail.tsx#L163) và [DialogContent](../../../component-gallery/src/product/workflows/index.tsx#L27).

Các mục axe chưa kết luận về độ tương phản gồm tạo workspace 20, FirstBoard 12, triage 16, board 8, calendar 8 và sprint 4. Phần tạo workspace có nền gradient. Những trường hợp khác có chữ số ngắn hoặc phần nền bị che. Cần đo thêm trước khi kết luận đạt hay không đạt.

## GAP-055 và kiểm thử lại

- `table.mjs` kiểm tra Dashboard C mặc định, sau đó kiểm tra heading và điều hướng bản gốc tại `#dashboard/original`.
- `review-axe.mjs` tạo trang riêng theo ngôn ngữ và theme. Trước đó kết quả AI của lượt VI làm mất nút phân tích trong lượt EN. Giữ đủ 44 tổ hợp.
- `triage-matrix.mjs` định vị riêng CI, người phụ trách lồng trong wrapper và AI. Giữ nguyên assertion hình học ở cả 32 trạng thái.

Mỗi lần chạy lại dùng process và browser mới. Chỉ thay đổi test. Giữ quyết định phạm vi GAP-055 cho owner.

## Bằng chứng Registry

25 hồ sơ được cập nhật thành `TEST_PASSED` trong phạm vi scenario ghi tại từng hồ sơ. Trường `superseded` lưu các fingerprint lịch sử để đối chiếu. Các thao tác tạo cột, tạo task nhanh và đổi tiêu đề trên board mới chưa chứng minh WIP, toàn bộ trường task hoặc parity production. Không nâng migration readiness.
