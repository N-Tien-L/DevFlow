Author: Tien Lam (@tienlam15)

## Why

The project chat sends the whole board to a model for every question. A lookup such as "overdue tasks of Minh Anh" costs an AI turn, takes seconds, answers in prose without links, and a second model call may still reject it. Most project questions are lookups that code can answer exactly.

## What Changes

- The panel is called "Ask the project" ("Hỏi dự án"). It opens with what needs attention, what changed since yesterday and recent questions, without AI.
- Rules turn a question into a filter only when they understand all of it. Code finds the tasks. The answer is one conclusion, a list of tasks that open, conditions that can be edited, and a button that filters the board.
- A question the rules do not fully understand goes to a model that sees only the question and the field list. It fills the filter; code checks names and sprints.
- A follow-up changes the filter of the answer before.
- For "will we make it?" the figures come from code at once. A model explains them afterwards and can be stopped.
- The panel says what is unclear, which data is missing, or which condition to drop.
- The default scope is the board in view. Answers are not stored. Lookups cost no AI turn.
- New flag `devflow.ai.project-ask.enabled` (`DEVFLOW_AI_PROJECT_ASK_ENABLED`). Off keeps today's chat.

## Capabilities

### Modified Capabilities

- `project-assistant`: project questions are answered from facts, with AI only for what rules miss.

## Impact

- `board-api`, `gitci-api`: project-wide read of facts. Split reads `ai-facts` and `project-git`.
- `ai-api`, `ai-impl`: package `ask`, four routes in both runners and in the route matrix.
- `frontend`: `components/ask`, board filter by an answer.
- No migration.
- Not touched: `ChatIntentClassifier` (branch `feature/chat-intent-model`), CI failure classification.
- Approved wireframe: `docs/wireframes/ai-qa-redesign/`. Approved design: `docs/reviews/AI_REDESIGN_DESIGN_2027-01-01_VI.md`.
