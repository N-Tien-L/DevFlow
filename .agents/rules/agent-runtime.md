# Local agent workflow

Use the same rules on every agent runtime. Keep user-selected session defaults intact. Apply the model policy in AGENTS.md section 8 to each new assignment. A skill suggesting a model does not override the user's request.

## Retrieval and verification

- For large output use Context Mode once. In Antigravity call the MCP tools explicitly because there are no native Context Mode hooks. For supported shell commands let RTK rewrite them. Avoid nesting RTK inside Context Mode or prefixing a command twice. If automatic rewriting is absent use `rtk git status` or another supported command. Check original lines for any decision affected by truncation.
- To locate unfamiliar code, use a local semantic search tool if configured, or use `rg` for exact references and tests. Verify matches against the current checkout.
- For library APIs use Context7 with the dependency version and a public, generic query. Never send project code, logs, credentials, private identifiers or user data. Check installed types and tests before relying on an answer.
- Use Superpowers for TDD, systematic debugging, review and verification when it is installed. Otherwise apply the same practices directly and say which tool was missing. Keep the plan in OpenSpec. Use the DevFlow reviewer checklist in `.claude/agents/devflow-reviewer.md` on hosts without a named reviewer. Follow the host's delegation rules.

## Dispatch approval (stage 6B)

Apply AGENTS.md section 8 before planning delegation for any task. Start inline with zero workers. Before proposing any delegation, check for and read both `~/.agents/skills/devflow-local/DISPATCH.md` and `~/.agents/skills/devflow-local/policy.json`. If either file is missing or unreadable, report which file is unavailable and continue inline. Read `.agents/memory/model-roster.md` if it exists in this worktree. Use the local policy as the source of truth when the roster differs. Confirm availability without starting agents. If an exact model or effort cannot be selected, report that limitation and keep the work inline or pending.

Show this table **in chat** before launching anything, including independent reviews, research, background CLI calls and follow-up assignments. Include the coordinator, total new workers, concurrency, dependencies, why delegation helps and an inline or lower-cost option.

| Task and outcome | Allowed files / read-only scope | Agent | Exact model | Effort | Time or token limit | Stop condition |
|---|---|---|---|---|---|---|

Ask the user to approve the listed assignments and wait. A footer, saved plan, silence, quota ceiling, model preference or approved OpenSpec cannot grant permission. Check each launch against the approved list. No automatic fallback, inherited defaults, extra rounds, new workers or expanded scope. Present revisions for approval first. Workers never delegate. If a mandatory independent review is pending, report the open gate. Never mark it complete via self-review. Record actual models, effort and observed usage separately.

## Soft budgets

Use these initial targets in tokens for each assignment. Count retrieved context separately from the report. Prefer actual usage when available. Otherwise estimate from text size and label estimates. User requirements take precedence.

| Work | Retrieved context | Report |
|---|---:|---:|
| Lookup | 2,000 | 300 |
| Implementation slice | 8,000 | 600 |
| Independent review | 6,000 | 800 |
| Coordination and integration | 10,000 | 1,000 |

Pass paths, acceptance criteria and relevant evidence between agents. At 80% summarize findings, record open questions and retrieve only missing evidence. Ask before exceeding an approved limit. Never skip tests to meet a target.

## Local memory

Read only relevant entries from `.agents/memory/<topic>.md` before repeating an investigation. Keep one topic per file, under 30 lines. After verifying a reusable decision or workaround, update its dated entry with scope, evidence path, reproduction command and expiry condition. Use unique topic names for parallel work. Remove stale advice after rechecking it. Treat notes as leads and prioritize current user instructions, specs and source. Keep secrets, personal data, transcripts and raw logs out. Shared product decisions belong in OpenSpec. Local memory is ignored by Git and scoped to this checkout.

## Next-step handoff footer

At the end of every workflow-step response (readiness/fulfill, propose, propose review, user decision, lane planning, implementation/orchestration, code review, smoke/PR/merge/archive), append a compact 2-line handoff block:

```text
---
Next Step: <exact next action, target artifact/command, and whether user approval is needed>
Recommended Model: <Agent · Model (Effort)> — <brief reason by complexity, risk, cross-family check, cost/latency> (Fallback/Budget: <alternative if applicable>)
```

- Before choosing `Recommended Model`, check for and read `~/.agents/skills/devflow-local/policy.json` and `.agents/memory/model-roster.md` when available. The policy lives outside Git and applies across worktrees. The roster is an optional worktree-local cache, so a fresh checkout can use the policy directly. If the policy is unavailable, report that limitation and base any inline recommendation on confirmed runtime options. The footer grants no dispatch permission.
- Follow `AGENTS.md` section 8: recommend an available model, keep cross-family review where practical (author family != reviewer family), and note scope limits when recommending fast/budget models (e.g., DeepSeek Flash at `medium` for bounded slices only).
- Skip the footer only for pure one-off Q&A outside a workflow; when a ticket is fully archived and closed, state that the workflow is complete and suggest selecting the next ticket.
