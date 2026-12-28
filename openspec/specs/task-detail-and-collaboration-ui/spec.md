# task-detail-and-collaboration-ui Specification

## Purpose

Help users review task labels, see who is present on the board, and return to their previous position when closing task details.

## Requirements

### Requirement: Task detail modal restores opener focus on close
When a user opens `TaskDetailModal` from a trigger element and closes it via `Escape`, the close button, backdrop click, or discard confirmation, focus MUST return to the opener element if it remains connected in the document.

#### Scenario: User closes task detail with Escape
- **WHEN** focus is on a task card trigger, the user opens `TaskDetailModal`, and presses `Escape` with no unsaved edits
- **THEN** the dialog closes and keyboard focus returns to the opener element

### Requirement: Task detail header displays label chips and preserves DEC-023 limits
`TaskDetailModal` MUST display assigned colored label chips in the modal header when labels exist, use semantic `--df-*` surface and ink tokens, and preserve production validation limits of `255` characters for task titles and `5000` characters for comments.

#### Scenario: Task with labels opens in detail modal
- **WHEN** `TaskDetailModal` loads a task with assigned labels
- **THEN** the header renders each label chip with its color dot and name, title input enforces `maxLength=255`, and comment composer enforces `maxLength=5000`

### Requirement: Board presence bar uses semantic status and surface tokens
`BoardPresenceBar` MUST render its container, avatar rings, overflow badge, and live connection indicator using `--df-*` and `--success`/`--warning`/`--destructive` tokens.

#### Scenario: Presence bar renders connected and error states
- **WHEN** `BoardPresenceBar` renders in Light or Dark theme
- **THEN** the connection indicator and container use semantic CSS custom properties
