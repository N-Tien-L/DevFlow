# Review đợt 6 · 23/12/2026

Owner báo hoàn thành đợt 6. [Bàn giao](REVIEW.md) là bản riêng 4186. Worktree 1882cb94 chưa ghép 4 file chung. Cổng 4180 không phản hồi lúc kiểm tra. Chạy patch --dry-run từ docs/component-gallery thành công trên WorkspaceSettings, Runs, TaskDetail và Board. Không áp patch trong phiên review.

## Phát hiện cần sửa trước nghiệm thu tích hợp

1. **GAP-035 mất mục vừa thêm.** Chromium tại http://127.0.0.1:4186/#product/board/task/T-201, thêm ReviewB6 qua b6-checklist-input và b6-checklist-add, xác nhận hiển thị. Escape về #product/board, mở lại cùng hash task trong cùng tab, không reload. Số mục ReviewB6 từ 1 về 0. [Panel](../../../component-gallery/src/product/task-collaboration/TaskCollaborationPanel.tsx#L66) khởi tạo lại state khi mount. Nâng dữ liệu đã lưu lên phiên theo workspace/board/task. Thử lại watcher và tệp vốn cũng dùng state trong panel.
2. **Scope và quyền cần xác minh.** [Patch](patches/batch-6-integration.patch#L74) truyền boardArchived=false, workspaceId="devflow" cho Git và dùng tên board làm ID presence. Đây là phát hiện đọc code. Kiểm tra cả guard ngoài panel, Studio, đổi tên, board archive và mất quyền. Không suy ra quyền truy cập thực từ fixture.
3. Bàn giao ghi product-journeys còn lỗi morning, planning, keyboard-search-settings và deep-links. Chưa chạy lại bốn ca này. Phân biệt lỗi locator với mất hành vi trước khi cập nhật test.

## Tái kiểm

Từ docs/component-gallery chạy node tests/batch-6-model.mjs (13/13) và node tests/batch-6-product.mjs (4186), cả hai exit 0. Chưa chạy build hoặc test trên bản tích hợp. Registry NEEDS_REVERIFICATION, 33 đường dẫn preview thay đổi, 72 evidence stale, 0 migration-ready và 8 blocked. Không đổi trạng thái canonical dựa vào kết quả bản riêng.
