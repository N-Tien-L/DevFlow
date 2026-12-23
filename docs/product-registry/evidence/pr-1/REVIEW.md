# PR-1 workspace administration · local verification · 2026-12-23

[Scoped results and SHA-256 fingerprints](results.json) cover the uncommitted frontend in feature/T-064-pr-1-workspace-ui above develop 56f6f647. The approved OpenSpec change is t-064-pr-1-workspace-ui. No push, merge, deployment or readiness promotion.

## Browser

Vite, Spring Boot, PostgreSQL and Mailpit ran locally. Two synthetic identities exercised three roles across two workspaces. Turnstile and storage were disabled. Chromium visited settings, audit logs, GitHub connections, chat webhooks and account preferences.

- OWNER covered 360 and 1440 px, Vietnamese light and English dark at both widths. ADMIN covered 390 px Vietnamese dark. All 25 visits checked one h1, layout width, document locale, theme and axe WCAG A/AA tags through 2.1. No automatic violations or incomplete checks. English visits also checked translated labels.
- Mobile OWNER verified cancelling navigation preserves the draft, Escape returns focus, selecting Audit focuses the heading and CSV/JSON downloads are nonempty. Board entry loaded. MEMBER direct links were checked separately for denial and isolation on all four administrative routes.
- Provider delivery, real external secrets, physical screen readers and production traffic were excluded. Integration mutations and delayed responses used synthetic Vitest fixtures.

## Regression

Frontend lint and build passed, with a Vite chunk size warning. All 877 Vitest tests passed across 108 files. Some board and membership tests emitted React act warnings. Gradle check and verifyModuleBoundaries passed, including cached tasks, with 3,144 passing tests and one skipped.

The first review identified stale access after membership loss, a pending export after a denied audit request, stale test status after webhook replacement, deletion retry after permission loss, and locale-driven reloads. Independent follow-up UI/A11y/i18n/regression review (`Gemini Neon Medium`, read-only) reported 0 P1/P2 findings and 3 P3 notes; the two actionable P3 items (EN relative timestamps in `formatRelativeTime` and mobile drawer `onNavigate` order before heading focus) were fixed and covered by unit tests. The second cross-family security review (`Codex gpt-6.3-astra` High) was waived by the owner due to Codex quota exhaustion. The historical Registry evidence and develop comparison baseline are unchanged.
