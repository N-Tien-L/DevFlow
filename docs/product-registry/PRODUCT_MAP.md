<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/screens. Run: node docs/product-registry/scripts/generate.mjs -->
# DevFlow Product Map

> Canonical map of logical screens, capabilities and gaps across production, demo, gallery and prototype. Source of truth is the JSON under `docs/product-registry/data/`. Authority hierarchy and baseline: see [README.md](README.md) and [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

## Baseline

| Field | Value |
|---|---|
| Captured at | 2026-12-22T06:42:51Z |
| Branch | `feature/devflow-ui-prototype` |
| HEAD | `a20a597715ab81f264e39ea872e0e7e6154540de` |
| origin/develop | `91d6d5c1f8c4d4921d3f214111c8d407b7891747` |
| Merge base | `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` |
| Ahead / Behind | 1 / 25 |
| Working tree | 11 modified, 69 untracked |

## Totals

| Registry | Records |
|---|---:|
| Logical screens | 47 |
| Capabilities | 73 |
| Interactions | 81 |
| Design decisions | 23 |
| Gaps (incl. GAP-058 restricted demo) | 60 |

## Screen inventory by module

| Module | Screens | Production FE implemented | Prototype implemented/partial | Next actions |
|---|---|---|---|---|
| ai | 2 | 2 | 0 | REUSE:2 |
| auth | 7 | 7 | 7 | ALIGN:7 |
| board | 10 | 10 | 6 | MERGE:2 EXTEND:2 REUSE:5 PRESERVE:1 |
| dashboard | 2 | 1 | 2 | EXTEND:1 CONNECT:1 |
| design | 2 | 0 | 0 | PRESERVE:2 |
| gitci | 3 | 1 | 2 | DEFER:1 ALIGN:1 REUSE:1 |
| identity | 2 | 2 | 2 | ALIGN:2 |
| notification | 3 | 2 | 3 | PRESERVE:1 ALIGN:2 |
| search | 1 | 1 | 1 | CONNECT:1 |
| shell | 4 | 4 | 4 | PRESERVE:2 ALIGN:1 EXTEND:1 |
| task | 3 | 3 | 2 | EXTEND:2 REUSE:1 |
| workspace | 8 | 8 | 6 | PRESERVE:3 EXTEND:3 REUSE:2 |

## Status distribution

### Screens — production frontend

| Status | Count |
|---|---|
| IMPLEMENTED | 41 |
| NOT_APPLICABLE | 2 |
| NOT_IMPLEMENTED | 1 |
| PARTIAL | 3 |

### Screens — prototype

| Status | Count |
|---|---|
| IMPLEMENTED | 24 |
| NOT_APPLICABLE | 2 |
| NOT_IMPLEMENTED | 10 |
| PARTIAL | 11 |

### Screens — design / verification / next action

| Dimension | Distribution |
|---|---|
| Design | APPROVED: 31, NEEDS_REVIEW: 1, PROPOSED: 14, SUPERSEDED: 1 |
| Verification | RUNTIME_VERIFIED: 33, SOURCE_VERIFIED: 2, TEST_VERIFIED: 12 |
| Next action | ALIGN: 13, CONNECT: 2, DEFER: 1, EXTEND: 9, MERGE: 2, PRESERVE: 9, REUSE: 11 |

### Capabilities — production frontend

| Status | Count |
|---|---|
| IMPLEMENTED | 65 |
| NOT_APPLICABLE | 2 |
| NOT_IMPLEMENTED | 2 |
| PARTIAL | 4 |

### Interactions — prototype surface

| Status | Count |
|---|---|
| IMPLEMENTED | 48 |
| NOT_APPLICABLE | 1 |
| NOT_IMPLEMENTED | 15 |
| PARTIAL | 17 |

### Gaps — lifecycle and priority

| Dimension | Distribution |
|---|---|
| Lifecycle | DEFERRED: 7, OPEN: 2, PARTIALLY_RESOLVED: 51 |
| Priority | P0: 16, P1: 39, P2: 3, P3: 2 |

## Surface legend

| Surface | Meaning |
|---|---|
| `backend` | Controllers/DTO/services/tests on `origin/develop` — functional baseline for capability and contracts |
| `productionFrontend` | `frontend/src/` on `origin/develop` — baseline for implemented product UI |
| `frontendDemo` | `frontend/demo/` on `origin/develop` — local preview with in-memory fixture API |
| `gallery` | `docs/component-gallery/src/` components, variants and library samples (not product screens) |
| `prototype` | `docs/component-gallery/src/product/` review surface at `#product`, mostly in-memory fixtures |
| `wireframes` / design alternatives | Historical reference unless an explicit approved decision says otherwise |

## Where to look next

- [SCREEN_REGISTRY.md](SCREEN_REGISTRY.md) — every logical screen, route and surface status.
- [FEATURE_REGISTRY.md](FEATURE_REGISTRY.md) — capabilities by module and implementation surface.
- [INTERACTION_REGISTRY.md](INTERACTION_REGISTRY.md) — business interactions, state, data binding and gaps in behavior.
- [DESIGN_DECISIONS.md](DESIGN_DECISIONS.md) — approved/proposed/needs-review decisions and design drift.
- [IMPLEMENTATION_MATRIX.md](IMPLEMENTATION_MATRIX.md) — route coverage matrix and surface mapping.
- [GAP_BACKLOG.md](GAP_BACKLOG.md) — GAP-001..GAP-060 lifecycle, with T-085 split out.
