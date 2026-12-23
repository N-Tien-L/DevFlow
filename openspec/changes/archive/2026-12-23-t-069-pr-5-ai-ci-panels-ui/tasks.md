## 1. AI & CI Panels Alignment

- [x] 1.1 Restore opener focus on Escape/close and align dialog shell to `--df-*` tokens in `AiBoardDraftModal`
- [x] 1.2 Align `CiFailureClustersPanel` to `--df-*` and `--destructive` tokens (keeping `GAP-041` deferred per DEC-015)
- [x] 1.3 Align `TaskSummarySection`, `TaskAiFixSection`, and `ChatPanel` status indicators to semantic tokens (keeping production `ChatPanel` per DEC-016)

## 2. Verification & Delivery

- [x] 2.1 Add Escape focus-restoration test in `AiBoardDraftModal.test.tsx`
- [x] 2.2 Run `openspec validate`, `npm run lint`, AI/CI vitest suites, and `npm run build`
- [ ] 2.3 Push branch and open PR-5 against `develop`
