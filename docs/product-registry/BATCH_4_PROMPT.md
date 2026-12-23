# Đợt 4 · Lập kế hoạch, quản trị và báo cáo board

Bạn trực tiếp triển khai, kiểm thử và bàn giao trong DevFlow. Làm inline, 0 worker, không gọi reviewer. Giữ protocol và thiết kế đã duyệt, hoãn polish. Mục tiêu là từ một board có thể lập sprint, xếp lịch, cấu hình công việc, xem báo cáo và tải file trên cùng dữ liệu mẫu. Owner dùng Product Prototype để nghiệm thu.

## Trước khi sửa

- Tại /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype, nhánh feature/devflow-ui-prototype, kiểm tra pwd, git status gồm untracked, HEAD và origin/develop. Lưu diff và checksum đầu kỳ có chọn lọc, tránh bí mật. Bảo toàn worktree và evidence cũ. Không đổi nhánh, stash, reset, stage, commit, push, tạo PR hay ticket.
- Chỉ ghi docs/component-gallery/ và docs/product-registry/. Production, demo, spec chỉ đọc. Dùng fixture và adapter cục bộ, không gọi dịch vụ thật, không chạy scheduler thật. Đọc AGENTS.md, quy tắc Registry, README, OWNER_APPROVALS, [review đợt 3](evidence/batch-3/FOLLOW_UP.md), [kiến trúc tích hợp](evidence/batch-3/PROTOTYPE.md), audit/12-DUPLICATION_REVIEW.md mục 023–028 và tài liệu dự án liên quan.
- Từ root chạy và lưu baseline thực tế.

```sh
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/query.mjs --module board
node docs/product-registry/scripts/query.mjs --reusable --module board
for id in 021 023 024 025 026 027 028 018 051; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
```

- Đối chiếu từng nhóm với git show origin/develop, gồm trang, controller, DTO, quyền, giới hạn và test. Kiểm tra TableSection, SprintReview, KiboCalendar, DashboardViews, TaskDetail, shell, routes và product/board-review/session.ts. Dùng chung task, board, quyền và bộ lọc đợt 3. Không tạo kho task độc lập cho từng view. Không dùng demo Gallery riêng để báo đạt Product.
- Tích hợp UI đã duyệt vào #product. Phần mới ngoài phạm vi duyệt phải tra cứu trùng lặp, dựng ở Gallery, gom link xin duyệt một lượt và tiếp tục phần độc lập. Chỉ ghi phê duyệt thực tế. Sau duyệt tích hợp và kiểm tra lại trong Product. Giữ URL cũ, Back/Forward, focus, scope và trạng thái khi quay về.

## Thứ tự và tiêu chí nghiệm thu

Viết test tái hiện trước khi sửa từng phần. Nếu đã đạt, lưu bằng chứng. Mỗi nhóm thử quyền ở cả UI và adapter, chuyển board/workspace khi đang tải, board đã archive, mất quyền, dữ liệu trống và lỗi có thể thử lại.

0. **Hồi quy GAP-021**. Chạy ví dụ trong review. Loại task thuộc cột category DONE khỏi OVERDUE. Kiểm tra T-165, T-160, task quá hạn chưa xong, không hạn, hôm nay, cột DONE tự tạo, chuyển qua lại và preset trên Kanban/Backlog. Giữ TODAY, THIS_WEEK và My Tasks đúng contract. Báo riêng ngoài 6 nhóm.
1. **GAP-023 · Backlog và sprint**. Đối chiếu BacklogSprintPage, BacklogController, SprintController. Điểm vào độc lập bên cạnh Backlog hiện có. Kéo đổi rank, tạo/sửa sprint dự kiến, thêm/bớt task, start chỉ một sprint active mỗi board. Complete cho chọn đích task còn lại về backlog hoặc sprint kế. Lịch sử completed, refresh sau conflict, không mất hay nhân đôi task.
2. **GAP-024 · Calendar và Timeline**. Theo BoardCalendarView, BoardTimelineView và BoardScheduleController. Giữ tháng và danh sách mobile, thêm tuần, điều hướng và zoom. Sửa start/due hợp lệ, chặn khoảng ngược, thử qua ranh giới tháng, múi giờ, ngày đông task và task không hạn. Đối chiếu lại detail, My Tasks và bộ lọc sau lưu hoặc rollback.
3. **GAP-027 · Trường tùy chỉnh**. Theo BoardCustomFieldsModal và TaskCustomFieldsSection. OWNER/ADMIN quản lý định nghĩa, MEMBER nhập giá trị theo quyền. TEXT, NUMBER, SELECT, DATE. Thử 0, rỗng, sai kiểu, option hết hiệu lực, field bị xóa khi form đang mở. Không ghi đè giá trị hợp lệ sau lỗi.
4. **GAP-026 · Tự động hóa**. Theo BoardAutomationPage và các controller rule, template, recurring. Tạo, xem, sửa, xóa, bật/tắt rule và xem execution log. Mẫu có sẵn và tự tạo, tạo task từ mẫu, cấu hình chu kỳ và bật/tắt lịch lặp. MEMBER dùng mẫu nhưng không sửa định nghĩa. Thử sự kiện mẫu lặp và retry, tránh tạo trùng. Ghi rõ phần mô phỏng.
5. **GAP-025 · Báo cáo**. Đối chiếu BoardReportsPage, ReportCharts, BoardReportsController. CFD, cycle time, lead time, workload và burndown theo khoảng hoặc sprint phù hợp. Chỉnh ngưỡng task/point, đối chiếu một tập dữ liệu tính được bằng tay. Giữ lựa chọn khi retry, phân biệt thiếu nguồn với 0. Không suy diễn tiến độ quá khứ từ snapshot Dashboard hoặc tự chốt GAP-018/051.
6. **GAP-028 · Xuất board**. Theo BoardExportMenu và BoardExportController. CSV/PDF theo board và includeArchived. Nêu rõ phạm vi trước khi tải, không ngầm giới hạn theo trang, lựa chọn hoặc bộ lọc UI nếu contract không hỗ trợ. Thử busy, giới hạn, lỗi, retry, hủy khi đổi board. Đọc file tải thật để kiểm tra nội dung, tiếng Việt, ký tự đặc biệt, an toàn công thức CSV và không tải trùng.

Chạy xuyên suốt từ tạo task qua mẫu → nhập field → đưa vào sprint → đổi hạn trên lịch → kiểm tra lại trên board → hoàn tất sprint → xem báo cáo → xuất file. Đối chiếu ID và dữ liệu theo đúng phạm vi từng bước. Thử cả Platform và Mobile, đối chứng Studio. Không mở rộng sang toàn bộ editor task, GAP-030 hay migration.

## Kiểm chứng và bàn giao

- Kiểm tra cổng 4180 đúng Gallery, nếu cần chạy npm run dev -- --strictPort trong docs/component-gallery và để server chạy. Không dừng process lạ. Mở http://127.0.0.1:4180/#product/board. Kiểm tra Chromium 1440×900 và 390×844, VI/EN, sáng/tối, bàn phím, touch, focus, overflow, console và network. Thử Orca nếu có. Ghi tổ hợp và hành trình thực chạy riêng.
- Kiểm tra đường dẫn output trước khi chạy. Build Gallery ra thư mục riêng. Chạy test mới, sáu script batch-3 trong review, sprint-view, calendar-spacing, product-journeys và regression liên quan. Không nới assertion hay ghi đè bằng chứng. Tách lỗi cũ, sửa và chạy lại hồi quy trong phạm vi.
- Cập nhật JSON canonical, evidence và lifecycle theo phạm vi thực tế. Trong docs/product-registry/scripts lần lượt chạy node generate.mjs, node validate.mjs, node check-stale.mjs, node test.mjs. Chạy git diff --check từ root. So sánh với baseline thực tế và 57 bản ghi stale lúc review. Không thay fingerprint để che ca chưa kiểm tra.
- **Reviewer** đọc docs/product-registry/evidence/batch-4/REVIEW.md. Lưu log từng lần chạy riêng. Ghi baseline, thay đổi riêng, ma trận quyền, từng GAP với nguồn file/dòng, bước tái hiện, mong đợi và thực tế trước/sau, link evidence, lệnh và exit code, lỗi còn lại và cách kiểm tra độc lập. Phân biệt Gallery, Product, chờ duyệt, chưa thử và giới hạn production. Chỉ RESOLVED khi đủ bằng chứng trên bản cuối.
- **Owner** nhận tối đa 3 dòng, 60 từ tiếng Việt. Không dán log hay danh sách file. Khi cần duyệt, gửi link trực tiếp và quyết định cần chốt.

> Đợt 4 đạt [x/6] nhóm trên Prototype. Lỗi Quá hạn [kết quả].\
> Thử [link] → [thao tác] → [kết quả].\
> Còn [vướng mắc chính hoặc không có]. [Quyết định cần chốt nếu có].
