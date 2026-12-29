# Review sau khi chốt đợt 2

Review cục bộ tại HEAD 1882cb9 kèm thay đổi trong worktree, origin/develop 91d6d5c. Giữ [phạm vi owner đã duyệt](../../OWNER_APPROVALS.md). [Nghiệm thu tích hợp](prototype-approval/README.md) cập nhật kết luận cũ trong REVIEW.md về hai màn chờ duyệt.

## P1 · Mất bản nháp khi dùng Back trên trình duyệt

1. Chromium desktop, EN. Từ #product/settings bấm Workspace settings, sửa Workspace name từ DevFlow thành Preview Platform. Chưa lưu.
2. Bấm Back của trình duyệt, rồi mở lại Workspace settings.
3. Tái hiện trên bản hiện tại bằng Playwright goBack(). Không có dialog, URL về #product/settings và input trở lại DevFlow. Người dùng mất thay đổi chưa lưu. Ca này nằm ngoài các điều khiển đã kiểm tra khi chốt GAP-013.

[ReviewSettings.tsx](../../../component-gallery/src/product/workspace/ReviewSettings.tsx#L104) bảo vệ trước unload và điều hướng qua control. Back giữa hai hash trong cùng document vẫn đổi trang qua [App.tsx](../../../component-gallery/src/App.tsx#L217). [Test tích hợp](../../../component-gallery/tests/batch-2-workspace-prototype.mjs#L35) thử picker và link Settings. Bổ sung Back, Forward, hủy và xác nhận bỏ nháp ở đầu đợt 3. Không khôi phục dữ liệu sau khi mất quyền.

## Kiểm tra độc lập

Chạy lại từ root với Gallery tại 127.0.0.1 cổng 4180. Từng lệnh dưới đây exit 0.

- `node docs/component-gallery/tests/batch-2-model.mjs` đạt 4/4.
- `node docs/component-gallery/tests/batch-2-workspace-prototype.mjs` đạt settings và audit ở 1440 và 390.
- `node docs/component-gallery/tests/batch-2-browser.mjs` đạt 011, 012, 015, 016 ở cả hai chiều rộng.
- `node docs/component-gallery/tests/batch-2-gallery.mjs` đạt general và audit ở cả hai chiều rộng.

Registry báo baseline IN_SYNC và 44 bản ghi evidence lệch fingerprint. Các lượt chạy này không xác minh lại toàn bộ lịch sử. Chưa chạy lại build, Orca hoặc production. Không thay đổi trạng thái nghiệm thu đã chốt.
