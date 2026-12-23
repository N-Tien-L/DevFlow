# DevFlow Product Registry

The Registry tracks logical screens, routes and variants, capabilities, interactions, UI assets, design approvals, and gaps. The JSON under [data/](data/) is canonical. Generated Markdown provides views for product review and migration planning.

## UI delivery workflow

1. Design and review UI assets, variants, responsive behavior, accessibility and states in the Component Gallery.
2. Record the owner's approval and its scope.
3. Apply the approved UI to the integrated Product Prototype at `#product/dashboard`.
4. Verify business parity with the production baseline on `origin/develop`. Include navigation, permissions, validation, DTOs, state transitions, error recovery and simulated realtime where applicable.
5. Assess migration readiness. Record known mismatches, adapter requirements, mock dependencies, verification evidence and open blockers.
6. Integrate into the production frontend while preserving product behavior. Verify real integration and regression coverage.

Gallery and Prototype share one preview application. Gallery assets can demonstrate individual UI states without covering full workflows. Prototype can meet mock parity with fixtures and local adapters. Production frontend and backend on `origin/develop` supply the business and integration contracts. Frontend demo, wireframes, design review, and previous audits provide historical or fixture references.

## Find what exists

Start with [Product Map](PRODUCT_MAP.md), [UI Asset Registry](UI_ASSET_REGISTRY.md), [Implementation Matrix](IMPLEMENTATION_MATRIX.md), or a targeted query.

```bash
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/query.mjs --module board
node docs/product-registry/scripts/query.mjs --screen SCR-BOARD-002
node docs/product-registry/scripts/query.mjs --capability CAP-AI-001
node docs/product-registry/scripts/query.mjs --interaction INT-AUTH-009
node docs/product-registry/scripts/query.mjs --decision DEC-017
node docs/product-registry/scripts/query.mjs --gap GAP-046
node docs/product-registry/scripts/query.mjs --search "task detail"
node docs/product-registry/scripts/query.mjs --stats --json
```

Add `--json` for machine-readable output and `--full` for detailed delivery query records. The delivery queries support `--module` and `--limit`.

| Question | Query |
|---|---|
| What Gallery UI can be reviewed or reused? | `--gallery-ready`, `--reusable`, `--not-applied` |
| What needs parity work? | `--prototype-gaps`, `--missing prototype`, `--business-mismatch` |
| What can be migrated? | `--migration-ready`, `--migration-blocked` |
| What needs a design decision? | `--design-drift`, `--needs-approval` |
| What needs stronger or newer evidence? | `--unverified`, `--stale-evidence` |
| What can be reused or triaged by priority? | `--action REUSE`, `--gaps P0 --open` |

Module queries include gaps owned by the module or linked through a capability in that module. Count distinct gap IDs when combining results.

## Update the canonical records

- Keep stable IDs in `screens.json`, `capabilities.json`, `interactions.json`, `decisions.json`, `gaps.json`, `routes.json` and `ui-assets.json`. Preserve historical findings and approvals.
- Store URL patterns, embedded states, overlays, deep links and variants in `routes.json`. A route links to a logical screen or records an explicit reason for having no screen. Reverse interaction links come from the interaction records.
- Record status and data binding by surface. Use `SERVER_MANAGED` for backend service behavior, `FIXTURE` or `LOCAL_STATE` for local preview, and the connected bindings for actual clients. Use `UNKNOWN` when checked scope is insufficient and supply scope evidence for `NOT_IMPLEMENTED`.
- Record owner approval on the relevant decision and state its scope. A direction approval may cover a visual family. Each component or workflow requires approval at the scope being claimed.
- Treat implementation, business parity, contract compatibility and migration readiness as separate assessments. `READY` requires scoped approval, recorded parity and contract evidence, verified interactions, adapter and fixture review, and resolution of relevant blockers. For frontend migration, record component approval covering each screen, implemented Prototype behavior, reviewed interactions, and annotated develop and worktree evidence. An empty interaction inventory cannot establish readiness.
- Keep test definitions (`TEST_EXISTS`) separate from recorded scoped results (`TEST_PASSED`, `RUNTIME_VERIFIED`). Use `SOURCE_VERIFIED` for source review and `STALE_EVIDENCE` when known historical fingerprints differ. Record revision, surface, scenario, observed result, date and applicable fingerprint scope for verified claims.
- A merge or source-identical tracking change can change Git revisions without changing source. Baseline freshness and historical evidence freshness are separate results. Read [Verification Report](VERIFICATION_REPORT.md) for the latest verification and the original baseline.
- Record the specific acceptance criterion and evidence for each `PARTIALLY_RESOLVED` gap. Keep proposed and owner-approved deferrals distinct. Mirror explicit migration blockers between gap blockingCapabilityIds and capability delivery.blockerGapIds. A related capability alone does not imply blocking. The restricted T-085 gate stays separate from full-product parity.
- Prefer `PRESERVE`, `REUSE`, `CONNECT`, `RESTORE`, `MERGE`, `EXTEND` or `ALIGN` where the existing surfaces meet part of the requirement. For `NEW`, record the requirement and duplicate checks across production, prototype, Gallery, wireframes and design decisions.

```bash
node docs/product-registry/scripts/generate.mjs
node docs/product-registry/scripts/generate.mjs --check
node docs/product-registry/scripts/validate.mjs
node docs/product-registry/scripts/check-stale.mjs --json
node docs/product-registry/scripts/test.mjs
```

Validation checks the Registry schema subset, references, evidence fields, declared route coverage and generated views. Source scope, assertions, approval interpretation and business parity still require review. The regression script uses Node.js, Git and tar with an isolated temporary fixture. Registry maintenance rules are in [product-registry.md](../../.agents/rules/product-registry.md).
