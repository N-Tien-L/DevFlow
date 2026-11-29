# Tasks

## 1. Caller identity on the tool thread (D1)

- [x] 1.1 Write a failing integration test in `app` (Testcontainers, the existing `PersonalAccessTokenApiIntegrationTest` setup) that opens `/sse` with a PAT, initializes an MCP session, calls a test-only `whoami` tool through `/mcp/message` and asserts it reports the PAT owner. Verify it fails today because the tool runs on `boundedElastic` without a `SecurityContext`.
- [x] 1.2 Add `io.micrometer:context-propagation` to `ai-impl`, implement `SecurityContextThreadLocalAccessor` and enable automatic context propagation in an `ai-impl` config. Verify that test 1.1 passes.
- [x] 1.3 Add a unit test proving that a tool run with no context returns `UNAUTHENTICATED`, and that a pooled thread holds no context after a call. Verify both pass.

## 2. Session binding (D2)

- [x] 2.1 Write failing integration tests:
  - User B posting with B's PAT to A's session gets the SDK's unknown-session response, and no tool runs.
  - A posting to A's own session succeeds.
  - The `endpoint` event still arrives at once, so streaming still flushes.
- [x] 2.2 Implement `McpSessionOwnershipFilter` and its bounded `McpSessionRegistry` in `ai-impl`, ordered after Spring Security on the MCP paths (taken from the Spring AI MCP server properties; do not import `auth-impl`'s internal `McpPaths`). It cleans up when the stream completes and exposes the gauge `devflow.ai.mcp.sessions`. Verify that the 2.1 tests pass.

## 3. Error contract and metrics (D5)

- [x] 3.1 Write unit tests mapping each `AiApiException` factory, `UNAVAILABLE` for anything else, and a provider timeout to the coded tool error text. Assert the message holds no exception class, prompt or user content.
- [x] 3.2 Implement the `McpToolErrors` mapper and wrap every tool in it, recording `devflow.ai.mcp.tool{tool,outcome}` and the duration timer. Verify the 3.1 tests pass and that a metric assertion in 1.1 shows `outcome=success`.

## 4. queryProject hardening

- [x] 4.1 Write integration tests through MCP:
  - A member gets an answer from the deterministic fallback model.
  - A non-member gets `FORBIDDEN`.
  - A non-UUID or over-long question gets `INVALID_INPUT` without a model call.
  - An exhausted AI bucket gets `RATE_LIMITED`.
- [x] 4.2 Adjust the `queryProject` tool (UUID parsing, error mapper, tool description) and remove its TODO. Verify the 4.1 tests pass.

## 5. Workspace-scoped CI lookup (D3, D7)

- [x] 5.1 Write a Testcontainers test asserting that the new migration adds a nullable `workspace_id` to `ai_ci_summaries` (the `(workspace_id, pipeline_id)` index was dropped in review: `pipeline_id` is already unique). Verify that it fails before the migration exists.
- [x] 5.2 Add the migration, numbered as the next free number on `origin/develop`, add `workspaceId` to `CiSummaryEntity` and persist it from `CiFailureDetectedEvent` in `summarizeForEvent`. Verify 5.1 and the existing T-031 summarizer tests pass.
- [x] 5.3 Write tests for `lookupCiFailureSummary(userId, workspaceId, pipelineId)`:
  - A member gets the summary.
  - A pipeline from another workspace and a legacy null-workspace row both return `NOT_FOUND`.
  - A non-member gets `FORBIDDEN`.
  - No model call and no `GitCiApi` call happen on a miss.
- [x] 5.4 Replace `AiServiceApi.summarizeCiFailure(String)` with `lookupCiFailureSummary`. Change the `lookupCiFailure` tool to `(workspaceId, pipelineId)` and delete `summarizeFromApi` and its now-unused `GitCiApi` lookup. Verify the 5.3 tests pass and `./gradlew :ai-impl:test` is green.

- [x] 5.5 Write failing tests for provider run ids:
  - The migration adds nullable `provider_run_id` and `run_attempt` and the `(workspace_id, provider_run_id)` index.
  - `summarizeForEvent` stores the event's provider run id and attempt.
  - A lookup by provider run id returns the latest failed attempt, the internal id still works, and another workspace's run is `NOT_FOUND`.
  - An MCP integration test calls `lookupCiFailure` with a GitHub run id.
- [x] 5.6 Extend the migration (not on `origin/develop` yet), `CiSummaryEntity`, `summarizeForEvent`, the repository, `CiFailureSummary` and the tool text. Verify that the 5.5 tests and `./gradlew :ai-impl:test` pass.

## 6. getMyTasks (D4)

- [x] 6.1 Write `auth-impl` tests for `AuthApi.findWorkspacesForUser`: it returns only the caller's memberships with id and name, and a deleted workspace is excluded.
- [x] 6.2 Add `findWorkspacesForUser` to `AuthApi` and implement it in `auth-impl`. Verify the 6.1 tests pass.
- [x] 6.3 Write `ai-impl` tests for `AiServiceApi.getMyTasks`:
  - All-workspace listing excludes DONE tasks and tasks assigned to others.
  - Due-date ordering puts nulls last.
  - The cap at 50 sets `truncated`.
  - A foreign workspace id gets `FORBIDDEN`.
  - A failing `BoardApi` gives `UNAVAILABLE`.
- [x] 6.4 Implement `getMyTasks` in `AiService` and the `getMyTasks` MCP tool, and remove the PRODUCT_SPEC 5.2c TODO in `McpToolConfig`. Verify the 6.3 tests pass and that an MCP integration test lists the PAT owner's tasks only.

## 7. Documentation

- [x] 7.1 Write `docs/MCP_CLIENT_SETUP.md`:
  - How to create a PAT.
  - The Claude Code (`claude mcp add --transport sse …` with an `Authorization` header) and Cursor (`mcp.json`) configs.
  - The tool catalogue with parameters and error codes.
  - Troubleshooting for 401 and 429.
- [x] 7.2 Link the guide from AGENTS.md section 7 or the README, and update ARCHITECTURE.md Section 5 with the tool list. Verify the documented Claude Code command connects to a local `docker compose` stack and lists the three tools.

## 8. Verification and PR

- [x] 8.1 Run `./gradlew check` in `backend/`, including `:verifyModuleBoundaries`. Verify it passes.
- [x] 8.2 Run `npm run lint && npm test && npm run build` in `frontend/` (no frontend change is expected). Verify they pass.
- [x] 8.3 Run `openspec validate t-035-authenticated-mcp-server --strict`. Verify it passes.
- [x] 8.4 Run `/code-review` and `/security-review` on the diff, and resolve the findings.
- [ ] 8.5 Open the PR with `gh pr create --base develop`, titled `[T-035] Authenticate MCP tools and add getMyTasks`. Verify CI is green.

## Workflow follow-up

- After the merge to `develop`, archive the change with `/openspec-archive-change`, tick the Trello checklist and move T-035 to Done.
