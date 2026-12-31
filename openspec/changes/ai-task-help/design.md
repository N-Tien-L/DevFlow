## Context

`AssistantService` serves the task actions. `TaskSummaryService` stores nothing. Project-wide facts exist since `ai-project-ask`.

## Goals / Non-Goals

**Goals:** no model call for what the board knows, at most one model call for one version of a task.
**Non-Goals:** automatic summaries, CI failure classification, changes to `ChatIntentClassifier`.

## Decisions

- **Input hash.** SHA-256 over what the summary is made from: title, description, status, the comments that are read, and the linked pull request and CI state, plus a prompt version. Reading compares hashes and never calls a model.
- **Claim in the database.** `claim_id` and `claimed_until` in the row make one caller the only one that asks the model, across instances. Others get `GENERATING` and read again. The result is written only while the claim still stands, so a deleted task or workspace is not written back. An advisory lock was rejected: it would hold a connection during the model call.
- **Git unavailable.** The state is then unknown. An existing summary is not called old because of that, and no new hash is stored without Git facts.
- **Checklist repeats** are removed by code after comparing folded text, because a model cannot be trusted to do so.
- **Every read checks membership live**, also for a stored summary.

## Risks / Trade-offs

- A status change makes a summary old although the text may still be right. The reader sees that and decides.
