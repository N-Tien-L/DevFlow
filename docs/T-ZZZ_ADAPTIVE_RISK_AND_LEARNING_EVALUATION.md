**Closed-Loop Workspace Intelligence** · [T-XXX](T-XXX_AI_GENERATION_OUTCOME_TELEMETRY.md) · [T-YYY](T-YYY_WORKSPACE_CI_RESOLUTION_MEMORY.md) · [T-ZZZ](T-ZZZ_ADAPTIVE_RISK_AND_LEARNING_EVALUATION.md)

# IV. T-ZZZ — Adaptive Deadline Risk Calibration & AI Learning Evaluation Harness

## 1. Header

| Thuộc tính | Đề xuất |
|---|---|
| Title | Implement Adaptive Deadline Risk Calibration & AI Learning Evaluation Harness |
| Priority | P1 — Research & Measurable Intelligence |
| Type | Feature / Statistical Learning / Experimentation Infrastructure |
| Complexity | Large–XL |
| Effort sơ bộ | 10–15 developer-days cho MVP |
| Primary owner | Tien Lam — Risk engine, calibration, evaluation harness, notification feedback |
| Co-owner | Xuan Le — Board history projections và deadline snapshot correctness |
| Advisor | Anh Ly Tuan — Statistical methodology và research validation |
| Affected modules | `ai-impl`, `board-api`, `board-impl`, `notification-api`, `notification-impl`, `common`, `app`, frontend |
| Dependencies | T-037, T-XXX, V30/V34 capabilities, T-YYY cho phần evaluation memory |
| Proposed change | `t-zzz-adaptive-risk-and-learning-evaluation` |
| Migration | `V<next>__ai_deadline_risk_calibration.sql` |

Phần adaptive risk có thể triển khai sau foundation của Ticket 1, độc lập với thời điểm hoàn tất Ticket 2.

---

## 2. Problem Statement & Research Motivation

### 2.1. Thuật toán hiện tại

Theo [DeadlineRiskRules.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/risk/DeadlineRiskRules.java), [AiProperties.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/config/AiProperties.java) và [Deadline Risk Detection spec](../openspec/specs/deadline-risk-detection/spec.md), DevFlow có baseline sau.

| Điều kiện | Severity |
|---|---|
| Task quá hạn trong overdue lookback | HIGH |
| TODO và còn tối đa 24 giờ | HIGH |
| IN_PROGRESS hoặc IN_REVIEW, còn tối đa 24 giờ | MEDIUM |
| TODO và còn tối đa 72 giờ | MEDIUM |
| TODO trong 7 ngày và workspace pace thấp hơn khối lượng đến hạn | LOW |
| Không thỏa điều kiện | Không flag |

Cấu hình mặc định:

```text
highWithin          = 24 hours
mediumWithinTodo    = 72 hours
lookAhead           = 7 days
overdueLookback     = 3 days
paceWindow          = 14 days
paceRetention       = 30 days
maxTasksPerRun      = 500
timeBudget          = 30 seconds
```

Công thức LOW hiện tại tương đương:

```text
expected_completions
= completions_last_14_days * 7 / 14

LOW when:
    completions_last_14_days > 0
    AND open_due_next_7_days > expected_completions
```

Điểm cần ghi nhận trong báo cáo là DevFlow **đã có khả năng phản ứng với pace thực tế của workspace**. Phần chưa có là học từ chất lượng dự đoán trong quá khứ để hiệu chỉnh chính sách cảnh báo.

### 2.2. Hạn chế của baseline

Giả sử hai workspace có cùng 10 task đến hạn trong 7 ngày.

- Workspace A chủ yếu xử lý bug 1–2 story points.
- Workspace B chủ yếu xử lý feature 8–13 story points.

Nếu cả hai có cùng số lượng task hoàn thành trong 14 ngày, pace hiện tại có thể đánh giá chúng tương tự nhau dù lượng công việc khác biệt đáng kể.

Ngoài ra:

- Không biết LOW alert trước đây thường đúng hay sai.
- Không phân biệt workspace có cycle time dài và ngắn.
- Không đo được missed deadlines của các task không bị cảnh báo.
- Dismiss và mute có thể phản ánh alert fatigue, nhưng chưa được liên kết với prediction.
- Một workspace nhỏ có thể chịu dao động lớn nếu sử dụng tỷ lệ thực nghiệm trực tiếp.

### 2.3. Research questions

**RQ3:** Adaptive calibration dựa trên historical outcomes, issue type và story points có cải thiện precision và giảm false-positive rate của deadline warnings hay không?

**RQ4:** Bayesian shrinkage có giúp giảm dao động và bảo vệ workspace nhỏ khỏi các điều chỉnh quá mức hay không?

**RQ5:** DevFlow có thể chứng minh mức cải thiện theo thời gian bằng một evaluation protocol lặp lại được và tránh future information leakage hay không?

---

## 3. Goals & Explicit Non-Goals

### Goals

- Ghi prediction snapshot cho cả task được cảnh báo và không được cảnh báo.
- Đối chiếu prediction với actual deadline outcome.
- Tính workspace-specific cycle time theo issue type và story points.
- Áp dụng Bayesian smoothing và shrinkage cho dữ liệu ít mẫu.
- Hiệu chỉnh LOW alerts trong phạm vi an toàn.
- Giữ các rule HIGH và MEDIUM hiện có ở MVP.
- Đo helpful, dismiss và mute như behavioral feedback riêng.
- Tạo deterministic offline replay harness cho cả ba ticket.
- Sinh artifact có thể sử dụng trực tiếp trong báo cáo.

### Non-goals

- Thay deadline risk engine bằng LLM.
- Tự động thay đổi deadline hoặc assignee.
- Dùng dữ liệu để xếp hạng hiệu suất cá nhân.
- Thu thập lịch sử workspace khác làm training data mặc định.
- Tự động đề xuất story points.
- Thay đổi luồng notification preferences hoặc bỏ qua mute.
- Tự động kích hoạt thuật toán mới trên toàn bộ workspace khi chưa qua evaluation.

---

## 4. Proposed Architecture & Data Flow

```text
+--------------------------------------+
| Existing DeadlineRiskScanJob         |
| Hourly bounded candidate discovery   |
+------------------+-------------------+
                   |
                   v
+--------------------------------------+
| BoardApi                             |
| Existing TaskDeadlineCandidate       |
| + NEW risk context projections       |
+------------------+-------------------+
                   |
                   v
+--------------------------------------+
| Point-in-time feature snapshot       |
|                                      |
| Status / due date / issue type       |
| Story points / pace / open workload  |
+------------------+-------------------+
                   |
          +--------+--------+
          |                 |
          v                 v
+-------------------+   +------------------------+
| Baseline rules    |   | Adaptive policy        |
| Existing T-037    |   | Workspace statistics   |
+---------+---------+   +-----------+------------+
          |                         |
          +------------+------------+
                       |
                       v
+--------------------------------------+
| Prediction & decision ledger         |
| Baseline + shadow + actual decision  |
+------------------+-------------------+
                   |
                   v
+--------------------------------------+
| Existing DeadlineRiskFlagger         |
| Deduplication and escalation         |
+------------------+-------------------+
                   |
                   v
        RiskDeadlineFlaggedEvent
                   |
                   v
+--------------------------------------+
| Notification                         |
| Delivery / read / dismiss / mute     |
+------------------+-------------------+
                   |
                   v
+--------------------------------------+
| Outcome attribution                  |
| Board transitions vs frozen due date |
+------------------+-------------------+
                   |
                   v
+--------------------------------------+
| Nightly calibration + replay         |
| Shrinkage / guardrails / evaluation  |
+------------------+-------------------+
                   |
                   +----> Versioned workspace profile
```

### 4.1. Nguyên tắc vận hành

- Scanner hiện có vẫn chịu trách nhiệm chọn task và giới hạn thời gian.
- Baseline luôn được tính để so sánh.
- Adaptive policy chạy shadow trước khi có quyền ảnh hưởng đến cảnh báo.
- `DeadlineRiskFlagger` tiếp tục đảm bảo idempotency và escalation.
- Notification tiếp tục quyết định việc delivery dựa trên preferences và mute.
- Calibration thực hiện theo batch, không huấn luyện hoặc truy vấn lịch sử lớn trên từng scan.

---

## 5. Data Model & Retention

### 5.1. `ai_risk_observations`

Mỗi observation là một snapshot tại thời điểm dự đoán.

| Column | Type | Ý nghĩa |
|---|---|---|
| `id` | UUID PK | Observation ID |
| `workspace_id` | UUID NOT NULL | Tenant |
| `task_id` | UUID NOT NULL | Task |
| `assignee_id` | UUID NOT NULL | Assignee khi dự đoán |
| `due_date` | TIMESTAMPTZ NOT NULL | Deadline snapshot |
| `observed_at` | TIMESTAMPTZ NOT NULL | Thời điểm prediction |
| `observation_bucket` | TIMESTAMPTZ NOT NULL | Scan bucket phục vụ idempotency |
| `status_category` | VARCHAR(24) | Trạng thái khi scan |
| `issue_type` | VARCHAR(20) | `TASK`, `BUG`, `FEATURE`, `CHORE` |
| `story_points` | INTEGER NULL | Estimate tại thời điểm scan |
| `pace_completions` | INTEGER NULL | Completion trong pace window |
| `open_due_count` | INTEGER | Khối lượng task trong scan |
| `remaining_hours` | DOUBLE PRECISION | Thời gian còn lại |
| `baseline_severity` | VARCHAR(12) | `NONE`, `LOW`, `MEDIUM`, `HIGH` |
| `adaptive_severity` | VARCHAR(12) | Shadow decision |
| `effective_severity` | VARCHAR(12) | Policy được áp dụng |
| `policy_version` | VARCHAR(64) | Phiên bản policy |
| `profile_version` | INTEGER NULL | Calibration profile version |
| `scan_complete` | BOOLEAN | Scan có đầy đủ dữ liệu hay bị cap |
| `expires_at` | TIMESTAMPTZ | Retention |

Unique `(workspace_id, task_id, due_date, assignee_id, observation_bucket)`.

Indexes:

- `(workspace_id, observed_at)`.
- `(workspace_id, due_date)`.
- `(task_id, due_date)`.
- `(expires_at, id)`.

Giới hạn lưu tối đa một observation mỗi task/assignee/deadline trong một hourly bucket. Có thể compact các snapshot đã mature sau khi tạo evaluation episodes.

### 5.2. `ai_risk_outcomes`

```text
id                   UUID PK
workspace_id         UUID NOT NULL
task_id              UUID NOT NULL
assignee_id          UUID NOT NULL
due_date             TIMESTAMPTZ NOT NULL
outcome              VARCHAR(24) NOT NULL
first_active_at      TIMESTAMPTZ NULL
completed_at         TIMESTAMPTZ NULL
cycle_time_hours     DOUBLE PRECISION NULL
label_source         VARCHAR(32) NOT NULL
matured_at           TIMESTAMPTZ NOT NULL
recorded_at          TIMESTAMPTZ NOT NULL
expires_at           TIMESTAMPTZ NOT NULL
```

Outcome enum:

```text
ON_TIME
LATE
CENSORED
DUE_DATE_CHANGED
ASSIGNEE_CHANGED
ARCHIVED
INSUFFICIENT_HISTORY
```

Unique `(workspace_id, task_id, due_date, assignee_id)`.

Nếu task quay lại đúng assignee và deadline sau một lần thay đổi đã làm mất hiệu lực episode, mở episode revision mới bằng ID riêng và không trộn với episode đã censor.

### 5.3. `ai_risk_calibration_profiles`

```text
id                         UUID PK
workspace_id               UUID NOT NULL
segment_key                VARCHAR(64) NOT NULL
profile_version            INTEGER NOT NULL
policy_version             VARCHAR(64) NOT NULL
sample_size                INTEGER NOT NULL
late_count                 INTEGER NOT NULL
on_time_count              INTEGER NOT NULL
tp_count                   INTEGER NOT NULL
fp_count                   INTEGER NOT NULL
tn_count                   INTEGER NOT NULL
fn_count                   INTEGER NOT NULL
smoothed_precision         DOUBLE PRECISION NULL
smoothed_false_positive    DOUBLE PRECISION NULL
shrunk_cycle_hours         DOUBLE PRECISION NULL
low_threshold_multiplier   DOUBLE PRECISION NOT NULL
training_cutoff            TIMESTAMPTZ NOT NULL
valid_until                TIMESTAMPTZ NOT NULL
created_at                 TIMESTAMPTZ NOT NULL
```

Constraints:

- Các count không âm.
- Precision và FPR nằm trong `[0,1]`.
- Multiplier nằm trong `[0.80,1.25]`.
- Unique `(workspace_id, segment_key, profile_version)`.
- Index `(workspace_id, segment_key, training_cutoff DESC)`.

Profile là snapshot có version để hỗ trợ replay và rollback.

### 5.4. `ai_risk_feedback`

```text
id                  UUID PK
workspace_id        UUID NOT NULL
observation_id      UUID NOT NULL
actor_id            UUID NOT NULL
notification_id     UUID NULL
feedback_type       VARCHAR(24) NOT NULL
occurred_at         TIMESTAMPTZ NOT NULL
expires_at          TIMESTAMPTZ NOT NULL
```

Các feedback type đề xuất:

```text
HELPFUL
NOT_HELPFUL
DISMISSED
MUTED_TASK
MUTED_BOARD
```

Vote hiện hành được deduplicate theo observation và actor. Behavioral events sử dụng source event identity để tránh double-count.

### 5.5. Retention

| Dữ liệu | Retention đề xuất |
|---|---:|
| Raw risk observations | 90 ngày |
| Matured outcomes | 180 ngày |
| Risk feedback | 90 ngày |
| Calibration profile | 180 ngày |
| Anonymous evaluation summary | Tối đa 365 ngày nếu đạt điều kiện không định danh |

Giữ nguyên retention hiện có của `ai_task_completions` và `ai_deadline_risk_flags`.

Theo [RiskDataPurgeJob.java](../backend/ai-impl/src/main/java/io/devflow/ai/internal/risk/RiskDataPurgeJob.java) và baseline specification, risk flags hiện có vòng đời ngắn. Dữ liệu đánh giá dài hạn phải nằm trong các bảng mới với quy tắc retention riêng.

Workspace, task và user erasure sử dụng chung orchestration với Ticket 1. Các profile bị ảnh hưởng bởi dữ liệu đã xóa phải được invalidate và tính lại từ dữ liệu còn hợp lệ.

---

## 6. API & Event Contracts

### 6.1. Mở rộng Board read-only API

Giữ `TaskDeadlineCandidate` tương thích với consumer hiện tại.

Đề xuất thêm một batch projection mới:

```java
Map<UUID, TaskRiskContext> findTaskRiskContexts(
    UUID workspaceId,
    Set<UUID> taskIds
);
```

`TaskRiskContext` dự kiến:

```text
taskId
workspaceId
assigneeId
dueDate
statusCategory
issueType
storyPoints
createdAt
firstInProgressAt
active
```

Bổ sung historical outcome query:

```java
List<TaskDeadlineOutcome> findDeadlineOutcomes(
    UUID workspaceId,
    List<TaskDeadlineObservationKey> observations
);
```

Board sử dụng `task_status_transitions` và lịch sử chỉnh sửa có thể xác minh để dựng trạng thái tại deadline.

Nếu lịch sử due-date hoặc assignee chưa đủ chính xác, Board cần bổ sung event hoặc historical projection từ thời điểm rollout. Dữ liệu cũ không đủ chứng cứ được phân loại `INSUFFICIENT_HISTORY`.

Giới hạn 100 task mỗi batch, thực hiện bounded query và tránh N+1.

### 6.2. Tái sử dụng event hiện có

- [TaskStatusChangedEvent.java](../backend/common/src/main/java/io/devflow/common/event/TaskStatusChangedEvent.java) — cung cấp category transition và thời điểm.
- [RiskDeadlineFlaggedEvent.java](../backend/common/src/main/java/io/devflow/common/event/RiskDeadlineFlaggedEvent.java) — tiếp tục publish cảnh báo đã ghi bền vững.
- `TaskReferencesRemovedEvent` — cleanup.
- `WorkspaceErasureRequestedEvent` — transaction erasure.
- `UserAccountDeletedEvent` — xóa actor-linked data.

`RiskDeadlineFlaggedEvent` hiện có task, sprint, reason, severity và occurredAt. Nó chưa có workspace ID hoặc observation ID.

### 6.3. Correlation với Notification

Đề xuất mở rộng `RiskDeadlineFlaggedEvent` theo hướng backward-compatible, bổ sung `observationId` và `workspaceId` tùy chọn với constructor cũ được giữ lại.

Notification lưu correlation tới observation khi thực sự tạo notification.

Cần regression test cho logic deduplication tại [NotificationEventListeners.java](../backend/notification-impl/src/main/java/io/devflow/notification/internal/NotificationEventListeners.java), nơi event legacy có thể được tạo stable ID từ serialized payload.

Giữ nguyên cơ chế tạo ID cũ cho event legacy và xác định stable ID mới rõ ràng cho event có observation ID. Kiểm tra cả chat webhook delivery để tránh thay đổi ngoài ý muốn.

Đề xuất event mới:

```text
RiskNotificationInteractionEvent implements DevFlowEvent

eventId
workspaceId
observationId
notificationId
actorId
interactionType
occurredAt
```

Chỉ ghi `MUTED_TASK` hoặc `MUTED_BOARD` khi người dùng thực hiện action liên quan trực tiếp đến notification có correlation.

### 6.4. User feedback API mới

```http
PUT /api/v1/ai/risk-observations/{observationId}/feedback
```

```json
{
  "rating": "NOT_HELPFUL",
  "reasonCode": "TOO_EARLY"
}
```

Reason codes đề xuất:

```text
TIMELY
ACTIONABLE
TOO_EARLY
TOO_LATE
ALREADY_HANDLED
NOT_RELEVANT
```

Chỉ recipient của notification tương ứng hoặc actor được cấp quyền hợp lệ có thể đánh giá.

### 6.5. Calibration overview API

```http
GET /api/v1/workspaces/{workspaceId}/ai/risk-calibration
```

Ví dụ response minh họa:

```json
{
  "mode": "SHADOW",
  "policyVersion": "risk-calibration-v1",
  "eligibleOutcomes": 42,
  "profileStatus": "AVAILABLE",
  "precision": 0.71,
  "falsePositiveRate": 0.18,
  "lowThresholdMultiplier": 1.1,
  "trainingCutoff": "2026-12-19T00:00:00Z"
}
```

Chỉ workspace owner/admin được xem aggregate. Không trả per-user performance.

Ẩn các segment có dưới 10 sample trong API để giảm rủi ro suy luận dữ liệu cá nhân.

### 6.6. ProblemDetail codes

| HTTP | Code |
|---|---|
| 400 | `AI_RISK_FEEDBACK_INVALID` |
| 403 | `AI_RISK_CALIBRATION_ACCESS_DENIED` |
| 404 | `AI_RISK_OBSERVATION_NOT_FOUND` |
| 409 | `AI_RISK_OBSERVATION_EXPIRED` |
| 429 | `AI_RISK_FEEDBACK_RATE_LIMITED` |
| 503 | `AI_RISK_CALIBRATION_UNAVAILABLE` |

---

## 7. Algorithm / Adaptation Mechanics

### 7.1. Xác định ground truth

Mọi prediction phải được đối chiếu với deadline đã biết tại thời điểm dự đoán.

```text
Frozen due date = due date captured at prediction time
```

Tại thời điểm đủ điều kiện đánh giá:

```text
ON_TIME:
    Task was in DONE at the frozen due date.

LATE:
    Task was not in DONE at the frozen due date.

CENSORED:
    Outcome cannot be determined reliably.
```

Đợi thêm 24 giờ sau deadline trước khi finalize label để hấp thụ độ trễ event. Khoảng đợi không làm thay đổi deadline đánh giá.

| Tình huống | Label |
|---|---|
| Hoàn thành trước hạn và vẫn DONE khi tới hạn | `ON_TIME` |
| Hoàn thành sau hạn 2 giờ | `LATE` |
| DONE sớm rồi reopened trước deadline | Theo trạng thái thực tế tại deadline |
| Reopened sau deadline | Giữ label tại deadline |
| Đổi due date trước hạn | Censor episode cũ, mở episode mới |
| Đổi assignee trước hạn | Censor episode cũ cho phân tích theo assignment |
| Archive trước deadline | `ARCHIVED`, loại khỏi tập đánh giá chính |
| Thiếu lịch sử transition đáng tin cậy | `INSUFFICIENT_HISTORY` |
| Task bị xóa | Thực hiện erasure, loại khỏi dataset |

Ưu tiên lịch sử trạng thái do Board xác minh. `ai_task_completions` được dùng làm tín hiệu hỗ trợ và đối chiếu, không dùng riêng lẻ để dựng lại mọi lịch sử.

### 7.2. Đơn vị đánh giá

Nếu mỗi scan theo giờ đều được tính là một sample độc lập, một task có thể đóng góp hơn 100 sample tương quan.

MVP dùng **decision episode**.

```text
Episode identity:
    workspace + task + frozen due date + assignment revision
```

Với đánh giá LOW:

- Chọn snapshot đầu tiên task ở `TODO`, còn trên 72 giờ và tối đa 7 ngày, đủ dữ liệu pace.
- Tính baseline và adapted trên đúng snapshot đó.
- Mỗi episode chỉ đóng góp một outcome vào confusion matrix chính.
- Các scan tiếp theo vẫn dùng cho vận hành và phân tích time-to-alert.

Thực hiện thêm phân tích sensitivity theo cửa sổ 72–120 giờ và 120–168 giờ để phân biệt lead time.

Task chưa đủ dữ liệu được báo cáo là missing hoặc censored, không tự chuyển thành true negative.

### 7.3. Confusion matrix

```text
                              Actual outcome
                        +-----------+-----------+
                        |   LATE    |  ON_TIME  |
            +-----------+-----------+-----------+
Prediction  |   ALERT   |    TP     |    FP     |
            +-----------+-----------+-----------+
            | NO ALERT  |    FN     |    TN     |
            +-----------+-----------+-----------+
```

```text
Precision = TP / (TP + FP)

False-positive rate = FP / (FP + TN)

Recall = TP / (TP + FN)

Specificity = TN / (TN + FP)

F1 = 2 * Precision * Recall / (Precision + Recall)
```

**Điểm cần bảo vệ khi trình bày báo cáo**

```text
FP / (TP + FP)
```

là tỷ lệ cảnh báo sai trong các cảnh báo đã phát, còn gọi là false discovery rate.

```text
FP / (FP + TN)
```

mới là false-positive rate.

Hai đại lượng này không được dùng thay thế lẫn nhau.

### 7.4. Empirical cycle time

Board hiện hỗ trợ:

```text
issue_type   = TASK, BUG, FEATURE, CHORE

story_points = 1, 2, 3, 5, 8, 13, 21 hoặc NULL
```

Đề xuất segment:

| Bucket | Story points |
|---|---|
| `SMALL` | 1, 2, 3 |
| `MEDIUM` | 5, 8 |
| `LARGE` | 13, 21 |
| `UNKNOWN` | NULL |

Cycle time định nghĩa:

```text
cycle_time_hours
= completed_at - first_valid_IN_PROGRESS_at
```

Đối với task reopened, dùng lần hoàn thành hợp lệ tương ứng trạng thái `DONE` tại deadline và giữ riêng reopen count cho phân tích.

Task đi thẳng từ TODO sang DONE mà không có transition bắt đầu hợp lệ không đóng góp vào cycle time estimate.

Dùng median để giảm ảnh hưởng của các task bị treo rất lâu.

```text
segment_cycle
= median(valid cycle time of same issue type and point bucket)

workspace_cycle
= median(valid cycle time in workspace)
```

### 7.5. Bayesian shrinkage cho cycle time

MVP sử dụng estimator shrinkage đơn giản, dễ giải thích và có thể kiểm thử.

```text
weight = n / (n + k)

shrunk_cycle
= weight * segment_cycle
  + (1 - weight) * workspace_cycle
```

Trong đó:

```text
n = số cycle time hợp lệ trong segment
k = 10 pseudo-observations
```

Nếu workspace không đủ historical cycle samples, không áp dụng cycle correction.

Ví dụ giả lập:

```text
Workspace median      = 48 hours
Segment median        = 96 hours
Segment sample size   = 2
k                     = 10

weight = 2 / 12 = 0.1667

shrunk_cycle
= 0.1667*96 + 0.8333*48
= 56 hours
```

Khi số mẫu tăng lên 40:

```text
weight = 40 / 50 = 0.8

shrunk_cycle
= 0.8*96 + 0.2*48
= 86.4 hours
```

Cần mô tả chính xác estimator này trong báo cáo là empirical shrinkage của median, không diễn giải nó như posterior median được suy ra từ một mô hình xác suất hoàn chỉnh.

### 7.6. Bayesian smoothing cho precision và FPR

Đối với binary outcomes, sử dụng Beta-Binomial conjugacy. Cơ sở toán học có thể dẫn chiếu [UC Berkeley — Bayes Estimation, Beta-Binomial](https://stat210a.berkeley.edu/fall-2024/reader/bayes-estimation.html) và [Stan — Hierarchical Partial Pooling for Repeated Binary Trials](https://mc-stan.org/users/documentation/case-studies/pool-binary-trials-rstanarm.html).

Công thức tổng quát:

```text
Prior:
    p ~ Beta(alpha, beta)

Observed:
    successes = s
    failures  = f

Posterior:
    p | data ~ Beta(alpha + s, beta + f)

Posterior mean:
    p_hat = (alpha + s) / (alpha + beta + s + f)
```

Áp dụng cho precision:

```text
Precision_prior = Beta(3, 2)

Smoothed precision
= (TP + 3) / (TP + FP + 5)
```

Áp dụng cho FPR:

```text
FPR_prior = Beta(1, 4)

Smoothed FPR
= (FP + 1) / (FP + TN + 5)
```

Prior mặc định ban đầu có mean tương ứng 0.60 và 0.20. Đây là **tham số khởi tạo đề xuất**, chưa phải thống kê thực tế từ DevFlow.

Phải version hóa prior và thực hiện sensitivity analysis với các prior khác.

Global default ở MVP là configuration chung đã định nghĩa trước. Không cần tập hợp dữ liệu người dùng giữa nhiều workspace để xây dựng global prior.

### 7.7. Ví dụ cold-start

Một workspace có 2 cảnh báo và cả 2 đều đúng.

```text
Raw precision
= 2 / 2
= 100%

Smoothed precision
= (2 + 3) / (2 + 0 + 5)
= 71.43%
```

Khi workspace có 80 TP và 20 FP:

```text
Raw precision
= 80 / 100
= 80%

Smoothed precision
= 83 / 105
= 79.05%
```

Mẫu nhỏ được kéo về prior. Mẫu lớn dần phản ánh lịch sử thực tế của workspace.

### 7.8. Hiệu chỉnh LOW alert

Đề xuất giữ nguyên:

- HIGH cho overdue và TODO sát hạn.
- MEDIUM cho các trường hợp hiện có.
- Điều kiện eligibility.
- Thời gian look-ahead và pace window hiện có.
- Dedupe và severity escalation hiện có.

Chỉ điều chỉnh sensitivity của LOW.

Công thức baseline:

```text
B = expected_completions
O = open_due_count

Baseline LOW when:
    O > B
```

Công thức đề xuất:

```text
cycle_ratio
= clamp(shrunk_cycle / workspace_cycle, 0.80, 1.25)

effective_workload
= sum(cycle_ratio for each eligible open task)

Adaptive LOW when:
    effective_workload > B * threshold_multiplier
```

Nếu không có cycle data đáng tin cậy, dùng `cycle_ratio = 1.0`.

Mỗi task vẫn được kiểm tra rule eligibility của riêng nó. Khối lượng và pace tính trên cùng tập task trong scan, tránh vô tình thay đổi cách tính mẫu số workload.

Giá trị multiplier:

```text
minimum = 0.80
default = 1.00
maximum = 1.25
```

- Multiplier tăng làm LOW khó được kích hoạt hơn.
- Multiplier giảm làm LOW nhạy hơn.
- Guardrails ngăn một workspace thay đổi chính sách quá mạnh.

### 7.9. Chọn threshold bằng historical replay

Mỗi đêm, AI đánh giá tập threshold hữu hạn.

```text
Candidate multipliers:

0.80  0.85  0.90  0.95  1.00
1.05  1.10  1.15  1.20  1.25
```

Chỉ sử dụng matured episodes trước training cutoff và dữ liệu còn trong retention.

```text
For each candidate multiplier:

    Replay historical eligible episodes

    Compute TP, FP, TN, FN

    Compute smoothed precision

    Compute smoothed FPR

    Compute smoothed recall

    Reject candidates violating safety constraints

    Utility =
        0.50 * smoothed_precision
      + 0.30 * smoothed_recall
      - 0.20 * smoothed_FPR
      - 0.05 * abs(multiplier - 1.0)
```

Recall sử dụng prior `Beta(2,2)` cố định cho phiên bản đầu.

Các hệ số utility là quyết định thiết kế cần được công bố trước thử nghiệm và so sánh bằng sensitivity analysis.

Quy tắc chọn:

- Ưu tiên candidate có utility cao nhất trên validation window theo thời gian.
- Nếu chênh lệch utility dưới 0.02, ưu tiên candidate gần 1.0 nhất.
- Giới hạn thay đổi tối đa 0.05 cho mỗi kỳ calibration.
- Không chọn candidate làm recall giảm hơn 5 điểm phần trăm so với baseline.
- Không áp dụng profile mới nếu thiếu số mẫu ở các mẫu số chính.

### 7.10. Cold-start và safety gates

| Dữ liệu hợp lệ | Chế độ |
|---|---|
| Dưới 20 matured episodes | Baseline hoàn toàn |
| 20–49 episodes | Shadow, thống kê và báo cáo |
| Từ 50 episodes, có đủ positive và negative cases | Đủ điều kiện đánh giá activation |
| Từ 100 episodes với segment đủ mẫu | Có thể đánh giá calibration sâu theo segment |

Điều kiện bổ sung trước khi `ACTIVE`:

```text
At least 10 actual late episodes
At least 10 actual on-time episodes
At least 10 predicted positive episodes
At least 20 matured validation episodes
No unresolved data-quality alarm
No recall guardrail violation
```

Các ngưỡng này là operational safety gates. Chúng không tự bảo đảm statistical significance.

Nếu chưa đủ mẫu, hệ thống tiếp tục ghi nhận kết quả và giữ policy baseline.

### 7.11. Feedback Helpful / Dismiss / Mute

Các tín hiệu này cần phân biệt với deadline ground truth.

| Signal | Diễn giải | Ảnh hưởng MVP |
|---|---|---|
| Helpful | Người dùng thấy cảnh báo hữu ích | Usefulness KPI |
| Not helpful | Người dùng đánh giá cảnh báo kém | Alert quality review |
| Dismissed | Người dùng đã xử lý hoặc bỏ qua | Behavioral analytics |
| Muted task | Giảm nhu cầu nhận thông báo về task | Notification preference |
| Muted board | Giảm nhu cầu nhận thông báo về board | Notification preference |

Không đổi `ON_TIME` thành `LATE` vì một Helpful vote. Không coi `MUTED` là false positive.

MVP dùng dismiss/mute làm guardrail đánh giá alert fatigue. Sau khi có đủ dữ liệu, có thể nghiên cứu chính sách notification personalization độc lập với risk prediction.

---

## 8. Security, Privacy & Failure Modes

| Threat hoặc failure mode | Mitigation |
|---|---|
| Small-sample drift | Shrinkage, minimum sample size, shadow mode |
| Noisy historical data | Loại record thiếu attribution, censor invalid history |
| Look-ahead leakage | Point-in-time snapshot và training cutoff |
| High-activity workspace chi phối benchmark | Báo cáo cả micro-average và workspace macro-average |
| Biased labels do cảnh báo làm người dùng hoàn thành sớm | Tách predictive accuracy và causal impact, thực hiện controlled pilot |
| Task scan bị cap | Đánh dấu incomplete scan, loại khỏi calibration chính |
| Job cập nhật profile trùng | Unique version và atomic publish |
| Profile bị hỏng hoặc stale | Fallback baseline khi validation thất bại hoặc profile quá 48 giờ |
| User manipulation | Không dùng dismiss/mute làm ground truth |
| Sensitive performance profiling | Workspace-level aggregate, không xây leaderboard |
| Concurrent erasure | Write fence, transaction cleanup, invalidate profile |
| Slow batch query | Batch 100 task, timeout và query budget |

Feature flags mới:

```text
devflow.ai.risk.calibration.mode
    OFF | SHADOW | ACTIVE

devflow.ai.risk.calibration.minimum-samples
devflow.ai.risk.calibration.training-window-days
devflow.ai.risk.calibration.min-multiplier
devflow.ai.risk.calibration.max-multiplier
devflow.ai.risk.calibration.max-step
devflow.ai.risk.calibration.profile-max-age
```

Mặc định `OFF`.

Khi quay về `OFF`, `DeadlineRiskRules` hiện tại xử lý quyết định. Các flags đã phát vẫn tuân thủ retention và dedupe hiện có.

---

## 9. Observability & Evaluation Plan — Academic Report-Ready

Đây là phần quan trọng nhất để bảo vệ trước hội đồng.

### 9.1. Thiết kế offline replay harness

Đề xuất xây dựng một harness độc lập với HTTP production, chạy qua Gradle verification task mới trong `app` hoặc test-support phù hợp với module boundaries.

Tên task dự kiến:

```bash
./gradlew :app:aiLearningReplay
```

Đây là command đề xuất cho giai đoạn triển khai, chưa tồn tại trong repo.

Harness nhận:

```text
Dataset version
Study start and end time
Evaluation cutoff
Workspace pseudonym
Feature version
Prompt version
Policy version
Random seed
Experiment configuration
```

Sinh:

```text
evaluation/
    manifest.json
    dataset-quality.json
    risk-confusion-matrix.csv
    risk-metrics.csv
    feedback-metrics.csv
    memory-retrieval-metrics.csv
    weekly-comparison.csv
    confidence-intervals.csv
    report.md
```

Không commit dữ liệu người dùng thật vào Git.

Dataset thực nghiệm thực tế phải được pseudonymize, kiểm soát quyền truy cập và giới hạn retention. Fixture synthetic được tách riêng và gắn nhãn rõ trong report.

### 9.2. Temporal split

```text
             Week 1          Week 2         Week 3          Week 4
          +-------------+---------------+---------------+-------------+
          | Cold start  | Collection    | Calibration   | Holdout     |
          |             |               |               | evaluation  |
          | Baseline    | Outcomes      | Train/validate| Frozen test |
          | No memory   | Confirm fixes | Freeze policy | Compare A/B |
          +-------------+---------------+---------------+-------------+

Training cutoff ---------------------------------------> |
                                                         |
                                  No future outcome -----+
                                  enters prior decisions
```

Quy tắc:

1. Week 1 thu thập cold-start behavior.
2. Week 2–3 tích lũy matured outcomes và verified resolutions.
3. Trước Week 4, đóng băng policy/configuration cho benchmark chính.
4. Week 4 chạy cùng một tập observation qua baseline và adapted.
5. Chờ các deadline và recovery windows của Week 4 mature trước khi chốt kết quả.
6. Nếu sau bốn tuần chưa đủ dữ liệu, kéo dài thời gian quan sát hoặc báo cáo exploratory results.

Week 1 và Week 4 có thể có task distribution khác nhau. Vì vậy, so sánh chính phải là baseline và adapted trên **cùng Week 4 holdout**. So sánh theo tuần chỉ đóng vai trò mô tả sự tích lũy dữ liệu.

### 9.3. Replay pseudocode

```text
for observation in chronological_order:

    available_history =
        outcomes known before observation.timestamp

    available_memory =
        resolutions verified before observation.timestamp

    baseline_result =
        evaluate_baseline(observation.snapshot)

    adapted_result =
        evaluate_adapted(
            observation.snapshot,
            historical_profile,
            available_memory
        )

    persist_comparison(
        baseline_result,
        adapted_result
    )

    if frozen_deadline_has_matured:
        attach_actual_outcome()
```

Đối với benchmark Week 4 đã freeze, không cập nhật profile từ dữ liệu Week 4. Precedent sử dụng trong benchmark chính cũng được đóng băng tại cutoff.

Có thể chạy thêm prequential replay riêng để quan sát quá trình học liên tục.

### 9.4. Phân biệt replay được và không replay được

| Metric | Offline replay | Cần dữ liệu online |
|---|---|---|
| Risk precision | Có, khi đủ observation và outcome | Xác nhận generalization |
| False-positive rate | Có | Xác nhận production behavior |
| Recall | Có | Xác nhận production behavior |
| Memory hit rate | Có | Kiểm chứng tỷ lệ sử dụng thực tế |
| Retrieval Precision@K | Có, nếu có relevance labels | Có thể bổ sung reviewer |
| Citation validity | Có, trên output benchmark | Theo dõi production |
| Helpful rate của phương án chưa triển khai | Không suy ra trực tiếp | Cần controlled pilot hoặc blind review |
| Acceptance rate của prompt mới | Không suy ra trực tiếp | Cần expose output thực tế |
| AI-induced CI recovery | Không xác nhận nhân quả chỉ bằng log | Cần attribution và experiment phù hợp |

Điểm này bảo đảm báo cáo không gán feedback lịch sử cho một output giả định mà người dùng chưa từng nhìn thấy.

Các nghiên cứu về offline policy evaluation cũng nhấn mạnh yêu cầu đối với phương pháp thu thập dữ liệu và experimental assumptions, ví dụ [Li et al., Unbiased Offline Evaluation of Contextual-bandit-based News Article Recommendation Algorithms](https://arxiv.org/abs/1003.5956).

### 9.5. Ablation study

Đề xuất các cấu hình thí nghiệm.

| ID | Cấu hình | Mục đích |
|---|---|---|
| R0 | Deadline rules hiện tại | Static-policy baseline |
| R1 | Baseline + empirical cycle time | Đo giá trị issue type và story points |
| R2 | R1 + adaptive threshold không smoothing | Kiểm tra nguy cơ small-sample drift bằng offline simulation |
| R3 | R1 + Bayesian smoothing + threshold guardrails | Phương án đề xuất |
| M0 | Suggested Fix hiện tại | RAG baseline |
| M1 | Hash retrieval | Đo deterministic retrieval |
| M2 | Hash + cluster | Đo giá trị clustering |
| M3 | Full verified memory + ranking + decay | Phương án đề xuất |

R2 chỉ dùng offline, không rollout production.

### 9.6. Công thức Delta metrics

```text
Delta precision
= precision_adapted - precision_baseline

Delta FPR
= FPR_adapted - FPR_baseline

Delta helpful rate
= helpful_rate_adapted - helpful_rate_baseline

Delta acceptance rate
= acceptance_rate_adapted - acceptance_rate_baseline

Delta memory hit rate
= memory_hit_rate_adapted - memory_hit_rate_baseline
```

Báo cáo mức thay đổi theo **điểm phần trăm** khi so sánh tỷ lệ.

Ví dụ, từ 60% lên 75% tương ứng tăng 15 điểm phần trăm và tăng tương đối 25%.

### 9.7. Ví dụ confusion matrix minh họa cho đồ án

Giả sử cùng tập holdout gồm 100 episode, trong đó có 30 task trễ và 70 task đúng hạn.

| Actual / Prediction | Baseline alert | Baseline no alert | Adapted alert | Adapted no alert |
|---|---:|---:|---:|---:|
| Late | 21 | 9 | 22 | 8 |
| On time | 21 | 49 | 12 | 58 |

Kết quả tính toán:

| Metric | Baseline | Adapted | Delta |
|---|---:|---:|---:|
| Precision | 50.00% | 64.71% | +14.71 pp |
| False-positive rate | 30.00% | 17.14% | -12.86 pp |
| Recall | 70.00% | 73.33% | +3.33 pp |
| F1-score | 58.33% | 68.75% | +10.42 pp |
| Tổng cảnh báo | 42 | 34 | -8 |

```text
Precision
Baseline  ####################             50.00%
Adapted   ##########################       64.71%

False-positive rate
Baseline  ############                     30.00%
Adapted   #######                          17.14%

Recall
Baseline  ############################     70.00%
Adapted   #############################    73.33%
```

**Toàn bộ số liệu trong ví dụ này là synthetic illustration.** Có thể dùng để giải thích phương pháp tính trong phần thiết kế thực nghiệm. Chỉ thay thế bằng kết quả chạy harness thực tế khi viết chương kết quả nghiên cứu.

### 9.8. Statistical validity

Đề xuất báo cáo:

- Số workspace, số unique task, số eligible episodes.
- Số positive, negative, missing và censored outcomes.
- 95% Wilson interval cho các tỷ lệ nhị phân khi có thể coi các đơn vị quan sát độc lập.
- Paired bootstrap cho chênh lệch metric giữa baseline và adapted.
- Resampling theo workspace, sau đó theo task/episode để giữ cấu trúc tương quan.
- Tối thiểu 2.000 bootstrap replicates với random seed cố định.
- Nếu chỉ có một workspace, resample theo task hoặc time block và nêu rõ giới hạn generalization.
- Báo cáo macro-average theo workspace và micro-average toàn tập.
- Ghi `N/A` khi mẫu số không tồn tại.
- Tách exploratory analysis khỏi primary hypothesis.

Khi thiết kế pilot online, cần xác định trước baseline rate, minimum detectable effect, mức ý nghĩa, statistical power và số workspace độc lập phù hợp.

Không tuyên bố statistical significance chỉ dựa trên việc đạt 50 hoặc 100 outcomes.

### 9.9. Controlled online pilot

Để đánh giá Helpful Rate, Acceptance Rate và hành vi thực tế:

```text
Eligible workspace / failure cluster
                |
                v
        Stable assignment
          /            \
         v              v
     CONTROL          ADAPTED
     Baseline         Verified memory
         |              |
         v              v
     Real user        Real user
     interaction      interaction
         |              |
         +------+-------+
                |
                v
          Outcome analysis
```

Đề xuất randomize theo workspace nếu có đủ workspace độc lập. Khi số workspace nhỏ, có thể dùng failure cluster làm đơn vị phân bổ cho Suggested Fix và công bố nguy cơ contamination giữa các nhóm.

Giữ assignment ổn định trong một experiment. Không đổi arm theo từng lần refresh.

Đối với risk alerts, rollout shadow trước. Khi đánh giá tác động thực tế, chỉ thử nghiệm LOW alerts trong phạm vi an toàn và giữ nguyên HIGH/MEDIUM.

Một task nhận được cảnh báo rồi hoàn thành đúng hạn có thể đã được cứu nhờ cảnh báo đó. Vì vậy, metric dự đoán và tác động nhân quả của intervention phải được trình bày riêng.

### 9.10. Micrometer metrics

| Metric | Tags hữu hạn |
|---|---|
| `devflow.ai.risk.observations` | `mode`, `severity`, `result` |
| `devflow.ai.risk.outcomes` | `label`, `source` |
| `devflow.ai.risk.predictions` | `policy`, `classification` |
| `devflow.ai.risk.calibration.runs` | `result` |
| `devflow.ai.risk.calibration.latency` | `result` |
| `devflow.ai.risk.calibration.fallbacks` | `reason` |
| `devflow.ai.risk.feedback` | `type` |
| `devflow.ai.risk.profile.age` | `status` |
| `devflow.ai.learning.evaluation.runs` | `suite`, `result` |

`classification` sử dụng `TP`, `FP`, `TN`, `FN`, ghi một lần khi episode mature với mỗi policy.

KPI workspace-level được tính từ AI-owned tables qua API có authorization. Prometheus phục vụ system-level monitoring, tránh label theo workspace ID.

### 9.11. Grafana dashboard đề xuất

```text
+-------------------------------------------------------------------+
|                DEVFLOW AI LEARNING EFFECTIVENESS                  |
+------------------+------------------+-----------------------------+
| Trace coverage   | Helpful rate     | Confirmed acceptance        |
|       --         |       --         |             --              |
+------------------+------------------+-----------------------------+
|                                                                   |
|  Deadline precision           |  False-positive rate               |
|  Baseline vs Adapted          |  Baseline vs Adapted               |
|                               |                                   |
+-------------------------------+-----------------------------------+
|                                                                   |
|  Memory hit rate              |  Retrieval method distribution     |
|  Weekly trend                 |  Hash / Cluster / Vector            |
|                               |                                   |
+-------------------------------+-----------------------------------+
|                                                                   |
|  Alert feedback               |  Safety & degradation              |
|  Helpful / Dismiss / Mute     |  Quarantine / Fallback / Erasure   |
|                               |                                   |
+-------------------------------------------------------------------+
| Sample size | Missing labels | Profile age | Current policy mode   |
+-------------------------------------------------------------------+
```

Các panel phải hiển thị sample size và khoảng thời gian, tránh hiển thị một tỷ lệ cao từ quá ít sample mà không có ngữ cảnh.

### 9.12. Success criteria

| Metric | Mục tiêu nghiên cứu ban đầu |
|---|---:|
| LOW precision | Tăng >= 5 điểm phần trăm |
| LOW false-positive rate | Giảm >= 5 điểm phần trăm |
| Recall | Không giảm quá 5 điểm phần trăm |
| HIGH/MEDIUM regression | 0 thay đổi ngoài chủ đích |
| Future-data leakage | 0 |
| Cold-start baseline parity | 100% |
| Reproducibility | Cùng fixture, config và seed cho cùng kết quả |
| Cross-tenant learning | 0 |
| Invalid calibration profile applied | 0 |

Các success criteria được dùng để quyết định rollout. Hoàn thành engineering ticket vẫn có thể tạo ra một kết quả nghiên cứu hợp lệ khi giả thuyết không được xác nhận, miễn là experiment được thực hiện đúng và công bố trung thực.

---

## 10. Acceptance Criteria

| ID | Given | When | Then |
|---|---|---|---|
| AC-01 | Workspace chưa có history | Risk scan chạy | Kết quả giống baseline T-037 |
| AC-02 | Task eligible nhưng không bị flag | Scanner đánh giá | Có observation với severity `NONE` |
| AC-03 | Task được flag LOW | Deadline mature | Có thể phân loại TP hoặc FP |
| AC-04 | Task không bị flag | Deadline mature | Có thể phân loại FN hoặc TN |
| AC-05 | Task bị scan 100 lần | Evaluation chạy | Chỉ một primary decision episode được tính |
| AC-06 | Task đổi due date trước hạn | Outcome processor chạy | Episode cũ bị censor, không tạo FP/FN giả |
| AC-07 | Task hoàn thành rồi reopened trước deadline | Label mature | Outcome phản ánh trạng thái tại deadline |
| AC-08 | Task reopened sau deadline | Label mature | Giữ trạng thái tại deadline |
| AC-09 | Segment chỉ có 2 samples | Calibration chạy | Cycle estimate được shrink về workspace |
| AC-10 | Workspace chỉ có 2 successful predictions | Tính precision | Sử dụng smoothed estimate, chưa activate |
| AC-11 | Workspace dưới minimum sample | Calibration chạy | Giữ baseline |
| AC-12 | Multiplier đề xuất vượt giới hạn | Publish profile | Clamp hoặc reject theo guardrail |
| AC-13 | Adaptive candidate làm recall giảm trên 5 pp | Validation chạy | Không activate candidate |
| AC-14 | Task là HIGH/MEDIUM theo baseline | Adaptive mode bật | Severity giữ nguyên |
| AC-15 | User mute task | Deadline sau đó bị trễ | Mute không làm sai ground-truth label |
| AC-16 | Scan bị cap hoặc hết time budget | Recalibration chạy | Observation thiếu dữ liệu không được dùng trong benchmark chính |
| AC-17 | Profile quá 48 giờ | Risk scan chạy | Fallback baseline |
| AC-18 | Board API timeout khi lấy enriched feature | Scanner chạy | Base rules vẫn hoạt động khi có đủ baseline context |
| AC-19 | Một completion thuộc tương lai | Replay tại thời điểm trước completion | Không sử dụng outcome tương lai |
| AC-20 | Một memory được xác minh sau failure test | Retrieval replay chạy | Memory không được đưa vào test case đó |
| AC-21 | Workspace khác có dataset tương tự | Calibration chạy | Không dùng observation của workspace khác |
| AC-22 | User account bị xóa | Erasure xử lý | Dữ liệu cá nhân bị xóa và profile chịu ảnh hưởng bị invalidate |
| AC-23 | Workspace bị xóa | Transaction erasure thành công | Xóa observation, outcome, feedback, profile |
| AC-24 | Cùng fixture và seed | Chạy replay hai lần | Kết quả và dataset manifest nhất quán |
| AC-25 | Không có predicted positives | Sinh report | Precision hiển thị `N/A`, không ghi 0% sai lệch |
| AC-26 | Calibration mode chuyển `OFF` | Scanner chạy | Baseline hoạt động mà không cần rollback database |

---

## 11. Suggested Implementation Phases & Risks

| Phase | Deliverable | Effort sơ bộ |
|---|---|---:|
| 1 | Observation schema, point-in-time features, Board projection | 2–3 ngày |
| 2 | Outcome attribution, censoring, confusion matrix | 2–3 ngày |
| 3 | Cycle-time estimator, Bayesian smoothing, threshold selection | 2–3 ngày |
| 4 | Shadow policy, feedback correlation, rollback | 2–3 ngày |
| 5 | Replay harness, statistical output, Grafana | 2–3 ngày |
| Polish | Controlled pilot automation, advanced drift monitoring | +3–5 ngày |

### 11.1. Story point recommendation có thuộc scope không?

**Đề xuất giữ ngoài scope của cả ba ticket.**

[PRODUCT_SPEC.md](../docs/PRODUCT_SPEC.md#L128) xếp effort estimation từ lịch sử hoặc code complexity vào nhóm `Later`.

Ticket này sử dụng story points đã được con người cung cấp như một input feature. Hệ thống chưa tự dự đoán effort cho task mới.

Một extension trong tương lai có thể nghiên cứu:

- Task similarity trong workspace.
- Historical effort distribution.
- Estimate interval thay vì một số tuyệt đối.
- Confidence phụ thuộc sample size.
- Human confirmation trước khi ghi estimate.
- Đánh giá riêng bằng MAE, median absolute error và interval coverage.

Extension đó cần OpenSpec change và product approval riêng.

### 11.2. Các rủi ro nghiên cứu chính

| Rủi ro | Cách xử lý |
|---|---|
| Bốn tuần không đủ deadline outcomes | Báo cáo sample size thực, kéo dài observation nếu cần |
| Ít workspace | Case study có giới hạn generalization |
| Task distribution thay đổi | Paired holdout và stratified evaluation |
| Alert làm thay đổi outcome | Phân biệt prediction quality và intervention effect |
| Segment quá nhỏ | Shrinkage, gộp về workspace baseline |
| Story points không đồng nhất giữa team | Chỉ so sánh trong workspace |
| Historical transition không đầy đủ | Prospective collection và censoring |
| Overfitting threshold | Temporal validation và frozen holdout |

---

# V. Kế hoạch triển khai chung

## 1. Dependency graph

```text
  EXISTING FOUNDATION

  T-037 Deadline Risk       T-059 CI Clustering
  T-060 Suggested Fix       T-073 Board Draft Save
  T-080 CI Upgrade          T-081 Feature Routing
  T-082 Prompt Defense
             |
             v
  +-------------------------------------------+
  | T-XXX Generation Trace & Outcome Telemetry |
  +--------------------+----------------------+
                       |
            +----------+----------+
            |                     |
            v                     v
  +--------------------+  +------------------------+
  | T-YYY Resolution   |  | T-ZZZ Risk observation |
  | Memory and RAG     |  | and calibration        |
  +---------+----------+  +-----------+------------+
            |                         |
            +------------+------------+
                         |
                         v
            +---------------------------+
            | T-ZZZ Evaluation Harness  |
            | Combined experiment       |
            +---------------------------+
                         |
                         v
            +---------------------------+
            | Academic report           |
            | Grafana + demonstration   |
            +---------------------------+
```

## 2. Estimate và thứ tự ưu tiên

| Ticket | MVP estimate | Research value | Delivery priority |
|---|---:|---|---|
| T-XXX | 6–9 ngày | Measurement foundation | 1 |
| T-YYY | 9–14 ngày | Knowledge accumulation và RAG | 2 |
| T-ZZZ | 10–15 ngày | Statistical adaptation và empirical proof | 2 |
| **Tổng** | **25–38 developer-days** | | |

Ước lượng này dành cho công sức engineering, chưa bao gồm thời gian chờ tích lũy dữ liệu thực tế.

### Khuyến nghị nếu cần bảo vệ đồ án sớm

Ưu tiên bật collection của Ticket 1 và risk observation của Ticket 3 ngay sau khi các phần này đạt tiêu chuẩn bảo mật, kể cả khi memory ranking và calibration chưa hoàn thiện.

```text
Tuần             W1         W2         W3         W4         W5+
                 |----------|----------|----------|----------|

T-XXX            [==========]
Telemetry data        [======================================>

Risk snapshots        [======================================>

T-YYY                       [=====================]

T-ZZZ                       [==========================]

Replay fixture        [============]

Real holdout                                         [=======>

Report drafting       [======================================>
```

Có thể viết chương cơ sở lý thuyết, phân tích hiện trạng, thiết kế hệ thống và phương pháp thực nghiệm ngay từ giai đoạn đầu.

## 3. OpenSpec mapping

| Ticket | New capability | Existing capability cần delta |
|---|---|---|
| T-XXX | `ai-generation-telemetry`, `ai-outcome-feedback` | `ai-suggested-fix-and-checklist`, `task-breakdown`, các contract Board draft và chat liên quan |
| T-YYY | `workspace-ci-resolution-memory` | `ci-failure-clustering`, `ai-suggested-fix-and-checklist`, `prompt-injection-defense` |
| T-ZZZ | `adaptive-risk-calibration`, `ai-learning-evaluation` | `deadline-risk-detection`, notification delivery và Board reporting contracts liên quan |

Các capability đang nằm trong change T-080/T-081/T-082 cần đối chiếu tình trạng archive và canonical spec tại thời điểm tạo change mới.

Trước khi tạo chính thức:

1. Đối chiếu Trello để cấp số ticket thật thay cho `T-XXX`, `T-YYY`, `T-ZZZ`.
2. Kiểm tra lại `origin/develop` và các migration đang mở.
3. Cấp từng migration theo `V<next>` tại thời điểm tạo change.
4. Giữ nguyên tất cả migration đã tồn tại trên integration branch.
5. Cập nhật architecture event catalog và table ownership cùng OpenSpec proposal.

---

# VI. Verification strategy chung

## 1. Test matrix

| Test layer | Phạm vi |
|---|---|
| Unit tests | Signal classification, smoothing, ranking, decay, threshold clamp |
| Property-based tests | Score bounds, monotonicity, duplicate evidence, cold-start invariants |
| H2 tests | Service logic và repository behavior tương thích |
| PostgreSQL Testcontainers | Flyway constraints, transaction, concurrency, purge, erasure |
| PostgreSQL + pgvector | Centroid retrieval, cosine, model mismatch, tenant isolation |
| Plain PostgreSQL | Hash fallback và absence of vector extension |
| Event integration | Outbox replay, duplicate event, synchronous erasure |
| Frontend Vitest | Feedback interaction, partial acceptance, regeneration, clipboard fallback |
| Browser E2E | Desktop/mobile review flow và memory management |
| Adversarial tests | Prompt injection, malicious memory, IDOR, vote replay |
| Research replay | Temporal leakage, reproducibility, metric correctness |
| Regression | Existing T-037, T-060, T-080, T-081, T-082 behavior |

## 2. Quality gates khi triển khai

```bash
cd backend

./gradlew :verifyModuleBoundaries
./gradlew check
```

```bash
cd frontend

npm run lint
npm test
npm run build
```

```bash
openspec validate --all
```

Bổ sung security review chuyên biệt cho:

- Tenant isolation và resource authorization.
- Erasure race conditions.
- Memory poisoning và untrusted context.
- Feedback manipulation.
- Logging và metric privacy.
- AI provider request và token budget.
- Data retention và experiment dataset access.

Các lệnh trên thuộc verification plan cho giai đoạn implementation. Chưa thực thi trong lần nghiên cứu này.

---

# VII. Khung báo cáo đồ án đề xuất

## 1. Tên đề tài

**Tiếng Việt**

> Nghiên cứu và xây dựng cơ chế trí tuệ nhân tạo thích nghi theo không gian làm việc dựa trên phản hồi người dùng, bộ nhớ truy hồi và hiệu chỉnh thống kê trong nền tảng quản lý phát triển phần mềm DevFlow.

**Tiếng Anh**

> Closed-Loop Workspace Intelligence for Software Development Platforms Using Outcome-Aware Feedback, Retrieval-Augmented Resolution Memory and Adaptive Risk Calibration.

## 2. Ba đóng góp kỹ thuật chính

### Contribution 1 — Outcome-Aware AI Evaluation

Xây dựng mô hình dữ liệu truy vết từ AI generation tới downstream outcome, phân biệt đánh giá chủ quan, hành vi quan sát được và kết quả được hệ thống xác minh.

### Contribution 2 — Verified Workspace Resolution Memory

Xây dựng bộ nhớ giải quyết lỗi theo workspace dựa trên CI failure clustering, có cơ chế verification, hybrid retrieval, decay, provenance và chống memory poisoning.

### Contribution 3 — Adaptive Statistical Risk Calibration

Xây dựng cơ chế hiệu chỉnh deadline risk theo dữ liệu thực nghiệm của workspace, sử dụng shrinkage cho môi trường ít mẫu và temporal replay để đánh giá chất lượng thích nghi.

## 3. Cấu trúc chương đề xuất

| Chương | Nội dung | Nguồn chính |
|---|---|---|
| 1. Giới thiệu | Bài toán AI thiếu vòng phản hồi trong quản lý phát triển phần mềm | Problem statement chung |
| 2. Cơ sở lý thuyết | Explicit/implicit feedback, RAG, cosine similarity, Bayesian inference, evaluation metrics | T-XXX, T-YYY, T-ZZZ |
| 3. Phân tích hệ thống | Modular Monolith, AI gateway, CI clustering, existing deadline risk | Khảo sát codebase |
| 4. Thiết kế giải pháp | Trace schema, event flow, resolution lifecycle, calibration algorithm | Ba engineering spec |
| 5. Cài đặt và bảo mật | Spring Event Bus, PostgreSQL, pgvector, PromptDefense, GDPR erasure | Implementation tương lai |
| 6. Thực nghiệm | Dataset, baseline, ablation, Week 1–4 replay, confidence intervals | T-ZZZ harness |
| 7. Kết luận | Kết quả, hạn chế, future work về effort estimation | Tổng hợp thực nghiệm |

## 4. Kịch bản demo bảo vệ

### Demo 1 — AI ghi nhận giá trị sử dụng

1. Yêu cầu AI tạo checklist.
2. Chọn một số item, sửa một số item.
3. Lưu và quan sát confirmed acceptance.
4. Hiển thị generation trace đã loại bỏ nội dung nhạy cảm.
5. Hiển thị sự khác biệt giữa generation success và adoption.

### Demo 2 — AI ghi nhớ một lỗi đã giải quyết

1. Tạo CI failure fixture đã biết.
2. Yêu cầu Suggested Fix lần đầu khi workspace chưa có memory.
3. Xác nhận resolution và recovery evidence.
4. Phát sinh CI failure tương tự.
5. Hiển thị resolution được truy hồi, ranking và citation.
6. Disable memory và chứng minh hệ thống quay về baseline.

### Demo 3 — AI điều chỉnh cảnh báo theo lịch sử

1. Chạy fixture Week 1 ở trạng thái cold-start.
2. Hiển thị các rule T-037 ban đầu.
3. Nạp tuần tự các outcome đã được gán nhãn trong fixture.
4. Hiển thị Bayesian smoothing và calibration profile.
5. Chạy cùng holdout qua baseline và adapted.
6. So sánh confusion matrix, precision, FPR, recall và confidence intervals.

Dữ liệu demo synthetic phải được ghi rõ là dữ liệu mô phỏng. Nếu có dữ liệu thực tế đủ điều kiện, bổ sung một phần kết quả riêng với provenance và thời gian quan sát.

---

## 5. Những câu hỏi hội đồng có thể đặt ra

**Hỏi — Hệ thống có thực sự học không khi không cập nhật trọng số LLM?**

Có hai cơ chế thích nghi có thể kiểm chứng. Resolution Memory thay đổi tập tri thức được truy hồi theo kết quả thực tế. Risk Calibration thay đổi tham số quyết định dựa trên historical outcomes. Có thể giữ nguyên LLM và so sánh chất lượng đầu ra trước và sau khi tích lũy dữ liệu.

**Hỏi — Tại sao không fine-tune model?**

Dữ liệu ban đầu theo workspace có thể ít, phân mảnh và thay đổi nhanh. Retrieval cho phép cập nhật và thu hồi từng resolution, còn statistical calibration hoạt động với dữ liệu có cấu trúc và có thể kiểm soát cold-start. Fine-tuning có thể được xem xét sau khi có đủ dữ liệu chất lượng cao và benchmark chứng minh nhu cầu.

**Hỏi — Làm sao biết người dùng bấm Helpful đồng nghĩa với sửa lỗi thành công?**

Hệ thống lưu Helpful như perceived usefulness. Successful resolution cần thêm confirmation hoặc CI recovery evidence phù hợp.

**Hỏi — Làm sao tránh AI học sai từ người dùng?**

Memory có lifecycle, verification gate, tenant isolation, expiration, negative evidence, PromptDefense và quyền revoke. Các tín hiệu client có độ tin cậy thấp không được tự nâng thành verified knowledge.

**Hỏi — Làm sao chứng minh hệ thống cải thiện theo thời gian?**

Giữ cố định model và điều kiện benchmark, so sánh baseline với adapted trên cùng temporal holdout, thực hiện ablation study, báo cáo sample size, khoảng tin cậy và kiểm tra hiệu quả thực tế bằng controlled pilot.

**Hỏi — Nếu dữ liệu chỉ có vài task thì sao?**

Hệ thống sử dụng baseline, smoothing và minimum-sample gates. Workspace chưa đủ bằng chứng sẽ tiếp tục vận hành theo chính sách hiện tại.

---

# VIII. Kết luận và khuyến nghị

Ba ticket này có giá trị lớn nhất khi được triển khai như một initiative thống nhất.

| Trước initiative | Sau khi hoàn thành và được thực nghiệm xác nhận |
|---|---|
| AI biết request có thành công hay không | AI có thể đo được đề xuất được sử dụng như thế nào |
| CI clustering biết những lỗi nào giống nhau | AI truy hồi được cách các lỗi tương tự từng được giải quyết |
| Deadline risk dựa trên threshold và pace hiện hành | Risk engine có thể hiệu chỉnh LOW alerts theo historical outcomes |
| Benchmark chủ yếu đo chất lượng tại một thời điểm | Evaluation harness đo sự thay đổi theo thời gian |
| AI improvements phụ thuộc phần lớn vào việc sửa prompt thủ công | Workspace knowledge và calibration có thể cập nhật theo bằng chứng mới |

**Khuyến nghị ưu tiên cao nhất cho mục tiêu bảo vệ đồ án là xây dựng telemetry và evaluation harness sớm.** Đây là hai thành phần giúp biến ý tưởng hệ thống tự cải thiện thành một giả thuyết kỹ thuật có thể đo lường, kiểm chứng và phản biện.

Ba ticket trên được soạn từ codebase đã khảo sát, có phân biệt rõ thành phần hiện có và thành phần đề xuất. Các ngưỡng, trọng số, effort estimate và KPI là thiết kế khởi đầu cần được kiểm chứng. Chưa có kết quả thực nghiệm production để khẳng định mức cải thiện thực tế.

**Trạng thái bàn giao:** Hoàn tất bản nghiên cứu và ba engineering spec trong chat. Không sửa code, không tạo file, không tạo migration, không thay đổi Trello và không khởi chạy subagent.
