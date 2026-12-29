# DevFlow — Kế hoạch Triển khai Dự án Tổng quan (Master Implementation Plan)

> 🌐 **Ngôn ngữ:** **Tiếng Việt** (Dành cho Developer đọc & theo dõi) | [English Version (Best Practices for AI Agents)](IMPLEMENTATION_PLAN.md)
>
> **Tài liệu Tham chiếu:**
> - Đặc tả sản phẩm: [docs/PRODUCT_SPEC_VI.md](PRODUCT_SPEC_VI.md) | [PRODUCT_SPEC.md](PRODUCT_SPEC.md)
> - Kiến trúc hệ thống: [docs/ARCHITECTURE_VI.md](ARCHITECTURE_VI.md) | [ARCHITECTURE.md](ARCHITECTURE.md)
> - Báo cáo Scaffold Audit: [2026-09-09_SCAFFOLD_AUDIT_REPORT.md](archive/2026-09-09_SCAFFOLD_AUDIT_REPORT.md) (archived)
> - Bảng quản lý tiến độ: [Trello Development Board](https://trello.com/b/CKoJR2cC/development)
>
> **Thời gian dự kiến:** 1 Học kỳ (10–12 tuần)  
> **Quy mô nhóm:** 2 Thành viên  
> **Mục tiêu tối thượng:** Phát hành sản phẩm chạy thực tế (working software), triển khai lên môi trường Cloud, đáp ứng đầy đủ tiêu chí môn học Thiết kế chương trình hướng dịch vụ.

---

## 1. Tổng quan & Chiến lược Triển khai

DevFlow được xây dựng theo phong cách **Modular Monolith** trên nền Spring Boot 3.4.5 (Java 21) và React 19 (TypeScript, Vite, TailwindCSS v4). Để đảm bảo tiến độ và giảm thiểu rủi ro tích hợp, dự án áp dụng chiến lược **Phát triển Tăng dần theo Phân kỳ (Phased Incremental Delivery)**:

1. **Tuân thủ ranh giới module tuyệt đối (Zero-Tolerance Boundary Violation):** Mỗi module nghiệp vụ chỉ giao tiếp qua In-process Event Bus (`DevFlowEvent`) hoặc public API contract (`-api`).
2. **Ưu tiên MVP trước, Should-have sau:** Tập trung hoàn thiện luồng người dùng cốt lõi (Auth → Board → Git Integration → AI/MCP) trước khi mở rộng tính năng nâng cao.
3. **Kiểm thử độc lập theo Phase:** Mỗi Phase có thể trải qua một hoặc nhiều Sprint. Mỗi tính năng đều có Migration, Unit/Integration Test và xác nhận qua `./gradlew check` và `npm run build`.

```mermaid
gantt
    title DevFlow Project Rollout Roadmap
    dateFormat  YYYY-MM-DD
    section Phase 1: Foundation & Identity
    Database Migration (Flyway) & Base Entities :p1_1, 2026-09-15, 5d
    Auth Module & JWT Security                :p1_2, after p1_1, 5d
    Workspace & User Management UI            :p1_3, after p1_2, 4d
    section Phase 2: Core Kanban Board (MVP)
    Board, Column, Task Entities & API        :p2_1, 2026-09-29, 6d
    Kanban Board Drag & Drop UI               :p2_2, after p2_1, 6d
    WebSocket STOMP Real-time Board Sync      :p2_3, after p2_2, 4d
    section Phase 3: Git & CI Integration
    Webhook Ingestion & Signature Verify      :p3_1, 2026-10-15, 5d
    Task Linking & Auto Status Transition     :p3_2, after p3_1, 5d
    CI Failure Ingestion & Events             :p3_3, after p3_2, 4d
    section Phase 4: AI Engine & MCP Server
    Spring AI Setup & Prompt Engineering      :p4_1, 2026-10-29, 5d
    CI Failure Summarizer & Task Breakdown    :p4_2, after p4_1, 5d
    Chat Gateway & In-Editor MCP Server       :p4_3, after p4_2, 5d
    section Phase 5: Hardening & Cloud Deploy
    In-App Notifications & Observability      :p5_1, 2026-11-13, 5d
    End-to-End Testing & Performance Polish   :p5_2, after p5_1, 5d
    Production Deployment (Render/Cloudflare) :p5_3, after p5_2, 4d
```

---

## 2. Chi tiết 6 Giai đoạn Triển khai (Phases Breakdown)

### 📌 Phase 1: Nền tảng Hệ thống & Xác thực (Foundation & Identity)
- **Mục tiêu:** Thay thế `ddl-auto: update` bằng Flyway migration chuẩn mực, hoàn thiện module `auth` và luồng xác thực đăng nhập người dùng cho cả Backend và Frontend.
- **Thời lượng dự kiến:** 2 tuần (Sprint 1)
- **Nghiệp vụ chi tiết:**
  1. **Database Migration:** Tích hợp `flyway-core` và `flyway-database-postgresql` vào `:backend:app`. Tạo migration script `V1__init_schema.sql` khởi tạo các bảng: `users`, `workspaces`, `workspace_members`.
  2. **Auth Backend (`auth-impl`):**
     - Thực thể JPA: `UserEntity`, `WorkspaceEntity`, `WorkspaceMemberEntity`.
     - Spring Security 6 + Stateless JWT: filter JWT, sinh token (access token + refresh token), mã hóa mật khẩu `BCryptPasswordEncoder`.
     - Endpoints RESTful:
       - `POST /api/v1/auth/register` (đăng ký)
       - `POST /api/v1/auth/login` (đăng nhập trả về JWT)
       - `GET /api/v1/auth/me` (thông tin user hiện tại)
       - `GET /api/v1/workspaces` & `POST /api/v1/workspaces` (danh sách và tạo workspace)
     - Triển khai `AuthApi` trong `auth-impl` cho các module khác tra cứu user/workspace.
  3. **Frontend Integration:**
     - `AuthProvider` dựa trên fetch (`src/auth/AuthProvider.tsx`): tự gắn Bearer token, refresh single-flight khi 401, lưu phiên trong `sessionStorage`, đăng xuất khi refresh thất bại. Không dùng Axios.
     - Xây dựng trang [LoginPage.tsx](../frontend/src/pages/LoginPage.tsx) và `RegisterPage.tsx` với giao diện thẩm mỹ cao, validation form.
     - Quản lý trạng thái Auth (Context hoặc Zustand store) lưu giữ User profile & current workspace.
- **Tiêu chí nghiệm thu (DoD):**
  - [ ] Người dùng có thể đăng ký tài khoản, đăng nhập nhận JWT và tự động điều hướng vào Workspace.
  - [ ] DB migration chạy tự động không lỗi trên cả H2 (test) và PostgreSQL 17 (docker).
  - [ ] Unit tests cho `AuthService` và `JwtService` đạt coverage > 80%.

---

### 📌 Phase 2: Quản lý Bảng & Công việc Cốt lõi (Core Kanban Board - MVP)
- **Mục tiêu:** Xây dựng tính năng Kanban board hoàn chỉnh, hỗ trợ tương tác thẻ mượt mà và đồng bộ thời gian thực qua WebSocket.
- **Thời lượng dự kiến:** 2.5 tuần (Sprint 2)
- **Nghiệp vụ chi tiết:**
  1. **Database Migration:** Script `V2__board_schema.sql` tạo các bảng: `boards`, `columns`, `tasks`, `task_comments`, `task_tags`.
  2. **Board Backend (`board-impl`):**
     - Thực thể JPA: `BoardEntity`, `ColumnEntity`, `TaskEntity`, `CommentEntity`.
     - Logic nghiệp vụ:
       - CRUD Board theo Workspace.
       - Reorder Column (vị trí `position` trong board).
       - Thêm, sửa, xóa, gán assignee, đặt hạn (due date), priority (`LOW`, `MEDIUM`, `HIGH`, `URGENT`).
       - Kéo thả thẻ chuyển cột hoặc thay đổi thứ tự: cập nhật `column_id` và `position`.
     - Phát Domain Events:
       - `TaskCreatedEvent` khi tạo task mới.
       - `TaskStatusChangedEvent` khi thay đổi trạng thái/cột.
     - WebSocket STOMP Gateway: Broadcast bản tin thay đổi task tới `/topic/boards/{boardId}`.
     - Triển khai `BoardApi` (`findTasksByProject`, `findTask`).
  3. **Frontend Integration:**
     - Tái cấu trúc [BoardPage.tsx](../frontend/src/pages/BoardPage.tsx): Hiển thị header board, thanh filter (search, priority, assignee).
     - Kanban UI: Các cột trạng thái (Backlog, To Do, In Progress, In Review, Done).
     - Tương tác kéo thả (Drag-and-Drop) mượt mà với hiệu ứng chuyển động tự nhiên.
     - Modal chi tiết Task: Cập nhật tiêu đề, mô tả Markdown, đổi trạng thái, bình luận.
     - Tích hợp hook WebSocket STOMP: Khi thành viên khác di chuyển thẻ, màn hình cập nhật ngay lập tức không cần F5.
- **Tiêu chí nghiệm thu (DoD):**
  - [ ] Kéo thả thẻ mượt mà trên UI, lưu đúng vị trí trong DB.
  - [ ] Mở 2 tab trình duyệt cùng xem 1 board, kéo thẻ ở tab 1 thì tab 2 lập tức nhảy theo thời gian thực.
  - [ ] Sự kiện `task.created` và `task.status_changed` được bắn lên Event Bus thành công.

---

### 📌 Phase 3: Tích hợp Git & Tự động hóa CI/CD (Git & CI Integration - MVP)
- **Mục tiêu:** Kết nối trực tiếp hoạt động lập trình thực tế (commits, PRs, pipeline fails) với trạng thái Kanban Board mà không cần thao tác tay.
- **Thời lượng dự kiến:** 2 tuần (Sprint 3)
- **Nghiệp vụ chi tiết:**
  1. **Database Migration:** Script `V6__gitci_schema.sql` tạo các bảng: `repositories`, `git_commits`, `pull_requests`, `ci_pipelines`, `ci_failures`. Tên V3 trên ticket gốc là lịch sử; V3–V5 đã dùng cho Board và không được sửa lại.
  2. **Git & CI Backend (`gitci-impl`):**
     - Endpoint Webhook chung: `POST /api/v1/gitci/webhook/github` và `POST /api/v1/gitci/webhook/gitlab`.
     - Xác thực chữ ký webhook (HMAC SHA-256 Secret) để đảm bảo an toàn.
     - Bộ phân tích định dạng (Parser):
       - Trích xuất commit message, branch name tìm mã Task theo quy ước Regex: `(T-\d{3,4})` hoặc `(#T-\d{3,4})`.
     - Phát Domain Events:
       - Commit đẩy lên kèm Task ID → bắn `GitCommitLinkedEvent`.
       - PR mở kèm Task ID → bắn `GitPrOpenedEvent`.
       - PR được merge → bắn `GitPrMergedEvent`.
       - CI/CD build thất bại → lưu log lỗi, bắn `CiFailureDetectedEvent`.
  3. **Board Phản ứng tự động (`board-impl/GitActivityEventListener`):**
     - Nhận `GitCommitLinkedEvent`: Nếu task đang ở `To Do` → tự động chuyển sang `In Progress`.
     - Nhận `GitPrOpenedEvent`: Tự động chuyển task sang `In Review`.
     - Nhận `GitPrMergedEvent`: Tự động chuyển task sang `Done`.
  4. **Frontend Integration:**
     - Hiển thị Git metadata trên Card: Icon nhánh Git, số commit liên kết, link trực tiếp tới GitHub/GitLab PR.
     - Badge cảnh báo nếu CI/CD của commit liên quan đang bị đỏ (Failed).
- **Tiêu chí nghiệm thu (DoD):**
  - [ ] Giả lập gửi payload webhook GitHub push commit `feat(board): T-010 add drag drop` → Task `T-010` tự nhảy sang cột `In Progress`.
  - [ ] Merge PR trên GitHub → Task tự động di chuyển vào cột `Done`.
  - [ ] Log CI/CD fail được lưu trữ an toàn trong DB và kích hoạt event `ci.failure_detected`.

---

### 📌 Phase 4: Trợ lý AI & Cổng Giao tiếp MCP Server (AI Engine & MCP)
- **Mục tiêu:** Hiện thực hóa "bộ não" AI dùng chung giữa Web Chat và IDE lập trình viên (Cursor, Claude Code), tóm tắt lỗi CI/CD và phân rã yêu cầu.
- **Thời lượng dự kiến:** 2 tuần (Sprint 4)
- **Nghiệp vụ chi tiết:**
  1. **Tích hợp Spring AI (`ai-impl`):**
     - Cấu hình provider linh hoạt (chọn bằng `AI_PROVIDER`: OpenAI, hoặc Gemini qua endpoint tương thích OpenAI; xem ARCHITECTURE_VI.md 9.3); khi không có API key thì dùng `ChatModel` dự phòng cho kết quả cố định để CI và demo offline chạy được.
     - Mọi lời gọi LLM có timeout, Resilience4j retry + circuit breaker, giới hạn `max-tokens` và metric request/latency/token.
     - Kỹ thuật xây dựng Prompt (Prompt Engineering):
       - Context-aware System Prompt: Đưa thông tin danh sách task, tiến độ board vào prompt để trả lời chính xác.
  2. **Nghiệp vụ AI Cốt lõi:**
     - **Tóm tắt lỗi CI/CD (`summarizeCiFailure`):** Nhận `CiFailureDetectedEvent`, chống xử lý lặp theo event ID và attempt, rồi đọc đoạn log đã lọc qua `CiFailureLogReadRequestedEvent` đồng bộ. AI tiếp tục lọc và giới hạn đầu vào trước khi gọi LLM, sinh tóm tắt ngắn gọn và phát `CiFailureSummarizedEvent`.
     - **Phân rã công việc (`proposeTaskBreakdown`):** Nhận văn bản mô tả tính năng/bug → bóc tách thành danh sách 3–5 subtasks kèm ước lượng sơ bộ.
     - **Hỏi đáp dự án (`answerProjectQuery(userId, projectId, question)`):** Kiểm tra membership trước, chỉ trả lời từ dữ liệu `BoardApi` (nội dung task là dữ liệu, không phải lệnh). Trả lời các câu hỏi tự nhiên về trạng thái dự án ("Ai đang làm module auth?", "Còn bao nhiêu task chưa xong?").
     - **Cảnh báo trễ hạn (`risk.deadline_flagged`):** Phân tích các task gần due date mà chưa vào `In Review`/`Done` để phát cảnh báo.
  3. **Chat WebSocket Gateway (`ChatGatewayController`):**
     - Luồng chat theo từng user: client gửi tới `/app/chat`, câu trả lời stream **chỉ tới người hỏi** qua `/user/queue/chat` (không dùng `/topic` chung), có kiểm tra membership và rate limit theo user.
     - Cho phép user bấm "Xác nhận tạo các task này" ngay trên kết quả AI phân rã để tự động add vào Board.
  4. **MCP Server Integration (Model Context Protocol):**
     - Bắt buộc xác thực bằng personal access token (T-038); mọi tool chỉ trả dữ liệu thuộc workspace của user đó.
     - Transport: Spring AI 1.0.0 WebMVC SSE (`/sse` + `/mcp/message`).
     - Khai báo MCP Tools qua `@Tool`:
       - `queryProject(projectId, question)`: Tra cứu tiến độ dự án từ IDE.
       - `lookupCiFailure(pipelineId)`: Xem phân tích nguyên nhân lỗi CI/CD ngay trong file code.
       - `getMyTasks()` (user lấy từ token): Cho developer biết họ cần làm gì tiếp theo.
  5. **Frontend AI Chat UI:**
     - Hoàn thiện [ChatPanel.tsx](../frontend/src/components/ChatPanel.tsx) ở góc phải: Giao diện chat hiện đại, hỗ trợ render Markdown, code snippet, và các Action Card (nút "Tạo Task" từ gợi ý của AI).
- **Tiêu chí nghiệm thu (DoD):**
  - [ ] Khi CI fail, thẻ Task liên quan hiển thị bản tóm tắt nguyên nhân lỗi súc tích do AI phân tích.
  - [ ] Người dùng chat "Chia nhỏ tính năng upload avatar" → AI trả về danh sách subtasks hợp lý kèm nút bấm tạo thẻ lên Board.
  - [ ] Cấu hình MCP Server vào Cursor/Claude Code thử nghiệm gọi tool thành công.

---

### 📌 Phase 5: Thông báo, Tối ưu & Triển khai Đám mây (Hardening & Cloud Deploy)
- **Mục tiêu:** Hoàn thiện trải nghiệm thông báo, giám sát hiệu năng với Prometheus/Grafana, kiểm thử toàn diện và deploy sản phẩm lên Cloud phục vụ nghiệm thu.
- **Thời lượng dự kiến:** 1.5 tuần (Sprint 5)
- **Nghiệp vụ chi tiết:**
  1. **Notification Module (`notification-impl`):**
     - Xử lý các sự kiện `TaskCreatedEvent`, `TaskStatusChangedEvent`, `GitPrOpenedEvent`, `GitPrMergedEvent`, `CiFailureSummarizedEvent`, `RiskDeadlineFlaggedEvent` (chống trùng theo `eventId`, không gửi cho chính actor).
     - Lưu trữ thông báo trong bảng `notifications`.
     - Đẩy thông báo real-time chỉ tới người nhận qua `/user/queue/notifications` (không dùng `/topic/notifications/{userId}` vì userId đoán được).
     - Frontend Notification Center: Dropdown chuông thông báo, badge đếm tin chưa đọc, đánh dấu đã đọc.
  2. **Kiểm thử Toàn diện & Rà soát Kiến trúc:**
     - Chạy `./gradlew :verifyModuleBoundaries` bảo đảm không có vi phạm ranh giới module.
     - Kiểm thử tích hợp (Integration Tests) với Database PostgreSQL thật qua Testcontainers hoặc Docker Compose.
     - Kiểm thử tải cơ bản (JMeter/k6) cho endpoint Kanban board và WebSocket.
  3. **Giám sát & Đo lường (Observability):**
     - Dashboard Grafana trực quan: CPU/Memory JVM, HikariCP Connection Pool, Response Time P95, Số lượng Domain Events đã phát.
  4. **Triển khai Môi trường Thực tế (Production Deployment):**
     - **Backend & Database:** Deploy container Spring Boot và PostgreSQL lên PaaS (Render, Railway hoặc Fly.io).
     - **Frontend:** Build tối ưu tĩnh và deploy lên Cloudflare Pages (hoặc Vercel) với Custom Domain & SSL miễn phí.
     - Kiểm tra toàn bộ luồng E2E trên domain công khai: Đăng ký → Tạo Board → Nhận Webhook Git → Hỏi đáp AI.
- **Tiêu chí nghiệm thu (DoD):**
  - [ ] Hệ thống hoạt động trực tiếp trên Internet với HTTPS hợp lệ.
  - [ ] Grafana hiển thị đầy đủ metrics của hệ thống đang chạy.
  - [ ] Bộ tài liệu báo cáo kỹ thuật và video demo kịch bản hoàn tất.

---

### 📌 Phase 6: Hoàn thiện Tính năng Cốt lõi & Đáp ứng Nhu cầu Vận hành Thực tế (Sprint 6 - P0)

- **Mục tiêu:** Hoàn thiện các thao tác thường dùng trên bảng và cho phép nhóm tự quản lý quyền truy cập workspace, token MCP và cấu hình webhook GitHub ngay trong ứng dụng.
- **Thời lượng dự kiến:** Chưa lên lịch
- **Nghiệp vụ chi tiết:**
  1. **Nhãn & Bộ lọc Bảng (T-053):** Ánh xạ JPA vào `task_tags` và bảng liên kết nhãn với thẻ trong `V2__board_schema.sql`. Migration đặt tên bảng liên kết là `task_tag_mappings` (tên trong yêu cầu ticket là `task_tag_links`). Bổ sung REST CRUD nhãn màu theo bảng, API gắn/gỡ nhãn trên thẻ, cập nhật qua STOMP, chip nhãn và bộ lọc theo nhãn, hạn (quá hạn, hôm nay, tuần này) và trạng thái chưa phân công.
  2. **Lưu trữ Thẻ & Quản lý Bình luận (T-054):** Lưu trữ mềm bằng `is_archived` và `archived_at`, giữ lịch sử audit và ẩn thẻ khỏi Kanban mặc định. Cho phép xem và khôi phục thẻ từ ngăn lưu trữ. Hỗ trợ sửa/xóa bình luận với kiểm tra quyền tác giả hoặc quản trị viên và ghi `edited_at` khi sửa.
  3. **Tìm kiếm Workspace & My Tasks (T-055):** Tìm thẻ trên nhiều bảng theo `T-###`, tiêu đề hoặc mô tả, có phân trang và kiểm tra người gọi là thành viên workspace. Mở hộp thoại tìm nhanh bằng `Ctrl/Cmd+K`. Trang My Tasks dùng API truy vấn các thẻ được giao trên nhiều bảng theo cùng quy tắc với MCP `getMyTasks`.
  4. **Thông báo Bình luận & Nhắc Tên (T-056):** `TaskCommentService` phát `TaskCommentedEvent` (`DevFlowEvent`) sau khi giao dịch commit, kèm ID người được nhắc đã xác thực là thành viên workspace. `notification-impl` chống trùng theo `eventId` và gửi thông báo trong ứng dụng và qua `/user/queue/notifications` cho người được giao và người được nhắc, trừ người thực hiện. Hộp bình luận có gợi ý `@mention`.
  5. **Quản lý Quyền Truy cập Workspace & PAT (T-057):** Xây dựng giao diện gửi, xem và thu hồi lời mời đang chờ, xem thành viên, đổi vai trò, xóa thành viên và chuyển quyền sở hữu. Hỗ trợ tạo, sao chép tại thời điểm tạo và thu hồi Personal Access Token (PAT) để thiết lập MCP. Xác minh hợp đồng API của `auth-impl` khi review OpenSpec. Checkout hiện tại chưa có route đổi vai trò và xóa thành viên, nên hai thao tác cần xác định hợp đồng API.
  6. **Tự thiết lập Webhook GitHub (T-058):** Thay cấu hình chỉ qua thuộc tính triển khai bằng đăng ký repo lưu trong CSDL. Quản trị viên workspace có thể nhập `owner/repo`, gắn repo với bảng, tạo/xoay secret webhook được mã hóa riêng cho từng repo và xem URL webhook, hướng dẫn cài đặt cùng trạng thái lần gửi gần nhất. Quy trình cài đặt đầy đủ GitHub App thuộc giai đoạn 2 của luồng kết nối.

---

### 📌 Phase 7: Nâng cao Năng lực Cạnh tranh SaaS & Tính năng Thông minh cho Developer (Sprint 7–8 - P1)

- **Mục tiêu:** Mở rộng khả năng phân tích lỗi CI và thông báo, đồng thời bổ sung công cụ quản lý công việc và lập kế hoạch ngay trong DevFlow.
- **Thời lượng dự kiến:** Chưa lên lịch
- **Nghiệp vụ chi tiết:**
  1. **Gom cụm Lỗi CI (T-059):** Gom lỗi CI lặp lại theo độ tương đồng của embedding với `pgvector`. Dùng hash stack trace đã chuẩn hóa khi embedding hoặc tìm kiếm vector không khả dụng. Dùng migration Flyway kế tiếp còn trống cho thay đổi schema và hiển thị các lỗi liên quan trên giao diện.
  2. **Gợi ý Sửa lỗi & Checklist Thẻ từ AI (T-060):** Hiển thị gợi ý sửa lỗi từ AI và cho phép chuyển sang luồng sửa qua MCP bằng một lần nhấp. Người dùng xem lại các mục checklist do AI tạo trước khi thêm vào thẻ.
  3. **Review PR & Kiểm tra CI (T-061):** Hiển thị trạng thái review và kết quả từng lượt kiểm tra CI của PR liên kết trong hộp thoại chi tiết thẻ, kèm liên kết để xem thêm trên dịch vụ nguồn.
  4. **Thông báo Email & Bản tin Tổng hợp (T-062):** Gửi thông báo workspace qua SMTP của Resend hoặc Brevo. Cho phép người dùng cấu hình tùy chọn thông báo và chọn nhận bản tin tổng hợp.
  5. **Cảnh báo qua Webhook Chat (T-063):** Cho phép quản trị viên workspace cấu hình đích gửi Slack, Discord và Teams cho cảnh báo CI, PR và nguy cơ trễ hạn. Bảo vệ thông tin xác thực webhook và thử gửi lại khi gặp lỗi tạm thời.
  6. **Cài đặt Workspace & Kiểm toán Bảo mật (T-064):** Xây dựng trang cài đặt workspace và cho phép người có quyền xem, lọc và xuất các sự kiện kiểm toán bảo mật.
  7. **Công việc Con, Checklist & Theo dõi Thẻ (T-065):** Theo dõi mức độ hoàn thành của checklist và công việc con trên thẻ. Cho phép thành viên workspace đăng ký và hủy theo dõi cập nhật của thẻ.
  8. **Phụ thuộc giữa Thẻ & Ước lượng (T-066):** Liên kết thẻ theo quan hệ `blocks` và `blocked by`, từ chối quan hệ tạo chu trình và hỗ trợ loại công việc cùng story point.
  9. **Tệp Đính kèm trên Thẻ (T-067):** Tải lên và xem tệp hoặc ảnh đính kèm bằng Cloudflare R2 trên production và MinIO ở môi trường cục bộ. Kiểm tra quyền truy cập thẻ khi tải lên hoặc tải xuống và áp dụng giới hạn tệp.
  10. **Chế độ Danh sách, Bộ lọc Đã lưu & Thao tác Hàng loạt (T-068):** Thêm chế độ xem danh sách/bảng và bộ lọc đã lưu. Cho phép cập nhật các thẻ được chọn và hoàn tác các thao tác hàng loạt được hỗ trợ.
  11. **Backlog, Sprint & Báo cáo (T-069):** Lập kế hoạch Sprint từ backlog và báo cáo tiến độ Sprint cùng khối lượng công việc theo người được giao.

---

### 📌 Phase 8: Mở rộng Quy mô, Tự động hóa & Hoàn thiện Trải nghiệm (Sprint 9–10 - P2)

- **Mục tiêu:** Mở rộng tích hợp Git và CI, tăng cường bảo mật tài khoản, đồng thời cải thiện khả năng tự động hóa bảng và thao tác hằng ngày.
- **Thời lượng dự kiến:** Chưa lên lịch
- **Nghiệp vụ chi tiết:**
  1. **GitHub App & Xem trước PR Nháp từ AI (T-070):** Bổ sung luồng cài đặt GitHub App và chọn repo để mở rộng quy trình kết nối ở Phase 6. Cho phép người dùng chủ động yêu cầu và xem lại PR nháp do AI tạo trước khi gửi.
  2. **CI GitLab/Bitbucket & Tích hợp Công khai (T-071):** Mở rộng xử lý sự kiện CI sang GitLab và Bitbucket, bổ sung webhook gửi đi và tài liệu về xác thực, endpoint và lỗi của REST API công khai.
  3. **MFA & Quản lý Phiên (T-072):** Bổ sung thiết lập và xác thực TOTP, đồng thời cho phép người dùng xem và thu hồi các phiên đang hoạt động.
  4. **Tóm tắt & Tạo Bảng bằng AI (T-073):** Tóm tắt thẻ và chuỗi bình luận. Cho phép người dùng xem lại bảng được AI đề xuất từ prompt trước khi tạo.
  5. **Dòng thời gian, Lịch & Giới hạn WIP (T-074):** Hiển thị các thẻ đã lên lịch trên biểu đồ Gantt và lịch. Cho phép nhóm đặt giới hạn công việc đang thực hiện cho từng cột.
  6. **Tự động hóa Bảng, Mẫu Thẻ & Công việc Định kỳ (T-075):** Thêm quy tắc kích hoạt/hành động kiểu Butler-lite, mẫu thẻ có thể tái sử dụng và tạo công việc định kỳ theo lịch.
  7. **Trường Tùy chỉnh & Xuất Bảng (T-076):** Hỗ trợ trường tùy chỉnh cơ bản trên thẻ và xuất dữ liệu bảng sang CSV hoặc PDF.
  8. **Hoàn thiện UX Frontend (T-077):** Bổ sung giao diện tiếng Việt và tiếng Anh, phím tắt, hiển thị người đang có mặt trên bảng theo thời gian thực và biểu cảm.

**Ngoài phạm vi (Non-Goals) của Phase 7 và 8.** Nhập dữ liệu trực tiếp từ Trello/Jira, phân quyền cấp bảng và liên kết cho khách, bộ máy quy trình tùy chỉnh kiểu Jira, marketplace/Power-Ups, SSO/SAML cho doanh nghiệp, ứng dụng di động native và chế độ ngoại tuyến.

---

## 3. Ma trận Phân công & Lộ trình Sprint (Sprint Mapping)

| Sprint | Thời gian | Trọng tâm | Deliverables chính | Người phụ trách chính |
|---|---|---|---|---|
| **Sprint 1** | Tuần 1–2 | Foundation & Auth | Flyway V1, Spring Security JWT, Login/Register UI | Member A (Backend) & Member B (Frontend) |
| **Sprint 2** | Tuần 3–5 | Board & Real-time | Board/Task CRUD, Drag-and-Drop, WebSocket Sync | Member A (Board Engine) & Member B (Kanban UI) |
| **Sprint 3** | Tuần 6–7 | Git & CI Automation | Webhook Parser, Auto-move cards, CI log ingest | Member A (Webhook & Events) & Member B (Git Badges) |
| **Sprint 4** | Tuần 8–9 | AI & MCP Engine | Spring AI, CI Summarizer, Chat UI, MCP Server | Member A (Spring AI/MCP) & Member B (Chat Drawer) |
| **Sprint 5** | Tuần 10–11 | Hardening & Deploy | In-app Alerts, Prometheus/Grafana, Cloud Release | Cả 2 thành viên |
| **Sprint 6** | Chưa lên lịch | `board`, `common`, `notification`, `auth`, `gitci`, `frontend` | Tính năng bảng P0, giao diện quản lý quyền và PAT, tự thiết lập webhook GitHub | Xuan Le (T-053–T-055) & Tien Lam (T-056–T-058) |
| **Sprint 7–8** | Chưa lên lịch | `infra`, `gitci`, `ai`, `notification`, `auth`, `board`, `common`, `frontend` | Phân tích lỗi CI, thông báo, kiểm toán workspace, quản lý thẻ, chế độ danh sách, lập kế hoạch Sprint và báo cáo | Tien Lam (T-059–T-064, ~23 ngày) & Xuan Le (T-065–T-069, ~24 ngày) |
| **Sprint 9–10** | Chưa lên lịch | `gitci`, `ai`, `auth`, `board`, `common`, `frontend`, `docs` | Tích hợp nhà cung cấp Git, MFA, lập kế hoạch với AI, tự động hóa và chế độ xem bảng, xuất dữ liệu và hoàn thiện UX | Tien Lam (T-070–T-073, ~18 ngày) & Xuan Le (T-074–T-077, ~18 ngày) |

---

## 4. Danh mục Ticket Chuẩn bị Đưa lên Trello (Backlog Initial Seeds)

Dưới đây là danh sách các thẻ mẫu sẵn sàng chuyển thành ticket chính thức trên Trello (đặt mã `T-XXX`):

### Phase 1 Tickets
- `T-000`: Thiết kế Kiến trúc CSDL, Sơ đồ ERD & Ranh giới Dữ liệu Liên Module (`docs/DATABASE_DESIGN_VI.md`)
- `T-001`: Thiết lập Flyway Migration & Base Schema (`V1__init_schema.sql`)
- `T-002`: Hiện thực Entity User & Workspace kèm Spring Data JPA Repositories
- `T-003`: Xây dựng Stateless JWT Authentication & Security Filter Chain
- `T-004`: Hiện thực Core Auth REST API (`/login`, `/me`, `/workspaces`, `AuthApi`, RFC 7807 ProblemDetail, Rate Limiting)
- `T-004A`: Hiện thực Quy trình Đăng ký & Xác thực Email (`verification_tokens`, Async Email Service, `/register`, `/verify-email`, `/resend-verification`)
- `T-004B`: Hiện thực Chống lạm dụng Đăng ký & Bảo vệ Bot (Cloudflare Turnstile, lọc disposable email, kiểm tra DNS MX)
- `T-005`: Hoàn thiện AuthProvider phía Frontend (UX hết phiên, helper ProblemDetail dùng chung, quay lại trang cũ sau đăng nhập)
- `T-006`: Thiết kế giao diện Đăng ký (Turnstile), Đăng nhập, Xác thực Email & Chọn Workspace
- `T-007`: Hiện thực Tạo Workspace & Mời thành viên (`POST /workspaces`, `/workspaces/{id}/invitations`)
- `T-008`: Hiện thực Quên mật khẩu & Đặt lại mật khẩu (token qua email, Turnstile, thu hồi phiên)
- `T-009`: Hiện thực Xoá tài khoản (GDPR right to erasure) và dọn dữ liệu liên module qua `user.account_deleted`

### Phase 2 Tickets
- `T-010`: Thiết lập Flyway Migration cho Board Schema (`V2__board_schema.sql`)
- `T-011`: Hiện thực Entities & Repositories cho Board, Column, Task, Comment
- `T-012`: Xây dựng REST API cho Board & Column CRUD kèm phân quyền Workspace
- `T-013`: Xây dựng REST API cho Task CRUD & Di chuyển thẻ (Reorder / Move column)
- `T-014`: Hiện thực Event Publisher cho `TaskCreatedEvent` & `TaskStatusChangedEvent`
- `T-015`: Cấu hình WebSocket STOMP Broadcaster cho Board state updates
- `T-016`: Tái cấu trúc Giao diện BoardPage & Xây dựng Kanban Drag-and-Drop
- `T-017`: Xây dựng Task Detail Modal (Markdown description, Assignee, Due date)
- `T-018`: Tích hợp Frontend WebSocket Client đồng bộ chuyển động thẻ real-time

### Phase 3 Tickets
- `T-020`: Thiết lập Flyway Migration cho Git & CI Schema (`V6__gitci_schema.sql`; tên V3 trên ticket gốc là lịch sử)
- `T-021`: Xây dựng Webhook Ingestion Controller & HMAC SHA-256 Signature Validator
- `T-022`: Xây dựng Bộ Parser tách Task ID từ Git Commits & Branch Names
- `T-023`: Hiện thực phát Domain Events (`git.commit_linked`, `git.pr_opened`, `git.pr_merged`)
- `T-024`: Xây dựng `GitActivityEventListener` tự động cập nhật cột Task trên Board
- `T-025`: Xây dựng CI Failure Webhook Receiver & phát `CiFailureDetectedEvent`
- `T-026`: Hiển thị Git & CI Status Badges trên Card giao diện Frontend

### Phase 4 Tickets
- `T-030`: Tích hợp Spring AI ChatClient (OpenAI + ChatModel dự phòng) kèm Resilience & Metrics
- `T-031`: Xây dựng Service tóm tắt log CI/CD & phát `CiFailureSummarizedEvent`
- `T-032`: Xây dựng Service phân rã Task từ văn bản mô tả (`proposeTaskBreakdown`)
- `T-033`: Xây dựng Service hỏi đáp dự án có kiểm tra membership (`answerProjectQuery`)
- `T-034`: Hiện thực ChatGatewayController streaming theo từng user qua STOMP
- `T-035`: Thiết lập Spring AI MCP Server có xác thực với các `@Tool` functions
- `T-036`: Hoàn thiện ChatPanel UI trên Frontend hỗ trợ Markdown & 1-Click Task Creation
- `T-037`: Phát hiện task có nguy cơ trễ hạn & phát `risk.deadline_flagged`
- `T-038`: Hiện thực Personal Access Token cho MCP client

### Phase 5 Tickets
- `T-040A`: Hiện thực Notification Service (lắng nghe event, lưu trữ, gửi realtime theo từng user)
- `T-040B`: Xây dựng NotificationBell & dropdown thông báo trên Frontend
- `T-041`: Viết bộ Integration Tests kiểm thử liên module qua Event Bus
- `T-042`: Hoàn thiện Dashboard Grafana giám sát hiệu năng hệ thống
- `T-043`: Deploy Backend & PostgreSQL lên PaaS (Render / Railway) với cấu hình production
- `T-044`: Deploy Frontend lên Cloudflare Pages với Custom Domain, định tuyến API & SSL
- `T-045`: Soạn thảo Báo cáo Nghiệm thu Kỹ thuật & Video Demo Dự án

### Phase 6 Tickets (P0)

- `T-053`: Hiện thực Nhãn Màu (`task_tags`) & Bộ lọc Nâng cao trên Bảng. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Nhánh `feature/T-053-board-labels-and-filters`, OpenSpec `t-053-board-labels-and-filters`. [Trello](https://trello.com/c/BdGbgVeQ/72-t-053-implement-board-labels-tags-tasktags-advanced-board-filters)
- `T-054`: Hiện thực Lưu trữ/Khôi phục Thẻ & Sửa/Xóa Bình luận. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Nhánh `feature/T-054-card-archive-and-comment-edit-delete`, OpenSpec `t-054-card-archive-and-comment-edit-delete`. [Trello](https://trello.com/c/BYKbBO2M/73-t-054-implement-card-archive-restore-comment-edit-delete)
- `T-055`: Hiện thực Tìm kiếm Toàn Workspace & Trang My Tasks. Xuan Le (@xuanle2), `board-api`, `board-impl`, `frontend`. Nhánh `feature/T-055-workspace-search-and-my-tasks`, OpenSpec `t-055-workspace-search-and-my-tasks`. [Trello](https://trello.com/c/GJbXthny/74-t-055-implement-workspace-global-search-my-tasks-view)
- `T-056`: Hiện thực Thông báo Bình luận & Hỗ trợ `@mention`. Tien Lam (@tienlam15), `common`, `board-impl`, `notification-impl`, `frontend`. Nhánh `feature/T-056-comment-notifications-and-mentions`, OpenSpec `t-056-comment-notifications-and-mentions`. [Trello](https://trello.com/c/ctujkJPV/75-t-056-implement-comment-notifications-mention-support)
- `T-057`: Xây dựng Giao diện Quản lý Thành viên, Lời mời Workspace & Personal Access Token (PAT). Tien Lam (@tienlam15), `frontend` và xác minh API trong `auth-impl`. Nhánh `feature/T-057-workspace-members-and-pat-ui`, OpenSpec `t-057-workspace-members-and-pat-ui`. [Trello](https://trello.com/c/ukEqGV45/76-t-057-build-workspace-member-invitation-personal-access-token-pat-management-ui)
- `T-058`: Xây dựng Giao diện Kết nối Repo GitHub & Tự thiết lập Webhook (Giai đoạn 1). Tien Lam (@tienlam15), `gitci-api`, `gitci-impl`, `frontend`. Nhánh `feature/T-058-github-repo-onboarding-ui`, OpenSpec `t-058-github-repo-onboarding-ui`. [Trello](https://trello.com/c/YPdG2pDb/77-t-058-build-github-repository-connection-webhook-onboarding-ui-phase-1-self-serve)

---

### Phase 7: Competitive SaaS & Dev Intelligence (P1)

- `T-059`: Hiện thực Gom cụm Lỗi CI (`pgvector` + Dự phòng bằng Hash Stack Trace). Tien Lam (@tienlam15), `infra`, `gitci`, `ai`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-059-ci-failure-clustering`, OpenSpec `t-059-ci-failure-clustering`. [Trello](https://trello.com/c/jCCpHxv2/84-t-059-implement-ci-failure-clustering-pgvector-stacktrace-hash-fallback)
- `T-060`: Xây dựng Giao diện Gợi ý Sửa lỗi bằng AI, Luồng Sửa qua MCP Một lần nhấp & Checklist Thẻ từ AI. Tien Lam (@tienlam15), `ai`, `frontend`. Công sức M (4 ngày). Nhánh `feature/T-060-ai-suggested-fix-and-card-checklist`, OpenSpec `t-060-ai-suggested-fix-and-card-checklist`. [Trello](https://trello.com/c/49s97CyY/85-t-060-build-ai-suggested-fix-ui-1-click-mcp-fix-flow-ai-card-checklist)
- `T-061`: Bổ sung Khung Chi tiết Review PR & Kiểm tra CI trong Hộp thoại Chi tiết Thẻ. Tien Lam (@tienlam15), `gitci`, `frontend`. Công sức M (3 ngày). Nhánh `feature/T-061-pr-review-ci-checks-panel`, OpenSpec `t-061-pr-review-ci-checks-panel`. [Trello](https://trello.com/c/6Jdem5C3/86-t-061-add-pr-review-ci-checks-detail-panel-in-task-detail-modal)
- `T-062`: Hiện thực Thông báo Email (SMTP Resend/Brevo), Tùy chọn Thông báo & Bản tin Tổng hợp. Tien Lam (@tienlam15), `notification`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-062-email-notifications-and-preferences`, OpenSpec `t-062-email-notifications-and-preferences`. [Trello](https://trello.com/c/8szjbcjJ/89-t-062-implement-email-notifications-smtp-resend-brevo-notification-preferences-digest)
- `T-063`: Bổ sung Cảnh báo qua Webhook Slack / Discord / Teams cho CI, PR & Nguy cơ Trễ hạn. Tien Lam (@tienlam15), `notification`, `gitci`, `frontend`. Công sức M (3 ngày). Nhánh `feature/T-063-chat-webhook-alerts`, OpenSpec `t-063-chat-webhook-alerts`. [Trello](https://trello.com/c/zQr3POsZ/90-t-063-add-slack-discord-teams-webhook-alerts-for-ci-pr-deadline-risk)
- `T-064`: Xây dựng Trang Cài đặt Workspace & Giao diện Xem/Xuất Nhật ký Kiểm toán Bảo mật. Tien Lam (@tienlam15), `auth`, `board-api`, `frontend`. Công sức M (3 ngày). Nhánh `feature/T-064-workspace-settings-and-audit-log-ui`, OpenSpec `t-064-workspace-settings-and-audit-log-ui`. [Trello](https://trello.com/c/SV1gebF6/91-t-064-build-workspace-settings-security-audit-log-viewer-export-ui)
- `T-065`: Hiện thực Công việc Con / Checklist & Đăng ký Theo dõi Thẻ. Xuan Le (@xuanle2), `board`, `common`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-065-subtasks-checklist-and-watchers`, OpenSpec `t-065-subtasks-checklist-and-watchers`. [Trello](https://trello.com/c/4HezCWI2/92-t-065-implement-task-subtasks-checklist-watcher-subscriptions)
- `T-066`: Hiện thực Quan hệ Phụ thuộc giữa Thẻ (`blocks`/`blocked by` + Phát hiện Chu trình), Loại Công việc & Story Point. Xuan Le (@xuanle2), `board`, `frontend`. Công sức M (4 ngày). Nhánh `feature/T-066-task-dependencies-and-estimation`, OpenSpec `t-066-task-dependencies-and-estimation`. [Trello](https://trello.com/c/TxFBh2wo/93-t-066-implement-task-dependencies-blocks-blocked-by-issue-type-story-points)
- `T-067`: Hiện thực Tệp/Ảnh Đính kèm trên Thẻ (Cloudflare R2 + MinIO Cục bộ). Xuan Le (@xuanle2), `board`, `infra`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-067-task-attachments-object-storage`, OpenSpec `t-067-task-attachments-object-storage`. [Trello](https://trello.com/c/CObUx3FY/94-t-067-implement-task-file-image-attachments-cloudflare-r2-minio-local)
- `T-068`: Xây dựng Chế độ Xem Danh sách/Bảng, Bộ lọc Đã lưu, Thao tác Hàng loạt & Hoàn tác. Xuan Le (@xuanle2), `board`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-068-list-view-saved-filters-bulk-undo`, OpenSpec `t-068-list-view-saved-filters-bulk-undo`. [Trello](https://trello.com/c/e1xiZiGG/95-t-068-build-list-table-view-saved-filters-bulk-actions-undo)
- `T-069`: Hiện thực Backlog, Lập kế hoạch Sprint & Báo cáo Tiến độ/Khối lượng Công việc Nâng cao. Xuan Le (@xuanle2), `board`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-069-backlog-sprints-and-advanced-reports`, OpenSpec `t-069-backlog-sprints-and-advanced-reports`. [Trello](https://trello.com/c/8RNulbvL/96-t-069-implement-backlog-sprint-planning-advanced-progress-workload-reports)

### Phase 8: Scale, Automation & Polish (P2)

- `T-070`: Hiện thực Luồng Cài đặt GitHub App (Giai đoạn 2) & Xem trước PR Nháp do AI Đề xuất theo Yêu cầu. Tien Lam (@tienlam15), `gitci`, `ai`, `frontend`. Công sức L (6 ngày). Nhánh `feature/T-070-github-app-and-ai-draft-pr`, OpenSpec `t-070-github-app-and-ai-draft-pr`. [Trello](https://trello.com/c/wcpUPq1o/80-t-070-implement-github-app-installation-flow-phase-2-opt-in-ai-draft-pr-preview)
- `T-071`: Mở rộng Hỗ trợ CI GitLab/Bitbucket & Bổ sung Webhook Gửi đi / Tài liệu REST API Công khai. Tien Lam (@tienlam15), `gitci`, `common`, `docs`. Công sức L (5 ngày). Nhánh `feature/T-071-gitlab-bitbucket-and-outbound-webhooks`, OpenSpec `t-071-gitlab-bitbucket-and-outbound-webhooks`. [Trello](https://trello.com/c/5EEBUXDn/87-t-071-extend-gitlab-bitbucket-ci-support-outbound-webhooks-public-rest-api-docs)
- `T-072`: Hiện thực Xác thực Hai yếu tố / Đa yếu tố (TOTP) & Quản lý Phiên Đang hoạt động. Tien Lam (@tienlam15), `auth`, `frontend`. Công sức M (4 ngày). Nhánh `feature/T-072-mfa-and-session-management`, OpenSpec `t-072-mfa-and-session-management`. [Trello](https://trello.com/c/IFFSQCcd/83-t-072-implement-2fa-mfa-totp-active-session-management)
- `T-073`: Xây dựng Tính năng AI Tóm tắt Thẻ/Bình luận & Tạo Bảng từ Prompt. Tien Lam (@tienlam15), `ai`, `board-api`, `frontend`. Công sức M (3 ngày). Nhánh `feature/T-073-ai-summarizer-and-board-generator`, OpenSpec `t-073-ai-summarizer-and-board-generator`. [Trello](https://trello.com/c/dWcJRSiY/79-t-073-build-ai-card-comment-summarizer-ai-board-generator-from-prompt)
- `T-074`: Xây dựng Dòng thời gian (Gantt), Chế độ Xem Lịch & Giới hạn WIP theo Cột. Xuan Le (@xuanle2), `board`, `frontend`. Công sức L (5 ngày). Nhánh `feature/T-074-timeline-calendar-and-wip-limits`, OpenSpec `t-074-timeline-calendar-and-wip-limits`. [Trello](https://trello.com/c/RMk2fjJS/81-t-074-build-timeline-gantt-calendar-view-column-wip-limits)
- `T-075`: Hiện thực Quy tắc Tự động hóa Bảng (Butler-lite), Mẫu Thẻ & Công việc Định kỳ. Xuan Le (@xuanle2), `board`, `frontend`. Công sức L (6 ngày). Nhánh `feature/T-075-board-automation-and-templates`, OpenSpec `t-075-board-automation-and-templates`. [Trello](https://trello.com/c/4cVNRAjv/82-t-075-implement-board-automation-rules-butler-lite-task-templates-recurring-tasks)
- `T-076`: Hiện thực Trường Tùy chỉnh Cơ bản & Xuất Bảng sang CSV/PDF. Xuan Le (@xuanle2), `board`, `frontend`. Công sức M (3 ngày). Nhánh `feature/T-076-custom-fields-and-export`, OpenSpec `t-076-custom-fields-and-export`. [Trello](https://trello.com/c/JmRwG3po/88-t-076-implement-lightweight-custom-fields-csv-pdf-board-export)
- `T-077`: Hoàn thiện UX Frontend — i18n (VI/EN), Phím tắt, Hiện diện Thời gian thực & Biểu cảm. Xuan Le (@xuanle2), `board`, `frontend`. Công sức M (4 ngày). Nhánh `feature/T-077-ux-polish-i18n-shortcuts-presence`, OpenSpec `t-077-ux-polish-i18n-shortcuts-presence`. [Trello](https://trello.com/c/tYLoOAOG/78-t-077-frontend-ux-polish-i18n-vi-en-keyboard-shortcuts-realtime-presence-reactions)

---

## 5. Tiêu chuẩn Định nghĩa Hoàn thành (Definition of Done - DoD)

Một ticket chỉ được coi là hoàn thành (chuyển sang cột `Done` trên Trello) khi thỏa mãn:

1. **Tuân thủ Kiến trúc:** `./gradlew :verifyModuleBoundaries` chạy qua với 0 cảnh báo vi phạm. Không có dependency chéo giữa các package `-impl`.
2. **Kiểm thử Tự động:** Các phương thức nghiệp vụ mới có Unit Test; các luồng API chính có Integration Test. Toàn bộ test suite `./gradlew check` chạy thành công.
3. **Frontend Compile & Lint:** `npm run build` không có lỗi TypeScript (`tsc -b`), `npm run lint` vượt qua 0 lỗi.
4. **Clean Code & Format:** Tuân thủ hướng dẫn tại `.agents/rules/coding-conventions.md`.
5. **Git Workflow:** Tạo branch theo cú pháp `feature/T-XXX-...`, commit theo chuẩn Conventional Commits, PR được review và squash-merge vào `develop`.
