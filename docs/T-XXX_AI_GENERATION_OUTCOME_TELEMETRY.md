**Closed-Loop Workspace Intelligence** · [T-XXX](T-XXX_AI_GENERATION_OUTCOME_TELEMETRY.md) · [T-YYY](T-YYY_WORKSPACE_CI_RESOLUTION_MEMORY.md) · [T-ZZZ](T-ZZZ_ADAPTIVE_RISK_AND_LEARNING_EVALUATION.md)

# DevFlow — Closed-Loop Workspace Intelligence

**Engineering Specifications & Academic Report-Ready Brief**

| Thuộc tính | Nội dung |
|---|---|
| Initiative | Closed-Loop Workspace Intelligence |
| Mục tiêu | AI cải thiện chất lượng hỗ trợ dựa trên lịch sử sử dụng và kết quả công việc thực tế của từng workspace |
| Phương pháp | Outcome telemetry, Retrieval-Augmented Generation, Bayesian calibration, longitudinal evaluation |
| Codebase baseline | `develop` tại commit `4457a19`, trùng `origin/develop` tại thời điểm khảo sát |
| Database baseline | PostgreSQL 17, hỗ trợ `pgvector` tùy cấu hình, Flyway hiện tới V46 |
| Trạng thái | Research & Engineering Specification Draft |
| Phạm vi tài liệu | Ba ticket đề xuất, chưa tạo OpenSpec change, migration hoặc Trello card |

---

# I. Kết quả nghiên cứu codebase

## 1. DevFlow hiện đang có những gì?

Kết quả khảo sát cho thấy DevFlow đã sở hữu phần lớn hạ tầng cần thiết để xây dựng một hệ thống AI có khả năng thích nghi theo thời gian.

Phần còn thiếu quan trọng nhất là **liên kết đầu ra AI với kết quả thực tế xảy ra sau khi người dùng nhận được đầu ra đó**.

### 1.1. AI capabilities và observability

| Thành phần hiện có | Kết quả khảo sát | Giá trị cho initiative |
|---|---|---|
| [AiFeature.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/llm/AiFeature.java) | Định nghĩa 8 feature gồm `PROJECT_QA`, `TASK_BREAKDOWN`, `CI_SUMMARY`, `CHAT`, `SUGGESTED_FIX`, `AI_CHECKLIST`, `TASK_SUMMARY`, `BOARD_DRAFT` | Dùng làm tập phân loại hữu hạn cho telemetry |
| [AiMetrics.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/llm/AiMetrics.java) | Đã đo requests, latency, tokens, repair retries, wasted tokens, structured output fallback và QA abstention | Mở rộng để đo usefulness, acceptance và learning effectiveness |
| [AiChatGateway.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/llm/AiChatGateway.java) | Phân giải model options, structured completion, provider response và token usage | Cung cấp model thực tế và chi phí generation |
| [AiProperties.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/config/AiProperties.java) | Có per-feature configuration, embedding configuration, risk configuration | Điểm cấu hình feature flags, thresholds, retention |
| [PromptDefense.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/security/PromptDefense.java) | Có stripping, delimiter escaping, quarantine, datamarking, spotlighting và sandwich reminder | Nền tảng bảo vệ dữ liệu memory trước prompt injection |
| [AiWorkspaceWriteFence.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/AiWorkspaceWriteFence.java) | Kiểm tra quyền ghi dữ liệu workspace qua synchronous event | Bảo vệ dữ liệu mới trước race condition khi xóa workspace |

**Khoảng trống đã xác định**

- Chưa có generation trace thống nhất cho toàn bộ vòng đời đề xuất AI.
- Chưa có quan hệ truy vết giữa generation, feedback và downstream outcome.
- Chưa có persistent workspace resolution memory.
- Chưa có tập dữ liệu prediction/outcome đầy đủ để đánh giá và hiệu chỉnh deadline risk.
- Chưa có cơ chế đánh giá AI thích nghi theo thời gian bằng dữ liệu production có kiểm soát.

### 1.2. Các feature có thể thu thập tín hiệu thực tế

| Feature | Backend hiện có | Điểm ghi nhận tín hiệu phù hợp |
|---|---|---|
| `TASK_BREAKDOWN` | [TaskBreakdownService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/breakdown/TaskBreakdownService.java) | [TaskProposalCard.tsx](../frontend/src/components/chat/TaskProposalCard.tsx) cho phép sửa title và tạo từng task |
| `AI_CHECKLIST` | [AiChecklistService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/AiChecklistService.java) | [TaskAiFixSection.tsx](../frontend/src/components/board/TaskAiFixSection.tsx) cho phép chọn, sửa và lưu từng checklist item |
| `BOARD_DRAFT` | [BoardDraftService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/draft/BoardDraftService.java) | [AiBoardDraftModal.tsx](../frontend/src/components/board/AiBoardDraftModal.tsx) có review, regenerate và atomic save |
| `SUGGESTED_FIX` | [SuggestedFixService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/fix/SuggestedFixService.java) | Copy remediation Markdown, MCP handoff và yêu cầu generation mới |
| `CI_SUMMARY` | [CiFailureSummarizerService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/ci/CiFailureSummarizerService.java) | Kết quả tóm tắt được lưu, có cơ chế fallback và nâng cấp fallback thành LLM summary |

Có ba chi tiết cần đặc biệt lưu ý khi triển khai.

1. `TASK_BREAKDOWN` còn được gọi từ [ChatStreamService.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatStreamService.java) qua `proposeVerifiedMember()`. Instrumentation chỉ đặt ở REST controller sẽ bỏ sót luồng chat.
2. AI Checklist có thể lưu thành công một phần. Nếu người dùng chọn 5 item nhưng chỉ lưu được 3 thì telemetry phải phản ánh đúng 3 item thành công.
3. MCP handoff hiện sao chép lệnh `lookupTaskFailure(...)`. Thao tác này thể hiện ý định sử dụng, chưa chứng minh IDE agent đã sửa lỗi.

### 1.3. Nền tảng database và domain events

| Migration hiện có | Dữ liệu thực tế | Giới hạn cần giải quyết |
|---|---|---|
| [V14 — AI CI summaries](../backend/app/src/main/resources/db/migration/V14__ai_ci_summaries.sql) | `ai_ci_summaries`, source `LLM` hoặc `FALLBACK` | Không chứa lịch sử người dùng áp dụng fix |
| [V20 — CI summary workspace](../backend/app/src/main/resources/db/migration/V20__ai_ci_summaries_workspace.sql) | Bổ sung workspace, provider run và attempt | Cần bảo toàn định danh chính xác từng lần chạy |
| [V23 — Deadline risk](../backend/app/src/main/resources/db/migration/V23__ai_deadline_risk.sql) | `ai_task_completions`, `ai_deadline_risk_flags` | Thiếu prediction history của task không được cảnh báo |
| [V30 — Dependencies & estimation](../backend/app/src/main/resources/db/migration/V30__task_dependencies_and_estimation.sql) | `issue_type`, `story_points`, `task_links` | Chưa được đưa vào risk calibration |
| [V34 — Sprint reports](../backend/app/src/main/resources/db/migration/V34__backlog_sprints_and_reports.sql) | `task_status_transitions` | Thuộc Board, AI phải truy vấn thông qua `board-api` |
| [V38 — CI clustering](../backend/app/src/main/resources/db/migration/V38__ci_failure_clustering.sql) | `ci_failure_clusters`, `normalized_hash`, `cluster_id`, embedding tùy khả dụng | Biết các lỗi tương tự nhau, chưa biết cách giải quyết thành công |
| [V42 — Board draft receipts](../backend/app/src/main/resources/db/migration/V42__board_draft_save_idempotency.sql) | Idempotency receipt của Board draft save | Có thể tận dụng để xác nhận downstream outcome |
| [V44 — HNSW & centroid](../backend/app/src/main/resources/db/migration/V44__ci_failure_clustering_hnsw_and_centroid.sql) | Persistent centroid, centroid sum, model key, dimensions, HNSW cosine index | Là nền tảng retrieval, do GitCI sở hữu |

Các API công khai hiện có cần được giữ đúng ranh giới.

- [BoardApi.java](../backend/board-api/src/main/java/io/devflow/board/api/BoardApi.java) cung cấp task context, task summary và danh sách deadline candidates.
- [TaskDeadlineCandidate.java](../backend/board-api/src/main/java/io/devflow/board/api/TaskDeadlineCandidate.java) hiện chỉ chứa task, workspace, assignee, due date và status category.
- [GitCiApi.java](../backend/gitci-api/src/main/java/io/devflow/gitci/api/GitCiApi.java) cung cấp failed attempt theo task và task Git summaries.
- [TaskFailedCiAttempt.java](../backend/gitci-api/src/main/java/io/devflow/gitci/api/TaskFailedCiAttempt.java) có `failureId`, `pipelineId`, `commitSha`, `providerRunId`, `runAttempt`, nhưng chưa trả `clusterId` hoặc `normalizedHash`.
- [TaskCiSummaryResolver.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/ci/TaskCiSummaryResolver.java) đã xử lý việc xác minh failed attempt có thực sự liên kết với task trong workspace hay không.

### 1.4. Những giới hạn quan trọng của dữ liệu hiện tại

**Giới hạn 1 — Không thể suy ra nguyên nhân CI xanh chỉ từ PR merge.**

[GitPrMergedEvent.java](../backend/common/src/main/java/io/devflow/common/event/GitPrMergedEvent.java) có task, repository, workspace và PR URL. Event này chưa cung cấp đủ bằng chứng về merge commit, workflow và lần chạy CI thành công tương ứng.

Vì vậy, cần bổ sung provenance trong GitCI trước khi coi CI recovery là bằng chứng mạnh.

**Giới hạn 2 — Không thể tính FPR đúng từ bảng risk flags hiện tại.**

`ai_deadline_risk_flags` chỉ lưu các task đã được flag. Để tính false-positive rate cần cả những task hoàn thành đúng hạn mà hệ thống đã quyết định không cảnh báo.

**Giới hạn 3 — Completion hiện tại chưa phải historical outcome ledger.**

[TaskCompletionTracker.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/risk/TaskCompletionTracker.java) theo dõi task đi vào `DONE` và loại khỏi pace khi task rời `DONE`. Dữ liệu pace được giữ mặc định 30 ngày.

Ngoài ra, migration V34 đã backfill một số trạng thái ban đầu từ dữ liệu task. Những bản ghi này không đủ để khôi phục chính xác toàn bộ cycle time lịch sử.

**Giới hạn 4 — Có thay đổi hành vi cần cập nhật OpenSpec.**

[AI Suggested Fix & Checklist spec](../openspec/specs/ai-suggested-fix-and-checklist/spec.md) hiện có scenario yêu cầu generation không ghi thêm AI table row.

Ticket 1 cần sửa delta specification để cho phép ghi metadata telemetry có giới hạn, đồng thời giữ nguyên nguyên tắc AI không tự sửa dữ liệu Board.

---

## 2. Quan hệ với T-080, T-081 và T-082

| Change đã khảo sát | Năng lực kế thừa | Phần mở rộng trong initiative |
|---|---|---|
| [T-080](../openspec/changes/t-080-fix-ci-summary-and-clustering-p0/proposal.md) | Log reduction, CI summary repair, independent embeddings, normalized signature, persistent centroid | Retrieval các resolution đã được xác nhận |
| [T-081](../openspec/changes/t-081-structured-breakdown-and-feature-routing/proposal.md) | Structured output, validator feedback, per-feature model routing | Gắn model/prompt version với downstream outcomes |
| [T-082](../openspec/changes/t-082-qa-grounding-spotlighting-chat-routing/proposal.md) | PromptDefense, spotlighting, grounding, chat routing | Bảo vệ memory và kiểm soát nguồn tri thức được đưa vào prompt |

Ba change này đã có các thành phần tương ứng trong checkout được khảo sát. Initiative mới kế thừa trực tiếp những thành phần đó.

---

## 3. Kiến trúc tổng thể đề xuất

```text
                    CLOSED-LOOP WORKSPACE INTELLIGENCE

+--------------------------------------------------------------------+
|                  WORKSPACE USERS & REAL WORK                        |
|                                                                    |
|  Create task    Review checklist    Apply fix    Complete task       |
|  Edit draft     Copy MCP command    Merge PR     CI turns green      |
+------------------------------+-------------------------------------+
                               |
                               v
+--------------------------------------------------------------------+
| T-XXX  GENERATION TRACE & OUTCOME TELEMETRY                          |
|                                                                    |
| Generation ID -> Explicit feedback -> Verified / observed outcomes  |
| Prompt version   Reason codes         Accept, edit, drop, recovery   |
| Model key        Actor scope          Provenance and confidence       |
+----------------------+---------------------------+-----------------+
                       |                           |
                       v                           v
+----------------------------------+  +--------------------------------+
| T-YYY  CI RESOLUTION MEMORY      |  | T-ZZZ  ADAPTIVE CALIBRATION    |
|                                  |  |                                |
| Similar failures                 |  | Predicted vs actual outcomes   |
| Verified resolutions             |  | Workspace cycle time           |
| Cluster / hash / vector          |  | Bayesian shrinkage             |
| Ranking / decay / citations      |  | Safe bounded adaptation        |
+----------------+-----------------+  +---------------+----------------+
                 |                                    |
                 v                                    v
+----------------------------------+  +--------------------------------+
| Better Suggested Fix             |  | Better deadline warnings       |
| Workspace-specific evidence      |  | Fewer unnecessary alerts      |
+----------------+-----------------+  +---------------+----------------+
                 |                                    |
                 +-----------------+------------------+
                                   |
                                   v
                  +----------------------------------+
                  | EVALUATION & SAFETY GATES        |
                  |                                  |
                  | Offline replay / online pilot    |
                  | Precision / FPR / helpfulness    |
                  | Tenant isolation / rollback      |
                  +----------------+-----------------+
                                   |
                                   +----> Next generation / scan
```

### Luận điểm nghiên cứu trung tâm

> DevFlow có thể cải thiện chất lượng hỗ trợ phát triển phần mềm theo thời gian bằng cách tích lũy bằng chứng về những giải pháp đã hữu ích và hiệu chỉnh quyết định dựa trên kết quả thực tế trong từng workspace, trong khi giữ nguyên trọng số của mô hình ngôn ngữ nền tảng.

Ba ticket tạo ra ba đóng góp kỹ thuật có thể đánh giá độc lập.

| Ticket | Đóng góp nghiên cứu | Câu hỏi cần trả lời |
|---|---|---|
| **T-XXX** | Outcome-aware telemetry | Làm thế nào đo được giá trị thực tế của đề xuất AI? |
| **T-YYY** | Workspace-specific non-parametric memory | Lịch sử giải quyết lỗi có giúp AI đưa ra fix tốt hơn cho lỗi mới tương tự? |
| **T-ZZZ** | Adaptive statistical calibration | Lịch sử thực hiện công việc có giúp cảnh báo deadline chính xác hơn? |

---

# II. T-XXX — AI Generation Trace, Explicit Feedback & Implicit Outcome Telemetry

## 1. Header

| Thuộc tính | Đề xuất |
|---|---|
| Title | Build AI Generation Trace, Explicit Feedback & Implicit Outcome Telemetry |
| Priority | P1 — Foundation, prerequisite của initiative |
| Type | Feature / AI Infrastructure / Data Engineering |
| Complexity | Large |
| Effort sơ bộ | 6–9 developer-days cho MVP |
| Primary owner | Tien Lam — `ai`, `auth`, AI frontend integration |
| Co-owner | Xuan Le — Board mutation confirmation và GitCI integration contracts |
| Advisor | Anh Ly Tuan — Research metrics và evaluation methodology |
| Affected modules | `ai-api`, `ai-impl`, `common`, `board-api`, `board-impl`, `app`, frontend |
| Dependencies | T-060, T-073, T-081, T-082 và workspace erasure infrastructure |
| Proposed change | `t-xxx-ai-generation-outcome-telemetry` |
| Migration | `V<next>__ai_generation_outcome_telemetry.sql` |

## 2. Problem Statement & Research Motivation

### 2.1. Vấn đề hiện tại

DevFlow có thể xác định một yêu cầu AI đã thành công về mặt kỹ thuật thông qua HTTP response, token usage và kết quả validation.

Tuy nhiên, các trường hợp sau đều có thể được hệ thống ghi nhận là thành công.

- AI tạo 8 subtasks nhưng người dùng bỏ toàn bộ.
- AI tạo 8 subtasks và người dùng sử dụng nguyên vẹn cả 8.
- AI trả về Suggested Fix hợp lệ về schema nhưng sai nguyên nhân lỗi.
- AI tạo checklist mà người dùng phải viết lại gần như toàn bộ.

Các trường hợp trên có giá trị sử dụng hoàn toàn khác nhau.

Nếu thiếu sự phân biệt này, việc tối ưu prompt, model routing và retrieval sẽ chủ yếu dựa trên benchmark tĩnh hoặc đánh giá thủ công.

### 2.2. Động lực nghiên cứu

Explicit feedback có giá trị vì phản ánh trực tiếp nhận xét của người dùng, nhưng thường có tỷ lệ phản hồi thấp và chịu selection bias.

Implicit feedback phản ánh hành vi thực tế với độ phủ cao hơn, nhưng cũng có thể bị diễn giải sai. Người dùng sao chép một đoạn fix có thể chỉ để đọc hoặc gửi cho đồng nghiệp.

Giải pháp đề xuất là lưu **nhiều loại bằng chứng độc lập**, có provenance, mức độ tin cậy và quy tắc sử dụng riêng.

### 2.3. Research question

**RQ1:** Có thể xây dựng một hệ thống đo lường AI usefulness có khả năng phân biệt technical success, user adoption và verified outcome với chi phí vận hành và rủi ro quyền riêng tư thấp hay không?

**Giả thuyết H1:** Telemetry kết hợp explicit và implicit signals sẽ cung cấp độ phủ đánh giá cao hơn phương pháp chỉ dùng explicit feedback.

---

## 3. Goals & Explicit Non-Goals

### Goals

- Gắn mỗi generation hợp lệ với một `generationId` duy nhất.
- Xác định được workspace, feature, prompt version, model và thời điểm generation.
- Thu thập structured feedback và downstream behavior.
- Phân biệt observed action với server-confirmed outcome.
- Hỗ trợ partial acceptance, retry, regenerate và idempotency.
- Cung cấp nguồn dữ liệu đầu vào cho Ticket 2 và Ticket 3.
- Hỗ trợ retention, erasure, rate limiting và anti-abuse.

### Non-goals

- Fine-tune LLM hoặc huấn luyện model bằng dữ liệu người dùng.
- Lưu toàn văn prompt, response, CI log, source code hoặc diff trong trace.
- Chấm điểm năng suất cá nhân, xếp hạng developer.
- Tự động thay đổi model routing hoặc prompt production dựa trên vote.
- Tự động tạo task, checklist hoặc sửa code khi chưa có thao tác xác nhận.
- Tạo dashboard quản trị AI toàn diện ở MVP.

---

## 4. Proposed Architecture & Data Flow

### 4.1. Generation lifecycle

```text
Frontend / Chat stream
         |
         | AI request
         v
+------------------------------+
| Existing AI feature service  |
| Membership + rate limit      |
+--------------+---------------+
               |
               v
+------------------------------+
| AiChatGateway                |
| Provider / model / tokens    |
| Validation / bounded retry   |
+--------------+---------------+
               |
               | Final validated response
               v
+------------------------------+
| GenerationTraceService       |  NEW
| Allocate generationId        |
| Persist minimal metadata     |
+--------------+---------------+
               |
               v
+------------------------------+
| Existing response + trace    |
| User reviews proposal        |
+---------+--------------+-----+
          |              |
          |              +-----------------------+
          v                                      v
+-----------------------+          +------------------------------+
| Explicit feedback     |          | Board mutation / UI action   |
| HELPFUL / NOT_HELPFUL |          | Create / edit / save / copy  |
+-----------+-----------+          +--------------+---------------+
            |                                     |
            v                                     v
+---------------------------------------------------------------+
| AI-owned feedback and outcome ledger                          |
|                                                               |
| CLIENT_OBSERVED | SERVER_CONFIRMED | SYSTEM_VERIFIED          |
+------------------------+--------------------------------------+
                         |
                         v
             Evaluation / Resolution Memory
```

`GenerationTraceService` là thành phần **đề xuất mới** trong `ai-impl`.

Trace được tạo tại cấp logical generation của feature service. Các lần retry nội bộ vẫn nằm trong cùng một generation.

Người dùng chủ động regenerate tạo generation mới và có thể liên kết với generation trước bằng `parent_generation_id`.

### 4.2. Instrumentation theo feature

| Feature | Đơn vị đánh giá | Implicit signals | Bằng chứng mạnh nhất trong Ticket 1 |
|---|---|---|---|
| `TASK_BREAKDOWN` | Proposed task | `ACCEPTED`, `EDITED_ACCEPTED`, `DROPPED`, `REGENERATED` | Board xác nhận tạo task |
| `AI_CHECKLIST` | Checklist item | `ACCEPTED`, `EDITED_ACCEPTED`, `DROPPED` | Board xác nhận tạo checklist item |
| `BOARD_DRAFT` | Draft và task trong draft | `SAVED`, `EDITED_SAVED`, `DISCARDED`, `REGENERATED` | Atomic save thành công |
| `SUGGESTED_FIX` | Remediation | `COPIED`, `MCP_HANDOFF_COPIED`, `REGENERATED`, `EDITED_CONFIRMED` | Người dùng xác nhận nội dung đã sửa và áp dụng |
| `CI_SUMMARY` | Stored summary version | `VIEWED`, `HELPFUL`, `NOT_HELPFUL` | Feedback trực tiếp trên summary |

`EDITED_CONFIRMED` đối với Suggested Fix là UI và contract mới. Hiện tại chưa có khả năng quan sát đầy đủ thao tác sửa code trong IDE.

### 4.3. Xác nhận downstream mutation

Đề xuất bổ sung metadata attribution tùy chọn trong request lưu Board.

```text
AI creates proposal
        |
        v
generationId + opaque itemId
        |
        v
User confirms Board mutation
        |
        v
Board validates and commits mutation
        |
        v
AiProposalAppliedEvent (NEW, common)
        |
        v
AI verifies workspace / actor / item
        |
        v
Record SERVER_CONFIRMED outcome
```

Board chỉ xử lý correlation metadata giới hạn kích thước. Board không import bất kỳ entity hoặc service nội bộ nào của AI.

Event cần được dispatch sau commit. Nếu yêu cầu outcome có độ bền cao, Board ghi receipt hoặc outbox cùng transaction nghiệp vụ và AI thực hiện reconciliation idempotent.

Lỗi telemetry không được rollback một Board mutation hợp lệ.

---

## 5. Data Model & Retention

Tất cả bảng dưới đây là **đề xuất mới**, do module AI sở hữu.

### 5.1. `ai_generation_traces`

| Column | Type | Ý nghĩa |
|---|---|---|
| `id` | UUID PK | Generation ID do server cấp |
| `workspace_id` | UUID NOT NULL | Tenant scope |
| `actor_id` | UUID NULL | Null với generation tự động |
| `feature` | VARCHAR(32) | Tên `AiFeature` |
| `prompt_version` | VARCHAR(64) | Phiên bản template thực tế |
| `model_key` | VARCHAR(255) | Provider và resolved model đã chuẩn hóa |
| `source` | VARCHAR(20) | `LLM`, `DETERMINISTIC`, `FALLBACK` |
| `task_id` | UUID NULL | Task liên quan nếu có |
| `failure_id` | UUID NULL | CI failure tương ứng |
| `parent_generation_id` | UUID NULL | Generation trước khi regenerate |
| `item_count` | INTEGER | Số đơn vị đề xuất được đánh giá |
| `attempt_count` | SMALLINT | Số lần generation/repair |
| `prompt_tokens` | INTEGER NULL | Tổng prompt tokens đã biết |
| `completion_tokens` | INTEGER NULL | Tổng completion tokens đã biết |
| `policy_version` | VARCHAR(64) NULL | Phiên bản retrieval hoặc adaptation |
| `experiment_arm` | VARCHAR(24) NULL | `CONTROL`, `ADAPTED`, `SHADOW` |
| `created_at` | TIMESTAMPTZ | Thời điểm generation |
| `expires_at` | TIMESTAMPTZ | Thời hạn retention |

Constraints và indexes:

- Check constraint trên feature, source và experiment arm.
- Token count không âm, dữ liệu usage không có thì giữ `NULL`.
- Index `(workspace_id, feature, created_at DESC)`.
- Index `(task_id)` và `(actor_id)` khi khác null.
- Index `(expires_at, id)` phục vụ batch purge.
- Internal FK cho parent generation với `ON DELETE SET NULL`.
- Không FK sang bảng của Auth, Board hoặc GitCI.

### 5.2. `ai_generation_items`

| Column | Type | Ý nghĩa |
|---|---|---|
| `id` | UUID PK | Opaque item ID |
| `generation_id` | UUID | FK nội bộ tới trace |
| `workspace_id` | UUID | Tenant scope |
| `item_index` | INTEGER | Vị trí ban đầu |
| `item_kind` | VARCHAR(24) | `TASK`, `CHECKLIST_ITEM`, `DRAFT`, `FIX` |
| `original_fingerprint` | BYTEA NULL | Keyed fingerprint phục vụ phân biệt sửa đổi nếu cần |
| `fingerprint_version` | SMALLINT NULL | Phiên bản canonicalization và key |

- Unique `(generation_id, item_kind, item_index)`.
- FK nội bộ đảm bảo generation và item cùng workspace.
- Không lưu nội dung gốc.
- Fingerprint chỉ dùng ở luồng có nhu cầu xác minh nội dung đã thay đổi. Dùng HMAC với khóa quản lý phía server, không lưu hash thuần của chuỗi ngắn dễ suy đoán.
- Fingerprint vẫn được quản lý như dữ liệu nhạy cảm và xóa cùng generation.

### 5.3. `ai_generation_feedback`

```text
id                 UUID PK
workspace_id       UUID NOT NULL
generation_id      UUID NOT NULL
actor_id           UUID NOT NULL
rating             VARCHAR(20) NOT NULL
reason_code        VARCHAR(40) NULL
created_at         TIMESTAMPTZ NOT NULL
updated_at         TIMESTAMPTZ NOT NULL
version            INTEGER NOT NULL
```

Unique `(generation_id, actor_id)`.

Bảng này lưu trạng thái vote hiện hành. Đổi vote cập nhật bản ghi hiện tại, giúp tránh đếm tăng giả khi người dùng bấm nhiều lần.

**Reason codes đề xuất**

| Helpful | Not helpful |
|---|---|
| `ACCURATE` | `INCORRECT` |
| `ACTIONABLE` | `NOT_ACTIONABLE` |
| `SAVED_TIME` | `IRRELEVANT` |
| `GOOD_COVERAGE` | `MISSING_CONTEXT` |
| `CLEAR_EXPLANATION` | `OUTDATED` |
| `RESOLVED_PROBLEM` | `UNSAFE_SUGGESTION` |

MVP không nhận free-text comment trong endpoint vote.

### 5.4. `ai_generation_outcomes`

```text
id                  UUID PK
workspace_id        UUID NOT NULL
generation_id       UUID NOT NULL
item_id             UUID NULL
actor_id            UUID NULL
signal_type         VARCHAR(32) NOT NULL
evidence_level      VARCHAR(24) NOT NULL
source_event_id     UUID NOT NULL
target_resource_id  UUID NULL
occurred_at         TIMESTAMPTZ NOT NULL
received_at         TIMESTAMPTZ NOT NULL
expires_at          TIMESTAMPTZ NOT NULL
```

Constraints:

- Unique `(workspace_id, source_event_id)`.
- Một item chỉ được tính một terminal acceptance hợp lệ.
- Index `(workspace_id, generation_id, occurred_at)`.
- Index `(target_resource_id)` phục vụ cleanup.
- Index `(expires_at, id)`.
- `occurred_at` do server xác nhận đối với server events.
- Client không được tự khai báo `SERVER_CONFIRMED`.

### 5.5. Retention và erasure

| Dữ liệu | Retention đề xuất |
|---|---:|
| Generation trace | 90 ngày |
| Generation item fingerprint | Tối đa 30 ngày |
| Explicit feedback | Tối đa 90 ngày |
| Implicit outcome | Tối đa 90 ngày |
| Metadata phục vụ correlation ngắn hạn | 7 ngày |
| Aggregate không định danh | Tối đa 365 ngày, chỉ khi thực sự không thể liên kết cá nhân |

Purge hằng ngày theo batch tối đa 1.000 rows mỗi transaction, giới hạn thời gian chạy và có thể tiếp tục từ batch kế tiếp.

Tích hợp vào các event hiện có:

- [WorkspaceErasureRequestedEvent.java](../backend/common/src/main/java/io/devflow/common/event/WorkspaceErasureRequestedEvent.java) — xóa toàn bộ dữ liệu workspace trong transaction erasure.
- [UserAccountDeletedEvent.java](../backend/common/src/main/java/io/devflow/common/event/UserAccountDeletedEvent.java) — xóa attribution, vote, actor-linked trace và dữ liệu dẫn xuất phụ thuộc actor.
- [TaskReferencesRemovedEvent.java](../backend/common/src/main/java/io/devflow/common/event/TaskReferencesRemovedEvent.java) — xóa trace/outcome tham chiếu task đã mất.
- `WorkspaceDeletedEvent` — cleanup bổ sung theo cơ chế hiện có.

**Ràng buộc triển khai quan trọng:** [RiskDataCleanupListeners.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/risk/RiskDataCleanupListeners.java) đã acknowledge `Participant.AI` khi workspace erasure.

Phải mở rộng orchestration hiện tại để tất cả AI-owned data được xóa thành công trước **một lần acknowledge duy nhất**.

---

## 6. API & Event Contracts

### 6.1. Mở rộng response generation

Các endpoint đã có:

```http
POST /api/v1/ai/task-breakdown
POST /api/v1/ai/tasks/{taskId}/checklist
POST /api/v1/ai/tasks/{taskId}/suggested-fix
POST /api/v1/ai/board-drafts
```

Bổ sung metadata tùy chọn vào response hoặc chat proposal metadata.

```json
{
  "generation": {
    "id": "c762dd8e-d01a-43ee-bef0-16fa463be032",
    "feedbackEnabled": true,
    "items": [
      {
        "id": "7dc5a56f-7786-4394-bc40-74c480652034",
        "index": 0
      }
    ]
  }
}
```

Các field nghiệp vụ cũ được giữ nguyên. Client cũ vẫn sử dụng được response.

Khi telemetry bị tắt hoặc không thể ghi trace, metadata có thể vắng mặt. Người dùng vẫn nhận được generation hợp lệ.

### 6.2. Explicit feedback endpoint mới

```http
PUT /api/v1/ai/generations/{generationId}/feedback
```

```json
{
  "rating": "NOT_HELPFUL",
  "reasonCode": "MISSING_CONTEXT"
}
```

- `200 OK` khi cập nhật hoặc tạo vote thành công.
- Idempotent đối với cùng trạng thái.
- Chỉ generation owner được vote với generation cá nhân.
- Với CI summary dùng chung, cho phép workspace member có quyền xem đúng task/attempt tương ứng.

```http
DELETE /api/v1/ai/generations/{generationId}/feedback
```

Cho phép người dùng rút vote của chính mình.

### 6.3. Client-observed outcome endpoint mới

```http
POST /api/v1/ai/generations/{generationId}/signals
```

```json
{
  "eventId": "a4559aeb-f5a3-4e6b-9413-052ebd4a5923",
  "signal": "MCP_HANDOFF_COPIED",
  "itemId": null
}
```

Server chỉ nhận allowlist các client signals phù hợp với feature.

### 6.4. Domain event mới

```text
AiProposalAppliedEvent implements DevFlowEvent

eventId
workspaceId
actorId
generationId
itemId
resourceId
resourceKind
occurredAt
```

Event đặt trong `common`, đăng ký wire name mới `ai.proposal_applied` trong `EventTypes` và cập nhật Event Catalog.

Nếu cần phân biệt edited acceptance ở server, Board xác nhận trạng thái resource đã lưu qua một read-only projection giới hạn trong `board-api`. AI tính fingerprint trong bộ nhớ rồi bỏ nội dung.

### 6.5. RFC 7807 ProblemDetail

Các code dưới đây là đề xuất cho API mới.

| HTTP | Code | Trường hợp |
|---|---|---|
| 400 | `AI_FEEDBACK_INVALID` | Rating và reason không tương thích |
| 400 | `AI_SIGNAL_INVALID` | Signal không thuộc feature |
| 401 | `AUTHENTICATION_REQUIRED` | Thiếu xác thực |
| 404 | `AI_GENERATION_NOT_FOUND` | Generation không tồn tại, hết hạn hoặc ngoài quyền truy cập |
| 409 | `AI_SIGNAL_CONFLICT` | Event ID bị tái sử dụng với payload khác |
| 429 | `AI_FEEDBACK_RATE_LIMITED` | Vượt quota |
| 503 | `AI_TELEMETRY_UNAVAILABLE` | Feedback storage tạm thời không khả dụng |

Giữ nguyên error semantics hiện tại của các endpoint generation.

---

## 7. Algorithm / Adaptation Mechanics

### 7.1. Phân cấp bằng chứng

| Level | Evidence | Ví dụ | Mục đích |
|---|---|---|---|
| E0 | Generated | AI trả response hợp lệ | Denominator |
| E1 | Client observed | Copy, regenerate, discard | Behavioral analytics |
| E2 | Explicit user judgment | Helpful, not helpful | Perceived usefulness |
| E3 | Server confirmed | Tạo task, lưu checklist | Adoption measurement |
| E4 | System verified | CI recovery có provenance | Resolution quality, Ticket 2 |

Không cộng trực tiếp các tín hiệu này thành một điểm thưởng duy nhất.

Ví dụ, một generation có đồng thời `COPIED` và `NOT_HELPFUL` vẫn phải bảo toàn cả hai bằng chứng.

### 7.2. Quy tắc xác định acceptance

```text
For each proposed item:

    If confirmed Board mutation exists:
        If canonical content matches:
            ACCEPTED
        Else if content modification is verified:
            EDITED_ACCEPTED
        Else:
            ACCEPTED_EDIT_UNKNOWN

    Else if explicitly discarded:
        DROPPED

    Else if observation window is still open:
        PENDING

    Else:
        UNOBSERVED
```

Không suy ra người dùng từ chối chỉ vì họ đóng modal, mất mạng hoặc hết thời gian quan sát.

Các trạng thái `PENDING` và `UNOBSERVED` được báo cáo riêng.

### 7.3. Công thức đánh giá

```text
Helpful rate
= Helpful votes / Valid votes

Explicit feedback coverage
= Generations with valid vote / Eligible generations

Acceptance rate
= Confirmed accepted items / Eligible proposed items

Edit-after-acceptance rate
= Edited accepted items / Accepted items with known edit state

Observed drop rate
= Explicitly dropped items / Eligible proposed items

Regeneration rate
= Generations followed by regeneration / Eligible generations

Outcome coverage
= Generations with observable downstream outcome
  / Eligible generations
```

Với acceptance, dùng cohort đã đủ 7 ngày quan sát. Đồng thời báo cáo acceptance trên các item có trạng thái quyết định rõ ràng để nhận biết ảnh hưởng của missing data.

Nếu mẫu số bằng 0, trả `N/A`.

### 7.4. Ví dụ minh họa

Một generation có 8 checklist items.

- 3 item được giữ nguyên và tạo thành công.
- 2 item được sửa rồi tạo thành công.
- 1 item bị bỏ.
- 2 item chưa có kết quả xác nhận.

```text
Acceptance rate        = 5 / 8 = 62.5%
Known edit rate        = 2 / 5 = 40.0%
Observed drop rate     = 1 / 8 = 12.5%
Unobserved proportion  = 2 / 8 = 25.0%
```

Đây là số liệu minh họa công thức, chưa phải kết quả thực nghiệm DevFlow.

---

## 8. Security, Privacy & Failure Modes

| Threat | Mitigation |
|---|---|
| Vote spam | Unique vote per actor/generation, idempotent update |
| Client giả mạo acceptance | Phân tách evidence level, chỉ server event được nâng lên E3 |
| Cross-workspace IDOR | Resolve generation phía server, kiểm tra membership và owner trước khi đọc |
| PII hoặc source code leakage | Không lưu raw prompt, output, diff, log, clipboard content |
| Correlation abuse | Opaque ID, kiểm tra feature, actor, item và workspace |
| Duplicate events | Unique event ID, immutable event identity |
| Concurrent account deletion | Workspace write fence, actor validity check, transactional cleanup |
| Telemetry outage | Generation vẫn phục vụ bình thường, feedback báo lỗi có kiểm soát |
| Biased feedback | Báo cáo coverage, phân tầng feature, provider và prompt version |
| Metric cardinality explosion | Không gắn workspace ID, user ID, generation ID hoặc model tự do vào metric tags |

Rate limit đề xuất:

- Feedback mutation tối đa 30 lần/phút/user.
- Client signal tối đa 120 lần/phút/user.
- Áp dụng giới hạn bổ sung theo workspace để giảm coordinated abuse.
- Trả `Retry-After` khi bị giới hạn.

Feature flags mới dự kiến:

```text
devflow.ai.learning.telemetry.enabled
devflow.ai.learning.feedback.enabled
devflow.ai.learning.implicit-signals.enabled
devflow.ai.learning.retention-days
```

Mặc định tắt khi rollout lần đầu. Chỉ bật cho workspace pilot có chính sách thu thập dữ liệu rõ ràng.

Erasure và purge tiếp tục chạy ngay cả khi collection bị tắt.

---

## 9. Observability & Evaluation Plan

### 9.1. Micrometer metrics mới

| Metric | Tags hữu hạn |
|---|---|
| `devflow.ai.generation.traces` | `feature`, `source`, `result` |
| `devflow.ai.feedback.events` | `feature`, `rating`, `operation` |
| `devflow.ai.outcome.events` | `feature`, `signal`, `evidence` |
| `devflow.ai.outcome.duplicates` | `feature` |
| `devflow.ai.telemetry.write.latency` | `operation` |
| `devflow.ai.telemetry.failures` | `operation`, `reason` |
| `devflow.ai.telemetry.purged` | `record_type` |

Các counter phản ánh số event đã xử lý. KPI cần trạng thái vote hiện hành phải tính từ dữ liệu đã deduplicate trong database hoặc aggregate job, tránh đếm sai khi người dùng đổi vote.

### 9.2. KPI nghiệm thu đề xuất

| KPI | Mục tiêu ban đầu |
|---|---:|
| Trace coverage của generation đủ điều kiện | >= 99% trong trạng thái bình thường |
| Duplicate counted outcome | 0 |
| Cross-tenant data exposure | 0 |
| Raw prompt/output được lưu trong trace | 0 |
| Telemetry-induced AI generation failure | 0 trong fault-injection test |
| P95 telemetry overhead | <= 50 ms trên môi trường benchmark đã cố định |

Đây là mục tiêu thiết kế cần đo, chưa phải số liệu đạt được.

### 9.3. Kịch bản báo cáo

| Phương án | Explicit coverage | Outcome coverage | Confirmed acceptance |
|---|---:|---:|---:|
| Baseline, chỉ explicit vote | Đo thực tế | Đo thực tế | Không quan sát được |
| Explicit + implicit telemetry | Đo thực tế | Đo thực tế | Đo thực tế |
| Explicit + server confirmation | Đo thực tế | Đo thực tế | Có xác nhận server |

Đóng góp học thuật của ticket này là khả năng tạo measurement substrate đáng tin cậy cho hai vòng thích nghi tiếp theo.

---

## 10. Acceptance Criteria

| ID | Given | When | Then |
|---|---|---|---|
| AC-01 | Task Breakdown cần một lần repair | Generation thành công | Có đúng một trace và `attempt_count` phản ánh retry |
| AC-02 | Breakdown phát sinh từ chat | Server phát proposal | Chat metadata chứa generation ID và item mapping |
| AC-03 | Người dùng bấm Helpful 10 lần | Các request được xử lý | Chỉ có một vote hiệu lực |
| AC-04 | Người dùng đổi Helpful thành Not Helpful | PUT thành công | Aggregate hiện hành phản ánh vote mới |
| AC-05 | Checklist chọn 5 item, 3 item tạo thành công | Lưu kết thúc | Chỉ 3 confirmed accepted outcomes |
| AC-06 | Board draft save bị retry cùng idempotency key | Board trả kết quả cũ | Outcome `SAVED` chỉ được tính một lần |
| AC-07 | Người dùng copy MCP command | Clipboard thành công | Ghi nhận handoff intent, không ghi CI resolution |
| AC-08 | Clipboard bị từ chối | UI hiện manual fallback | Không ghi copy success giả |
| AC-09 | Attacker gửi client signal `SERVER_CONFIRMED` | API validate | Bị từ chối và không tạo E3 outcome |
| AC-10 | Actor workspace B có generation ID workspace A | Gửi vote | Không đọc hoặc thay đổi được dữ liệu A |
| AC-11 | Telemetry database write bị timeout | AI generation hợp lệ | Response AI vẫn được trả về |
| AC-12 | Workspace erasure bắt đầu | Các participant xử lý thành công | Xóa toàn bộ telemetry và acknowledge AI đúng một lần |
| AC-13 | User account bị xóa | Event được xử lý | Không còn actor-linked data có thể truy ngược |
| AC-14 | Task bị xóa | `TaskReferencesRemovedEvent` được xử lý | Trace và resource attribution liên quan được cleanup |
| AC-15 | Feature flags bị tắt | Request AI mới được gọi | Giữ hành vi generation hiện có, không thu thập thêm |

---

## 11. Suggested Implementation Phases & Risks

| Phase | Deliverable | Effort sơ bộ |
|---|---|---:|
| 1 | Trace schema, generation ID, prompt/model instrumentation | 1–2 ngày |
| 2 | Feedback API, validation, rate limit, UI | 1–2 ngày |
| 3 | Outcome attribution, Board confirmation, partial acceptance | 2–3 ngày |
| 4 | Erasure, purge, metrics, integration tests | 2 ngày |
| Polish | Attribution reconciliation, dashboard, richer analytics | +2–3 ngày |

### Quyết định khuyến nghị

- **Structured reason codes trước.** Free-text giúp phân tích sâu hơn nhưng tăng rủi ro PII và poisoning.
- **90 ngày retention.** Đủ cho nhiều cohort đánh giá bốn tuần, giới hạn lượng dữ liệu tích lũy.
- **Server confirmation cho acceptance.** Chi phí tích hợp cao hơn client analytics nhưng cần thiết cho tính tin cậy của báo cáo.
- **Grafana trước.** Dashboard sản phẩm có thể triển khai sau khi cần cung cấp analytics cho workspace admin.

---
