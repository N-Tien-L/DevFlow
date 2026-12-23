<!-- GENERATED FILE — do not edit tables by hand. Source: docs/product-registry/data/screens. Run: node docs/product-registry/scripts/generate.mjs -->
# DevFlow Product Map

> Canonical map of logical screens, capabilities and gaps across production, demo, gallery and prototype. Source of truth is the JSON under `docs/product-registry/data/`. Authority hierarchy and baseline: see [README.md](README.md) and [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

## Baseline

| Field | Value |
|---|---|
| Captured at | 2026-12-23T02:38:32.200691Z |
| Branch | `feature/devflow-ui-prototype` |
| HEAD | `bad8a6444de7fd2a3fbe3c18237ab529ee33834a` |
| origin/develop | `56f6f647af4b797940ebe50ef98e39c74c4b5787` |
| Merge base | `e9cb0b396ec20572ac8d09a737fdb4fc4e831821` |
| Ahead / Behind | 9 / 1 |
| Working tree | undefined modified, undefined untracked |

## Totals

| Registry | Records |
|---|---:|
| Logical screens | 47 |
| Capabilities | 73 |
| Interactions | 81 |
| Design decisions | 25 |
| Gaps (incl. GAP-058 restricted demo) | 60 |

## Screen inventory by module

| Module | Screens | Production FE implemented | Prototype implemented/partial | Next actions |
|---|---|---|---|---|
| ai | 2 | 2 | 0 | REUSE:2 |
| auth | 7 | 7 | 7 | ALIGN:7 |
| board | 10 | 10 | 7 | MERGE:2 EXTEND:2 REUSE:5 PRESERVE:1 |
| dashboard | 2 | 1 | 2 | EXTEND:1 CONNECT:1 |
| design | 2 | 0 | 0 | PRESERVE:2 |
| gitci | 3 | 1 | 2 | DEFER:1 ALIGN:1 REUSE:1 |
| identity | 2 | 2 | 2 | ALIGN:2 |
| notification | 3 | 2 | 3 | PRESERVE:1 ALIGN:2 |
| search | 1 | 1 | 1 | CONNECT:1 |
| shell | 4 | 4 | 4 | PRESERVE:2 ALIGN:1 EXTEND:1 |
| task | 3 | 3 | 2 | EXTEND:2 REUSE:1 |
| workspace | 8 | 8 | 8 | PRESERVE:3 EXTEND:3 REUSE:2 |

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
| IMPLEMENTED | 30 |
| NOT_APPLICABLE | 2 |
| NOT_IMPLEMENTED | 4 |
| PARTIAL | 8 |
| UNKNOWN | 3 |

### Screens — design / verification / next action

| Dimension | Distribution |
|---|---|
| Design | NEEDS_REVIEW: 32, PROPOSED: 14, SUPERSEDED: 1 |
| Verification | RUNTIME_VERIFIED: 2, SOURCE_VERIFIED: 36, TEST_PASSED: 9 |
| Next action | ALIGN: 13, CONNECT: 2, DEFER: 1, EXTEND: 9, MERGE: 2, PRESERVE: 9, REUSE: 11 |

### Capabilities — production frontend

| Status | Count |
|---|---|
| IMPLEMENTED | 65 |
| NOT_APPLICABLE | 2 |
| NOT_IMPLEMENTED | 1 |
| PARTIAL | 4 |
| UNKNOWN | 1 |

### Interactions — prototype surface

| Status | Count |
|---|---|
| IMPLEMENTED | 52 |
| NOT_IMPLEMENTED | 8 |
| PARTIAL | 17 |
| UNKNOWN | 4 |

### Gaps — lifecycle and priority

| Dimension | Distribution |
|---|---|
| Lifecycle | DEFERRED: 7, NEEDS_REVERIFICATION: 1, OPEN: 2, PARTIALLY_RESOLVED: 26, RESOLVED: 24 |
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

## Delivery readiness

| Measure | Complete | Inventory denominator |
|---|---|---|
| Gallery asset readiness | 28 | 29 |
| Prototype screen implementation | 30 | 47 |
| Prototype capability implementation | 28 | 73 |
| Prototype interaction implementation | 52 | 81 |
| Business parity verified | 0 | 73 |
| Migration ready | 0 | 73 |
| Recorded runtime or test pass at record scope | 31 | 201 |

Counts describe the current inventory. Partials, unknowns and unverified records remain in the denominators.

- Gallery ready: UI-LAYOUT-001, UI-BOARD-001, UI-BOARD-002, UI-BOARD-003, UI-BOARD-004, UI-BOARD-005, UI-BOARD-006, UI-BOARD-007, UI-CI-001, UI-NOTIF-001, UI-WORK-001, UI-AI-001, UI-LIB-001, UI-LIB-002, UI-LIB-003, UI-LIB-004, UI-LIB-005, UI-LIB-006, UI-TEAM-001, UI-PRIMITIVE-001, UI-PRIMITIVE-002, UI-PRIMITIVE-003, UI-PRIMITIVE-004, UI-PRIMITIVE-005, UI-PRIMITIVE-006, UI-WORK-002, UI-WORK-003, UI-SHOWCASE-001
- Linked component design approved: UI-LAYOUT-001, UI-BOARD-001, UI-BOARD-002, UI-BOARD-003, UI-BOARD-004, UI-BOARD-006, UI-CI-001, UI-NOTIF-001, UI-WORK-001, UI-WORK-002, UI-WORK-003
- Gallery assets pending application: UI-BOARD-005, UI-AI-001, UI-TEAM-001, UI-SHOWCASE-001
- Reuse candidates: UI-LAYOUT-001, UI-BOARD-001, UI-BOARD-002, UI-BOARD-003, UI-BOARD-004, UI-BOARD-005, UI-BOARD-006, UI-BOARD-007, UI-CI-001, UI-NOTIF-001, UI-WORK-001, UI-AI-001, UI-LIB-006, UI-TEAM-001, UI-PRIMITIVE-001, UI-PRIMITIVE-002, UI-PRIMITIVE-003, UI-PRIMITIVE-004, UI-WORK-002, UI-WORK-003
- Explicit prototype interaction gaps: INT-WORK-004, INT-WORK-005, INT-SHELL-003, INT-DASH-005, INT-BOARD-003, INT-BOARD-005, INT-BOARD-007, INT-BOARD-008, INT-BOARD-009, INT-BOARD-010, INT-BOARD-012, INT-BOARD-013, INT-BOARD-015, INT-BOARD-016, INT-BOARD-017, INT-TASK-003, INT-TASK-004, INT-TASK-006, INT-GITCI-006, INT-AI-001, INT-AI-002, INT-AI-003, INT-AI-004, INT-AI-005, INT-A11Y-004
- Business mismatch: CAP-TASK-001, CAP-TASK-003
- Owner review: DEC-015, DEC-016, DEC-017, DEC-019, DEC-021, DEC-022, DEC-023
- Migration blocked: CAP-AUTH-001, CAP-TASK-001, CAP-TASK-003, CAP-GITCI-003, CAP-AI-001, CAP-AI-002, CAP-AI-004, CAP-RT-004
- Historical evidence with source drift: —
- Without a recorded scoped runtime or test pass: 170
