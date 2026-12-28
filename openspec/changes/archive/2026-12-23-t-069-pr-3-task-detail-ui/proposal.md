# Proposal: PR-3 Task Detail & Collaboration UI Alignment

## Why
After merging PR-0 (tokens/primitives), PR-1 (workspace shell/settings), and PR-2 (board views/workload), Task Detail and collaboration surfaces still use hardcoded light-theme colors, lack colored label chips in the detail header, and do not restore keyboard focus to the opener element when closing via `Escape` or close actions.

## What Changes
- Restore keyboard focus to the opener trigger element when `TaskDetailModal` closes via `Escape`, backdrop click, close button, or discard confirmation.
- Render compact colored label chips in the `TaskDetailModal` header for immediate glanceability while keeping DEC-023 production validation limits (`255` characters for task title, `5000` characters for comments).
- Align `TaskDetailModal`, `BoardPresenceBar`, and `TaskGitActivitySection` surfaces, borders, text, and connection status indicators to `--df-*` and `--success`/`--warning`/`--destructive` semantic tokens.
- Add unit tests verifying Escape focus restoration, header label chips, and DEC-023 255/5000 limits.

## Impact
- Frontend only (`frontend/src/components/board/TaskDetailModal.tsx`, `BoardPresenceBar.tsx`, `TaskGitActivitySection.tsx`, tests).
- No backend or DTO changes; all existing production APIs, optimistic concurrency, IDOR guards, and collaboration flows remain unchanged.
