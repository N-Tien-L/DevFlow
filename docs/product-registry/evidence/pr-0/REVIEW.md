# PR-0 verification · 2026-12-23

Owner approved DEC-013 and DEC-018 in [the decision log](../../OWNER_APPROVALS.md). Review basis: origin/develop e9cb0b39 and Prototype a6f0a18a. The independent OpenSpec branch feature/T-048-pr-0-ui-foundations contains planning only.

## Production source comparison

All 54 changed paths since 91d6d5c are in #120 (39 backend, 15 frontend). [The inventory](audit.json) records each path, affected Registry links and all stale fingerprints. Neither decision has a direct changed path. Both are linked to SCR-BOARD-002. Compare frontend/src/index.css, frontend/src/components/common/UiPrimitives.tsx and frontend/package.json at the two revisions. All three are unchanged. The Gallery and production have equivalent values for 20 --df-* declarations (#fff equals #ffffff). Production already bundles Manrope including Vietnamese. Badge still uses utility colors. The missing semantic and chart variables are PR-0 work.

Keep the 91d6d5c production comparison until broader parity is verified. Board validation now limits assignees to ten, reports distinguish unassigned work and board consumers include a new picker and avatar stack. Verify real persistence, permissions, report totals, exports and notifications separately. No capability promoted to READY.

## Prototype regression

- 15f0f331 captured the integrated preview. At 390 px the fixed AI draft button intercepted Next page. 9d88aca0 places AI actions in normal flow below desktop width. Batch 3 product passed at 390 and 1440 px.
- GAP-011 failed on downgrade. GitHubRepositoryOnboardingService and ChatWebhookService require workspace managers. At a6f0a18a MEMBER mounts neither panel. Batch 2 verifies downgrade and admin reconnection. Batch 8 checks Studio denial before an explicit admin switch to verify isolation.
- GAP-015 used a scroll measurement taken before focusing the search trigger. The test now establishes focus first, scrolls instantly and keeps the original three-pixel tolerance. Both viewport checks passed.
- [Automated axe report](mobile-axe.json) covers 44 Gallery combinations. Zero violations. Sixteen combinations have incomplete color contrast checks requiring manual review.
- Historical runtime evidence is immutable. Matching suite names alone do not re-certify earlier screenshots, manual approvals or every scenario. The new [results](results.json) record only the exercised scope. No live backend, external provider, physical screen reader or production migration was tested.

Run npm run build in docs/component-gallery. Serve on 127.0.0.1:4180. Run node tests/<suite>.mjs there, setting B6_URL and B7_URL to http://127.0.0.1:4180. For review-axe.mjs use a temporary working directory with node_modules linked and evidence/review/after present.
