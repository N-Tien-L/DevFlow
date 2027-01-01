# Design

## Context

`AskModel.read(question, facts)` gets no previous filter, although `QuestionRules.interpret` does. `AskPanelBody.run` calls `explain` for every answer with figures. `AskModel.checked` compares task keys only. All unusable answers become `UNKNOWN` with state `USED`.

## Goals / Non-Goals

**Goals:** better use of the one call; measurable quality.

**Non-Goals:** sending project data to the filter call.

## Decisions

- **Previous conditions as shape.** The prompt gets the fields that are set with their fixed values (status, priority, due, code, blocked). Person, sprint, label and text are given as `SET`, because their values are project data. `AskedFilter` gets `followUp`. When it is true, code merges the returned fields over the previous filter and marks the changed ones, as the rules do. Alternative: send the earlier question. Rejected: it can hold names and is harder to check.
- **One turn per question.** The client starts the explanation itself only when `ai.state` is `NOT_USED`. Otherwise it shows "Explain" next to the figures. No server change is needed.
- **Number check.** Every run of digits in the explanation must occur in the data that was given. Code adds the remaining work and the percentage done to that data, so common statements need no arithmetic by the model. Numbers written as words are not checked. A refused text ends as unavailable with a retry button; it is not repeated automatically.
- **Reasons:** `devflow.ai.project_ask` gets the tag `reason` with `none`, `off_topic`, `unknown_value`, `contradictory` or `malformed`. The reader's message does not change.
- **Question set:** `backend/ai-impl/src/test/resources/ask-questions.jsonl`, at least 60 invented questions in Vietnamese and English with the expected filter. CI runs the rules on it and fails on any wrong filter; a question that the rules leave open is not a failure. The model run is a separate Gradle task that needs an explicit property and a key, writes accuracy per field to a file, and never runs in CI.
- **Dashboard:** panels in `infra/` for the split stack: share of answers without AI, tokens per feature, refusals, and mean latency from the existing timer. A percentile needs histogram buckets; they are switched on for the AI timer only.

Events, schema: none. Security: unchanged checks; the previous filter comes from the client and is validated as today. Resilience: unchanged gateway limits.

## Risks / Trade-offs

- [The number check refuses a correct derived number] → the figures stay visible; the counter shows how often.
- [More time series] → ten features times a small fixed set of buckets.
