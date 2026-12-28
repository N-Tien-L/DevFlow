# DevFlow — Kế hoạch Smoke Test trước khi Deploy

> **Phiên bản:** 1.0 — 2026-12-10
> **Người chịu trách nhiệm:** người thực hiện deploy (owner của môi trường)
> **Đối tượng đọc:** người deploy, reviewer, on-call
> **Trạng thái:** đã chạy thử toàn bộ trên stack Docker Compose với database mới —
> **124 PASS / 0 FAIL / 1 SKIP trong 19 giây** (chi tiết ở §11).

---

## 1. Mục tiêu

Smoke test này trả lời một câu hỏi duy nhất: **sau khi deploy, hệ thống có thực sự phục vụ được
các luồng nghiệp vụ chính không?** Nó không thay thế:

- Unit/integration tests của CI (`./gradlew check`, `npm test`) — xem cổng G0.
- Load test (k6, `loadtest/`) — chạy riêng trước khi mở traffic lớn.
- Security audit / pentest — xem `docs/ARCHITECTURE.md` §9 và các plugin bảo mật.

Phạm vi bao phủ **toàn bộ ticket đã Done** trên board Trello (T-000 → T-052): auth, workspace,
board/task, realtime STOMP, Git/CI webhook, AI, notification, PAT/MCP, observability và các
kiểm tra bảo mật/abuse cơ bản. Ma trận ticket → cổng ở §10.

---

## 2. Phân tầng và thời lượng

| Tầng | Chạy ở đâu | Công cụ | Thời gian | Bắt buộc |
|---|---|---|---|---|
| **L0 — Build & CI gates** | GitHub Actions / máy build | Gradle, npm, OpenSpec | ~10–15 phút | Có |
| **L1 — Automated smoke** | Staging hoặc Compose local | `scripts/smoke/smoke-test.sh` | ~20 giây | Có |
| **L2 — Manual UI** | Staging (trình duyệt thật) | Checklist §7 | 15–20 phút | Có |
| **L3 — Post-deploy read-only** | Production | `scripts/smoke/postdeploy-check.sh` | ~1 phút | Có |
| **L4 — Theo dõi sau deploy** | Production | Grafana/Prometheus/log | 30 phút | Có |

**Nguyên tắc:** L1 tạo và xoá dữ liệu thật (2 tài khoản, 2 workspace, board, task…). **Không chạy
L1 trên production.** Production chỉ chạy L3 (chỉ đọc) bằng một tài khoản smoke đã xác minh sẵn.

---

## 3. Điều kiện tiên quyết

### 3.1 Môi trường

**Local (đúng như đã kiểm chứng):**

```bash
docker compose up -d --build          # db, mailpit, backend, frontend, prometheus, grafana
docker compose ps                     # tất cả phải healthy
curl -s localhost:8080/api/v1/auth/health
```

**Staging/production:**

- API và SPA cùng origin qua reverse proxy (nginx/Cloudflare/PaaS); `/api`, `/ws`, `/sse`,
  `/mcp/` được proxy, `/actuator` bị chặn.
- Management port `8081` **không được publish** ra Internet. Script L1/L3 chỉ đọc actuator qua
  `--management-url` hoặc `docker compose exec backend` (mặc định khi chạy Compose).
- SMTP: local dùng Mailpit (`http://localhost:8025`); staging/production dùng relay thật.
- Nếu bật Turnstile, cần token thật cho bước đăng ký (mỗi tài khoản một token) và một token riêng
  cho `forgot-password`; token Turnstile chỉ dùng một lần.

### 3.2 Cấu hình bắt buộc trước khi deploy

Các biến dưới đây là **fail-closed** hoặc làm sai hành vi nghiệp vụ nếu để mặc định. Kiểm tra
bằng `docker compose config` / bảng environment của PaaS, **không** đọc file `.env` trên máy
người khác.

| Biến | Giá trị production | Nếu sai |
|---|---|---|
| `JWT_SECRET` | Chuỗi random ≥ 32 byte (`openssl rand -hex 32`) | Token có thể bị giả mạo; mặc định trong repo chỉ dùng local |
| `TURNSTILE_ENABLED` | `true` + `TURNSTILE_SECRET_KEY` | Bật mà thiếu key → **startup fail** |
| `VITE_TURNSTILE_SITE_KEY` / `VITE_TURNSTILE_REQUIRED` | Build arg của frontend | Widget không hiện, form public không được bảo vệ |
| `GITHUB_OAUTH_ENABLED` | `true` + client id/secret + callback đúng | Bật thiếu key → **startup fail**; callback sai → login GitHub lỗi |
| `GITHUB_OAUTH_SECURE_COOKIE` | `true` (HTTPS) | Cookie OAuth không được bảo vệ |
| `AI_PROVIDER` / `AI_REQUIRE_PROVIDER` | `gemini` hoặc `openai` + `true` | Để `deterministic`/`false` → AI trả lời offline, không phải hành vi production |
| `WEBSOCKET_ALLOWED_ORIGINS` | Danh sách origin HTTPS chính xác | Wildcard/để trống → **startup fail**; sai origin → realtime bị chặn |
| `FRONTEND_BASE_URL` | `https://app.example.com` | Link verify/reset/invite trỏ sai |
| `MAIL_HOST/PORT/USER/PASSWORD`, `MAIL_SMTP_AUTH`, `MAIL_STARTTLS` | Relay thật | Không gửi được email; circuit breaker mở |
| `REGISTRATION_MX_CHECK_ENABLED` | `true` | Cho phép đăng ký domain không nhận mail |
| `DB_POOL_SIZE` × số instance | < `max_connections` của PostgreSQL | Cạn connection, 503 `DATABASE_BUSY` |
| `SPRING_THREADS_VIRTUAL_ENABLED` | `true` (rollback: `false`) | Rollback nhanh T-050 |
| `SCHEDULING_POOL_SIZE` | `1` | Chạy job song song ngoài kiểm soát |
| `BOARD_GIT_AUTO_TRANSITION_ENABLED` | `true` nếu demo auto-transition | Để `false` → task không tự chuyển cột theo Git |
| `GIT_OUTBOX_WORKER_ENABLED` | `true` | Webhook vẫn ghi outbox nhưng không giao event |
| `CI_LOG_FETCH_ENABLED`, `CI_FAILURE_PUBLISH_ENABLED`, `CI_LOG_RETENTION_ENABLED` | `true` nếu demo CI summarization | Không fetch/summarize log CI |
| `devflow.gitci.github-webhook.enabled` + bindings | `true` + secret/repository khớp bảng `repositories` | Webhook trả 503 `WEBHOOK_UNAVAILABLE` |
| `MANAGEMENT_PORT` | `8081`, chỉ nội bộ | Lộ health/metrics ra Internet |
| `FORWARD_HEADERS_STRATEGY` / `TOMCAT_REMOTE_IP_HEADER` | `native` / `X-Forwarded-For` | Rate limit theo IP sai; xem cảnh báo Cloudflare trong `.env.example` |

> **Build arg frontend:** `docker-compose.yml` không truyền `VITE_TURNSTILE_*` vào image frontend.
> Pipeline deploy phải truyền lúc build (`docker build --build-arg VITE_TURNSTILE_SITE_KEY=...
> --build-arg VITE_TURNSTILE_REQUIRED=true`), nếu không widget sẽ không hiện dù backend enforce
> Turnstile.

> **Flyway:** migration chạy lúc startup (`ddl-auto=validate`). Trước deploy phải backup DB.
> Migration là **forward-only** — rollback code không rollback schema; mọi thay đổi phá vỡ tương
> thích phải theo mô hình expand/contract.

### 3.3 Dữ liệu test

- Script L1 tự sinh 2 email dạng `smoke.a.<timestamp>@<domain>` và `smoke.b...`, với domain có MX
  hợp lệ (mặc định `gmail.com`). Trong Compose mail vào Mailpit, không ra ngoài.
- Cuối script: chuyển quyền workspace, xoá tài khoản A, xoá tài khoản B (kéo theo workspace/board/
  task). Đã kiểm chứng DB về 0 ở tất cả bảng liên quan.
- Nếu chạy lại trong vòng 10 phút trên cùng IP: bucket đăng ký (3 lượt/10 phút) đã cạn. Bucket
  nằm trong RAM → `docker compose restart backend` để xoá, rồi chạy lại.
- Trên staging dùng một domain test thật của team; trên production dùng tài khoản smoke cố định
  cho L3.

### 3.4 Công cụ

`curl`, `jq`, `openssl`, `docker compose`; Node.js 22 cho frontend gates và probe STOMP/MCP;
trình duyệt cho L2.

> **Ghim runtime giống CI:** backend cần **JDK 21** (Gradle 8.14 không chạy trên JDK 25), frontend
> gates cần **Node 22** (Node 26 hiện làm hỏng một test jsdom). Nếu máy khác chuẩn, chạy G0 trong
> container CI từ thư mục gốc repo:
> `docker run --rm --network host -v "$PWD:/workspace" -v /var/run/docker.sock:/var/run/docker.sock -w /workspace/backend eclipse-temurin:21-jdk ./gradlew check :verifyModuleBoundaries`
> (mount cả repo, không chỉ `backend/`: test observability tìm `infra/`, `frontend/nginx.conf` và
> `docker-compose.yml` từ gốc repo).

---

## 4. Thứ tự chạy và tiêu chí dừng

```
G0 build/CI ──► G1 hạ tầng ──► G2–G8 nghiệp vụ ──► G9–G12 tích hợp/bảo mật
                                                   │
                                                   ├─► L1 script (tự động)
                                                   └─► L2 UI (thủ công)
                                                          │
                                                          ▼
                                              L3 post-deploy ──► L4 theo dõi 30'
```

Dừng ngay và rollback nếu:

- Bất kỳ cổng G1 nào fail (health, DB, edge, Prometheus).
- G2/G4 fail (đăng ký, verify, login, reset, thu hồi session).
- G5/G6 fail (workspace, board, task, phân quyền).
- Có 5xx không giải thích được, migration fail, hoặc response lộ stack trace.
- G12 fail (IDOR, rate limit, header bảo mật).

G7–G11 fail: đánh giá mức độ; có thể tắt feature flag tương ứng (notification/AI/webhook/realtime)
và vẫn deploy phần còn lại nếu nghiệp vụ chính không phụ thuộc.

---

## 5. Chi tiết các cổng

Mỗi case có ID dùng đúng trong output của script.

### G0 — Build và CI gates

```bash
cd backend && ./gradlew check :verifyModuleBoundaries
cd frontend && npm run lint && npm test && npm run build
openspec validate --all --strict
```

Kỳ vọng: tất cả xanh; CI trên PR gần nhất xanh; image build được
(`docker compose build backend frontend`). Ghi lại commit SHA và digest image vào biên bản.

### G1 — Hạ tầng, health và edge (G1-01 → G1-14)

| Case | Kiểm tra | Kỳ vọng |
|---|---|---|
| G1-01 | `/api/v1/auth/health` | 200, `status=UP` |
| G1-02..05 | health của boards/gitci/ai/notifications | 200 |
| G1-06..08 | actuator health qua management port | `UP`, `db=UP`, có `aiProvider` |
| G1-09 | `/actuator/health` trên API public | 404 |
| G1-10 | API qua edge SPA | 200 |
| G1-11 | deep link `/login` | 200 + app shell |
| G1-12 | `/actuator` qua edge | 404 |
| G1-13 | `/api/v1/boards` qua edge không token | 401 |
| G1-14 | Prometheus target `devflow-backend` | `up` (retry 30s sau restart) |

### G2/G3 — Vòng đời tài khoản (G2-01 → G3-04)

Đăng ký → email verify → xác minh → login → `/me` → refresh → sai mật khẩu bị 401 → token rác bị
401. Email lấy từ Mailpit (`/api/v1/messages`), token trích từ link `/verify-email?token=…`.

Điểm cần nhìn: response 201/200 đúng; 401 là `application/problem+json`; **không** có stack trace;
email verify chỉ dùng một lần.

### G4 — Quên/đặt lại mật khẩu (G4-01 → G4-07)

`forgot-password` → 202 (không tiết lộ email tồn tại) → token trong mail → `reset-password` → 200 →
**access token cũ 401**, **refresh token cũ 401**, mật khẩu cũ 401, mật khẩu mới login được.
Đây là kiểm tra hồi quy cho T-008 (thu hồi session toàn bộ).

### G5 — Workspace, lời mời, phân quyền (G5-01 → G5-12)

Tạo workspace (OWNER) → list → mời B (MEMBER) → B nhận mail → accept → members có 2 người →
B (MEMBER) mời người khác phải **403**. Kiểm tra email invitation trỏ `/invitations/accept`.

### G6 — Board, column, task (G6-01 → G6-31)

Tạo board → 3 cột (`TODO`, `IN_PROGRESS`, `DONE`) → task gán cho B → list → đọc task có `ETag` →
`PUT` thiếu `If-Match` = **428** → `PUT` đúng ETag = 200 → move sang In Progress → comment →
progress dashboard → board/task activity → Git/CI summaries/outbox → validation (`size=1000` = 400,
title rỗng = 400) → member đọc được board → **non-member đọc board workspace khác = 404** (ẩn sự
tồn tại, chống IDOR).

### G7 — Notification (G7-01 → G7-06)

Task gán cho B sinh notification cho B (không gửi cho actor) → `unread-count ≥ 1` → list → mark
read → read-all. Kiểm tra payload `type=task.created`, `title="Task assigned"`.

### G8 — AI (G8-01 → G8-06)

- `POST /api/v1/ai/task-breakdown` → 200, 3–5 subtasks có title.
- `POST /api/v1/ai/project-query` → 200, answer không rỗng, `totalTasks` khớp board.
- Query workspace không phải member → 403.

> L1 mặc định chạy `AI_PROVIDER=deterministic` (offline). Trên staging có key thật, chạy lại G8 và
> kiểm tra câu trả lời bám dữ liệu, không bịa. Đặt `AI_REQUIRE_PROVIDER=true` để chắc chắn không
> fallback im lặng.

### G9 — Git/CI webhook và outbox (G9-01 → G9-04)

- Webhook disabled: 503 `WEBHOOK_UNAVAILABLE` (mặc định local).
- Webhook enabled: request sai signature → 401 `WEBHOOK_UNAUTHORIZED`; ping có chữ ký đúng → 200
  (cần `SMOKE_GITHUB_REPOSITORY_ID`, `SMOKE_GITHUB_WEBHOOK_SECRET`, `SMOKE_GITHUB_REMOTE_ID`).
- Outbox FAILED: `GET /api/v1/gitci/workspaces/{id}/outbox/failed` → 200 (owner).
- Legacy `/api/v1/gitci/webhooks/git|ci` hiện trả **501** — đây là stub có chủ đích, không phải
  regression; không dùng cho demo.

### G10/G11 — PAT, MCP, realtime (G10-01 → G11-16)

- Tạo PAT `dfp_…` chỉ trả một lần; list không chứa raw token; PAT **không** dùng được cho REST
  (`/auth/me` = 401); SSE không token = 401; revoke = 204, SSE bằng token đã revoke = 401.
- STOMP: 2 user CONNECT; A subscribe `/topic/boards/{id}`, B tạo task → A nhận `CARD_CREATED`.
- B subscribe `/user/queue/notifications`; A gán task cho B → B nhận `task.created`.
- Chat: A gửi `/app/chat`, nhận chuỗi `CHUNK` và kết thúc bằng `END`.
- MCP: SSE → `initialize` → `tools/list` có `getMyTasks`, `lookupCiFailure`, `queryProject` →
  `getMyTasks` trả lời; `queryProject` workspace lạ trả `FORBIDDEN`.

### G12 — Bảo mật, rate limit, xoá tài khoản (G12-01 → G12-13)

- 401 là `problem+json`; có `X-Content-Type-Options: nosniff`, `X-Frame-Options`.
- Login sai liên tục → 429 kèm `Retry-After` và `code=RATE_LIMIT_EXCEEDED`.
- Xoá tài khoản khi còn thành viên khác trong workspace sở hữu → **409**; transfer ownership
  (`newOwnerId`) → 200, role ADMIN; xoá lại → 204, token cũ 401.
- Xoá tài khoản B (sở hữu workspace một mình) → 204, workspace/task bị xoá theo.

### G13 — UI thủ công

Xem checklist §7. Đây là nơi duy nhất xác nhận **render, responsive và UX**, vì script chỉ kiểm tra
HTTP/WS.

### G14 — Observability và hiệu năng

- Prometheus target `up`; Grafana `http://host:3001` (admin/admin local) mở dashboard
  `DevFlow — System Overview`, `JVM`, `Virtual Threads`.
- Trong 10 phút sau khi chạy smoke: error rate 5xx = 0, P95 các route CRUD < 200 ms (histogram
  `http_server_requests_seconds`), Hikari active < pool size.
- Log có `correlationId` cho request; không có token/mật khẩu/PII. (Repo hiện dùng log text, không
  phải JSON encoder — nếu hạ tầng yêu cầu JSON, kiểm tra cấu hình logging của môi trường.)
- Cảnh báo trong `infra/prometheus/alerts.yml` phải `inactive` ở trạng thái nghỉ.

### G15 — Production post-deploy (T-085 11.1: chỉ GET, token cấp sẵn)

```bash
SMOKE_ACCESS_TOKEN='<JWT ngắn hạn cấp sẵn>' \
SMOKE_EXPECT_GITHUB_OAUTH=1 \
scripts/smoke/postdeploy-check.sh \
  --api-url https://app.example.com \
  --frontend-url https://app.example.com \
  --prometheus-url https://prometheus.internal.example.com
```

Chỉ đọc: mọi probe đều là GET. Script không gọi login/refresh/đăng ký/cập nhật
và fail nếu response có `Set-Cookie`. Health, edge, actuator isolation, `/me`,
workspace/board list, notification count và providers đọc bằng token ngắn hạn cấp
sẵn qua `SMOKE_ACCESS_TOKEN` (hoặc `SMOKE_ACCESS_TOKEN_FILE`, quyền 600).
`SMOKE_LOGIN_EMAIL`/`SMOKE_LOGIN_PASSWORD` cũ bị từ chối có chủ đích. Smoke có ghi
chỉ chạy trên staging cách ly (`scripts/smoke/smoke-test.sh`).

Với hệ năm dịch vụ, dùng `scripts/split/hosted.sh probe`, lệnh này thêm `--split`: các route health của module khi đó phải trả 404
(xem [DEPLOY_SPLIT_VI.md](DEPLOY_SPLIT_VI.md)).

---

## 6. Chạy script tự động

```bash
# Local Compose (đầy đủ, kể cả realtime/MCP)
./scripts/smoke/smoke-test.sh

# Staging qua edge
./scripts/smoke/smoke-test.sh \
  --api-url https://staging.example.com \
  --frontend-url https://staging.example.com \
  --mailpit-url https://mailpit.staging.example.com

# Không có Node.js / không mở được WebSocket
./scripts/smoke/smoke-test.sh --skip-realtime --skip-mcp

# Production: chỉ đọc (T-085 11.1 — chỉ GET, token cấp sẵn)
SMOKE_ACCESS_TOKEN='<JWT ngắn hạn cấp sẵn>' \
  ./scripts/smoke/postdeploy-check.sh --api-url https://app.example.com --frontend-url https://app.example.com
```

**Exit code:** `0` = tất cả case đã chạy đều pass; `1` = có fail; `2` = lỗi tham số/công cụ.
Output ghi rõ `PASS/FAIL/SKIP` + ID để đối chiếu bảng trên và đính vào biên bản.

**Biến tuỳ chọn:**

| Biến | Ý nghĩa |
|---|---|
| `SMOKE_EMAIL_DOMAIN` | Domain có MX cho 2 tài khoản test (mặc định `gmail.com`) |
| `SMOKE_TURNSTILE_TOKEN` | Token Turnstile cho tài khoản A (khi bật bot protection) |
| `SMOKE_TURNSTILE_TOKEN_B` | Token Turnstile cho tài khoản B |
| `SMOKE_TURNSTILE_TOKEN_FORGOT` | Token Turnstile cho `forgot-password` (token dùng một lần, không tái sử dụng) |
| `SMOKE_GITHUB_REPOSITORY_ID` / `SMOKE_GITHUB_WEBHOOK_SECRET` / `SMOKE_GITHUB_REMOTE_ID` | Bật case ping webhook có chữ ký |
| `MANAGEMENT_URL` | Actuator origin nếu truy cập được (mặc định đọc qua `docker compose exec`) |
| `PROMETHEUS_URL` | Prometheus origin (mặc định `http://localhost:9090`) |

**Xử lý sự cố nhanh:**

| Triệu chứng | Nguyên nhân thường gặp | Cách xử lý |
|---|---|---|
| `G2-01` 429 | Bucket đăng ký 3/10 phút đã cạn | `docker compose restart backend` rồi chạy lại |
| `G2-02` không có mail | SMTP sai hoặc Mailpit sai URL | `docker compose logs mailpit`; kiểm tra `MAIL_*` |
| `G2-01` 400 `MX`/disposable | Domain không có MX hoặc bị chặn | Đổi `SMOKE_EMAIL_DOMAIN` sang domain thật |
| `G2-01` 400 Turnstile | Bật Turnstile nhưng thiếu token | Truyền `SMOKE_TURNSTILE_TOKEN` (và `_B` cho tài khoản thứ hai) |
| `G4-01` 400 Turnstile | `forgot-password` cũng được bảo vệ | Truyền `SMOKE_TURNSTILE_TOKEN_FORGOT` (token mới) |
| `G11` WS 403 | `WEBSOCKET_ALLOWED_ORIGINS` không chứa origin | Sửa env, restart backend |
| `G11` MCP 401 | PAT hết hạn/đã revoke | Chạy lại từ đầu (script tạo PAT mới) |
| `G1-14` Prometheus down | Vừa restart, chưa scrape | Script tự retry 30s; nếu vẫn down xem target/log |
| `--management-url` fail | 8081 không publish (đúng thiết kế) | Dùng `docker compose exec` hoặc chạy trong mạng nội bộ |

---

## 7. Checklist UI thủ công (L2)

Mở 2 trình duyệt (hoặc 1 incognito) để kiểm tra realtime. Dùng tài khoản từ script L1 nếu còn,
hoặc tạo tay.

| # | Luồng | Kỳ vọng |
|---|---|---|
| U1 | `/register` | Validate client; mật khẩu yếu bị chặn; Turnstile hiện (staging); thành công → thông báo kiểm tra email |
| U2 | Link verify trong mail | `/verify-email?token=…` thành công; dùng lại token báo lỗi/hết hạn |
| U3 | `/login` sai mật khẩu | Lỗi inline, không lộ email tồn tại; đúng → vào workspace |
| U4 | Session hết hạn | Refresh thất bại → về login, `returnTo` đúng trang đang xem |
| U5 | `/workspaces` rỗng | Empty state rõ; tạo workspace; chuyển workspace |
| U6 | `/workspaces/new` | Tạo mới, chuyển vào workspace |
| U7 | Mời thành viên | Mail tới; mở `/invitations/accept`; đúng email mới nhận; sai tài khoản báo lỗi |
| U8 | Board | Tạo board/cột/task; kéo-thả cột và card; reload vẫn giữ vị trí |
| U9 | Task modal | Markdown description, priority, assignee, due date, comment; lưu và mở lại đúng |
| U10 | Filter/search | Tìm theo mã `T-…`/tiêu đề; lọc assignee/priority; empty state |
| U11 | Realtime | 2 tab cùng board: kéo card ở tab A → tab B cập nhật < 2s |
| U12 | Insights | Progress chart, số done/pending/overdue khớp task thực tế |
| U13 | Activity | Board/task activity có actor + thời gian, mới nhất trước |
| U14 | Git badges | Có dữ liệu Git → badge commit/PR/CI đúng; không có → empty/degraded banner, không vỡ layout |
| U15 | Chat panel | Mở, hỏi, streaming từng chunk, kết thúc sạch; tạo task từ proposal → board cập nhật realtime |
| U16 | Notification bell | Badge unread; realtime khi được gán task; mark read/read-all |
| U17 | `/account` | Tạo PAT (copy một lần), list prefix, revoke; GitHub link/unlink nếu bật; xoá tài khoản yêu cầu mật khẩu |
| U18 | Responsive | 375px / 768px / 1440px: không scroll ngang, tap target đủ lớn, chat/notification không che nội dung |
| U19 | Lỗi mạng | API 401/403/500 hiển thị thông báo thân thiện, không trắng trang, không lộ stack trace |
| U20 | Lazy routes | `/boards/:id` tải modal chi tiết; refresh deep link không 404 |

---

## 8. Tiêu chí đạt và rollback

### 8.1 Điều kiện PASS

- G0 xanh; G1 đủ 14 case; L1 exit 0 (0 fail); L2 không có lỗi P0/P1; L3 pass.
- Không có 5xx mới trong 30 phút sau deploy; Prometheus target up; alert im lặng.
- Không có dữ liệu test sót lại trên production (L3 không ghi).

### 8.2 Khi nào rollback

Rollback ngay nếu: health fail > 2 phút; login/verify/reset fail; IDOR/phân quyền fail; migration
fail; lỗi 5xx > 1% kéo dài 5 phút; P95 > 1s kéo dài 10 phút; mất realtime toàn bộ.

### 8.3 Cách rollback

1. Deploy lại image tag trước đó (giữ tag cũ, không dùng `latest`).
2. Tắt feature nóng bằng biến môi trường, không cần build lại:
   - `GIT_OUTBOX_WORKER_ENABLED=false` (dừng giao event Git, vẫn nhận webhook).
   - `BOARD_GIT_AUTO_TRANSITION_ENABLED=false` (dừng auto-move task).
   - `AI_RISK_SCAN_ENABLED=false` (dừng quét deadline; pace/purge vẫn chạy).
   - `SPRING_THREADS_VIRTUAL_ENABLED=false` (quay lại platform threads).
3. **Không** chạy down migration. Nếu schema mới gây lỗi, rollback code phải tương thích
   (expand/contract) hoặc khôi phục DB từ backup theo runbook.
4. Ghi incident: thời điểm, gate fail, log correlationId, image digest.

---

## 9. Bằng chứng và sign-off

Đính kèm vào PR/release (mẫu biên bản: [smoke/REPORT_TEMPLATE.md](smoke/REPORT_TEMPLATE.md)):

- Commit SHA + image digest backend/frontend.
- Log L1 (`smoke-test.sh` full output) và L3.
- Screenshot L2 cho U8/U11/U15/U16/U18 (tối thiểu).
- Ảnh Grafana 10 phút sau deploy (error rate, P95, Hikari, JVM).
- Bảng sign-off:

| Vai trò | Tên | Kết quả | Thời điểm |
|---|---|---|---|
| Deployer | | ☐ Pass | |
| Reviewer | | ☐ Pass | |
| On-call 30' | | ☐ Ổn định | |

---

## 10. Ma trận ticket → cổng

| Ticket | Nội dung | Cổng |
|---|---|---|
| T-000, T-001, T-010, T-020 | ERD, Flyway, schema board/gitci | G0, G1 (24 migration), G6 |
| T-002, T-003, T-004, T-005 | Auth entity, JWT, /login /me /workspaces, AuthProvider | G2, G4, G12 |
| T-004A, T-004B, T-006 | Registration + verify, anti-abuse/Turnstile, UI auth | G2, U1–U4 |
| T-007, T-007B | Workspace + invitation, trang accept | G5, U5–U7 |
| T-008 | Forgot/reset password | G4, U3 |
| T-009 | Account deletion (GDPR) | G12 |
| T-011, T-012, T-013 | Board/column/task CRUD, move | G6, U8–U10 |
| T-014, T-015, T-016, T-017, T-018 | Event, STOMP, board UI, task modal, STOMP client | G6, G11, U8–U11 |
| T-021, T-022, T-023 | Webhook HMAC, parser, domain events | G9 |
| T-024 | Auto transition | G9 (flag), U14 |
| T-025 | CI failure receiver | G9 |
| T-026 | Git/CI badges UI | U14 |
| T-030, T-031 | ChatClient + resilience, CI summarizer | G8, G9 |
| T-032, T-033, T-034, T-036 | Breakdown, Q&A, STOMP chat, ChatPanel | G8, G11, U15 |
| T-035, T-038 | MCP server, PAT | G10, G11 |
| T-037 | Deadline risk | G8, G14 (scan log) |
| T-040A, T-040B | Notification service + bell | G7, G11, U16 |
| T-041, T-042, T-046, T-047, T-048, T-050, T-051, T-052 | Integration suite, Grafana, proxy IP, outbox ops, UI polish, virtual threads, cross-module, progress/activity | G0, G1, G6, G9, G12, G14, U12–U13, U18 |

---

## 11. Kết quả kiểm chứng ngày 2026-12-10

> Biên bản đầy đủ (môi trường, bằng chứng, sign-off):
> [smoke/REPORT-2026-12-10.md](smoke/REPORT-2026-12-10.md).

- Stack: Docker Compose (PostgreSQL 17, backend, frontend, Mailpit, Prometheus, Grafana), DB **mới
  hoàn toàn** (`docker compose down -v` rồi `up -d`).
- G0: `./gradlew check :verifyModuleBoundaries` trong container JDK 21 → **BUILD SUCCESSFUL**, 1411
  test / 0 fail / 1 skip; `npm run lint && npm test && npm run build` (Node 22) → 36 file / 300 test
  pass và bundle production build được; `openspec validate --all --strict` → 5/5; CI trên `develop`
  xanh tại commit `c7c6a6c`.
- Flyway: **24 migration** thành công (`flyway_schema_history`).
- `scripts/smoke/smoke-test.sh`: **124 PASS / 0 FAIL / 1 SKIP / 19s**.
  - SKIP duy nhất: `G9-04` signed GitHub ping (chưa cấu hình binding/secret trong môi trường local;
    case 503/401 vẫn chạy).
- Prometheus target `devflow-backend` = `up`; metrics `http_server_requests_seconds`,
  `devflow_*` có mặt.
- Sau khi script xoá tài khoản: `users=0, workspaces=0, boards=0, tasks=0, notifications=0`.
- `scripts/smoke/postdeploy-check.sh` (với tài khoản smoke tạm): **22 PASS / 0 FAIL / 1 SKIP**.

---

## 12. Giới hạn và rủi ro còn lại

Các mục sau **không** được L1/L3 chứng minh; cần kiểm tra riêng khi demo/deploy:

1. **GitHub OAuth end-to-end** cần GitHub App thật + trình duyệt (U17). Local mặc định tắt.
2. **AI provider thật** (Gemini/OpenAI): L1 dùng deterministic. Chạy lại G8 trên staging với key
   thật; kiểm tra `AI_REQUIRE_PROVIDER=true` không fallback.
3. **CI log thật từ GitHub Actions**: cần repository binding + `CI_LOG_FETCH_ENABLED=true` +
   token; L1 chỉ kiểm tra endpoint và outbox.
4. **Webhook ping có chữ ký**: cần binding; xem hướng dẫn `devflow.gitci.github-webhook` và bảng
   `repositories`.
5. **Deadline risk scan**: chạy theo cron giờ; L1 chỉ thấy job trong log/metric. Muốn test ngay,
   đặt `AI_RISK_SCAN_CRON=0 * * * * *`, tạo task due < 24h gán cho B, đợi 1 phút, kiểm tra
   notification `risk.deadline_flagged`.
6. **Email deliverability thật** (SPF/DKIM/DMARC, relay rate limit) — ngoài phạm vi smoke.
7. **TLS/HSTS/WAF/Cloudflare** — kiểm tra ở edge, không thuộc app.
8. **Tải cao/đa instance**: dùng `loadtest/k6`; kiểm tra outbox lease và scheduler khi scale > 1.
9. **Structured JSON logging**: code hiện log text có `correlationId`; nếu hạ tầng yêu cầu JSON,
   cấu hình encoder ở môi trường deploy và kiểm tra lại.
10. **CORS/WebSocket origin allow-list, giới hạn body và render XSS** được enforce trong code/config
    nhưng L1 không assert; kiểm tra bằng trình duyệt từ origin lạ, payload quá lớn, và render một
    task title chứa HTML (phải hiển thị dạng text).