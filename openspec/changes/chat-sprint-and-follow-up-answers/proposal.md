# Proposal

Author: Tien Lam (@tienlam15). Date: 2026-12-29.

## Why

The chat assistant gives wrong or empty answers to everyday questions about a project. On 2026-12-29, 22 questions on the
FreshCart demo project were compared with the database: 9 were refused although DevFlow has the data, and "what is left in
this sprint" was answered with 13 or refused, when the right answer is 8. It also shows due dates in UTC, reads "Phân
task…" as a question and forgets the previous question. The defence on 2027-01-04 demonstrates this chat.

Evidence: `docs/reviews/AI_CHAT_GAPS_2026-12-29_VI.md`. No Trello card covers this work, so there are no card criteria to
quote and the specs in this change are the acceptance criteria. The original cards are T-033, T-034 and T-036.

## What Changes

1. **Dates in the reader's time zone.** The browser sends its time zone. "Today", due dates and completion dates use it.
   A task is overdue once its due time has passed, as on the board. MCP and REST callers without a time zone get a
   configured default.
2. **Sprint data.** The project data for the assistant gains the task key, sprint, story points and completion date, plus
   exact counts and points per sprint, open points per person, and the number of tasks completed this week.
3. **More phrasings.** "Phân task", "Lên task", "Lập danh sách công việc", "Lên kế hoạch", "Plan the work" and similar
   requests start a task breakdown. Questions such as "Ai tạo task VNPay?" stay questions.
4. **Follow-up questions.** The chat sends up to three previous turns. The assistant uses them only to understand the
   current question. Facts still come from the board. The server stores nothing.

No breaking API change: every new field is optional.

## Out of scope

- Storing chat history, or showing it after a reload
- Pull requests, CI, descriptions and comments in answers
- Tool calling, retrieval, embeddings and a small model for intents
- Answers to "Bạn làm được gì?" and "Cảm ơn"
- Previous turns in a task breakdown
- Changes to the CI features or to any rate or size limit

## Capabilities

### New Capabilities

- `chat-conversation-context`: how the chat uses the previous turns of one conversation, and their limits.

### Modified Capabilities

- `project-qa`: time zone, due times and sprint data in the answers.
- `chat-intent-routing`: more breakdown and question phrasings.

Both come from the unarchived change `t-082-qa-grounding-spotlighting-chat-routing`, so they are not in `openspec/specs/`
yet. This change only adds requirements to them. T-082 must be archived first.

## Impact

| Module or part | Owner | Change |
|---|---|---|
| `board-api`, `board-impl`, `service-board` | Xuan Le; Tien implements it as part of the T-085 split | More read-only fields in the task summary and in the private read `ai-tasks` |
| `ai-api`, `ai-impl`, `service-ai` | Tien Lam | Optional request fields, project data, prompt, intent patterns |
| `gateway` | Tien Lam (T-085) | Forwards two more chat fields |
| `frontend` | Tien Lam | Chat panel sends the time zone and the previous turns |

- No new table, migration, event, dependency or public endpoint.
- Tokens: about 31% more input for a 20-task project (2,257 to 2,960, measured with the same data placed in task titles).
  Previous turns add at most about 800 tokens (estimate).
- Both runtimes, the five services and the monolith, get the same behaviour.
