# 09 · Kiểm tra lại UI và interaction trên #product

HEAD a20a597 · develop 91d6d5c sau fetch · Chromium 1440×900 trên localhost:4180. Dùng tài liệu này để quyết định phần UI cần làm. Các tỷ lệ parity trong 01 không đo phần trăm giao diện hoàn thiện. Không suy ra thiếu màn chỉ vì hai router khác nhau. Ưu tiên khả năng thực hiện mục tiêu từ shell. Source production theo [02](02-PRODUCTION_CAPABILITY_INVENTORY.md), hợp đồng theo [07](07-BACKEND_AND_SPEC_DEPENDENCIES.md).

## Bề mặt chưa có lối vào tương đương

| Nhóm | Luồng cần biểu diễn | GAP |
|---|---|---|
| Danh tính | Login, register, OAuth callback, verify/resend, forgot/reset, MFA challenge và recovery, hết phiên và đăng xuất | 001–005 |
| Workspace đầu tiên | Tạo workspace, nhận invitation và tạo board từ trạng thái trống. Switcher đã có | 009–010 |
| Tài khoản và bảo mật | Profile, connected accounts, MFA enrollment, recovery codes, sessions, PAT và delete account | 006–008 |
| Quản trị workspace | Đổi tên, default board, xóa và audit log/export | 013–014 |
| Việc cá nhân | Lọc việc xuyên board, gồm cả done và phân trang. Có thể mở rộng widget | 017 |
| Quản trị board | Board settings, archive drawer, labels, custom fields và export | 019–020,027–028,031–032 |
| Backlog và sprint | Rank, tạo/sửa, phân bổ, start, complete và xử lý việc dở | 023 |
| Reports | Cycle, lead, CFD, burndown, workload | 025 |
| Automation | Rule, executions, template và recurring | 026 |
| AI xuyên app | Chat, Q&A, breakdown và duyệt tạo task. AI board draft từ luồng tạo board | 044,046 |

Đây là nhóm công việc. Có thể dùng tab, modal hoặc drawer trong layout đã duyệt.

## Màn đã có và phần còn thiếu

| Màn | Giữ lại | Bổ sung |
|---|---|---|
| Shell | Switcher, menu mobile, Ctrl K, bell, đổi ngôn ngữ/theme | Profile/logout, session return-to, search xuyên scope, giữ locale, đổi view bằng phím ngoài Kanban |
| Dashboard | Persona, ghim, widget, lọc và mở task | My Tasks đầy đủ, progress theo khoảng, activity có tải thêm, nguồn và trạng thái thiếu dữ liệu |
| Kanban | Search, tạo nhanh, move, drag touch/pointer/phím | Cấu hình cột/WIP, preset, khóa kéo lúc lọc, undo, conflict và reconnect |
| Task | Title, deadline, reply, reaction, checkbox, link PR/CI theo dữ liệu | Description, assignee, priority, type, points, start, labels, dependencies, custom fields, CRUD checklist, mention/edit/delete, files, watchers, activity, summary, archive/restore/delete |
| List | Sort, search, chọn dòng, ẩn cột, paging | Preview desktop và bulk move/assign/priority/archive, bộ lọc chung |
| Calendar và Sprint | Chọn tháng/năm, ngày, mở task, lọc trạng thái và xem thanh thời gian | Week, Timeline zoom và edit schedule, lifecycle sprint riêng |
| PR/CI và AI | Lọc run, xem step, nhận/chuyển giao, AI retry, diff, checklist, MCP copy | Commit history, nhiều PR theo task, review/check theo head, stale attempt, cluster, lỗi thiếu summary và ghi item một phần |
| Inbox | Search, lọc, đọc một/tất cả, đánh dấu chưa đọc, mute task, retry | Tải thêm, mute tại board/detail, trạng thái mất quyền và đồng bộ khi reconnect |
| Settings | Channels, Members, Repos và Preferences đều có interaction | Role ADMIN, remove/transfer, invitation nhập tự do và chọn role, cấu hình repo/secret một lần, CRUD webhook và chọn sự kiện ngoài CI |

## Kiểm tra lại bằng trình duyệt

- Mở avatar chỉ có Cài đặt. Mở Tạo công việc có một input, Hủy và Tạo. T-201 có tiêu chí và link CI, T-198 vẫn có sửa title, hạn, reaction và reply. Không kết luận thiếu PR từ một task không liên kết.
- Chọn T-201 trong List làm xuất hiện Bỏ chọn tất cả. Không có bulk mutation. Mở thông báo đầu giảm 4 → 3 và xuất hiện Đánh dấu chưa đọc.
- Mở từng tab settings. Members có mời/đổi/thu hồi. Repos có kết nối, xem lỗi và thay khóa. Preferences có năm nhóm × hai kênh, giờ, múi giờ, xem trước và lưu.
- Probe đầu dùng selector role dạng attribute không bắt native dialog. Đã chạy lại từng route độc lập và xác nhận các control trên. Lần này kiểm tra hiện diện và thao tác chọn lọc. Drag, timeout, handoff, retry và responsive dùng thêm [log trước cùng SHA](evidence/runtime.md). Không kiểm tra backend live.

## Không tính là thiếu UI

Claim/handoff, đổi kết quả run demo, mark unread, pin/seen, lịch sử gửi mẫu và dashboard aggregation đã có biểu diễn. Xác định phạm vi dữ liệu trước khi tích hợp. DND, quản lý thiết bị push, profile edit và đổi mật khẩu qua API M-003 chưa mặc định là parity SPA. Restricted demo T-085 là gate riêng.
