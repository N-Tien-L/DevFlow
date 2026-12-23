# Đợt 7 · Tích hợp đợt 6, phân tích CI và AI

Bạn trực tiếp triển khai và kiểm thử, inline 0 worker. Một phiên khác chỉ đánh giá migration. Giữ protocol, hoãn polish. Làm tại /home/tn-lam/orca/workspaces/DevFlow/devflow-ui-prototype, nhánh feature/devflow-ui-prototype. Chỉ ghi docs/component-gallery/ và docs/product-registry/ ngoài evidence/migration-readiness/. Giữ thay đổi hiện có, không đổi nhánh, stash, reset, commit, push, PR, Trello hay sửa production. Chỉ fixture cục bộ, không gọi LLM, GitHub, MCP, webhook hoặc backend thật.

## 0. Bắt đầu và ghép đợt 6

- Kiểm tra pwd, HEAD, origin/develop, git status gồm untracked, checksum và diff có chọn lọc. Đọc AGENTS.md, quy tắc Registry, README, OWNER_APPROVALS, [review đợt 6](evidence/batch-6/FOLLOW_UP.md), [bàn giao](evidence/batch-6/REVIEW.md), audit/12-DUPLICATION_REVIEW.md mục 041–046 và FAILURE_OWNERSHIP.md. Từ root chạy các lệnh sau.

```sh
node docs/product-registry/scripts/check-stale.mjs
for module in gitci ai; do
  node docs/product-registry/scripts/query.mjs --module "$module"
  node docs/product-registry/scripts/query.mjs --reusable --module "$module"
done
for id in 035 036 037 038 039 040 041 042 043 044 045 046; do
  node docs/product-registry/scripts/query.mjs --gap GAP-$id --full
done
```

- Xác minh Multiple Assignees đã bàn giao quyền ghi file chung theo quy ước đợt 6. Nếu chưa rõ, không ghi đè. Làm đầy đủ trên bản sao worktree hiện tại ngoài repo, cổng 4187, theo cách tách của BATCH_6_PROMPT.md. Lưu patch và hướng dẫn ghép. Không dùng HEAD thuần vì thiếu code chưa commit. Không dừng server 4186.
- Kiểm tra từng hunk của evidence/batch-6/patches/batch-6-integration.patch so với code mới nhất. Dry-run trước, bỏ phần đã tích hợp, ghép thủ công nếu lệch. Không chép đè file. Dùng đúng workspaceId, boardId, taskId và quyền thực trong phiên. Giữ Task Detail tối giản, một luồng thảo luận và một nút Cấu hình.
- Thêm test đỏ cho checklist mất sau đóng/mở, sửa state phiên cho dữ liệu đã lưu, kiểm tra watcher, tệp và checklist AI cùng nguồn. Không giữ URL tạm hay secret. Thử Studio, rename, archive, đổi quyền và đổi task khi request đang chạy. Kiểm tra gán hàng loạt, My Tasks, workload theo [review đợt 5](evidence/batch-5/FOLLOW_UP.md). Ghi riêng việc chuyển tiếp, không tính vào nhóm mới.

## 1. Đối chiếu và triển khai

Tra nguồn origin/develop bằng git show gồm component, controller, DTO, quyền, giới hạn và test. Kiểm tra Gallery, Prototype và các biến thể trước khi thêm UI. Viết test trước khi sửa. Dùng lại UI đã duyệt. UI mới dựng trong Gallery và gom link xin duyệt một lượt, tiếp tục phần độc lập. Không tự duyệt hoặc tính Gallery là Product.

- **GAP-041 giữ DEFERRED.** Tách người liên quan commit khỏi trách nhiệm xử lý. Để mô phỏng nhận và bàn giao trong Demo, không giả lập API ghi production. Không thay assignee task. Không tự tạo ticket. Báo riêng ngoài 5 nhóm.
- **GAP-042 · Nguồn CI.** Đối chiếu GitCiReadController, TaskPullRequestController, PipelineEvidence và Runs. Dùng dữ liệu Git đợt 6. Gắn repository, PR, head, run, attempt và nguồn. Thử pending, thiếu log, webhook muộn, head mới và hai repo cùng số PR. Không cho client tự chuyển trạng thái provider sang đạt.
- **GAP-043 · Tóm tắt task.** Theo TaskSummarySection và TaskSummaryController. Dùng thread và Git đúng task. Thử thiếu đầu vào, Git lỗi, generate/retry, sửa overview, thêm/bỏ mục cục bộ. Discard không ghi task. Tách khỏi phân tích lỗi CI.
- **GAP-044 · Board nháp.** Theo AiBoardDraftModal, BoardDraftController, createBoardFromDraft. Dùng điểm tạo board hiện hữu. Prompt → sửa draft → bỏ hoặc xác nhận → mở đúng board. Thử schema lỗi, timeout, mất quyền, bấm hai lần và đổi workspace. Không tạo khi chưa xác nhận.
- **GAP-045 · Suggested fix.** Theo TaskAiFixSection, aiFixCommand.ts, SuggestedFixController và AiChecklistController. Chọn đúng task và attempt, xử lý missing/denied/expired theo code, không dựng diff khi null. Copy Markdown và lệnh MCP mẫu theo UUID, không thực thi. Chọn và xác nhận từng mục checklist, retry riêng mục lỗi, không nhân đôi. Đóng mở task kiểm tra lại.
- **GAP-046 · Chat và chia task.** Theo ChatPanel, MessageList, MarkdownRenderer, ChatInput, TaskProposalCard và ChatGatewayController. Mô phỏng stream, cancel, retry, trả lời kèm nguồn đúng phạm vi, proposal chỉnh được. Chỉ tạo sau đồng ý, từ chối không ghi. Đổi workspace hủy stream cũ, bỏ chunk muộn. Render Markdown an toàn, không để nội dung AI tự kích hoạt hành động.

Chạy hai hành trình xuyên suốt. Từ task → PR → attempt lỗi → đề xuất sửa → lưu checklist một phần → retry → mở lại. Từ chat → sửa proposal → xác nhận tạo task → mở task → tóm tắt → đổi workspace. Đối chiếu ID, quyền, số bản ghi và dữ liệu cũ.

## 2. Nghiệm thu

- Kiểm tra server đúng worktree, dùng cổng 4180 khi đã ghép. Nếu cần chạy npm run dev -- --strictPort trong Gallery. Đảm bảo B6_URL và URL test thực sự trỏ bản đang kiểm tra, không vô tình kiểm 4186. Kiểm tra Chromium 1440×900 và 390×844, VI/EN, sáng/tối, focus, bàn phím, touch, overflow, console và network. Để server cho owner xem.
- Build Gallery ra thư mục riêng, chạy test mới, batch-5-*, batch-6-*, batch-4-e2e, product-journeys, settings-actions, ai-actions và regression liên quan có trong repo. Tái hiện 4 lỗi journey đợt 6 trước/sau, không nới assertion. Giữ evidence cũ.
- Sau ghép, cập nhật canonical và lifecycle theo bằng chứng thật. Chạy generate.mjs, validate.mjs, check-stale.mjs, test.mjs trong docs/product-registry/scripts và git diff --check từ root. Không đổi fingerprint để che lỗi. Nếu còn ở bản riêng chỉ lưu đề xuất thay đổi.
- Reviewer đọc docs/product-registry/evidence/batch-7/REVIEW.md gồm baseline, trạng thái ghép, phạm vi thay đổi, nguồn file/dòng, ma trận quyền, cách tái hiện, trước/sau, lệnh và exit code, link evidence, giới hạn, lỗi và phần chờ duyệt. Tách preview riêng, Product tích hợp và production.
- Owner nhận tối đa 3 dòng, 60 từ tiếng Việt. Nêu đợt 6 đã ghép chưa, số nhóm đạt trên 5, link thử đúng cổng và vướng mắc chính. Không dán log hay danh sách file.
