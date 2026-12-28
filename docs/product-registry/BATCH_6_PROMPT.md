# Đợt 6 · Cộng tác trên task và Git/CI

Bạn là agent trực tiếp triển khai đợt 6, inline, 0 worker, không gọi reviewer. Một phiên khác đang làm Multiple Assignees. Bắt đầu ngay phần độc lập, không chờ phiên đó. Mục tiêu là chạy được cả sáu nhóm trên bản xem thử riêng, có thay đổi sẵn để tích hợp an toàn. Giữ protocol, hoãn polish. Owner đã chốt đợt 5.

## 1. Cách làm song song

- Từ /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype nhánh feature/devflow-ui-prototype, kiểm tra pwd, HEAD, origin/develop, git status gồm untracked. Đọc AGENTS.md, quy tắc Registry, README, OWNER_APPROVALS, [review đợt 5](evidence/batch-5/FOLLOW_UP.md), audit/12-DUPLICATION_REVIEW.md mục 035–040 và tài liệu dự án liên quan. MULTI_ASSIGNEE_PROD_PROMPT.md chỉ để đọc contract. Không thực thi prompt đó.
- Không đổi nhánh, stash, reset, stage, commit, push, tạo ticket hay PR. Không sửa production, gọi API, webhook, STOMP, GitHub hoặc kho tệp thật. Dùng fixture cục bộ. Không lấy secret, phiên cá nhân hay dữ liệu người dùng.
- Trong lúc chạy song song chỉ ghi vào thư mục tạm riêng và các đường dẫn mới dành riêng cho đợt 6 trong repo gồm docs/component-gallery/src/product/task-collaboration/, docs/component-gallery/src/product/repository-review/, docs/component-gallery/tests/batch-6-*.mjs và docs/product-registry/evidence/batch-6/. Kiểm tra trước khi tạo, không ghi đè file đã có của người khác. Không sửa file chung kể cả TaskDetail.tsx, Board, shell, routes, WorkspaceSettings, session, model, fixtures, test cũ, package, metadata, JSON canonical hay tài liệu sinh tự động.
- Tạo bản sao Gallery bằng mktemp -d ngoài repo từ **worktree hiện tại** gồm src, tests, public, index.html, package, lockfile, tsconfig và cấu hình build. Không chép .env, evidence, .git, .coord hay secret. Sao chép phụ thuộc cục bộ với cache riêng hoặc cài theo lock trong bản sao. Kiểm tra checksum trước và sau khi chép, thử build baseline. Lưu bản gốc các file sẽ nối UI để tạo diff. Không lấy riêng HEAD vì thiếu code đợt 5 chưa commit.
- Chạy Vite trong bản sao tại 127.0.0.1 cổng 4186 với --strictPort, nếu bận chọn cổng trống khác. Không đụng server 4180. Dùng biến môi trường cho URL test mới. Chỉnh các URL cố định của test cũ chỉ trong bản sao, kể cả allowlist network. Xác nhận đúng cổng trên từng lượt. Giữ server riêng để owner xem.
- Phát triển trong bản sao. Tách module mới và test vào các đường dẫn riêng trên, đồng bộ riêng chúng về repo sau kiểm thử. Thay đổi nối UI ở file chung chỉ nằm trong bản sao cho đến bước tích hợp. Giữ diff tối thiểu, nhận props hoặc callback từ session, không sao chép nguyên Task Detail hay tạo nguồn task thứ hai. Lưu patch theo đường dẫn tương đối cùng checksum đầu kỳ và hướng dẫn áp dụng trong evidence/batch-6/. Không lưu node_modules, build hoặc bản sao toàn dự án vào repo.
- Không sửa lỗi gán hàng loạt, workload, bộ lọc hay contract assignee của phiên kia. Dùng taskId, boardId, workspaceId và userId ổn định. Watcher, người xem, tác giả và người phụ trách là các vai trò độc lập. Đọc được task có 0, 1 hoặc nhiều assignee. Khi ghi chỉ cập nhật thuộc tính thuộc nhóm mình, tránh ghi lại snapshot task cũ.

## 2. Đối chiếu trước khi thiết kế

Chạy từ root ở chế độ đọc. Lưu kết quả thực tế tách khỏi báo cáo đợt 5.

```sh
node docs/product-registry/scripts/check-stale.mjs
for module in task gitci; do
  node docs/product-registry/scripts/query.mjs --prototype-gaps --module "$module"
  node docs/product-registry/scripts/query.mjs --reusable --module "$module"
done
for id in 035 036 037 038 039 040 041 042; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
```

Dùng git show origin/develop đối chiếu component dưới đây, controller, DTO, giới hạn, quyền và test liên quan. Kiểm tra Gallery, variants Product, demo và wireframe trước khi thêm UI mới. Giữ Task Detail tối giản, một luồng thảo luận và nút Cấu hình duy nhất. Ưu tiên mở rộng các vùng hiện hữu hoặc hiển thị theo nhu cầu. UI mới ngoài phạm vi duyệt dựng trong Gallery riêng, gom link duyệt một lượt và tiếp tục phần độc lập. Không tự duyệt. Chỉ nối UI đã duyệt vào Product.

## 3. Sáu nhóm nghiệm thu

Làm nhóm 038–040 trước để giảm phụ thuộc Task Detail, sau đó 035–037. Viết test tái hiện trước, kiểm tra lại phần đã có. Cho mỗi nhóm thử OWNER, ADMIN, MEMBER theo contract, mất quyền khi đang thao tác, board archive, đổi scope, lỗi và retry.

1. **GAP-038 · Kết nối repository.** Đối chiếu RepositoryConnectionsPage, SecretPanel và GitHubRepositoryOnboardingController với WorkspaceSettings. Chọn board cùng workspace, kiểm tra repo và trùng lặp. Hiển thị URL và secret giả một lần, có copy và hướng dẫn cập nhật. Xác nhận trước khi xoay. Đóng/mở lại, Back hoặc hạ quyền phải xóa secret khỏi giao diện. Không lưu vào URL, storage, log, ảnh hay evidence.
2. **GAP-039 · Git/CI theo task.** Theo TaskGitBadges, TaskGitActivitySection, TaskPullRequestPanel và GitCiReadController. Dùng batch summary và lịch sử commit/PR phân trang. Thử nhiều PR cùng task, cùng số PR khác repo, đổi head, check cũ về muộn, provider lỗi, dữ liệu cũ và không có liên kết. Chặn URL không tin cậy. Phân biệt dữ liệu provider mẫu với run mô phỏng. Không đổi người phụ trách task hoặc mở rộng quyết định GAP-041/042.
3. **GAP-040 · Cụm lỗi CI.** Tái dùng CiFailureClustersPanel và contract CiFailureClusterController. Duyệt và phân trang theo repository, gửi lỗi mẫu, hiển thị phương pháp và fallback. Chặn sai scope, tránh gửi trùng khi retry. Đổi repository giữa truy vấn không hiển thị kết quả cũ. Giữ điểm vào từ Git/CI hiện có.
4. **GAP-035 · Checklist và theo dõi.** Theo TaskChecklistSection, TaskChecklistController, TaskWatcherController. Thêm, sửa, đổi thứ tự, bật/tắt, xóa, cập nhật badge. Thử mục 50 và 51, rollback khi lưu lỗi, bảo toàn mục từ AI. Theo dõi và bỏ theo dõi chính mình, hiển thị danh sách. Đổi assignee không tự đổi watcher ngoài contract.
5. **GAP-036 · Tệp đính kèm.** Theo TaskAttachmentsSection, TaskAttachmentController và uploadTaskAttachment. Chọn hoặc kéo tệp mẫu, kiểm tra loại, kích thước và quota. Mô phỏng presign → upload → confirm, lỗi từng bước, URL hết hạn và retry không nhân đôi. Preview an toàn, tải xuống, xác nhận xóa. Không giữ URL tạm, thu hồi object URL khi đóng, đổi task hoặc mất quyền. Không thực thi nội dung tệp.
6. **GAP-037 · Lịch sử và người đang xem.** Theo TaskActivityHistorySection, BoardPresenceBar, BoardPresenceController và useBoardSync. Lịch sử phân trang đúng task, presence đúng phạm vi board. Snapshot, vào/rời, event trùng, disconnect đánh dấu cũ, reconnect nạp lại. Chuyển board hoặc mất quyền xóa người cũ và bỏ phản hồi muộn. Không suy ra người đang xem từ assignee.

Kiểm tra hai hành trình trên bản sao. Kết nối repo → mở task có hai PR → đổi head → xem cụm lỗi → chuyển workspace. Mở task nhiều assignee → thêm checklist → theo dõi → thử upload lỗi rồi retry → xem lịch sử → đổi board → quay lại. Đối chiếu ID và quyền, bảo toàn draft, focus, cuộn, filter, luồng thảo luận và dữ liệu assignee.

## 4. Xác minh và tích hợp

- Chromium 1440×900 và 390×844, VI/EN, sáng/tối. Thử keyboard, touch, focus, overflow, console, network chỉ localhost và Orca nếu có. Build Gallery trong bản sao với output riêng. Chạy test mới, batch-5-model, batch-5-product, batch-4-e2e, product-journeys, settings-actions và test Git/CI liên quan. Không sửa assertion để qua test. Ghi rõ ca chạy thật và lỗi baseline.
- Nếu phiên Multiple Assignees còn làm hoặc chưa có bàn giao xác nhận hết ghi file chung, hoàn tất bản riêng, patch tích hợp, đề xuất thay đổi Registry và báo rõ chờ ghép. Không suy đoán từ mtime hoặc git status. Không đợi thụ động. Kiểm tra patch trên bản sao sạch của baseline. Ghi cả xung đột với worktree mới nhất nếu có.
- Khi đã có bàn giao và quyền ghi file chung, đọc lại diff mới nhất, ghép từng phần tương thích, giữ thay đổi của phiên kia, không chép đè toàn file. Chạy lại build, regression và cả hai hành trình trên Product tích hợp. Kiểm tra riêng gán hàng loạt so với filter/My Tasks. Nếu còn sai lệch báo lại đúng phạm vi.
- Chỉ khi tích hợp mới cập nhật canonical JSON và gap lifecycle chung. Chạy generate.mjs, validate.mjs, check-stale.mjs và test.mjs trong docs/product-registry/scripts rồi git diff --check từ root. Tách lỗi Registry có sẵn ở test.mjs dòng 64 khỏi thay đổi mới. Không thay hash hàng loạt, không đánh dấu RESOLVED chỉ dựa vào bản riêng.
- **Reviewer** đọc docs/product-registry/evidence/batch-6/REVIEW.md. Ghi baseline, checksum, file mới, patch, thứ tự ghép, xung đột, quyền, mỗi GAP với nguồn file/dòng, trước/sau, cách tái hiện, lệnh và exit code, bằng chứng, ca chưa thử và lỗi còn lại. Tách Gallery, preview riêng, Product tích hợp và production.
- **Owner** nhận tối đa 3 dòng, 60 từ tiếng Việt. Không dán log hay liệt kê file. Chỉ xin duyệt bằng link trực tiếp khi cần quyết định.

> Đợt 6 đạt [x/6] nhóm trên [bản riêng hoặc Product đã ghép].\
> Thử [link đúng cổng] → [thao tác] → [kết quả].\
> Còn [phần chờ duyệt, chờ ghép hoặc lỗi chính].
