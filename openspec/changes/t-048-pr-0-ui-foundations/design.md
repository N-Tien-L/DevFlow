# Design

## Context

Compare origin/develop e9cb0b39 with the Gallery snapshot 15f0f331 on feature/devflow-ui-prototype. The 20 --df-* declarations are equivalent after expanding white shorthand. Production frontend/src/index.css already serves Manrope Latin, extended Latin and Vietnamese locally. UiPrimitives.tsx uses utility colors for Badge. BoardPage already supplies a heading and restores focus for task detail.

## Goals / Non-Goals

Make status, chart and shared text treatment consistent across themes while keeping existing component contracts. No screen migration, global provider, Gallery runtime, chart library or package change. This slice cannot establish parity for the Multiple Assignees workflow.

## Decisions

- Keep production .dark and --df-* definitions. Add the following foreground and series values in frontend/src/index.css, scoped to the current theme. Check computed colors against actual backgrounds. Pair foregrounds with appropriate existing subtle surfaces and keep text labels.

| Token | Light | Dark |
| --- | --- | --- |
| --success | #116452 | #7BDFB7 |
| --warning | #884400 | #FFC46F |
| --destructive | #B42318 | #FF968C |
| --chart-1 | #DC5521 | #FF9D70 |
| --chart-2 | #0F766E | #5EEAD4 |
| --chart-3 | #B45309 | #FBBF24 |
| --chart-4 | #6D28D9 | #C4B5FD |
| --chart-5 | #047857 | #6EE7B7 |

- In frontend/src/components/common/UiPrimitives.tsx map success, warning and danger to the respective semantic foregrounds. Keep neutral tones and shared props stable. Test white initials on dark-theme blue and green avatar fills (#0369A1 and #047857). Retain system fallbacks and font-display swap.
- Prefer existing native dialogs. Verify BoardPage and TaskDetailModal first. Correct only demonstrated heading or focus defects, including missing openers after rerender. Preserve dirty-form confirmation. DEC-013 permits a scoped wrapper when needed. Any package proposal requires separate size and accessibility evidence.
- Security and operations remain unchanged. No auth, authorization, object access, validation or request changes. No new logs, PII, metrics, remote fonts, calls, timeouts, retries or circuit breakers. No DevFlowEvent, producers, consumers, tables or migrations.

## Risks / Trade-offs

Global styles may change unrelated badges. Compare representative board, identity and notification consumers at three widths and both locales. Distinguish accessibility findings needing human review from automated passes. Revert the isolated frontend PR if contrast, navigation or layout regresses. No data rollback is needed.
