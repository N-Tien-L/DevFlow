# Đợt 5 · Tạo, sửa và phối hợp trên task

Bạn trực tiếp triển khai, kiểm thử và bàn giao bằng tiếng Việt. Làm inline, 0 worker, không gọi reviewer. Owner đã chốt đợt 4 trong Product Prototype. Giữ protocol hiện tại, hoãn polish. Mục tiêu là tạo task từ board, cập nhật trong modal, phối hợp qua bình luận và phục hồi sau xung đột mà dữ liệu ở các view vẫn khớp nhau.

## Điểm xuất phát

- Worktree /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype, nhánh feature/devflow-ui-prototype. Kiểm tra pwd, branch, HEAD, origin/develop và git status gồm untracked. Lưu diff và checksum đầu kỳ có chọn lọc, không lưu bí mật. Giữ nguyên thay đổi có sẵn. Không đổi nhánh, stash, reset, stage, commit, push, tạo ticket hay PR.
- Chỉ ghi docs/component-gallery/ và docs/product-registry/. Production, demo và spec chỉ đọc. Dùng fixture, adapter và sự kiện cục bộ. Không chạy production, gọi API, STOMP, upload hay gửi thông báo thật.
- Đọc AGENTS.md, quy tắc Registry, README, OWNER_APPROVALS, [review đợt 4](evidence/batch-4/FOLLOW_UP.md), audit/12-DUPLICATION_REVIEW.md mục 029–034 và tài liệu dự án liên quan. Chạy từ root và lưu kết quả đầu kỳ.

```sh
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/query.mjs --module task
node docs/product-registry/scripts/query.mjs --reusable --module task
for id in 028 029 030 031 032 033 034 060; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
node docs/product-registry/scripts/query.mjs --decision DEC-023
```

- Đối chiếu origin/develop bằng git show, gồm boardValidation.ts, CreateTaskModal, TaskDetailModal, BoardPage, useBoardSync, boardMutation, UndoToast, ArchivedCardsDrawer, BoardLabelsModal, TaskLabelPicker, TaskDependenciesSection, CommentReactionsBar và controller, service, DTO, test tương ứng. Kiểm tra Board, TaskDetail A, CommentReactions, Kibo Kanban, product/board-review, shell và deep link hiện có. Dùng một nguồn task theo board và phiên. Giữ modal, vị trí cuộn, focus và bộ lọc của nơi mở.
- Áp dụng UI đã duyệt vào Product. UI mới ngoài phạm vi duyệt cần kiểm tra trùng lặp, dựng ở Gallery và gom link xin duyệt một lượt. Tiếp tục phần độc lập. Không tự duyệt. Với DEC-023/GAP-060, kiểm tra bằng chứng owner trước khi đổi giới hạn đã chọn. Nếu chưa chốt, dựng bản Gallery theo production và xin quyết định chung cho tiêu đề và bình luận. Không để việc này chặn phần khác.

## Việc chuyển tiếp, không tính vào 6 nhóm

1. Tái hiện PDF thiếu task theo review. Sửa phân trang để đủ task trong phạm vi, đối chiếu ID bằng trình đọc PDF và CSV tại 45, 46 và nhiều trang, có/không gồm archived. Kiểm tra tiếng Việt, giới hạn và tải lại. Không chỉ kiểm tra header, count hoặc textPreview.
2. Ổn định batch-4-e2e bằng cách chờ dialog đóng thực sự và định vị chính xác nút. Chạy lặp ít nhất 3 lần, giữ assertion. Dùng thư mục tải tạm riêng mỗi lần cho cả hai script trình duyệt, không xóa thư mục dùng chung.
3. Tái hiện Registry test dòng 64. Kiểm kê diff so với baseline, phân loại evidence ảnh hưởng và chạy lại đúng phạm vi trước khi cập nhật metadata. Giữ bằng chứng cũ và trạng thái chưa kiểm chứng, không nới assertion hay thay hash hàng loạt để che lỗi. Kiểm tra lại sau thay đổi cuối.

## Sáu nhóm nghiệm thu

Viết test tái hiện trước khi sửa. Phần đã có chỉ cần xác minh. Mỗi nhóm thử quyền ở UI và adapter, board archive, mất quyền, chuyển workspace khi đang tải, lỗi và retry. Tôn trọng phạm vi dữ liệu của Platform, Mobile và Studio.

1. **GAP-029 · Tạo và sửa.** Chọn cột, gán và bỏ gán, đủ priority kể cả URGENT, Markdown an toàn, start/due và tiêu đề. Thử trắng, 255/256 code point, emoji, mô tả 10.000/10.001, khoảng ngày ngược. Giữ draft khi lỗi, xác nhận bỏ sửa khi đóng hoặc Back. Đồng bộ Kanban, Backlog, My Tasks, Calendar và Timeline. Bảo toàn custom fields và sprint.
2. **GAP-030 · Thứ tự và xung đột.** Khóa kéo khi lọc hoặc cột chưa tải đủ, mở sau clear/load. Kiểm tra thứ tự sau move, lỗi rollback, undo move/archive đơn và bulk. Mô phỏng If-Match cũ, giữ draft để so sánh, tải lại hoặc bỏ. Remote delete khóa lưu. Reconnect nạp snapshot, bỏ event lặp hoặc sai board. Không để phản hồi muộn ghi đè bản mới.
3. **GAP-031 · Vòng đời.** Archive loại khỏi các view active. Drawer phân trang, restore, xác nhận xóa vĩnh viễn theo quyền. Thử link cũ, hủy xóa, task vừa bị xóa ở phiên khác, bộ đếm và export includeArchived. Xác minh không hồi sinh task đã xóa khi undo.
4. **GAP-032 · Nhiều nhãn.** CRUD tên và màu, gắn/gỡ nhiều nhãn theo ID, lặp thao tác không nhân đôi. Tên trùng hoặc 429 giữ dữ liệu. Chuyển fixture một tag tương thích với preset cũ. Kiểm tra OR giữa các nhãn, AND với điều kiện khác trên Kanban và Backlog.
5. **GAP-033 · Loại, điểm và phụ thuộc.** Theo contract issue type và story points, phân biệt 0 với chưa nhập nếu được phép. Thêm/gỡ liên kết hai chiều, mở task liên quan rồi quay lại đúng nguồn. Chặn tự liên kết, chu trình và truy cập ngoài quyền. Đồng bộ blocked count, badge, filter và workload.
6. **GAP-034 · Thảo luận.** Phân trang, reply, mention đúng workspace, gửi lỗi giữ nháp, tránh gửi trùng, 5.000/5.001 ký tự và emoji. Tác giả sửa/xóa, ADMIN xóa nhưng không sửa của người khác. Thử conflict lúc sửa, thêm/bỏ reaction và đếm sau retry. Giữ phần Git/CI hiện tại.

Chạy xuyên suốt từ tạo task → gắn nhiều nhãn → chặn bằng task khác → sửa đồng thời → khôi phục nháp → mention và reaction → archive → restore → mở lại từ My Tasks. So sánh ID, quyền và dữ liệu trước/sau. Để GAP-035–037 cho đợt sau, bảo toàn checklist, watcher, file và lịch sử đang có.

## Kiểm chứng và báo cáo

- Kiểm tra đúng Gallery cổng 4180, nếu cần chạy npm run dev -- --strictPort trong docs/component-gallery. Không dừng tiến trình lạ. Mở http://127.0.0.1:4180/#product/board và để server chạy. Thử Chromium 1440×900 và 390×844, VI/EN, sáng/tối, bàn phím, IME, touch, focus, overflow, console và network. Thử Orca nếu có. Phân biệt hành trình thực chạy và số tổ hợp UI.
- Build Gallery ra thư mục riêng. Chạy test mới, ba script batch-4, batch-3-model, batch-3-product, batch-3-product-board, card-open, drag-anchor và product-journeys. Kiểm tra output trước khi chạy, giữ nguyên evidence cũ. Tách lỗi baseline và sửa hồi quy trong phạm vi.
- Cập nhật JSON canonical, evidence và lifecycle. Trong docs/product-registry/scripts chạy node generate.mjs, node validate.mjs, node check-stale.mjs và node test.mjs. Chạy git diff --check từ root. Báo chênh lệch với đầu kỳ thực tế và mốc review 23 đường dẫn preview thay đổi, 59 evidence stale. Không báo xanh nếu còn test lỗi.
- **Reviewer** đọc docs/product-registry/evidence/batch-5/REVIEW.md. Lưu log riêng từng lần, baseline, thay đổi riêng, ma trận quyền, nguồn file/dòng, bước tái hiện, trước/sau, lệnh và exit code, link evidence, lỗi còn lại và cách kiểm tra độc lập. Tách Gallery, Product, chờ duyệt và chưa thử. Chỉ RESOLVED khi đủ bằng chứng trên bản cuối.
- **Owner** nhận tối đa 3 dòng, 60 từ tiếng Việt. Không dán log, danh sách file hay báo cáo kỹ thuật. Khi cần duyệt gửi link trực tiếp và quyết định cụ thể.

> Đợt 5 đạt [x/6] nhóm trên Prototype. [Tình trạng việc chuyển tiếp].\
> Thử [link] → [thao tác] → [kết quả].\
> Còn [vướng mắc chính hoặc không có]. [Quyết định cần chốt nếu có].
