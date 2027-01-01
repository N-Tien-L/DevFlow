# Design

## Context

`McpToolConfig.queryProject` calls `AiService.answerProjectQuery`, which builds a snapshot prompt. `MyTasksService` reads `TaskSummary`, whose `planning.taskKey`, `priority` and `blocked` are not passed on. In the split stack a tool call has no web request; `AiMcpReads` serves its reads with a membership check.

## Goals / Non-Goals

**Goals:** enough for an assistant to pick a task, understand it and name it in a commit.

**Non-Goals:** structured JSON output; the tools stay plain text.

## Decisions

- **Rules, then the earlier QA.** `ProjectAskService` gets a method that runs the rules only and returns empty when a question is open. MCP then uses the earlier QA. So a question costs 0 or 1 AI turn and nothing that worked stops working. Alternative: the filter model first. Rejected: an open question would cost two turns.
- **Text of a rule answer** is written in code in English like the other tools: the conclusion, up to 20 tasks with key, status, due date and assignees, the total, and the conditions used. Choices and missing data are said plainly. With `project-ask` off the tool works as today.
- **`getTask(workspaceId, taskKey)`**, because people and commits use the key. The key is looked up in `ProjectFacts`; description and checklist come from the existing reads. Comments are left out: they are long, personal and rarely needed. Description is cut to 4,000 characters, and the cut is said.
- **Untrusted text.** Description, titles and checklist are written by users and reach a coding agent. They stand between marked lines with a sentence that they are data, secrets are removed, and control characters are dropped. This lowers the risk of injected instructions and does not remove it; the setup guide says so.
- **Errors** use the codes of today: `INVALID_INPUT`, `FORBIDDEN`, `NOT_FOUND`, `RATE_LIMITED`, `UNAVAILABLE`. A missing key and a deleted task give the same answer.

Events, schema: none. Security: membership before every read, token scope as today, and the limit per token. Metrics: the existing tool counter with the new tool name, and `devflow.ai.mcp_query{path=rules|model}`. Resilience: unreadable Git leaves the pull request unknown; unreadable Board is `UNAVAILABLE`.

## Risks / Trade-offs

- [Clients that parse the text of `getMyTasks`] → new fields are added at the end of the line.
- [Workspaces over 2,000 tasks] → `getTask` says that the task was not found in the part that was searched, and takes a task ID instead of a key.
