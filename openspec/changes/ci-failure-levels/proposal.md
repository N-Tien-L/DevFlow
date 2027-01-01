# Proposal

Author: Tien Lam (@tienlam15)

## Why

The analysis of a failed CI run is made from two lines of an AI summary, not from the log. It must always give at least one step, may hold a
diff although the AI has seen no code, and only the AI judges how sure it is. Since `ci-failure-evidence` the errors, failed tests and their
places are stored, but the analysis does not use them.

This is step 2A of the approved design for the work after CI routing. The screens follow in a later change.

## What Changes

- The analysis gets the stored evidence, each fact with its ID, instead of the summary. The AI names IDs and never copies a place.
- Code checks the answer and sets one of three levels: `FIX`, `LOCATE` or `HANDOFF`. It can lower what the AI asked for, never raise it.
- The AI has read no code, so no diff is asked for or kept. `FIX` is only possible with a format or lint command that stands in the log.
- An automatic run without any evidence is handed over without an AI call and without using the daily limit.
- One switch, `DEVFLOW_AI_CI_LEVELS_ENABLED`, off by default. With it off everything works as before.

## Out of scope

Screens, the diff of a pull request, source code, new GitHub permissions, routing, and the suggested fix that a person asks for with its own
route.

## Capabilities

### Modified Capabilities

- `ci-failure-analysis`: evidence as the input, checked answers and three levels.

## Impact

| Part | Change |
|---|---|
| `ai` | Prompt, check and level; new nullable fields in the stored JSON and in `CiAnalysisResponse.Analysis`. No migration |
| `gitci` | None. The AI service reads `findFailureEvidence` and the private read `failure-evidence`, which exist |
| Split | One setting of the AI service |
