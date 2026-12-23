# Đợt 2 · Quản trị workspace và điều hướng

Bạn là agent triển khai trực tiếp. Làm đến khi kiểm thử và bàn giao xong. Làm inline, 0 worker, không gọi reviewer. Owner đã [chốt tạm đợt 1.5](OWNER_APPROVALS.md) sau review. Giữ nguyên protocol, hoãn polish. Ưu tiên hành vi đúng, dùng lại UI đã duyệt. Không mở lại vòng chọn thiết kế.

## Điểm xuất phát

- Làm tại `/home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype`, nhánh `feature/devflow-ui-prototype`. Kiểm tra pwd, branch, HEAD, origin/develop và git status gồm untracked. Ghi lại diff và checksum file liên quan trước khi sửa để reviewer tách phần mới khỏi thay đổi có sẵn. Không đổi nhánh, stash, reset, stage, commit, push hay tạo PR.
- Chỉ ghi trong docs/component-gallery/ và docs/product-registry/. Giữ evidence cũ. Frontend, backend, demo và spec chỉ đọc. Không tạo ticket, sửa production, gọi dịch vụ thật hay dùng dữ liệu cá nhân. Mọi thao tác kể cả xóa và export đều dùng fixture cục bộ.
- Đọc AGENTS.md, .agents/rules/product-registry.md, Registry README, VERIFICATION_REPORT phần mới nhất và audit/12-DUPLICATION_REVIEW.md dòng 011–016. Không chạy lại FULL_PRODUCT_PROTOTYPE_PROMPT.md. Từ root chạy các lệnh sau.

```sh
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/query.mjs --module workspace
node docs/product-registry/scripts/query.mjs --module shell
for id in 011 012 013 014 015 016; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
```

- Đối chiếu từng tiêu chí với origin/develop qua git show, gồm WorkspaceManagementPage, WorkspaceSettingsPage, WorkspaceAuditLogPage, WorkspaceShell, GlobalSearch, useBoardShortcuts, controller, DTO và test liên quan. Kiểm tra Gallery WorkspaceSettings, Members, product/Demo, shell, routes, onboarding và luồng mở task hiện tại. Tái hiện trước khi sửa. Nếu đã đạt, chỉ bổ sung bằng chứng. Ghi sai khác nguồn nếu có.
- Giữ một nguồn trạng thái phiên và phạm vi workspace. Dùng lại component, route và fixture hiện có. Với UI mới ngoài phạm vi duyệt, kiểm tra trùng lặp theo Registry, dựng ở Gallery để duyệt, ghi rõ phần chờ và tiếp tục phần độc lập. Không tự duyệt.

## Thứ tự triển khai và nghiệm thu

Viết test tái hiện từng thiếu sót trước khi sửa rồi chạy lại. Dùng hai workspace có quyền khác nhau. Mỗi bước phải thử cả đường đi thành công và ca từ chối hoặc phục hồi.

1. **GAP-011 · Quyền.** Lập ma trận OWNER, ADMIN, MEMBER theo từng hành động. MEMBER xem danh sách và tùy chỉnh cá nhân, không tải repo/kênh. ADMIN quản lý tích hợp, chỉ mời MEMBER, không nâng quyền. Kiểm tra cả thao tác trực tiếp trong mock adapter. Hạ quyền khi panel đang mở phải đóng panel, bỏ dữ liệu cũ và chặn lưu.
2. **GAP-012 · Thành viên.** Tìm, phân trang, mời đúng email và vai, xử lý trùng, hết hạn, thu hồi, đổi vai, loại thành viên và chuyển quyền. Thử tự thao tác và hủy xác nhận. Sau transfer chỉ còn một OWNER, quyền đổi ngay. Giữ luồng nhận lời mời 1.5.
3. **GAP-013 · Cài đặt.** Đổi tên, chọn board mặc định đúng workspace, bảo vệ thay đổi chưa lưu. Chỉ OWNER nhập đúng tên mới xóa được. Mô phỏng erasure unavailable, giữ form để retry, thành công về picker và vô hiệu hóa link cũ.
4. **GAP-014 · Nhật ký.** Kiểm tra quyền, lọc AUTH/BOARD, action, actor, thời gian và phân trang. CSV và JSON phải khớp toàn bộ tập lọc kể cả ngoài trang hiện tại. Thử busy, giới hạn và 403.
5. **GAP-015 · Tìm và mở task.** Ctrl/Cmd K tìm xuyên board trong workspace được phép. Đổi workspace khi truy vấn đang chạy, bỏ kết quả muộn. Ánh xạ UUID/taskKey, giữ nghĩa /boards/:boardId?task=… và ?workspace=… trong router preview. Back trả đúng bộ lọc, cuộn và focus. Thử archived, 404 và mất quyền.
6. **GAP-016 · Phím tắt.** Đối chiếu 3 Timeline, 4 Calendar và đường vào Sprint riêng. Không kích hoạt N hoặc / khi đang nhập hay dùng IME. Kiểm tra trợ giúp, chuyển VI/EN, sáng/tối qua reload và lỗi dài trên mobile. Nếu thiếu màn đích, ghi phụ thuộc, không dựng cả module ngoài phạm vi.

Không mở rộng sang tích hợp webhook GAP-050, làm lại board hay migration. Sửa hồi quy do đợt này gây ra. Tách lỗi có sẵn bằng kết quả trước và sau.

## Kiểm chứng và bàn giao

- Từ docs/component-gallery kiểm tra server 4180, chạy npm run dev -- --strictPort nếu cần. Không dừng tiến trình lạ. Thao tác trực tiếp tại http://127.0.0.1:4180/#product/dashboard trên Chromium và Orca nếu có. Để server chạy. Thử desktop 1440×900 và mobile 390×844, bàn phím, focus, overflow, console và network. Ghi rõ tổ hợp thực chạy.
- Kiểm tra đường dẫn output trước khi chạy. Build Gallery ra thư mục riêng, chạy test mới và regression liên quan gồm product-onboarding, product-identity-e2e, product-journeys và settings. Không nới assertion để qua test. Lưu bằng chứng mới trong docs/product-registry/evidence/batch-2/ theo từng lần chạy.
- Cập nhật JSON canonical và evidence đúng phạm vi. Chỉ RESOLVED khi đủ tiêu chí có bằng chứng trên bản cuối. Từ root chạy lần lượt node docs/product-registry/scripts/generate.mjs, validate.mjs và check-stale.mjs cùng thư mục scripts, rồi git diff --check. Không làm mới fingerprint để che test chưa chạy lại.
- **Chỉ dành cho reviewer** — ghi docs/product-registry/evidence/batch-2/REVIEW.md. Gồm baseline, file và thay đổi riêng đợt 2, ma trận quyền, từng GAP với tiêu chí, nguồn file/dòng, bước tái hiện, mong đợi, thực tế trước/sau, link evidence, lệnh và exit code, giới hạn, lỗi còn lại và cách kiểm tra độc lập. Phân biệt đạt, chưa đạt, chờ duyệt và chưa thử. Không dán báo cáo này vào chat.
- **Chat cho owner** — tiếng Việt, tối đa 3 dòng, 60 từ. Không liệt kê file, log hoặc test. Chỉ báo tiến độ khi có vướng mắc cần quyết định. Dùng mẫu sau, thay phần trong ngoặc bằng kết quả thật.

> Đợt 2 đạt [x/6] nhóm. [Thay đổi chính người dùng thấy được].\
> Thử nhanh [link trực tiếp] → [thao tác] → [kết quả].\
> Còn [vướng mắc quan trọng nhất hoặc không có]. [Quyết định cần chốt nếu có].
