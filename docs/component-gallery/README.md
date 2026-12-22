# DevFlow · Prototype và thư viện thành phần

**[Mở bản review chính thức](http://127.0.0.1:4180/#product/dashboard)** · [Kịch bản và đường dẫn](PRODUCT_PROTOTYPE.md) · [Danh mục màn hình](PROTOTYPE_REGISTRY.md) · [Quyết định theo GAP](audit/12-DUPLICATION_REVIEW.md) · [Product Registry (Source of Truth)](../product-registry/README.md)

Chạy `npm run dev -- --strictPort` trong `docs/component-gallery/`. URL gốc mở Dashboard. Chọn **Demo** để thử đăng nhập, người dùng mới, lời mời, thay đổi vai trò, lỗi và đặt lại phiên. Không dùng mật khẩu hoặc thông tin cá nhân thật.

| Mục tiêu | Nơi xem |
|---|---|
| Duyệt hành trình và tương tác | [Product Prototype](http://127.0.0.1:4180/#product/dashboard) |
| Kiểm tra thành phần và biến thể | [Component Gallery](http://127.0.0.1:4180/#board) · [Design System](DESIGN_SYSTEM.md) |
| Đối chiếu quyết định đã chọn | [Component Decisions](COMPONENT_DECISIONS.md) · [Hướng C](../design-review/README.md#L14) |
| Tra cứu trạng thái chuẩn (screen/capability/interaction/decision/gap) | [Product Registry](../product-registry/README.md) — canonical JSON tại `docs/product-registry/data/` |
| Tra cứu bản cũ | [Wireframes](../wireframes/README.md) và các phương án trong Design Review, chỉ dùng tham khảo |
| Kiểm tra hành vi đã triển khai | `origin/develop:frontend/src/` và backend cùng SHA. [Frontend demo](../../frontend/demo/README.md) dùng API giả lập |
| Chuẩn bị migration | [Kế hoạch frontend](FRONTEND_MIGRATION_PLAN.md) · [Kết quả hợp nhất](audit/11-BATCH_1_5_REVIEW.md) |

## Gallery gốc

Bản xem thử độc lập để thử thành phần giao diện, so sánh phương án và chạy luồng nghiệp vụ trên dữ liệu mẫu của Sprint 14. Thay đổi trên tác vụ, checklist AI và thông báo được giữ trong phiên trang. Tải lại trang hoặc chọn **Đặt lại** để bắt đầu lại. AI, CI và việc gửi thông báo đều là mô phỏng cục bộ.

## Duyệt thiết kế · 16/12/2026

[Mở gallery trên 4180](http://127.0.0.1:4180/#board) · [Review và bằng chứng](UX_REVIEW.md) · [Quyết định component](COMPONENT_DECISIONS.md) · [Design system](DESIGN_SYSTEM.md) · [Migration](FRONTEND_MIGRATION_PLAN.md)

Tại [Chi tiết](http://127.0.0.1:4180/#detail), chuyển **Bản gốc / Hai ngăn** để đối chiếu thứ tự Git và bình luận. Tại [Luồng](http://127.0.0.1:4180/#flow/board), tạo task, chuyển sang Đang làm, mở thẻ, đổi hạn rồi chọn **Liên kết PR mẫu**. Mở PR #142 hoặc CI #882, chạy phân tích, chọn đề xuất, thêm vào checklist, xem thông báo và mở lại task. Mỗi task giữ checklist riêng trong phiên. [Lịch A/B](http://127.0.0.1:4180/#compare/calendar) cho phép thử tháng và 5 ngày trên cùng fixture.

Nếu cần khởi động lại đúng cổng review, chạy `npm run dev -- --strictPort` trong thư mục này. Các cổng 4182 và 4183 bên dưới là cặp kiểm thử lịch sử.

## Chạy cục bộ

Dùng Node.js 22 trở lên và npm. Chạy từ gốc kho mã.

```bash
cd docs/component-gallery
npm ci
npm exec -- vite --host 127.0.0.1 --port 4182 --strictPort
```

Mở [bản phát triển](http://127.0.0.1:4182/). Để xem bản đóng gói, mở một terminal khác trong cùng thư mục.

```bash
npm run build -- --outDir .coord/production
npm exec -- vite preview --outDir .coord/production --host 127.0.0.1 --port 4183 --strictPort
```

Thư mục đầu ra riêng giữ nguyên bản `dist/` đã có trước khi nâng cấp. Mở [bản xem trước](http://127.0.0.1:4183/). Sau khi đổi mã, chạy lại lệnh đóng gói để cập nhật nội dung bản xem trước.

## Cách dùng

| Chế độ | Thao tác |
| --- | --- |
| **Theo thư viện** | Mở thử các ví dụ bằng `#shadcn`, `#kibo`, `#ai`, `#table`, `#feedback`, `#mantine` hoặc `#overview`. |
| **Theo nghiệp vụ** | Từ `#flow/board`, chuyển T-201 sang **Đang làm** và mở thẻ. Đổi hạn chót từ 16 sang 22/12, kiểm tra trong danh sách và lịch, rồi quay lại chi tiết. Mở PR #142 hoặc CI #882 để phân tích, nhận đề xuất vào danh sách kiểm tra và xem thông báo. |
| **So sánh** | Mở `#compare/board`, `#compare/table` hoặc `#compare/calendar`. Trên màn hình rộng, hai phương án hiện cạnh nhau. Trên màn hình hẹp, dùng các nút đổi phương án. Mỗi phương án có trạng thái riêng và bắt đầu từ cùng dữ liệu mẫu. |
| **Màn hình mẫu** | Dùng thanh điều hướng để mở tổng quan, Kanban, chi tiết tác vụ, danh sách, lịch và lộ trình, phân tích AI, thông báo hoặc cài đặt. Bắt đầu từ `#dashboard` hoặc `#board`. |

Thanh trên cùng có nút đổi **VI/EN**, sáng/tối và **Đặt lại**. Trên Kanban, kéo từ mã thẻ hoặc dùng menu chuyển cột. Với bàn phím, đưa tiêu điểm đến mã thẻ, nhấn `Space` để nhấc, dùng mũi tên để chọn vị trí rồi nhấn `Space` để thả.

| Phím | Tác dụng |
| --- | --- |
| `Ctrl+K` / `⌘K` | Mở bảng lệnh nhanh. |
| `N` / `/` | Trên Board, tạo tác vụ hoặc đưa tiêu điểm đến ô tìm kiếm. |
| `1`–`4` | Trên Board, chuyển lần lượt qua Kanban, Danh sách, Tiến độ và Lịch. |
| `?` / `Esc` | Mở trợ giúp phím tắt trên Board hoặc đóng lớp đang mở hay hủy kéo thẻ. |

## Phiên bản, nguồn và giấy phép

| Thành phần | Phiên bản thực cài | Giấy phép |
| --- | --- | --- |
| React và React DOM, Vite, Tailwind CSS | 19.3.1, 6.4.6, 4.3.5 | MIT |
| axe-core dùng cho kiểm thử | 4.14.1 | MPL-2.0 |
| TypeScript, Playwright Core | 5.8.3, 1.66.0 | Apache-2.0 |
| shadcn/ui với cấu hình Radix Nova, các thành phần AI, Radix UI | `shadcn` 4.24.1, `@shadcn/react` 0.3.1, `radix-ui` 1.8.4 | MIT |
| Kibo UI, dnd-kit | Mã từ registry Kibo UI, `@dnd-kit/core` 6.3.1 | MIT. [Tài liệu Kibo UI](https://www.kibo-ui.com/docs) |
| TanStack Table, Mantine | 9.3.1, 9.9.1 | MIT |
| React DayPicker, Recharts, Sonner, Shiki | 10.0.3, 3.8.0, 2.0.8, 4.6.1 | MIT |
| Lucide React | 1.92.0 | ISC |
| Manrope | Tệp WOFF2 trong `public/` | OFL-1.1. [Giấy phép Manrope](https://github.com/google/fonts/blob/main/ofl/manrope/OFL.txt) |

Xem danh sách gói đầy đủ trong [tệp khóa phiên bản](package-lock.json), nguồn thành phần và các phương án đối chiếu trong [khảo sát](RESEARCH.md), nguồn tham chiếu UX và luồng nghiệp vụ trong [kịch bản](SCENARIOS.md).

## Tùy chỉnh

- Sửa tác vụ mẫu, ngày mốc và cột Kanban trong [fixtures.ts](src/fixtures.ts). Các ngày dạng `YYYY-MM-DD` được hiển thị theo múi giờ Việt Nam.
- Sửa biến màu sáng/tối, biểu đồ và phông Manrope trong [index.css](src/index.css). [ThemeAdapter.tsx](src/sections/ThemeAdapter.tsx) nối giao diện Mantine với cấu hình dùng chung.
- Sửa màn hình và nhãn VI/EN trong [src/sections/](src/sections/), điều hướng trong [App.tsx](src/App.tsx) và nội dung dùng chung trong [gallery.tsx](src/gallery.tsx).

## Kiểm thử

Vào thư mục gallery, cài Chromium cho Playwright nếu cần bằng `npx playwright-core install chromium` rồi để các server cần thiết chạy ở cổng 4182 (phát triển) và 4183 (xem trước). Chạy từng lệnh để chọn nhóm cần kiểm tra.

| Lệnh | Phạm vi |
| --- | --- |
| `node tests/board.mjs` | Kéo thẻ và thao tác Kanban trên cả hai cổng. |
| `node tests/flow.mjs` | Luồng tác vụ đến phân tích AI và thông báo. |
| `node tests/screens.mjs` | Kiểm tra các màn hình, kích thước và chế độ sáng/tối. |
| `node tests/table.mjs` | Bảng, thanh bên và các tương tác AI trên bản phát triển. |
| `node tests/forms.mjs` | Biểu mẫu, lớp tương tác shadcn, Mantine và Sonner. |
| `node tests/kibo.mjs` | Tương tác lịch, lộ trình và các thành phần Kibo trên bản xem trước. |
| `node tests/mobile.mjs` | Kéo bằng cảm ứng, đổi tab và thao tác ở chiều cao 360 px. |
| `node tests/compare.mjs` | Cùng kịch bản cho cả hai phương án mỗi nhóm và đặt lại. |
| `node tests/loading.mjs` | Tài nguyên thực, liên kết sâu, quay lại và lỗi tải Gantt. |
| `node tests/accessibility.mjs` | Quét axe-core trên 17 view, hai theme. |
| `node tests/contrast.mjs` | Độ tương phản chữ của 9 mẫu mỗi theme. |

`tests/drag.mjs` chỉ dùng với bản 10 thẻ trước sửa. Bản mới dùng `tests/board.mjs`. `flow.mjs` và `screens.mjs` mặc định dùng bản xem trước. Đặt `GALLERY_URL=http://127.0.0.1:4182/` trước lệnh để chạy trên bản phát triển. Xem [báo cáo nghiệm thu](REPORT.md) để tra bằng chứng, kết quả, điểm so sánh và giới hạn của bản xem thử.

### Duyệt Task Detail trong ngữ cảnh nhóm

[Mở Sprint 14](http://127.0.0.1:4180/#team) rồi bấm vào thẻ T-201 ở cột Đang duyệt hoặc cảnh báo CI. Thử Bản gốc và Hai ngăn trong cùng hộp thoại. Đọc tiêu chí, trả lời nhóm, chọn CI #882, phân tích bằng AI, chọn đề xuất, thêm vào checklist và xem lại công việc. Esc đóng hộp thoại. Dữ liệu mô phỏng tách khỏi gallery chính, mất khi tải lại hoặc rời kịch bản. PR và CI cùng dẫn tới màn phân tích mẫu. Chạy `node tests/team-review.mjs` với gallery trên 4180.

### Duyệt Workspace Dashboard

[Developer Focus](http://127.0.0.1:4180/#dashboard/a) · [Team Overview](http://127.0.0.1:4180/#dashboard/b) · [Hybrid](http://127.0.0.1:4180/#dashboard/c) · [Bản gốc](http://127.0.0.1:4180/#dashboard/original). Chuyển bằng thanh trên workspace để giữ thay đổi trong phiên. Xem [nghiên cứu, hướng dẫn và giới hạn dữ liệu](DASHBOARD_RESEARCH.md).

### Duyệt phân tích AI từ Dashboard C

[Tổng quan](http://127.0.0.1:4180/#dashboard) mặc định mở C · Hybrid. Từ cảnh báo CI #882 mở phân tích trong hộp thoại hoặc vào [tab Phân tích AI](http://127.0.0.1:4180/#triage) để xem toàn trang.

1. Chọn từng bước CI. Mở Unit tests → Nhật ký kết nối STOMP để đối chiếu mốc 119 và 207 ms.
2. Thử Mô phỏng lỗi → Thử lại hoặc Phân tích bằng AI. Xem diff cạnh nhau, kiểm tra giả định về connect().
3. Chọn một mục, bỏ qua rồi khôi phục. Chọn **Thêm vào checklist** và mở thông báo để xem checklist trên task.

Các bước CI, commit, thời gian, log và kết quả AI là dữ liệu mẫu cục bộ. [Kiểu dữ liệu frontend](../../frontend/src/types/ai.ts) tách SuggestedFix và AiChecklistProposal. Bản thử ghép hai kết quả để duyệt UX. Độ tin cậy là mức định tính của gợi ý sửa lỗi. Diff chỉ hiển thị văn bản. Khi tích hợp cần xử lý quyền và kết quả từng thao tác riêng. Không tự động sửa code hay chạy lại pipeline.

[Ma trận Chromium](evidence/review/ai-matrix/results.json) · [Luồng nghiệp vụ](evidence/review/ai-matrix/flow.json) · [Desktop](evidence/review/ai-matrix/1440-light-ready.png) · [Mobile](evidence/review/ai-matrix/390-dark-ready.png)

### Thử chuyển lỗi CI cho agent

Mở [Phân tích AI](http://127.0.0.1:4180/#triage). **Sao chép lệnh MCP** tạo lệnh lookupTaskFailure theo task với UUID mẫu. Lệnh tra lỗi mới nhất khi gọi, không cố định lần chạy #882. Gallery chỉ ghi clipboard khi bạn bấm nút và không gọi MCP. Sau phân tích, **Sao chép hướng dẫn sửa lỗi** lấy Markdown của ca đang xem, gồm chẩn đoán, các bước, diff và lưu ý. Nếu trình duyệt chặn clipboard, chọn văn bản trong ô xuất hiện. Chọn đề xuất rồi bấm **Thêm vào checklist** để cập nhật task trong phiên và xem thông báo.

“Phụ trách task” lấy theo task đang liên kết. Nhãn này không xác nhận tác giả PR, người chạy CI hay người đã nhận sửa lỗi. [Kiểm thử thao tác](tests/ai-actions.mjs) dùng clipboard mô phỏng để tránh ghi đè nội dung cá nhân.

[Thử phân công lỗi CI và xem đề xuất phạm vi ticket](FAILURE_OWNERSHIP.md)

### Trải nghiệm [Trung tâm thông báo](http://127.0.0.1:4180/#notifications)

- Mở CI #882 để xem log, tình trạng xử lý và đi đến Phân tích AI. Trong khung hẹp, bấm vào hàng để mở nội dung tại chỗ.
- Lọc **Nhắc đến tôi**, chọn Xuan Le, tắt thông báo T-204. Bấm **Nhận lượt nhắc T-204** ở cuối danh sách. Bật lại và thử lần nữa. Nút này giả lập riêng sự kiện đến của T-204.
- Trong **Chưa đọc**, xem trước giữ nguyên hàng đến khi đánh dấu đã đọc hoặc mở đích. Thử **Đọc tất cả**, tìm PR #139 và mở liên kết lưu trữ T-208.
- **Mất kết nối** và **Thử lại** minh họa trạng thái UI với dữ liệu giữ trong phiên, không kết nối STOMP hay gọi API.

[Desktop](evidence/review/inbox/1440-light-initial.png) · [Mobile](evidence/review/inbox/390-dark-mention.png) · [Kiểm thử](evidence/review/inbox/results.json)

### Duyệt [Cài đặt](http://127.0.0.1:4180/#settings)

- **Kênh báo lỗi CI** — Chọn Slack, mô phỏng lỗi rồi thử lại. Chuyển sang Teams, bật Báo lỗi CI và gửi thử. Đổi sang quyền thành viên để kiểm tra giới hạn.
- **Thành viên** — Với quyền chủ sở hữu, mời một email mẫu, thu hồi lời mời hoặc thử đổi quyền của Anh Ly. Không gửi email thật.
- **Kho mã GitHub** — Kết nối devflow/mobile, thử thay khoá giả lập hoặc mở lỗi CI của devflow/web. Không dùng khoá thật.
- **Thông báo cá nhân** — Cấu hình thông báo trong ứng dụng và email cho năm loại sự kiện. Thử đổi múi giờ, giờ gửi, xem trước và lưu. Tắt Nhắc đến tôi trong ứng dụng, lưu, mở Thông báo rồi thử Nhận lượt nhắc T-204. Đây là tình huống mẫu duy nhất kiểm tra bộ lọc cá nhân khi phát sinh sự kiện.

Mọi thay đổi chỉ giữ trong phiên gallery. [Ảnh và kiểm thử](evidence/review/settings/)
