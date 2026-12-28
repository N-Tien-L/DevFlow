# DevFlow · Design System C

Bản hướng dẫn cho migration. Giá trị màu lấy từ [CSS đang chạy](src/index.css). Các ngưỡng tương tác và tiêu chí dưới đây là mục tiêu cho frontend. Gallery còn ngoại lệ ghi trong [review](UX_REVIEW.md).

## Màu theo vai trò

| Vai trò | Light | Dark | Dùng khi |
|---|---|---|---|
| background / df-canvas | #FCFBF8 | #191816 | nền workspace |
| card, popover / df-surface | #FFFFFF | #211F1C | thẻ, panel và menu |
| muted / df-surface-subtle | #F1EFEB | #302D29 | nền phụ, header bảng, hover |
| foreground / df-ink | #231E19 | #FFFAF3 | tên task, văn bản |
| df-ink-secondary | #514C45 | #DED8CF | mô tả |
| muted-foreground | #6B645C | #BCB5AE | ngày, metadata, tick SVG |
| primary / df-brand | #AD370D | #FF9D70 | CTA, selected marker và focus |
| primary-foreground | #FFFAF3 | #2B1206 | chữ trên CTA |
| df-brand-hover | #962D0C | #FFB289 | hover CTA |
| accent / df-tint | #FFEADC | #462B20 | nền selected |
| accent-foreground | #7D290E | #FFB289 | chữ trên nền selected |
| border | #E5E2DA | #413D37 | đường chia trang trí |
| input | #D0CCC4 | #4C4740 | cạnh input, bổ sung nhãn và chỉ dấu focus |
| success | #116452 | #7BDFB7 | xong, CI pass, gửi thành công |
| warning | #884400 | #FFC46F | rủi ro và sắp hết hạn |
| destructive | #B42318 | #FF968C | lỗi CI, quá hạn, xoá |
| chart-1 / chart-2 | #DC5521 / #0F766E | #FF9D70 / #5EEAD4 | hoàn thành / kế hoạch, kèm legend và giá trị |

Dùng token theo vai trò, không suy diễn trạng thái từ độ đậm. “Đã đọc” chỉ ẩn chấm và hạ độ đậm chữ. Lỗi CI vẫn có CircleAlert và chữ thất bại. “Đang làm” khác “CI thành công”. Chỉ dùng màu biểu đồ cho dữ liệu. Đo tương phản trên nền thực, kể cả tooltip, hover, SVG và portal. Mục tiêu 4,5:1 cho chữ thường, 3:1 cho chữ lớn và dấu hiệu phi văn bản thiết yếu. Nếu đường viền là dấu duy nhất nhận ra ô nhập, dùng nét đậm đạt 3:1 thay cho border trang trí.

## Chữ và số

Manrope variable tự host, latin, latin-ext và vietnamese, fallback system-ui. Dùng tabular-nums cho số liệu, ngày và badge đếm. ID, đường dẫn, log và diff dùng ui-monospace. Đặt lang trên html, format bằng locale đang chọn. Ngày lịch phải giữ nguyên khi thay locale và timezone. Gallery dùng mốc 16/12/2026 Việt Nam, app tuân theo hợp đồng ngày của từng DTO.

| Cấp | Size / line-height, px | Weight | Ví dụ |
|---|---|---|---|
| H1 hiển thị, H2 màn hình | 24 / 32 | 700 | Sprint 14, Tổng quan |
| Tên bản ghi | 20 / 28 mobile, 24 / 32 desktop | 600–700 | tiêu đề task, cho xuống dòng |
| Panel | 16 / 24 | 600–700 | Git và CI |
| Nội dung và action | 14 / 20, đoạn dài 14 / 22 | 500, action 600 | mô tả, menu |
| Tên thẻ và dòng chính | 14 / 20 | 600–700 | Kanban, backlog |
| Metadata | 12 / 16 hoặc 13 / 18 | 500–600 | mã, ngày, nhãn |
| Code | 13 / 20 | 400–500 | diff giữ khoảng trắng |

Dùng rem theo gốc 16 px. Chỉ siết tracking tiêu đề ngắn đến −0,03 em. Kiểm cả “Đồng bộ khi kết nối lại”, chuỗi không dấu cách, ký tự kết hợp và EN dài. Không ép tiêu đề task vào một dòng. Cho xem đầy đủ khi label rút gọn. Không dùng chữ hoa dài cho tiếng Việt.

## Hình học và chuyển động

- Bước 4 px. 4 cho icon trong badge, 8 giữa control liên quan, 12 padding thẻ, 16 giữa panel, 20–24 padding desktop, 32 giữa vùng lớn. Căn mã và nhãn theo baseline. Khung gallery rộng tối đa 1480 px, lề clamp(14 px, 3,2vw, 52 px). Frontend đặt theo bề rộng **sau** sidebar.
- Radius 4 cho checkbox, 6 cho input/nhãn, 8 cho thẻ và nút, 12 cho panel, 16 cho dialog. Avatar và dot tròn. Nét 1 px. Mặt phẳng mặc định không bóng, thẻ nâng nhẹ 0 1px 2px #231E190D, popover 0 8px 24px #231E1921, modal có backdrop #170E0A80. Không cộng bóng nhiều lớp.
- Dùng một bộ icon qua adapter. Lucide trong gallery, ánh xạ sang Icons hiện có. Nét 1,75–2, kích thước 16 nội tuyến, 18–20 toolbar, 24 empty state. Columns3, List, CalendarDays, GitPullRequest, Bell và Settings cố định theo đích. Icon trang trí ẩn với AT. Icon độc lập có tên và tooltip cả focus/hover.
- Hover và pressed 100–140 ms, popover 140–180 ms, sheet tối đa 220 ms, easing ease-out. Chỉ đổi opacity/transform cho lớp nổi, ưu tiên phản hồi ngay khi kéo. Reduced motion bỏ slide, pulse, smooth scroll và chuyển động biểu đồ. Giữ chữ “Đang tải” và trạng thái tĩnh.

## Bố cục và breakpoint

| Bề rộng khả dụng | Quy tắc |
|---|---|
| 320–639 | Một cột. Điều hướng gọn. Hành động chính dễ chạm, ưu tiên vùng 44 × 44. Calendar có lối đổi tháng. Bảng và Kanban chỉ cuộn trong vùng đã đặt tên. Cho thấy một phần cột kế tiếp. |
| 640–767 | Toolbar xuống dòng theo nội dung. Drawer tạm, tránh phủ nút lưu. |
| 768–1023 | Sidebar có thể thu. Chưa chia đôi nội dung dài. Tách các cụm điều khiển thời gian. |
| ≥1024 | Task Detail A giữ tóm tắt toàn hàng. Phần dưới chia bình luận và Git/CI theo tỷ lệ 3:2 khi đủ rộng. Nếu sidebar làm thiếu chỗ, rơi về một cột. Không đặt scroll ngang toàn trang. |
| ≥1180 | Chế độ so sánh gallery dùng hai khung độc lập. Dưới mốc dùng tab A/B giữ state. Không mang thanh điều khiển gallery vào app. |
| 1280×720, 1440×900 | Ưu tiên thấy ngay việc cần xử lý. Trong app đặt toolbar, lọc và view switch trên cùng vùng, không lặp shell. |

## Trạng thái và tương tác

| Trạng thái | Quy ước và kiểm thử |
|---|---|
| Rest, hover, active | Một CTA chính trong mỗi vùng. Hover đổi surface/border, pressed đậm hơn, không dịch kích thước. Không giấu hành động bắt buộc sau hover. |
| Selected, focus | Selected có accent và aria-current, aria-pressed hoặc checked đúng widget. Focus-visible 2 px ring primary, offset 2, inset khi container cắt. Focus độc lập với selected. |
| Disabled, readonly | Dùng disabled hoặc aria-disabled có chặn handler. Nêu lý do gần control. Readonly vẫn đọc, chọn và sao chép. Backend giữ quyền quyết định. |
| Loading | Skeleton theo kích thước kết quả, ẩn với AT, một status có chữ, aria-busy ở container. Chặn ghi trùng, giữ dữ liệu cũ khi refresh. |
| Empty | Phân biệt chưa có task, lọc rỗng và không có quyền. Đưa đúng hành động tạo, xoá lọc hoặc xem quyền. |
| Error, retry | Lỗi nhập tại trường với aria-describedby. Alert cho lỗi blocking. Giữ draft. Tôn trọng Retry-After. Chỉ retry phần lỗi khi chắc kết quả trước, reconcile nếu chưa rõ. Reload khi chunk hỏng phải báo mất dữ liệu cục bộ. |
| Thành công | Đồng bộ ngay ở đối tượng gốc. Toast ngắn có nút đóng. Thay đổi quan trọng có lịch sử. Không dùng toast làm nơi duy nhất chứa lỗi. |

- Bàn phím theo thứ tự đọc. N, /, 1–4 và ? chỉ ở board đủ quyền, loại IME, input, contenteditable, dialog và phím bổ trợ. Ctrl/⌘ K một chủ sở hữu. Escape đóng lớp trên cùng, trả focus đúng trigger. Kéo bằng Space, mũi tên, Space hoặc Escape. Có menu tương đương cho touch, keyboard và người không kéo được.
- Task mở từ thẻ nhận focus tại tiêu đề. Trở lại vị trí ban đầu với filter, scroll và selection. Nếu task biến mất, chọn đích gần nhất hoặc ô lọc rồi thông báo. Dialog chặn Tab ra nền, panel không modal cho phép điều hướng qua lại.

## Quy ước ghép thư viện

1. Nguồn dữ liệu, quyền và mutation nằm ở app. Component nhận props, callback và trạng thái. i18n nằm tại ranh giới hiển thị. Không phân tích text để tìm ID, không sao chép dữ liệu mẫu.
2. Bắt đầu với UiPrimitives và HTML. Dùng shadcn như mã nguồn do nhóm quản lý. Chỉ thêm Radix cho focus, overlay hay selection cần thiết, giữ một implementation mỗi primitive. Chung z-order theo thứ tự sticky → menu → backdrop → dialog → popover của dialog. Toast không được chặn menu.
3. Dùng Kibo như tham khảo cho card, calendar, thanh ngày, tree và tag. Tách adapter DTO, bỏ provider demo. Giữ một driver DnD. TanStack quản lý table state theo ID nếu được duyệt, không sort lại trang dữ liệu đã sort từ server.
4. Mantine chỉ sau khi đo chi phí, giới hạn provider và CSS ở route đã chọn. Map theme, locale, spacing và portal qua adapter. Giữ một date picker, một palette, một toast. Chart và Shiki lazy-load, có dữ liệu chữ hoặc plain text dự phòng. Kiểm giấy phép mã registry và dependency trước khi nhập.
5. Áp dụng từng nhóm theo [bảng quyết định](COMPONENT_DECISIONS.md). Test snapshot hình ở hai theme chỉ bổ trợ ca hành vi, axe, bàn phím và đọc màn hình. Kiểm lại buộc xuống dòng, số liệu và vị trí icon ở cả VI/EN.



### Mở chi tiết từ Kanban

Bấm vào vùng trống, mã, nhãn, tiêu đề, avatar hoặc ngày hạn để mở Task Detail A. Hover đổi viền thẻ, giữ tiêu đề không gạch chân. Nút thao tác, ô chọn, tay nắm kéo và menu xử lý riêng. Sau thao tác kéo, không mở chi tiết. Giữ nút tiêu đề cho bàn phím và trả focus về thẻ khi đóng modal.

### Lịch tháng trong Board

Lịch và Tiến độ là hai chế độ riêng. Lịch dùng hết chiều ngang vùng nội dung, chia 40% cho ngày chọn và 60% cho tháng khi rộng từ 31 rem. Khi hẹp, đặt việc dưới lưới. Ngày chọn 48–96 px, tháng năm 16–20 px. Ngày hiện tại có viền, ngày chọn có nền đặc. Đưa số việc lên góc phải khi lòng ô rộng từ 68 px, nếu hẹp thì cách số ngày ít nhất 4 px. [Mẫu desktop](evidence/review/choices/month-1840.png) · [Mẫu mobile](evidence/review/choices/month-390.png).

Mẫu thử **Hạn tiếp theo** chỉ hiện khi vùng lịch rộng từ 64 rem và ngày chọn có tối đa ba việc. Hiển thị tối đa ba ngày có việc chưa hoàn tất sau ngày chọn. Chọn một hàng để chuyển tới ngày đó. Khi di trú, giữ chế độ tuần, công việc kéo dài nhiều ngày, bộ lọc và công việc chưa có lịch. Chỉ hiển thị hạn tiếp theo trong phạm vi dữ liệu đã tải và nêu rõ phạm vi đó.
