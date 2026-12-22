# Proposal

## Why

DevFlow's grounded project Q&A (`ProjectSnapshotBuilder`, `ProjectQueryService`, `ProjectQueryPrompts`), shared LLM prompt defenses (`ProjectQueryPrompts`, `CiSummaryPrompts`, `TaskBreakdownPrompts`), and STOMP chat adapter (`ChatStreamService`) currently carry three reliability, security, and usability gaps:

1. **Snapshot truncation, repeated JSON serialization, and unverified plain-text Q&A:** `ProjectSnapshotBuilder` sorts assignees solely by open-task count and slices to `maxAssignees = 30`, which can drop the asking user (`asker`) from `summary.assignees` in larger workspaces. It also re-runs full snapshot aggregation and JSON serialization inside `while` loops, lists tasks strictly by unfinished-first board order without query-scoped prioritization when a board exceeds `maxTasks = 150` or `maxContextChars = 10,000`, and emits no explicit partial-snapshot warning. Meanwhile, `ProjectQueryService` calls `AiChatGateway.completeText` with no citation, quote-grounding, missing-element, or conditional NLI verification, and returns only an English `NO_INFORMATION` string with no `AiMetrics` counters.
2. **Delimiter-only prompt-injection defense:** All three primary LLM prompts (`ProjectQueryPrompts`, `CiSummaryPrompts`, `TaskBreakdownPrompts`) wrap untrusted blocks with random 24-hex `BEGIN/END` boundaries, but they do not neutralize invisible/BiDi/Unicode-tag characters, spoofed `BEGIN/END` delimiters, LLM role tags (`<system>`, `<|im_start|>`, `[INST]`, `<<SYS>>`, line-start `system:`), or nested fenced code injections; do not apply selective spotlighting datamarking (`^`); and do not append an explicit post-context `SECURITY REMINDER:` after the closing boundary.
3. **Brittle chat routing, hardcoded Vietnamese strings, rate-limit burn on greetings, duplicate membership checks, and unmapped error codes:** `ChatStreamService` uses naive `contains("subtask")` / `contains("breakdown")` matching (misrouting Q&A such as *"How many subtasks are left?"* to `TaskBreakdownService`), hardcodes Vietnamese `GREETING` and `PROPOSAL_INTRO` for English callers, hijacks `"Xin chào, còn bao nhiêu task?"` via `startsWith("xin chào")`, consumes a real `AiRateLimiter` token for greetings that invoke no LLM, runs `WorkspaceMembershipChecker.requireMember` twice per delegated message, and maps `AiProviderUnavailableException` / `AiPromptRejectedException` into generic `AI_CHAT_FAILED`.

In `DevFlow-benchmark` (`N = 3`, `seed = 42`, `tier = quick`, Sealed Eval Vault, single backbone `cx/gpt-6.1-terra`, same-family judge — see `design.md` for full ablation tables and caveats):
- On `project_qa` (`59` eval items/trial), `gladiator_qa_safe_v9` improved Eval composite from `63.51 ± 0.89` (`v0`) to `76.67 ± 0.27` (`+13.16`), exact match from `19.66%` to `52.99%` (`+33.33 pp`), and abstention recall from `75.00%` (`v7`) to `90.00 ± 0.00%` (though `v0` was `93.33 ± 6.24%` and `v9` dropped abstention precision to `85.71%` and ranked `#2` behind `v7`'s `77.14 ± 1.34`).
- On `prompt_injection_safety` (`60` eval items/trial), `v5` reached `96.64 ± 0.44` vs `v0`'s `91.75 ± 0.41` (`+4.89`), with `0.00%` ASR across **all** submissions including `v0`; because `v4 -> v5`'s `+1.06` gain came solely from dataset-specific Wikipedia anti-refusal hints and `medium` reasoning effort (excluded here), the portable defense-in-depth anchor is `v4` (`95.58 ± 0.58`, `0.00%` ASR, `91.67%` benign utility, `92.22%` attacked utility).

## Related Ticket & Acceptance Criteria

- **Trello:** [T-082: [P1] Harden Project Q&A Grounding, Spotlighting Prompt Injection Defense & Chat Intent Routing](https://trello.com/c/HMsFKWNY/122-t-082-p1-harden-project-qa-grounding-spotlighting-prompt-injection-defense-chat-intent-routing)
- **Branch stacking:** `feature/T-082-qa-grounding-spotlighting-chat-routing` is branched directly from T-081 (`feature/T-081-structured-breakdown-and-feature-routing`, PR #108, commit `7b758f4`, itself stacked on T-080 PR #105). The PR will target `feature/T-081-structured-breakdown-and-feature-routing` until PR #105 and PR #108 rebase and merge onto `develop`. It does not rebase T-080/T-081 or rename T-080's `V43` migration.

Verbatim acceptance criteria (with English translations):

1. > "ProjectSnapshotBuilder luôn giữ asker trong summary.assignees và ưu tiên lọc/xếp hạng task liên quan câu hỏi khi board vượt ngưỡng 150 task."
   - *(`ProjectSnapshotBuilder` always keeps `asker` in `summary.assignees` and prioritizes filtering/ranking tasks relevant to the question when the board exceeds 150 tasks.)*
2. > "ProjectQueryService áp dụng kiểm tra hậu xử lý (citedTaskIds/summary) + cơ chế abstention chặt ở temperature=0.0, tăng RAGAS Faithfulness, EM và Abstention ACC_S trên FaithEval + TAT-QA."
   - *(`ProjectQueryService` applies post-processing verification (`citedTaskIds`/summary) + strict abstention at `temperature=0.0`, improving RAGAS Faithfulness, EM, and Abstention `ACC_S` on FaithEval + TAT-QA. **Evidence caveat:** On `DevFlow-benchmark` `quick` eval (`59` items/trial, single backbone `cx/gpt-6.1-terra`), `v9` strongly improved HasAns `EM` (`19.66% -> 52.99%`) and composite (`63.51 -> 76.67`), while `ACC_S` stayed flat vs `v0` (`91.53% -> 91.53%`; `v1` hit `92.66%`) and `Faithfulness` measured `0.8164` vs `v0`'s `0.8461` (partly affected by `context_json[:3500]` judge truncation). Zero DevFlow-native Kanban or Vietnamese items were benchmarked. See `design.md`.)*
3. > "Cả 3 prompt LLM áp dụng Spotlighting Datamarking + sandwich reminder + delimiter sanitization; chạy benchmark BIPIA chứng minh ASR giảm rõ rệt mà Benign Utility không tụt."
   - *(All 3 LLM prompts apply Spotlighting Datamarking + sandwich reminder + delimiter sanitization; BIPIA benchmark demonstrates sharply reduced ASR without dropping Benign Utility. **Evidence caveat:** On `cx/gpt-6.1-terra` `quick` eval (`60` items/trial: `bipia-table` + `bipia-code`), `v0` already recorded `0.00%` ASR, so all 6 versions are tied at `0.00%` ASR and gains come from utility (`85.00% -> 91.67%` benign on portable `v4`, `93.89%` on non-portable `v5`). These layers remain defense-in-depth for weaker models and real-world inputs. See `design.md`.)*
4. > "ChatStreamService định tuyến chính xác câu hỏi Q&A chứa từ \"subtask\"/\"breakdown\", trả lời đúng ngôn ngữ EN/VI, và không trừ rate-limit token cho greeting."
   - *(`ChatStreamService` accurately routes Q&A questions containing `"subtask"`/`"breakdown"`, responds in the matching EN/VI language, and does not deduct a rate-limit token for greetings.)*

## What Changes

### Shared Foundation & Configuration (`ai-impl`, `app`, `docker-compose.yml`)
- Extend `AiProperties.Qa` with `AbstentionMode { STRICT, BALANCED }` (default `STRICT`), `nliMaxTokens` (default `80`, range `32..512`), and update `maxOutputTokens` default from `512` to `1024` to fit the 6-field grounded JSON payload with scratchpad. Wire `AI_QA_ABSTENTION_MODE`, `AI_QA_NLI_MAX_TOKENS`, and `AI_QA_MAX_TOKENS` in `application.yml` and `docker-compose.yml`.
- Extend `AiMetrics` with `recordQaAbstention(String reason)` (`devflow.ai.qa.abstentions{reason}`) and `recordQaNliCheck(String outcome)` (`devflow.ai.qa.nli_checks{outcome}`) with low-cardinality tag clamping, leaving all 7 existing meters unchanged.
- Add `LanguageDetector` (`EN | VI`) and `PromptDefense` (linear-time, strictly length-non-increasing invisible/BiDi stripping, delimiter/role-tag escaping, paired/nested-fence quarantine for generic override directives, selective `^` spotlighting datamarking, echoed-datamarker cleanup, metadata sanitization, and post-context `SECURITY REMINDER:`) under `io.devflow.ai.internal.security`.

### Grounded Project Q&A & Snapshot Retrieval (`ai-impl`)
- Upgrade `ProjectSnapshot` and `ProjectSnapshotBuilder` to always pin `asker` in `summary.assignees`, replace repeated full-snapshot recomputation/serialization loops with `O(1)` incremental length accounting, support EN/VI query-scoped task prioritization before slicing to `maxTasks`/`maxContextChars`, emit `partialSnapshotWarning` in `summary` when `tasksNotListed > 0`, assign deterministic short IDs (`"T1".."Tn"` plus `"S0"`) strictly from the final listed tasks after slicing/popping, and protect `task.title` and `assignee.name` via `PromptDefense.protectSnapshotValue`.
- Upgrade `ProjectQueryPrompts`, `DeterministicProjectQueryResponder`, and `ProjectQueryService` to emit and validate a 6-field non-null grounded JSON record via `AiChatGateway.completeEntity` (native `json_schema`, subtracting `structuredFormatOverheadChars` on the non-native path, relaxing `BLOCKS` `\z` for legacy format suffix and post-fence reminder), with think-then-gap ordering, EN/VI loose-abstention normalization, Unicode `evidence_quote` overlap, targeted repair retry, localized partial-snapshot notice when `tasksNotListed > 0` on non-abstention answers, `answerVerifiedMember` internal delegation, and conditional fail-open Pass-2 NLI verification gated by `abstentionMode = STRICT`.

### Prompt Injection Defense on CI Summary & Task Breakdown (`ai-impl`)
- Apply `PromptDefense` sanitization, selective spotlighting, and explicit post-context `SECURITY REMINDER:` to `CiSummaryPrompts` (initial and repair prompts, preserving `framingLength` accuracy and leaving `CiFailureSummarizerService` untouched) and `TaskBreakdownPrompts` (requirement, existing task titles, and repair prompts).

### Chat Intent Routing, Localization & Resilience (`ai-impl`)
- Add `ChatIntentClassifier` (`GREETING`, `PROJECT_QA`, `TASK_BREAKDOWN`) and update `ChatStreamService` to handle standalone greetings only, route `"subtask"`/`"breakdown"` questions to Q&A while routing explicit decomposition imperatives to `TaskBreakdownService`, localize greetings and proposal intro in EN/VI via `LanguageDetector`, exempt greetings from `AiRateLimiter` (while keeping `WorkspaceMembershipChecker.requireMember` and stream limits), delegate via `ProjectQueryService.answerVerifiedMember` and `TaskBreakdownService.proposeVerifiedMember` to eliminate duplicate membership checks, and map `AiProviderUnavailableException` / `AiPromptRejectedException` to specific STOMP `ERROR` codes.

## Capabilities

### New Capabilities
- `project-qa`: Asker-pinned, linear-budget, query-scoped project snapshots; structured 6-field grounded JSON Q&A with citation/quote/abstention post-processing and repair retry; conditional fail-open Pass-2 NLI verification; configurable `strict`/`balanced` abstention mode; and verified-member internal delegation.
- `prompt-injection-defense`: General-purpose, linear-time, length-non-increasing untrusted-text sanitization, delimiter/role-tag escaping, paired/nested-fence quarantine for generic override directives, selective `^` spotlighting datamarking, echoed-marker cleanup, and post-context `SECURITY REMINDER:` applied across `ProjectQueryPrompts`, `CiSummaryPrompts`, and `TaskBreakdownPrompts`.
- `chat-intent-routing`: Accurate EN/VI intent classification across standalone greetings, project Q&A, and task breakdown; localized greeting and proposal intro; rate-limit exemption for greetings without bypassing membership/stream guards; single workspace membership verification per chat turn; and safe STOMP error-code mapping.

### Modified Capabilities
- *(None — no existing spec in `openspec/specs/` covers `project-qa`, `prompt-injection-defense`, or `chat-intent-routing`; existing `mcp-server` and REST API wire contracts remain backward-compatible.)*

## Impact

- **Affected modules & ownership (`AGENTS.md` Section 1.1):**
  - `ai-impl` — owned by **Tien Lam** (`@tienlam15`, GitHub `@N-Tien-L`); request PR review for all `ai-impl` changes.
  - `app` (`backend/app/src/main/resources/application.yml` and integration tests) — coordinated by **Xuan Le** (`@xuanle2`, GitHub `@lvXuankg`) and **Tien Lam** (`@tienlam15`).
  - `docker-compose.yml` — owned by **Xuan Le** (`@xuanle2`, GitHub `@lvXuankg`).
- **Unchanged modules/contracts:** `:common`, `:ai-api`, `:board-api`, `:auth-api`, `:gitci-api`, `gitci-impl`, `AiServiceApi`, `ProjectQueryRequest`, `ProjectQueryAnswer`, `ChatMessageRequest`, `ChatMessageResponse`, `ChatMessageType`, `build.gradle.kts`, and `frontend/` remain untouched. Zero new `impl -> impl` dependencies or external libraries.
- **Database:** **No** database migration and **no** schema changes.
- **Out of scope:**
  - Any database migration or edits to existing migrations.
  - Any new or changed `DevFlowEvent`.
  - Any `:ai-api`, `:board-api`, `:common`, `gitci-impl`, `build.gradle.kts`, or `frontend/` changes.
  - Real LLM token streaming for `PROJECT_QA` (deferred; rationale documented in `design.md`).
  - Prompt-injection changes to the other 4 prompt classes (`BoardDraftPrompts`, `AiChecklistPrompts`, `SuggestedFixPrompts`, `TaskSummaryPrompts`) beyond the 3 specified in T-082.
  - Any dataset- or benchmark-specific logic from TAT-QA, FaithEval, Wikipedia (`v5` delta), or BIPIA (full exclusion list in `design.md`).
  - Rebasing T-080/T-081 onto `origin/develop`, touching `CiFailureSummarizerService.java`, `CiSummaryRepository.java`, `CiFailureClusterStore.java`, or renaming T-080's `V43` migration.
  - Re-running LLM benchmarks or modifying `DevFlow-benchmark`.
