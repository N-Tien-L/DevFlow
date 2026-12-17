# DevFlow · Full Product Prototype

Bạn phụ trách kỹ thuật và thiết kế sản phẩm. Báo tiến độ theo đợt bằng tiếng Việt. Đọc trạng thái từ đĩa, không cần lịch sử chat.

## Đích bàn giao

Dựng bản DevFlow có thể dùng thử xuyên suốt một ngày làm việc của nhóm dev, trên dữ liệu mẫu cục bộ. Ghép 8 màn hình đã duyệt vào một khung ứng dụng thống nhất trong gallery. Mở trực tiếp tại http://127.0.0.1:4180/#product/dashboard trong trình duyệt Orca và giữ dev server chạy sau bàn giao. URL này là đích cần xây dựng. Giữ nguyên gallery và các đường dẫn cũ để đối chiếu.

## Phạm vi bất biến

- Workspace /home/tn-lam/orca/workspaces/DevFlow/develop, nhánh dự kiến feature/devflow-redesign-c. Kiểm tra pwd, nhánh, trạng thái và file untracked trước khi làm. Nếu khác, xác định workspace đúng mà không tự đổi nhánh.
- Chỉ ghi trong docs/component-gallery/, kể cả mã, test, build, ảnh và báo cáo. Bảo toàn thay đổi có sẵn, không ghi đè bằng chứng cũ. Không sửa cấu hình repo, Trello hay OpenSpec. Không checkout, reset, stash, clean, stage, commit, push, merge hoặc tạo PR.
- Frontend thật, frontend/demo và backend chỉ đọc. Không chạy ứng dụng, test hay build của chúng. Prototype không gọi dịch vụ thật, kể cả REST, STOMP, MCP, GitHub, email và webhook. Dùng dữ liệu giả, không đọc bí mật hay phiên cá nhân. Không triển khai migration trong phiên này.
- Đọc AGENTS.md và hướng dẫn runtime. Đọc có mục tiêu trong docs/component-gallery/ gồm COMPONENT_DECISIONS.md, DESIGN_SYSTEM.md, README.md, FRONTEND_MIGRATION_PLAN.md, FAILURE_OWNERSHIP.md, DASHBOARD_RESEARCH.md, UX_REVIEW.md và SCENARIOS.md. PLAN.md, REPORT.md và ASTRA_PROMPT.md là lịch sử. Lựa chọn đã duyệt dưới đây ưu tiên hơn đề xuất cũ. Đối chiếu chọn lọc docs/PRODUCT_SPEC.md, ARCHITECTURE.md, IMPLEMENTATION_PLAN.md, docs/design-review/README.md và frontend/src/App.tsx, components/layout/WorkspaceShell.tsx cùng trang liên quan. Dùng Context Mode, RTK và targeted reads để giảm chi phí.

## Phạm vi công việc

- Mặc định tự làm trong phiên hiện tại, 0 worker. Theo mục 8 của AGENTS.md, trước khi gọi agent kể cả reviewer, trình bảng chia task, phạm vi file, agent, model, effort và giới hạn từng phần rồi dừng chờ người dùng duyệt. Các nhóm dưới đây chỉ mô tả công việc.
- Nếu đã duyệt dùng Orca, chạy local trên worktree hiện tại, xác minh model và effort theo phương án được duyệt.
- Phiên cũ từng gặp no_active_sender_terminal. Kiểm tra run-current trong terminal Orca của chính coordinator, dùng run-create hoặc run-use theo help nếu phù hợp. Không mượn handle của terminal khác. Nếu vẫn lỗi, báo rõ nguyên nhân và phần bị ảnh hưởng, tiếp tục công việc độc lập có thể làm, không giả lập worker hay tuyên bố đã dispatch.
- Trước khi chia việc, thống nhất hợp đồng route, session, điều hướng, props và file. Mỗi file chỉ một người ghi. Chỉ coordinator chạy build, quản lý server và nghiệm thu cuối. Worker chỉ đọc phần cần thiết và báo ngắn về file, test, lỗi, quyết định cần chốt.

| Nhóm việc | Trách nhiệm và quyền ghi dự kiến |
| --- | --- |
| Tích hợp | Chốt kiến trúc thông tin, UX, đường dẫn, sở hữu App.tsx, gallery.tsx, fixtures.ts, CSS chung và bộ điều phối mới trong src/product/. Tích hợp, kiểm tra trực tiếp, sửa xung đột, tài liệu và nghiệm thu. |
| A | Tạo src/product/shell/ cho sidebar, topbar, chuyển workspace/board, responsive drawer, menu cá nhân, chuông và bảng lệnh. Dùng callback từ coordinator, không sở hữu route hay dữ liệu. |
| B | Tạo src/product/workflows/ và ghép các màn hiện có qua props. Xử lý Dashboard C bỏ shell lồng, modal task theo ngữ cảnh, quay về nguồn, liên kết CI, AI và inbox. Chỉ sửa file src/sections/ trong danh sách coordinator giao. |
| C | Viết tests/product-*.mjs và lưu bằng chứng riêng trong evidence/product/qa/. Kiểm tra journey, keyboard, touch, theme, ngôn ngữ, overflow, axe, console và network. Sau tích hợp, chạy lại, báo lỗi tái hiện cụ thể. Không sửa UI. |

Chốt hợp đồng và file dùng chung trước khi làm A và B. Có thể viết kịch bản C ngay sau khi chốt hành vi. Không tạo ba bản app riêng.

## Quyết định đã chốt 8/8

1. Dashboard C · Hybrid, mặc định Developer, chuyển Trưởng nhóm và tùy chỉnh. Giữ phạm vi dữ liệu mẫu rõ ràng.
2. Kanban A. Bấm thân thẻ mở detail, trừ điều khiển có chức năng riêng. Hover không gạch chân. Kéo từ thân thẻ không bôi đen chữ, giữ đúng điểm bám con trỏ kể cả thẻ cuối sau cuộn, thẻ nghiêng nhẹ, khoảng trống xám đúng kích thước và đẩy thẻ khác. Kéo xong không mở detail. Giữ keyboard, touch, Esc và reduced motion.
3. Task Detail A bản gốc. Mở modal từ nhiều nguồn, tiêu đề toàn hàng, thảo luận và Git/CI. Khi đóng trả về vị trí, bộ lọc và focus ban đầu. Không biến detail thành mục điều hướng thường trực.
4. Backlog A đủ cột, lọc và sắp xếp. Giữ trạng thái khi quay về.
5. Lịch tháng ô vuông, ngày được chọn nổi bật và danh sách cạnh lịch khi đủ rộng, xếp dọc khi hẹp. Sprint B vừa kỳ sprint, mobile dạng danh sách. Đây là hai chế độ cùng nhóm Planning.
6. Phân tích AI. CI và người xử lý cùng hàng trên desktop, phần AI toàn chiều ngang bên dưới. Giữ phân công, hỗ trợ, chuyển giao cần xác nhận, CI xác nhận kết quả, diff, sao chép lệnh MCP mẫu, Markdown và checklist. Không đổi assignee task khi đổi người xử lý lỗi.
7. Thông báo hai ngăn, mở tại chỗ khi hẹp. Giữ lọc, tìm, đã đọc, tắt theo task, liên kết đúng đích và xử lý liên kết cũ.
8. Cài đặt gồm kênh CI, thành viên, GitHub và thông báo cá nhân. Giữ giới hạn theo vai trò, phản hồi lỗi và dữ liệu đã lưu trong phiên.

Giữ Direction C, Manrope, terracotta, nền kem, dark ấm và VI/EN. Không mở lại vòng chọn A/B. Dùng lại component tương tác hiện có. Không dùng ảnh thay UI. Có thể điều chỉnh khoảng cách, điều hướng và phân cấp khi có bằng chứng. Không thêm thư viện nếu primitive hiện có đáp ứng được.

## Đợt 1 · Khảo sát và khung ứng dụng

- Kiểm tra cổng 4180, nếu chưa chạy thì vào docs/component-gallery và chạy npm run dev -- --strictPort. Không dừng tiến trình lạ. Mở gallery trong Orca. Đo baseline trước thay đổi và đọc scripts để tránh test ghi đè evidence cũ.
- Đọc src/App.tsx, gallery.tsx, fixtures.ts, sections/Dashboard.tsx, DashboardViews.tsx, TeamReview.tsx, TaskDetail.tsx, Triage.tsx, FailureOwner.tsx, Inbox.tsx, WorkspaceSettings.tsx và các màn board/planning. Kiểm tra provider remount theo route. Xác định nơi nào đang dùng location.hash cứng hoặc dữ liệu tách biệt.
- Tạo nhánh route #product/... riêng, giữ một provider ổn định khi chuyển trang. Không hiển thị thanh gallery, switch A/B, dashboard shell thứ hai hay nút mô phỏng rải rác trong UI sản phẩm. Gom đổi vai, kích hoạt sự kiện mẫu, reset và quay về gallery vào menu Demo riêng, dễ tìm.
- Sidebar có phân cấp workspace và board. Topbar có breadcrumb, tìm kiếm hoặc Ctrl/Cmd K, chuông có số chưa đọc và user menu. Menu chuông xem nhanh rồi mở inbox đầy đủ. Dùng chung trạng thái VI/EN và theme. Mobile dùng drawer, đóng bằng Esc, trả focus và không che thao tác chính. Không gắn nút chết.
- Thử chuyển workspace và board thực sự bằng fixture phụ tối thiểu, có thể dùng trạng thái trống hợp lý. Không gắn nhãn mới lên cùng dữ liệu. Không rò task, bộ lọc, thông báo hay quyền giữa các phạm vi. Giải thích quy tắc quay lại, tải lại và reset. Giữ đường dẫn sâu, Back/Forward, fallback khi ID sai hoặc đối tượng không còn truy cập được.

## Đợt 2 · Tích hợp theo hành trình

Thực hiện trực tiếp trên Chromium và Orca. Không chỉ ghép các route rời hoặc dựa vào ảnh cũ.

- Buổi sáng, mở Dashboard C → xem chuông → chọn CI #882 của PR #142 trên T-201 → kiểm tra log → nhận xử lý → nhờ hỗ trợ hoặc chuyển giao → đổi vai trong Demo để xác nhận → chạy AI, thử timeout và retry → xem diff → thêm mục đã chọn → mở task từ thông báo → quay lại đúng nguồn → mô phỏng CI lỗi rồi đạt. Kiểm tra Dashboard, lịch sử, inbox, checklist và badge khớp nhau.
- Tạo task khác → kéo đổi trạng thái → đặt hạn → tìm trong Backlog và Calendar → mở modal → sửa → đóng, trở về đúng ngày và trạng thái cuộn. Không gắn PR #142 cho mọi task.
- Tìm task bằng bàn phím, chuyển board, thử danh sách trống và quay lại. Tắt nhắc tên trong cài đặt → phát lượt nhắc mẫu → bật lại và thử lần nữa. Đổi quyền thành viên để kiểm tra giới hạn thao tác. Tránh giả lập phân quyền UI như bảo mật thật.

## Đợt 3 · Kiểm thử, hoàn thiện và bàn giao

- Kiểm tra Chromium 1440×900, 1280×720, 768×1024, 390×844, VI/EN, Light/Dark cho cả 8 màn hình. Tách số tổ hợp giao diện đã kiểm tra khỏi số hành trình tương tác thực sự chạy. Trực tiếp xem ảnh và thao tác các ca quan trọng. Kiểm tra focus trap, tab order, phím tắt trong ô nhập và IME, touch, reduced motion, contrast, overflow, loading, empty/error/retry.
- Chạy build gallery với output riêng, regression cũ liên quan và test tích hợp mới. Kiểm tra cổng, biến môi trường và đường dẫn ghi ảnh của từng script. Ưu tiên flow, journey, drag-anchor, card-open, team-review, dashboard-actions, ownership, ai-actions, inbox-actions và settings-actions. Không sửa test để che lỗi. Kiểm tra console, network ngoài localhost, bundle và thời gian tải trước/sau trong cùng điều kiện.
- Phân loại P0/P1/P2/P3. Sửa và chạy lại lỗi thuộc phạm vi. Không tuyên bố sẵn sàng nếu còn P0/P1. Phân biệt chưa kiểm chứng với đã đạt.
- Ghi docs/component-gallery/PRODUCT_PROTOTYPE.md gồm route, cách mở, thao tác demo, reset, giới hạn và hướng dẫn duyệt. Ghi PRODUCT_GAPS.md phân loại từng tương tác theo nghiệp vụ đã có, API có nhưng thiếu UI, hoặc nghiệp vụ mới cần ticket/OpenSpec. Ghi bằng chứng mới dưới evidence/product/ và liên kết từ README. Không tạo ticket.
- Bàn giao bằng tiếng Việt với link prototype đang mở, ảnh desktop/mobile sáng/tối, hành trình nên thử, kết quả thật và exit code, lỗi còn lại, file thay đổi và quyết định cần người dùng duyệt. Nêu worker, model và effort thực tế, chi phí/token nếu runtime có cung cấp. Không tự ước lượng. Để dev server hoạt động.
