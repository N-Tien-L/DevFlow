## 1. Task Detail Modal & Collaboration Alignment

- [x] 1.1 Capture opener element on mount and restore focus on Escape/close in `TaskDetailModal`
- [x] 1.2 Render colored label chips in `TaskDetailModal` header and align dialog shell/header/footer to `--df-*` tokens
- [x] 1.3 Preserve DEC-023 `255`-character title and `5000`-character comment limits
- [x] 1.4 Align `BoardPresenceBar` and `TaskGitActivitySection` to semantic `--df-*` and status tokens

## 2. Verification & Delivery

- [x] 2.1 Add unit tests for Escape focus restoration, header label chips, and DEC-023 limits in `TaskDetailModal.test.tsx`
- [x] 2.2 Run `npm run lint`, `npm test`, `npm run build`, and `openspec validate`
- [ ] 2.3 Push branch and open PR-3 against `develop`
