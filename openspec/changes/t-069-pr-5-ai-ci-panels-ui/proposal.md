# Proposal: PR-5 AI & CI Panels Alignment

## Why
Following PR-0 through PR-4, the production AI and CI triage surfaces (`CiFailureClustersPanel`, `TaskSummarySection`, `TaskAiFixSection`, `AiBoardDraftModal`, `ChatPanel`) still contain hardcoded light-mode colors and `AiBoardDraftModal` does not restore keyboard focus to its opener trigger on `Escape`/close.

## What Changes
- Restore keyboard focus to the opener element when `AiBoardDraftModal` closes via `Escape`, close button, or backdrop click.
- Align `CiFailureClustersPanel`, `TaskSummarySection`, `TaskAiFixSection`, `AiBoardDraftModal`, and `ChatPanel` status indicators to `--df-*` and `--success`/`--warning`/`--destructive` semantic tokens for Light/Dark parity.
- Preserve DEC-015 (`GAP-041` separate CI ownership attribution stays deferred) and DEC-016 (keep production `ChatPanel` for Q&A/breakdown; AI triage panels stay distinct and render untrusted LLM output strictly as plain text without auto-apply).
- Add focus-restoration unit test in `AiBoardDraftModal.test.tsx`.

## Impact
- Frontend only (`CiFailureClustersPanel.tsx`, `TaskSummarySection.tsx`, `TaskAiFixSection.tsx`, `AiBoardDraftModal.tsx`, `ChatPanel.tsx`, `AiBoardDraftModal.test.tsx`).
- Zero mock data or fixtures; all real REST/SSE/WebSocket integrations, AbortSignal cancellation, and 403/429/503 ProblemDetail handling remain intact.
