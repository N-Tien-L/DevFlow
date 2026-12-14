# Bảng Khóa Mã Số & Thuật Ngữ Dùng Chung (`glossary_lock.md`)

> **Mục đích:** Đây là nguồn đối chiếu duy nhất cho toàn bộ mã định danh (`FR`, `NFR`, `BR`, `UC`, `SC`, `ADR`) và tên gọi kỹ thuật trên nhánh `docs/pttk-report`. Cả 3 thành viên **bắt buộc dùng đúng mã trong tệp này** để Phần 3, Phần 4, Phần 7, Phần 8 và Ma trận truy vết RTM (Phần 12) khớp nhau 100%.

---

## 1. Tên Chính thức 5 Module Hệ thống

| Mã module | Tên hiển thị tiếng Việt | Subproject Gradle | Quyền sở hữu dữ liệu chính |
|---|---|---|---|
| `auth` | Module Xác thực & Không gian làm việc | `auth-api`, `auth-impl` | `users`, `workspaces`, `workspace_members`, `verification_tokens`, `workspace_invitations`, `personal_access_tokens`, `account_deletion_audit`, `user_identities`, `user_identity_emails`, `oauth_flows` |
| `board` | Module Bảng Kanban & Công việc | `board-api`, `board-impl` | `boards`, `columns`, `tasks`, `task_comments`, `task_tags`, `task_tag_mappings`, `board_audit_events`, `board_account_cleanup_jobs`, `board_task_key_counters`, `board_git_event_receipts` |
| `gitci` | Module Tích hợp Git & CI/CD | `gitci-api`, `gitci-impl` | `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures`, `github_webhook_receipts`, `git_commit_task_links`, `git_pull_request_task_links`, `git_domain_event_outbox`, `ci_failure_event_outbox`, `ci_log_fetch_jobs` |
| `ai` | Module Trợ lý AI & MCP Server | `ai-api`, `ai-impl` | `ai_ci_summaries`, `ai_task_completions`, `ai_deadline_risk_flags` |
| `notification` | Module Thông báo Thời gian thực | `notification-api`, `notification-impl` | `notifications` |

---

## 2. Danh sách Yêu cầu Chức năng (`FR-01` – `FR-22`)

| Mã | Tên yêu cầu chức năng | Tác nhân chính | Module | MoSCoW |
|---|---|---|---|---|
| `FR-01` | Đăng ký qua email, xác thực bằng token dùng một lần, kiểm tra Turnstile và tên miền email theo cấu hình. | Lập trình viên | `auth` | M |
| `FR-02` | Đăng nhập, làm mới JWT và xem hồ sơ. Hỗ trợ đăng nhập hoặc đăng ký qua GitHub OAuth khi được bật. | Tất cả | `auth` | M |
| `FR-03` | Quên và đặt lại mật khẩu qua email, thu hồi JWT cũ theo phiên bản token và xử lý socket theo BR-02. | Tất cả | `auth` | M |
| `FR-04` | Tạo Workspace, mời thành viên qua email, chấp nhận lời mời và phân quyền (`OWNER`, `ADMIN`, `MEMBER`) | Chủ Workspace / Lead | `auth` | M |
| `FR-05` | Xác thực lại trước khi xóa tài khoản, sau đó xóa hoặc ẩn danh dữ liệu liên quan theo BR-10. | Tất cả | `auth`, `board`, `notification` | S |
| `FR-06` | Tạo, sửa, xóa Board và các cột trạng thái (Backlog, To Do, In Progress, In Review, Done) | Chủ Workspace / Lead | `board` | M |
| `FR-07` | Tạo, sửa, xóa Task/Card có tiêu đề, mô tả Markdown, người phụ trách, hạn chót và độ ưu tiên. | Lập trình viên / Lead | `board` | M |
| `FR-08` | Kéo thả chuyển cột và sắp xếp thứ tự Task trên bảng Kanban có kiểm soát ghi đè đồng thời (khóa mức Board; cập nhật nội dung dùng ETag/`version`) | Lập trình viên / Lead | `board` | M |
| `FR-09` | Đồng bộ thay đổi bảng Kanban thời gian thực qua WebSocket STOMP (`/topic/boards/{boardId}`) | Hệ thống | `board` | M |
| `FR-10` | Bình luận trên Task, tìm kiếm và lọc Task theo từ khóa, người phụ trách, độ ưu tiên, cột | Tất cả | `board` | S |
| `FR-11` | Ghi nhận lịch sử thao tác (Audit Trail) cho các thay đổi trên Board và Task | Hệ thống / Lead | `board` | S |
| `FR-12` | Tiếp nhận webhook GitHub có chữ ký HMAC SHA-256 và chống xử lý trùng. | Hệ thống Git/CI | `gitci` | M |
| `FR-13` | Tự động bóc tách mã công việc (`T-XXX`) từ tên nhánh, commit message, tiêu đề PR để liên kết với Task | Hệ thống | `gitci`, `board` | M |
| `FR-14` | Tự chuyển cột theo commit liên kết, PR mở hoặc PR đã merge khi được bật và đáp ứng BR-07. | Hệ thống | `gitci`, `board` | M |
| `FR-15` | Ghi nhận lần chạy GitHub Actions và trạng thái liên quan trên thẻ. Thu thập log lỗi khi luồng CI được bật. | Hệ thống Git/CI | `gitci`, `board` | M |
| `FR-16` | Tạo và lưu tóm tắt nguyên nhân có khả năng nhất khi nhận sự kiện lỗi CI có log đã lọc, cắt gọn. | Hệ thống / AI | `ai`, `gitci` | M |
| `FR-17` | Trợ lý AI phân rã yêu cầu/mô tả lỗi thành danh sách subtask đề xuất kèm nút 1-click tạo thẻ | Lập trình viên / Lead | `ai`, `board` | M |
| `FR-18` | Hỏi đáp dự án bằng ngôn ngữ tự nhiên trong ChatPanel thời gian thực (có kiểm tra membership) | Lập trình viên / Lead | `ai`, `board` | M |
| `FR-19` | Quét task định kỳ theo hạn, trạng thái, tốc độ hoàn thành và báo rủi ro cho người được giao. | Hệ thống / AI | `ai`, `notification` | S |
| `FR-20` | Cấp Personal Access Token (PAT) và cung cấp cổng MCP Server (SSE) cho IDE (Cursor, Claude Code) | Lập trình viên / AI Agent | `auth`, `ai` | S |
| `FR-21` | Gửi thông báo in-app thời gian thực theo từng người dùng (`/user/queue/notifications`) và quản lý trạng thái đã đọc | Hệ thống / Tất cả | `notification` | M |
| `FR-22` | Xem bảng thống kê tiến độ dự án cơ bản (số task theo trạng thái, tỷ lệ hoàn thành) | Lead / Lập trình viên | `board` | S |

---

## 3. Danh sách Yêu cầu Phi chức năng (`NFR-01` – `NFR-10`, ISO/IEC 25010:2023)

| Mã | Đặc tính ISO/IEC 25010 | Yêu cầu định lượng của DevFlow |
|---|---|---|
| `NFR-01` | Hiệu năng (Performance) | Mục tiêu REST CRUD p95 < 200 ms và tải bảng 200 thẻ < 1,5 giây, kiểm tra với kịch bản tải cố định. |
| `NFR-02` | Khả năng mở rộng (Scalability) | Mục tiêu ≥ 300 người dùng đồng thời trên một instance, trong điều kiện tải và dữ liệu được công bố. |
| `NFR-03` | Tính sẵn sàng (Availability) | Mục tiêu SLO ≥ 99.5%/tháng; cung cấp `/actuator/health` trên management port nội bộ (`8081`) cho liveness/readiness probe; không publish hoặc proxy port này ra Internet |
| `NFR-04` | Bảo mật (Security) | Stateless JWT + `token_version`, BCrypt, HTTPS/TLS 1.2+, Cloudflare Turnstile, Bucket4j rate-limit, HMAC SHA-256 webhook, kiểm tra membership chống IDOR (OWASP Top 10) |
| `NFR-05` | Khả dụng (Usability) | Từ phiên đã đăng nhập đến khi tạo Workspace, Board và thẻ đầu tiên trong < 3 phút, SUS mục tiêu ≥ 75. |
| `NFR-06` | Khả năng truy cập (Accessibility) | Mục tiêu WCAG 2.1 AA, kiểm tra tương phản văn bản thường và thao tác bàn phím thay thế kéo thả. |
| `NFR-07` | Khả năng bảo trì (Maintainability) | 0 vi phạm ranh giới module qua :verifyModuleBoundaries, độ bao phủ unit test nghiệp vụ lõi mục tiêu ≥ 75%. |
| `NFR-08` | Độ tin cậy & Phục hồi (Reliability) | Problem Details (RFC 9457), timeout/retry/circuit breaker cho luồng phù hợp và chế độ deterministic để chạy offline. |
| `NFR-09` | Khả năng khôi phục dữ liệu (Recoverability) | Mục tiêu PostgreSQL PITR với RPO ≤ 15 phút và RTO ≤ 4 giờ, kiểm chứng bằng diễn tập khôi phục. |
| `NFR-10` | Quyền riêng tư & Tuân thủ (Compliance) | Luồng xóa và ẩn danh theo BR-10. Audit ≥ 12 tháng và log JSON có MDC, lọc bí mật và dữ liệu cá nhân là mục tiêu vận hành. |

---

## 4. Quy tắc Nghiệp vụ (`BR-01` – `BR-10`)

| Mã | Nội dung quy tắc nghiệp vụ |
|---|---|
| `BR-01` | Chuẩn hóa email, chặn miền dùng một lần và kiểm tra MX khi được bật. DNS không kết luận được vẫn cho chuyển bước xác thực hộp thư. Token mặc định 24 giờ. GitHub OAuth xác minh email qua GitHub. |
| `BR-02` | Reset mật khẩu tăng token_version. JWT cũ bị từ chối khi kiểm tra phiên bản. Socket đóng sau commit tại instance xử lý. Instance khác chịu giới hạn cache và hạn token. |
| `BR-03` | Người dùng chỉ được xem hoặc thao tác trên Board, Task, AI Q&A và MCP Tool thuộc các Workspace mà họ là thành viên hợp lệ (kiểm tra phía server qua `workspace.membership_check_requested`). |
| `BR-04` | PUT thẻ yêu cầu ETag qua If-Match (thiếu: 428, lệch: 412). PATCH move dùng khóa mức Board (tranh chấp hoặc xung đột: 409). |
| `BR-05` | Xác thực HMAC SHA-256 của GitHub Webhook và khử trùng delivery qua github_webhook_receipts. |
| `BR-06` | Trích mã T- có ba hoặc bốn chữ số, có thể có #. Kiểm tra ranh giới ký tự, bỏ mã 0, chuẩn hóa và phân giải trong Workspace của repository. |
| `BR-07` | Khi bật auto-move, commit liên kết, PR mở hoặc PR merge chuyển tới In Progress, In Review và Done nếu cột phù hợp. Áp dụng điều kiện bỏ qua sự kiện cũ hoặc lặp và quy tắc giữ Done. |
| `BR-08` | Trợ lý AI chỉ đóng vai trò đề xuất, tuyệt đối không tự ý ghi trực tiếp vào bảng cơ sở dữ liệu của `board`; việc tạo task từ phân rã AI bắt buộc có thao tác xác nhận của người dùng. |
| `BR-09` | Trước khi gửi log CI/CD tới nhà cung cấp LLM bên ngoài, hệ thống bắt buộc lọc/che khóa bí mật (token, mật khẩu, API key) và cắt gọn log trong giới hạn kích thước cho phép. |
| `BR-10` | Xác thực lại trước khi xóa tài khoản. Chủ Workspace còn thành viên phải chuyển quyền trước. Workspace cá nhân có thể bị xóa. Board dọn hoặc ẩn danh dữ liệu liên quan sau commit, thông báo cá nhân được xóa theo khóa ngoại. |

---

## 5. Danh mục Use Case (`UC01` – `UC12`)

| Mã | Tên Use Case | Tác nhân chính | Ánh xạ FR |
|---|---|---|---|
| `UC01` | Đăng ký và xác thực email | Khách | `FR-01` |
| `UC02` | Đăng nhập hoặc đặt lại mật khẩu (UC02a), xem hồ sơ và quản lý phiên (UC02b) | Khách (a), người dùng đã đăng nhập (b) | `FR-02`, `FR-03` |
| `UC03` | Tạo Workspace (a), nhận lời mời (b), xóa tài khoản cá nhân (c), quản lý lời mời thành viên (d), mời quản trị viên (e), chuyển quyền sở hữu (f) | Người dùng đã đăng nhập (a–c), ADMIN hoặc OWNER (d), OWNER (e–f) | `FR-04`, `FR-05` |
| `UC04` | Quản lý bảng và cột trạng thái | Thành viên | `FR-06` |
| `UC05` | Tạo, cập nhật, bình luận và kéo thả Task (đồng bộ real-time) | Lập trình viên / Lead | `FR-07`, `FR-08`, `FR-09`, `FR-10`, `FR-11` |
| `UC06` | Tiếp nhận Git Webhook và tự động cập nhật trạng thái Task | Hệ thống Git/CI | `FR-12`, `FR-13`, `FR-14` |
| `UC07` | Tiếp nhận lỗi CI/CD và tự động tóm tắt nguyên nhân gốc bằng AI | Hệ thống Git/CI, AI | `FR-15`, `FR-16` |
| `UC08` | Phân rã yêu cầu thành Subtasks bằng AI và tạo thẻ 1-click | Lập trình viên / Lead | `FR-17` |
| `UC09` | Hỏi đáp ngữ cảnh dự án qua ChatPanel thời gian thực | Lập trình viên / Lead | `FR-18` |
| `UC10` | Truy vấn dự án và lỗi CI từ IDE thông qua MCP Server | AI Coding Agent (IDE) | `FR-20` |
| `UC11` | Nhận thông báo thời gian thực và cảnh báo rủi ro trễ hạn | Lập trình viên / Lead | `FR-19`, `FR-21` |
| `UC12` | Xem bảng thống kê tiến độ dự án | Lead / Lập trình viên | `FR-22` |

---

## 6. Danh mục Màn hình (`SC-01` – `SC-10`)

| Mã | Màn hình | Tệp Frontend tương ứng |
|---|---|---|
| `SC-01` | Đăng nhập | `LoginPage.tsx` |
| `SC-02` | Đăng ký (tích hợp Cloudflare Turnstile & kiểm tra mật khẩu) | `RegisterPage.tsx` |
| `SC-03` | Xác thực Email | `EmailVerificationPage.tsx` |
| `SC-04` | Quên mật khẩu & Đặt lại mật khẩu | `ForgotPasswordPage.tsx`, `ResetPasswordPage.tsx` |
| `SC-05` | Chọn & Tạo Workspace | `WorkspaceSelectionPage.tsx`, `WorkspaceCreatePage.tsx` |
| `SC-06` | Chấp nhận lời mời vào Workspace | `InvitationAcceptPage.tsx` |
| `SC-07` | Bảng Kanban Dự án (kèm bộ lọc, kéo thả, Git/CI badges) | `BoardPage.tsx` |
| `SC-08` | Cửa sổ Chi tiết Task (Mô tả Markdown, Bình luận, Lịch sử, Hoạt động Git/CI) | `TaskDetailModal.tsx` |
| `SC-09` | Khung Trợ lý AI Hội thoại (ChatPanel & Action Card 1-click) | `ChatPanel.tsx` |
| `SC-10` | Trung tâm Thông báo (NotificationBell dropdown) & Cài đặt tài khoản (PAT, Xóa tài khoản) | `NotificationBell.tsx`, Account Settings |

---

## 7. Danh mục Quyết định Kiến trúc (`ADR-001` – `ADR-006`)

| Mã | Quyết định kiến trúc | Trạng thái |
|---|---|---|
| `ADR-001` | Chọn kiến trúc **Modular Monolith** (Java 21 LTS / Spring Boot 3.4.5) thay vì Microservices phân tán | Chấp nhận |
| `ADR-002` | Áp dụng mô hình **Database-per-Module** trên 1 cụm PostgreSQL 17, dùng **Soft Reference UUID** giữa các module | Chấp nhận |
| `ADR-003` | Tự xây dựng xác thực **Stateless JWT + `token_version`** bằng Spring Security thay vì dùng Supabase Auth | Chấp nhận |
| `ADR-004` | Hợp đồng sự kiện qua **In-Process Domain Event Bus (`DevFlowEvent`)** kết hợp Outbox cho Git/CI. Một số truy vấn chỉ đọc dùng API công khai của module | Chấp nhận |
| `ADR-005` | Hợp nhất **AI Service (`ai-impl`)** thành một bộ não duy nhất phục vụ đồng thời Web Chat STOMP và MCP Server | Chấp nhận |
| `ADR-006` | Dùng bộ nhớ đệm in-memory (**Caffeine / Bucket4j**) ở giai đoạn đầu, sẵn sàng chuyển sang **Redis** khi scale nhiều instance; không triển khai Kubernetes | Chấp nhận |
