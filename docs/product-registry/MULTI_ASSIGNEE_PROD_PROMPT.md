# Production Prompt · Multiple Assignees cho Task (DevFlow)

Bạn triển khai tính năng **Multiple Assignees** trên **production** (`origin/develop`: backend Java 21 / Spring Boot 3.4 + PostgreSQL 17 / Flyway, frontend React 19 / TypeScript). Mục tiêu là **khớp 100% contract** với bản Product Prototype đang triển khai song song.

## 1. Bắt đầu đúng quy trình

- Branch từ `origin/develop`: `git fetch origin && git switch -c feature/multi-assignees origin/develop`.
- Đọc `AGENTS.md`, `.agents/skills/backend-dev/SKILL.md`, `.agents/skills/frontend-dev/SKILL.md`, `backend/board-impl/src/main/java/io/devflow/board/internal/TaskManagementService.java`, `frontend/src/components/board/TaskDetailModal.tsx`, `frontend/src/components/board/CreateTaskModal.tsx`.
- Tạo OpenSpec change (nếu được yêu cầu) trước khi sửa code lớn. Giữ zero `impl -> impl` imports.

## 2. Contract dùng chung (KHỚP VỚI PROTOTYPE)

| Trường / Quy tắc | Contract bắt buộc |
|---|---|
| `assigneeIds: UUID[]` | Danh sách thành viên phụ trách (loại trùng, giữ thứ tự chọn). `[]` = chưa giao. |
| `assigneeId: UUID \| null` | **Giữ lại để tương thích ngược.** Luôn bằng `assigneeIds[0] ?? null` (primary assignee). |
| Precedence khi client gửi request | Nếu request có `assigneeIds` (không null): dùng `assigneeIds` và suy ra `assigneeId = assigneeIds[0] ?? null`. Nếu chỉ có `assigneeId`: suy ra `assigneeIds = assigneeId ? [assigneeId] : []`. |
| Giới hạn tối đa | **`MAX_TASK_ASSIGNEES = 10`**. Vượt quá trả RFC 7807 `ProblemDetail` code `ASSIGNEE_LIMIT_EXCEEDED` (400). |
| Kiểm tra thành viên | **Mọi** `userId` trong `assigneeIds` phải là thành viên của workspace chứa board. Nếu sai trả `INVALID_ASSIGNEE` (400). |
| Board lưu trữ | Mọi thao tác gán/gỡ khi board archived trả `BOARD_ARCHIVED` (409). |
| Idempotent | Gửi mảng trùng `[u1, u1, u2]` tự chuẩn hóa thành `[u1, u2]`, không lỗi và không tạo bản ghi trùng. |
| Filter & My Tasks | Lọc theo `assigneeId=u` khớp mọi task có `u` trong `assigneeIds`. `unassigned` khớp `assigneeIds.length === 0`. My Tasks trả mọi task có current user trong `assigneeIds`. |
| Báo cáo Workload | Đếm task cho **mỗi** thành viên trong `assigneeIds`. |
| Export CSV / PDF | Cột Assignee nối tên các thành viên bằng `", "` (hoặc `"unassigned"` / `"-"` khi rỗng). |
| Optimistic Locking | Thay đổi `assigneeIds` tăng `version` / `ETag` của task như các field khác; conflict trả `412 Precondition Failed` (`VERSION_CONFLICT`). |

## 3. Phạm vi Backend (`backend/board-impl`, `backend/board-api`, `backend/notification-impl`)

1. **Flyway migration mới** (lấy số `V<max on origin/develop + 1>__add_task_assignees.sql`, KHÔNG sửa migration cũ):
   - Bảng `task_assignees`:
     - `task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE`
     - `user_id UUID NOT NULL`
     - `position INT NOT NULL DEFAULT 0`
     - `assigned_at TIMESTAMPTZ NOT NULL DEFAULT now()`
     - `PRIMARY KEY (task_id, user_id)`
   - Index `idx_task_assignees_user_id ON task_assignees(user_id)`.
   - Backfill: `INSERT INTO task_assignees(task_id, user_id, position) SELECT id, assignee_id, 0 FROM tasks WHERE assignee_id IS NOT NULL ON CONFLICT DO NOTHING;`
2. **Domain / DTO / API:**
   - Thêm `List<UUID> assigneeIds` vào create/update request & task response DTO; giữ `assigneeId` là `assigneeIds.isEmpty() ? null : assigneeIds.get(0)`.
   - `TaskManagementService`: normalize/dedupe, check limit `<= 10`, validate mọi `userId` thuộc workspace, ghi bảng `task_assignees` + cập nhật `tasks.assignee_id`, bump `version`, ghi activity log và publish event cho từng người mới được gán (không gửi trùng người cũ).
   - Cập nhật query filter Board, Backlog, My Tasks, Workload Reports, `BoardCsvExporter`, `BoardPdfExporter`.
   - Bulk assign: hỗ trợ gán/thay thế `assigneeIds` giữ nguyên giới hạn và kiểm tra từng task.
3. **Tests:**
   - Unit + Integration tests: single/multi/empty, dedupe, limit 10/11, outsider `INVALID_ASSIGNEE`, archived `BOARD_ARCHIVED`, backward compat chỉ gửi `assigneeId`, conflict `If-Match`, filter/My Tasks, CSV/PDF export.
   - Chạy `./gradlew :verifyModuleBoundaries` và `./gradlew check`.

## 4. Phạm vi Frontend (`frontend/src/`)

1. **Types & API client:** thêm `assigneeIds: string[]` vào `Task` / `CreateTaskPayload` / `UpdateTaskPayload`, giữ `assigneeId: string | null`.
2. **Validation (`boardValidation.ts`):** thêm `MAX_TASK_ASSIGNEES = 10` và map mã lỗi `ASSIGNEE_LIMIT_EXCEEDED`.
3. **UI Components:**
   - Tạo `TaskAssigneeMultiPicker` (chọn nhiều thành viên dạng chip/checkbox dễ dùng bằng bàn phím, hiện số lượng `N/10`, nút bỏ chọn tất cả).
   - Gắn vào `CreateTaskModal` và `TaskDetailModal` (cạnh hoặc trong cấu hình task).
   - Hiển thị **avatar stack** (tối đa 3 avatar + `+N`) trên thẻ Kanban và dòng meta Task Detail (`Chưa giao` khi rỗng).
   - Cập nhật filter, My Tasks, conflict draft merge (`assigneeIds` array compare) và bulk assign.
4. **Tests:**
   - Unit/component tests cho picker, dedupe, limit 10, avatar stack, conflict merge, filter.
   - Chạy `npm run lint && npm test && npm run build`.

## 5. Bàn giao

- Không push/PR khi chưa chạy đủ gate (`./gradlew check`, `npm run lint && npm test && npm run build`).
- Ghi rõ kết quả migration, test pass/fail, và xác nhận `assigneeIds` / `assigneeId` khớp contract với Prototype.
