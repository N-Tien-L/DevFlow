# Design

## Context

What is on `origin/develop` today:

- **Transport.** Spring AI 1.0.0 `spring-ai-starter-mcp-server-webmvc` with MCP Java SDK 0.10.0 (SSE transport). `GET /sse` opens the stream. `POST /mcp/message?sessionId=…` carries JSON-RPC.
- **Authentication.** `auth-impl` already authenticates both paths with PATs (T-038):
  - `McpPaths` and `PersonalAccessTokenAuthenticationFilter` handle the token.
  - The `pat-use` bucket allows 300 requests per minute per token, and `pat-auth-failure` 20 per minute per IP.
  - `PersonalAccessTokenApiIntegrationTest` already proves the 401 and 429 cases. This change adds no new auth filter.
- **Tools.** `McpToolConfig.DevflowMcpTools` exposes two tools:
  - `queryProject` delegates to `AiServiceApi.answerProjectQuery(userId, …)`, which already runs the membership check, the per-user rate limit and the Q&A guards.
  - `lookupCiFailure(pipelineId)` calls `summarizeCiFailure`. It reads `ai_ci_summaries` by pipeline id with no workspace check. On a miss it falls back to the deprecated `GitCiApi.findFailure` and may trigger an LLM call.
- **Data model.** `ai_ci_summaries` (V14) has no `workspace_id`. `CiFailureDetectedEvent` already carries `workspaceId`.
- **Threading.** In MCP SDK 0.10.0, `McpServerFeatures.AsyncToolSpecification.fromSync` wraps every sync tool in `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`; this was checked in the jar bytecode. Every tool therefore runs off the servlet thread, where the PAT filter set the `SecurityContext`. As things stand, `AiActorProvider.requireUserId()` fails inside the tool, or worse, it sees a stale context on a pooled thread. The existing TODO in `McpToolConfig` flags this.
- **Board data.** `BoardApi.findTasksByProject(workspaceId)` returns `TaskSummary` (status = column status category, assignee, due date).
- **Workspaces.** `AuthApi` has `isWorkspaceMember` but no way to list a user's workspaces.

## Goals / Non-Goals

**Goals:**
- Pass every acceptance criterion with integration tests that go through the real `/sse` and `/mcp/message` endpoints.
- Keep the MCP adapter thin. Any new capability (`getMyTasks`, the workspace-scoped CI lookup) lives behind `AiServiceApi`, so the chat gateway can reuse it.

**Non-Goals:**
- Changing the transport to Streamable HTTP.
- Changing the board module.
- Adding a new rate limiter: the existing `pat-use` and AI buckets are enough.

## Decisions

### D1. Propagate the security context into tool execution
Tools read the caller only through `AiActorProvider.requireUserId()`, which reads the `SecurityContext`.

**Approach.** To make that work on any thread:
- Enable Reactor automatic context propagation once at startup: `Hooks.enableAutomaticContextPropagation()`, with `io.micrometer:context-propagation` (1.1.x, managed by the Boot BOM) on the classpath.
- Register a small `SecurityContextThreadLocalAccessor` (`ThreadLocalAccessor<SecurityContext>` over `SecurityContextHolder`) in `ContextRegistry`. Spring Security 6.4.5 does not ship one.
- Reactor then captures the request's `SecurityContext` when the servlet thread blocks on the session's `Mono`. It restores the context on the `boundedElastic` thread that runs the tool, and clears it afterwards. `reset()` calls `clearContext()`, so pooled threads keep no stale user.

**Proof.** A test calls a probe tool through `/mcp/message` and asserts that the tool sees the PAT owner. A second test runs a tool with no context and asserts the `UNAUTHENTICATED` error. A missing context therefore fails closed.

**Alternatives considered:**
- `MODE_INHERITABLETHREADLOCAL`: rejected. Pooled threads would keep a stale user, which causes cross-user leaks.
- Passing the user id through `ToolContext` or the MCP exchange: rejected. Spring AI 1.0's `@Tool` methods do not get the session's HTTP principal there, and it would spread identity plumbing into every tool.
- A custom transport provider that runs tools on the request thread: kept only as the fallback, if the propagation test cannot be made green.

### D2. Bind each MCP session to its opener
SDK 0.10.0 keeps sessions in a private map, keyed by a random UUID that is announced in the first `endpoint` SSE event.

**Approach.** Add a servlet filter in `ai-impl`, ordered after Spring Security, on the MCP paths. `McpPaths` lives in `auth-impl` (`io.devflow.auth.internal.security`) and must not be imported (no impl -> impl); the filter matches `/sse` and `/mcp/message` from the Spring AI MCP server properties (`spring.ai.mcp.server.sse-endpoint`, `sse-message-endpoint`) instead:
- **On `GET /sse`** it wraps the response, reads the `sessionId` from the `endpoint` event the transport writes, and records `sessionId → userId`.
  - The registry is bounded: at most 20 sessions per user (opening another forgets that user's oldest binding, never someone else's) and 10k overall (when full, new streams get 503 instead of evicting other users).
  - The entry is removed when the stream completes.
- **On `POST /mcp/message`** it compares the authenticated user with the registry entry. On a mismatch or a missing entry it answers 404 itself, so unknown and foreign sessions get the same response by construction.
  - The filter's body is a fixed `{"message":"Session not found"}`. The SDK's own 404 serializes its `McpError` exception with Jackson, stack trace included, so the SDK never answers an unknown session.
  - The registry TTL is an idle backstop (`devflow.ai.mcp.session-idle-ttl`, 7 days without a message by default): the SDK opens the stream with `Duration.ZERO` (no async timeout) and sends no heartbeats, so a vanished client is only noticed on the next write. The entry is normally removed by the stream's async listener when the stream completes, times out or fails.

**Why.** The SDK alone would let any authenticated user drive another user's session if the session id leaked, for example through logs or a proxy. The reply would then stream to the victim.

**Alternative considered:** forking `WebMvcSseServerTransportProvider` (about 300 lines). It is cleaner, but it is a copy we would have to maintain across SDK upgrades. It stays the fallback if response wrapping proves brittle with SSE flushing; the test in task 2 decides.

### D3. Workspace-scoped CI summary lookup

**Schema.** Add a nullable `workspace_id UUID` column to `ai_ci_summaries`. Lookups by `pipeline_id` use its existing unique index.

**Which id an agent passes.** For persisted events, gitci sets `CiFailureDetectedEvent.pipelineId` to its internal attempt UUID, which no UI or notification shows. An agent only knows the provider run id (`gh run list`, the Actions URL). So the migration also adds nullable `provider_run_id` and `run_attempt` (both copied from the event), with the index `(workspace_id, provider_run_id, run_attempt DESC, created_at DESC)`. The lookup first matches `pipeline_id` (the internal id), then the provider run id. For a run with several failed attempts it returns the highest attempt.

**Writing.** `summarizeForEvent` stores `CiFailureDetectedEvent.workspaceId()`, `providerRunId()` and `runAttempt()`.

**Reading.**
- `AiServiceApi.lookupCiFailureSummary(userId, workspaceId, pipelineId)` runs the existing `WorkspaceMembershipChecker` (the synchronous `WorkspaceMembershipCheckRequestedEvent` decision answered by `auth-impl`; fails closed). It then reads by `(workspace_id, pipeline_id)`.
- A miss, a legacy row (`workspace_id` null) or a row from another workspace all give the same `NOT_FOUND`.
- There is no LLM call and no `GitCiApi.findFailure` on this path.
- `summarizeCiFailure(String)` is removed from `AiServiceApi`. Its only caller was the MCP tool. `summarizeFromApi` is deleted once nothing calls it.

**Alternative considered:** asking gitci with `CiFailureLogReadRequestedEvent.forWorkspaceMember` and summarizing on demand. Rejected: it would allow paid LLM calls per MCP request, and the stored summary already exists for every detected failure.

### D4. getMyTasks
`AiServiceApi.getMyTasks(userId, workspaceIdOrNull)` works in four steps:

1. Choose the workspaces.
   - With an id, it runs the membership check.
   - Without one, it calls `AuthApi.findWorkspacesForUser(userId)`. This is a new read-only method in `auth-api`, returning id and name and bounded by the membership count.
2. For each workspace, it calls `BoardApi.findTasksByProject` (Pattern B).
3. It keeps `assigneeId == userId && status != DONE`, sorts by due date (nulls last) and caps at 50 with `truncated=true`.
4. It returns a compact text/markdown listing that agents can read.

**Rules:**
- Board failures map to `UNAVAILABLE`. There is never a partial list.
- No LLM is involved, so there is no AI token cost. The per-token `pat-use` limit still applies.

**Alternative considered:** a new `BoardApi.findOpenTasksAssignedTo(userId)`. It is more efficient, but it changes Xuan's module. It is deferred until task counts make the per-workspace scan slow.

### D5. Error contract
A single `McpToolErrors` mapper in `ai-impl` converts exceptions into `ToolExecutionException`s whose message is `CODE: generic text`. Spring AI's default processor returns that message as the error result.

| Exception | Code |
|---|---|
| `AiApiException.authenticationRequired` | `UNAUTHENTICATED` |
| `forbidden` | `FORBIDDEN` |
| `badRequest` | `INVALID_INPUT` |
| `rateLimited` | `RATE_LIMITED` (includes `retryAfterSeconds`) |
| `membershipCheckUnavailable`, `projectDataUnavailable`, provider timeouts and anything else | `UNAVAILABLE` |

Anything unexpected is logged with only the exception class, the tool name and the user id.

### D6. Events
No `DevFlowEvent` is added or changed. Existing use:
- `WorkspaceMembershipCheckRequestedEvent`, the synchronous request/decision event in `:common` behind `WorkspaceMembershipChecker`. It is produced by `ai-impl` and decided by `auth-impl`.
- `CiFailureDetectedEvent`. It is produced by gitci through its outbox and consumed by `AiEventListeners`, which now also persists `workspaceId`.

### D7. Schema
- **Migration:** "next free number" (`V<max on origin/develop + 1>__ai_ci_summaries_workspace.sql`). The migration only adds a column and an index, so it is additive.
- **Ownership:** the table belongs to `ai`.
- **Existing rows:** they keep `workspace_id = NULL`, so MCP never serves them. New failures fill the column.

## Security, observability, resilience
- **Authn:** a PAT on every MCP path (existing). The tool identity comes from the `SecurityContext` only (D1), and sessions are bound to their opener (D2).
- **Authz and IDOR:** every tool that takes a workspace id runs the `WorkspaceMembershipChecker` membership check before reading. `getMyTasks` without an id only touches the caller's own workspaces. The CI lookup is keyed by workspace (D3).
- **Input validation:** UUID parsing returns `INVALID_INPUT`. The question length and the prompt-injection guards come from T-033.
- **Observability:**
  - Metrics: counter `devflow.ai.mcp.tool{tool,outcome}` and timer `devflow.ai.mcp.tool.duration{tool}`. The session registry exposes the gauge `devflow.ai.mcp.sessions`.
  - Logs carry the user id, the tool and the outcome. They never carry questions, answers, task titles or tokens.
- **Resilience:** LLM calls keep the T-030 timeouts, retries, circuit breaker and deterministic fallback. Board, auth and DB reads are in-process, with a transaction timeout from the existing defaults. A board read failure maps to `UNAVAILABLE`.

## Risks / Trade-offs
- **D1 propagation may not reach every SDK code path.** → The integration test runs the real transport, and the failure mode is closed (`UNAUTHENTICATED`). The fallback is the custom transport noted in D1.
- **Response wrapping on `/sse` could break streaming flushes.** → The wrapper only copies bytes and flushes through, and a test asserts that the stream delivers the `endpoint` event right away. The fallback is the forked provider noted in D2.
- **The session registry is in memory, so after a restart every session is invalid.** → MCP clients reconnect anyway, because SSE sessions die with the JVM.
- **`lookupCiFailure` signature break.** → There are no production clients yet. The docs and the tool description state the new parameters.
- **`Hooks.enableAutomaticContextPropagation()` is JVM-global, and T-034's streaming chat (still in review) also uses Reactor.** → Whichever of T-034 and T-035 merges second reruns the other's streaming chat and MCP integration tests before merging.
- **Per-workspace scan cost in `getMyTasks`.** → Users belong to few workspaces. The board-api query optimisation is deferred (D4).

## Migration Plan
1. Deploy the migration and the code together. The change is additive, so the old code ignores the new column.
2. **Rollback:** redeploy the previous jar. The column stays and is harmless. Do not drop it.
