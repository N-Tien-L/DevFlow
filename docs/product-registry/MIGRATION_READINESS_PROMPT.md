# Đánh giá khả năng chuyển UI sang frontend production

Bạn đánh giá độc lập song song đợt 7, inline 0 worker. Mục tiêu là xác định phần đầu tiên có thể triển khai có kiểm soát và bằng chứng còn thiếu. Chưa áp UI vào production.

## Phạm vi và cách phối hợp

- Làm tại /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype. Chỉ ghi docs/product-registry/evidence/migration-readiness/ trong thư mục lần chạy mới. Không sửa source, JSON canonical, metadata, tài liệu sinh tự động hoặc file của đợt 7. Không thao tác Git làm thay đổi worktree, mở PR, tạo ticket, gọi dịch vụ thật hoặc dùng dữ liệu cá nhân.
- Ghi pwd, branch, HEAD, SHA origin/develop, trạng thái worktree và checksum các tệp khảo sát. Đọc AGENTS.md, Registry README, OWNER_APPROVALS, các FOLLOW_UP đợt 2–6, FRONTEND_MIGRATION_PLAN.md và tài liệu kiến trúc, sản phẩm, kế hoạch hiện hành. Kế hoạch cũ dùng ref cũ, phải đối chiếu lại bằng git show trên SHA origin/develop đã ghi. Kiểm tra drift cuối phiên, ghi rõ kết luận nào cần chạy lại. Không đợi đợt 7.
- Từ root chạy các truy vấn chỉ đọc. Nếu cần build hoặc test dùng bản sao riêng ngoài repo gồm thay đổi chưa commit, không dùng server của phiên khác, không ghi đè evidence. Không chạy generate trong repo chung.

```sh
node docs/product-registry/scripts/check-stale.mjs
for q in migration-ready migration-blocked business-mismatch design-drift needs-approval stale-evidence; do
  node docs/product-registry/scripts/query.mjs --$q
done
for m in shell workspace board task auth gitci ai; do
  node docs/product-registry/scripts/query.mjs --module "$m"
done
```

## Kết quả phải có

1. Kiểm kê capability theo trạng thái thật. Tách chưa đánh giá, bị chặn, cần kiểm lại và đủ bằng chứng. Kiểm tra lỗi test.mjs dòng 64 nếu còn. Phân biệt fingerprint source thay đổi và evidence lịch sử lỗi thời. Không quy đổi số GAP đóng thành phần trăm sẵn sàng.
2. Ưu tiên đối chiếu token, typography, theme, primitive, shell, Workspace Settings và Audit, sau đó Board và Task Detail. Đối chiếu từng ứng viên với Gallery đã duyệt, Product thực tế, frontend và backend origin/develop. Đánh dấu rõ đợt 6 chỉ có bản riêng nếu chưa ghép. Kiểm tra tình trạng contract Multiple Assignees bằng code cả hai phía.
3. Lập ma trận theo ID capability và route. Ghi nguồn file/dòng, quyền, validation, DTO, API, điều hướng, realtime, loading/error/retry, bàn phím, responsive, theme, i18n, mock cần bỏ, adapter cần giữ và bằng chứng test. Đặc biệt kiểm tra khác biệt thư viện Kanban, tránh thay cơ chế drag production ngoài ý muốn. Không chuyển Demo, fixture, giả lập phân quyền hoặc sự kiện mẫu sang frontend.
4. Đề xuất một PR đầu tiên nhỏ nhất có giá trị, ưu tiên phần ít phụ thuộc. Ghi phạm vi file, điều kiện bắt đầu, test trước/sau, cách triển khai giới hạn và rollback. Nếu chưa đủ điều kiện, nêu chính xác ca cần chạy hoặc quyết định cần chốt trước khi bắt đầu. Chia thứ tự các PR tiếp theo theo phụ thuộc, không ước lượng thời gian khi thiếu dữ liệu.
5. Lưu REVIEW.md và bảng đối chiếu trong thư mục lần chạy, kèm đề xuất cập nhật Registry để phiên tích hợp áp dụng sau. Không tự phê duyệt. Chat cho owner tối đa 3 dòng, 60 từ tiếng Việt, trả lời phần nào có thể bắt đầu, blocker quan trọng nhất và bước tiếp theo. Báo cáo kỹ thuật chỉ dành cho reviewer.
