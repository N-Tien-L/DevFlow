# Proposal

## Why

Production already ships Manrope and the warm palette. Its shared badges still encode status separately from the approved Gallery colors. Aligning them once lets later screen migrations preserve existing behavior.

This is a follow-up to [T-048](https://trello.com/c/9ZVz1Wyh), limited to shared components. The original ticket already shipped in 09fe624e. No change to its status is implied. Relevant acceptance criteria (translated):

> Compare before and after screenshots on desktop and mobile at 360, 768 and 1440 px. Only Kanban columns may scroll horizontally when needed.
> Check mouse, touch and keyboard interaction, including closing dialogs and returning focus.
> Run npm run lint, npm run test and npm run build. Attach before/after screenshots and record test results on the card.

## What Changes

- Apply DEC-013 and DEC-018 approved on 2026-12-23. Preserve shared component signatures, expose theme-aware status and chart values, and verify typography, avatar contrast, page headings and dialog focus.
- Prove parity with representative shell and board states before migrating individual screens.

## Capabilities

### New Capabilities

- `ui-foundations` covers accessible shared status, typography and focus behavior across themes and locales.

### Modified Capabilities

None. Existing board behavior remains intact.

## Impact

Frontend only. Xuan Le owns board consumers and T-048. Tien Lam owns identity and notification consumers. Both review shared styles. No backend module changes, new dependency, route redesign, fixture import, API, permission, state or drag-and-drop changes. Broader T-048 journeys remain regression checks.
