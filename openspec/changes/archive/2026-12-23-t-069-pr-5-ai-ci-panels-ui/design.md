# Design: PR-5 AI & CI Panels Alignment

## Decisions
- **DEC-015 & DEC-016 preserved**: Keep `GAP-041` deferred and keep production `ChatPanel` for Q&A/breakdown without merging AI triage into chat.
- **Security & XSS safety**: `TaskAiFixSection` and `TaskSummarySection` continue rendering untrusted AI output strictly as React text nodes with zero `dangerouslySetInnerHTML` and zero automatic board mutation.
- **Focus restoration**: Capture `document.activeElement` before `AiBoardDraftModal` calls `showModal()` and restore focus once on close/unmount when the opener remains connected.
- **Semantic tokens**: Replace hardcoded light palette classes in `CiFailureClustersPanel`, `TaskSummarySection`, `TaskAiFixSection`, `AiBoardDraftModal`, and `ChatPanel` status badges with `--df-*`, `--success`, `--warning`, and `--destructive`.
