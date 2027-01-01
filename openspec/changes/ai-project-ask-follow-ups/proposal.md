# Proposal

## Why

Rules answer most project questions, but the model part has gaps: it does not know the previous conditions, an unusual judgement question uses two AI turns where the approved design says one, numbers in an explanation are not checked, and nobody can tell why a question was not understood.

## What Changes

- For a follow-up that the rules do not understand, the model is told which conditions the previous answer had, without names or IDs.
- One question uses at most one AI turn. The explanation starts by itself only when no turn was used to read the question; otherwise there is a button.
- An explanation with a number that is not in the figures is refused. The figures stay.
- The reason for "not understood" is counted without the question.
- A labelled set of questions measures the rules in CI and the model on demand.
- The split dashboard shows answers without AI, tokens, errors and latency per feature.

Trello card: none yet. Author: Tien Lam (@tienlam15). Evidence: `docs/reviews/AI_FLOWS_REVIEW_2027-01-01_VI.md` sections 3.1 and 4.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `project-assistant`: follow-ups, AI turns and checks of an explanation

## Impact

- `ai-impl` (`ask`, `llm` metrics), `infra/` dashboard: owner Tien.
- Frontend: `AskPanelBody.tsx`, `AskJudgement.tsx`.
- No migration, route or event.

Out of scope: intent rules and the trained model, reviewers of pull requests (approved as missing data), caching of facts. Start after `ai-planning-handoff`, because both edit `ProjectAskService` and `AskPanelBody`.
