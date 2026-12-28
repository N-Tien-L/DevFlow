# 11 · Hợp nhất prototype

**Có thể duyệt tương tác trên máy cục bộ. Chưa chốt thiết kế.** Ngày 22/12/2026, nhánh `feature/devflow-ui-prototype` tại `a20a597` cộng đợt 1 và thay đổi cục bộ đợt 1.5. Đối chiếu `origin/develop@91d6d5c`. [Mốc trước hợp nhất](evidence/batch-1-5/baseline.json) giữ checksum và kết quả cũ để so sánh.

## Duyệt trong ba bước

1. Chạy `npm run dev -- --strictPort` từ `docs/component-gallery`. [URL gốc](http://127.0.0.1:4180/) và `#product` dẫn vào [Dashboard](http://127.0.0.1:4180/#product/dashboard) bằng replace. Nếu tab đã đăng xuất, dùng **Đặt lại demo** để trở về dữ liệu mẫu.
2. Chọn **Demo → Đăng nhập** hoặc **Người dùng mới**. Tạo workspace và hai board, thêm thẻ, đổi tiêu đề, chuyển cột, rồi thử Back và Forward. Trên mobile có thể dùng nút ⇄. Dùng [board mẫu](http://127.0.0.1:4180/#product/board) để xem chi tiết đầy đủ, PR và CI.
3. Chọn **Về thư viện thành phần** để so sánh các phương án tại [gallery](http://127.0.0.1:4180/#board). Thoát sang gallery kết thúc phiên mẫu. Dùng **Mở prototype** để quay về. [Kịch bản đầy đủ](../PRODUCT_PROTOTYPE.md).

## Kết quả hợp nhất

- [Registry](../PROTOTYPE_REGISTRY.md) đối chiếu 21 route và một fallback theo đúng thứ tự và tên page trong `frontend/src/App.tsx` trên develop. Workspace settings và audit logs có route mới so với HEAD. MFA và phiên thay đổi component dù URL giữ nguyên.
- [Đối chiếu trùng lặp](12-DUPLICATION_REVIEW.md) giữ 57 nhóm GAP và tách riêng GAP-058 cho T-085. Các tài liệu 03, 04 và 06 giữ dữ liệu lịch sử. Trước khi tạo màn, tra theo URL, page, component, hành động và nguồn nghiệp vụ.
- [Login](http://127.0.0.1:4180/#product/login) và [Register](http://127.0.0.1:4180/#product/register) dùng chung AuthCard. Khôi phục minh họa của hướng B theo quyết định C ở desktop. Tablet và mobile dùng form một cột. Đây là điều chỉnh responsive của prototype, chưa xác nhận khớp từng pixel với AuthLayout.
- [FirstBoard](../src/product/identity/FirstBoard.tsx) cung cấp dữ liệu cho [Kanban dùng chung](../src/components/kibo-ui/kanban/index.tsx). Board mới giữ cột, mô tả, tạo, mở, sửa tiêu đề và di chuyển thẻ trong bộ nhớ. Dữ liệu tách theo workspace và board. Hộp chi tiết của board mới chỉ hỗ trợ sửa tiêu đề. Các luồng nâng cao vẫn duyệt trên board mẫu.
- Giới hạn tiêu đề task 255 code point theo `TaskManagementService.MAX_TITLE_CODE_POINTS` trên develop. Mô tả board tối đa 10.000 theo `CreateBoardRequest.description`. Chưa tích hợp API, authorization, lưu trữ, realtime hoặc T-085.

## Kết quả phản biện

| Vấn đề | Xử lý và cách tái kiểm tra |
|---|---|
| Back mở nhầm board và có thể sửa nhầm dữ liệu | Tái hiện Alpha → Beta → Back hai lần trả về Beta. Lưu hai ID trong từng mục history, xác thực lại theo dữ liệu phiên và loại board mẫu. [Kiểm tra](evidence/batch-1-5/history.mjs) có sửa Alpha, mở lại Beta, đổi workspace và chuyển qua board mẫu theo cả hai chiều. |
| Focus bao quanh cả trang, chuyển cột trên mobile chỉ nhìn thấy một phần thẻ | Đưa focus vào tên board. Ở 390 px, thẻ rộng 246 px từng bắt đầu tại x = 301. Sau khi chuyển bằng ⇄, cuộn để thấy trọn thẻ và kiểm tra giới hạn trái, phải bằng [Playwright](evidence/batch-1-5/board.mjs). |
| Chờ đăng nhập làm mất minh họa, quay lại task cũ sau khi đã chọn đăng ký | Auth xử lý trạng thái chờ. Bắt đầu đăng ký xóa đích cũ. [Ca chuyển hướng](evidence/batch-1-5/auth-return.mjs) về danh sách workspace. J10 vẫn về đúng task khi đăng nhập lại trực tiếp. |
| Dữ liệu còn sau khi đăng xuất | Chủ đích mô phỏng một danh tính trong phiên. Giữ MFA và mã đã sử dụng qua lần đăng nhập lại để kiểm tra J05. Chỉ hoàn thành đăng ký mới chuyển sang danh tính mới. Đặt lại demo để phục hồi mẫu. Chưa hỗ trợ đổi qua lại nhiều tài khoản thật. |
| Nhãn kéo và di chuyển chỉ đọc mã ẩn, hướng dẫn trên board trống, lỗi mô tả gắn vào tên | Nhãn bao gồm tiêu đề, ẩn hướng dẫn khi chưa có thẻ, mô tả quá dài nhận focus và thông báo riêng. [Ca onboarding](../tests/product-onboarding.mjs) kiểm tra 10.001 ký tự, sửa và thử lại. |

Hai lượt đánh giá độc lập đã xem bản trước sửa. Kết quả kiểm tra lại bên dưới do bên tích hợp thực hiện. **Còn chờ đánh giá độc lập sau sửa** trước khi đóng các vấn đề mức cao.

## Bằng chứng kiểm thử

| Kiểm tra | Kết quả |
|---|---|
| Build gallery | `npm run build` đạt, gồm TypeScript và Vite |
| [Lối vào](evidence/batch-1-5/entry.mjs) · [Kết quả](evidence/batch-1-5/entry.jsonl) | 5/5 tại 1440, 1280, 768, 390, 360 px. Kiểm tra Back, Forward, khóa sau logout, header, tràn ngang và lỗi console |
| [Board mới](evidence/batch-1-5/board.jsonl) | 2/2. Kéo bằng chuột tại 1440, chọn cột tại 390, mở chi tiết, Escape, đổi workspace, quay lại, reset. Bàn phím kiểm tra riêng trong onboarding |
| [Hành trình sản phẩm](evidence/batch-1-5/product-journeys.json) | 7/7 |
| [Identity](../tests/product-identity-e2e.mjs) và [Account](../tests/product-account.mjs) | 16/16 hành trình và 4 ca hồi quy tại mỗi viewport 1440 và 390. J01 và J07 chạy nối tiếp. J11–15 do Account kiểm tra |
| [Ma trận identity](evidence/batch-1-5/identity-matrix.jsonl) | 260/260 tổ hợp đã chạy, 13 màn × 5 độ rộng × VI/EN × sáng/tối. Không có tràn ngang hay vi phạm tự động. 12 tổ hợp FirstBoard cần kiểm tra thủ công độ tương phản |
| [Ma trận product](evidence/batch-1-5/product-matrix.json) | 160/160 tổ hợp đã chạy, không lỗi route, hiển thị, tràn ngang hoặc vi phạm axe tự động. Còn 52 trường hợp cần kiểm tra thủ công |
| [Kết quả từng script](evidence/batch-1-5/checks.json) | 42/45 script đạt trên bản cuối. Đã chạy lại toàn bộ sau khi sửa cuộn. Ma trận identity mở rộng và 4 ca riêng được tính tách biệt. Tệp kết quả có SHA-256 của source và test đã đối chiếu với hai bản sao |

Các lệnh chạy trong bản sao cô lập để giữ ảnh cũ. Vite trên 4180 và 4182, preview bản build trên 4183. Từ thư mục gallery có thể chạy `node audit/evidence/batch-1-5/entry.mjs`, thay tên với `history.mjs`, `board.mjs` hoặc `auth-return.mjs`. Chạy `node tests/product-identity-e2e.mjs --matrix` cho ma trận mở rộng. Không tính helper product-harness hoặc replay drag lịch sử. Script prototype-load so sánh các bundle lưu trước đó, không đo hiệu năng bản mới.

## Ảnh sau sửa

| Màn | Desktop | Tablet | Mobile |
|---|---|---|---|
| Đăng nhập | [1440](evidence/batch-1-5/login-1440.png) | [768](evidence/batch-1-5/login-768.png) | [360](evidence/batch-1-5/login-360.png) |
| Đăng ký | [1440](evidence/batch-1-5/register-1440.png) | [768](evidence/batch-1-5/register-768.png) | [360](evidence/batch-1-5/register-360.png) |
| Board trống | [1440](evidence/batch-1-5/workspaces-1440.png) | [768](evidence/batch-1-5/workspaces-768.png) | [360](evidence/batch-1-5/workspaces-360.png) |
| Sau chuyển cột | [1440](evidence/batch-1-5/populated-1440.png) | Chưa chụp | [390](evidence/batch-1-5/populated-390.png) |

## Các ca còn đỏ

Hai bài loading và cold-load đã trỏ rõ tới `#board` để kiểm tra tải gallery. Ba lỗi sau đã có trong [đợt 1](10-BATCH_1_REVIEW.md), tái hiện ở đợt này. Giữ nguyên assertion và chưa kết luận các bước sau lỗi.

- [table.mjs](../tests/table.mjs#L87) chờ heading “Tổng quan DevFlow” tại Dashboard cũ.
- [review-axe.mjs](../tests/review-axe.mjs#L20) dừng khi tìm “Analyze with AI” trước khi hoàn tất quét.
- [triage-matrix.mjs](../tests/triage-matrix.mjs#L31) yêu cầu owner ngang hàng và ở bên phải CI. Cần đối chiếu bố cục đã duyệt trước khi đổi kỳ vọng.

Chưa kiểm tra với trình đọc màn hình, Safari, thiết bị cảm ứng thật hoặc tài khoản thực. Các số trên chỉ mô tả lượt chạy, không đo tỷ lệ hoàn thiện sản phẩm.
