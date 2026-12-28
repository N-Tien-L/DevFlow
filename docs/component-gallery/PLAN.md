# DevFlow Component Gallery — kế hoạch sau Direction C

Ngày cập nhật 16/12/2026 · Nhánh `feature/devflow-redesign-c` · Mốc đối chiếu `feeedca` gồm `origin/develop` tại `bcc136d`.

Đích bàn giao là **một trang preview độc lập** để thử, so sánh và chọn component bằng cùng dữ liệu DevFlow. Người duyệt phải thử được một luồng từ task, PR và CI thất bại đến đề xuất AI, rồi xem thông báo. Giữ [Direction C](../design-review/README.md) với Manrope, cam đất, nền kem, chế độ tối ấm và bố cục hai ngăn khi đủ rộng.

## Phạm vi và nguyên tắc

- Chỉ ghi trong `docs/component-gallery/`. Giữ nguyên file có sẵn ngoài phần được giao. Gallery có thể vẫn untracked. Không dùng Git để khôi phục, dọn hay chuyển nhánh. Không stage, commit, push, tạo PR hoặc sửa Trello.
- Đọc chọn lọc mã đã merge để đối chiếu hành vi. Không sửa, import hay chạy ứng dụng trong `frontend/`, kể cả `frontend/demo`. Không kết nối backend, gửi webhook, dùng dữ liệu thật hoặc yêu cầu khoá API.
- Giữ Vite, React 19, TypeScript 5.8, Tailwind 4, shadcn radix-nova và các ví dụ đang có. Chỉ thêm dependency cục bộ sau khi kiểm tra phiên bản, giấy phép, kích thước và khả năng thay thế. Không cài cả bộ thư viện chỉ để xem mẫu. Một người chịu trách nhiệm package và lockfile.
- Một trang có bốn cách xem **Theo thư viện**, **Theo nghiệp vụ**, **So sánh**, **Màn hình mẫu**. Dùng chung component, dữ liệu và trạng thái. Chỉ mount bản đang xem khi có ID, portal, phím tắt hoặc chi phí render lớn. Giữ liên kết cũ `#shadcn`, `#kibo`, `#ai`, `#table`, `#feedback`, `#mantine`, `#overview` hoạt động khi tải trực tiếp và khi quay lại.

## 1. Khảo sát và xác nhận lỗi

- [ ] Ghi lại phiên bản thực cài, build ban đầu, kích thước tài nguyên tải lần đầu và ảnh đại diện. Tái hiện kéo T-201 sang T-204 và T-181 ở dev lẫn preview. Ghi stack và tình trạng `#root`. Đối chiếu danh sách dưới đây với mã hiện tại trước khi sửa.
- [ ] Xem [ReUI Kanban](https://reui.io/components/kanban), [ReUI](https://reui.io/components), [Dice UI Table](https://diceui.com/docs/components/radix/data-table), [Dice UI Kanban](https://diceui.com/docs/components/base/kanban) và ít nhất một nguồn khác phù hợp. So với Kibo, shadcn, Mantine đang dùng. Ghi URL nguồn, giấy phép, API tương thích và điểm đánh đổi. Phân biệt mẫu đã chạy với mẫu chỉ đọc tài liệu.
- [ ] Thử học thao tác [chuyển thẻ của Trello](https://support.atlassian.com/trello/docs/moving-cards-or-lists/), [zoom timeline của Linear](https://linear.app/docs/timeline), cách review diff của GitHub. Tham khảo thêm Plane, ClickUp hoặc nguồn có thể truy cập. Dùng dữ liệu giả, chỉ quan sát. Nếu cần đăng nhập để xem nội dung riêng, mở trang đăng nhập và nhờ chủ tài khoản tự đăng nhập. Tiếp tục phần độc lập. Không sao chép nội dung riêng tư, cookie hoặc thông tin phiên.
- [ ] Chọn 2–3 phương án chạy được cho từng nhóm Kanban, Table, Calendar, tính cả bản hiện có. Nếu thư viện khác không phù hợp, cho phép biến thể bố cục hoặc tương tác riêng trên cùng primitive và ghi rõ nguồn. Mỗi phương án phải có khác biệt có ích cho một thao tác cụ thể.

## 2. Khắc phục 18 finding và chuẩn hoá nền tảng

Các mã dưới đây giữ nguyên số của review ngày 16/12. Mỗi mục cần bằng chứng trước và sau. Nếu thay component, chạy lại cùng kịch bản với bản thay thế. Không để bản gây crash trong chế độ so sánh.

| Xong | Mã | Điều kiện nghiệm thu |
|---|---|---|
| [ ] | P0.1 | Kanban kéo cùng cột, khác cột, cột trống, thả ngoài, Escape, bàn phím đều đúng. Không mất/trùng thẻ, sai số lượng, mutate fixture hay làm trắng trang. Kiểm tra overlay `tunnel-rat`, xử lý ID cột khác ID thẻ, cô lập lỗi từng demo. |
| [ ] | P1.1 | Kanban đọc được mã, tiêu đề, nhãn, người phụ trách ở 390 và 1440px. Cho cột đủ rộng, cuộn ngang trong board và thêm menu chuyển thẻ. |
| [ ] | P1.2 | Calendar ở 390px vẫn thấy đủ chọn tháng, năm, hai nút chuyển tháng. Chuyển 12/2026 ↔ 01/2027 đúng, mini calendar dùng được. |
| [ ] | P1.3 | Mantine DonutChart hiển thị trọn vòng, tổng nằm giữa, legend không chồng lên chart. Không cảnh báo kích thước khi mount hoặc đổi chế độ xem. |
| [ ] | P1.4 | Huỷ đóng Dialog và Sheet, trả focus đúng. Tạo, lưu, mời, tìm, xoá attachment và các CTA chính có phản hồi mô phỏng. Mẫu tĩnh phải ghi rõ hoặc vô hiệu hoá. |
| [ ] | P1.5 | Gantt thu gọn được sidebar, timeline đọc được trên mobile. Chọn task cuộn tới thanh tương ứng, mốc hôm nay và zoom dùng được. |
| [ ] | P2.1 | Chọn ngày 22 thay 16 cập nhật nhãn Deadline. Xoá ngày và mở lại vẫn đồng bộ. |
| [ ] | P2.2 | Table luôn còn cột định danh, khoá cột chọn, có khôi phục mặc định và nhãn người dùng. |
| [ ] | P2.3 | Sort ưu tiên theo thứ tự nghiệp vụ, có `aria-sort`. Lọc sau khi chọn 5 dòng phân biệt số đang hiển thị và số chọn toàn bảng. Kiểm tra pagination, page size và empty state. |
| [ ] | P2.4 | Dùng một nguồn token cho shadcn, Mantine và màu trạng thái. Kiểm tra màu chữ trên primary, portal, chart và toast cả hai theme. Giữ thứ tự CSS layer đã hoạt động. |
| [ ] | P2.5 | Tree dùng được bằng phím mũi tên, Enter, Space. Tags thêm/xoá bằng phím. Icon, input và vùng cuộn có tên, focus rõ, chỉ một landmark main, không kẹt focus khi đóng overlay. |
| [ ] | P2.6 | Chữ thường đạt contrast ≥ 4,5:1 ở hai theme, đặc biệt ưu tiên Cao và Trung bình. Trạng thái có dấu hiệu ngoài màu sắc. |
| [ ] | P2.7 | Dùng chung fixture, mốc 16/12/2026 giờ Việt Nam và Sprint 14 ngày 16–30/12. Board, table, lịch, Gantt, AI và thông báo khớp ID, ngày, trạng thái. Có cách đặt lại demo. |
| [ ] | P2.8 | Tải trễ chart, Gantt và code highlight khi phù hợp. Đo lại JS, CSS, gzip và request thực. Kiểm tra anchor, loading, lỗi tải và nhảy layout. |
| [ ] | P3.1 | Việt hoá đầy đủ và thử chuyển VI/EN, kể cả ngày, placeholder, aria-label, hướng dẫn và trạng thái. |
| [ ] | P3.2 | Bỏ `columnId` trùng nếu không cần, state điều khiển menu thừa và ép kiểu che lỗi. |
| [ ] | P3.3 | Tách demo có state riêng khỏi section lớn, dùng chung fixture, formatter và helper thực sự lặp. |
| [ ] | P3.4 | README có cách chạy, phiên bản, nguồn và giấy phép, tuỳ chỉnh, thao tác demo, cách test và giới hạn. |

Ưu tiên chứng minh P0 đã hết trên cả hai bản chạy trước khi nhân rộng Kanban. Có thể khảo sát, viết test và sửa các phần độc lập song song. Ghi regression test cho các lỗi chính bằng công cụ sẵn có hoặc bộ test cục bộ tối thiểu.

## 3. Bổ sung nghiệp vụ sau merge

- [ ] **#91** — VI/EN, avatar hiện diện và trạng thái rời bàn, reaction bình luận, bảng trợ giúp phím tắt. Đối chiếu [useBoardShortcuts](../../frontend/src/hooks/useBoardShortcuts.ts). Trong Board, `n` tạo task, `/` tìm, `1–4` đổi view, `?` trợ giúp và Escape đóng lớp trên cùng. Không tranh phím khi gõ, dùng IME hoặc đang mở modal. Ctrl/Cmd+K mở đúng một palette.
- [ ] **#100** — Từ CI lỗi mở phân tích, đối chiếu diff trước/sau, xem rủi ro và đề xuất checklist. Có thể chọn, chấp nhận hoặc bỏ qua đề xuất trên mock state, có trạng thái chờ và lỗi thử lại.
- [ ] **#101** — Mẫu cài đặt Slack, Discord, Teams, trạng thái kết nối và lịch sử gửi giả lập. Có thành công, thất bại và thử lại. Không gửi request ra ngoài.
- [ ] **#94** — Dùng làm bối cảnh kiểm thử. Kiểm tra lại thông báo khi mở link trực tiếp và sau khi mô phỏng đồng bộ. Không sửa CI của repo.

## 4. Ghép các màn hình và so sánh

- [ ] Cung cấp 8 preview chọn được trong trang. Gồm Workspace/Dashboard, Kanban, Task detail, Table/Backlog, Calendar/Roadmap, AI triage, Notification center và Workspace settings. Tận dụng Overview và các demo đã có. Trên mobile, detail mở dạng sheet hoặc màn hình con có đường quay lại.
- [ ] Luồng kiểm chứng dùng một task xuyên suốt. Chuyển cột, mở chi tiết, đổi hạn, kiểm tra bảng và lịch, xem PR lỗi, duyệt checklist AI rồi kiểm tra thông báo. Chuyển theme, ngôn ngữ hoặc view không làm mất thay đổi mock.
- [ ] So sánh Kanban, Table, Calendar trên cùng dữ liệu khởi điểm và cùng kịch bản, có reset. Desktop hiển thị cạnh nhau nếu đủ rộng, mobile chuyển phương án bằng tab. Tách state giữa các phương án khi thử riêng. Ghi rõ nguồn và khác biệt.

## 5. Kiểm thử và quyết định

- [ ] Chạy trong gallery, ghi exit code của `npm run build` và các test thực có. Chạy dev và production preview ở cổng trống, chỉ dừng server do nhóm mở. So với baseline review ban đầu của JS chính 1.934,10 kB, gzip 593,00 kB và CSS 499,93 kB, gzip 73,49 kB. Không che cảnh báo bằng tăng ngưỡng.
- [ ] Chromium ở 1440×900, 768×1024 và 390×844, sáng và tối. Kiểm tra VI/EN, chuột, bàn phím, cảm ứng mô phỏng và viewport thấp. Ghi phiên bản, ảnh trước/sau và lỗi console. Kiểm tra lại cả MessageScroller, copy code, Sidebar, Spotlight, Dropdown, Sonner và DatePicker.
- [ ] Chấm từng phương án 1–5, tính tổng quy đổi trên 100 theo UX 30%, thẩm mỹ 25%, phù hợp DevFlow 20%, accessibility và responsive 15%, hiệu năng và bảo trì 10%. Nêu lý do và đánh đổi. Loại phương án còn P0/P1 khỏi danh sách đề xuất.
- [ ] Ghi kết quả trong README hoặc báo cáo ngắn trong gallery. Chỉ đánh dấu hoàn thành khi có bằng chứng. Nêu phần chưa kiểm tra, lỗi còn lại, đường dẫn ảnh và danh sách file. Đối chiếu trước/sau cả file untracked vì `git diff` có thể bỏ qua gallery.

Phân công và giới hạn chi phí nằm trong [prompt giao việc cho Astra](ASTRA_PROMPT.md).
