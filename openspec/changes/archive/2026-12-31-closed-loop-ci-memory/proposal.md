## Why

DevFlow puts similar CI failures into groups, but it forgets how a failure was solved. When the same failure returns in
another task, the team starts again. AI answers have the same gap: nobody knows which ones were used.

The source is three drafts on `docs/closed-loop-workspace-intelligence` (T-XXX, T-YYY, T-ZZZ), written for the monolith.
This change takes the smallest part that works on the five services and can be shown at the defence on 4 January 2027.
No Trello card exists yet, so there are no card criteria to quote. The specs in this change are the acceptance criteria.

## What Changes

- **How a failure was solved (T-YYY).** A member confirms in their own words how a failed run was solved. An owner or admin
  approves the text for the workspace. The next failure of the same group shows it with its source, in the detail of the
  page "Phân tích AI" and in the task dialog.
- **What happened to an AI answer (T-XXX, smallest form).** For the suggested fix and the AI checklist, the server records
  that an answer was given and whether it was accepted, changed or rejected. It stores no text and no user.
- **Review list (optional).** An owner or admin sees all texts that wait for approval on the page "Phân tích AI".
- **T-ZZZ.** Nothing is built. The two records above are the data that a later study can use.
- Two feature flags, both off by default.

## Out of scope

Ranking, similarity scores, scheduled expiry, automatic proof that CI recovered, a stored text in an AI prompt, sharing
between repositories or workspaces, dashboards, an experiment, a risk model, notifications and MCP access.
`design.md` section 9 gives the reasons.

## Capabilities

### New Capabilities

- `ci-resolution-memory`: confirm, approve, show and withdraw how a CI failure was solved.
- `ai-answer-outcomes`: record which AI answers were given and what became of them.

### Modified Capabilities

None. The suggested fix and the checklist proposal get one optional field, `answerId`. Older clients ignore it.

## Impact

| Module or part | Owner | Change |
|---|---|---|
| `gitci` | Xuan Le (Tien Lam implements it for T-085) | One table, four or five endpoints, cleanup of user IDs |
| `ai` | Tien Lam | One table, one endpoint, one optional field in two responses |
| `auth` (split only) | Tien Lam | GitCI joins the erasure of accounts |
| `gateway` | Tien Lam | Rows in the route matrix, no other change |
| `frontend` | Tien Lam | One card, two small controls |

No new library, no new model call and no new event. The monolith gets the same tables and endpoints and must keep passing.
