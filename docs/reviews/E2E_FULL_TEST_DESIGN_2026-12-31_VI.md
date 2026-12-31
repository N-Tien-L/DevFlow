# Thiết kế bộ full E2E trên stack microservices (đề xuất)

Nguồn: 74 capability trong `docs/product-registry/data/capabilities.json`, route ở `frontend/src/App.tsx`, event trong `EventTypes.java`, `docs/SPLIT_STACK_LIMITATIONS.md`. Chạy [e2e_stack.py](../../scripts/qa/e2e_stack.py) `check` trước [P0](../e2e/P0_SMOKE_VI.md). Chỉ dùng URL từ READY. Các ca gây gián đoạn, xóa, gửi mail hoặc Discord thật cần được duyệt riêng trên dữ liệu thử cô lập.

## 1. Test những gì

| Lớp | Câu hỏi | Ví dụ |
|---|---|---|
| Chức năng | Người dùng làm được việc không | Tạo task, kéo thả, mời thành viên |
| Phân quyền | Người không được phép có bị chặn không | Outsider đọc board bằng ID, member vào cài đặt admin |
| Liên service | Sự kiện đi hết chuỗi không | CI lỗi → GitCI → AI tóm tắt → Notification → Discord, email |
| Realtime | Người thứ hai thấy ngay không | Kéo thẻ, presence, chuông, chat đang stream |
| Độ bền | Một service chết thì sao | Tắt AI, Board, Notification; bật lại, kiểm tra không mất và không trùng |
| Xóa dữ liệu | Xóa xong có sạch ở mọi database không | Xóa task, board, workspace, tài khoản |
| Giao diện | Đúng khi đổi ngôn ngữ, theme, cỡ màn hình không | VI/EN, sáng/tối, 375 và 1440 px, bàn phím |

Mỗi ca kiểm tra ba chỗ: màn hình (sau khi reload), API hoặc database đúng service, và log không có lỗi.

## 2. Vai

`owner`, `admin`, `member`, `outsider`, khách chưa đăng nhập. Tài khoản tạo một lần bằng `e2e_account.py` rồi dùng lại, vì đăng ký bị giới hạn tần suất và AI giới hạn 10 request mỗi người trong 10 phút. Giới hạn REGISTER là 3 lần mỗi IP trong 10 phút, tạo vai thứ tư ở cửa sổ sau. Workspace thứ hai dùng để kiểm tra cách ly.

## 3. Nhóm chức năng

| # | Nhóm | Gồm (capability) | Service | Cần thêm |
|---|---|---|---|---|
| G01 | Tài khoản và phiên | AUTH-001..006, IDENT-002..004 | Auth | Người dùng nhập mã nếu bên thứ ba hỏi MFA |
| G02 | Hồ sơ, token, MCP | IDENT-001, 005; MCP-001 | Auth, Gateway | Client MCP |
| G03 | Workspace, thành viên, quyền | WORK-001..004, 007..009; bảng ma trận vai × hành động | Auth | Hộp thư test |
| G04 | Board và cột | BOARD-001..004, 012 | Board | |
| G05 | Task và cộng tác | TASK-001..006, 008; lưu trữ và khôi phục (TASK-007) | Board | File đính kèm |
| G06 | Lập kế hoạch | BOARD-005..008: bulk và undo, backlog, sprint, timeline, báo cáo | Board | |
| G07 | Tự động hóa và việc chạy theo lịch | BOARD-009..011: rule, template, label, custom field; task lặp, cảnh báo sắp trễ hạn, email digest | Board, AI, Notification | Đặt lịch quét ngắn khi dựng stack |
| G08 | Tìm kiếm và tổng quan | DASH-001 (BE PARTIAL, FE NOT_IMPLEMENTED), DASH-002..004, SEARCH-001, SHELL-002 | Board, Auth | |
| G09 | Git và CI | WORK-005, GITCI-001..005, FAIL-001 (BE PARTIAL, FE UNKNOWN) | GitCI, Board | Repo sandbox; webhook ký trên máy; GitHub App và token log |
| G10 | AI | AI-001..005 | AI, Board | Provider Gemini hoặc OpenAI-compatible được cấu hình, kiểm tra inference riêng |
| G11 | Thông báo | NOTIF-001..004, WORK-006 | Notification | Brevo, Gmail, Discord |
| G12 | Realtime | RT-001..004, STOMP, MCP, thu hồi quyền | Gateway, Board, AI | Hai trình duyệt |
| G13 | Khung ứng dụng | SHELL-001, 003..005, I18N-001 (chức năng) | Web | |
| G14 | Bảo mật và giới hạn | IDOR, rate limit, bot check, header, cô lập DB, quyền PAT/JWT, signed URL | Gateway, tất cả | |
| G15 | Xóa dữ liệu | Xóa task, board, workspace, tài khoản (IDENT-006); kiểm tra hai lượt xóa, tombstone và receipt | Tất cả | Tài khoản dùng một lần |
| G16 | Độ bền | PLAT-001: mất service, replay, sai thứ tự, deadline và ghi đồng thời | Tất cả | Chạy cuối |

## 4. Kịch bản xuyên service

1. Mời thành viên → mail → nhận lời → giao task → chuông, email, realtime.
2. Push có mã task → liên kết commit → PR → merge → task tự chuyển cột.
3. Workflow lỗi → tóm tắt AI → gợi ý sửa → một thông báo Discord, không trùng khi gửi lại webhook.
4. Hỏi chat AI về board → đề xuất task → tạo → board cập nhật trực tiếp.
5. Xóa workspace → 202, mất quyền ngay → từng service hoàn tất hai lượt xóa → xác nhận receipt và các marker được phép giữ.
6. Thao tác ở Auth, Board và GitCI đều hiện đúng người, đúng thứ tự trong audit log và export.

### Các ca cần kiểm tra riêng trên split

- **G02/G12/G14** — WebSocket với Origin rỗng, `null` hoặc lạ phải trả 403. Client native thiếu header được handshake nhưng vẫn cần xác thực CONNECT. Thử JWT vào `/sse`, PAT vào REST và PAT sai scope. Cấu hình riêng `MCP_APPROVED_USERS` rỗng trả 401 (runner E2E mặc định dùng `*`). Thu hồi phiên STOMP, PAT MCP, hạ quyền, xóa workspace hoặc ngắt Auth giữa luồng. Kiểm tra không còn payload trái phép, phiên bị thu hồi bị đóng, yêu cầu tiếp theo kiểm lại quyền và kết nối lại không khôi phục quyền cũ.
- **G03/G14/G16** — Ngắt Board khi đọc audit. Truy vấn cần Board trả 503 `AUDIT_SOURCE_UNAVAILABLE` không kèm dữ liệu, bộ lọc quản trị workspace vẫn dùng được. Thử giới hạn đọc sâu từ xa 4 toàn hệ thống, 2 mỗi người (gồm export). Mất quyền admin lúc xuất trả 403, không có file. Kiểm tra 5 DB với từng role runtime và migration, từ chối đọc/ghi chéo, runtime không có quyền DDL.
- **G05/G15** — Xóa workspace và tài khoản trả 202. Kiểm tra mất quyền ngay, phiên và token của tài khoản bị xóa hết hiệu lực, thử đăng ký lại cùng email và kiểm tra không kế thừa dữ liệu. Với workspace, giữ một service tắt, tạo thao tác ghi đến muộn rồi bật lại. Kiểm tra lượt hai sau ≥ 3 phút kể từ lượt một của từng service, `attachment_deletion_outbox` dọn MinIO sau khi link upload hết hạn, không hồi sinh bản ghi. Giữ đúng marker `split_erased_workspaces`, `split_removed_tasks` và receipt ẩn danh 90 ngày khi đủ 4 xác nhận. Khoảng 7 phút là số đo demo, không phải hạn cố định.
- **G09/G11/G16** — PR-open đến sau PR-merged không được làm lùi trạng thái. Đảo thứ tự CI failure và summary, lặp cả hai, xác nhận một thông báo trên mỗi người/pipeline/task, giữ ID và trạng thái đọc. Kiểm tra parked, quarantine và lag trước/sau phục hồi. Dùng `demo.sh replay` hoặc `demo.sh ci-summaries` theo runbook với đúng project, state và overlay đã duyệt, không chạy mặc định vào demo. Xóa board có 100 rồi 101 task, gồm task đã lưu trữ, mỗi batch tối đa 100. Replay không tạo lại liên kết GitCI/AI.
- **G05/G06/G10/G16** — Hai phiên sửa cùng task với ETag cũ qua `If-Match`, phiên sau nhận 412. Thử vượt deadline 2 s và quyết định Auth hết TTL 2 s khi Auth không đáp ứng, chờ 503 không ghi dở. Đẩy Git event vào cột đủ 1.000 thẻ phải ghi `SKIPPED_TARGET_FULL`. Thử export board vượt khoảng 36 MB văn bản (413), Q&A vượt 2.000 task đang hoạt động (503). Mất MinIO phải trả 503 cho attachment mà Board vẫn chạy. Kiểm tra proxy lọc header, URL tải đã cấp có thể còn hiệu lực sau mất quyền nhưng hết hạn trong 300 s.
- **G01/G11** — Kiểm tra API mobile OAuth PKCE, từ chối verifier sai và tái sử dụng mã. Chuyển device token giữa hai tài khoản không để tài khoản cũ nhận push. Thử quiet hours qua nửa đêm, snooze, mute, tắt push. Chỉ cho phép critical bypass đã bật với CI_FAILURE hoặc DEADLINE_RISK mức HIGH, vẫn tôn trọng mute và tắt push.

Dùng [giới hạn split](../SPLIT_STACK_LIMITATIONS.md) và các spec `realtime-gateway`, `restricted-release-profile`, `service-event-transport`, `multi-database-ownership` để đối chiếu. Với DASH-001 và FAIL-001 chỉ chấm phần đã có bằng chứng, ghi rõ phần thiếu hoặc chưa xác minh.

## 5. Tầng chạy

| Tầng | Nội dung | Khi nào |
|---|---|---|
| P0 Smoke | Đăng nhập, workspace, board, task, một lần AI, một thông báo | Mỗi lần dựng stack |
| P1 Luồng chính | Ca thành công và ca bị từ chối của G01–G12, kịch bản 1–5 | Trước khi merge hoặc demo |
| P2 Đầy đủ | Ca biên, G13–G16, kịch bản 6 | Trước khi nộp hoặc phát hành |

Thứ tự: G01 → G03 → G04/G05 → G06/G07/G08 → G09 → G10 → G11/G12 → G02/G13/G14 → G15 → G16. G17 và G18 đo trong lúc chạy.

## 6. Cách chạy

- UI thật trong trình duyệt cho ca chính; gọi API cho ca phân quyền và biên; script cho webhook và kiểm tra database.
- Kết quả từng ca: PASS, FAIL, BLOCKED (thiếu điều kiện), NOT RUN. Không tính BLOCKED là PASS.
- Mỗi ca FAIL ghi: commit, bước, mong đợi, thực tế, bằng chứng.

## 7. UI/UX và hiệu năng cảm nhận

Đo trong lúc chạy G01–G13, không chỉ xét đúng sai nghiệp vụ. Spec chưa có chỉ tiêu số. Các ngưỡng dưới đây đã được chủ dự án duyệt ngày 2026-12-31.

### G17 — Chất lượng giao diện

| Kiểm tra | Đạt khi | Cách đo |
|---|---|---|
| Đúng prototype | Bố cục và hành vi khớp `docs/component-gallery`. Màn chưa được duyệt thiết kế trong registry chỉ ghi nhận khác biệt, không tính FAIL | Ảnh chụp ghép cặp, người duyệt |
| Component nhất quán | Nút, input, modal, toast, badge dùng đúng `DESIGN_SYSTEM.md` | Ảnh chụp theo màn hình |
| Đủ trạng thái | Mỗi màn có loading, rỗng, lỗi, disabled | Làm chậm hoặc chặn request |
| Phản hồi và hiệu ứng | hover, focus, kéo thả, đang gửi đều thấy rõ; không nhảy layout; tôn trọng reduced motion | Thao tác thật, quay GIF |
| Chống bấm lặp, giữ dữ liệu | Gửi một lần; lỗi không mất nội dung đã gõ | Bấm đúp, tắt service |
| Accessibility | Dùng được bằng bàn phím, đủ tương phản, có nhãn | axe và thử tay |
| Responsive, theme, ngôn ngữ | 375/768/1440 px, sáng/tối, VI/EN không tràn chữ | Ảnh chụp |

### G18 — Hiệu năng người dùng cảm nhận

| Đo | Ngưỡng (p95) |
|---|---|
| Mở trang đầu (LCP) | ≤ 2,5 s |
| Phản hồi thị giác sau thao tác | ≤ 100 ms |
| API đọc / ghi thông thường | ≤ 500 ms / ≤ 1 s |
| Cập nhật realtime sang người thứ hai | ≤ 2 s |
| Thông báo trong app sau sự kiện | ≤ 5 s |
| AI chat, gửi đến END | ≤ 20 s. Ghi riêng mốc hiện chữ đầu 3 s để theo dõi, backend kiểm tra toàn bộ nội dung trước khi chia đoạn |
| AI tóm tắt, breakdown, board draft | ≤ 30 s, có trạng thái chờ và hủy được |

P0 đo một lượt, áp dụng tiêu chí FAIL trong [P0](../e2e/P0_SMOKE_VI.md). Khi đánh giá p95 riêng, dùng ít nhất 20 mẫu hợp lệ cùng kịch bản và điều kiện, sắp tăng dần, lấy hạng làm tròn lên của 0,95 × N. Báo riêng lỗi, timeout và số mẫu. Chia đợt theo rate limit và ngân sách AI đã duyệt.

- Chrome Performance hoặc PerformanceObserver đo LCP từ navigation khi mở trực tiếp `/workspaces` đã đăng nhập, cache lạnh, tách lượt cache nóng. Đo từ thao tác tới frame đầu có phản hồi bằng trace và Event Timing, không dùng đồng hồ tay.
- Network timing đo từng request từ gửi tới nhận xong, tách đọc/ghi và tổng thao tác nhiều request. Dùng hai browser context trên một máy, một đồng hồ monotonic trong test runner, đánh dấu khi gửi mutation và khi DOM bên nhận đổi đúng ID hoặc hiện thông báo.
- Đo AI từ gửi đến nội dung đầu và END tương ứng trong trace STOMP, hoặc tới kết quả cuối với API thường. Không lưu token hay nội dung frame. Thời gian hiện chữ đầu gồm cả sinh và xác thực câu trả lời.

Ghi số đo thật của từng lần chạy để so sánh giữa các commit. Board mẫu nhỏ (50 task) và lớn (1.000 task). Máy chạy stack khác cũng làm số đo lệch, nên ghi lại điều kiện.

### Chất lượng câu trả lời AI

Một bộ khoảng 20 câu hỏi cố định trên dữ liệu mẫu đã biết đáp án: đúng dữ liệu, không bịa, đúng ngôn ngữ, từ chối khi không có quyền. Chấm riêng, không gộp vào PASS/FAIL chức năng.

### Tải

`loadtest/` (k6) là tầng riêng P3, chạy khi cần, không nằm trong E2E.

## 8. Chưa test được hoặc đề xuất bỏ

| Mục | Lý do |
|---|---|
| Webhook do GitHub gửi thật | Cần tunnel; thay bằng webhook ký trên máy |
| Slack, Teams | Đã bỏ qua trước đây, Discord là đủ |
| Turnstile thật | Stack dùng key test |
| Ứng dụng mobile | Repo riêng, nên tách thành đợt khác |
| Tải nhiều người dùng | Tầng P3 riêng bằng k6 |
