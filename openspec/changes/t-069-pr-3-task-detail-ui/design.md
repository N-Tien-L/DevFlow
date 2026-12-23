# Design: PR-3 Task Detail & Collaboration UI Alignment

## Decisions
- **Focus restoration**: Capture `document.activeElement` on modal mount before `dialog.showModal()` and restore focus once when closing or unmounting if the opener element is still connected.
- **DEC-023 contract preservation**: Keep `maxLength={255}` on task title inputs and `maxLength={5000}` on comment inputs so production DTO validation remains intact.
- **Token alignment**: Replace hardcoded `bg-white`/`border-slate-200`/`text-slate-900` shell classes in `TaskDetailModal`, `BoardPresenceBar`, and `TaskGitActivitySection` with `--df-surface`, `--df-surface-subtle`, `--df-border`, `--df-ink`, `--df-ink-secondary`, `--df-ink-muted`, `--df-brand`, and `--success`/`--warning`/`--destructive`.
- **Header labels**: Render `task.labels` as compact colored chips in the modal header when non-empty.
