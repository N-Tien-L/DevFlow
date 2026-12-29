## Why

The owner approved the product prototype in `docs/component-gallery` (PR #196). Production uses the same colour palette but a different layout, so people reviewing the prototype and using the product see two interfaces.

## What Changes

- **B1**: adopt the prototype's tokens, shared primitives, workspace shell and navigation, sign-in, registration, password, verification, invitation and workspace onboarding pages.
- **B2**: do the same for account, workspace settings, members, repositories, webhooks, notifications, My tasks, reports and automation. Add the test and disconnect actions for a repository, whose API already exists.
- **B3**: do the same for board, list, calendar, timeline, backlog, task detail, AI and CI panels, and chat.
- **Board screens (owner, 29 December 2026)**: rebuild Kanban, task detail, list, timeline, calendar and the sidebar so that they look and work like the prototype. A board opens in Kanban.

Existing API clients, stores, permissions, routes, drafts, version conflicts, realtime and split-stack feature flags stay as they are. No runtime dependency is added.

**Not included**, because no backend exists: overview dashboard, review queue, CI failure ownership and inbox search. Prototype state, fixtures and demo controls are not copied.

## Capabilities

### Modified Capabilities

- `workspace-interface`: introduced by the unarchived change `devflow-redesign-c`. This change adds requirements to it and removes none.

## Impact

Frontend only: `frontend/src`. One pull request per chunk, each reviewed separately. Reverting a chunk's commit restores the previous interface without data changes.

Author: Tien Lam (@tienlam15)
