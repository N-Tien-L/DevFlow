# Design

## Context

`BoardDraftLlmOutput.RawTask` has column, title and description. `BoardDraftService` repeats the same prompt after a refused answer. `BoardDraftValidator` checks only that the column index exists. Board saves the reviewed draft in one transaction with an idempotency receipt.

## Goals / Non-Goals

**Goals:** the same task quality as `PlanService`, with its rules reused.

**Non-Goals:** merging the two features.

## Decisions

- **Same limits as a plan** for priority and item length, but at most five items, because a draft has up to 12 tasks. All fields are optional in `ProposedBoardTask` and `DraftTaskInput`, so older clients keep working.
- **Retry text** as in `PlanService`: the name of the broken rule, never the refused answer. Validator messages are fixed texts.
- **Finished columns:** a starter task whose column has the category DONE is moved by code to the first TODO column, or to the first column that is not DONE. A draft with no such column is refused. Alternative: refuse every such draft. Rejected: it costs a second call for something code can fix.
- **Time zone:** optional `timeZone`, validated like in the chat; without it the installation default.
- **Receipt:** priority and checklist are part of the content that is compared, so the same key with another checklist is refused as today.
- **Waiting:** elapsed seconds and a plain list of the steps, without a percentage, because progress is not known. Cancel aborts the request; the description stays.
- **Tokens:** the output limit is checked against a draft of 12 tasks with five items before the prompt is changed; if needed the prompt asks for at most three items.

Events, schema: none; checklist items use the existing table. Security: membership before the AI limit as today; new fields are validated by Board again. Metrics: `devflow.ai.board_draft` gets the tag `attempt`. Resilience: unchanged timeouts.

## Risks / Trade-offs

- [Longer answers take longer] → measure before and after; if the median grows by more than 20%, ask for three items.
