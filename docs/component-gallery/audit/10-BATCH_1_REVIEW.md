# Đợt 1 · Auth, Account và Onboarding

Phạm vi đối chiếu là prototype trên `feature/devflow-ui-prototype` tại HEAD `a20a597` cộng thay đổi trong worktree, đối chiếu code production `91d6d5c`. [Bản kiểm kê ban đầu](02-PRODUCTION_CAPABILITY_INVENTORY.md) và [kiểm tra UI trước thay đổi](09-UI_INTERACTION_REAUDIT.md) vẫn giữ nguyên để so sánh. Kết quả dưới đây chỉ áp dụng cho prototype cục bộ.

## Cách xem

Từ `docs/component-gallery`, chạy `npm run dev -- --strictPort` và mở [Dashboard](http://127.0.0.1:4180/#product/dashboard). Dùng dữ liệu mô phỏng. Tránh nhập thông tin thật.

- **Đăng nhập** — Mở Demo → Đăng nhập. Chọn điền thông tin mẫu, tích bước kiểm tra và đăng nhập. Mở Tùy chọn mô phỏng để thử lỗi hoặc MFA.
- **Người mới** — Demo → Người dùng mới → đăng ký → mở liên kết xác minh mẫu → đặt mật khẩu → đăng nhập → tạo workspace → tạo board → tạo task. Có thể mở lại board qua danh sách trong cùng phiên.
- **Lời mời** — Demo → Nhận lời mời → đăng nhập → tham gia → mở workspace. Mở Tình huống mô phỏng để thử sai tài khoản, hết hạn, thu hồi và lỗi dịch vụ.
- **Đăng nhập lại** — Từ Kanban, mở Demo → Hết phiên sau 8 giây rồi mở task. Sau đăng nhập lại, kiểm tra đúng task và nút Back. Chọn Làm mới phiên sau 3 giây để thử gia hạn thành công. Có thể chọn hết phiên ngay từ màn hiện tại.
- **Tài khoản** — Menu cá nhân → Tài khoản. Thử liên kết GitHub, thiết lập MFA, quản lý phiên, tạo và thu hồi PAT mẫu, mở tùy chọn thông báo và hủy thao tác xóa tài khoản. Dùng Tình huống demo để đổi điều kiện sở hữu workspace và thử xác minh bằng GitHub.
- **Đặt lại** — Dùng Đặt lại demo để trở về Dashboard có dữ liệu mẫu. Thay đổi ở workspace mới chỉ tồn tại trong bộ nhớ. Tải lại có thể yêu cầu đăng nhập lại. Không có đồng bộ giữa các tab hay thiết bị.

## Đối chiếu 26 capability

Các mã C theo tài liệu 02. C026 không thuộc mẫu số web đợt này. Một hành trình có thể kiểm tra nhiều capability. Kết quả chạy thử không xác nhận hoạt động của dịch vụ bảo mật, quyền máy chủ hoặc migration T-085.

| GAP | Capability | Bề mặt và kiểm tra chính | Journey |
|---|---|---|---|
| 001 | C001–002 | [Login](http://127.0.0.1:4180/#product/login), [Register](http://127.0.0.1:4180/#product/register), điều kiện mật khẩu, kiểm tra mẫu, phản hồi trung tính, thử lại | J01–02 |
| 002 | C003–004 | Nút GitHub, provider bị tắt, callback, từ chối, hết hạn | J03 |
| 003 | C005–006 | TOTP, mã khôi phục một lần, sai mã, hết hạn và hết lượt | J04–05 |
| 004 | C007–009 | Chờ đăng nhập, gia hạn thành công và thất bại, khôi phục đường dẫn task, đăng xuất, Back và reload. Không phát hành hoặc xoay token thật | J10, J16 |
| 005 | C010–013 | Xác minh, gửi lại, link dùng lại, quên và đặt lại mật khẩu | J01, J06 |
| 006 | C014–016 | [Hồ sơ](http://127.0.0.1:4180/#product/account), liên kết và ngắt GitHub, chặn mất phương thức cuối, xóa có xác minh và điều kiện sở hữu | J11, J15 |
| 007 | C017–019 | Bật MFA, cấp lại mã, tải thêm phiên, thu hồi phiên khác và phiên đang dùng | J12–13 |
| 008 | C020–021 | Tên và hạn PAT, hiển thị một lần, sao chép, MCP snippet, thu hồi và thử lại | J14 |
| 009 | C022–025 | [Workspace](http://127.0.0.1:4180/#product/workspaces), tìm, tạo, chọn board, mẫu chuẩn, board trống và khởi tạo một phần | J02, J07 |
| 010 | C027 | [Lời mời](http://127.0.0.1:4180/#product/invitations/accept), xác thực, lỗi và nhận lại không trùng thành viên | J08–09 |

## Bằng chứng

[Login mobile](evidence/batch-1/login.png) · [Đăng ký](evidence/batch-1/register.png) · [Chọn workspace](evidence/batch-1/workspaces.png) · [Board đầu tiên](evidence/batch-1/first-board.png) · [Account dark](evidence/batch-1/account.png). Trường email và thông tin hồ sơ được che khi chụp.

Bộ [kiểm tra liên module](../tests/product-identity-e2e.mjs) chạy Chromium ở desktop 1440 và mobile 390. Các bộ riêng bao gồm [Auth](../tests/product-auth.mjs), [Account](../tests/product-account.mjs) và [Onboarding](../tests/product-onboarding.mjs). Dùng Node chạy từng tệp khi Vite ở cổng 4180. Thêm `--matrix` cho script liên module để xuất [log 260 trường hợp](evidence/batch-1/viewport.jsonl). Ma trận gồm 13 route × 5 chiều rộng × VI/EN × light/dark, kiểm tra trạng thái vào màn, tràn ngang và axe WCAG 2.0/2.1 A/AA. Các đường dẫn yêu cầu bước trước như MFA và callback được quét khi mở trực tiếp, còn đường thành công được kiểm tra riêng trong journey.

## Review và sửa lỗi tích hợp

Review độc lập lần đầu là kiểm tra source. Những thay đổi tiếp theo do điều phối viên kiểm tra bằng Playwright, chưa có vòng review độc lập thứ hai.

| Mức | Phát hiện | Thay đổi và ca hồi quy |
|---|---|---|
| P1 | Mở đăng ký rồi hủy làm mất tài khoản cũ và bước MFA | Chỉ chuyển tài khoản khi hoàn tất xác minh đăng ký. Ca `Cancel registration with MFA` tạo workspace, bật MFA, đăng xuất, mở đăng ký, quay lại lần lượt bằng Back và Sign in, rồi kiểm tra MFA và workspace cũ. Trước sửa, test không tìm thấy trường nhập MFA. |
| P2 | Chỉ chuyển sang hết phiên mà thiếu quá trình gia hạn | `Renew task session` kiểm tra gia hạn thành công khi đang mở task. J10 kiểm tra thất bại, đăng nhập lại và trở về đúng task. |
| P2 | Trợ giúp MFA gợi ý mã mẫu đã mất hiệu lực | Chỉ hiện mã ví dụ ban đầu khi còn dùng được. Khi đã thay bộ mã, ca hủy đăng ký kiểm tra không có mã nào hiện lại trong trợ giúp. J05 kiểm tra từ chối dùng lại. |

Các lỗi khác đã gặp trong tích hợp gồm nút Người dùng mới đi nhầm trang Login, Account mở sai tab thông báo, nhãn chuyển ngôn ngữ không khớp chữ hiển thị và menu Demo còn nhận tương tác khi đang đóng. Kiểm tra lại bằng J01+J07, Account navigation, ma trận axe và product-journeys.

## Giới hạn

- Các tình huống email, bot challenge, OAuth, MFA, session, PAT, mạng và lời mời dùng dữ liệu cục bộ. Không dùng để đánh giá bảo mật thực tế. Đăng nhập mẫu không xác minh mật khẩu qua server. Reset demo chủ động đưa về trạng thái đăng nhập mẫu.
- Board mới có cột, tạo task và chuyển cột đơn giản. Kanban có dữ liệu mẫu vẫn là nơi xem các tương tác nâng cao. Chưa mở rộng quản trị board hay ma trận ba vai của GAP-011.
- Chưa kiểm tra thiết bị vật lý, trình đọc màn hình, đồng bộ phiên đa thiết bị, frontend production, backend hay môi trường T-085. Cổng review bảo mật độc lập khác họ model vẫn đang chờ. Chưa đủ điều kiện chốt thiết kế toàn sản phẩm.

## Kết quả chạy

[Chi tiết từng script và hành trình](evidence/batch-1/checks.json). Bản build TypeScript + Vite và `git diff --check` đều thành công.

| Bộ kiểm tra | Kết quả | Diễn giải |
|---|---|---|
| Hành trình đợt 1 | 16/16 ở 1440px và 16/16 ở 390px | J01 và J07 chạy nối tiếp. J11–15 do product-account kiểm tra, các mục còn lại trong product-identity-e2e. Đây là mức kiểm tra interaction mô phỏng. |
| Hồi quy tích hợp bổ sung | 4/4 ở mỗi kích thước trên | Hủy đăng ký khi bật MFA, gia hạn phiên khi mở task, Account → Thông báo, offline → kết nối lại. |
| Route mới | 260/260 | Không tràn ngang, không có vi phạm hay mục axe chưa kết luận trong lượt quét này. |
| Hành trình product cũ | 7/7 | Ca đổi vai từng timeout ở baseline. Hai lượt product-journeys sau khi sửa trạng thái đóng của menu Demo đều đạt. |
| Ma trận product cũ | 160/160 | Không lỗi điều hướng, theme, overflow, console hay axe tự động. 52/160 tổ hợp vẫn có mục axe cần kiểm tra thủ công. |
| Script gallery | 42/45 đạt | Kết quả mới nhất từng script trong đợt kiểm tra. Đã chạy lại các script product sau tích hợp. Loại product-harness vì là thư viện và drag vì là replay lịch sử của bản 10 thẻ. |

Kiểm thử các script cũ trong thư mục tạm để tránh ghi đè bằng chứng lịch sử. Cổng 4180 dùng bản đang phát triển, 4182 và 4183 dùng bản sao cô lập cho kiểm tra cũ. Lần đầu dùng chung cache Vite gây lỗi React, đã tách cache và bỏ lượt không hợp lệ. Ở lần cuối, tiến trình bao ngoài product-matrix bị ngắt, tiến trình kiểm tra con hoàn tất và xuất báo cáo 160/160. Mã thoát product-matrix trong JSON lấy từ lượt hoàn tất trước đó.

Ba lỗi cũ có cùng dấu hiệu trước và trong đợt tích hợp, chưa sửa vì ngoài phạm vi đợt 1.

- `table.mjs` chờ heading “Tổng quan DevFlow” trên Dashboard cũ ở 1440 và 390.
- `triage-matrix.mjs:31` kỳ vọng CI và owner ngang hàng, owner ở bên phải.
- `review-axe.mjs:20` chờ nút “Analyze with AI” trước khi hoàn thành quét. Đây là lỗi điều hướng test, chưa thể dùng lượt này để kết luận accessibility.

**Đề xuất** — Cho owner xem và duyệt các hành trình mẫu của đợt 1. Tách việc xử lý ba script cũ theo GAP-055. Không dùng báo cáo này để chốt parity production hoặc ký duyệt an toàn xác thực.
