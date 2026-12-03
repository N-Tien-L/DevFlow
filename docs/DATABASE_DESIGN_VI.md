# Thiết Kế Cơ Sở Dữ Liệu Toàn Hệ Thống (Database Architecture & ERD Specification) — DevFlow

> **Dự án:** DevFlow — Nền tảng điều phối công việc kỹ thuật thông minh cho nhóm phần mềm  
> **Môn học:** Thiết kế chương trình hướng dịch vụ (Service-Oriented Program Design)  
> **Kiến trúc:** Modular Monolith (Java 21, Spring Boot 3.4.5, PostgreSQL 17)  
> **Phiên bản:** 1.0.0 (Giai đoạn Milestone M1)  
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
- Tuyệt đối cấm các liên kết khóa ngoại vật lý (`FOREIGN KEY ... REFERENCES`) bắc cầu giữa hai module khác nhau.
- Mọi quan hệ liên phân hệ được chuẩn hóa thành **Tham chiếu mềm qua UUID (Soft Reference)** kết hợp với **Public API Interface** và **Domain Event Bus** để đồng bộ dữ liệu.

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

Toàn bộ hệ thống DevFlow bao gồm **16 bảng** được phân bổ về 5 module nghiệp vụ:

### 2.1. Sơ Đồ Ranh Giới Tổng Thể (High-Level Domain ERD)

Sơ đồ mô tả quyền sở hữu bảng của từng module và các kênh tham chiếu mềm (Soft Reference UUID) xuyên qua ranh giới dịch vụ:

```mermaid
graph TD
    subgraph AuthDomain["1. Auth Module (Identity & RBAC)"]
        USERS["users"]
        WORKSPACES["workspaces"]
        MEMBERS["workspace_members"]
    end

    subgraph BoardDomain["2. Board Module (Kanban Core)"]
        BOARDS["boards"]
        COLUMNS["columns"]
        TASKS["tasks"]
        COMMENTS["task_comments"]
        TAGS["task_tags"]
        TAG_MAPS["task_tag_mappings"]
    end

    subgraph GitCiDomain["3. Git & CI Module (VCS & Triage)"]
        REPOS["repositories"]
        COMMITS["git_commits"]
        PRS["pull_requests"]
        PIPELINES["ci_pipelines"]
        FAILURES["ci_failures"]
    end

    subgraph AiDomain["4. AI Engine (Context & Risk)"]
        CONVERSATIONS["ai_conversations"]
        MESSAGES["ai_messages"]
    end

    subgraph NotifDomain["5. Notification Module (In-App Alerts)"]
        NOTIFS["notifications"]
    end

    %% Internal Hard FKs
    WORKSPACES -->|"Hard FK: owner_id"| USERS
    MEMBERS -->|"Hard FK: workspace_id"| WORKSPACES
    MEMBERS -->|"Hard FK: user_id"| USERS

    COLUMNS -->|"Hard FK: board_id"| BOARDS
    TASKS -->|"Hard FK: column_id"| COLUMNS
    COMMENTS -->|"Hard FK: task_id"| TASKS
    TAGS -->|"Hard FK: board_id"| BOARDS
    TAG_MAPS -->|"Hard FK: task_id"| TASKS
    TAG_MAPS -->|"Hard FK: tag_id"| TAGS

    COMMITS -->|"Hard FK: repository_id"| REPOS
    PRS -->|"Hard FK: repository_id"| REPOS
    PIPELINES -->|"Hard FK: repository_id"| REPOS
    FAILURES -->|"Hard FK: pipeline_id"| PIPELINES

    MESSAGES -->|"Hard FK: conversation_id"| CONVERSATIONS

    %% Cross-module Soft References (UUID)
    BOARDS -.->|"Soft Ref: workspace_id"| WORKSPACES
    TASKS -.->|"Soft Ref: assignee_id"| USERS
    COMMENTS -.->|"Soft Ref: author_id"| USERS
    REPOS -.->|"Soft Ref: workspace_id"| WORKSPACES
    COMMITS -.->|"Soft Ref: task_id"| TASKS
    PRS -.->|"Soft Ref: task_id"| TASKS
    FAILURES -.->|"Soft Ref: related_task_id"| TASKS
    CONVERSATIONS -.->|"Soft Ref: user_id"| USERS
    CONVERSATIONS -.->|"Soft Ref: workspace_id"| WORKSPACES
    NOTIFS -.->|"Soft Ref: recipient_id"| USERS
    NOTIFS -.->|"Soft Ref: workspace_id"| WORKSPACES
```

---

### 2.2. Chi Tiết Thực Thể & Thuộc Tính (Detailed ERD)
Mã nguồn Mermaid chi tiết của 16 bảng với đầy đủ thuộc tính, kiểu dữ liệu PostgreSQL, các chỉ mục và quan hệ khóa ngoại nội bộ được lưu độc lập tại:  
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
| `password_hash`| `VARCHAR(255)` | NULL | Mật khẩu băm (BCrypt định dạng `$2a$10$...`). NULL với tài khoản tạo qua GitHub cho tới khi chủ tài khoản đặt mật khẩu bằng quên mật khẩu; khi đó đăng nhập bằng mật khẩu trả lỗi chung *(V21 tạm, T-049)* |
| `full_name` | `VARCHAR(255)` | NOT NULL | Họ và tên hiển thị của kỹ sư |
| `avatar_url` | `VARCHAR(512)` | NULL | Đường dẫn ảnh đại diện (CDN hoặc gravatar) |
| `status` | `VARCHAR(32)` | NOT NULL, DEFAULT `'PENDING_VERIFICATION'` | Trạng thái tài khoản: `PENDING_VERIFICATION`, `ACTIVE` (`ck_users_status`). Chỉ `ACTIVE` mới đăng nhập được. *(V3, T-004A)* |
| `email_verified_at` | `TIMESTAMPTZ` | NULL | Thời điểm xác thực email *(V3, T-004A)* |
| `password_changed_at` | `TIMESTAMPTZ` | NULL | Lần đổi mật khẩu gần nhất (reset), chỉ để tham khảo *(V10 tạm, T-008)* |
| `token_version` | `INTEGER` | NOT NULL, DEFAULT `0`, CHECK `>= 0` | Nhúng vào mọi JWT access/refresh (claim `tv`); reset mật khẩu tăng giá trị này nên mọi token cũ bị từ chối, không phụ thuộc thời điểm phát hành (`ck_users_token_version`, *V10 tạm, T-008*) |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo tài khoản |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật thông tin gần nhất |

- **Chỉ mục:** `idx_users_email` trên `(email)` (B-tree, phục vụ tra cứu đăng nhập tức thì); `idx_users_status_created_at` trên `(status, created_at)` (dọn tài khoản đăng ký bỏ dở).
- **Ghi chú migration:** các tài khoản tồn tại trước V3 được backfill thành `ACTIVE`.

---

#### Bảng `verification_tokens` *(V3, T-004A)*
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

#### Bảng `workspace_invitations` *(V8 tạm, T-007)*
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

#### Bảng `personal_access_tokens` *(V9 tạm, T-038)*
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

#### Bảng `user_identities` *(V21 tạm, T-049)*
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

#### Bảng `user_identity_emails` *(V21 tạm, T-049)*
Các email đã xác minh mà GitHub trả về ở lần khứ hồi gần nhất (chữ thường), thay toàn bộ mỗi lần. Chỉ dùng để chấp nhận lời mời workspace gửi tới một trong các email này.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `identity_id` | `UUID` | PK, FK, NOT NULL | Tham chiếu `user_identities(id)` ON DELETE CASCADE |
| `email` | `VARCHAR(255)` | PK, NOT NULL | Email đã xác minh |

- **Ràng buộc / chỉ mục:** `pk_user_identity_emails PRIMARY KEY (identity_id, email)`. Mọi truy vấn đều đi từ identity của user nên không có chỉ mục riêng trên `email`.

---

#### Bảng `oauth_flows` *(V21 tạm, T-049)*
Các yêu cầu ủy quyền GitHub đang diễn ra. Dùng một lần và sống 10 phút. Chỉ lưu digest SHA-256 của `state` và của nonce trong cookie ràng buộc trình duyệt.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính |
| `state_hash` | `VARCHAR(64)` | UK, NOT NULL | SHA-256 của `state` ngẫu nhiên (`uq_oauth_flows_state_hash`) |
| `binding_hash` | `VARCHAR(64)` | NOT NULL | SHA-256 của nonce trong cookie HttpOnly; callback phải gửi đúng cookie này (chống login CSRF) |
| `intent` | `VARCHAR(16)` | NOT NULL | `LOGIN`, `LINK`, `REAUTH` (`ck_oauth_flows_intent`) |
| `user_id` | `UUID` | FK, NULL | NULL đúng khi `LOGIN` (`ck_oauth_flows_user`); tham chiếu `users(id)` ON DELETE CASCADE |
| `code_verifier` | `VARCHAR(128)` | NOT NULL | PKCE verifier GitHub cần khi đổi code; bị ghi đè khi flow được dùng |
| `expires_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo + 10 phút |
| `consumed_at` | `TIMESTAMPTZ` | NULL | Callback gán nguyên tử; flow đã dùng không bao giờ được chấp nhận lại |
| `created_at` / `updated_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm tạo / cập nhật |

- **Chỉ mục:** `idx_oauth_flows_expires_at` trên `(expires_at)`; partial `idx_oauth_flows_user_id` trên `(user_id) WHERE user_id IS NOT NULL` cho cascade từ `users`.
- **Lưu trữ:** job dọn dẹp auth hằng đêm xoá các flow đã hết hạn hoặc đã dùng.

---

#### Bảng `account_deletion_audit` *(V12 tạm, T-009)*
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
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm tạo task |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật task |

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

#### Bảng `board_account_cleanup_jobs` *(V12 tạm, T-009)*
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

**Schema đã triển khai theo T-020:** [V6__gitci_schema.sql](../backend/app/src/main/resources/db/migration/V6__gitci_schema.sql). V3–V5 đã dùng cho Board; tên V3 Git/CI trong kế hoạch cũ không còn là version triển khai. Cả năm bảng có UUID PK và `created_at`/`updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP`. Writer cập nhật `updated_at`, không có trigger. Tên/định danh bắt buộc không được chỉ chứa dấu cách; SHA lowercase hex dài 40/64, không toàn số 0. UUID workspace/task là tham chiếu mềm, không chứng minh quyền truy cập.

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
| `task_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` (Module Board) |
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
| `status` | `VARCHAR(50)` | NOT NULL | Trạng thái: `OPEN`, `MERGED`, `CLOSED` |
| `task_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` (Module Board) |
| `pr_url` | `VARCHAR(512)` | NOT NULL | Đường dẫn web trực tiếp tới PR |
| `provider_updated_at` | `TIMESTAMPTZ` | NULL | Thời điểm phiên bản nguồn để ingestion chống cập nhật cũ |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm mở PR |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm cập nhật trạng thái PR |

- **Ràng buộc:** `uq_pr_repo_number UNIQUE (repository_id, pr_number)`.
- **Chỉ mục:**
  - `idx_pull_requests_task_id` trên `(task_id)`.
  - `idx_pull_requests_repo_status` trên `(repository_id, status)`.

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
| `branch` | `VARCHAR(255)` | NOT NULL | Nhánh git được kích hoạt build |
| `status` | `VARCHAR(50)` | NOT NULL | `PENDING`, `RUNNING`, `SUCCESS`, `FAILED`, `CANCELLED`, `SKIPPED`, `TIMED_OUT`, `ACTION_REQUIRED`, `NEUTRAL`, `STALE`, `UNKNOWN` |
| `provider_status`, `provider_conclusion` | Mỗi cột `VARCHAR(50)` | NULL | Giá trị trạng thái/kết luận gốc của provider |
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
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm ghi nhận |

- **Chỉ mục:**
  - `uq_ci_failures_pipeline_key UNIQUE(pipeline_id, failure_key)` đồng thời hỗ trợ lookup theo pipeline.
  - `idx_ci_failures_related_task` trên `(related_task_id)`.

`updated_at` theo quy ước chung. Unique chỉ chống hàng trùng, không bảo đảm side effect/event chỉ chạy một lần. Xác thực webhook, tenant routing, stale updates, redaction, retention blob và cleanup khi xóa user/workspace được bàn giao ticket tích hợp; không suy ra các cơ chế này đã có từ schema. Không cascade xuyên Auth/Board.

---

### 3.4. Module 4: AI Engine (`ai`)

Quản lý lịch sử hội thoại của trợ lý ảo và các ngữ cảnh trao đổi tóm tắt nguyên nhân lỗi.

#### Bảng `ai_conversations`
Phiên trao đổi giữa người dùng và trợ lý AI trong một workspace.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính phiên hội thoại |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Module Auth) |
| `user_id` | `UUID` | NOT NULL | **Soft Reference** trỏ tới `users.id` (Module Auth) |
| `title` | `VARCHAR(255)` | NOT NULL | Tiêu đề gợi nhớ cuộc trò chuyện |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm khởi tạo |
| `updated_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm có tin nhắn mới |

- **Chỉ mục:** `idx_ai_conversations_user` trên `(workspace_id, user_id)`.

---

#### Bảng `ai_messages`
Các câu hỏi và câu trả lời trong phiên hội thoại AI.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính tin nhắn |
| `conversation_id`| `UUID` | FK, NOT NULL | Khóa ngoại nội bộ `ai_conversations(id)` ON DELETE CASCADE |
| `sender_type` | `VARCHAR(50)` | NOT NULL | Loại người gửi: `USER`, `ASSISTANT`, `SYSTEM` |
| `content` | `TEXT` | NOT NULL | Nội dung câu chat (Markdown hoặc JSON snippet) |
| `tokens_used` | `INT` | NOT NULL, DEFAULT 0 | Số lượng token tiêu thụ phục vụ kiểm soát hạn mức |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm phát sinh tin nhắn |

- **Chỉ mục:** `idx_ai_messages_conv_created` trên `(conversation_id, created_at ASC)`.

---

#### Bảng `ai_task_completions` *(T-037)*
Tốc độ hoàn thành của từng workspace: một dòng cho mỗi task đang ở cột DONE, theo các sự kiện `task.status_changed` đã commit. Chuyển vào DONE thì chèn dòng hoặc đẩy `completed_at` về sau (không bao giờ lùi lại); chuyển ra khỏi DONE thì xoá dòng. Cả hai đều kiểm tra lại trạng thái hiện tại trên Board trước, nên các handler chạy xong lệch thứ tự không để lại dòng sai.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `task_id` | `UUID` | PK, NOT NULL | **Tham chiếu mềm** tới `tasks.id` (Board) |
| `workspace_id` | `UUID` | NOT NULL | **Tham chiếu mềm** tới `workspaces.id` (Auth) |
| `completed_at` | `TIMESTAMPTZ` | NOT NULL | Thời điểm task vào DONE (thời gian của sự kiện) |

- **Chỉ mục:** `idx_ai_task_completions_workspace_completed` trên `(workspace_id, completed_at)` (đếm tốc độ trong 14 ngày gần nhất).
- **Lưu giữ:** dòng cũ hơn 30 ngày bị purge hằng ngày. Dòng bị xoá cùng task (`task.references_removed`) và workspace (`workspace.deleted`), đều trong transaction xoá.

---

#### Bảng `ai_deadline_risk_flags` *(T-037)*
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

### 3.5. Module 5: Notification (`notification`)

Hàng đợi thông báo và lịch sử cảnh báo gửi tới người dùng.

#### Bảng `notifications`
Thông báo in-app gửi tới thành viên kỹ thuật.

| Tên cột | Kiểu dữ liệu | Thuộc tính | Mô tả nghiệp vụ & Ràng buộc |
|---|---|---|---|
| `id` | `UUID` | PK, NOT NULL, DEFAULT `gen_random_uuid()` | Khóa chính thông báo |
| `recipient_id`| `UUID` | NOT NULL | **Soft Reference** trỏ tới `users.id` (Module Auth) |
| `workspace_id`| `UUID` | NOT NULL | **Soft Reference** trỏ tới `workspaces.id` (Module Auth) |
| `title` | `VARCHAR(255)` | NOT NULL | Tiêu đề thông báo ngắn gọn |
| `content` | `TEXT` | NOT NULL | Nội dung chi tiết thông báo |
| `type` | `VARCHAR(50)` | NOT NULL | Loại thông báo: `TASK_ASSIGNED`, `CI_FAILED`, `RISK_ALERT`, `SYSTEM` |
| `reference_type`| `VARCHAR(50)`| NULL | Phân loại đối tượng liên kết: `TASK`, `PIPELINE` |
| `reference_id` | `UUID` | NULL | **Soft Reference** trỏ tới `tasks.id` hoặc `ci_pipelines.id` |
| `is_read` | `BOOLEAN` | NOT NULL, DEFAULT `FALSE` | Trạng thái đã xem hay chưa đọc |
| `created_at` | `TIMESTAMPTZ` | NOT NULL, DEFAULT `CURRENT_TIMESTAMP` | Thời điểm phát sinh thông báo |

- **Chỉ mục:**
  - `idx_notifications_recipient_unread` trên `(recipient_id, is_read)` (lấy danh sách thông báo chưa đọc).
  - `idx_notifications_recipient_created` trên `(recipient_id, created_at DESC)` (lấy lịch sử thông báo phân trang).

---

## 4. Ma Trận Trao Đổi Dữ Liệu & Ranh Giới Liên Phân Hệ (Inter-Module Data Matrix)

Nguyên tắc tối thượng: **Tuyệt đối không JOIN trực tiếp giữa các bảng thuộc module khác nhau ở tầng Repository.** Việc tổng hợp thông tin được thực hiện thông qua **Public API Interface (Synchronous Queries)** hoặc **Domain Events (Asynchronous Updates)**.

| Bảng nguồn | Cột tham chiếu | Thực thể đích (Module) | Loại Ref | Cơ chế đồng bộ & Ràng buộc nghiệp vụ |
|---|---|---|---|---|
| `boards` | `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Board Service gọi `AuthApi.isWorkspaceMember(userId, workspaceId)` để xác thực quyền tạo/sửa bảng. |
| `tasks` | `assignee_id` | `users` (Auth) | **Soft UUID** | Khi trả về Task DTO, Board Service gọi `AuthApi.findUserSummary(assigneeId)` để hiển thị tên và avatar mà không cần đọc bảng `users`. |
| `tasks` | `assignee_id` | `users` (Auth) | **Soft UUID** | Khi User bị xóa khỏi Workspace, Auth bắn event `user.removed_from_workspace`. Board Listener nhận event và gỡ gán task (`assignee_id = NULL`). |
| `task_comments`| `author_id` | `users` (Auth) | **Soft UUID** | Hiển thị thông tin người bình luận thông qua `AuthApi.findUserSummary(authorId)`. |
| `repositories`| `workspace_id` | `workspaces` (Auth) | **Soft UUID** | Kiểm tra quyền `ADMIN` của user trong workspace trước khi cấp phép cấu hình webhook. |
| `git_commits` | `task_id` | `tasks` (Board) | **Soft UUID** | T-022 phân giải task trong phạm vi repo/workspace qua typed event theo AGENTS hiện hành; T-023 phát `git.commit_linked`. Không gọi trực tiếp API/bảng nội bộ Board. |
| `pull_requests`| `task_id` | `tasks` (Board) | **Soft UUID** | Khi PR được merge, GitCI phát sự kiện `git.pr_merged`. Board lắng nghe và tự động dời thẻ sang cột có `status_category = 'DONE'`. |
| `ci_failures` | `related_task_id`| `tasks` (Board) | **Soft UUID** | GitCI kiểm tra và lưu liên kết/projection qua typed event; AI không ghi trực tiếp bảng của GitCI. |
| `ai_conversations`| `user_id` / `workspace_id` | `users` / `workspaces` (Auth) | **Soft UUID** | Xác thực phiên làm việc thông qua Bearer JWT Token ở Security Filter Chain trước khi vào AI Module. |
| `notifications`| `recipient_id`| `users` (Auth) | **Soft UUID** | Notification Service lắng nghe các sự kiện (ví dụ `board.task_assigned`, `ci.failure_detected`) để tạo bản ghi thông báo tương ứng. |
| `notifications`| `reference_id`| `tasks` / `ci_pipelines` | **Soft UUID** | Frontend dùng trường này để deep-link trực tiếp đến màn hình chi tiết công việc hoặc chi tiết pipeline gãy. |

---

## 5. Chiến Lược Đánh Chỉ Mục & Tối Ưu Hiệu Năng (Indexing Strategy)

Để hệ thống đạt độ trễ phản hồi thấp ($P_{99} \le 100\text{ms}$) mà không cần các câu lệnh SQL JOIN cồng kềnh:

```
[REST Client / Frontend]
        │
        ▼
   (Task Query) ──► SELECT * FROM tasks WHERE column_id = ? ORDER BY position ASC
                     └──► Sử dụng Index: idx_tasks_column_position (B-tree Index)
```

### 5.1. Nhóm chỉ mục bảo đảm toàn vẹn và tìm kiếm duy nhất (Unique Indexes)
- `users(email)`: Định danh đăng nhập tài khoản.
- `workspaces(slug)`: URL routing không gian làm việc.
- `workspace_members(workspace_id, user_id)`: Ngăn chặn thêm trùng thành viên vào một nhóm.
- `repositories(workspace_id, provider, remote_repo_id)`: Định danh integration theo workspace.
- `git_commits(repository_id, sha)`: Chống commit row trùng trong repo, không bảo đảm xử lý webhook exactly-once.
- `pull_requests(repository_id, pr_number)`: Định danh duy nhất PR theo từng kho mã nguồn.

### 5.2. Nhóm chỉ mục khóa ngoại nội bộ & phân cấp cha - con (Parent-Child Indexes)
- `columns(board_id, position)`: Lấy toàn bộ các cột Kanban theo đúng thứ tự bố trí.
- `tasks(column_id, position)`: Tối ưu hóa cực lớn cho thao tác kéo thả thẻ công việc (Drag and Drop).
- `task_comments(task_id, created_at ASC)`: Lấy lịch sử hội thoại dưới task theo trình tự thời gian.
- `ci_pipelines(repository_id, status)`: Lọc nhanh các đợt kiểm thử bị thất bại (`status = 'FAILED'`).
- `ci_failures(pipeline_id)`: Tải nhanh danh sách lỗi của một đợt build.

### 5.3. Nhóm chỉ mục tham chiếu mềm liên module (Soft Reference Indexes)
- `tasks(assignee_id)`: Tìm toàn bộ các task được phân công cho một kỹ sư cụ thể trên bảng.
- `git_commits(task_id)` & `pull_requests(task_id)`: Liệt kê nhanh toàn bộ hoạt động mã nguồn gắn liền với task.
- `notifications(recipient_id, is_read)`: Tải số lượng huy hiệu thông báo chưa đọc (Unread Badge Count) trong thời gian thực.

---

## 6. Lộ Trình Triển Khai CSDL Với Flyway (Migration Roadmap)

V3–V5 đã được triển khai cho board audit, task audit và task version. Git/CI dùng V6; AI/Notification phải chọn version còn trống tiếp theo khi triển khai.

Để đảm bảo việc triển khai không làm gián đoạn hệ thống và tuân thủ lộ trình 5 giai đoạn tại [docs/IMPLEMENTATION_PLAN_VI.md](IMPLEMENTATION_PLAN_VI.md):

```
┌─────────────────────────────────────────────────────────────┐
│  Phase 1 (M1): V1__init_schema.sql (Auth & Foundation)      │
│  - users, workspaces, workspace_members                     │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│  Phase 2 (M2): V2__board_schema.sql (Kanban Core)           │
│  - boards, columns, tasks, task_comments, task_tags,        │
│    task_tag_mappings                                        │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│  Phase 3 (M3): V6__gitci_schema.sql (Git & CI Integration)   │
│  - repositories, git_commits, pull_requests, ci_pipelines,  │
│    ci_failures                                              │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│  V7__auth_email_verification.sql (T-004A, Auth hardening)   │
│  - chạy sau Board V3–V5 và Git/CI V6                        │
│  - users.status, users.email_verified_at,                   │
│    verification_tokens                                      │
└──────────────────────────────┬──────────────────────────────┘
                               │
                               ▼
┌─────────────────────────────────────────────────────────────┐
│  Phase 4 (M4): version còn trống (V8+) cho AI/Notification  │
│  - ai_conversations, ai_messages, notifications             │
└─────────────────────────────────────────────────────────────┘
```

> **Số version được cấp theo thứ tự merge.** `V3` đã dùng cho migration xác thực email của auth (T-004A), nên script Git/CI và AI/Notification lùi thành `V4` và `V5`. Trước khi thêm migration, kiểm tra `db/migration` trên `develop` để lấy số kế tiếp còn trống.

1. **Giai đoạn 1 (Milestone M1 — Hiện tại):**
   - File: `backend/app/src/main/resources/db/migration/V1__init_schema.sql`
   - Bảng triển khai: `users`, `workspaces`, `workspace_members`.
   - Trạng thái: **Đã triển khai và khớp 100% với tài liệu thiết kế.**
2. **Giai đoạn 2 (Milestone M2 — Sprint 2 & 3):**
   - File: `V2__board_schema.sql`
   - Bảng triển khai: 6 bảng phân hệ Board.
   - Lưu ý: Cột `assignee_id` trong `tasks` khai báo `UUID NULL` thuần túy, tuyệt đối không thêm `REFERENCES users(id)`.
3. **Giai đoạn 3 (Milestone M3 — Sprint 4):**
   - File: `V6__gitci_schema.sql` (tên V3 trên ticket gốc là lịch sử; không sửa lại V3–V5).
   - Bảng triển khai: 5 bảng phân hệ Git & CI.
   - Lưu ý: Cột `task_id` trong `git_commits` và `pull_requests` khai báo `UUID NULL` thuần túy.
   - Auth hardening (T-004A): `V7__auth_email_verification.sql` bổ sung `users.status`, `users.email_verified_at` và bảng `verification_tokens`.
   - Lời mời workspace (T-007): `V8__auth_workspace_invitations.sql` bổ sung bảng `workspace_invitations`.
   - Token cá nhân cho MCP (T-038): `V9__auth_personal_access_tokens.sql` bổ sung bảng `personal_access_tokens`.
   - Đặt lại mật khẩu (T-008): `V10__auth_password_reset_token_type.sql` (số tạm, cấp lại khi merge) cho phép `verification_tokens.type = 'PASSWORD_RESET'`, thêm `uq_verification_tokens_open_password_reset`, `users.token_version` và `users.password_changed_at`.
   - Xoá tài khoản (T-009): `V12__account_deletion.sql` (số tạm, cấp lại khi merge) thêm bảng `account_deletion_audit` (auth) và `board_account_cleanup_jobs` (board).
4. **Giai đoạn 4 (Milestone M4 — Sprint 5):**
   - File: chọn version chưa được sử dụng (V8+) khi triển khai; không tái sử dụng V4–V7.
   - Bảng triển khai: 2 bảng phân hệ AI và 1 bảng phân hệ Notification.

---

## 7. Báo Cáo Đối Soát Tính Nhất Quán (Consistency Audit với `V1__init_schema.sql`)

Tiến hành đối soát từng dòng mã giữa `V1__init_schema.sql` và thiết kế CSDL phân hệ Auth:

| Tiêu chí đối soát | Trong file `V1__init_schema.sql` | Trong tài liệu Thiết kế CSDL | Đánh giá |
|---|---|---|---|
| Kích hoạt tiện ích mở rộng | `CREATE EXTENSION IF NOT EXISTS "pgcrypto";` | Yêu cầu sinh `gen_random_uuid()` tự động | **Khớp 100%** |
| Cấu trúc bảng `users` | 7 cột, PK `id UUID`, UK `email`, `password_hash`, `full_name`, `avatar_url`, `created_at`, `updated_at` | Giống hoàn toàn | **Khớp 100%** |
| Khóa ngoại `workspaces` | `owner_id UUID REFERENCES users(id) ON DELETE RESTRICT` | Hard FK nội bộ phân hệ Auth | **Khớp 100%** |
| Cấu trúc `workspace_members` | Khóa ngoại `workspace_id` CASCADE, `user_id` CASCADE, UK `(workspace_id, user_id)` | Giống hoàn toàn | **Khớp 100%** |
| Danh mục chỉ mục Auth | `idx_users_email`, `idx_workspaces_slug`, `idx_workspaces_owner_id`, `idx_workspace_members_workspace`, `idx_workspace_members_user` | Đầy đủ theo thiết kế | **Khớp 100%** |

**Kết luận:** File migration nền tảng `V1__init_schema.sql` hoàn toàn chuẩn xác, sẵn sàng làm bệ phóng cho các giai đoạn tiếp theo.
