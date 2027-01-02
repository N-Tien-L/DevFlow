# Tasks

## 1. Existing tools

- [x] 1.1 Add key, priority and blocked to `MyTask` and its text; verify in `McpToolText` tests and that older fields keep their place
- [x] 1.2 Add a rules-only answer to `ProjectAskService` and its English text; verify each kind of answer, and that an open question returns empty
- [x] 1.3 Use it first in `queryProject` with an optional time zone; verify that a lookup leaves the AI budget unchanged, an open question uses one turn, and the flag off behaves as today

## 2. New tool

- [x] 2.1 Add `getTask` by key or ID; verify member, outsider, unknown key, foreign ID, unreadable Git and unreadable Board
- [x] 2.2 Mark user text as data, remove secrets and cut long text; verify with an injected instruction and a token in the description
- [x] 2.3 Serve its reads in the split stack through `AiMcpReads`; verify in the split MCP integration test, including a membership that ends during the call

## 3. Verification

- [ ] 3.1 Describe the tools and the risk of untrusted text in `docs/MCP_CLIENT_SETUP.md`; verify the examples against the running server
- [ ] 3.2 Run `./gradlew check` and `openspec validate ai-mcp-task-tools --strict`; both pass
- [ ] 3.3 From a real MCP client on the split stack, list tasks, read one and ask a lookup; record the output and open the PR against `develop`
