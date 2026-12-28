# Product Design Review · DevFlow Component Gallery

16/12/2026 · `feature/devflow-redesign-c` · [Mở gallery](http://127.0.0.1:4180/) · [Quyết định](COMPONENT_DECISIONS.md) · [Design system](DESIGN_SYSTEM.md) · [Kế hoạch áp dụng](FRONTEND_MIGRATION_PLAN.md)

## Kết luận

**Sẵn sàng để duyệt thiết kế.** Giữ Manrope, terracotta và hai nền ấm. Điểm mạnh là đọc mã, chủ việc, hạn và nguyên nhân CI trong cùng một luồng. Điểm yếu lớn nhất khi làm việc nhiều giờ là phần điều hướng lặp, nền trống ở đầu detail, và các thao tác cần cuộn trên màn hình hẹp. Bản hiện tại phù hợp chọn mẫu. Chỉ chuyển từng nhóm qua adapter, có kiểm thử app thật và đường quay lui.

Kết quả duyệt thiết kế

1. [Chi tiết](http://127.0.0.1:4180/#team) đã chốt bản gốc A sau khi thử tình huống của nhóm. Bấm toàn thẻ trừ điều khiển riêng để mở modal. Giữ B để so sánh.
2. [Lịch tháng](http://127.0.0.1:4180/#calendar) đã chốt. Giữ lịch 5 ngày trong phần so sánh.

## Phương pháp và bằng chứng

Dùng đúng thư mục gallery untracked, không khởi động frontend, demo hoặc backend. Server dev đã chạy 4180, mở bằng tab Orca trong workspace. Trải nghiệm bổ sung bằng Chromium 160.0.8195.19 qua Playwright, xem ảnh mới, đọc DOM, đo vùng tương tác, thực hiện luồng, lỗi có chủ đích và kiểm tra qua assertion. Mốc trước là gallery 5 phase đang chạy, không phải bản Kanban 10 thẻ cũ. Không coi điểm trong [REPORT](REPORT.md) là kết quả vòng này.

- [Trước](evidence/review/before/matrix.json) và [sau](evidence/review/after/matrix.json) mỗi lượt 208 trường hợp. Gồm 8 màn hình, 3 route so sánh, shadcn và flow/board, tại 1440×900, 1280×720, 768×1024, 390×844, VI/EN, Light/Dark. Đo document và main, theme, lang, nội dung, alert ngoài, console, lỗi HTTP và yêu cầu ngoài origin. Màn hình là đơn vị render, không đồng nghĩa đã chạy mọi thao tác trên từng tổ hợp.
- [So sánh](evidence/review/regression/compare.json) đã thao tác cả A và B của ba nhóm, kiểm isolation và reset. [Mobile](evidence/review/regression/mobile.json) gồm touch drag, đổi tab giữ trạng thái và chiều cao 360. [Theo thư viện](evidence/review/regression/loading.json) đã mở sâu cả bảy đích, quay lại bằng Back. [Nghiệp vụ](evidence/review/regression/flow.json) kiểm cả IME, phím, VI/EN, đổi theme, resync và role.
- [Visual audit](evidence/review/visual.md) có 64 ca trước sửa. [Interaction audit](evidence/review/interaction/findings.md) ghi lại cả thời điểm đang tích hợp. Các mục “open” trong hai báo cáo con được đối chiếu dưới đây với bản cuối. [Phạm vi wireframe](../wireframes/GAP-ANALYSIS.md) cho thấy BoardPage còn filter preset, insight và bulk. Các view đó vẫn nằm trong kế hoạch app.

## Finding và trạng thái

P0 là mất dữ liệu, sai quyền hoặc không thể tiếp tục toàn ứng dụng. P1 là chặn ca chính hoặc không đọc được dữ liệu thiết yếu. P2 làm gián đoạn công việc thường xuyên. P3 là sai lệch trình bày. Không quan sát P0. Hai P1 dưới đây đã có ca kiểm lại.

| ID | Trước | Can thiệp và kết quả |
|---|---|---|
| P1-01 · biểu đồ | 12 px #666 trên nền tối #211F1C, tỷ lệ 2,86:1. Bộ contrast cũ không đo tick SVG. | Token muted-foreground. [40 nhãn](evidence/review/dashboard-fix/README.md) đạt 8,11:1 tối, 5,83:1 sáng. Đã sửa. |
| P1-02 · đứt luồng mock | [T-210 sau tạo và đổi hạn](evidence/review/before/journey.json) thiếu đường tới PR. Trước đây chỉ T-201 có sự cố và AI luôn chọn tác vụ này. | Nút Liên kết PR mẫu, dùng chung sự cố #142/#882. Review, lựa chọn, mục đã nhận và đánh dấu xong theo task. [390 và 1440](evidence/review/after/journey.json) mở lại đúng T-210, T-201 không lẫn checklist. Đã sửa cho fixture, không thêm API. |
| P2-01 · focus và filter | [Mở chi tiết bằng Enter](evidence/review/interaction/live-probes.json) về BODY, quay ra mất chuỗi 201. | Focus tiêu đề khi vào, trả về đúng nút task và ô tìm kiếm vẫn là 201. [Assertion](tests/journey.mjs) và [kết quả](evidence/review/after/journey.json). Đã sửa cho Kanban. |
| P2-02 · density và touch | Thẻ đầu VI ở y=535 trên 390, y=435 trên 1280. Nút đầu trang thấp 28–32 px. | Một hàng mode mobile, rút khoảng cách, chỉ dẫn thao tác theo viewport. Thẻ lên y=483 và 379. [Header 40×44](evidence/review/after/refinements.json), sidebar 44×44. Còn mục tiêu touch bên dưới. |
| P2-03 · backlog | [Trạng thái bị cắt](evidence/review/visual/backlog-390-vi-light.jpg) ngay khi mở. Selected giống hover. | Cột tên co theo viewport, cue cuộn ngang, accent riêng cho dòng chọn. Mép phải trạng thái đầu tại x=340 VI, 339 EN trong khung tới 375. [Sau](evidence/review/after/390-dark-vi-backlog.png). Đã sửa cho 390. |
| P2-04 · roadmap | Nhãn một ngày chỉ hiện T, sidebar rút gọn tên, [mốc hôm nay](evidence/review/before/marker.png) khuất 30 px. | Zoom mobile 150%, giữ ID vượt bề rộng thanh, tên task chọn dưới timeline, tính khoảng lùi theo diện tích. [Sau](evidence/review/after/roadmap-vi.png) hở 18 px VI và 26 px EN. Vẫn phải cuộn bên trong. |
| P2-05 · tải chunk | Roadmap lỗi không có cách phục hồi tại chỗ, chuyển màn không xoá lỗi import. | Cảnh báo song ngữ về mất thay đổi và nút tải lại. [Trước](evidence/review/interaction/roadmap-recovery-before.json) · [Sau](evidence/review/interaction/roadmap-recovery-after.json). Phục hồi sau khi mạng hoạt động lại, không lưu draft. |
| P2-06 · trạng thái CI | [Đã đọc trông giống xử lý xong](evidence/review/visual/notifications-read-390-en-dark.jpg). | Giữ biểu tượng cảnh báo và chữ lỗi. Chấm, độ đậm và nhãn AT thể hiện đã đọc. [Sau](evidence/review/after/read-vi.png). |
| P2-07 · ARIA | Axe cần rà lại aria-label trên nhóm avatar và hai pre. | Đặt group và region cho vùng có tên. [Axe cuối](evidence/review/regression/accessibility.json) không còn aria-prohibited-attr trong incomplete. |
| P3-01 · phân cấp | Dashboard 20/28 khác Board 24/32. Ba đích dùng icon khác nhau, số bước dính chữ. | Đồng bộ title 24/32 700, Columns3, List, GitPullRequest. Tách số bước khỏi nhãn. [Đã sửa](evidence/review/after/1440-light-vi-flow-board.png). |

### Còn mở

- **P2** Mật độ mobile. Dù thu gọn, gallery vẫn chiếm hơn nửa màn 390 trước thẻ đầu. Còn hit area nhỏ hơn mục tiêu 44, ví dụ vùng select chuyển thẻ 38 px và handle cao 32. Chưa gắn nhãn đạt WCAG chỉ dựa vào kích thước. App bỏ hai hàng điều hướng gallery. Thử đường chuyển cột bằng một tay trên máy thật.
- **P2** Gantt vẫn cuộn dài, thanh ngắn có nhãn rộng hơn khoảng ngày. Bảng 390 vẫn phải vuốt để xem owner, hạn. Giữ agenda/List làm đường thay thế. Không dùng chiều rộng nhãn để suy ra thời lượng.
- **P2** Demo phân tích một sự cố, không kiểm ghi một phần, sai quyền giữa phiên, STOMP thật, mất kết nối khi ghi hoặc draft sau reload. Inbox mock tìm ID qua chuỗi, app phải lấy ID từ payload. Các ca này là điều kiện migration, chưa có kết quả ở app.
- **P3** Loading chung một số panel còn là dòng chữ. Cần skeleton bám kích thước panel nếu độ trễ có thể thấy rõ. Visual regression không đo mệt mỏi sau nhiều giờ, khả năng học phím tắt hay tốc độ của người mới.

## Tám màn hình

| Màn hình | Nhận định sau trải nghiệm | Quyết định |
|---|---|---|
| [Workspace](http://127.0.0.1:4180/#dashboard) | Số việc, PR và CI dẫn về việc cụ thể. Trên mobile KPI thứ ba xuống hàng, activity ở dưới biểu đồ. | Giữ sidebar thu gọn. Ở app tránh lồng shell, ưu tiên sự cố có thể xử lý trước đồ thị trên mobile. |
| [Kanban](http://127.0.0.1:4180/#board) | A đọc được hạn, nhãn, chủ việc. B rõ đích chuyển nhưng bớt thông tin. [60 thẻ](evidence/review/after/density.json) với 45 lần tạo, chuyển T-210, lọc và xoá lọc, 0 title bị cắt ở 1280 và 390. | A. Chuyển bằng menu, kéo hoặc Space và phím mũi tên. Trên touch giữ mã. Có điểm nhấn ở avatar được lọc. |
| [Chi tiết](http://127.0.0.1:4180/#detail) | Header toàn hàng để trống nửa phải. Ở bản hai ngăn CI dễ thấy hơn và nhãn lỗi tương phản rõ. | Đề xuất hai ngăn. Hạn dùng popover. Không tự nối PR nếu chưa chọn. |
| [Backlog](http://127.0.0.1:4180/#backlog) | A đủ cột để phân công. B bớt một lần sort khi quyết định việc gấp. Lọc không làm sai số mục đã chọn. | A và preset ưu tiên. Ghim chọn và ID, giữ khôi phục cột cùng trang. |
| [Lịch và roadmap](http://127.0.0.1:4180/#calendar) | Lưới tháng đọc điểm dồn hạn. Agenda dành chỗ đọc tên. Mốc tháng 12 → 1 và zoom 400% đã thử. | A để lập kế hoạch, B cho điện thoại. Không tự đặt hạn khi task chưa có. |
| [AI triage](http://127.0.0.1:4180/#triage) | Hai cột tách log và quyết định. Có lỗi timeout, retry, inline/split diff, chọn nhận hoặc bỏ qua. 92% là fixture. | Giữ hành động ghi có chủ đích, hiển thị file và phần thay đổi bằng chữ. App cần trạng thái lỗi từng mục. |
| [Thông báo](http://127.0.0.1:4180/#notifications) | Đọc, resync, link cũ và mở lại checklist đã thử. Danh sách một thông báo có nhiều khoảng thở. | Giữ trực tiếp đích task. Đánh giá phân nhóm khi có tải thật. |
| [Settings](http://127.0.0.1:4180/#settings) | Ba panel kênh giúp thấy rõ trạng thái, retry và member chỉ đọc. Chưa đại diện toàn bộ Workspace Settings. | Dùng pattern cho webhook. Giữ bảo vệ vai trò, URL che, cooldown và test delivery thật theo #101. |

### Chi phí thao tác

Đếm một hành động kích hoạt hoặc chọn giá trị là một bước, không tính nhập chữ, thời gian tải và cuộn. [Hành trình](tests/journey.mjs) tạo và xác nhận 2, chuyển trạng thái 1 lần chọn, mở thẻ 1, đổi hạn 2, liên kết PR mẫu và mở PR 2, chạy phân tích 1, chọn và chấp nhận 2, mở thông báo và trở về task 2. Tổng **13 bước** với một mục và phân tích thành công. Script cố ý chạy lỗi rồi retry nên thực hiện **14 bước** trước khi đánh dấu xong. Mở native select có thể tốn thêm một lần chạm vật lý. Với T-201 đã liên kết, có thể mở CI trực tiếp. Không dùng số bước này như thời gian hoàn thành của người dùng.

<a id="nguon"></a>
## Nguồn và phạm vi trải nghiệm

**Thao tác trực tiếp trong Orca** ngoài gallery, trên trang công khai

- [GitHub Public Roadmap](https://github.com/orgs/github/projects/4247/views/12) chuyển All Items → Public Previews. Tab được chọn, địa chỉ và điều kiện lọc thay đổi cùng nhau. Áp dụng cho preset có tên, giữ trạng thái khi quay lại. Không ghi lên project.
- [Base UI Select](https://base-ui.com/react/components/select) mở Apple, chọn Fuji, quan sát đóng danh sách và cập nhật giá trị. [React Aria DatePicker](https://react-aria.adobe.com/DatePicker) mở Calendar Date, chọn 2/12/2026 và kiểm month/day/year bằng cây truy cập. Đây là demo public. Chưa kiểm bàn phím và screen reader trên hai site.
- Trong gallery đã thử trực tiếp shadcn/Radix, Kibo, TanStack, DayPicker, Sonner, Mantine, AI và component nội bộ. Demo và tab nghiên cứu tách biệt. Không cần đăng nhập và không truy cập dữ liệu riêng.

**Đọc tài liệu sản phẩm**. Chưa thao tác workspace có tài khoản của các dịch vụ này.

| Nguồn | Điều áp dụng và giới hạn |
|---|---|
| [Linear Display options](https://linear.app/docs/display-options) | Dùng cùng tập task, cho đổi các trường hiển thị và nhóm. Không ép preset người dùng lên cả nhóm. |
| [Trello Move](https://support.atlassian.com/trello/docs/moving-cards-or-lists/) và [shortcuts](https://support.atlassian.com/trello/docs/keyboard-shortcuts-in-trello/) | Giữ đường chuyển ngoài kéo thả và trợ giúp phím tại board. Không nhập phím xung đột #91. |
| [GitHub Projects](https://docs.github.com/en/issues/planning-and-tracking-with-projects/learning-about-projects/about-projects) | Các view phục vụ mục đích khác nhau nhưng liên kết cùng issue/PR. Không suy diễn quyền edit từ board public. |
| [Plane Work items](https://docs.plane.so/work-items/work-item-details) và [Notion Views](https://www.notion.com/help/views-filters-and-sorts) | Giữ ngữ cảnh khi xem nhanh. Bản đối chiếu ở đây thay bố cục trong detail. Preview ngay cạnh list là bước app riêng. |
| [ClickUp Gantt](https://help.clickup.com/hc/en-us/articles/6310249474967-Create-and-share-a-Gantt-view) | Kiểm tương quan ngày bắt đầu và hạn. Không bổ sung kéo thay đổi chuỗi phụ thuộc khi app chưa có contract. |
| [Asana task pane](https://help.asana.com/s/article/task-fields) | Thay Height trong khảo sát. Gom metadata và hành động gần nội dung task. |
| [WCAG 2.2](https://www.w3.org/TR/WCAG22/) và [contrast](https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum) | Kiểm đường thao tác ngoài kéo, focus, vùng chạm và tương phản. Mục tiêu nội bộ 44 px cho touch chính. |

### Khảo sát thư viện

| Nguồn và license | Nhận định cho DevFlow |
|---|---|
| [ReUI](https://github.com/keenthemes/reui) MIT phần mở, premium riêng | Kanban và filter dễ phối Tailwind. Chỉ tham khảo drag overlay, phải thử keyboard và chi phí grid trước khi cân nhắc nhập. |
| [Dice UI](https://github.com/sadmann7/diceui/blob/main/LICENSE) MIT | Registry Radix và table có thể tùy biến. Không thêm một tầng quản lý selection và URL nếu đã có TanStack. |
| [Origin UI](https://github.com/shadcn/originui/blob/main/LICENSE.md) MIT | Tham khảo bố cục input và empty state. Mã copy cần chủ sở hữu, kiểm label, locale và phiên bản từng ví dụ. |
| [Park UI](https://github.com/chakra-ui/park-ui) MIT | Headless Ark UI và Panda CSS cho phép theme. Thêm pipeline styling và bảo trì token, chưa có lợi ích đủ để nhập. |
| [Base UI](https://github.com/mui/base-ui) MIT | Select dễ thay skin và cấu trúc option rõ. Chưa cần hai hệ focus/portal cùng Radix. |
| [React Aria](https://github.com/adobe/react-spectrum/blob/main/LICENSE) Apache-2.0 | Segmented input đáng thử khi cần gõ ngày thường xuyên. Đổi mô hình ngày và i18n có chi phí, hiện giữ DayPicker. |
| [Kibo](https://github.com/shadcnblocks/kibo) MIT và thư viện đã cài | Kiểm [manifest](package.json), [lockfile](package-lock.json) và [phiên bản](README.md). Dùng chọn lọc, xem lại upstream và thông báo bản quyền từng tệp khi chuyển. Lucide ISC, class-variance-authority Apache-2.0, font OFL. Không cài thêm gói trong vòng này. |

Với thư viện chưa cài, nhận định về chi phí dựa trên số tầng phụ thuộc và cách tích hợp, chưa đo delta bundle hay chứng nhận accessibility. Xem thêm [nghiên cứu gốc](RESEARCH.md).

## Nghiệm thu bản cuối

[Chỉ mục bằng chứng, cách chạy và worker](evidence/review/README.md). Build và 11 bộ hồi quy cũ trả 0, 5 script kiểm tra bổ sung trả 0, đo tải riêng 10 lần thành công. Có 108 ca render theo bộ cũ và 208 ca ma trận. Không ghi nhận console warning/error, lỗi HTTP hay request HTTP ngoài origin trong ma trận. Các lần giả lập lỗi chunk được kiểm riêng.

| Chỉ số | [REPORT trước](REPORT.md) | [Build cuối](evidence/review/build.txt) |
|---|---:|---:|
| JS entry kB / gzip | 440,49 / 144,27 | 441,69 / 144,66 |
| CSS kB / gzip | 503,50 / 74,52 | 505,11 / 74,89 |
| Request ban đầu | 5 | 5 |
| Byte truyền ban đầu | 253.623 | 254.394 |

[Network](evidence/review/regression/loading.json) tăng 771 byte so với mốc cũ. [FCP](evidence/review/after/cold-load.json) trung vị 108 ms ở hai viewport trên localhost không throttling. Không suy ra tốc độ production từ các số này.

[Axe desktop](evidence/review/regression/accessibility.json) 34 và [axe mobile](evidence/review/after/mobile-axe.json) 44 lượt theo tag wcag2a, wcag2aa, wcag21aa. 0 vi phạm tự động, còn color-contrast cần xem xét ở 14 lượt desktop và 20 mobile, gồm nội dung ngắn như số đếm. [18 phép đo riêng](evidence/review/regression/contrast.json) tối thiểu 5,46:1, chưa bao hết các vùng cần xét. Chưa thử Safari, Firefox, điện thoại thật, screen reader, zoom trình duyệt 200%, người dùng thật hay phiên làm việc kéo dài. Chưa chạy hoặc sửa app thật.

| Ảnh chọn lọc | Light | Dark |
|---|---|---|
| Desktop | [Hai ngăn](evidence/review/after/split-1440.png) · [Board](evidence/review/after/1440-light-vi-board.png) | [Dashboard](evidence/review/dashboard-fix/after-1440-vi-dark.jpg) · [Triage](evidence/review/after/1440-dark-vi-triage.png) |
| Mobile | [Board 60 thẻ](evidence/review/after/dense-390.png) · [Roadmap EN](evidence/review/after/roadmap-en.png) | [Board](evidence/review/after/390-dark-vi-board.png) · [Hai ngăn](evidence/review/after/split-390.png) · [Lịch](evidence/review/after/390-dark-vi-calendar.png) |


