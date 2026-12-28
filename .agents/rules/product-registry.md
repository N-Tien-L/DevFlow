# Product Registry

The canonical DevFlow Product Registry lives at [docs/product-registry](../../docs/product-registry/README.md). Its JSON records support UI, design review, prototype, feature planning and frontend migration work.

## Before working on a module

1. Check source and evidence freshness with `node docs/product-registry/scripts/check-stale.mjs`.
2. Query the affected module, screen, asset, capability or gap. Use `query.mjs --module <module>`, `--reusable --module <module>`, or `--prototype-gaps --module <module>`.
3. Check production behavior on `origin/develop` and inspect the affected source references. Check Gallery UI assets, owner approvals, prototype variants, frontend demo, wireframes and design alternatives where relevant.
4. Identify the missing acceptance criterion and choose the next action. Prefer preserving, reusing, connecting, restoring, merging, extending or aligning existing implementation. A `NEW` action needs a real requirement and evidence that existing implementations cannot satisfy it.

## From design to production

- Develop and review UI, variants, accessibility, responsive behavior and states in Component Gallery. Record scoped owner approval before applying the approved UI to Product Prototype.
- Review the integrated flow at `#product/dashboard`. Assess business parity against production, including variant behavior, navigation, permissions, validation, DTOs, state transitions and recovery. Mock realtime and local fixtures can support prototype parity.
- Track Gallery readiness, approval, Prototype implementation, business parity, contract compatibility, migration readiness and production verification independently. A missing business interaction in Gallery does not create a product gap.
- For migration, preserve production behavior, reuse approved UI, identify fixture dependencies, connect production adapters and verify integration and regression evidence.

## After changing source or evidence

- Update the affected canonical records, route or asset dependencies and scoped approval. Keep reverse links derived. Record evidence with the observed source revision, surface, scenario, variant and result.
- Retain gap history. Record concrete partial progress and verification for closure. Keep the proposed versus owner-approved deferral distinct and keep T-085 separate from the full-product backlog.
- Run `generate.mjs`, `validate.mjs` and `check-stale.mjs`. Report affected `UNKNOWN`, `NOT_VERIFIED`, `TEST_EXISTS`, `SOURCE_VERIFIED` and `STALE_EVIDENCE` records. A fresh baseline can coexist with stale historical evidence.
- Scope queries and re-verification to affected files and related records. A broad audit needs a separate request or evidence of broad impact.
- Keep credentials, tokens, personal data and real fixtures out of the Registry. For registry maintenance, keep edits within the Registry and its designated guide or navigation sections.
