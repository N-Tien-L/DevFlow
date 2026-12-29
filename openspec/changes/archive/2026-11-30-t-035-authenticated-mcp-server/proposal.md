# Proposal

- **Author:** Tien Lam (@tienlam15)
- **Trello:** [T-035: Configure Authenticated Spring AI MCP Server Exposing @Tool Functions](https://trello.com/c/kShVOgVH)

## Why

DevFlow's most distinctive feature is that AI coding agents (Claude Code, Cursor) can ask the project questions from inside the editor (PRODUCT_SPEC 5.2c). The transport and PAT authentication already exist (T-038), but the tool surface is not production-ready:

- `lookupCiFailure` takes only a pipeline id and checks no workspace, so any token holder can read any workspace's CI summary (IDOR). It also falls back to the deprecated `GitCiApi.findFailure`.
- `getMyTasks` ("what am I working on") does not exist.
- AI errors reach the agent as raw exception text.
- Nobody has checked that the caller's identity is visible on the thread that executes the tool.

Its dependencies (T-038, T-031, T-033) are merged, so this is the next P1 AI ticket.

Acceptance criteria from the card:
- Claude Code / Cursor can connect to the MCP endpoint with a PAT; without a PAT the response is 401.
- `queryProject`, `lookupCiFailure` and `getMyTasks` return correct results for that user.
- A question about a workspace the user does not belong to is refused (with a test).
- The docs explain how to configure an MCP client.

## What Changes

- **Caller identity.** Every MCP tool runs as the PAT owner. If the identity cannot be resolved on the tool thread, the call fails closed.
- **Session binding.** An MCP session is bound to the user who opened it. Messages posted to that session with another user's token are rejected.
- **`lookupCiFailure` (BREAKING for MCP clients).** The signature becomes `lookupCiFailure(workspaceId, pipelineId)`.
  - It checks membership and only returns summaries recorded for that workspace.
  - It never triggers a new LLM summarization.
  - It no longer calls `GitCiApi.findFailure`.
- **New `getMyTasks(workspaceId?)` tool.**
  - It returns the caller's open assigned tasks: title, status, due date and workspace.
  - It covers one workspace, or every workspace the caller belongs to when no id is given.
  - Results are capped and sorted by due date.
- **Uniform tool errors.** Every tool returns the same safe, coded errors: unauthenticated, forbidden or not found, rate limited, invalid input, and AI unavailable. No stack traces or internal messages.
- **Metrics.** Each tool records a call metric, `devflow.ai.mcp.tool{tool,outcome}`.
- **Docs.** A guide for connecting Claude Code and Cursor with a PAT.

## Capabilities

### New Capabilities
- `mcp-server`: the authenticated MCP endpoint for AI coding agents. Covers caller identity and session binding, the tool catalogue (`queryProject`, `lookupCiFailure`, `getMyTasks`), workspace isolation, error contract and limits.

### Modified Capabilities
_None. `openspec/specs/` is empty; the PAT behaviour from T-038 has no spec yet and is not changed here._

## Impact

**Modules and owners** (AGENTS.md 1.1):

| Module | Change | Owner |
|---|---|---|
| `ai-api` | Add `getMyTasks` and a workspace-scoped CI summary lookup to `AiServiceApi`; replace `summarizeCiFailure(String)` | Tien |
| `ai-impl` | `McpToolConfig` tools, error mapping, identity propagation, session binding, metrics | Tien |
| `ai-impl` | Store `workspace_id` on `ai_ci_summaries` for new summaries | Tien |
| `auth-api` | Add `AuthApi.findWorkspacesForUser(userId)` | Tien |
| `auth-impl` | Implement `AuthApi.findWorkspacesForUser(userId)` | Tien |
| `board-api` | Read-only use of the existing `BoardApi.findTasksByProject` | Xuan (no change) |
| `docs/` | MCP client setup guide | Tien |

**Events:** no `DevFlowEvent` is added or changed. The change reuses `WorkspaceMembershipCheckRequestedEvent` (membership check) and `CiFailureDetectedEvent`, whose `workspaceId` is now persisted (design D6).

**Other impact:**
- **Schema:** one additive Flyway migration on the AI-owned table `ai_ci_summaries`.
- **Compatibility:** MCP clients using `lookupCiFailure(pipelineId)` must pass a workspace id. There are no production clients yet.

**Out of scope:**
- New AI capabilities beyond the three tools: risk alerts are T-037; breakdown over MCP is not planned.
- The Streamable HTTP or stdio MCP transports. SSE stays.
- PAT scopes or read-only tokens.
- Changes to the PAT lifecycle (T-038).
- Removing the deprecated `GitCiApi.findFailure` itself (gitci, Xuan).
- Rate-limit changes beyond the existing per-token `pat-use` and per-user AI buckets.
