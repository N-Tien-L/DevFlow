# Đề xuất cập nhật canonical Registry sau khi ghép đợt 6 + 7

> **Chưa áp dụng vào JSON canonical** vì bản này đang chạy trên preview riêng cổng `4187` (chưa có xác nhận bàn giao Multiple Assignees để ghi file chung).

| GAP | Đề xuất trạng thái sau khi ghép | Lý do / Bằng chứng |
|---|---|---|
| GAP-035 | `IMPLEMENTED` (mock) | Đã nâng state checklist/watcher lên `sessionStore.ts` theo `workspaceId::boardId::taskId`, vượt qua kiểm tra đóng/mở task không reload. |
| GAP-036 | `IMPLEMENTED` (mock) | Metadata tệp lưu qua `sessionStore.ts`, thu hồi `objectURL` khi đóng/đổi task. |
| GAP-037 | `IMPLEMENTED` (mock) | `BoardPresenceStrip` gắn 1 lần duy nhất trên `Board.tsx` với `boardId` thực (không dùng `boardName`). |
| GAP-038 | `IMPLEMENTED` (mock) | `RepositoryConnectionsPanel` gắn trong `WorkspaceSettings` theo đúng `workspaceId` và `role`. |
| GAP-039 | `IMPLEMENTED` (mock) | `TaskGitEvidencePanel` gắn trong `TaskDetail` với `workspaceId` thực từ `work.state.boards`. |
| GAP-040 | `IMPLEMENTED` (mock) | `CiFailureClustersSection` gắn trong `Runs.tsx`. |
| GAP-041 | **Giữ `DEFERRED`** | Tách attribution khỏi trách nhiệm xử lý; không giả lập API ghi production, không đổi task assignee. |
| GAP-042 | `IMPLEMENTED` (mock) | `CiProvenanceBar` gắn `repository`, `prNumber`, `headSha`, `runId`, `attempt`, `source`; chặn webhook muộn và chặn client ép `PASSED`. |
| GAP-043 | `IMPLEMENTED` (mock) | `TaskSummaryPanel` theo `TaskSummaryController`: thiếu đầu vào, Git lỗi degraded, edit cục bộ, discard không ghi task. |
| GAP-044 | `IMPLEMENTED` (mock) | `AiBoardDraftDialog` theo `BoardDraftController`: schema error, timeout, phân quyền MEMBER, idempotency, chặn đổi workspace. |
| GAP-045 | `IMPLEMENTED` (mock) | `TaskAiFixPanel` theo `SuggestedFixController`/`AiChecklistController`: null diff, mã lỗi theo attempt, copy Markdown/MCP UUID, retry mục lỗi đồng bộ `sessionStore`. |
| GAP-046 | `IMPLEMENTED` (mock) | `AiChatPanel` theo `ChatGatewayController`: stream/cancel/retry, Markdown an toàn không `dangerouslySetInnerHTML`, proposal chỉnh được, xác nhận mới tạo task. |
