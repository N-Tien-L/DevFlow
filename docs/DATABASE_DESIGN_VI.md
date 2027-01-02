# Thiết Kế Cơ Sở Dữ Liệu Toàn Hệ Thống (Database Architecture & ERD Specification) — DevFlow

> **Dự án:** DevFlow — Nền tảng điều phối công việc kỹ thuật thông minh cho nhóm phần mềm  
> **Môn học:** Thiết kế chương trình hướng dịch vụ (Service-Oriented Program Design)  
> **Kiến trúc:** Modular Monolith (Java 21, Spring Boot 3.4.5, PostgreSQL 17)  
> **Schema hiện hành:** Flyway `V1`–`V24` (35 bảng thuộc 5 module)
> **Tài liệu đối chiếu:** [docs/DATABASE_DESIGN.md](DATABASE_DESIGN.md) (English version) | [docs/ARCHITECTURE_VI.md](ARCHITECTURE_VI.md)

---

## 1. Tổng Quan Kiến Trúc & Triết Lý Hướng Dịch Vụ (SOA)

### 1.1. Bối cảnh & Mục tiêu Thiết kế
Hệ thống **DevFlow** tích hợp 5 phân hệ nghiệp vụ cốt lõi:
1. **Auth & Identity:** Quản lý tài khoản, phiên làm việc, không gian làm việc (Workspace) và phân quyền vai trò (RBAC).
2. **Board & Task Management:** Quản lý bảng Kanban trực quan, các cột trạng thái tiến độ, thẻ công việc (Task), bình luận và nhãn phân loại (Tags).
3. **Git & CI/CD Integration:** Theo dõi tích hợp VCS (GitHub/GitLab), commits, pull requests, webhook bắt sự kiện và log lỗi pipeline CI/CD.
4. **AI Engine:** Trợ lý ảo tóm tắt nguyên nhân lỗi CI, đánh giá rủi ro trễ hạn sprint và giao tiếp ngữ cảnh với kỹ sư phần mềm.
5. **Notification:** Hệ thống thông báo in-app theo thời gian thực (hỗ trợ WebSocket đẩy tin và REST truy vấn lịch sử).

Nhằm tối ưu hóa chi phí vận hành, giảm tải hạ tầng cục bộ và duy trì tính tinh gọn trong giai đoạn đầu, hệ thống sử dụng một cụm **PostgreSQL 17** duy nhất. Tuy nhiên, về mặt thiết kế logic, DevFlow tuân thủ nghiêm ngặt nguyên lý **Database-per-Module**:
- Mỗi module độc quyền sở hữu tập bảng của riêng mình.
- Các liên kết khóa ngoại vật lý (`FOREIGN KEY ... REFERENCES`) bắc cầu giữa hai module khác nhau mặc định bị cấm (có đúng một ngoại lệ xóa theo GDPR trong `V11`: `notifications.recipient_id` tham chiếu `users(id) ON DELETE CASCADE`).
- Mọi quan hệ liên phân hệ còn lại được chuẩn hóa thành **Tham chiếu mềm qua UUID (Soft Reference)** kết hợp với **Public API Interface** và **Domain Event Bus** để đồng bộ dữ liệu.

---

### 1.2. Phân Tích Chuyên Sâu: Hard Foreign Key vs Soft Reference UUID

Trong các hệ thống Monolith truyền thống, lập trình viên thường lạm dụng khóa ngoại vật lý (Hard Foreign Key) cho tất cả các bảng. Dưới góc nhìn của môn học **Thiết kế chương trình hướng dịch vụ (SOA)**, đây là nguyên nhân trực tiếp dẫn tới hiện tượng "khối gắn kết nguyên khối" (Monolithic Coupling), vô hiệu hóa khả năng tách microservices trong tương lai.

```
[Server 1 — PostgreSQL Instance A]          [Server 2 — PostgreSQL Instance B]
        Module Auth                                  Module Board
       ┌───────────┐                                ┌───────────┐
       │   users   │                                │   tasks   │
       │ (id: u1)  │ < - - - - - - - - - - - - - -  │(assignee) │
       └───────────┘        BẤT KHẢ THI!            └───────────┘
                    RDBMS KHÔNG THỂ TẠO KHÓA NGOẠI
                      QUA MẠNG (HTTP / NETWORK)
```

#### A. Bản chất tầng sâu trong động cơ RDBMS (Under The Hood):
1. **Khi ghi dữ liệu (`INSERT / UPDATE` vào bảng con):**
   - **Soft Reference (`UUID` thuần):** PostgreSQL chỉ tốn đúng 16 bytes nhị phân ghi vào data page của bảng con và cập nhật index. Quá trình hoàn tất trong micro-giây mà không phụ thuộc vào trạng thái bảng cha.
   - **Hard Foreign Key (`REFERENCES`):** Động cơ RDBMS tạm dừng thao tác ghi, kích hoạt internal check trigger truy vấn index bảng cha, đồng thời áp đặt một **Khóa chia sẻ (Shared Lock: `FOR KEY SHARE`)** lên bản ghi của bảng cha. Điều này làm gia tăng contention và giảm thông lượng (throughput) ghi đồng thời.
2. **Khi xóa hoặc cập nhật bảng cha (`DELETE / UPDATE`):**
   - **Soft Reference:** Bản ghi cha được xóa tức thì. Bảng con không bị khóa dòng, không bị quét index, không phát sinh locking tree.
   - **Hard FK (`ON DELETE CASCADE / RESTRICT`):** RDBMS phải quét toàn bộ bảng con. Nếu thiết lập `CASCADE`, hàng loạt khóa độc quyền (`Row-Exclusive Locks`) bị áp đặt trên bảng con, dễ gây ra **Tắc nghẽn / Xung đột khóa (Deadlock)** khi có nhiều kỹ sư cùng cập nhật task trong bảng Kanban.
3. **Hiểm họa vỡ ranh giới với ORM (Hibernate / JPA):**
   - Nếu tồn tại Hard FK ở CSDL, lập trình viên rất dễ khai báo `@ManyToOne private UserEntity assignee;` trong `TaskEntity`.
   - Hậu quả: Tầng nghiệp vụ của module Board có thể truy cập trực tiếp `task.getAssignee().getPasswordHash()`, phá vỡ nguyên tắc đóng gói (Data Encapsulation) và bảo mật thông tin tài khoản.

---

### 1.3. Bảng So Sánh Chiến Lược Khóa Ngoại

| Tiêu chí | Soft Reference (UUID thuần) | Hard Foreign Key (`REFERENCES`) |
|---|---|---|
| **Bản chất** | **Dữ liệu thụ động (Passive Data)** | **Luật cưỡng chế toàn vẹn + Khóa dòng ngầm** |
| **Dung lượng lưu trữ** | 16 bytes (UUID) | 16 bytes (UUID) + 1 bản ghi `pg_constraint` |
| **Hiệu năng ghi (Write)** | Tối đa, ghi trực tiếp, không phụ thuộc bảng khác | Phải truy vấn index bảng cha + giữ `FOR KEY SHARE` |
| **Nguy cơ Deadlock** | Triệt tiêu (hoàn toàn độc lập giữa các giao dịch) | Tiềm ẩn cao khi có nhiều transaction đồng thời |
| **Tính khả thi Microservices**| Sẵn sàng 100% khi tách DB sang server riêng | Bất khả thi nếu không sửa lại schema và code |
| **Phạm vi áp dụng tại DevFlow**| **Inter-module (Giữa 2 module khác nhau)** | **Intra-module (Nội bộ cùng một module)** |
| **Cơ chế đảm bảo toàn vẹn**| **Public API + Domain Events (Eventual Consistency)**| **Động cơ RDBMS (ACID Constraints)** |

---

## 2. Sơ Đồ Thực Thể - Quan Hệ Toàn Hệ Thống (System ERD)

Toàn bộ hệ thống DevFlow bao gồm **35 bảng** (`V1`–`V24`) được phân bổ về 5 module nghiệp vụ (Auth: 10, Board: 10, Git & CI: 11, AI: 3, Notification: 1):

### 2.1. Sơ Đồ Ranh Giới Tổng Thể (High-Level Domain ERD)

Sơ đồ mô tả quyền sở hữu bảng của từng module, các khóa ngoại vật lý nội bộ và các kênh tham chiếu mềm (Soft Reference UUID) xuyên qua ranh giới dịch vụ:

```mermaid
graph TD
    subgraph AuthDomain["1. Auth Module (10 bảng)"]
        USERS["users"]
        WORKSPACES["workspaces"]
        MEMBERS["workspace_members"]
        VTOKENS["verification_tokens"]
        INVITES["workspace_invitations"]
        PATS["personal_access_tokens"]
        UIDS["user_identities"]
        UEMAILS["user_identity_emails"]
        OFLOWS["oauth_flows"]
        DEL_AUDIT["account_deletion_audit"]
    end

    subgraph BoardDomain["2. Board Module (10 bảng)"]
        BOARDS["boards"]
        COLUMNS["columns"]
        TASKS["tasks"]
        COMMENTS["task_comments"]
        TAGS["task_tags"]
        TAG_MAPS["task_tag_mappings"]
        BOARD_AUDIT["board_audit_events"]
        CLEANUP_JOBS["board_account_cleanup_jobs"]
        KEY_COUNTERS["board_task_key_counters"]
        GIT_RECEIPTS["board_git_event_receipts"]
    end

    subgraph GitCiDomain["3. Git & CI Module (12 bảng)"]
        REPOS["repositories"]
        COMMITS["git_commits"]
        PRS["pull_requests"]
        PIPELINES["ci_pipelines"]
        FAILURES["ci_failures"]
        WH_RECEIPTS["github_webhook_receipts"]
        COMMIT_LINKS["git_commit_task_links"]
        PR_LINKS["git_pull_request_task_links"]
        GIT_OUTBOX["git_domain_event_outbox"]
        CI_LOG_JOBS["ci_log_fetch_jobs"]
        CI_OUTBOX["ci_failure_event_outbox"]
        CI_RESOLUTIONS["ci_failure_resolutions"]
    end

    subgraph AiDomain["4. AI Engine (3 bảng)"]
        AI_CI["ai_ci_summaries"]
        AI_COMP["ai_task_completions"]
        AI_RISK["ai_deadline_risk_flags"]
    end

    subgraph NotifDomain["5. Notification Module (1 bảng)"]
        NOTIFS["notifications"]
    end

    %% Auth Internal Hard FKs
    WORKSPACES -->|"Hard FK: owner_id"| USERS
    MEMBERS -->|"Hard FK: workspace_id"| WORKSPACES
    MEMBERS -->|"Hard FK: user_id"| USERS
    VTOKENS -->|"Hard FK: user_id"| USERS
    INVITES -->|"Hard FK: workspace_id"| WORKSPACES
    PATS -->|"Hard FK: user_id"| USERS
    UIDS -->|"Hard FK: user_id"| USERS
    UEMAILS -->|"Hard FK: identity_id"| UIDS
    OFLOWS -->|"Hard FK: user_id"| USERS

    %% Board Internal Hard FKs
    COLUMNS -->|"Hard FK: board_id"| BOARDS
    TASKS -->|"Hard FK: column_id"| COLUMNS
    COMMENTS -->|"Hard FK: task_id"| TASKS
    TAGS -->|"Hard FK: board_id"| BOARDS
    TAG_MAPS -->|"Hard FK: task_id"| TASKS
    TAG_MAPS -->|"Hard FK: tag_id"| TAGS
    GIT_RECEIPTS -->|"Hard FK: task_id"| TASKS

    %% Git & CI Internal Hard FKs
    COMMITS -->|"Hard FK: repository_id"| REPOS
    PRS -->|"Hard FK: repository_id"| REPOS
    PIPELINES -->|"Hard FK: repository_id"| REPOS
    FAILURES -->|"Hard FK: pipeline_id"| PIPELINES
    WH_RECEIPTS -->|"Hard FK: repository_id"| REPOS
    COMMIT_LINKS -->|"Hard FK: commit_id"| COMMITS
    PR_LINKS -->|"Hard FK: pull_request_id"| PRS
    GIT_OUTBOX -->|"Hard FK: repository_id"| REPOS
    CI_LOG_JOBS -->|"Hard FK: pipeline_id, failure_id"| FAILURES
    CI_OUTBOX -->|"Hard FK: pipeline_id, failure_id"| FAILURES

    %% Cross-module References
    BOARDS -.->|"Soft Ref: workspace_id"| WORKSPACES
    TASKS -.->|"Soft Ref: assignee_id"| USERS
    COMMENTS -.->|"Soft Ref: author_id"| USERS
    REPOS -.->|"Soft Ref: workspace_id"| WORKSPACES
    COMMIT_LINKS -.->|"Soft Ref: task_id"| TASKS
    PR_LINKS -.->|"Soft Ref: task_id"| TASKS
    FAILURES -.->|"Soft Ref: related_task_id"| TASKS
    AI_CI -.->|"Soft Ref: workspace_id"| WORKSPACES
    AI_COMP -.->|"Soft Ref: task_id"| TASKS
    AI_RISK -.->|"Soft Ref: task_id"| TASKS
    NOTIFS -->|"FK CASCADE (V11): recipient_id"| USERS
    NOTIFS -.->|"Soft Ref: workspace_id"| WORKSPACES
```

---

### 2.2. Chi Tiết Thực Thể & Thuộc Tính (Detailed ERD)
Mã nguồn Mermaid chi tiết của 35 bảng với đầy đủ thuộc tính, kiểu dữ liệu PostgreSQL, các chỉ mục và quan hệ khóa ngoại nội bộ được lưu độc lập tại:
👉 **[docs/diagrams/database-erd.mmd](diagrams/database-erd.mmd)**

---

## 3. Data Dictionary Chi Tiết (Các Bảng Thuộc 5 Module)

### 3.1. Module 1: Auth & Identity (`auth`)

Quản lý danh tính người dùng, không gian làm việc (Workspace) và vai trò phân quyền.

#### Bảng `users`
Lưu trữ thông tin tài khoản và định danh cá nhân của người dùng.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính định danh tài khoản người dùng |
| `email` | `VARCHAR(255)` | UK, NOT NULL | Email đăng nhập duy nhất (`uq_users_email`) |
| `password_hash`| `VARCHAR(255)` | NULL | Mật khẩu băm (BCrypt định dạng `$2a$10$...`). NULL với tài khoản tạo qua GitHub cho tới khi chủ tài khoản đặt mật khẩu bằng quên mật khẩu; khi đó đăng nhập bằng mật khẩu trả lỗi chung *(V21, T-049)* |
| `full_name` | `VARCHAR(255)` | NOT NULL | Họ và tên hiển thị của kỹ sư |
| `avatar_url` | `VARCHAR(512)` | NULL | Đường dẫn ảnh đại diện (CDN hoặc gravatar) |
| `status` | `VARCHAR(32)` | NOT NULL, DEFAULT `'PENDING_VERIFICATION'` | Trạng thái tài khoản: `PENDING_VERIFICATION`, `ACTIVE` (`ck_users_status`). Chỉ `ACTIVE` mới đăng nhập được. *(V7, T-004A)* |
| `email_verified_at` | `TIMESTAMPTZ` | NULL | Thời điểm xác thực email *(V7, T-004A)* |
| `password_changed_at` | `TIMESTAMPTZ` | NULL | Lần đổi mật khẩu gần nhất (reset), chỉ để tham khảo *(V10, T-008)* |
| `token_version` | `INTEGER` | NOT NULL, DEFAULT `0`, CHECK `>= 0` | Nhúng vào mọi JWT access/refresh (claim `tv`); reset mật khẩu tăng giá trị này nên mọi token cũ bị từ chối, không phụ thuộc thời điểm phát hành (`ck_users_token_version`, *V10, T-008*) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo tài khoản |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật thông tin gần nhất |

- **Chỉ mục:** `idx_users_email` trên `(email)` (B-tree, phục vụ tra cứu đăng nhập tức thì); `idx_users_status_created_at` trên `(status, created_at)` (dọn tài khoản đăng ký bỏ dở).
- **Ghi chú migration:** các tài khoản tồn tại trước V7 được backfill thành `ACTIVE`.

---

#### Bảng `verification_tokens` *(V7, V10, V21)*
Token dùng một lần, có hạn, gửi qua email. Chỉ lưu digest SHA-256; token gốc chỉ nằm trong link email.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `user_id` | `UUID` | FK, NOT NULL | FK nội bộ tới `users(id)` ON DELETE CASCADE |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 dạng hex của token ngẫu nhiên 256-bit; với `OAUTH_HANDOFF` là SHA-256 của `code + "." + binding`, nên mã chỉ dùng được cùng cookie handoff của trình duyệt (`uq_verification_tokens_hash`) |
| `type` | `VARCHAR(32)` | NOT NULL | Mục đích: `EMAIL_VERIFICATION` (hạn 24h), `PASSWORD_RESET` (hạn 30 phút, *T-008*), `OAUTH_HANDOFF` (hạn 60 giây, mã dùng một lần để SPA đổi lấy JWT sau khi đăng nhập GitHub) hoặc `OAUTH_REAUTH` (hạn 5 phút, quyền xác thực lại bằng GitHub để xoá tài khoản) (*T-049*) (`ck_verification_tokens_type`). Phát token email mới sẽ vô hiệu các token chưa dùng cùng loại của user |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Hạn dùng (mặc định 24h) |
| `used_at` | `TIMESTAMPTZ` | NULL | Gán khi token được dùng hoặc bị thay bởi lần gửi lại; token đã gán bị từ chối |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm phát hành |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật gần nhất |

- **Chỉ mục:** `idx_verification_tokens_user_type` trên `(user_id, type)`; `idx_verification_tokens_expires_at` trên `(expires_at)`; `uq_verification_tokens_open_password_reset` UNIQUE một phần trên `(user_id) WHERE type = 'PASSWORD_RESET' AND used_at IS NULL` (mỗi user tối đa một link reset còn dùng được; khi phát còn khóa dòng user, *T-008*).
- **Lưu trữ:** job chạy hằng đêm xóa token hết hạn/đã dùng quá 7 ngày và tài khoản `PENDING_VERIFICATION` quá 7 ngày (token bị xóa theo cascade).

---

#### Bảng `workspaces`
Không gian làm việc cho một nhóm dự án hoặc phòng ban kỹ thuật.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính định danh workspace |
| `name` | `VARCHAR(255)` | NOT NULL | Tên không gian làm việc (ví dụ: "DevFlow Core Team") |
| `slug` | `VARCHAR(100)` | UK, NOT NULL | URL thân thiện duy nhất (`uq_workspaces_slug`, ví dụ: `devflow-core`) |
| `owner_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ trỏ tới `users(id)` ON DELETE RESTRICT |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm khởi tạo workspace |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm sửa đổi workspace |

- **Chỉ mục:**
  - `idx_workspaces_slug` trên `(slug)`.
  - `idx_workspaces_owner_id` trên `(owner_id)`.

---

#### Bảng `workspace_members`
Bảng liên kết quản lý thành viên và quyền hạn trong workspace.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bản ghi thành viên |
| `workspace_id`| `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `workspaces(id)` ON DELETE CASCADE |
| `user_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `users(id)` ON DELETE CASCADE |
| `role` | `VARCHAR(50)` | NOT NULL, DEFAULT `'MEMBER'` | Vai trò trong nhóm: `OWNER`, `ADMIN`, `MEMBER` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm gia nhập nhóm |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm thay đổi quyền hạn |

- **Ràng buộc:** `uq_workspace_member UNIQUE (workspace_id, user_id)`.
- **Chỉ mục:**
  - `idx_workspace_members_workspace` trên `(workspace_id)`.
  - `idx_workspace_members_user` trên `(user_id)`.
  - `idx_workspace_members_user_ws` trên `(workspace_id, user_id)` (kiểm tra quyền truy cập).

---

#### Bảng `workspace_invitations` *(V8, T-007)*
Lời mời tham gia workspace, dùng một lần và có hạn. Chỉ lưu SHA-256 của token; token gốc chỉ nằm trong link gửi qua email.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | ID lời mời |
| `workspace_id` | `UUID` | FK, NOT NULL | Tham chiếu `workspaces(id)` ON DELETE CASCADE |
| `email` | `VARCHAR(254)` | NOT NULL | Email người được mời, chữ thường (`ck_workspace_invitations_email_lower`) |
| `role` | `VARCHAR(16)` | NOT NULL, DEFAULT `'MEMBER'` | Vai trò khi chấp nhận: `ADMIN`, `MEMBER` (không bao giờ mời `OWNER`) |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 dạng hex của token ngẫu nhiên 256-bit |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `ACCEPTED`, `REVOKED`; hết hạn suy ra từ `expires_at` |
| `invited_by` | `UUID` | FK, NULL | Tham chiếu `users(id)` ON DELETE SET NULL |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm hết hạn (mặc định 7 ngày) |
| `accepted_at` / `accepted_by` | `TIMESTAMPTZ` / `UUID` | NULL | Ghi khi chấp nhận |
| `revoked_at` | `TIMESTAMPTZ` | NULL | Ghi khi thu hồi |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời gian tạo / cập nhật |

- **Chỉ mục:** `uq_workspace_invitations_open` UNIQUE một phần trên `(workspace_id, email) WHERE status = 'PENDING'` (mỗi email chỉ một lời mời đang mở); `idx_workspace_invitations_expires_at` trên `(expires_at)`.
- **Lưu giữ:** job dọn dẹp hằng đêm của auth xoá lời mời đã hết hạn hoặc bị thu hồi quá 7 ngày.

---

#### Bảng `personal_access_tokens` *(V9, T-038)*
Token cá nhân dài hạn, thu hồi được, cho coding agent (Cursor, Claude Code) dùng **chỉ** trên endpoint MCP (`/sse`, `/mcp/**`). Token gốc (`dfp_` + 12 hex khoá tra cứu + 43 ký tự bí mật) chỉ hiển thị một lần khi tạo; DB chỉ lưu SHA-256.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | ID token |
| `user_id` | `UUID` | FK, NOT NULL | Chủ sở hữu; tham chiếu `users(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(100)` | NOT NULL | Tên do người dùng đặt, đã làm sạch, 1-100 ký tự |
| `token_prefix` | `VARCHAR(16)` | UK, NOT NULL | Khoá tra cứu công khai `dfp_` + 12 hex; hiển thị trong danh sách |
| `token_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 dạng hex của toàn bộ token, so sánh constant-time |
| `expires_at` | `TIMESTAMPTZ` | NULL | Hạn dùng tuỳ chọn (1-365 ngày); NULL = không hết hạn |
| `last_used_at` | `TIMESTAMPTZ` | NULL | Lần dùng MCP gần nhất, ghi tối đa 5 phút/lần cho mỗi token |
| `revoked_at` | `TIMESTAMPTZ` | NULL | Ghi khi thu hồi; token bị từ chối ngay request kế tiếp |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời gian tạo / cập nhật |

- **Chỉ mục:** `idx_personal_access_tokens_user_live` một phần trên `(user_id) WHERE revoked_at IS NULL` (liệt kê theo chủ sở hữu, giới hạn 10 token còn hiệu lực mỗi user).
- **Lưu giữ:** job dọn dẹp hằng đêm của auth xoá token đã thu hồi hoặc hết hạn quá 30 ngày.

---

#### Bảng `user_identities` *(V21, T-049)*
Danh tính đăng nhập bên ngoài đã xác minh. Thiết kế chung cho nhiều provider, hiện chỉ nhận GitHub. Mỗi user có tối đa một danh tính cho mỗi provider và mỗi tài khoản provider thuộc tối đa một user. Không bao giờ lưu access token của GitHub.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `user_id` | `UUID` | FK, NOT NULL | Tham chiếu `users(id)` ON DELETE CASCADE |
| `provider` | `VARCHAR(16)` | NOT NULL | `GITHUB` (`ck_user_identities_provider`) |
| `provider_user_id` | `VARCHAR(64)` | NOT NULL | Id số của tài khoản GitHub (dạng chuỗi); không dùng login vì login có thể đổi |
| `provider_login` | `VARCHAR(64)` | NULL | Login GitHub gần nhất, hiển thị trong cài đặt tài khoản |
| `linked_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm liên kết hoặc tạo |
| `last_sign_in_at` | `TIMESTAMPTZ` | NULL | Lần khứ hồi GitHub gần nhất (đăng nhập, liên kết hoặc xác thực lại) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo / cập nhật |

- **Ràng buộc:** `uq_user_identities_provider_user UNIQUE (provider, provider_user_id)`; `uq_user_identities_user_provider UNIQUE (user_id, provider)`.
- Git & CI chỉ đọc qua `AuthApi.findUserIdByGitHubId` (gán người thực hiện cho sự kiện PR).

---

#### Bảng `user_identity_emails` *(V21, T-049)*
Các email đã xác minh mà GitHub trả về ở lần khứ hồi gần nhất (chữ thường), thay toàn bộ mỗi lần. Chỉ dùng để chấp nhận lời mời workspace gửi tới một trong các email này.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `identity_id` | `UUID` | PK, FK, NOT NULL | Tham chiếu `user_identities(id)` ON DELETE CASCADE |
| `email` | `VARCHAR(255)` | PK, NOT NULL | Email đã xác minh |

- **Ràng buộc / chỉ mục:** `pk_user_identity_emails PRIMARY KEY (identity_id, email)`. Mọi truy vấn đều đi từ identity của user nên không có chỉ mục riêng trên `email`.

---

#### Bảng `oauth_flows` *(V21, T-049)*
Các yêu cầu ủy quyền GitHub đang diễn ra. Dùng một lần và sống 10 phút. Chỉ lưu digest SHA-256 của `state` và của nonce trong cookie ràng buộc trình duyệt.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `state_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 của `state` ngẫu nhiên (`uq_oauth_flows_state_hash`) |
| `binding_hash` | `VARCHAR(64)` | NOT NULL | SHA-256 của giá trị cookie HttpOnly; callback phải gửi đúng cookie này (chống login CSRF). Với `LINK` hoặc `REAUTH` trên web, giá trị này còn chứa phiên và phiên bản token phải còn hiệu lực |
| `intent` | `VARCHAR(16)` | NOT NULL | `LOGIN`, `LINK`, `REAUTH` (`ck_oauth_flows_intent`) |
| `user_id` | `UUID` | FK, NULL | NULL đúng khi `LOGIN` (`ck_oauth_flows_user`); tham chiếu `users(id)` ON DELETE CASCADE |
| `code_verifier` | `VARCHAR(128)` | NOT NULL | PKCE verifier GitHub cần khi đổi code; bị ghi đè khi flow được dùng |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo + 10 phút |
| `consumed_at` | `TIMESTAMPTZ` | NULL | Callback gán nguyên tử; flow đã dùng không bao giờ được chấp nhận lại |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo / cập nhật |

- **Chỉ mục:** `idx_oauth_flows_expires_at` trên `(expires_at)`; partial `idx_oauth_flows_user_id` trên `(user_id) WHERE user_id IS NOT NULL` cho cascade từ `users`.
- **Lưu trữ:** job dọn dẹp auth hằng đêm xoá các flow đã hết hạn hoặc đã dùng.

---

#### Bảng `account_deletion_audit` *(V12, T-009)*
Ghi nhận một tài khoản đã bị xoá (quyền được xoá dữ liệu theo GDPR) mà không giữ danh tính: không email, không họ tên, không IP đầy đủ.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `user_id` | `UUID` | UK, NOT NULL | Id tài khoản đã xoá (`uq_account_deletion_audit_user`); cố ý không có FK vì dòng `users` không còn |
| `deleted_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm xoá |
| `client_ip_masked` | `VARCHAR(45)` | NULL | IP người gọi đã cắt còn IPv4 /24 hoặc IPv6 /48 (vd `203.0.113.0`); NULL nếu không phải IP |
| `workspaces_deleted` | `INT` | NOT NULL, DEFAULT `0` | Số workspace chỉ có mình user bị xoá cùng (`ck_account_deletion_audit_workspaces` >= 0) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo / cập nhật |

- **Luồng xoá:** `DELETE /api/v1/auth/me` kiểm tra lại mật khẩu (hoặc dùng quyền xác thực lại bằng GitHub với tài khoản không có mật khẩu, *T-049*), từ chối (409) khi user còn sở hữu workspace có thành viên khác, xoá các workspace chỉ có mình user, các lời mời gửi tới email của user và dòng `users` (membership, verification token, personal access token, danh tính GitHub và OAuth flow bị xoá theo cascade; `invited_by` / `accepted_by` của lời mời thành NULL), rồi publish `workspace.deleted` / `user.account_deleted` ngay trong transaction; Board ghi job dọn dữ liệu bền vững từ các event này (`board_account_cleanup_jobs`, ARCHITECTURE_VI.md mục 4).

---

### 3.2. Module 2: Board & Task Management (`board`)

Quản lý vòng đời công việc, bảng Kanban, các cột trạng thái, bình luận và nhãn phân loại.

#### Bảng `boards`
Bảng Kanban thuộc về một workspace.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bảng Kanban |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Module Auth) |
| `name` | `VARCHAR(255)` | NOT NULL | Tên bảng (ví dụ: "Sprint 1 — Core Features") |
| `description` | `TEXT` | NULL | Mô tả mục tiêu của bảng công việc |
| `is_archived` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | Cờ đánh dấu đã lưu trữ bảng |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo bảng |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm chỉnh sửa |

- **Chỉ mục:** `idx_boards_workspace` trên `(workspace_id)` (lấy danh sách bảng theo workspace).

---

#### Bảng `columns`
Các cột quy trình trạng thái công việc trên bảng Kanban.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính cột Kanban |
| `board_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `boards(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(100)` | NOT NULL | Tên cột (ví dụ: "To Do", "In Progress", "Done") |
| `position` | `INT` | NOT NULL | Thứ tự sắp xếp từ trái sang phải (bắt đầu từ 0) |
| `status_category`| `VARCHAR(50)`| NOT NULL | Nhóm trạng thái chuẩn: `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `DONE` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo cột |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm sửa đổi cột |

- **Chỉ mục:** `idx_columns_board_position` trên `(board_id, position)` (render thứ tự các cột).

---

#### Bảng `tasks`
Thẻ công việc (Task / Ticket) lưu thông tin nhiệm vụ của lập trình viên.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính định danh task |
| `column_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `columns(id)` ON DELETE CASCADE |
| `title` | `VARCHAR(255)` | NOT NULL | Tiêu đề công việc ngắn gọn, rõ ràng |
| `description` | `TEXT` | NULL | Mô tả chi tiết nội dung, hỗ trợ Markdown |
| `position` | `INT` | NOT NULL | Thứ tự thẻ trong cột (phục vụ kéo thả reorder) |
| `priority` | `VARCHAR(50)` | NOT NULL, DEFAULT `'MEDIUM'` | Mức độ ưu tiên: `LOW`, `MEDIUM`, `HIGH`, `URGENT` |
| `assignee_id` | `UUID` | NULL | **Soft Reference** trỏ tới `users.id` (Module Auth) |
| `due_date` | `TIMESTAMPTZ` | NULL | Hạn chót hoàn thành (deadline) |
| `version` | `BIGINT` | NOT NULL, DEFAULT `0` | Bộ đếm khóa lạc quan cho ETag (`If-Match`) của `PUT /api/v1/tasks/{taskId}` *(V5, T-017)* |
| `key_workspace_id` | `UUID` | NOT NULL | Không gian tên workspace bất biến cho khóa task; gán và bảo vệ bởi trigger `board_task_key` *(V15, T-022)* |
| `task_number` | `INT` | NOT NULL, CHECK `1..9999` | Số thứ tự tăng đơn điệu theo workspace, hiển thị `T-001`..`T-9999` (`ck_tasks_number`, `uq_tasks_workspace_number`, *V15*) |
| `last_manual_status_changed_at` | `TIMESTAMPTZ` | NULL | Mốc đổi cột thủ công; chặn sự kiện Git cũ ghi đè thao tác thủ công mới hơn *(V18, T-024)* |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo task |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật task |

- **Ràng buộc & Trigger:** `uq_tasks_workspace_number UNIQUE (key_workspace_id, task_number)`, `ck_tasks_number CHECK (task_number BETWEEN 1 AND 9999)`, trigger `board_task_key` (cấp phát nguyên tử `(key_workspace_id, task_number)` bất biến khi insert; `boards` và `columns` có trigger `board_key_parent` / `column_key_parent` chặn di chuyển xuyên workspace).
- **Chỉ mục:**
  - `idx_tasks_column_position` trên `(column_id, position)` (tối ưu hóa kéo thả Kanban DnD).
  - `idx_tasks_assignee` trên `(assignee_id)` (tìm nhanh các task được giao cho một cá nhân).
  - `idx_tasks_due_date` trên `(due_date)` (phục vụ AI quét phát hiện trễ hạn).

---

#### Bảng `task_comments`
Bình luận và trao đổi thảo luận dưới từng thẻ công việc.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bình luận |
| `task_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `tasks(id)` ON DELETE CASCADE |
| `author_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `users.id` (Module Auth) |
| `content` | `TEXT` | NOT NULL | Nội dung bình luận (hỗ trợ Markdown) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm gửi bình luận |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm chỉnh sửa bình luận |

- **Chỉ mục:** `idx_task_comments_task_created` trên `(task_id, created_at ASC)`.

---

#### Bảng `task_tags`
Danh mục các thẻ nhãn phân loại trong một bảng công việc.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính nhãn tag |
| `board_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `boards(id)` ON DELETE CASCADE |
| `name` | `VARCHAR(50)` | NOT NULL | Tên thẻ nhãn (ví dụ: `bug`, `feature`, `backend`) |
| `color` | `VARCHAR(20)` | NOT NULL | Mã màu hiển thị (ví dụ: `#EF4444`, `red`) |

- **Chỉ mục:** `idx_task_tags_board` trên `(board_id)`.

---

#### Bảng `task_tag_mappings`
Bảng trung gian thiết lập quan hệ Nhiều - Nhiều (N:M) giữa Task và Tag.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `task_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `tasks(id)` ON DELETE CASCADE |
| `tag_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `task_tags(id)` ON DELETE CASCADE |

- **Ràng buộc:** Khóa chính kết hợp `PRIMARY KEY (task_id, tag_id)`.
- **Chỉ mục:** `idx_tag_mappings_tag` trên `(tag_id)`.

---

#### Bảng `board_audit_events` *(V3, V4, V18)*
Nhật ký kiểm toán bền vững do `BoardAuditService` ghi nhận cho các thay đổi Board, Column và Task (bao gồm chuyển thẻ thủ công và tự động theo Git). Đồng thời phục vụ các endpoint lịch sử hoạt động phân trang (`T-052`).

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bản ghi kiểm toán |
| `actor_id` | `UUID` | NULL | **Soft Reference** trỏ tới `users.id` (Auth); bắt buộc khi `cause = 'MANUAL'`, NULL khi `cause = 'GIT'`; thay bằng `DeletedUser.ID` khi xóa tài khoản GDPR |
| `action` | `VARCHAR(32)` | NOT NULL | `CREATE`, `UPDATE`, `ARCHIVE`, `RESTORE`, `DELETE`, `REORDER`, `MOVE` (`ck_board_audit_action`) |
| `resource_type` | `VARCHAR(16)` | NOT NULL | `BOARD`, `COLUMN`, `TASK` (`ck_board_audit_resource_type`) |
| `resource_id` | `UUID` | NOT NULL | UUID của board, column hoặc task đích |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Auth) |
| `correlation_id` | `UUID` | NOT NULL | Correlation ID của request hoặc sự kiện (ẩn khỏi response API lịch sử công khai) |
| `client_ip` | `VARCHAR(45)` | NULL | Địa chỉ IP client cho kiểm toán bảo mật (ẩn khỏi response API lịch sử công khai) |
| `changed_fields` | `TEXT` | NOT NULL | Chuỗi JSON tóm tắt các trường/metadata đã thay đổi |
| `source_column_id` | `UUID` | NULL | UUID mềm cột nguồn; khác NULL khi và chỉ khi `action = 'MOVE' AND resource_type = 'TASK'` (`ck_board_audit_task_move_columns`) *(V4)* |
| `destination_column_id` | `UUID` | NULL | UUID mềm cột đích; khác NULL khi và chỉ khi `action = 'MOVE' AND resource_type = 'TASK'` (`ck_board_audit_task_move_columns`) *(V4)* |
| `cause` | `VARCHAR(16)` | NOT NULL, DEFAULT `'MANUAL'` | `MANUAL` hoặc `GIT` (`ck_board_audit_cause_actor`) *(V18)* |
| `source_event_id` | `UUID` | NULL | UUID sự kiện Git nguồn; bắt buộc khi `cause = 'GIT'`, NULL khi `cause = 'MANUAL'` *(V18)* |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo / cập nhật |

- **Ràng buộc:** `ck_board_audit_cause_actor` bảo đảm `(cause = 'MANUAL' AND actor_id IS NOT NULL AND source_event_id IS NULL) OR (cause = 'GIT' AND action = 'MOVE' AND resource_type = 'TASK' AND actor_id IS NULL AND source_event_id IS NOT NULL)`.
- **Chỉ mục:** `idx_board_audit_workspace_created` trên `(workspace_id, created_at DESC)`; `idx_board_audit_resource_created` trên `(resource_type, resource_id, created_at DESC)`.

---

#### Bảng `board_task_key_counters` *(V15, T-022)*
Bộ đếm tăng đơn điệu theo workspace cho khóa task đọc được (`T-001`..`T-9999`). Giữ tombstone không gian tên để số của task đã xóa không bao giờ bị cấp lại.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `workspace_id` | `UUID` | PK, NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Auth) |
| `last_number` | `INT` | NOT NULL, CHECK `1..9999` | Số task cao nhất đã cấp phát cho workspace |

---

#### Bảng `board_git_event_receipts` *(V18, T-024)*
Sổ receipt chống trùng lặp cho cơ chế tự động chuyển trạng thái task theo sự kiện Git. Ngăn phát lại ngay cả sau khi người dùng mở lại task thủ công và phát hiện xung đột payload cho cùng `event_id`.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `event_id` | `UUID` | PK, NOT NULL | UUID sự kiện ổn định từ `git_domain_event_outbox.id` |
| `task_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `tasks(id)` ON DELETE CASCADE |
| `repository_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `repositories.id` (GitCI) |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Auth) |
| `event_type` | `VARCHAR(32)` | NOT NULL | `git.commit_linked`, `git.pr_opened`, `git.pr_merged` |
| `fingerprint` | `VARCHAR(64)` | NOT NULL | Digest chuẩn hóa của payload để phát hiện xung đột |
| `outcome` | `VARCHAR(32)` | NOT NULL | `APPLIED`, `NOOP`, `STALE_MANUAL`, `ARCHIVED`, `SKIPPED_TARGET_MISSING`, `SKIPPED_TARGET_AMBIGUOUS`, `SKIPPED_TARGET_FULL` (chỉ ở split stack) |
| `received_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm phát sinh/nhận sự kiện |
| `processed_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm commit xử lý |

- **Chỉ mục:** `idx_board_git_receipt_task` trên `(task_id)`.

---

#### Bảng `board_account_cleanup_jobs` *(V12, T-009)*
Công việc dọn dữ liệu Board còn phải làm sau khi xoá tài khoản hoặc workspace. Board ghi dòng này từ listener `user.account_deleted` / `workspace.deleted` ngay trong transaction xoá của Auth, nên việc dọn commit hoặc rollback cùng việc xoá; Board xoá dòng trong chính transaction thực hiện việc dọn.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `kind` | `VARCHAR(16)` | NOT NULL | `USER` (bỏ giao task, ẩn danh comment/audit) hoặc `WORKSPACE` (xoá board và audit) (`ck_board_account_cleanup_jobs_kind`) |
| `subject_id` | `UUID` | NOT NULL | User hoặc workspace đã xoá (tham chiếu mềm); `uq_board_account_cleanup_jobs_subject UNIQUE (kind, subject_id)` |
| `lock_user_id` | `UUID` | NOT NULL | Tài khoản đã xoá mà việc dọn phải chờ các thao tác ghi Board đang chạy của nó (advisory lock theo user) |
| `attempts` | `INT` | NOT NULL, DEFAULT `0` | Số lần thất bại (`ck_board_account_cleanup_jobs_attempts` >= 0) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm lần thử lại kế tiếp (backoff 30 giây, nhân đôi, tối đa 1 giờ) |
| `last_error` | `VARCHAR(100)` | NULL | Kiểu exception của lần lỗi gần nhất (không lưu message) |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo / cập nhật |

- **Chỉ mục:** `idx_board_account_cleanup_jobs_due` trên `(next_attempt_at)`.
- **Xử lý:** chạy ngay sau khi Auth commit; nếu lỗi thì ghi lên dòng và thử lại mỗi phút cho các dòng đến hạn (`FOR UPDATE SKIP LOCKED`, an toàn khi nhiều instance) tới khi thành công. Metric `devflow.board.account_cleanup{kind,result}` và gauge `devflow.board.account_cleanup.pending`.

---

### 3.3. Module 3: Git & CI Integration (`gitci`)

**Schema đã triển khai (`V6`, `V13`, `V16`–`V19`, `V22`, `V24`):** 11 bảng thuộc sở hữu `gitci`. Các bảng lõi có UUID PK và `created_at`/`updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`. Writer cập nhật `updated_at`, không có trigger. Tên/định danh bắt buộc không được chỉ chứa dấu cách; SHA lowercase hex dài 40/64, không toàn số 0. UUID workspace/task là tham chiếu mềm, không chứng minh quyền truy cập.

Lưu trữ thông tin tích hợp kho mã nguồn VCS, nhật ký commit, yêu cầu kéo (Pull Request), và lịch sử kiểm thử tự động (CI Pipelines).

#### Bảng `repositories`
Kho mã nguồn từ GitHub hoặc GitLab được tích hợp vào hệ thống.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính repository |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Module Auth) |
| `provider` | `VARCHAR(50)` | NOT NULL | Nhà cung cấp VCS: `GITHUB`, `GITLAB` |
| `remote_repo_id`| `VARCHAR(100)`| NOT NULL | ID ổn định phía provider, không dùng tên/slug có thể đổi |
| `name` | `VARCHAR(255)` | NOT NULL | Tên đại diện hiển thị |
| `repository_url` | `VARCHAR(2048)` | NOT NULL | URL chuẩn của kho; ingestion kiểm host và không cho nhúng credential |
| `webhook_secret_ref`| `VARCHAR(255)`| NOT NULL | Tham chiếu opaque tới key trong cấu hình/secret manager, không lưu key HMAC plaintext |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm kết nối repo |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật |

- **Unique:** `uq_repositories_workspace_provider_remote(workspace_id, provider, remote_repo_id)`, prefix hỗ trợ truy vấn workspace nên không tạo index đơn trùng. Một remote repo được đăng ký ở hai workspace là hợp lệ; webhook routing phải xác thực đúng integration.

---

#### Bảng `git_commits`
Nhật ký các commit được đồng bộ từ Webhook.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bản ghi commit |
| `repository_id`| `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `sha` | `VARCHAR(64)` | NOT NULL | Unique theo repository, không unique toàn hệ thống |
| `message` | `TEXT` | NOT NULL | Cho phép rỗng; tối đa 65.536 byte UTF-8 |
| `author_name` | `VARCHAR(255)` | NULL | Cho phép thiếu/ẩn danh; không rỗng nếu được cung cấp |
| `author_email`| `VARCHAR(255)` | NULL | Metadata Git chưa xác thực; không rỗng nếu được cung cấp |
| `task_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` (Module Board); cột phản chiếu tương thích chỉ điền khi có đúng một liên kết (`git_commit_task_links` là nguồn chính, *V16*) |
| `committed_at`| `TIMESTAMPTZ` | NOT NULL | Thời điểm commit được tạo trên máy tính lập trình viên |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm hệ thống nhận webhook |

`updated_at` theo quy ước chung. `uq_git_commits_repo_sha UNIQUE(repository_id, sha)` cho phép cùng commit xuất hiện ở nhiều fork/workspace.

- **Chỉ mục:**
  - Tra cứu repository dùng prefix của unique repo + SHA.
  - `idx_git_commits_task_id` trên `(task_id)` (truy vấn danh sách commit liên quan tới 1 task).

---

#### Bảng `pull_requests`
Theo dõi các yêu cầu kéo mã nguồn (PR) trên Git.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bản ghi PR |
| `repository_id`| `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `pr_number` | `INT` | NOT NULL, CHECK > 0 | Số định danh PR trên GitHub/GitLab (ví dụ: `#42`) |
| `title` | `VARCHAR(255)` | NOT NULL | Tiêu đề PR |
| `source_branch`| `VARCHAR(255)` | NOT NULL | Nhánh nguồn (ví dụ: `feature/T-002-entities`) |
| `target_branch`| `VARCHAR(255)` | NOT NULL | Nhánh đích (ví dụ: `main`, `develop`) |
| `head_sha` | `VARCHAR(64)` | NULL | Mã SHA-1 (40 ký tự) hoặc SHA-256 (64 ký tự) lowercase đã xác thực của commit đầu PR (`ck_pull_requests_head_sha`, *V24, T-026*) |
| `head_sha_updated_at` | `TIMESTAMPTZ` | NULL | Thời điểm phía provider khi `head_sha` được ghi nhận hoặc cập nhật tiến lên; không đổi khi chỉ sửa metadata PR (*V24, T-026*) |
| `status` | `VARCHAR(50)` | NOT NULL | Trạng thái: `OPEN`, `MERGED`, `CLOSED` |
| `task_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` (Module Board); cột phản chiếu tương thích chỉ điền khi có đúng một liên kết (`git_pull_request_task_links` là nguồn chính, *V16*) |
| `source_fingerprint` | `VARCHAR(64)` | NULL | Digest đầu vào tiêu đề/nhánh PR cho việc phân giải liên kết task idempotent (*V16*) |
| `pr_url` | `VARCHAR(512)` | NOT NULL | Đường dẫn web trực tiếp tới PR |
| `provider_updated_at` | `TIMESTAMPTZ` | NULL | Thời điểm phiên bản nguồn để ingestion chống cập nhật cũ |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm mở PR |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật trạng thái PR |

- **Ràng buộc:** `uq_pr_repo_number UNIQUE (repository_id, pr_number)`, `ck_pull_requests_head_sha`.
- **Chỉ mục:**
  - `idx_pull_requests_task_id` trên `(task_id)`.
  - `idx_pull_requests_repo_status` trên `(repository_id, status)`.
  - `idx_pull_requests_repo_head_sha` chỉ mục một phần trên `(repository_id, head_sha) WHERE head_sha IS NOT NULL` *(V24)*.

---

#### Bảng `ci_pipelines`
Lịch sử các lần chạy kiểm thử và build tự động của CI/CD.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính định danh đợt chạy pipeline |
| `repository_id`| `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `pipeline_id` | `VARCHAR(100)` | NOT NULL | ID đợt chạy phía máy chủ CI (ví dụ GitHub Run ID) |
| `run_attempt` | `INT` | NOT NULL, DEFAULT 1, CHECK > 0 | Một hàng cho một attempt, unique cùng repository và external run ID |
| `commit_sha` | `VARCHAR(64)` | NOT NULL | Mã commit được đem đi build |
| `branch` | `VARCHAR(255)` | NULL | Nhánh git kích hoạt build; cho phép NULL từ V19 (`ck_ci_pipelines_branch` chặn chuỗi trắng) |
| `workflow_id` | `BIGINT` | NULL | Workflow GitHub của lần chạy (V83). Lần chạy cũ là NULL nên không bao giờ được tính là đã sửa |
| `status` | `VARCHAR(50)` | NOT NULL | `PENDING`, `RUNNING`, `SUCCESS`, `FAILED`, `CANCELLED`, `SKIPPED`, `TIMED_OUT`, `ACTION_REQUIRED`, `NEUTRAL`, `STALE`, `UNKNOWN` |
| `provider_status`, `provider_conclusion` | Mỗi cột `VARCHAR(50)` | NULL | Giá trị trạng thái/kết luận gốc của provider |
| `failure_event_enqueued` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | Cờ bảo đảm mỗi attempt chỉ tạo tối đa một dòng outbox lỗi CI *(V19, T-025)* |
| `started_at` | `TIMESTAMPTZ` | NULL | Thời điểm bắt đầu chạy kiểm thử |
| `finished_at` | `TIMESTAMPTZ` | NULL | Thời điểm kết thúc chạy kiểm thử |
| `provider_updated_at` | `TIMESTAMPTZ` | NULL | Thời điểm phiên bản nguồn |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm ghi nhận bản ghi |

- **Chỉ mục:**
  - `idx_ci_pipelines_repo_status` trên `(repository_id, status)`.
  - `idx_ci_pipelines_repo_commit` trên `(repository_id, commit_sha)`.

`updated_at` theo quy ước chung. `uq_ci_pipelines_repo_run_attempt UNIQUE(repository_id, pipeline_id, run_attempt)` giữ lịch sử chạy lại. Khi đủ hai mốc thời gian thì finished_at >= started_at. Không FK từ commit_sha tới commit row vì webhook CI có thể đến trước push; lookup SHA luôn kèm repository.

---

#### Bảng `ci_failures`
Chi tiết các lỗi gãy build của pipeline cần AI phân tích và khắc phục.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính định danh bản ghi lỗi |
| `pipeline_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `ci_pipelines(id)` ON DELETE CASCADE |
| `failure_key` | `VARCHAR(200)` | NOT NULL | Key ổn định theo attempt, ví dụ `job:<provider-job-id>` hoặc `run`, không lấy tên hiển thị làm key |
| `stage_name` | `VARCHAR(100)` | NOT NULL | Tên công đoạn bị lỗi (ví dụ: `unit-test`, `lint`) |
| `job_name` | `VARCHAR(100)` | NOT NULL | Tên công việc cụ thể bị gãy |
| `error_summary`| `TEXT` | NULL | Tối đa 8.192 byte |
| `raw_log_snippet`| `TEXT` | NULL | Tối đa 16.384 byte; ingestion che secret trước khi ghi |
| `raw_log_reference` | `VARCHAR(2048)` | NULL | Tham chiếu log opaque, không lưu signed URL hết hạn dài hạn |
| `ai_summary` | `TEXT` | NULL | Tối đa 16.384 byte; projection do GitCI cập nhật qua event, AI không UPDATE bảng chéo module |
| `related_task_id`| `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` (Module Board) |
| `log_status` | `VARCHAR(24)` | NOT NULL, DEFAULT `'LEGACY'` | Vòng đời tải log: `LEGACY`, `PENDING`, `FETCHING`, `READY`, `RETRY_WAIT`, `FAILED`, `PERMISSION_DENIED`, `UNAVAILABLE`, `EXPIRED` (`ck_ci_log_status`, *V19*) |
| `log_error_code` | `VARCHAR(48)` | NULL | Mã lỗi viết hoa khi tải log thất bại (`ck_ci_log_error_code`, *V19*) |
| `log_ready_at` / `log_expires_at` | `TIMESTAMPTZ` | NULL | Thời điểm đoạn log đã che bí mật sẵn sàng và hết hạn (`log_expires_at > log_ready_at` khi `READY`, *V19*) |
| `log_truncated` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | `true` khi log gốc vượt ngưỡng trích đoạn tối đa *(V19)* |
| `log_bytes` | `INTEGER` | NULL | Số byte UTF-8 chính xác của `raw_log_snippet` khi `READY` *(V19)* |
| `log_digest` | `VARCHAR(64)` | NULL | SHA-256 hex của đoạn log đã lọc khi `READY` *(V19)* |
| `log_event_id` | `UUID` | UK, NULL | UUID sự kiện ổn định gắn đoạn log `READY` với provenance của `ci.failure_detected` *(V19)* |
| `evidence` | `TEXT` | NULL | JSON, tối đa 16.384 byte: lỗi, test hỏng và vị trí của chúng, lấy từ toàn bộ log đã che bí mật. Chỉ ghi khi `DEVFLOW_GITCI_EVIDENCE_ENABLED=true`, bị xóa khi log hết hạn *(V95)* |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm ghi nhận |

- **Ràng buộc & Chỉ mục:**
  - `uq_ci_failures_pipeline_key UNIQUE(pipeline_id, failure_key)` và `uq_ci_failure_attempt_id UNIQUE(pipeline_id, id)` *(V19)*.
  - `ck_ci_log_ready` bảo đảm đủ snippet/reference/digest/hạn dùng khi `log_status = 'READY'`.
  - `idx_ci_failures_related_task` trên `(related_task_id)`.
  - `idx_ci_log_expiry` chỉ mục một phần trên `(log_expires_at, id) WHERE log_status = 'READY'` *(V19)*.

---

#### Bảng `github_webhook_receipts` *(V13, T-021)*
Sổ receipt chỉ lưu metadata để chống trùng lặp các lượt gửi webhook GitHub đã xác thực. Không bao giờ lưu payload, chữ ký hay bí mật.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính receipt |
| `repository_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `delivery_id` | `VARCHAR(128)` | NOT NULL | Header `X-GitHub-Delivery` (`uq_github_receipt_delivery` cùng `repository_id`) |
| `payload_sha256` | `VARCHAR(64)` | NOT NULL | SHA-256 hex của body gốc (`uq_github_receipt_payload` cùng `repository_id`) |
| `event_name` | `VARCHAR(64)` | NOT NULL | Tên sự kiện GitHub chuẩn hóa (`push`, `pull_request`, `workflow_run`...) |
| `status` | `VARCHAR(16)` | NOT NULL | `PROCESSING` (`completed_at IS NULL`) hoặc `COMPLETED` (`completed_at IS NOT NULL`) (`ck_github_receipt_status`) |
| `completed_at` | `TIMESTAMPTZ` | NULL | Thời điểm hoàn tất xử lý |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo / cập nhật |

- **Chỉ mục:** `idx_github_receipt_created_at` trên `(created_at)`.

---

#### Bảng `git_commit_task_links` *(V16, T-022)*
Bảng liên kết N:M chính thức giữa Git commit và Board task.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `commit_id` | `UUID` | PK (1/2), FK, NOT NULL | Khóa ngoại nội bộ `git_commits(id)` ON DELETE CASCADE |
| `task_id` | `UUID` | PK (2/2), NOT NULL | **Soft Reference** trỏ tới `tasks.id` (Board) |
| `source_kind` | `VARCHAR(16)` | NOT NULL | Nguồn phát hiện: `MESSAGE`, `BRANCH`, `LEGACY` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo liên kết |

- **Chỉ mục:** `idx_git_commit_links_task` trên `(task_id)`.

---

#### Bảng `git_pull_request_task_links` *(V16, T-022)*
Bảng liên kết N:M chính thức giữa Pull Request và Board task.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `pull_request_id` | `UUID` | PK (1/2), FK, NOT NULL | Khóa ngoại nội bộ `pull_requests(id)` ON DELETE CASCADE |
| `task_id` | `UUID` | PK (2/2), NOT NULL | **Soft Reference** trỏ tới `tasks.id` (Board) |
| `source_kind` | `VARCHAR(16)` | NOT NULL | Nguồn phát hiện: `TITLE`, `BRANCH`, `LEGACY` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo liên kết |

- **Chỉ mục:** `idx_git_pr_links_task` trên `(task_id)`.

---

#### Bảng `git_domain_event_outbox` *(V17, V18, V22)*
Transactional outbox bảo đảm phát sự kiện bền vững at-least-once cho `git.commit_linked`, `git.pr_opened` và `git.pr_merged`.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL | `eventId` ổn định phát lên event bus |
| `repository_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** snapshot workspace tại thời điểm ghi *(V18)* |
| `task_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `tasks.id` (Board) |
| `event_type` | `VARCHAR(32)` | NOT NULL | `git.commit_linked`, `git.pr_opened`, `git.pr_merged` |
| `git_object_key` | `VARCHAR(64)` | NOT NULL | Commit SHA hoặc khóa PR (`uq_git_domain_event UNIQUE (repository_id, event_type, git_object_key, task_id)`) |
| `repo` | `VARCHAR(512)` | NOT NULL | Định danh chuẩn `owner/name` |
| `pr_url` | `VARCHAR(1024)` | NULL | Bắt buộc cho PR event; NULL với `git.commit_linked` |
| `author` | `VARCHAR(39)` | NULL | Username GitHub hợp lệ cho commit event; NULL với PR event |
| `actor_github_id` | `BIGINT` | NULL | `sender.id` của webhook (chỉ `User`) cho PR event; phân giải qua `AuthApi` lúc publish, không lộ ra ngoài *(V22, T-049)* |
| `occurred_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm sự kiện từ provider |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Số lần thử phát (`>= 0`) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm kế tiếp được phép claim |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Rào chắn lease worker; khác NULL khi và chỉ khi `status = 'PROCESSING'` |
| `created_at` / `published_at` | `TIMESTAMPTZ` | `created_at` NOT NULL | `published_at` khác NULL khi và chỉ khi `status = 'PUBLISHED'` |

- **Chỉ mục:** partial index `ix_git_outbox_pending`, `ix_git_outbox_lease`, `ix_git_outbox_published`, `ix_git_outbox_claim_token` *(V18)* và `ix_git_outbox_task` trên `(task_id)`.

---

#### Bảng `ci_log_fetch_jobs` *(V19, T-025)*
Hàng đợi job nền tải và che bí mật log lỗi GitHub Actions ngoài transaction DB của webhook.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `pipeline_id` | `UUID` | PK, FK, NOT NULL | Khóa ngoại ghép `(pipeline_id, failure_id)` tới `ci_failures(pipeline_id, id)` ON DELETE CASCADE |
| `failure_id` | `UUID` | FK, NOT NULL | Ghép cùng `pipeline_id` tham chiếu `ci_failures` |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `DONE`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Số lần thử (`0..8`) |
| `not_found_attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Số lần thử gặp 404 giới hạn (`0..3`) khi log chưa sẵn sàng |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm kế tiếp được phép chạy |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Lease worker; khác NULL khi và chỉ khi `status = 'PROCESSING'` |
| `error_code` | `VARCHAR(48)` | NULL | Mã lỗi gần nhất (`^[A-Z0-9_]+$`) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm đưa vào hàng đợi |

- **Chỉ mục:** partial index `idx_ci_log_fetch_pending`, `idx_ci_log_fetch_leases`, `idx_ci_log_fetch_active`.

---

#### Bảng `ci_failure_event_outbox` *(V19, T-025)*
Transactional outbox commit nguyên tử cùng đoạn log CI `READY` để phát `ci.failure_detected` at-least-once tới module AI.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | `eventId` ổn định cho `ci.failure_detected` |
| `pipeline_id` | `UUID` | UK, FK, NOT NULL | Khóa ngoại ghép `(pipeline_id, failure_id)` tới `ci_failures(pipeline_id, id)` ON DELETE CASCADE |
| `failure_id` | `UUID` | FK, NOT NULL | `ci_failures.id` đích |
| `repository_id` | `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `repositories(id)` ON DELETE CASCADE |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Auth) |
| `provider_run_id` | `VARCHAR(100)` | NOT NULL | ID lượt chạy số nguyên phía provider (`^[1-9][0-9]*$`) |
| `run_attempt` | `INTEGER` | NOT NULL, CHECK `> 0` | Số thứ tự lần chạy lại phía provider |
| `repo` | `VARCHAR(255)` | NOT NULL | Kho mã nguồn `owner/name` |
| `commit_sha` | `VARCHAR(64)` | NOT NULL | SHA 40/64 hex lowercase đã xác thực |
| `occurred_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm xảy ra lỗi |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | `PENDING`, `PROCESSING`, `PUBLISHED`, `FAILED` |
| `attempts` | `INTEGER` | NOT NULL, DEFAULT `0` | Số lần thử (`0..8`) |
| `next_attempt_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm kế tiếp được phép claim |
| `claim_token` / `lease_until` | `UUID` / `TIMESTAMPTZ` | NULL | Lease worker; khác NULL khi và chỉ khi `status = 'PROCESSING'` |
| `published_at` / `created_at` | `TIMESTAMPTZ` | `created_at` NOT NULL | `published_at` khác NULL khi và chỉ khi `status = 'PUBLISHED'` |

- **Chỉ mục:** partial index `idx_ci_event_pending`, `idx_ci_event_leases`, `idx_ci_event_published`, `idx_ci_event_active`.

---

#### Bảng `ci_failure_resolutions` *(V79, V80 ở bản tách dịch vụ)*
Cách team đã sửa một lỗi CI. Từ V83 không cần duyệt, mỗi kho mã và nhóm lỗi có một cách sửa hiện hành. Tắt cho tới khi đặt
`DEVFLOW_GITCI_RESOLUTIONS_ENABLED=true`. Nhóm lỗi, kho mã, workspace và công việc được join qua lỗi.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `failure_id` | `UUID` | PK, FK, NOT NULL | Khóa ngoại nội bộ tới `ci_failures(id)` ON DELETE CASCADE |
| `summary` | `VARCHAR(1000)` | NOT NULL, không rỗng | Nội dung sau khi che dữ liệu nhạy cảm theo quy tắc của log CI |
| `sign` / `cause` / `reference` | `VARCHAR(200)` / `(500)` / `(200)` | NULL | Dấu hiệu nhận biết, nguyên nhân và commit hoặc pull request (V83) |
| `verified_at` | `TIMESTAMPTZ` | NULL | Có giá trị khi CI đã xanh lúc lưu (V83) |
| `status` | `VARCHAR(16)` | NOT NULL, DEFAULT `'PENDING'` | Không còn được đọc từ V83, giống `approved_by` và `approved_at` |
| `confirmed_by` | `UUID` | NULL | **Soft Reference** trỏ tới `users.id` (Auth). Đặt NULL khi tài khoản bị xoá |
| `confirmed_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm của nội dung hiện tại |
| `approved_by` | `UUID` | NULL | **Soft Reference** trỏ tới `users.id` (Auth). Đặt NULL khi tài khoản bị xoá |
| `approved_at` | `TIMESTAMPTZ` | NULL | Khác NULL khi và chỉ khi `status = 'APPROVED'` |
| `version` | `SERIAL` | NOT NULL | Mỗi lần ghi lấy số tiếp theo của một sequence, nên một số không bao giờ chỉ hai nội dung khác nhau, kể cả sau khi xoá |

---

#### Bảng `ci_fix_prompt_dismissals` *(V83, V84 ở bản tách dịch vụ)*
Sau khi CI xanh lại, hệ thống hỏi team một lần có lưu cách sửa không. Có dòng nghĩa là đã trả lời. Không lưu người dùng.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & ràng buộc |
|---|---|---|---|
| `failure_id` | `UUID` | PK, FK, NOT NULL | `ci_failures(id)` ON DELETE CASCADE |
| `dismissed_at` | `TIMESTAMPTZ` | NOT NULL | Lúc trả lời |

---

### 3.4. Module 4: AI Engine (`ai`)

Quản lý bản tóm tắt lỗi CI, dữ liệu tốc độ hoàn thành và cờ cảnh báo rủi ro deadline.

> **Ghi chú phạm vi:** Lưu trữ lịch sử hội thoại chat theo từng người dùng được chuyển sang **Future / Phase 2 (chưa triển khai trong MVP)**. Hỏi đáp AI hiện hoạt động phi trạng thái qua STOMP `/app/chat` → `/user/queue/chat` và REST `/api/v1/ai/project-query`.

#### Bảng `board_plan_receipts` *(V93, V94 ở `service-board`)*
Mỗi dòng là một bản kế hoạch đã duyệt và đã tạo thẻ, để gửi lại cùng bản đó không tạo thẻ trùng.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `board_id` | `UUID` | PK (1/3), FK `boards(id)` ON DELETE CASCADE | Board nhận thẻ |
| `actor_id` | `UUID` | PK (2/3), NOT NULL | **Tham chiếu mềm** tới `users.id` (Auth); xoá cùng tài khoản |
| `plan_id` | `UUID` | PK (3/3), NOT NULL | Mã do trình duyệt chọn cho một bản đã duyệt |
| `fingerprint` | `VARCHAR(64)` | NOT NULL | SHA-256 của nội dung; cùng mã nhưng khác nội dung thì trả `409` |
| `task_ids` | `UUID[]` | NOT NULL | Các thẻ đã tạo |
| `created_at` | `TIMESTAMPTZ` | NOT NULL | Dòng cũ hơn 24 giờ bị job dọn mỗi giờ xoá |

#### Bảng `ai_ci_summaries` *(V14, V20 — T-031, T-035)*
Lưu trữ bản tóm tắt log lỗi CI phục vụ idempotency và tra cứu theo workspace qua MCP tool `lookupCiFailure`.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính bản tóm tắt |
| `pipeline_id` | `VARCHAR(255)` | UK, NOT NULL | ID lượt chạy pipeline nội bộ từ GitCI (`UNIQUE`) |
| `repo` | `VARCHAR(255)` | NULL | Kho mã nguồn `owner/name` |
| `commit_sha` | `VARCHAR(64)` | NULL | Mã commit tương ứng |
| `summary_markdown` | `TEXT` | NOT NULL | Nội dung tóm tắt nguyên nhân lỗi dạng Markdown |
| `source` | `VARCHAR(20)` | NOT NULL, DEFAULT `'LLM'` | Nguồn sinh tóm tắt: `LLM` hoặc `FALLBACK` (`ck_ai_ci_summaries_source`) |
| `workspace_id` | `UUID` | NULL | **Tham chiếu mềm** tới `workspaces.id` (Auth); bắt buộc để phục vụ MCP *(V20)* |
| `provider_run_id` | `VARCHAR(255)` | NULL | ID lượt chạy phía provider CI (vd GitHub Actions run ID) *(V20)* |
| `run_attempt` | `INT` | NULL | Số thứ tự lần chạy lại phía provider CI *(V20)* |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo / cập nhật |

- **Chỉ mục:** `UNIQUE(pipeline_id)`; `idx_ai_ci_summaries_workspace_run` trên `(workspace_id, provider_run_id, run_attempt DESC, created_at DESC)` *(V20)*.

---

#### Bảng `ai_task_completions` *(V23, T-037)*
Tốc độ hoàn thành của từng workspace: một dòng cho mỗi task đang ở cột DONE, theo các sự kiện `task.status_changed` đã commit. Chuyển vào DONE thì chèn dòng hoặc đẩy `completed_at` về sau (không bao giờ lùi lại); chuyển ra khỏi DONE thì xoá dòng. Cả hai đều kiểm tra lại trạng thái hiện tại trên Board trước, nên các handler chạy xong lệch thứ tự không để lại dòng sai.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `task_id` | `UUID` | PK, NOT NULL | **Tham chiếu mềm** tới `tasks.id` (Board) |
| `workspace_id` | `UUID` | NOT NULL | **Tham chiếu mềm** tới `workspaces.id` (Auth) |
| `completed_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm task vào DONE (thời gian của sự kiện) |

- **Chỉ mục:** `idx_ai_task_completions_workspace_completed` trên `(workspace_id, completed_at)` (đếm tốc độ trong 14 ngày gần nhất).
- **Lưu giữ:** dòng cũ hơn 30 ngày bị purge hằng ngày. Dòng bị xoá cùng task (`task.references_removed`) và workspace (`workspace.deleted`), đều trong transaction xoá.

---

#### Bảng `ai_deadline_risk_flags` *(V23, T-037)*
Chống trùng `risk.deadline_flagged`: mức độ cao nhất đã publish cho một task, hạn chót và người được giao. Lượt quét chạy `INSERT … ON CONFLICT (task_id, due_date, assignee_id) DO UPDATE … WHERE severity_rank < EXCLUDED.severity_rank` và chỉ publish khi có dòng được chèn hoặc nâng mức, nên các lượt quét đồng thời publish tối đa một lần và mức độ không bao giờ hạ xuống.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `task_id` | `UUID` | PK (1/3), NOT NULL | **Tham chiếu mềm** tới `tasks.id` (Board) |
| `due_date` | `TIMESTAMPTZ` | PK (2/3), NOT NULL | Hạn chót lúc gắn cờ; hạn chót mới được đánh giá lại từ đầu |
| `assignee_id` | `UUID` | PK (3/3), NOT NULL | **Tham chiếu mềm** tới `users.id` (Auth): người được giao lúc gắn cờ; task được giao lại sẽ báo cho người mới |
| `workspace_id` | `UUID` | NOT NULL | **Tham chiếu mềm** tới `workspaces.id` (Auth) |
| `severity` | `VARCHAR(10)` | NOT NULL | `LOW`, `MEDIUM` hoặc `HIGH` |
| `severity_rank` | `SMALLINT` | NOT NULL | 1, 2 hoặc 3; phải khớp `severity` (`ck_ai_deadline_risk_flags_severity`) |
| `flagged_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm publish mức độ hiện tại |

- **Chỉ mục:** `idx_ai_deadline_risk_flags_workspace` trên `(workspace_id)` (dọn dữ liệu khi xoá workspace).
- Dòng bị xoá cùng task (`task.references_removed`) và workspace (`workspace.deleted`), đều trong transaction xoá.
- **Lưu giữ:** purge hằng ngày xoá cờ có `due_date` cũ hơn cửa sổ quá hạn của lượt quét (3 ngày) cộng một ngày dự phòng; lượt quét không đọc lại các task đó, còn khoảng dự phòng giữ lại cờ mà một lượt quét đang chạy có thể vẫn đánh giá. Việc này cũng dọn các dòng còn sót do đổi hạn chót, giao lại task (kể cả id của tài khoản đã xoá sau đó) hoặc do lượt quét chạy đua với thao tác xoá.

---

#### Bảng `ai_task_summaries` *(V91, V92 ở `service-ai`)*
Một bản tóm tắt AI dùng chung cho mỗi task và ngôn ngữ. `input_hash` cho biết bản đó tạo từ nội dung nào, nên task đổi thì bản tóm tắt được báo là cũ.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `task_id` | `UUID` | PK (1/2), NOT NULL | **Tham chiếu mềm** tới `tasks.id` (Board) |
| `language` | `VARCHAR(2)` | PK (2/2), NOT NULL | `vi` hoặc `en` |
| `workspace_id` | `UUID` | NOT NULL | **Tham chiếu mềm** tới `workspaces.id` (Auth) |
| `input_hash`, `content`, `created_at` | `VARCHAR(64)`, `TEXT`, `TIMESTAMPTZ` | Cùng NULL hoặc cùng có giá trị | Dấu vết đầu vào, nội dung và thời điểm tạo |
| `claim_id`, `claimed_until` | `UUID`, `TIMESTAMPTZ` | Cùng NULL hoặc cùng có giá trị | Lượt đang gọi mô hình; tự hết hạn khi tiến trình hỏng |

- **Chỉ mục:** `idx_ai_task_summaries_workspace` trên `(workspace_id)`.
- Dòng bị xoá cùng task và workspace.

#### Bảng `ai_answer_outcomes` *(V81 ở `app`, V82 ở `service-ai`)*
Kết quả của một gợi ý sửa lỗi hoặc checklist AI. Chỉ ghi khi `devflow.ai.outcomes.enabled` là true (mặc định tắt). Bảng không giữ prompt, câu trả lời, công việc, lỗi CI hay người dùng.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL | `answerId` ngẫu nhiên, chỉ đưa cho người đã hỏi |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** tới `workspaces.id` (Auth) |
| `feature` | `VARCHAR(32)` | NOT NULL | `suggested_fix` hoặc `ai_checklist` |
| `model` | `VARCHAR(255)` | NOT NULL | Tên model đã trả lời |
| `outcome` | `VARCHAR(16)` | NOT NULL, DEFAULT `'SHOWN'` | `SHOWN`, sau đó là lần báo mới nhất: `ACCEPTED`, `CHANGED` hoặc `REJECTED` |
| `shown_at` | `TIMESTAMPTZ` | NOT NULL | Lúc đưa câu trả lời |
| `reported_at` | `TIMESTAMPTZ` | NULL | Có giá trị khi và chỉ khi outcome khác `SHOWN` (`ck_ai_answer_outcomes_reported`) |

- **Chỉ mục:** `idx_ai_answer_outcomes_shown` trên `(shown_at)` (dọn hằng ngày).
- **Lưu giữ:** 90 ngày, kể cả khi đã tắt ghi. Các dòng bị xoá cùng workspace.
- Đây là điều một người đã báo, không phải bằng chứng rằng bản sửa có tác dụng.

---

#### Bảng `ai_ci_analyses` *(V85, V86 ở `service-ai`)*
Mỗi lần chạy CI lỗi có một bản phân tích dùng chung cho workspace. Các lần chạy cùng nhóm lỗi dùng lại nội dung của bản đầu.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & ràng buộc |
|---|---|---|---|
| `pipeline_id` | `UUID` | PK | **Soft Reference** tới `ci_pipelines.id` (GitCI) |
| `workspace_id` | `UUID` | NOT NULL | **Soft Reference** tới `workspaces.id` (Auth) |
| `failure_id` / `group_id` | `UUID` | NULL | **Soft Reference** tới GitCI |
| `state` / `reason` | `VARCHAR(16)` / `VARCHAR(32)` | `state` NOT NULL | `WAITING`, `RUNNING`, `READY`, `TEAM_FIX`, `SKIPPED`, `FAILED`. `reason` cho biết vì sao bỏ qua |
| `source_pipeline_id` | `UUID` | FK, NULL | Dòng giữ nội dung của nhóm |
| `content` / `model` | `TEXT` / `VARCHAR(255)` | NULL | Bản phân tích dạng JSON và model đã viết. Khi bật `DEVFLOW_AI_CI_LEVELS_ENABLED`, JSON có thêm mức (`FIX`, `LOCATE`, `HANDOFF`), vị trí và giả thuyết. Model `rules` nghĩa là không gọi AI |
| `last_attempt_failed` / `attempts` | `BOOLEAN` / `INTEGER` | NOT NULL | Kết quả và số lần thử |
| `due_at` / `lease_until` | `TIMESTAMPTZ` | NULL | Bước kế tiếp và lease của worker |

- **Chỉ mục:** `idx_ai_ci_analyses_due`, `idx_ai_ci_analyses_group`.
- `ai_ci_analysis_settings` giữ `enabled`, `daily_limit` (1 đến 500) và `language` của workspace. `ai_ci_analysis_days` đếm số lần gọi của workspace theo ngày.

---

### 3.5. Module 5: Notification (`notification`)

Hàng đợi thông báo và lịch sử cảnh báo gửi tới người dùng.

#### Bảng `deadline_risk_pending` *(V97, V98 ở `service-notification`)*
Cảnh báo deadline mức LOW và MEDIUM chờ ở đây tới giờ nhận bản gộp của từng người. Khóa chính `(recipient_id, task_id, due_date)`, kèm `workspace_id`, `severity`, `assigned` (người được giao hay người theo dõi) và `reasons` (mã và số giờ, không có văn bản). Cảnh báo HIGH xóa dòng của task đó. Dòng bị xóa cùng task, workspace và người dùng, và chậm nhất sau ba ngày. Ở bản tách service, dòng của task đã xóa mất ở lần gửi bản gộp kế tiếp.

#### Bảng `ci_held_alerts` và `ci_analysis_results` *(V89, V90 ở `service-notification`)*
Thông báo lỗi CI chờ ở đây tới khi có bản phân tích, để mỗi lỗi chỉ báo một lần. `ci_held_alerts` giữ một dòng cho mỗi sự kiện với `payload` và `due_at`. `ci_analysis_results` giữ kết quả đến trước thông báo và bị xoá sau một ngày.

---

#### Bảng `notifications` *(V11, T-040A)*
Thông báo in-app gửi tới thành viên kỹ thuật (lưu bền vững và đẩy realtime qua STOMP `/user/queue/notifications`).

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính thông báo |
| `event_id` | `UUID` | NOT NULL | UUID sự kiện nguồn ổn định để chống trùng (`uq_notifications_event_recipient` cùng `recipient_id`) |
| `recipient_id` | `UUID` | FK, NOT NULL | Tham chiếu `users(id) ON DELETE CASCADE` (ngoại lệ cascade GDPR có chủ đích trong `V11`) |
| `workspace_id` | `UUID` | NULL | **Soft Reference** trỏ tới `workspaces.id` (Module Auth) |
| `type` | `VARCHAR(64)` | NOT NULL | Loại sự kiện nguồn (`task.created`, `task.status_changed`, `git.pr_opened`, `git.pr_merged`, `ci.failure_summarized`, `risk.deadline_flagged`) |
| `title` | `VARCHAR(255)` | NOT NULL | Tiêu đề ngắn không rỗng (`CHECK (length(trim(title)) > 0)`) |
| `content` | `VARCHAR(4000)` | NOT NULL | Nội dung chi tiết thông báo |
| `reference_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` hoặc `ci_pipelines.id` |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm phát sinh thông báo |
| `read_at` | `TIMESTAMPTZ` | NULL | Thời điểm đánh dấu đã đọc (`NULL` = chưa đọc) |
| `details` | `JSONB` | NULL | Mã lý do kèm số giờ của cảnh báo deadline, hoặc tối đa 10 task (ID, workspace, mã, tiêu đề, lý do) và tổng số của bản gộp *(V97)* |

- **Ràng buộc:** `uq_notifications_event_recipient UNIQUE (event_id, recipient_id)`.
- **Chỉ mục:**
  - `idx_notifications_recipient_read_created` trên `(recipient_id, read_at, created_at DESC, id DESC)`.
  - `idx_notifications_recipient_created` trên `(recipient_id, created_at DESC, id DESC)`.
  - `idx_notifications_retention` trên `(created_at, id)`.

---

## 4. Ma Trận Trao Đổi Dữ Liệu & Ranh Giới Liên Phân Hệ (Inter-Module Data Matrix)

Nguyên tắc tối thượng: **Tuyệt đối không JOIN trực tiếp giữa các bảng thuộc module khác nhau ở tầng Repository.** Việc tổng hợp thông tin được thực hiện thông qua **Public API Interface (Synchronous Queries)** hoặc **Domain Events**.

| Bảng nguồn | Cột tham chiếu | Thực thể đích (Module) | Loại Ref | Cơ chế đồng bộ & Ràng buộc nghiệp vụ |
|---|---|---|---|---|
| `boards` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Board kiểm tra thành viên đồng bộ qua sự kiện `workspace.membership_check_requested` / `AuthApi.isWorkspaceMember`. |
| `tasks` | `assignee_id` | `users` (Auth) | **Soft UUID** | Lấy hồ sơ hiển thị qua `AuthApi.findUser(assigneeId)`. Khi xoá tài khoản (`user.account_deleted`), `board_account_cleanup_jobs` đặt `assignee_id = NULL`. |
| `task_comments` | `author_id` | `users` (Auth) | **Soft UUID** | Hiển thị tác giả qua `AuthApi.findUser(authorId)`; ẩn danh thành `DeletedUser.ID` khi nhận `user.account_deleted`. |
| `board_audit_events` | `actor_id` / `workspace_id` | `users` / `workspaces` (Auth) | **Soft UUID** | `actor_id` ẩn danh thành `DeletedUser.ID` khi `user.account_deleted`; dòng audit theo workspace bị xoá khi `workspace.deleted`. |
| `board_git_event_receipts` | `repository_id` / `workspace_id` | `repositories` (GitCI) / `workspaces` (Auth) | **Soft UUID** | Ghi nguyên tử khi Board tiêu thụ `git.commit_linked`, `git.pr_opened`, `git.pr_merged`. |
| `repositories` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Xoá đồng bộ ngay trong transaction `workspace.deleted` (cascade toàn bộ dòng Git, liên kết, receipt, outbox). |
| `git_commit_task_links` / `git_pull_request_task_links` | `task_id` | `tasks` (Board) | **Soft UUID** | Phân giải đồng bộ qua `task.references_resolve_requested`; dọn dẹp đồng bộ khi nhận `task.references_removed`. |
| `ci_failures` | `related_task_id` | `tasks` (Board) | **Soft UUID** | GitCI cập nhật projection qua `ci.failure_summarized`; AI không ghi trực tiếp vào bảng của GitCI. |
| `ci_failure_resolutions` | `confirmed_by` / `approved_by` | `users` (Auth) | **Soft UUID** | Đặt NULL khi xoá tài khoản (`user.account_deleted`, hoặc lời gọi xoá của Auth ở bản tách dịch vụ). Nội dung được giữ. |
| `ai_ci_summaries` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Ghi nhận từ `ci.failure_detected`; MCP `lookupCiFailure` kiểm tra membership workspace trước khi trả kết quả. |
| `ai_task_completions` / `ai_deadline_risk_flags` | `task_id` / `workspace_id` / `assignee_id` | `tasks` (Board) / `workspaces`, `users` (Auth) | **Soft UUID** | Dọn đồng bộ theo `task.references_removed` và `workspace.deleted`; job hằng ngày purge các dòng quá hạn. |
| `notifications` | `recipient_id` | `users` (Auth) | **FK CASCADE (V11)** | Ngoại lệ cascade GDPR; Notification tiêu thụ `task.created`, `task.status_changed`, `git.pr_opened`, `git.pr_merged`, `ci.failure_summarized`, `risk.deadline_flagged`. |
| `notifications` | `workspace_id` / `reference_id` | `workspaces` (Auth) / `tasks`, `ci_pipelines` | **Soft UUID** | Phân phạm vi workspace và deep-link trên Frontend tới modal chi tiết task hoặc lỗi CI. |

---

## 5. Chiến Lược Đánh Chỉ Mục & Tối Ưu Hiệu Năng (Indexing Strategy)

Để hệ thống đạt độ trễ phản hồi thấp ($P_{99} \le 100\text{ms}$) mà không cần các câu lệnh SQL JOIN cồng kềnh:

### 5.1. Nhóm chỉ mục duy nhất & duy nhất một phần (Unique / Partial Unique Indexes)
- `users(email)`, `workspaces(slug)`, `workspace_members(workspace_id, user_id)`: Định danh và chống trùng thành viên Auth.
- `verification_tokens(token_hash)` và `uq_verification_tokens_open_password_reset`: Tra cứu token dùng một lần và giới hạn tối đa 1 link đặt lại mật khẩu đang mở.
- `workspace_invitations(token_hash)` và `uq_workspace_invitations_open`: Tối đa 1 lời mời `PENDING` cho mỗi `(workspace_id, email)`.
- `personal_access_tokens(token_prefix)` & `(token_hash)`: Tra cứu nhanh PAT và so sánh constant-time.
- `user_identities(provider, provider_user_id)` & `(user_id, provider)`: Ràng buộc 1:1 tài khoản nhà cung cấp ngoài.
- `tasks(key_workspace_id, task_number)`: Khóa task đọc được theo workspace (`T-001`..`T-9999`).
- `repositories(workspace_id, provider, remote_repo_id)`, `git_commits(repository_id, sha)`, `pull_requests(repository_id, pr_number)`, `ci_pipelines(repository_id, pipeline_id, run_attempt)`, `ci_failures(pipeline_id, failure_key)`: Định danh idempotent của Git & CI.
- `github_webhook_receipts(repository_id, delivery_id)` & `(repository_id, payload_sha256)`: Chống trùng lặp webhook GitHub.
- `notifications(event_id, recipient_id)`: Chống gửi trùng thông báo cho cùng sự kiện.

### 5.2. Nhóm chỉ mục phân cấp, lịch sử hoạt động & Outbox
- `columns(board_id, position)` & `tasks(column_id, position)`: Render cột Kanban và tối ưu kéo thả DnD.
- `task_comments(task_id, created_at ASC)`: Dòng thời gian bình luận của task.
- `board_audit_events(workspace_id, created_at DESC)` & `(resource_type, resource_id, created_at DESC)`: Lịch sử hoạt động phân trang cho board/task (`T-052`).
- `pull_requests(repository_id, head_sha) WHERE head_sha IS NOT NULL`: Liên kết chính xác lượt chạy CI với commit đầu PR (`V24`).
- `ci_pipelines(repository_id, status)` & `(repository_id, commit_sha)`: Lọc build lỗi và ánh xạ theo commit.
- Các partial index trên `git_domain_event_outbox`, `ci_log_fetch_jobs`, `ci_failure_event_outbox` và `board_account_cleanup_jobs`: Giữ truy vấn `FOR UPDATE SKIP LOCKED` nhỏ gọn dù lượng bản ghi `PUBLISHED` tăng theo thời gian.

### 5.3. Nhóm chỉ mục tham chiếu mềm & đường đọc
- `tasks(assignee_id)` & `tasks(due_date)`: Tra cứu task theo người phụ trách và quét rủi ro deadline mỗi giờ.
- `git_commit_task_links(task_id)`, `git_pull_request_task_links(task_id)`, `ci_failures(related_task_id)`: Tải lô tóm tắt Git/CI của task (`T-026`).
- `ai_ci_summaries(workspace_id, provider_run_id, run_attempt DESC, created_at DESC)`: Tra cứu MCP `lookupCiFailure` (`V20`).
- `ai_task_completions(workspace_id, completed_at)` & `ai_deadline_risk_flags(workspace_id)`: Tính tốc độ hoàn thành và dọn dữ liệu workspace (`V23`).
- `notifications(recipient_id, read_at, created_at DESC, id DESC)`: Đếm chưa đọc và tải danh sách thông báo phân trang (`V11`).

---

## 6. Lịch Sử Triển Khai CSDL Với Flyway (`V1`–`V24`)

Toàn bộ script migration nằm tại `backend/app/src/main/resources/db/migration/` và là bất biến sau khi merge vào `develop`. Số version mới được cấp theo thứ tự merge (`V<max trên origin/develop + 1>__<snake_case>.sql`).

| Version | Tên Script | Module | Tóm tắt thay đổi |
|---|---|---|---|
| `V1` | `V1__init_schema.sql` | Auth | `pgcrypto`, `users`, `workspaces`, `workspace_members` |
| `V2` | `V2__board_schema.sql` | Board | `boards`, `columns`, `tasks`, `task_comments`, `task_tags`, `task_tag_mappings` |
| `V3` | `V3__board_audit_events.sql` | Board | `board_audit_events` cho thay đổi Board & Column |
| `V4` | `V4__task_audit_events.sql` | Board | Mở rộng `board_audit_events` cho `TASK`, `MOVE`, `source_column_id`, `destination_column_id` |
| `V5` | `V5__task_version_for_optimistic_updates.sql` | Board | Thêm `tasks.version` phục vụ khóa lạc quan ETag (`If-Match`) |
| `V6` | `V6__gitci_schema.sql` | GitCI | `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures` |
| `V7` | `V7__auth_email_verification.sql` | Auth | `users.status`, `users.email_verified_at`, `verification_tokens` |
| `V8` | `V8__auth_workspace_invitations.sql` | Auth | `workspace_invitations` |
| `V9` | `V9__auth_personal_access_tokens.sql` | Auth | `personal_access_tokens` (xác thực MCP) |
| `V10` | `V10__auth_password_reset_token_type.sql` | Auth | Loại token `PASSWORD_RESET`, `users.token_version`, `users.password_changed_at` |
| `V11` | `V11__notification_schema.sql` | Notification | `notifications` (kèm `event_id`, `read_at`, FK recipient `ON DELETE CASCADE`) |
| `V12` | `V12__account_deletion.sql` | Auth, Board | `account_deletion_audit`, `board_account_cleanup_jobs` |
| `V13` | `V13__github_webhook_receipts.sql` | GitCI | `github_webhook_receipts` |
| `V14` | `V14__ai_ci_summaries.sql` | AI | `ai_ci_summaries` |
| `V15` | `V15__board_task_keys.sql` | Board | `board_task_key_counters`, `tasks.key_workspace_id`, `tasks.task_number`, trigger bất biến |
| `V16` | `V16__git_task_associations.sql` | GitCI | `git_commit_task_links`, `git_pull_request_task_links`, `pull_requests.source_fingerprint` |
| `V17` | `V17__git_domain_event_outbox.sql` | GitCI | `git_domain_event_outbox` |
| `V18` | `V18__git_task_transitions.sql` | GitCI, Board | `git_domain_event_outbox.workspace_id`, `tasks.last_manual_status_changed_at`, `board_git_event_receipts`, `board_audit_events.cause` & `source_event_id` |
| `V19` | `V19__ci_failure_ingestion.sql` | GitCI | `ci_pipelines.branch` cho phép NULL, `failure_event_enqueued`, `ci_failures.log_*`, `ci_log_fetch_jobs`, `ci_failure_event_outbox` |
| `V20` | `V20__ai_ci_summaries_workspace.sql` | AI | `ai_ci_summaries.workspace_id`, `provider_run_id`, `run_attempt` |
| `V21` | `V21__auth_github_identity.sql` | Auth | `users.password_hash` cho phép NULL, `user_identities`, `user_identity_emails`, `oauth_flows`, loại token `OAUTH_HANDOFF`/`OAUTH_REAUTH` |
| `V22` | `V22__gitci_outbox_actor_github_id.sql` | GitCI | `git_domain_event_outbox.actor_github_id` |
| `V23` | `V23__ai_deadline_risk.sql` | AI | `ai_task_completions`, `ai_deadline_risk_flags` |
| `V24` | `V24__pull_request_head_sha.sql` | GitCI | `pull_requests.head_sha`, `pull_requests.head_sha_updated_at` |
| `V79` | `V79__gitci_failure_resolutions.sql` | GitCI | `ci_failure_resolutions` |
| `V81` | `V81__ai_answer_outcomes.sql` (service-ai: `V82`) | AI | `ai_answer_outcomes` |
| `V83` | `V83__gitci_ci_failure_context_and_team_fixes.sql` (service-gitci: `V84`) | GitCI | `ci_pipelines.workflow_id`, `ci_failure_resolutions.sign/cause/reference/verified_at`, `ci_fix_prompt_dismissals` |
| `V85` | `V85__ai_ci_analyses.sql` (service-ai: `V86`) | AI | `ai_ci_analyses`, `ai_ci_analysis_settings`, `ai_ci_analysis_days` |
| `V87` | `V87__board_comment_attachments.sql` (service-board: `V88`) | Board | `task_attachments.comment_id` |
| `V89` | `V89__notification_ci_held_alerts.sql` (service-notification: `V90`) | Notification | `ci_held_alerts`, `ci_analysis_results` |
| `V91` | `V91__ai_task_summaries.sql` (service-ai: `V92`) | AI | `ai_task_summaries` |
| `V93` | `V93__board_plan_receipts.sql` (service-board: `V94`) | Board | `board_plan_receipts` |
| `V95` | `V95__gitci_failure_evidence.sql` (service-gitci: `V96`) | GitCI | `ci_failures.evidence` |
| `V97` | `V97__notification_deadline_digest.sql` (service-notification: `V98`) | Notification | `deadline_risk_pending`, `notifications.details` |

---

## 7. Tổng Hợp Đối Soát Nhất Quán (`V1`–`V24` Ground Truth)

| Module | Migrations đã áp dụng | Các bảng thuộc quyền sở hữu | Số lượng |
|---|---|---|---|
| **Auth** | `V1`, `V7`, `V8`, `V9`, `V10`, `V12`, `V21` | `users`, `workspaces`, `workspace_members`, `verification_tokens`, `workspace_invitations`, `personal_access_tokens`, `user_identities`, `user_identity_emails`, `oauth_flows`, `account_deletion_audit` | 10 |
| **Board** | `V2`, `V3`, `V4`, `V5`, `V12`, `V15`, `V18`, `V93` | `boards`, `columns`, `tasks`, `task_comments`, `task_tags`, `task_tag_mappings`, `board_audit_events`, `board_account_cleanup_jobs`, `board_task_key_counters`, `board_git_event_receipts`, `board_plan_receipts` | 11 |
| **Git & CI** | `V6`, `V13`, `V16`, `V17`, `V18`, `V19`, `V22`, `V24`, `V79`, `V83`, `V95` | `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures`, `github_webhook_receipts`, `git_commit_task_links`, `git_pull_request_task_links`, `git_domain_event_outbox`, `ci_log_fetch_jobs`, `ci_failure_event_outbox`, `ci_failure_resolutions`, `ci_fix_prompt_dismissals` | 13 |
| **AI** | `V14`, `V20`, `V23`, `V81`, `V85`, `V91` | `ai_ci_summaries`, `ai_task_completions`, `ai_deadline_risk_flags`, `ai_answer_outcomes`, `ai_ci_analyses`, `ai_ci_analysis_settings`, `ai_ci_analysis_days`, `ai_task_summaries` | 8 |
| **Notification** | `V11`, `V89`, `V97` | `notifications`, `ci_held_alerts`, `ci_analysis_results`, `deadline_risk_pending` | 4 |
| **Tổng cộng** | **`V1`–`V24`, `V79`, `V81`, `V83`, `V85`, `V89`, `V91`, `V93`, `V95`, `V97`** | **Toàn bộ bảng đã đối soát khớp 100% với Flyway migrations** | **46** |
