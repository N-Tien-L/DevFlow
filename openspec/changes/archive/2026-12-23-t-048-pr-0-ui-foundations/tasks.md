# Tasks

## 1. Theme and typography

- [x] 1.1 Capture baseline screenshots and add failing tests for computed semantic and chart colors in both themes. Cover VI/EN, unavailable fonts and theme changes without reload.
- [x] 1.2 Add missing tokens in frontend/src/index.css. Preserve local Manrope subsets and verify the fallback stack.

## 2. Shared components and accessibility

- [x] 2.1 Add Vitest coverage for Badge tones, text alternatives, avatar fallback, board heading, Escape, missing opener and unsaved edits. Record failing cases before edits.
- [x] 2.2 Apply semantic colors and verify contrast in UiPrimitives. Preserve component inputs, role and priority semantics.
- [x] 2.3 Correct demonstrated heading or focus issues in the existing board flow. Repeat keyboard, touch and mouse checks.

## 3. Verification and delivery

- [x] 3.1 Run npm run lint, npm test and npm run build in frontend. Run ./gradlew :verifyModuleBoundaries and ./gradlew check in backend. Run openspec validate t-048-pr-0-ui-foundations --strict.
- [x] 3.2 Run browser and axe checks at 360, 768 and 1440 px in light/dark and VI/EN. Review incomplete checks manually. Compare before and after screenshots including avatar contrast and blocked fonts.
- [x] 3.3 Exercise workspace selection, board search/move, task edit/comment, read-only, empty, API failure, reconnect and conflict recovery on a local stack. Check identity and notification consumers. Record outstanding issues separately.
- [x] 3.4 Record results and screenshots for T-048 follow-up, update scoped Registry evidence and open an isolated PR against develop with rollback instructions. [PR #121](https://github.com/N-Tien-L/DevFlow/pull/121)
