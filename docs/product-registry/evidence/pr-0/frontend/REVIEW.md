# PR-0 · Frontend verification · 2026-12-23

Verified the local feature/T-048-pr-0-ui-foundations tree against origin/develop at e9cb0b39. [Results and SHA-256 fingerprints](results.json) identify the seven frontend files tested. No new production release, route approval or capability readiness is implied. Original prototype results remain in [the historical review](../REVIEW.md).

## Scope

DEC-013 retains production UiPrimitives and native task dialogs. DEC-018 maps success, warning and danger badges to the three semantic foregrounds and exposes five ordered chart variables. The browser checked computed variables on a populated board through a light → dark → light switch. ReportCharts still uses its existing series fills. Migrating those chart consumers belongs with Reports. Manrope and the 20 existing warm palette declarations were already present.

## Browser evidence

Chromium used local Vite, Spring Boot, PostgreSQL and a synthetic account verified through Mailpit. The local stack disabled Turnstile and attachment storage. No external provider, hardware screen reader or physical touch device was tested.

| Width | Before | After |
| --- | --- | --- |
| 360 | [VI light](before/360-vi-light.png) · [VI dark](before/360-vi-dark.png) · [EN light](before/360-en-light.png) · [EN dark](before/360-en-dark.png) | [VI light](after/360-vi-light.png) · [VI dark](after/360-vi-dark.png) · [EN light](after/360-en-light.png) · [EN dark](after/360-en-dark.png) |
| 768 | [VI light](before/768-vi-light.png) · [VI dark](before/768-vi-dark.png) · [EN light](before/768-en-light.png) · [EN dark](before/768-en-dark.png) | [VI light](after/768-vi-light.png) · [VI dark](after/768-vi-dark.png) · [EN light](after/768-en-light.png) · [EN dark](after/768-en-dark.png) |
| 1440 | [VI light](before/1440-vi-light.png) · [VI dark](before/1440-vi-dark.png) · [EN light](before/1440-en-light.png) · [EN dark](before/1440-en-dark.png) | [VI light](after/1440-vi-light.png) · [VI dark](after/1440-vi-dark.png) · [EN light](after/1440-en-light.png) · [EN dark](after/1440-en-dark.png) |

- All twelve board cases had one primary heading and zero document overflow. At 360 px the sample heading went from three lines to one. The presence avatar now shows AN in both locales. Text remained visible with local fonts blocked in [Vietnamese](after/fallback-vi.png) and [English](after/fallback-en.png). Existing board list copy still includes Vietnamese strings in English mode.
- [Badge and initials probe](after/components-dark.png) rendered the actual components in the board page. [Computed colors](after/colors.json) show minimum contrast of 5.98 for semantic badges and 4.72 for initials across the sampled tones. Compare the [earlier dark strip](before/components-dark.png).
- [axe](after/axe.json) found no automatic violations for the tested board states. Four desktop scans flagged th-has-data-cells as incomplete. DOM inspection showed group rows spanning multiple columns with empty spacer cells. Each task row contained data under the five visible column headers. Inspect table announcements with a screen reader before claiming complete accessibility.
- [Consumer checks](after/consumers.json) covered 24 combinations of the account heading and notification dropdown at the same sizes, themes and locales. All were visible within the viewport.
- Verified workspace selection, filtering, moving a task and moving it back, editing, commenting, empty and archived boards, a conflicting update with merge, real STOMP reconnection after browser offline mode, a simulated 503 followed by a live retry, and emulated touch dismissal. Unit tests simulate removal of the opening control by a remote deletion.
- A review reproduced focus leaving the discard prompt and an image remaining in fallback after a URL was reused. Regression tests failed before each fix. Tab and Shift+Tab now stay inside the prompt. Escape preserves the draft and restores the input. Changing image URL resets the failed image state.

## Reproduction

Run npm ci in frontend, then npm run lint, npm test and npm run build. Use a disposable local workspace with three columns and three tasks. Switch VI/EN and theme at each width, then repeat at 360 px with font requests blocked. Open a task by keyboard, change the title, press Escape, cycle in both directions, then cancel and inspect the draft and focus. On an independent session update the same task, retain the draft during merge, then save. Scope the results to the recorded source files.

## Final local checks

Frontend commit 19973582 passed lint, all 836 tests and production build. Vite emitted a chunk size warning. OpenSpec strict validation passed. The Gradle boundary and check tasks completed successfully in 9m 21s. XML reports contained 3,144 passed and one skipped Git CI load test. The scheduler logged database connection errors during test teardown after the temporary database stopped responding. No backend files changed. GitHub publication and updating the PR link in task 3.4 remain pending.
