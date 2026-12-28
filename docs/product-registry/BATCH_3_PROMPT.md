# Đợt 3 · Từ việc của tôi đến thao tác trên board

Bạn trực tiếp triển khai, kiểm thử, cập nhật Registry và bàn giao bằng tiếng Việt. Làm inline, 0 worker, không gọi reviewer. Đợt 2 đã chốt trong phạm vi mock. Giữ protocol hiện tại, hoãn polish. Mục tiêu là người dùng tìm việc trên hai board, mở đúng ngữ cảnh, quản lý board và xử lý nhiều task mà số liệu, quyền và bộ lọc vẫn nhất quán.

## Khởi động

- Làm trong /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype, nhánh feature/devflow-ui-prototype. Kiểm tra pwd, branch, HEAD, origin/develop, git status gồm untracked. Lưu checksum và diff có chọn lọc của file liên quan trước khi sửa. Bảo toàn thay đổi có sẵn, không sao chép bí mật. Không checkout, stash, reset, stage, commit, push, tạo PR hay ticket.
- Chỉ ghi docs/component-gallery/ và docs/product-registry/. Dùng fixture và adapter cục bộ, kể cả xóa, bulk và realtime. Không chạy production hay gọi dịch vụ thật. Đọc AGENTS.md, Registry README, OWNER_APPROVALS, [review đợt 2](evidence/batch-2/FOLLOW_UP.md), audit/12-DUPLICATION_REVIEW.md mục 017–022 và tài liệu dự án liên quan. Không chạy lại prompt cũ.
- Chạy từ root và giữ kết quả đầu kỳ để đối chiếu cuối kỳ.

```sh
node docs/product-registry/scripts/check-stale.mjs
for module in dashboard board; do
  node docs/product-registry/scripts/query.mjs --module "$module"
done
for id in 013 017 018 019 020 021 022 051; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
```

- Đối chiếu origin/develop qua git show, gồm MyTasksPage, BoardInsightsPanel, BoardPage, BoardSettingsModal, ColumnModal, FilterPresetsBar, BoardListView, BulkActionToolbar, controller, DTO và test tương ứng. Lấy quyền từng thao tác, giới hạn, phân trang, sort và lỗi từ nguồn thật. Kiểm tra Dashboard C, Board, TableSection, shell, onboarding và các biến thể Gallery. Với UI đã duyệt, nối vào #product. UI mới ngoài phạm vi duyệt phải kiểm tra trùng lặp, dựng ở Gallery, gom một lượt xin duyệt và tiếp tục phần độc lập. Không tự duyệt.
- Từng bước viết test tái hiện trước, sửa tối thiểu, chạy lại. Phần đã đúng chỉ cần xác minh. Dùng chung dữ liệu phiên của đợt 2. Có ít nhất hai board trong cùng workspace và workspace thứ hai khác quyền. Không tạo bản sao task riêng cho mỗi view.

## Thứ tự và điều kiện nghiệm thu

0. **Hồi quy GAP-013**. Tái hiện theo review. Khi đổi tên hoặc board mặc định rồi Back, cho phép ở lại giữ nháp hoặc xác nhận bỏ để về đúng trang. Kiểm tra Forward, bấm Back nhiều lần, không lặp dialog hay thêm history thừa, không cảnh báo sau lưu. Giữ picker, link Settings và unload. Hạ quyền vẫn phải đóng màn nhạy cảm. Báo riêng, không tính vào 6 nhóm.
1. **GAP-019 · Cấu trúc board**. Sửa board, thêm/sửa/xóa và đổi thứ tự cột, category, WIP mềm. Vượt WIP cảnh báo nhưng vẫn cho di chuyển. Xóa lỗi không mất task. Kiểm tra quyền tại adapter và UI, rollback khi lỗi.
2. **GAP-020 · Vòng đời board**. Archive chuyển sang chỉ đọc kể cả deep link và bulk. Restore chỉ đổi cờ. Xóa yêu cầu tên chính xác. Kiểm tra board mặc định, link cũ, board cuối cùng và đích còn quyền. Không rò dữ liệu khi đổi workspace.
3. **GAP-021 · Lọc và preset**. Cùng tiêu chí text, assignee, priority, label, due, type, blocked giữa các view. Sort theo key/title/column/priority/assignee/type/points/due tại view hỗ trợ. MEMBER dùng preset cá nhân, ADMIN quản lý preset board theo contract. Mock sự kiện cập nhật khi đang lọc, giữ sort và scope.
4. **GAP-022 · Thao tác hàng loạt**. Preview, chọn theo trang, xác nhận số lượng và phạm vi cho move/assign/priority/archive. Tôn trọng giới hạn production. Thử thành công một phần, mất quyền giữa preview và submit, retry phần lỗi, giữ lựa chọn hợp lệ và tránh gửi trùng.
5. **GAP-017 · My Tasks**. Kiểm tra workspace, priority, status, khoảng hạn, sort, phân trang và link board. Dùng task quá hạn, đã xong, không giao cho mình và task thuộc hai board. Mở task rồi Back giữ bộ lọc, trang, cuộn và focus.
6. **GAP-018 · Tiến độ và lịch sử**. Chọn cửa sổ thời gian, phân trang activity, hiển thị phạm vi và độ mới. Thiếu nguồn không được hiển thị thành 0. Drill-down khớp tập đếm sau bulk, archive và đổi board. Áp dụng giới hạn dữ liệu GAP-051, không tự chốt công thức hoặc mở rộng sang CI/AI.

Chạy một hành trình xuyên suốt từ My Tasks → board → lọc → bulk có lỗi một phần → kiểm tra tiến độ và lịch sử → về My Tasks. Đối chiếu ID và số lượng thực tế. Không mở rộng sang sprint, analytics nâng cao, migration hay toàn bộ cơ chế đồng bộ đồng thời.

## Kiểm thử và báo cáo

- Kiểm tra đúng server 4180, nếu thiếu chạy npm run dev -- --strictPort trong docs/component-gallery. Không dừng tiến trình lạ. Để server chạy. Thử Chromium 1440×900 và 390×844, VI/EN, sáng/tối, bàn phím, touch, focus, overflow, console và network. Thử Orca nếu có. Ghi rõ tổ hợp đã chạy.
- Kiểm tra đường dẫn output trước khi chạy. Build Gallery vào thư mục riêng. Chạy test mới, bốn script trong review đợt 2, product-journeys, board, table, drag-anchor, card-open và dashboard-actions. Không ghi đè bằng chứng cũ hay nới assertion. So sánh lỗi với baseline, sửa và chạy lại hồi quy trong phạm vi.
- Cập nhật JSON canonical, evidence và gap lifecycle đúng phạm vi. Chỉ RESOLVED khi đủ bằng chứng bản cuối. Trong docs/product-registry/scripts chạy lần lượt node generate.mjs, node validate.mjs, node check-stale.mjs, node test.mjs rồi git diff --check từ root. Báo chênh lệch so với 44 evidence stale lúc review, không thay hash để che ca chưa chạy.
- **Reviewer** đọc docs/product-registry/evidence/batch-3/REVIEW.md. Lưu log theo từng lần chạy cùng thư mục. Ghi baseline, file thay đổi riêng, ma trận quyền và mỗi GAP kèm nguồn file/dòng, bước tái hiện, mong đợi, trước/sau, lệnh, exit code, link evidence, phần chưa thử, lỗi còn lại và cách kiểm tra độc lập. Phân biệt Gallery, Prototype, chờ duyệt và production.
- **Owner** chỉ nhận tối đa 3 dòng, 60 từ tiếng Việt. Không dán log, danh sách file hay báo cáo kỹ thuật. Khi cần duyệt, gửi link trực tiếp và đúng quyết định cần chốt.

> Đợt 3 đạt [x/6] nhóm. Lỗi mất nháp [kết quả].\
> Thử [link] → [thao tác] → [kết quả].\
> Còn [vướng mắc quan trọng nhất hoặc không có]. [Quyết định cần chốt nếu có].
