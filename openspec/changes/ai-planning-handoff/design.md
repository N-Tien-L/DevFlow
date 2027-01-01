# Design

## Context

`ProjectAskService.understand` returns kind `CHAT` for both a greeting and a planning request. `ChatPanel` then sets `chatting` and sends the text over STOMP, where `ChatStreamService` uses `TaskBreakdownService` or `ProjectQueryService`. `chatting` stays true until the member goes home. `PlanService.propose` passes `SimilarTitles.closest(5)`, which accepts every score above 0 and includes the task being split.

## Goals / Non-Goals

**Goals:** one engine for planning on the web; no way from the panel into the earlier project QA while the flags are on.

**Non-Goals:** changing what counts as a greeting or a planning request.

## Decisions

- **Two new kinds, `GREETING` and `PLAN`, next to `CHAT`.** The client decides by kind. `CHAT` stays for `planning.enabled=false`, where the earlier breakdown is still the right target. Alternative: let the client classify. Rejected, because the rules live on the server and a trained model will replace them there.
- **`ProjectQuestions` exposes the three-way result** of `ChatIntentClassifier`. The classifier is not edited, so the intent model can replace it behind the same method.
- **Greeting first, planning after the rules.** Membership is checked, then a standalone greeting returns without reading facts. A planning request is still recognised only after the rules did not understand the question, as today, so no lookup changes its answer.
- **The table opens at once** with the text filled in. Opening calls no model and writes nothing. Alternative: a button in the panel. Rejected as an extra click; the owner can still change this in review.
- **`TaskPlanRequest.taskId`, optional.** The server reads the task with `BoardApi.findTaskCommentThread` (title, description, active) and `findTaskChecklist`. Both exist in the monolith and in the split adapters, so there is no new internal read. Comments are not sent: they are discussion, not scope. The description is cut to 2,000 characters and the checklist to 3,000, after secrets are removed, in their own data block `TASK TO SPLIT`.
- **The prompt for a split** says that the block is the work to divide, that the result replaces it, and that ticked work is unknown. The task itself is removed from both `similar` and `closest`.
- **Floor for `closest`: 0.25, as a constant next to `THRESHOLD`.** The labelled pairs in `title-pairs.txt` decide the final value; the test states how many labelled pairs the floor keeps. Each line gets the status category, and DONE is explained as finished work that may be built on.
- **Counters, not records.** `PlannedTasksRequest` gets optional `proposed` and `edited` (0 to 6). They are not part of the receipt comparison and are never stored. Board counts `devflow.board.planned_tasks{result=created|edited|dropped}` once, when the plan is first created. Values from a client are only a statistic.

Events: none new or changed. Schema: none.

Security: `taskId` must belong to `workspaceId`, otherwise 404 `TASK_NOT_FOUND`; membership is checked before it is read. Task text is untrusted data in random boundaries like the other blocks. Logs hold IDs only.

Resilience: unreadable task content gives 503 before an AI turn is taken. The existing gateway covers timeouts, retries and the circuit breaker.

## Risks / Trade-offs

- [An older client gets an unknown kind during a rollout] → the unknown kind is shown as "not understood"; deploy the frontend together with `service-ai`.
- [A misclassified question opens the table] → closing it returns to the panel with the question still in the input.
- [A floor that is too high hides useful tasks] → the value is set from the labelled pairs.
