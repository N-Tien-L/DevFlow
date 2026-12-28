# 05 · UX runtime audit

## Phương pháp và bằng chứng

Chạy Chromium headless với Playwright Core 1.66.0, Node 26.14.0 và axe 4.14.1. Sao chép src, public, tests, manifest, config, index và node_modules từ gallery vào audit/.run, dùng cổng loopback 4180, 4182 (dev), 4183 (preview dist). Dùng bản sao để không chạm dist, cache và screenshot gốc. Không cài package. Đã dừng server và dọn bản sao. Evidence chỉ giữ [log lọc theo bước, mã thoát và axe](evidence/runtime.md) và [đo viewport](evidence/viewport.jsonl). Không giữ ảnh thô có tên, địa chỉ, avatar hoặc URL mẫu.

1. `npm run build` chạy tsc -b và vite build thành công, phần Vite báo 4,68 giây. Chạy từng `node tests/<tên>.mjs` với hai tiến trình test tối đa. Không có script npm test. Trong 43 file mjs, product-harness là helper, drag.mjs là ca cũ 10 thẻ đã được README thay bằng board.mjs. Đã chạy 41/41 script áp dụng.
2. Lượt đầu 36/41 exit 0. prototype-load thiếu evidence/product/before trong bản sao. Cấp baseline có sẵn và dist vừa build ở evidence/product/build rồi chạy lại thành công. product-journeys lần đầu 6/7, bước thứ ba keyboard-search-settings timeout 5 giây khi DOM thay nút chuyển vai. Chạy lại riêng được 7/7 (18 bước). Không gọi đây là ổn định. Kết quả mới nhất 38/41 exit 0.
3. Ba script lỗi cả hai lần, GAP-055. table.mjs đợi heading “Tổng quan DevFlow” ở 1440 và 390 (table và AI trong cùng script qua). review-axe.mjs L20 timeout 30 giây khi tìm “Analyze with AI” trên #triage. triage-matrix.mjs L31 không đạt điều kiện hai section cùng top và owner bên phải ở desktop. Chưa kết luận test lỗi thời hay regression layout. Không đổi selector hoặc UI để làm xanh.
4. Probe bổ sung dùng openProduct, settle và selector của product-harness. Kiểm tra từng trang đã mount, document overflow, console error, pageerror, 24 lần Tab trong task, Esc, history, đổi locale và reload, input dài, vai member và hash lạ. Probe settings đầu timeout do locator không scope rõ. Chạy lại trong data-settings thực hiện được invite/revoke/đổi quyền/kết nối/rotate, chưa chứng minh mutation server. Dữ liệu mới mất khi reload theo thiết kế demo.

## Ba vòng duyệt trong PRODUCT_PROTOTYPE

| Vòng | Thực thi và kết quả giới hạn |
|---|---|
| Ca CI | Dashboard C đổi persona, lọc theo cột, ẩn/hiện activity. Bell 4 → 3, #882 → bước/log STOMP, nhận, nhờ, handoff và chấp nhận, assignee giữ nguyên. AI timeout → retry, hai kiểu diff, chọn đúng một item, tìm notice, mở lại task, Back/Forward giữ search, reply riêng. #883 thất bại → #884 đạt và kiểm tra lịch sử/badge. Chưa xác minh clipboard hệ thống, thao tác copy khi chặn, ghi checklist thật hoặc delivery. |
| Kanban → lịch | planning tạo task mới, kéo pointer, đặt hạn, tìm và mở ở List, sửa title/ngày từ lịch, đóng trả focus/scroll, giữ filter. Probe sort ascending và ẩn cột 8 → 7, mở Sprint. Touch giữ kéo, keyboard Space/Arrow/Escape và reduced motion. Không coi đây là lifecycle sprint. |
| Phạm vi và thông báo | Ctrl K, Tab và Shift Tab, search, input/IME tổng hợp, Mobile → Studio → trở lại, drawer touch. Tắt mention lưu, inject không tăng unread, bật lại tăng, member bị chặn nút ghi, owner mời và quản lý. 503 → test lại, mất kết nối inbox, link archived → retry và reset. Còn GAP-011,016,055. |

**Các bước ít được thấy trong báo cáo cũ.** Từ Kanban, / focus search, ? mở help, 2 mở List, 3 mở Sprint và 4 Calendar khi thử riêng. Chuỗi 2,3,4,1,? dừng tại List vì handler gắn Board.tsx. Không suy ra phím toàn app. Theme button có title khi hover, vị trí tooltip native và che khuất bởi bàn phím ảo NOT_VERIFIED. Ctrl K, drawer, dialog và dropdown cột đã thao tác. Không có bằng chứng mọi button hoặc mọi z-index đều đạt.

- Mất đường vào thật. #product/login, account, workspaces, reports, automation, my-tasks đều fallback dashboard. Task không tồn tại trở về board. Scope trống có lối quay về Platform nhưng không thể tạo board. Đối chiếu router trước khi kết luận thiếu, vì hash không phải URL production.
- **GAP-030 · kéo khi lọc.** Ở 1440×900 nhập T-201 vào ô tìm. Chỉ còn một thẻ. Space → ArrowLeft → Space đổi review thành progress khi filter vẫn còn. BoardPage L2948 khóa canMoveCards nếu filtersActive hoặc column chưa complete. Không được lấy test kéo unfiltered làm bằng chứng cho trường hợp này.
- M nhập vai vẫn đọc tên repo và channel sau khi đã bị vô hiệu nút ghi. GAP-011 là mismatch mô hình quyền trên fixture, không phải báo cáo rò rỉ live.
- Chuỗi 520 ký tự bị giới hạn 100 khi tạo. Dialog đo 960/960 ở desktop sau cắt, không chứng minh layout cho 255. Edit maxLength 160 theo code, bình luận đo 1.500 so với 5.000. EN/dark reload VI/dark. Xem GAP-016,029,034.

## Critical journeys

Chọn trước tiêu chí theo đầu ra nghiệp vụ của mỗi chuỗi dưới đây. C = COMPLETE chỉ cho mục tiêu nêu hẹp, P = PARTIAL, M = MISSING. Không đồng nhất với tỷ lệ script QA. 2/16 đầy đủ ở mức mock, 8 một phần và 6 thiếu.

| Mã | Mục tiêu | Kết quả | GAP và căn cứ |
|---|---|---|---|
| J01 | Guest → register → verify → login | MISSING | 01,05 · không có route |
| J02 | Login hoặc GitHub → MFA → returnTo → expiry | MISSING | 02–04 · không có auth |
| J03 | Account → MFA, sessions và PAT → revoke | MISSING | 06–08 · account rơi về dashboard |
| J04 | Tạo workspace → mời → accept → board đầu | PARTIAL | 09–12 · chỉ phía gửi mô phỏng |
| J05 | Chọn scope, tìm task, mở detail và Back trong phiên | COMPLETE | 15 · keyboard-search-settings, morning, deep-links, chỉ scope có seed |
| J06 | Cấu hình cột → tạo → assign → move → undo | PARTIAL | 19,29,30 · planning, touch, keyboard đạt phần tạo và kéo |
| J07 | Tạo title → kéo → deadline → List → lịch → sửa → quay lại | COMPLETE | 29 · planning, hẹp trong board đã có |
| J08 | Rank backlog → start → complete và xem báo cáo | MISSING | 23,25 · Sprint tĩnh |
| J09 | My Tasks → lọc khác board → mở task | PARTIAL | 17 · chỉ có widget |
| J10 | Task → mention → file → checklist → watch → archive/restore | PARTIAL | 31,34–36 · reply, checklist AI |
| J11 | Kết nối repo → secret → nhận Git → PR/check/cluster | PARTIAL | 38–40 · settings, không có ingest |
| J12 | CI → suggested fix → duyệt checklist → task | PARTIAL | 45 · morning qua fixture, thiếu missing summary và lỗi ghi |
| J13 | Chat → breakdown → tạo có xác nhận | MISSING | 46 · không overlay |
| J14 | Notification → read → mute → preferences → reconnect | PARTIAL | 47–49 · inbox-actions và recovery chỉ local |
| J15 | Admin → webhook → test lỗi → retry → audit | PARTIAL | 14,50 · thiếu CRUD và audit |
| J16 | Transfer → xóa workspace hoặc tài khoản có xác nhận | MISSING | 06,12,13 · không có action |


## Edge states

Mỗi ô là một nhóm kiểm tra trên một flow. R = COMPLETE cho tình huống cục bộ có bằng chứng, P = PARTIAL, F = INCONSISTENT, M = MISSING, V = NOT_VERIFIED, – không áp dụng trong bài đo này. Không cho điểm khi chỉ thấy source. Cột quyền kiểm tra từ chối đúng phạm vi. Phiên hết hạn là gate chung GAP-004 cho mọi màn auth, chưa thể chạy trên mock. Responsive và theme đo riêng. Default được ghi qua bảng viewport.

| Flow | GAP | Rỗng | Chờ | Thành công | Validation | 5xx/timeout | Quyền | 404/đã mất | 429 | Offline | Stale/partial | Conflict | Khóa | Confirm | Dài/lớn | Phím | Căn cứ |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| Auth + MFA | 01–05 | M | M | M | M | M | M | M | M | M | - | - | M | - | V | V | Không có trang, bao gồm challenge và recovery |
| Account/security | 06–08 | M | M | M | M | M | M | M | M | M | - | - | M | M | V | V | Không thử thiết bị thật hoặc mã khôi phục |
| Scope và search | 09,15 | R | V | R | V | V | V | P | V | V | R | V | V | - | P | R | Empty scope, chuyển đi/về, phím và deep link |
| Roster/invite | 10–12 | V | V | R | M | V | F | V | V | V | V | M | P | P | V | V | Role bị lộ dữ liệu, có confirm đổi role |
| Kanban/move | 19,30 | P | V | R | V | V | V | V | V | M | M | M | M | M | P | R | Pointer, hold, Space, Esc, chưa có STOMP |
| Detail/edit | 29–37 | P | V | R | P | V | V | R | V | V | V | M | V | M | F | R | Task không tồn tại, 100/160, focus, ngày |
| List/Calendar | 21–24 | P | P | R | V | V | V | V | V | V | V | V | V | M | P | P | Sort, cột, bảo toàn lọc, cuộn và focus lịch |
| Backlog/sprint lifecycle | 23 | M | M | M | M | M | M | M | M | M | M | M | M | M | M | M | Không có lifecycle |
| Dashboard | 17,18,51 | P | V | R | - | V | V | V | V | V | M | V | - | - | V | P | Thử persona và widget, thiếu nhãn dataset |
| Repo | 38 | V | V | P | M | V | F | V | V | V | V | V | P | R | V | V | Confirm rotate local, thiếu secret |
| CI/AI | 39–45 | P | R | R | V | R | V | V | V | V | P | V | P | - | V | P | Timeout → retry, không có provider thật |
| Chat | 46 | M | M | M | M | M | M | M | M | M | M | M | M | - | V | V | Thiếu overlay |
| Inbox | 47–48 | P | P | R | - | P | V | R | V | R | R | V | V | - | V | P | Archived, offline còn đọc được và retry |
| Preferences | 49 | V | V | R | V | V | V | V | V | V | V | M | V | - | V | P | Tắt và bật mention, không có version conflict |
| Webhooks | 50 | V | V | R | M | R | F | V | V | V | V | V | R | M | V | V | 503 → thử lại, disable nhưng M thấy kênh |
| Admin/audit | 13–14 | M | M | M | M | M | M | M | M | M | V | M | M | M | V | V | Thiếu form và export |


**Kết quả** — 24/226 (10.6%) ô hoàn tất. 25 một phần, 75 thiếu bề mặt, 4 mâu thuẫn, 98 chưa xác minh. 14 ô ngoài bài đo trong tổng 240. Một R offline inbox không chứng minh hệ thống có thể hoạt động offline.

## Responsive và accessibility

| Viewport | Probe VI/light reduced motion | Matrix VI/EN × sáng/tối | Task Tab ngoài dialog / Esc |
|---|---|---|---|
| 1440×900 | 10/10 | 40/40 | 0/24 · về board |
| 1280×720 | 10/10 | 40/40 | 0/24 · về board |
| 768×1024 | 10/10 | 40/40 | 0/24 · về board |
| 390×844 | 10/10 | 40/40 | 0/24 · về board |
| 360×800 | 10/10 | 1 cấu hình · 10/40 | 0/24 · về board |

Mười bề mặt là dashboard, board, List, calendar, sprint, danh sách triage, incident 142, notifications, settings và task 201 (matrix từ dashboard, probe từ board). 50/50 cặp bề mặt × chiều rộng có đo. 170/200 tổ hợp nếu mở rộng hai locale và hai theme ở cả năm cỡ, 30 ô ở 360 chưa chạy. Không cộng lại các lần trùng. Không thấy tràn ngang toàn document, console error hoặc exception ở 50 lần đo. Scroll ngang bảng chủ ý không phải tràn document.

Matrix 160/160 render, 0 mismatch appearance, 0 browser issue, 0 axe violation tự động, 52 lượt phải xét tay (36 color-contrast, 16 aria-hidden-focus). Bổ sung 360 axe 10/10, 0 violation, 3 contrast và 1 aria-hidden-focus chưa kết luận. Sáu nút checkbox 16×16 trong List cần đo vùng chạm thực và ngoại lệ khoảng cách trước khi kết luận. Giữ typography Manrope, token ngữ nghĩa sáng/tối, icon kèm chữ. Chưa xác minh bằng screen reader, IME native, zoom 200%, Safari/Firefox, thiết bị thật, toàn bộ clipping trong vùng cuộn, mọi animation, hàng nghìn bản ghi hoặc role downgrade qua socket. Chưa chạy SPA/backend thật, CI, MCP, Expo hoặc integration test. Không tuyên bố đạt WCAG hoặc production.
