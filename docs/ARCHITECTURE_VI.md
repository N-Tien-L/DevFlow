# DevFlow — Tài liệu Kiến trúc Hệ thống (Architecture)

> 🌐 **Ngôn ngữ:** **Tiếng Việt** (Dành cho Developer đọc & theo dõi) | [English Version (Best Practices for AI Agents)](ARCHITECTURE.md)
>
> Tài liệu bổ trợ cho `PRODUCT_SPEC_VI.md` / `PRODUCT_SPEC.md`. Đọc tài liệu đó trước để hiểu sản phẩm làm *cái gì* và *tại sao*; tài liệu này tập trung vào *cách thức* hệ thống được cấu trúc.
>
> **Trạng thái:** Phong cách kiến trúc, ranh giới module và tech stack đã được quyết định chính thức (xem Mục 9).

---

## 1. Phong cách Kiến trúc & Lý do Lựa chọn

**Quyết định: Modular Monolith (Monolith theo khối module).** Một codebase duy nhất, một backend service duy nhất có thể deploy độc lập, nhưng bên trong được chia thành các module có ranh giới nghiêm ngặt — không phải một hệ thống microservices phân tán.

**Lý do lựa chọn, dựa trên các ràng buộc thực tế (Nhóm 2 người, thời gian 1 học kỳ, mục tiêu bắt buộc phải ship được sản phẩm thực tế, chạy và deploy hoàn chỉnh):**

| Phương án | Chi phí vận hành | Rủi ro nếu thiếu thời gian | Kết luận |
|---|---|---|---|
| **Modular Monolith** | **Thấp** — 1 pipeline deploy, 1 database chung, không có network overhead giữa các service | **Thấp** — có thể cắt giảm scope bên trong một module mà không làm ảnh hưởng module khác | **Được chọn** |
| **Microservices phân tán** | **Cao** — N pipeline deploy, service discovery, distributed tracing, network failure modes | **Cao** — 1 service chưa xong có thể làm nghẽn toàn bộ hệ thống | Loại bỏ đối với phạm vi đồ án này |

Ưu tiên số một của dự án này là **bàn giao một sản phẩm hoạt động thực tế, có thể deploy và truy cập công khai**, chứ không phải tối đa hóa số lượng microservices được deploy riêng lẻ. Một kiến trúc Modular Monolith vẫn thể hiện đầy đủ tư duy hướng dịch vụ (**Service-Oriented Thinking**) — ranh giới module rõ ràng, hợp đồng giao tiếp tường minh, và có lộ trình bóc tách rõ ràng — mà không phải gánh chịu rủi ro phức tạp của hệ thống phân tán mà 2 người khó có thể kiểm soát trong 1 học kỳ.

**Điểm cốt lõi khiến hệ thống này mang tính "Hướng dịch vụ" thay vì là một Monolith thông thường:** Các module **tuyệt đối không bao giờ gọi trực tiếp vào code nội bộ của nhau**. Toàn bộ giao tiếp liên module đều đi qua một **In-Process Event Bus** (hàng đợi sự kiện nội bộ). Đây chính là ranh giới kỹ thuật giúp bất kỳ module nào sau này cũng có thể dễ dàng được bóc tách thành một microservice độc lập mà không cần sửa code của các module còn lại — xem [Mục 8](#8-lộ-trình-mở-rộng--bóc-tách-module).

---

## 2. Bản đồ Module (Module Map)

```mermaid
graph TD
    subgraph Clients["Các loại Client"]
        WC["Web Client (React SPA)"]
        AGENT["AI Coding Agent (Cursor / Claude Code)"]
        GITCI["Git / CI Provider (GitHub / GitLab)"]
    end

    subgraph API["Tầng API (API Layer)"]
        REST["REST API"]
        WS["Chat WebSocket Gateway"]
        MCP["MCP Server"]
    end

    subgraph Backend["Backend Service — Modular Monolith (Spring Boot)"]
        AUTH["Auth Module"]
        BOARD["Board Module"]
        GITMOD["Git & CI Module"]
        AI["AI Service Module"]
        NOTIF["Notification Module"]
        BUS[("Event Bus — In-process Pub/Sub")]
    end

    DB[("PostgreSQL")]

    WC --> REST
    WC --> WS
    AGENT --> MCP
    GITCI --> REST

    REST --> AUTH
    REST --> BOARD
    REST --> GITMOD
    REST --> AI
    REST --> NOTIF
    WS --> AI
    MCP --> AI

    AUTH <--> BUS
    BOARD <--> BUS
    GITMOD <--> BUS
    AI <--> BUS
    NOTIF <--> BUS

    AUTH --> DB
    BOARD --> DB
    GITMOD --> DB
    AI --> DB
    NOTIF --> DB
```

Cả 3 nhóm client (Web App, AI Coding Agent, Git/CI Provider) đều đi qua tầng API. Không một client và không một module nào được phép chọc thẳng vào dữ liệu nội bộ của module khác — mọi dữ liệu xuyên biên giới đều phải đi qua Event Bus.

---

## 3. Trách nhiệm của Từng Module

| Module | Sở hữu & Quản lý | Tuyệt đối KHÔNG sở hữu |
|---|---|---|
| **Auth** | Tài khoản, Workspace, Quyền thành viên, Phân quyền bảo mật | Dữ liệu Task / Board |
| **Board** | Board, Cột trạng thái, Card/Task, Assignee, Hạn chót, Comment, Lịch sử thao tác | Dữ liệu Git/CI, Logic phân tích AI |
| **Git & CI** | Tiếp nhận Webhook Git, liên kết Commit/PR với Task, Tiếp nhận log lỗi CI | Giao diện hiển thị Task, Logic tóm tắt AI |
| **AI Service** | Phân rã task từ mô tả, Hỏi đáp dự án tự nhiên, Tóm tắt lỗi CI/CD — là "bộ não chung" duy nhất cho cả Chat UI và MCP Server | Ghi trực tiếp vào DB của Board (AI chỉ yêu cầu thay đổi qua Domain Events, không sở hữu bảng của Board) |
| **Notification** | Chuyển phát thông báo (In-app, Push), Cảnh báo rủi ro deadline | Quyết định *thế nào là rủi ro* — logic đó thuộc về AI Service hoặc Board; Notification chỉ làm nhiệm vụ gửi |

**Tại sao AI Service là 1 module duy nhất mà không tách rời theo từng tính năng:** Việc phân rã task, hỏi đáp Q&A và tóm tắt CI đều dựa trên cùng một năng lực nền tảng (LLM suy luận trên ngữ cảnh dự án) và được tiêu thụ bởi 2 client khác nhau (Chat UI và MCP Server). Việc chia nhỏ sẽ dẫn tới trùng lặp logic prompt và xử lý giữa 2 kênh truy cập — xem `PRODUCT_SPEC_VI.md` Mục 9.

---

## 4. Hợp đồng Giao tiếp — Event Bus (Domain Events)

Các module xuất bản (publish) và đăng ký nhận (subscribe) các sự kiện có kiểu rõ ràng (`record` implements `DevFlowEvent`). Bảng dưới đây là hợp đồng chuẩn mực:

| Tên Event | Xuất bản bởi | Nhận bởi | Dữ liệu Payload (Khái niệm) |
|---|---|---|---|
| `workspace.membership_check_requested` | Board (yêu cầu đồng bộ) | Auth | correlation id, actor id, workspace id; Auth ghi đúng một quyết định membership trước khi publish trả về; không xử lý bất đồng bộ |
| `task.references_resolve_requested` | Git & CI (yêu cầu đồng bộ) | Board | binding workspace, tập khóa task chuẩn hóa giới hạn, correlation id; trả về đúng một phản hồi bất biến đầy đủ key/UUID/tính hợp lệ; Board giữ share lock trên board/task xuyên suốt transaction receipt; không gắn danh tính user |
| `task.references_removed` | Board (trong transaction xoá task/board) | Git & CI, AI Service | từng lô tối đa 100 UUID task; Git & CI xoá liên kết và khôi phục cột tương thích trong cùng transaction; AI Service xoá cờ rủi ro deadline và dòng tốc độ hoàn thành của các task đó trong cùng transaction (T-037); không chứa PII. Ở split stack, event đi qua outbox, hai consumer dọn sau khi commit và lưu lại các ID, còn Git event chưa gửi được giữ nguyên |
| `task.created` | Board | AI Service, Notification | taskId, projectId (workspace id), boardId, columnId, description, eventId, correlationId, actorId, occurredAt |
| `task.status_changed` | Board (chuyển thủ công hoặc do Git kích hoạt) | Notification, AI Service | taskId, boardId, workspaceId, sourceColumnId, destinationColumnId, oldStatus/newStatus (tên cột), oldStatusCategory/newStatusCategory, cause (manual / git), eventId, correlationId, actorId (có thể null với tự động hóa hệ thống), occurredAt |
| `git.commit_linked` | Git & CI | Board | task id, commit sha, repo (owner/name), username GitHub author hợp lệ hoặc null, occurredAt từ commit provider |
| `git.pr_opened` / `git.pr_merged` | Git & CI | Board, Notification | task id, PR url, repo, occurredAt, actorId (UUID user DevFlow của người mở/merge PR, có thể null) |
| `git.task_activity_changed` | Git & CI (sau commit, T-026) | Board | eventId, workspaceId, repositoryId, lô giới hạn tối đa 100 taskId, kind (`COMMIT_LINKED` / `PR_UPDATED` / `CI_UPDATED`), occurredAt; tín hiệu best-effort kích hoạt STOMP `CARD_UPDATED` (`changedFields=["gitActivity"]`) từ Board mà không chiếm write lock Board |
| `ci.failure_detected` | Git & CI | AI Service | Event ID ổn định, UUID attempt nội bộ, repository/workspace ID, provider run/attempt, commit SHA, thời điểm và tham chiếu log đã lọc |
| `ci.failure_log_read_requested` | AI Service | Git & CI | Yêu cầu đồng bộ kèm provenance của event đã lưu hoặc quyền thành viên workspace hiện tại, trả đoạn log đã lọc trong giới hạn byte hoặc trạng thái |
| `ci.failure_summarized` | AI Service | Board, Notification | pipeline id, summary text, related task id (if resolved) |
| `ci.analysis_finished` | AI Service | Notification | workspace id, pipeline id, các task liên kết, kết quả, lỗi có lặp lại không. Không chứa nội dung. Notification giữ thông báo của `ci.task_failed` đến khi có event này hoặc quá 5 phút |
| `risk.deadline_flagged` | AI Service (quét rủi ro deadline mỗi giờ, T-037) | Notification | task id (`sprintId` hiện luôn null), lý do theo mẫu cố định không chứa dữ liệu người dùng, mức độ LOW/MEDIUM/HIGH và danh sách tuỳ chọn `reasons` gồm mã cố định kèm số giờ. Mã lấy từ cùng bộ luật với nhãn rủi ro; lượt quét đọc thêm ưu tiên, điểm và trạng thái bị chặn từ Board, CI từ Git & CI. Bên nhận chấp nhận event có hoặc không có danh sách, nên trên split stack triển khai Notification trước, rồi Board và Git & CI, rồi AI. Khi rollback thì lùi AI cùng Board, và lùi Notification sau cùng: bản AI cũ không đọc được task sắp hạn từ Board mới hơn, còn bản Notification cũ quarantine event có danh sách. Chỉ publish sau khi transaction ghi cờ vào `ai_deadline_risk_flags` đã commit, ngoài mọi transaction; listener của Notification (`@TransactionalEventListener(AFTER_COMMIT, fallbackExecution = true)`) báo cho người được giao và người theo dõi: HIGH gửi ngay, LOW và MEDIUM chờ ở `deadline_risk_pending` rồi gộp thành một thông báo mỗi ngày kiểu `risk.deadline_digest` (kiểu thông báo, không phải event). Tối đa một lần cho mỗi task, người được giao, mức độ và hạn chót; best effort, không có outbox |
| `user.account_deleted` | Auth (trong transaction xoá tài khoản) | Board, GitCI (Notification, AI Service: xem ghi chú) | userId, occurredAt — **không mang PII**. Board đặt `tasks.assignee_id` = NULL và thay tác giả comment / actor audit bằng `DeletedUser.ID` (hiển thị "Người dùng đã xoá"), giữ nguyên nội dung nhóm; GitCI đặt NULL các cột người dùng của `ci_failure_resolutions` trong cùng transaction; thông báo của user bị xoá theo FK recipient `ON DELETE CASCADE` của bảng `notifications` (T-040A); AI Service chưa có lịch sử hội thoại theo user (TODO khi có). Board ghi job dọn dữ liệu bền vững trong cùng transaction rồi chạy sau commit, lỗi thì thử lại có backoff (`board_account_cleanup_jobs`); write path của Board và việc dọn tuần tự hoá qua advisory lock theo user. Consumer phải idempotent (T-009) |
| `workspace.deleted` | Auth (trong transaction xoá) | Board, AI Service | workspaceId, deletedByUserId, occurredAt. Board xoá các board của workspace (cascade column, task, comment, tag) và các dòng audit của workspace đó, qua cùng cơ chế job bền vững (T-009). AI Service xoá cờ rủi ro deadline và dòng tốc độ hoàn thành của workspace, đồng bộ trong chính transaction xoá (T-037) |

T-022 cũng tiêu thụ `workspace.deleted` đồng bộ trong Git & CI: xoá repository của workspace sẽ cascade các dòng Git, bảng liên kết và receipt trong chính transaction xoá. Board sở hữu `tasks.task_number`, cột bất biến `key_workspace_id` và `board_task_key_counters` (V15). PostgreSQL cấp phát số nguyên tử trên mỗi lệnh insert task; bảng counter giữ tombstone không gian tên để việc xoá task không bao giờ tái sử dụng số cũ. Khóa task trên REST hiển thị từ `T-001` đến `T-9999`. Mọi thao tác di chuyển task/cha xuyên workspace đều bị từ chối. Git & CI sở hữu hai bảng liên kết trong V16 (`git_commit_task_links`, `git_pull_request_task_links`); UUID task giữ nguyên là tham chiếu mềm, không có FK/quan hệ JPA xuyên module. Liên kết scalar cũ được backfill với nguồn `LEGACY`; luồng ingest mới dùng `MESSAGE`/`TITLE`/`BRANCH`. Cột scalar `task_id` chỉ phản chiếu khi có đúng một liên kết. Ticket này không phát business event `git.*` và không tự chuyển trạng thái task.

**Xác định actor cho thông báo Git:** Notification loại người có `actorId` trong event và không suy ra actor Git từ `SecurityContext` của request. `actorId = null` nghĩa là chưa biết người thực hiện, nên chưa thể loại thông báo cho chính người đó một cách tin cậy. Các constructor Git event cũ vẫn tương thích và đặt trường này là null. Git & CI điền `actorId` (T-049): `sender.id` của webhook (chỉ người dùng, `sender.type = User`) được lưu trên dòng outbox của PR; khi outbox phát `git.pr_opened` / `git.pr_merged`, id này được tra qua `AuthApi.findUserIdByGitHubId` và `AuthApi.isWorkspaceMember` ra user DevFlow đã mở/merge PR, không bao giờ là tác giả PR. Sender chưa liên kết, không thuộc workspace, là bot, thiếu hoặc sai định dạng, và mọi lỗi tra cứu đều giữ `actorId = null`; lỗi tra cứu không chặn hay nhân đôi delivery (metric `devflow.gitci.actor_resolution`). GitHub id chỉ nằm trong `git_domain_event_outbox.actor_github_id`, không đưa vào event, API response hay log.

**Delivery Git event (T-023):** GitCI ghi receipt, Git row, association và `git_domain_event_outbox` (V17) trong cùng transaction. Commit/task mới tạo một `git.commit_linked`; PR chỉ phát opened khi action `opened` tạo row mới, merged khi action `closed` đưa trạng thái từ chưa merge sang `MERGED`. Không phát bù lịch sử, không phát khi chỉ sửa metadata/reopen/đóng chưa merge, stale hoặc replay. MERGED là trạng thái cuối. Timestamp PR lấy `created_at`/`merged_at`, fallback `updated_at` khi thiếu/null; timestamp chuyên biệt sai ở action tương ứng làm rollback toàn delivery. `actorId` là user DevFlow đã liên kết với sender của webhook nếu user đó là thành viên workspace (T-049), ngược lại là null. Payload không chứa email, message/title, raw webhook hay secret.

Worker claim tối đa 10 row mỗi lô (`devflow.gitci.outbox.batch-size`, mặc định `10`) bằng `FOR UPDATE SKIP LOCKED`, commit lease 120 giây (`devflow.gitci.outbox.lease-seconds`, kiểm tra `>= batchSize * 6s` theo T-047) kèm token, gia hạn lease của lô trước khi phát từng row, rồi gọi `ApplicationEventPublisher` ngoài transaction ingest/claim. Worker kiểm tra quyền sở hữu/trạng thái xoá trước khi phát và rào chắn hoàn tất/thử lại theo token. Tối đa 8 lần thử, exponential backoff có jitter, trạng thái `FAILED`, các endpoint requeue có audit cho workspace-admin (`GET /api/v1/gitci/workspaces/{workspaceId}/outbox/failed`, `POST .../failed/{eventId}/requeue`, `POST .../failed/requeue`) và cơ chế thu hồi lease hết hạn bảo đảm at-least-once khi có sự cố. Crash sau publish có thể phát lại cùng payload bất biến; Notification dùng khóa dedup ổn định. `PUBLISHED` chỉ xác nhận bus đồng bộ đã trả về, không bảo đảm mọi lỗi consumer tự bắt đều được retry; consumer cần metric lỗi riêng. T-024 áp dụng thay đổi idempotent trong transaction Board riêng và ngăn lùi trạng thái khi giao nhận đảo thứ tự.

Task/board deletion dọn outbox qua `task.references_removed` trong transaction xóa; repo/workspace dùng cascade. Task vẫn có thể bị xoá trong cửa sổ giữa bước kiểm tra của worker và bước publish, nên consumer phải chịu được task không còn tồn tại. Tác vụ dọn dẹp (`clean()`) xoá tối đa 1.000 dòng `PUBLISHED` quá 7 ngày (`published-retention-days`), cảnh báo các dòng `FAILED` quá 1 ngày (`failed-alert-after-days`, gauge `devflow.gitci.outbox.failed.aged` + log `WARN` + counter `failed_alert`) trước khi xoá các dòng `FAILED` quá 30 ngày (`failed-retention-days`, T-047). Commit uniqueness và trạng thái cuối PR tiếp tục ngăn tạo lại sau retention. Công tắc dừng worker giữ enqueue hoạt động. Chi tiết rollout, metric và requeue ở [hướng dẫn vận hành T-023](xuan/13_phat_su_kien_git_operations.md).

**Quy tắc:** theo hướng dẫn workspace đang áp dụng, giao tiếp liên module chỉ dùng typed event kế thừa `DevFlowEvent`; không gọi trực tiếp public interface hoặc import nội bộ của module khác. Event yêu cầu/quyết định đồng bộ phải chạy trên thread publish, trả đúng một quyết định và từ chối an toàn nếu không có phản hồi hợp lệ. Các event thông báo nghiệp vụ vẫn là typed event thông thường.

**Tự động chuyển cột theo Git (T-024):** V18 snapshot `workspaceId` trong outbox GitCI (kèm `ix_git_outbox_claim_token` để gia hạn lease theo batch trước mỗi row phát đi); UUID row là `eventId` ổn định, `repositoryId` lấy từ row đã claim. Constructors Git record cũ giữ provenance null và không được phép kích hoạt mutation Board. Listener đồng bộ gọi transaction REQUIRES_NEW (6 giây), khóa Board và kiểm tenant, receipt, mốc manual trước khi chuyển tiến độ theo category: commit → IN_PROGRESS, PR opened → IN_REVIEW, merge → DONE. Chỉ các lỗi tạm thời (cột đầy `TARGET_FULL`, lock/statement timeout, lỗi DB) và xung đột payload (`EVENT_CONFLICT`) mới ném lỗi về retry queue GitCI hiện có. Các kết quả cố định trả về bình thường để không chặn listener khác (như Notification) và không đốt retry outbox: `DISABLED` (tắt cờ), `INVALID_EVENT` và `TENANT_MISMATCH` bỏ qua không ghi receipt; `SKIPPED_TARGET_MISSING` và `SKIPPED_TARGET_AMBIGUOUS` ghi terminal receipt. Công tắc `devflow.board.git.auto-transition-enabled` mặc định false.

Board sở hữu `board_git_event_receipts` và `tasks.last_manual_status_changed_at`. ID/fingerprint chống replay cả sau khi người dùng mở lại task; cùng ID khác payload bị từ chối. Git occurredAt cũ hơn hoặc bằng mốc đổi cột tay bị bỏ qua; reorder cùng cột không cập nhật mốc này. V18 backfill bảo thủ task cũ từ updated_at. Mutation, vị trí, audit MOVE/GIT actor hệ thống null/sourceEventId và receipt commit/rollback cùng nhau. Task event và CARD_MOVED dùng lại publisher best effort sau commit; chưa thêm durable Board outbox. Xem [vận hành T-024](xuan/14_tu_dong_chuyen_trang_thai_task_operations.md) và [kết quả kiểm chứng](xuan/14_tu_dong_chuyen_trang_thai_task_results.md).

**Tiếp nhận lỗi CI và phát sự kiện bền vững (T-025):** V19 lưu từng attempt workflow đã hoàn tất độc lập. Attempt lỗi và job tải log commit cùng webhook receipt đã xác thực. Việc tải log từ GitHub Actions và lọc bí mật chạy ngoài transaction DB. Đoạn log `READY` và bản ghi outbox `ci_failure_event_outbox` commit nguyên tử cùng nhau. Worker phát `ci.failure_detected` theo cơ chế at-least-once với event ID ổn định. Event tra cứu log đồng bộ xác minh provenance của detection đã lưu hoặc kiểm tra thành viên workspace qua Auth; các constructor cũ giữ tương thích nguồn nhưng không cấp quyền đọc log. Xem [hướng dẫn vận hành T-025](xuan/15_tiep_nhan_loi_ci_operations.md).

**Huy hiệu Git & CI trên Task và tín hiệu realtime (T-026):** V24 bổ sung cột `pull_requests.head_sha` (đã xác thực) và `head_sha_updated_at` để các lần chạy CI trên commit đầu PR liên kết chính xác tới task gắn với PR đó mà không dựa vào tên nhánh dễ thay đổi hay để các cập nhật metadata PR ghi đè commit mới hơn. Các cập nhật PR không chuyển trạng thái, lượt CI hoàn tất và các lượt chuyển Board bị bỏ qua/cột đầy WIP phát sự kiện best-effort `git.task_activity_changed` sau commit; `BoardGitActivityRealtimeListener` ánh xạ danh sách taskId theo workspace thành frame STOMP `CARD_UPDATED` (`changedFields=["gitActivity"]`) để client chỉ tải lại badge của các thẻ bị ảnh hưởng.

**Delivery của task event:** Board chụp trạng thái task thành event snapshot bất biến và chỉ publish `task.created` / `task.status_changed` sau khi transaction database commit. Sắp xếp task trong cùng một column không đổi status và không phát `task.status_changed`. Event bus Spring chạy trong process và đồng bộ; event không được lưu bền khi process lỗi, không bảo đảm FIFO giữa các commit đồng thời và không tự retry. Cần một thay đổi riêng về transactional outbox và consumer idempotent trước khi dùng các event này kích hoạt side effect không được phép mất.

---

## 5. Tầng API (API Layer)

Hệ thống cung cấp 3 cổng truy cập, tất cả đều được hỗ trợ bởi cùng một hệ thống module nền tảng bên dưới — không trùng lặp logic nghiệp vụ:

- **REST API:** Phục vụ Web Client và webhook Git/CI cho các thao tác CRUD và nghiệp vụ:
  - **Auth (`/api/v1/auth`):** `POST /register`, `/verify-email`, `/resend-verification`, `/forgot-password`, `/reset-password`, `/login`, `/refresh`; `GET`/`DELETE /me`; `GET`/`POST /workspaces`, `GET /workspaces/{workspaceId}/members`, `PATCH /workspaces/{workspaceId}/members/{memberId}/role`, `DELETE /workspaces/{workspaceId}/members/{memberId}`, `POST /workspaces/{workspaceId}/transfer-ownership`; lời mời workspace (`POST`/`GET`/`DELETE /workspaces/{workspaceId}/invitations`, `POST /invitations/accept`); personal access token (`POST`/`GET`/`DELETE /tokens`); GitHub OAuth tuỳ chọn khi `GITHUB_OAUTH_ENABLED=true` (`GET /providers`, `POST /oauth/github/{authorize,link,reauth}`, `GET /oauth/github/callback`, `POST /oauth/exchange`, `GET /me/sign-in-methods`, `DELETE /identities/github`).
  - **Board (`/api/v1`):** board (`POST /boards`, `GET /workspaces/{workspaceId}/boards`, `GET`/`PATCH`/`DELETE /boards/{boardId}`), cột (`POST`/`GET /boards/{boardId}/columns`, `GET`/`PATCH`/`DELETE /columns/{columnId}`, `PATCH /columns/{columnId}/reorder`), task & bình luận (`POST`/`GET /columns/{columnId}/tasks`, `GET`/`PUT`/`DELETE /tasks/{taskId}`, `PATCH /tasks/{taskId}/move`, `GET`/`POST /tasks/{taskId}/comments`), cùng các endpoint phân tích và lịch sử chỉ đọc từ bảng Board (T-052):
    - `GET /api/v1/boards/{boardId}/progress?days=14` (tỷ lệ hoàn thành toàn board, số lượng theo trạng thái/độ ưu tiên/cột, tổng quá hạn/chưa giao, và chuỗi theo ngày tạo/hoàn thành/tự động hóa Git trong `7..90` ngày UTC; transaction chỉ đọc sau khi kiểm tra membership và rate limit riêng theo actor).
    - `GET /api/v1/boards/{boardId}/activity?page=0&size=20` và `GET /api/v1/tasks/{taskId}/activity?page=0&size=15` (lịch sử hoạt động phân trang an toàn quyền riêng tư từ `board_audit_events`, hỗ trợ actor `MANUAL`, `GIT` và `DeletedUser.ID` theo GDPR, đồng thời ẩn `client_ip` và `correlation_id`).
    - **Kiểm soát đồng thời HTTP:** `PUT /api/v1/tasks/{taskId}` yêu cầu header `If-Match: "task-{id}-v{version}"` (khóa lạc quan trên `tasks.version`). Thiếu header trả `428 Precondition Required` (`PRECONDITION_REQUIRED`), lệch ETag trả `412 Precondition Failed` (`TASK_CHANGED`). `PATCH /api/v1/tasks/{taskId}/move` dùng khóa mức Board; khi tranh chấp trả `409 Conflict` (`BOARD_BUSY` hoặc `DATA_CONFLICT`).
  - **Git & CI (`/api/v1/gitci`):** webhook GitHub (`POST /api/v1/gitci/webhook/github`), vận hành outbox cho workspace-admin (`GET /workspaces/{workspaceId}/outbox/failed`, `POST .../failed/{eventId}/requeue`, `POST .../failed/requeue`), và các endpoint chỉ đọc theo workspace từ bảng GitCI (T-026):
    - `GET /api/v1/gitci/workspaces/{workspaceId}/task-summaries?taskIds=...` (gộp tối đa 50 UUID task phân biệt mỗi lần gọi; trả về tóm tắt huy hiệu commit/PR/CI với allowlist URL GitHub chuẩn và rate limit theo actor).
    - `GET /api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/activity` (danh sách giới hạn commit, PR và lượt chạy CI mới nhất cho modal chi tiết task).
    - *Ghi chú legacy:* `POST /api/v1/gitci/webhooks/git` và `POST /api/v1/gitci/webhooks/ci` vẫn là stub chưa triển khai (`501 Not Implemented`) và không nằm trong hợp đồng API chính.
  - **Notification (`/api/v1/notifications`):** `GET /`, `GET /unread-count`, `PATCH /{id}/read`, `POST /read-all`.
  - **AI (`/api/v1/ai`):** `POST /task-breakdown`, `POST /project-query`.
    - `GET /features` cho biết tính năng AI nào đang bật. `GET /project-home`, `POST /project-questions` và `POST /project-questions/explanation` trả lời thành viên workspace từ dữ liệu của Board và GitCI. Quy tắc đọc câu hỏi; mô hình chỉ đổi câu hỏi lạ thành bộ lọc hoặc diễn giải số liệu sprint. Khi `DEVFLOW_AI_PROJECT_ASK_ENABLED=false`, ba đường dẫn sau trả `404`.
    - `POST /plans` biến một yêu cầu thành các thẻ để duyệt: trả về thẻ giống đã có (tìm không cần mô hình), một đến ba câu hỏi khi yêu cầu mơ hồ, hoặc các thẻ đề xuất. Board tạo các thẻ đã duyệt qua `POST /boards/{boardId}/planned-tasks`, tạo hết hoặc không tạo thẻ nào; gửi lại cùng `planId` không tạo trùng. Khi `DEVFLOW_AI_PLANNING_ENABLED=false`, `/plans` trả `404` và cách chia việc cũ được giữ.
    - `GET /tasks/{taskId}/blockers` cho biết thẻ bị chặn bởi gì từ dữ liệu của Board và GitCI, không dùng mô hình. `GET` và `POST /tasks/{taskId}/saved-summary` đọc và tạo một bản tóm tắt cho mỗi thẻ và ngôn ngữ, dùng chung cho mọi thành viên; mô hình chỉ được gọi khi thẻ đã thay đổi. Khi `DEVFLOW_AI_TASK_HELP_ENABLED=false`, các đường dẫn này trả `404`.
- **Chat & Realtime WebSocket Gateway (STOMP):** Kênh trao đổi thời gian thực cho Chat Assistant (`/app/chat`, `/app/chat/cancel` → `/user/queue/chat`), đồng bộ bảng Kanban trực tiếp (`/topic/boards/{boardId}`), và thông báo người dùng (`/user/queue/notifications`). Gọi vào AI Service tương tự như MCP. Máy chủ không lưu hội thoại: web gửi kèm múi giờ và tối đa ba lượt trước đã xong cùng câu hỏi. AI coi các lượt đó là văn bản không đáng tin và không dùng làm bằng chứng cho câu trả lời.
- **MCP Server (Model Context Protocol):** Adapter giao tiếp nhẹ xuất bản năng lực phân tích của AI Service cho các AI Coding Agent trong IDE (Cursor, Claude Code). Sử dụng chung các hàm nội bộ của AI Service như Chat Gateway.
  - **Transport và xác thực:** SSE (`GET /sse`, `POST /mcp/message`), chỉ nhận personal access token (T-038). Mỗi tool chạy với danh tính chủ token, mỗi session gắn với người đã mở nó (T-035).
  - **Tools:** `queryProject(projectId, question, timeZone?)` (hỏi đáp dự án: bộ luật của khung hỏi dự án trả lời trước, chỉ gọi mô hình khi bộ luật không hiểu câu hỏi), `lookupCiFailure(workspaceId, pipelineId)` (bản tóm tắt lỗi CI đã lưu của workspace đó), `getMyTasks(workspaceId?)` (các task đang mở được giao cho người gọi), `getTask(workspaceId, task)` (một task theo mã hoặc ID, không gọi mô hình; nội dung do người dùng viết nằm giữa hai dấu dữ liệu và đã che secret) và `lookupTaskFailure(workspaceId, taskId)` (bản tóm tắt lỗi CI mới nhất của một task). Tool nào nhận workspace id đều kiểm tra membership trước.
  - **Lỗi:** có mã và không lộ nội dung (`UNAUTHENTICATED`, `FORBIDDEN`, `NOT_FOUND`, `INVALID_INPUT`, `RATE_LIMITED`, `UNAVAILABLE`). Hướng dẫn cấu hình client: [MCP_CLIENT_SETUP.md](MCP_CLIENT_SETUP.md).

---

## 6. Tầng Dữ liệu (Data Layer)

Một cơ sở dữ liệu **PostgreSQL** dùng chung duy nhất cho MVP. Tuy nhiên, về mặt khái niệm, mỗi module sở hữu độc quyền tập bảng của riêng mình (ví dụ: Board sở hữu bảng `tasks`, `boards`; Auth sở hữu `users`, `workspaces`). Việc phân chia rõ quyền sở hữu bảng giúp quá trình tách database riêng cho từng microservice (nếu cần sau này) diễn ra hoàn toàn cơ học mà không cần đập đi thiết kế lại.

**Bảng của AI Service:** `ai_ci_summaries` (T-031/T-035), cùng `ai_task_completions` và `ai_deadline_risk_flags` (T-037, phát hiện rủi ro deadline). Hai bảng T-037 giữ id thô của Board/Auth, không có khoá ngoại. `ai_task_completions` giữ một dòng cho mỗi task đang ở cột DONE, ghi từ các sự kiện `task.status_changed` đã commit và purge sau 30 ngày; nó cho biết tốc độ hoàn thành gần đây của từng workspace. `ai_deadline_risk_flags` giữ mức độ cao nhất đã publish cho mỗi `(task_id, due_date, assignee_id)`, nên một upsert có điều kiện quyết định có publish `risk.deadline_flagged` hay không. Cờ bị purge khi hạn chót đã qua hơn 4 ngày (cửa sổ quá hạn 3 ngày của lượt quét cộng một ngày dự phòng). Lượt quét đọc ứng viên qua `BoardApi.findOpenAssignedTasksDueBetween`; xoá task (`task.references_removed`) xoá luôn các dòng AI của task đó trong cùng transaction. Chi tiết: [DATABASE_DESIGN_VI.md](DATABASE_DESIGN_VI.md) mục 3.4.

---

## 7. Hạ tầng & Triển khai (Deployment & Infra)

- **Môi trường Local / Dev:** Sử dụng **Docker Compose** — chạy đồng thời backend, frontend, PostgreSQL, Prometheus, Grafana trong một file `docker-compose.yml`. `frontend/nginx.conf` truyền `X-Real-IP`, `X-Forwarded-For` (`$proxy_add_x_forwarded_for`) và `X-Forwarded-Proto` (`$scheme`) trên `/api/`, `/api/v1/gitci/webhook/github`, `/api/v1/auth/oauth/github/callback`, `/ws`, `/sse` và `/mcp/`.
- **Ranh giới tin cậy IP client (T-046):** `server.forward-headers-strategy=native` kích hoạt `RemoteIpValve` của Tomcat với `server.tomcat.remoteip.internal-proxies` chỉ khớp loopback, mạng riêng RFC 1918, link-local và dải nội bộ PaaS RFC 6598 (`100.64.0.0/10`). Peer công khai không tin cậy không thể giả mạo `X-Forwarded-For` để vượt rate limit theo IP (`WebhookQuota`, `RateLimitingInterceptor`, `PersonalAccessTokenAuthenticationFilter`).
- **Môi trường Production:** Deploy backend service + frontend lên các nền tảng PaaS tinh gọn (như Render, Railway, hoặc Fly.io) đi kèm PostgreSQL managed addon. Điều này thỏa mãn yêu cầu của môn học về một ứng dụng thực tế có thể truy cập từ Internet mà không phát sinh chi phí vận hành phức tạp của Kubernetes.
- **Khả năng Giám sát (Observability):** Prometheus + Grafana chạy như các service Compose thông thường, scrape dữ liệu trực tiếp từ endpoint Actuator của Spring Boot. Actuator chạy trên một management port nội bộ riêng (`MANAGEMENT_PORT`, mặc định 8081), không publish và không proxy: port API public và nginx không phục vụ đường `/actuator` nào, nên metrics và chi tiết health (vốn nêu tên thành phần lỗi khi có sự cố) chỉ nằm trong mạng nội bộ (T-050).
- **Luồng xử lý request & Kết nối CSDL (T-050):** Tomcat xử lý HTTP request trên Java 21 virtual threads (`SPRING_THREADS_VIRTUAL_ENABLED`, mặc định `true`); các pool có chủ đích giới hạn tải (AI chat stream, tóm tắt CI, tải log CI, quét rủi ro deadline, gửi mail, tra cứu DNS GitHub, STOMP) giữ platform thread làm back-pressure. Hikari pool (`DB_POOL_SIZE` mặc định `20`, `DB_CONNECTION_TIMEOUT_MS` mặc định `5000`) kiểm soát tải đồng thời vào PostgreSQL; khi cạn kết nối sẽ trả `503 DATABASE_BUSY` kèm `Retry-After` (và luôn giữ `spring.jpa.open-in-view: false`, không giữ connection qua các lời gọi mạng ngoại vi).

*Ghi chú về Kubernetes:* Nhóm đã có kinh nghiệm thực tế với K8s nhưng chủ động không sử dụng ở đồ án này. Kubernetes sinh ra để điều phối *nhiều microservices độc lập cần scale riêng biệt*, việc áp dụng K8s cho một hệ thống Modular Monolith chỉ làm tăng diện tích vận hành mà không mang lại lợi ích tương xứng cho đồ án 1 học kỳ.

---

## 8. Lộ trình Mở rộng — Bóc tách Module (Extracting a Module)

Đây là luận điểm kỹ thuật quan trọng minh chứng cho tính "Thiết kế có khả năng mở rộng" (Designed to Scale) khi bảo vệ đồ án. Ví dụ: Bóc tách **AI Service** thành một microservice độc lập khi tải tăng cao:

1. AI Service vốn dĩ chỉ giao tiếp qua Event Bus và Public Interface hẹp — không có bất kỳ module nào chọc trực tiếp vào code nội bộ của nó.
2. Thay thế `ApplicationEventPublisher` (In-process bus) bằng một Message Broker thực thụ (như RabbitMQ hoặc Kafka) cho các sự kiện mà AI Service lắng nghe và phát ra. Code nghiệp vụ của các module khác hoàn toàn không phải sửa đổi.
3. Chuyển source code của module `ai-impl` thành một project deploy riêng, trỏ tới Message Broker thay vì in-process bus.
4. Tầng API (Chat Gateway và MCP Server) chuyển lời gọi từ in-process Java method call sang REST / gRPC call — đây là điểm thay đổi duy nhất.

Vì module chưa từng phụ thuộc trực tiếp vào ruột của module khác, việc bóc tách này chỉ tác động tới cấu hình Event Bus và Adapter ở API Layer, không làm ảnh hưởng tới logic nghiệp vụ của Board, Auth, hay Notification.

---

## 9. Công nghệ Lựa chọn (Tech Stack)

**Ngôn ngữ Backend: Java 21 LTS.** Lựa chọn có chủ đích để chuẩn hóa kiến thức thực tập/công việc chuyên nghiệp với Java/Spring. Spring Boot 3.4.5 hoàn toàn phù hợp với mô hình Modular Monolith (phân tách ranh giới bằng Gradle Subprojects + Dependency Injection, In-process Pub/Sub bằng `ApplicationEventPublisher`).

| Thành phần | Lựa chọn | Lý do |
|---|---|---|
| Runtime & Backend Framework | **Java 21 LTS, Spring Boot 3.4.5** | Tiêu chuẩn công nghiệp cho Java backend có virtual threads; gom chung REST, WebSocket, DI, Security, Observability trong 1 framework |
| Database | **PostgreSQL 17** qua **Spring Data JPA** (Hibernate) & Flyway | Thân thuộc, mạnh mẽ, quan hệ dữ liệu chuẩn và migration DDL có giao dịch |
| REST API | Spring Web (MVC) | Tích hợp sẵn trong Spring Boot |
| Chat WebSocket | Spring WebSocket (STOMP) | Tích hợp sẵn, đơn giản, hỗ trợ pub/sub topic dễ dàng |
| In-Process Event Bus | Spring `ApplicationEventPublisher` / `@EventListener` | Tích hợp sẵn, đúng chuẩn Event-driven nội bộ, dễ thay thế bằng RabbitMQ/Kafka sau này |
| MCP Server | **Spring AI 1.0.0** MCP Server Starter (`spring-ai-starter-mcp-server-webmvc`) | SDK MCP Java chính thức, tích hợp tự nhiên vào Spring Boot |
| Tương tác LLM (AI Module) | **Spring AI 1.0.0** (`spring-ai-starter-model-openai`) | Nằm trong hệ sinh thái Spring, hỗ trợ đa nhà cung cấp (OpenAI và Gemini qua endpoint tương thích OpenAI) |
| Xác thực & Phân quyền | **Spring Security** (Stateless JWT) | Giữ quyền kiểm soát logic Auth bên trong hệ thống thay vì phụ thuộc dịch vụ ngoài |
| Frontend | **React 19 + TypeScript 5.8 + Vite 6**, TailwindCSS 4, React Router 7 | Hiện đại, nhanh nhẹn, SPA chuẩn mực cho dashboard nội bộ |
| Hạ tầng Local | Docker Compose | Chạy đồng bộ toàn bộ stack chỉ với 1 lệnh |
| Hosting Production | Render / Railway / Fly.io | Deploy tiện lợi qua Git, tích hợp sẵn Postgres managed |
| Giám sát | Prometheus + Grafana qua **Spring Boot Actuator + Micrometer** | Actuator xuất metrics định dạng Prometheus sẵn sàng với cấu hình tối thiểu |
| CDN & Frontend Hosting | **Cloudflare Pages** | Miễn phí, tốc độ cao, hỗ trợ SSL tự động và chống DDoS cơ bản |

### 9.1 Các công nghệ được cân nhắc và định hướng hạ tầng

- **Supabase — Không sử dụng.** Supabase hướng tới việc gọi trực tiếp từ client vào DB/Auth bên ngoài. DevFlow đã tự sở hữu module Auth bằng Spring Security và database Postgres riêng. Việc nhồi thêm Supabase sẽ tạo ra 2 hệ thống Auth song song và phá vỡ ranh giới module.
- **Redis — Lộ trình cho rate limiting và bộ nhớ đệm phân tán.** Giai đoạn dev và staging ban đầu sử dụng các bản cài đặt in-memory (Bucket4j in-memory, Caffeine cache). Khi triển khai production phục vụ nhiều instance hoặc lưu lượng cao, Redis sẽ đóng vai trò token-bucket rate limiter phân tán, cache store dùng chung và kho lưu trữ token tạm thời.

### 9.2 Các Vấn đề Xuyên suốt & Cài đặt NFR (Cross-Cutting Concerns & NFR Implementation)

Nhằm đáp ứng Tiêu chuẩn Chất lượng & Yêu cầu Phi chức năng đã quy định tại `PRODUCT_SPEC_VI.md` Mục 8, các cơ chế kỹ thuật và thư viện sau được tích hợp xuyên suốt backend:

| Lĩnh vực NFR | Giải pháp Kỹ thuật trong DevFlow Stack |
|---|---|
| **Giới hạn Tần suất (Rate Limiting)** | Sử dụng `bucket4j-spring-boot-starter` hoặc `HandlerInterceptor` tùy biến theo thuật toán Token Bucket theo IP / User ID trên các route nhạy cảm (`/api/v1/auth/**`, `/api/v1/ai/**`). |
| **Xác thực Dữ liệu Đầu vào (Validation)** | Jakarta Bean Validation (`jakarta.validation.*`: `@Valid`, `@NotBlank`, `@Email`, `@Size`, `@Pattern`) kết hợp custom validator; làm sạch dữ liệu ngay tại ranh giới DTO. |
| **Quy trình Xác thực Email** | Bảng thực thể riêng `verification_tokens` với token ngẫu nhiên bảo mật cao, thời hạn hết hạn ngắn, cron job định kỳ dọn dẹp; gửi email giao dịch bất đồng bộ qua SMTP/API (AWS SES / SendGrid / Resend). |
| **Phòng chống Bot / CAPTCHA** | Xác thực token Cloudflare Turnstile trên các endpoint mutation công khai (đăng ký, quên mật khẩu); kiểm tra phía server qua API Cloudflare Siteverify. |
| **Đăng nhập GitHub (T-049)** | Tuỳ chọn, bật bằng `GITHUB_OAUTH_ENABLED` (mặc định tắt: SPA ẩn nút và mọi endpoint `/api/v1/auth/oauth/**` trả 404). Luồng authorization-code OAuth 2.0 có PKCE (S256) tự viết, không dùng `oauth2Login()`, để chuỗi filter vẫn stateless: `POST /oauth/github/{authorize,link,reauth}` lưu một dòng `oauth_flows` (SHA-256 của `state` và của nonce trong cookie ràng buộc HttpOnly `SameSite=Lax`, PKCE verifier, intent, hạn 10 phút) rồi trả URL GitHub; `GET /oauth/github/callback` dùng dòng đó nguyên tử đúng một lần, yêu cầu đúng cookie (chống login CSRF), đổi code, đọc `/user` và `/user/emails` rồi bỏ token GitHub (timeout 2 s / 5 s, giới hạn 64 KiB, circuit breaker `github-oauth`, không retry). SPA nhận mã handoff dùng một lần, hạn 60 giây, trong fragment URL và đổi nó tại `POST /oauth/exchange` lấy JWT như thường; mã gắn với một cookie HttpOnly `SameSite=Strict` đặt trên response callback, nên link handoff mở ở trình duyệt khác bị từ chối (không tráo phiên), và không JWT nào xuất hiện trong URL. Lần đăng nhập đầu tạo tài khoản `ACTIVE` không mật khẩu từ email chính đã xác minh của GitHub; email đã xác minh trùng một tài khoản đang hoạt động bị từ chối với `GITHUB_ACCOUNT_LINK_REQUIRED` (không bao giờ liên kết ngầm). Chỉ liên kết từ phiên đã đăng nhập; huỷ liên kết cần có mật khẩu, tăng `token_version` và thu hồi personal access token. Lời mời cũng khớp các email đã xác minh của danh tính. **Giới hạn xác thực lại:** chỉ tài khoản không có mật khẩu mới được xác thực lại bằng GitHub (tài khoản có mật khẩu phải nhập lại mật khẩu); xoá tài khoản không mật khẩu nhận quyền dùng một lần, hạn 5 phút, từ một lượt khứ hồi GitHub mới với đúng tài khoản đã liên kết (`prompt=select_account`); GitHub không có tham số buộc đăng nhập lại, nên việc này chứng minh quyền kiểm soát tài khoản GitHub trong trình duyệt này, không phải nhập lại bí mật. Cài đặt: `docs/GITHUB_OAUTH_SETUP.md`. |
| **Thu hồi phiên (T-008)** | Mọi JWT access/refresh mang `users.token_version` (claim `tv`); đặt lại mật khẩu tăng giá trị này nên mọi token cũ bị từ chối ở filter REST, `/refresh` và STOMP CONNECT. Sau commit, reset còn đóng các socket STOMP đang mở của user, và mỗi SUBSCRIBE / SEND kiểm tra lại version. **Phạm vi một instance:** registry socket và cache version (Caffeine, TTL 30 giây) nằm riêng từng instance; khi chạy nhiều instance, socket ở instance khác giữ các subscription hiện có tới khi access token hết hạn, còn SUBSCRIBE / SEND mới bị từ chối trong khoảng TTL cache. Muốn đóng chéo instance cần kênh dùng chung (vd Redis pub/sub). |
| **Ghi Log Có cấu trúc (Logging)** | Hiện tại dùng Logback mặc định của Spring Boot kết hợp MDC (Mapped Diagnostic Context) lan truyền `correlationId`, `userId`, `clientIp` qua filter HTTP, async executor và scheduled job. Xuất log định dạng JSON là mục tiêu/chưa triển khai. |
| **Ngắt mạch & Thử lại (Circuit Breaker & Retry)** | Sử dụng Resilience4j (`resilience4j-spring-boot3`) bọc các lời gọi mạng ngoại vi (Spring AI LLM, Git Host API, dịch vụ gửi email) với circuit breaker, timeout và exponential backoff retry. |
| **Ghi Log Kiểm toán (Audit Logging)** | Bảng kiểm toán bền vững theo từng module: `BoardAuditService` ghi các thay đổi board/column/task (gồm `MOVE` với `cause` `MANUAL` / `GIT`, `source_event_id`, `changed_fields`, `correlation_id`, `client_ip`) vào `board_audit_events`; việc xoá tài khoản theo GDPR ghi bản ghi ẩn danh vào `account_deletion_audit`. Không có AOP audit dùng chung hay bảng audit chung toàn hệ thống. |
| **Tầng Lưu đệm (Caching Layer)** | Trừu tượng hóa Spring Cache (`@Cacheable`, `@CacheEvict`) với Caffeine cho môi trường đơn instance, thiết kế sẵn sàng chuyển sang Spring Data Redis khi mở rộng phân tán. |

### 9.3 LLM provider theo môi trường

Module AI tạo một `ChatModel` duy nhất khi khởi động, do biến `AI_PROVIDER` quyết định. Mỗi provider giữ key và model riêng, nên chuyển môi trường chỉ cần đổi một biến, không phải sửa lại key, model và URL. Gemini được gọi qua endpoint tương thích OpenAI, nên OpenAI và Gemini dùng chung client Spring AI, timeout, retry và circuit breaker.

| Giai đoạn | `AI_PROVIDER` | Model | Ghi chú |
|---|---|---|---|
| Build / CI (`./gradlew check`) | `deterministic` | Câu trả lời cố định, offline | Config test ép sẵn; CI không giữ key nào. Test provider dùng HTTP stub cục bộ. |
| Dev local (mặc định) | `deterministic` | Câu trả lời cố định, offline | Mặc định trong `.env.example`; app chạy được khi không có key. |
| Dev tính năng AI / test hệ thống | `gemini` | `GEMINI_MODEL` (mặc định `gemini-3.5-flash-lite`) | Free tier, giới hạn rate theo project. Theo điều khoản Gemini API, prompt và câu trả lời ở free tier được Google dùng để cải thiện sản phẩm và có thể được người kiểm duyệt đọc, nên chỉ dùng dữ liệu demo. |
| Smoke test trước deploy | `openai` | `OPENAI_MODEL` | Vài lời gọi trên model production: câu trả lời có cấu trúc (task breakdown) có thể khác giữa các model. |
| Deploy | `openai` + `AI_REQUIRE_PROVIDER=true` | `OPENAI_MODEL` (mặc định `gpt-4o-mini`) | Trả phí. Key nằm trong secrets của host, mỗi môi trường một key, đặt spend limit cho project OpenAI. |

| Biến | Mặc định | Ý nghĩa |
|---|---|---|
| `AI_PROVIDER` | `deterministic` | `deterministic`, `gemini` hoặc `openai`; giá trị khác làm app không khởi động. |
| `AI_REQUIRE_PROVIDER` | `false` | `true`: app không khởi động khi provider đã chọn không dùng được (thiếu key hoặc model, hoặc là `deterministic`), thay vì lặng lẽ trả câu trả lời offline. |
| `GEMINI_API_KEY`, `GEMINI_MODEL` | rỗng, `gemini-3.5-flash-lite` | Key Google AI Studio và model id. Quota free (AI Studio, 01/12/2026): 15 RPM / 500 RPD mỗi project cho `gemini-3.5-flash-lite` và model dự phòng `gemini-3.1-flash-lite`; các model Flash chỉ có 20 RPD. Mỗi lần retry cũng trừ quota. |
| `OPENAI_API_KEY`, `OPENAI_MODEL` | rỗng, `gpt-4o-mini` | Key OpenAI và model id. |
| `GEMINI_BASE_URL`, `OPENAI_BASE_URL` | host công khai của provider | Chỉ ghi đè khi dùng proxy hoặc stub. |
| `AI_MAX_TOKENS` | `1024` | Giới hạn token đầu ra, dùng chung cho cả hai provider. |

Khi không bật `AI_REQUIRE_PROVIDER=true`, thiếu key sẽ rơi về model deterministic và chỉ ghi log cảnh báo. Sau mỗi lần deploy, kiểm tra `/actuator/health` trên management port nội bộ (8081, ví dụ `docker compose exec backend curl -s localhost:8081/actuator/health`): `components.aiProvider.details.provider` phải là `openai`. Lỗi 429 từ provider (kể cả hết quota free theo ngày của Gemini, `RESOURCE_EXHAUSTED`) được coi là tạm thời và được retry, nên nếu lặp lại thì circuit breaker mở và health báo `DEGRADED` cho tới khi gọi thành công trở lại.

---

## 10. Nguyên tắc Dành cho Lập trình viên & AI Coding Agents

- **Tôn trọng ranh giới module tuyệt đối:** Không bao giờ viết code trong một module mà import trực tiếp các class nội bộ (Entities, Repositories, Services) từ module khác. Mọi tương tác liên module phải qua Event Bus hoặc API Interface công khai (`-api`).
- **Khi cần tương tác mới giữa 2 module:** Kiểm tra trước tại [Mục 4](#4-hợp-đồng-giao-tiếp--event-bus-domain-events) xem có Event nào phù hợp không. Nếu chưa có, tạo Event mới theo quy ước đặt tên `domain.event_past_tense`.
- **Module AI Service là bản cài đặt duy nhất:** Cả Chat Gateway lẫn MCP Server đều dùng chung logic này — khi thêm tính năng mới, hãy thêm vào AI Service để cả 2 kênh đều được hưởng lợi.
- **Không tự ý thêm Kubernetes hoặc Message Broker** trừ khi có yêu cầu cụ thể từ người phụ trách.
- **Backend bắt buộc viết bằng Java/Spring Boot**, không dùng Node/Express.
- **Bắt buộc tuân thủ tiêu chuẩn production-grade** theo Mục 9.2 và `PRODUCT_SPEC_VI.md` Mục 8: validation, xử lý lỗi chuẩn RFC 7807, rate limiting và logging cấu trúc là bắt buộc cho mọi endpoint.
- **Không thêm Supabase.** Với Redis, tuân theo lộ trình phân kỳ tại Mục 9.1 (in-memory trước, Redis khi scale phân tán).

