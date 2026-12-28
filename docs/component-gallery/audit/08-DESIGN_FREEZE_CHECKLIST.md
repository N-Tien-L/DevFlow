# 08 · Checklist phê duyệt

Trạng thái ngày 22/12/2026. Đánh dấu đã kiểm tra chỉ với bằng chứng hiện có. Ô trống cần xử lý hoặc quyết định có người chịu trách nhiệm. Không có hạn mới được tự cam kết.

## 1 · Chốt thiết kế toàn sản phẩm — NO-GO

- [x] Ghim hai SHA và merge base. Kiểm kê 21 route, đối chiếu 194 mapping controller và có ma trận 153 nhóm hành vi web.
- [x] Duy trì các quyết định layout được ghi trong COMPONENT_DECISIONS. Chạy build và kiểm tra 5 chiều rộng trên gallery.
- [ ] Đóng 15 P0 sản phẩm trong [register](04-GAP_REGISTER.md) và chạy lại J01–J16. Giữ riêng P0 demo. Có điểm vào, điểm thoát và đường phục hồi với dữ liệu rỗng.
- [ ] Mỗi P1 còn lại có thiết kế/interaction tương đương hoặc quyết định giữ route cũ có owner, lý do, thời hạn và test bảo toàn. Không ngầm bỏ tính năng.
- [ ] Duyệt riêng role guest/U/M/A/O, moderator, tác giả, pending invitation, session expired, hạ quyền và đổi scope. Chỉ hiển thị cấu hình cho vai được phép.
- [ ] Chốt scope metric, seen và review queue, trách nhiệm CI, checklist, notification và trạng thái chỉ local theo [dependencies](07-BACKEND_AND_SPEC_DEPENDENCIES.md).
- [ ] Xem tay các incomplete axe, tương phản, target spacing, focus trap/restore, tooltip, keyboard, reduced motion, long text, 360 EN/dark. Không còn lỗi nghiêm trọng chưa phân loại.

## 2 · Sẵn sàng migrate frontend — NO-GO

- [ ] Mỗi route production, overlay, shortcut, callback, deep link và đường thoát có owner migration. Giữ phần chưa migrate sau flag hoặc router cũ, test rollback.
- [ ] Giữ AuthProvider, turnstile, session family, MFA và revoke, phân quyền server, che secret, không lộ token qua returnTo. Negative tests khác user/workspace và phục hồi sau 401/403.
- [ ] Contract tests theo DTO, ProblemDetail, pagination, field errors, version/ETag, Retry-After, abort, offline, stale cache, API chỉ trả một phần và remote delete. Không nhập mock ID vào API.
- [ ] Board và presence đúng topic, reconnect/replay/dedupe, không ghi hai lần khi optimistic update hoặc retry. Chat và notification không lọt giữa phiên.
- [ ] Chạy lại gallery, xử lý GAP-055, mở rộng thêm màn mới. Với ticket triển khai mới chạy lint/test/build SPA, Gradle check và verifyModuleBoundaries, OpenSpec validate, kiểm tra bảo mật, smoke và giám sát rollout. Các bước đó chưa chạy trong audit.
- [ ] Không đưa GalleryProvider, seed, reset, chọn actor, giả lập webhook, timeout hoặc CI vào production.

## 3 · Sẵn sàng demo T-085 — NOT_VERIFIED, chưa cho GO

- [x] Đối chiếu [ma trận verb và path](evidence/http.md) với Appendix D ở mốc develop.
- [ ] Xác minh 5 services / 5 DB và gateway. Dùng đúng build manifest đã duyệt. Required kiểm thử trước mở, Optional mặc định đóng, Closed từ chối ở hai biên không side effect. Không gọi API đóng khi boot.
- [ ] Danh tính được phép, fixture tổng hợp seed hai lần an toàn, MFA, phân tách workspace, revoke và mất kết nối. Không đặt niềm tin vào nút đổi vai trong Demo.
- [ ] Web và Expo cùng chứng kiến signed Git/CI → summary đúng attempt → một thông báo đủ điều kiện. Retry/replay không tạo trùng. Có chứng cứ recovery sau lỗi và log đã lọc.
- [ ] Owner sign-off riêng cho demo. General release chờ lifecycle, cleanup, audit đa DB và kiểm tra rollback theo T-085.

## 4 · Giới hạn và hoãn

**Đã có căn cứ** — Chỉ sự giới hạn riêng của restricted profile theo proposal T-085 và các quyết định layout cũ. Không coi đây là phê duyệt cắt parity.

**Chờ owner** — Đề xuất để sau defense cho GAP-052,056,057. Chưa duyệt hoãn. CI ownership và log provider mới có thể giữ ở sandbox nếu gỡ lời hứa live trước freeze. Không mặc định có product ticket cho auto-fix, endpoint vận hành, quản trị mobile từ web hoặc lưu AI feedback.

**Cách ghi ngoại lệ** — Ghi GAP, phạm vi và tác động, bề mặt cũ phải giữ, người duyệt, mốc xem lại, tiêu chí đóng và link bằng chứng. Hiện chưa có ngoại lệ sản phẩm mới.
