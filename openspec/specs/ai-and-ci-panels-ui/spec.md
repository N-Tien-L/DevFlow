# ai-and-ci-panels-ui Specification

## Purpose

Help users review AI board drafts and triage CI failures with safely rendered content, consistent visual cues, and predictable keyboard focus.

## Requirements

### Requirement: AI board draft modal restores opener focus on close
When a user opens `AiBoardDraftModal` from a trigger element and closes it via `Escape`, the close button, or backdrop click, focus MUST return to the opener element if it remains connected.

#### Scenario: User presses Escape in AI board draft modal
- **WHEN** focus is on the trigger button, the user opens `AiBoardDraftModal`, and presses `Escape` while not saving
- **THEN** the dialog closes and keyboard focus returns to the trigger button

### Requirement: AI and CI triage panels use semantic tokens and safe rendering
`CiFailureClustersPanel`, `TaskSummarySection`, `TaskAiFixSection`, `AiBoardDraftModal`, and `ChatPanel` MUST use `--df-*` and `--success`/`--warning`/`--destructive` tokens, keep `GAP-041` deferred (DEC-015), keep production `ChatPanel` (DEC-016), and never inject raw HTML from AI responses.

#### Scenario: CI failure clusters and AI panels render in Light or Dark theme
- **WHEN** a user views `CiFailureClustersPanel`, `TaskSummarySection`, `TaskAiFixSection`, or `ChatPanel`
- **THEN** surfaces, borders, text, and connection/error indicators render using semantic CSS custom properties with real backend adapters
