# Proposal

## Why

When CI fails, DevFlow writes a short summary by itself, but the useful part, the cause and the suggested fix, is created
again for every person who clicks, and nobody else sees it. The task dialog shows all functions in one long column, so the
analysis is hard to find, and a fix that the team already knows waits for an approval before anybody can use it.

The owner approved a clickable mockup of the new flow on 31 December 2026. No Trello card exists yet, so there are no card
criteria to quote. The specs in this change are the acceptance criteria. The closest card is
[T-060](https://trello.com/c/49s97CyY), which built the suggested fix that this change replaces.

## What Changes

- **Automatic, shared analysis.** A failed run that is linked to a task gets one stored analysis, which every member who may
  see the task reads. Runs of the same failure group share it. Owners and admins turn this on or off and set a daily limit.
- **The team's fix goes first.** When the same failure of the same repository has a saved fix, DevFlow shows it and does not
  call the AI. A new analysis starts when that fix did not help or when a person asks.
- **Task dialog with tabs.** The task's own data stays on top. Below it are AI, Comments, Git and CI, and Activity.
- **Files belong to comments.** The block for files goes away. Images and documents are added to a comment.
- **Assistant with context.** "Discuss with AI" opens the existing chat panel on the task and its analysis. The panel offers
  at most three actions. Their prompts live on the server, and nothing is saved before a person confirms.
- **BREAKING: a saved fix needs no approval.** It is usable once its author confirms. Its label tells whether CI passed
  after it. Owners and admins can still edit or delete it.
- **One question after recovery.** When CI passes again, the analysis collapses and DevFlow asks once whether to save the fix.
- **Page "CI failures".** It replaces "AI analysis", has one row per failure group and opens the AI tab of a task.
- **One notification per failure**, sent when the analysis or the team's fix is ready.
- **Removed from the UI:** the three outcome buttons, the work summary block and the visible MCP command. Copying Markdown and
  the MCP command move to a menu.

## Out of scope

Reading the source code of the repository, applying a fix or opening a pull request, video files, shared chat history,
sharing fixes between repositories or workspaces, ranking of fixes, a saved fix as input of a prompt, and changes to how
logs are trimmed or failures are grouped. The owner wants to discuss deeper changes of the AI internals later.

## Capabilities

### New Capabilities

- `ci-failure-analysis`: create, share, limit and show the analysis of a failed run.
- `ci-team-fixes`: save, verify, reuse, edit and delete how a team solved a failure.
- `assistant-context-actions`: open the assistant on a task or failure and offer actions that a person confirms.
- `task-detail-tabs`: the layout of the task dialog.
- `ci-failures-page`: the list of failure groups of a board.

### Modified Capabilities

- `ai-suggested-fix-and-checklist`: opening a task never asks the AI, and the copy controls move to a menu.
- `ai-task-summary-and-board-generation`: the task summary is started from the assistant.
- `task-file-attachments`: a file can belong to a comment.

## Conflicts with earlier decisions

| Earlier decision | What this change does |
|---|---|
| Registry `DEC-006`: task dialog with a single column | Replaced by the tab layout that the owner approved |
| Registry `DEC-016`: the triage AI is not the chat | The chat panel stays the only chat. It can now open with the context of a failure |
| `closed-loop-ci-memory`: a text waits for owner or admin | Replaced by `ci-team-fixes`. That change must be archived first or together with this one |
| `ui-ci-analysis-page`: a detail page per task and AI only on request | Replaced by `ci-failures-page` |

## Impact

| Module or part | Owner | Change |
|---|---|---|
| `ai` | Tien Lam | Stored analyses, settings and daily count, context and actions of the chat |
| `gitci` | Xuan Le | Fixes without approval, proof by a passed run, recovery state, list of groups per board |
| `board` | Xuan Le | Link between a file and a comment |
| `notification` | Tien Lam | One notification per failure |
| `gateway` and split contracts | Tien Lam | New routes and event destinations |
| `frontend` | Tien Lam | Task dialog, chat panel, CI failures page, settings |

The monolith and the five services get the same behaviour. No new library is needed. The cost of AI calls grows, because an
analysis no longer waits for a click. The daily limit bounds it.
