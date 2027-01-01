# Design

## Context

`TaskAiContextLoader.load` builds one text block for the assistant actions and for free questions. `BoardApi.findTask` already returns `assigneeIds`, `priority` and `TaskPlanning` (key, points, due instant, sprint), which are not used. `findTaskChecklist` returns titles only. Blocking tasks are in `ProjectFacts`, which `TaskBlockersService` reads. A Git failure is only logged.

## Goals / Non-Goals

**Goals:** one complete block of task facts that both the card and the model agree on.

**Non-Goals:** more comments or a longer description; a shared context builder for summary and checklist (`ai-proposal-feedback` reuses the checklist read only).

## Decisions

- **Read `ProjectFacts` once** for the task, its blockers and the names. It is the read behind the blocker card, so both agree, and the split adapter already loads the member names with it. Alternative: a new internal read for one task. Rejected for now: one more contract for a read that is measured as fast. When the workspace is too large and the task or a blocker is missing, the block says that the blocking tasks are unknown, and the question is still answered.
- **New read `findTaskChecklistItems(workspaceId, taskId)`** returning title and done, next to the existing one. Internal path `ai-checklist-items`. The old read stays, so services can be deployed in any order; while Board lacks the new read, the checklist is unknown.
- **Names, not IDs or addresses.** A person whose name is not available is written as "a former member".
- **Time zone** comes from the optional `timeZone` of the chat message, and is added to `AssistantActionRequest`. It is validated like in the chat; without one the installation default is used. The block holds the local due date and time and the current local time.
- **Unknown is written out** (`Pull requests and CI: could not be read`), so silence never means "none".
- **Key check.** `T-<n>` and `#<n>` in an answer must occur in the data, the question or the earlier turns. Otherwise the existing second attempt is used, then `AI_OUTPUT_INVALID`. The check applies to free questions and `DRAFT_COMMENT`. CI actions are not checked, because logs contain such numbers.
- **Size.** The new facts take at most 2,500 characters: checklist 30 items, blockers 10, with the number of left-out entries. The prompt limit of the chat still applies and cuts comments first.

Events: none. Schema: none.

Security: membership is checked before the load as today. Titles of blocking tasks are in the same workspace, so no new access. All values pass `PromptDefense.taskText`. Metrics: the existing request counter plus `devflow.ai.assistant.refused{reason}` with `unknown_reference` or `length`.

## Risks / Trade-offs

- [More tokens per question, about 200 to 700] → limits above; record before and after.
- [A correct answer is refused because of a number such as "#1"] → one more attempt, and the counter shows how often.
