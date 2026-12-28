# DevFlow Component Gallery · Nghiệm thu 16/12/2026

Nhánh `feature/devflow-redesign-c`, HEAD `feeedca`. [Cách chạy và hướng dẫn](README.md) · [Nguồn, API và giấy phép](RESEARCH.md) · [Đối chiếu nghiệp vụ](SCENARIOS.md) · [File thay đổi](evidence/changes.txt).

## 1. Khảo sát và lỗi gốc

Đọc tài liệu công khai của ReUI, Dice UI, Mantine DataTable, Schedule-X, Linear, Trello, GitHub, Plane và ClickUp. Không đăng nhập hoặc lấy dữ liệu riêng. Sáu phương án chạy tại chỗ dùng primitive hiện có. Board áp dụng menu chuyển cột kiểu Trello, lộ trình dùng zoom và nút hôm nay theo Linear, diff hỗ trợ đọc liền và cạnh nhau theo GitHub. ID xuyên màn hình và hạn theo ngày dựa trên cách tổ chức công việc của Plane và ClickUp.

Kéo T-201 qua T-204 chuyển được cột. Với T-181, lỗi phụ thuộc đường rê. [Lượt đầu](evidence/before-drag-initial.json) và [lượt tái hiện](evidence/before-drag.json) ghi stack dev qua tunnel-rat, React #185 trên preview, cả hai còn 0 phần tử con ở #root. [Ảnh trang trắng](evidence/before-preview-T-201-to-T-181-blank.png). Mã cũ sửa thuộc tính trên object dùng chung và chuyển thẻ giữa các cây ngay trong dragOver. Overlay qua tunnel lại đăng ký theo vòng đời thẻ. Bản sửa giữ nguyên cây tới lúc thả và render DragOverlay riêng theo board.

## 2. Đối chiếu 18 finding

Các dòng dưới đạt trong phạm vi ca thử ghi kèm. Bằng chứng trước sửa kết hợp đọc mã, ảnh và đo runtime. [Kibo](evidence/kibo.md), [form](evidence/forms.md) và [table](evidence/table.md) là ghi chú giữa các đợt. Kết quả tích hợp bên dưới thay thế các mục chờ ở đó.

| Mã | Trước | Sau và bằng chứng |
|---|---|---|
| P0.1 | Trang trắng, mutation, ID thẻ và cột lẫn nhau | Namespace lane riêng, chốt một lần khi thả, boundary từng demo. [Dev và preview](evidence/board.json) giữ 15 ID khi đổi thứ tự, đổi cột, thả ngoài, cột trống, Escape và bàn phím. [Cảm ứng](evidence/mobile.json). |
| P1.1 | Thẻ bị cắt trong lưới hẹp | Cột cuộn riêng, tên xuống dòng, menu chuyển thẻ. [390](evidence/board-390-light.png) · [1440](evidence/board-1440-dark.png). |
| P1.2 | Bộ chọn và điều hướng tranh chiều rộng | [Calendar và mini](evidence/kibo-ui.json) qua tháng 12/2026 ↔ 1/2027 ở 390 px. |
| P1.3 | Vòng và chú giải thiếu chỗ, cảnh báo kích thước ban đầu | Cấp kích thước Recharts từ đầu, đo biên vòng, tâm, tổng 15 và legend khi mount lại. [Kiểm tra](evidence/forms-ui.json) · [Ảnh](evidence/mantine-390-dark.png). |
| P1.4 | Huỷ và nút demo thiếu hành vi | [Dialog, Sheet, focus, tạo, tìm, mời, lưu, xoá](evidence/forms-ui.json) và [attachment AI](evidence/table-ui.json). |
| P1.5 | Sidebar 300 px, mốc lộ trình rời sprint | [Thu gọn, chọn T-207, zoom 400%, hôm nay](evidence/kibo-ui.json). |
| P2.1 | Nhãn hạn cố định | [16 → 22 → xoá → mở lại](evidence/forms-ui.json). Sửa thêm toast che nút xoá ở 390 px bằng thứ tự lớp hiển thị. |
| P2.2 | Có thể ẩn định danh | [Khoá chọn và mã, khôi phục mặc định](evidence/table-ui.json). |
| P2.3 | Sort chuỗi, đếm chọn mơ hồ | [Sort nghiệp vụ, aria-sort, chọn 5 lọc còn 1, đổi cỡ trang, trạng thái rỗng](tests/table.mjs) · [Kết quả](evidence/table-ui.json). |
| P2.4 | Palette rời, chữ trên primary tối khó đọc | [Token CSS](src/index.css) và [adapter](src/sections/ThemeAdapter.tsx) dùng chung màu cho portal, nút, biểu đồ và toast. [Đo màu](evidence/contrast.json). |
| P2.5 | Tree và Tags thiếu thao tác phím, main lồng | [Phím, focus](evidence/kibo-ui.json) · [một main, không trùng ID](evidence/screens.json) · [axe](evidence/accessibility.json). |
| P2.6 | Chữ ưu tiên và trạng thái phụ thuộc màu | Nhãn chữ và ký hiệu. [18 cặp màu](evidence/contrast.json) thấp nhất 5,46:1, Cao và Trung bình từ 13,19:1. |
| P2.7 | Fixture, mốc ngày và trạng thái tách rời | [15 task, Sprint 14](src/fixtures.ts), ngày 16–30/12, mốc 16/12 giờ Việt Nam. [Liên thông và đặt lại](evidence/flow.json). |
| P2.8 | Bundle lớn, mount mọi demo | Tách theo view, tải trễ biểu đồ, highlight và Gantt. [Bảy hash cũ, Back, lỗi chunk, dịch chuyển và request](evidence/loading.json). |
| P3.1 | Nhãn, ngày, placeholder rải rác | VI/EN qua context, thử [8 tổ hợp form](evidence/forms-ui.json) và [đổi ngôn ngữ giữa luồng](evidence/flow.json). |
| P3.2 | columnId trùng, ép kiểu dữ liệu kéo | [Task](src/fixtures.ts) chỉ còn column. [Board](src/components/kibo-ui/kanban/index.tsx) dùng select và cập nhật bất biến, bỏ tunnel-rat. |
| P3.3 | Section lớn tự tạo dữ liệu | [Session và formatter](src/gallery.tsx), [boundary](src/Example.tsx), tách lịch, Gantt, form, chart, AI và màn hình riêng. |
| P3.4 | Thiếu hướng dẫn riêng | [README](README.md) có phiên bản, cài đặt, nguồn, thao tác và test. |

## 3. Nghiệp vụ

[Luồng production](evidence/flow.json) chuyển T-201 sang Đang làm, đổi hạn sang 22/12, đối chiếu bảng và lịch, giữ reaction khi đổi ngôn ngữ và theme. Từ PR #142 và CI #882 thử lỗi phân tích, thử lại, xem diff, bỏ qua một đề xuất, nhận hai mục, mở lại checklist từ thông báo. Cài đặt Slack, Discord và Teams dùng lịch sử cục bộ, có lỗi và retry. Kiểm tra riêng mở trực tiếp #notifications và cảnh báo liên kết lưu trữ qua đồng bộ lại. [Phím tắt](tests/flow.mjs) kiểm tra cả IME và Ctrl+K. Đã xử lý listbox Mantine ẩn chặn phím tắt.

## 4. Màn hình và so sánh

Tám màn hình gồm Dashboard, Kanban, chi tiết, Backlog, lịch và lộ trình, AI triage, thông báo và cài đặt. [Thử A/B độc lập](evidence/compare.json) · [Chuyển tab mobile](evidence/mobile.json). Mỗi cột điểm từ 1–5. Tổng = UX × 6 + thẩm mỹ × 5 + phù hợp × 4 + truy cập và responsive × 3 + hiệu năng và bảo trì × 2. Đây là đánh giá kỹ thuật và UX của nhóm. Không phát hiện P0/P1 còn mở trong các ca trên.

| Phương án | UX | Đẹp | Phù hợp | Truy cập | Bảo trì | /100 | Quyết định |
|---|---:|---:|---:|---:|---:|---:|---|
| **Kanban A · thẻ có hạn** | 5 | 5 | 5 | 4 | 4 | 95 | Chọn cho sprint. Thấy hạn, nhãn và người phụ trách, cần cuộn ngang trên điện thoại. |
| Kanban B · chuyển nhanh | 4 | 4 | 4 | 5 | 4 | 83 | Nút chuyển cột dễ thấy, mất ngày trên thẻ. |
| **Table A · chi tiết** | 5 | 4 | 5 | 4 | 4 | 90 | Chọn cho backlog. Có người phụ trách, giữ mã khi cuộn. |
| Table B · ưu tiên | 4 | 4 | 4 | 4 | 5 | 82 | Tốt cho phân loại nhanh, phải bật lại cột người phụ trách. |
| **Calendar A · tháng** | 5 | 5 | 5 | 4 | 4 | 95 | Chọn cho lập kế hoạch. Xem mật độ hạn cả tháng, cần chọn ngày để đọc tên. |
| Calendar B · 5 ngày | 4 | 4 | 4 | 5 | 5 | 85 | Phù hợp điện thoại, cần nhiều lần chuyển để xem cả tháng. |

## 5. Nghiệm thu cuối

[Exit code](evidence/exit-codes.txt) · [Build trước](evidence/baseline-build.txt) · [Build sau](evidence/build.txt) · [Phiên bản](evidence/versions-after.txt). Chromium 160.0.8195.19. Build và 11 script hồi quy trả 0. Script drag cũ trả 1 khi tái hiện lỗi trước sửa. Không nâng ngưỡng cảnh báo Vite.

| Chỉ số | Mốc PLAN | Trước đo lại | Sau |
|---|---:|---:|---:|
| JS chính, kB / gzip | 1.934,10 / 593,00 | 1.934,10 / 593,00 | 440,49 / 144,27 |
| CSS, kB / gzip | 499,93 / 73,49 | 503,71 / 74,03 | 503,50 / 74,52 |
| Request lần đầu | — | 8 | 5 |
| Byte truyền lần đầu | — | 723.864 | 253.623 |

[Trước](evidence/before-preview-load.json) và [sau](evidence/loading.json) dùng context mới 1440×1000. JS chính giảm 77,2%. CSS gzip tăng 0,49 kB so với lần đo lại. Màn hình đầu nay là Kanban, các view khác tải thêm khi mở. Có một lần dịch chuyển bố cục 0,00459 trong lần đo đầu trang.

| Viewport | Sáng | Tối |
|---|---|---|
| 1440×900 | [Board](evidence/board-1440-light.png) | [Dashboard](evidence/dashboard-1440-dark.png) |
| 768×1024 | [Lịch](evidence/calendar-768-light.png) | [So sánh](evidence/compare-board-768-dark.png) |
| 390×844 | [Donut](evidence/mantine-390-light.png) | [Board](evidence/board-390-dark.png) |

[Trước desktop](evidence/before-preview-desktop.png) · [Trước mobile](evidence/before-preview-mobile.png) · [42 ảnh sau, 108 lượt render](evidence/screens.json). Không ghi nhận cảnh báo hoặc lỗi console trong ma trận. Thử thêm viewport thấp 740×360. Axe-core 4.14.1 quét 17 view × 2 theme, 0 vi phạm tự động. Một số kiểm tra color-contrast và aria-prohibited-attr còn ở trạng thái cần xem thủ công. Đo bổ sung 18 mẫu chữ. Chưa chứng nhận WCAG toàn diện, chưa thử thiết bị vật lý, trình đọc màn hình, Firefox hay Safari. Trạng thái mô phỏng giữ trong phiên trang, tải lại sẽ reset. Không gọi dịch vụ thật.

### Điều phối và phạm vi

Orca run `run_ed399b552925` trên workspace hiện tại, tối đa ba worker đồng thời. Cả ba dùng `gpt-6.2-sol` mức `high` theo runtime. A khảo sát, Kibo và regression. B tái hiện P0, bảng, Dashboard, chi tiết, AI Elements, test và README. C đối chiếu nghiệp vụ, fixture, form, Mantine, Sonner và test. Sau cảnh báo hạn mức, cả 10 lượt đã kết thúc thành công. Không có thống kê token theo worker. Điều phối viên xử lý Kanban, session, UX, tích hợp, triage, thông báo và nghiệm thu.

Chỉ ghi trong gallery. Giữ nguyên dist cũ, dùng đầu ra build riêng. [Checksum ban đầu](evidence/before.sha256) và [sau](evidence/after.sha256) bao gồm file untracked. Ngoài gallery, phát hiện 14 dòng được bổ sung vào .agents/rules/agent-runtime.md trong lúc chạy. Khi đối chiếu với 27 dòng ban đầu trong bộ nhớ, checksum tổng trùng mốc trước. Đã giữ nguyên phần bổ sung đó. Không stage, commit, push hay merge.
