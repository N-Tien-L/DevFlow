# Spec Delta

## Purpose

Make `ChatStreamService` reliably classify English and Vietnamese chat messages across standalone greetings, project Q&A, and task breakdown; return localized EN/VI greetings and proposal intros; exempt greetings from consuming AI rate-limit tokens while keeping IDOR and stream-concurrency guards; eliminate duplicate workspace membership checks; and map provider/prompt exceptions to specific STOMP `ERROR` codes.

## ADDED Requirements

### Requirement: Accurate EN/VI chat intent classification
`ChatIntentClassifier` SHALL classify incoming chat messages into `GREETING`, `PROJECT_QA`, or `TASK_BREAKDOWN`. Only standalone greetings (with optional punctuation or brief addressee) SHALL classify as `GREETING`. Informational questions containing `"subtask"` or `"breakdown"` (or their Vietnamese equivalents) SHALL classify as `PROJECT_QA`. Explicit creation or decomposition imperatives SHALL classify as `TASK_BREAKDOWN`. Ambiguous or unrecognized messages SHALL default to `PROJECT_QA`.

#### Scenario: Q&A questions containing subtask or breakdown route to PROJECT_QA
- **WHEN** a member sends `"How many subtasks are left?"`, `"List my subtasks"`, `"Show task breakdown by status"`, or `"Còn bao nhiêu subtask chưa xong?"`
- **THEN** `ChatIntentClassifier` classifies each as `PROJECT_QA` and `ChatStreamService` delegates to `ProjectQueryService`

#### Scenario: Explicit decomposition imperatives route to TASK_BREAKDOWN
- **WHEN** a member sends `"Break down this task into subtasks"`, `"Can you break down the login feature?"`, `"Gợi ý chia nhỏ tính năng thanh toán trực tuyến"`, or `"hãy chia task cho tính năng thanh toán VNPay"`
- **THEN** `ChatIntentClassifier` classifies each as `TASK_BREAKDOWN` and `ChatStreamService` delegates to `TaskBreakdownService`

#### Scenario: Greeting prefix combined with a question does not hijack routing
- **WHEN** a member sends `"Xin chào, còn bao nhiêu task?"` or `"Hello, how many tasks are left?"`
- **THEN** `ChatIntentClassifier` classifies the message as `PROJECT_QA` rather than `GREETING`

#### Scenario: Standalone greeting classifies as GREETING; null or blank fails validation
- **WHEN** a member sends `"hi"`, `"Hello!"`, `"xin chào"`, `"chào bạn"`, or `"chào bot"`
- **THEN** `ChatIntentClassifier` returns `GREETING`; if a client sends a blank message or a message exceeding `2000` characters, `ChatStreamService.handleChat` rejects it with STOMP `ERROR` `AI_MESSAGE_REQUIRED` or `AI_MESSAGE_TOO_LONG` before classification

### Requirement: Localized EN/VI greetings and task proposal intros
`ChatStreamService` SHALL detect the caller's message language via `LanguageDetector.detect(message)` and return an English greeting/proposal intro for `Language.EN` and a Vietnamese greeting/proposal intro for `Language.VI`, without altering the existing STOMP frame contract (`CHUNK`, `TASK_PROPOSAL`, `END`, `ERROR`).

#### Scenario: English and Vietnamese greetings receive matching localized text
- **WHEN** a member sends `"Hello"` and another sends `"Xin chào"`
- **THEN** the English caller receives an English greeting and the Vietnamese caller receives the Vietnamese greeting, streamed as ordered `CHUNK` frames followed by `END`

#### Scenario: English and Vietnamese task breakdown proposals receive matching localized intro
- **WHEN** a member sends `"Break down OAuth login into subtasks"` and another sends `"hãy chia task cho tính năng thanh toán"`
- **THEN** the English `TASK_PROPOSAL` frame carries an English intro in `content` and the Vietnamese `TASK_PROPOSAL` frame carries `"Dưới đây là gợi ý các task cần làm:"`, both with `metadata.proposals` populated

#### Scenario: Neutral or punctuation-only input defaults safely to English or validation error
- **WHEN** a message is neutral (such as `"???"` or an unknown code) or tied between EN and VI
- **THEN** `LanguageDetector` defaults to `Language.EN` without throwing

### Requirement: Greeting exempt from AI rate-limit token consumption
`ChatStreamService` SHALL NOT call `AiRateLimiter.check` for `GREETING` messages (since no LLM call is issued), while continuing to enforce `WorkspaceMembershipChecker.requireMember` (IDOR guard), input validation, `max-streams-per-user`, and `max-concurrent-streams`.

#### Scenario: Exhausted rate-limit bucket still allows standalone greeting
- **WHEN** a workspace member has consumed all tokens in `AiRateLimiter` and sends `"hello"`
- **THEN** `ChatStreamService` streams the localized greeting without returning `AI_RATE_LIMITED` and without incrementing `devflow.ai.rate_limited`

#### Scenario: Non-member sending a greeting is still rejected with WORKSPACE_ACCESS_DENIED
- **WHEN** a user who is not a member of `workspaceId` sends `"hello"`
- **THEN** `ChatStreamService` rejects the request with STOMP `ERROR` `metadata.code = "WORKSPACE_ACCESS_DENIED"` and streams no greeting

### Requirement: Single workspace membership check per chat message
`ChatStreamService` SHALL verify workspace membership exactly once per chat message via `WorkspaceMembershipChecker.requireMember(userId, workspaceId)` and then delegate to `ProjectQueryService.answerVerifiedMember` or `TaskBreakdownService.proposeVerifiedMember` so no second `WorkspaceMembershipCheckRequestedEvent` is published.

#### Scenario: Delegated Q&A or task breakdown emits exactly one membership check event
- **WHEN** a member sends a Q&A message or a task breakdown message over `/app/chat`
- **THEN** `WorkspaceMembershipChecker.requireMember` executes exactly once for that turn (not twice)

#### Scenario: Membership check failure fails closed without invoking downstream services
- **WHEN** `WorkspaceMembershipChecker.requireMember` throws `403 WORKSPACE_ACCESS_DENIED` or `503 MEMBERSHIP_CHECK_UNAVAILABLE`
- **THEN** neither `ProjectQueryService` nor `TaskBreakdownService` is called, and the caller receives a single STOMP `ERROR` frame with the matching `metadata.code`

### Requirement: Safe STOMP error-code mapping
In `ChatStreamService.processMessage`, `AiApiException` SHALL map to `apiEx.code()`, `AiProviderUnavailableException` SHALL map to `AI_PROVIDER_UNAVAILABLE`, `AiPromptRejectedException` SHALL map to `ex.getCode()`, and any other non-cancelled `RuntimeException` SHALL map to `AI_CHAT_FAILED`. No stack traces, raw provider bodies, or raw user prompts SHALL be sent to clients or leaked in exception frames.

#### Scenario: Provider outage emits AI_PROVIDER_UNAVAILABLE instead of AI_CHAT_FAILED
- **WHEN** `ProjectQueryService` or `TaskBreakdownService` throws `AiProviderUnavailableException`
- **THEN** `ChatStreamService` emits a terminal STOMP `ERROR` frame with `seq = -1`, `metadata.code = "AI_PROVIDER_UNAVAILABLE"`, and the safe fixed message

#### Scenario: Rejected prompt emits the specific prompt-rejection code
- **WHEN** `AiChatGateway` throws `AiPromptRejectedException` (such as `AI_PROMPT_TOO_LARGE` or `AI_PROMPT_EMPTY`)
- **THEN** `ChatStreamService` emits a terminal STOMP `ERROR` frame with `seq = -1` and `metadata.code = ex.getCode()`

#### Scenario: Unexpected runtime exception emits AI_CHAT_FAILED without leaking internal message
- **WHEN** an unexpected `RuntimeException` (such as `IllegalStateException("internal sql detail")`) occurs while the stream is not cancelled
- **THEN** `ChatStreamService` emits a terminal STOMP `ERROR` frame with `metadata.code = "AI_CHAT_FAILED"` and generic safe text `"An error occurred while processing your message."` (never `"internal sql detail"`), and emits nothing when `stream.isCancelled()` is `true`
