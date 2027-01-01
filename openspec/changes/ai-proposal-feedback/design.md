# Design

## Context

`AiChecklistService` returns `answerId`, but `AssistantService.run` builds `AssistantActionResponse` without it. `AnswerOutcomes` and its route work and are off by default. `SavedTaskSummaryService.hashes` covers title, description, status, comments and Git.

## Goals / Non-Goals

**Goals:** a kept rate for checklists; fewer guesses.

**Non-Goals:** turning the record on for every installation; judging quality by model.

## Decisions

- **`answerId` is added to `AssistantActionResponse`** and left out when it is null, with the existing `AnswerIdJson`. The flag `devflow.ai.outcomes.enabled` stays off by default as specified; the demo turns it on.
- **Mapping:** all items saved without an edit is `ACCEPTED`; an edit, an unticked item or a revision that is then saved is `CHANGED`; closing the card is `REJECTED`. Leaving the page sends nothing and stays `SHOWN`. The report is sent after the items are saved and its failure is ignored. A revision is a new answer; the earlier one counts as `CHANGED`.
- **Title only:** description, comments, checklist and CI failure are all empty. Then the action answers 409 `AI_CHECKLIST_NEEDS_DETAIL` before the AI turn. `AssistantActionRequest.titleOnly=true` goes on. A failed read of the description or comments is not "empty". Alternative: let the model decide. Rejected: it costs a turn and is not reliable.
- **Order of checks:** task, membership, archived, title only, then the AI limit. To keep guessing of IDs limited, the lookup limit of `TaskHelpCalls` runs first.
- **Summary input** gets checklist items with ticked state (30), the due date as an instant, and blockers by key and title (10). They are part of the hash, so ticking an item marks the summary as old; it is made again only by a click. A rule in the prompt says that next actions never repeat a ticked item, and code drops a next action that equals one after folding.
- **`PROMPT_VERSION` is raised**, so each stored summary is shown as old once.

Security: reports are checked for membership and workspace as today. Records hold no task, text or user. Metrics: `devflow.ai.checklist_proposal` gets the result `needs_detail`. Resilience: an unreadable checklist or blocker list makes the summary answer 503 like unreadable Git, because a hash without it would be wrong.

## Risks / Trade-offs

- [Every tick makes a summary old] → this is true, and it costs nothing until somebody clicks. If it disturbs in the demo, the ticked state leaves the hash and only the prompt keeps it.
- [`REJECTED` can also mean "already done by hand"] → the figure is called a report of a person, as specified.
