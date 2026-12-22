# DevFlow Product Registry

> **Canonical Source of Truth** for what DevFlow has: screens, capabilities, interactions, design decisions and gaps — with evidence, per-surface status and a mechanism to detect staleness. **Machine-readable JSON is authoritative** (`docs/product-registry/data/*.json`); all Markdown tables in this directory are generated from JSON by `scripts/generate.mjs`.

**Baseline:** branch `feature/devflow-ui-prototype`, HEAD `a20a597715ab81f264e39ea872e0e7e6154540de` (+ uncommitted worktree batch 1/1.5 implementation & audits), compared against `origin/develop@91d6d5c1f8c4d4921d3f214111c8d407b7891747` (merge base `8aa42ec`, 1 ahead · 25 behind). Captured at `2026-12-22T06:42:51Z`. See [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).

## 1. What this is (and is not)

This registry is a **review-only inventory and index**, created without changing any product UI, prototype behavior, backend, OpenSpec or database. It answers:

1. What screens exist and where (route/page/modal/variant) across production, demo, gallery and prototype?
2. What capabilities are implemented on which surface (backend, production FE, frontend demo, gallery, prototype)?
3. Which interactions really work, and which are visual-only, mock/local state, or navigation to incomplete destinations?
4. What has been approved by the owner, what is proposed, what drifted (`DESIGN_DRIFT`)?
5. What is missing or still open, and what can be reused instead of rebuilt?
6. What is stale or unverified?

It does **not** implement features, redesign, change prototype UI/business logic, create Trello cards, or modify frontend/backend/OpenSpec/database.

## 2. Authority hierarchy (conflict resolution)

| Rank | Surface | Role | Baseline ref |
|---|---|---|---|
| 1 | Backend (`backend/`) on `origin/develop` | Functional baseline for business capability, permissions and contracts | `origin/develop@91d6d5c` |
| 2 | Production frontend (`frontend/src/`) on `origin/develop` | Baseline for implemented product UI and interactions | `origin/develop@91d6d5c` |
| 3 | Approved design decisions | Baseline for visual direction only when approval evidence exists | `docs/design-review/README.md`, `openspec/changes/devflow-redesign-c/`, `docs/component-gallery/COMPONENT_DECISIONS.md` |
| 4 | Product Prototype `#product` (worktree) | Official integrated experience review surface; mostly in-memory fixtures, NOT production proof | `worktree + a20a597` |
| 5 | Component Gallery (worktree) | Isolated components, variants and design system reference; not product screens | `docs/component-gallery/src/` |
| 6 | Frontend local demo (`frontend/demo` on develop) | Local preview SPA with in-memory fixture API | `origin/develop@91d6d5c` |
| 7 | OpenSpec (`openspec/`) | Specification source; **not implementation** | `origin/develop@91d6d5c` |
| 8 | Wireframes / design-review A/B | Historical reference unless explicit approval says otherwise (DEC-019) | `docs/wireframes/`, `docs/design-review/` |

When sources conflict, the registry records the conflict and evidence rather than silently picking a winner beyond this hierarchy. T-085 restricted demo is a **separate sub-scope** (GAP-058, CAP-PLAT-001), never used to judge full-product parity.

## 3. Directory structure

```
docs/product-registry/
├── README.md                  # this file (manual)
├── PRODUCT_MAP.md             # generated summary, totals, modules
├── SCREEN_REGISTRY.md         # generated: 47 logical screens + surface status
├── FEATURE_REGISTRY.md        # generated: 73 capabilities by module
├── INTERACTION_REGISTRY.md    # generated: 81 business interactions
├── DESIGN_DECISIONS.md        # generated: 23 decisions incl. drift
├── IMPLEMENTATION_MATRIX.md   # generated: production/prototype/demo routes + capabilities
├── GAP_BACKLOG.md             # generated: GAP-001..GAP-060 (T-085 split out)
├── CHANGELOG.md               # manual registry change history
├── VERIFICATION_REPORT.md     # manual baseline, checks, unknown/limited areas
├── data/                      # CANONICAL JSON (machine-readable)
│   ├── metadata.json
│   ├── screens.json
│   ├── capabilities.json
│   ├── interactions.json
│   ├── decisions.json
│   └── gaps.json
├── schemas/                   # JSON schema reference per data file
└── scripts/
    ├── lib.mjs                # shared helpers (also used by scripts)
    ├── validate.mjs           # schema/ref/evidence/enum/drift validation
    ├── generate.mjs           # deterministic Markdown generator (+ --check)
    ├── query.mjs              # token-efficient query CLI
    └── check-stale.mjs        # staleness detector (read-only)
```

All scripts require **Node.js built-ins only**, no backend, no database, no extra dependencies.

## 4. How to use

### Query (save tokens — do not read generated files whole)

```bash
# Module overview (screens, capabilities, interactions, decisions, gaps)
node docs/product-registry/scripts/query.mjs --module auth

# One screen, capability, interaction, decision or gap
node docs/product-registry/scripts/query.mjs --screen SCR-AUTH-001
node docs/product-registry/scripts/query.mjs --capability CAP-AI-001
node docs/product-registry/scripts/query.mjs --interaction INT-TASK-001
node docs/product-registry/scripts/query.mjs --decision DEC-017
node docs/product-registry/scripts/query.mjs --gap GAP-059

# Search across everything
node docs/product-registry/scripts/query.mjs --search "task detail"

# Filter
node docs/product-registry/scripts/query.mjs --missing prototype
node docs/product-registry/scripts/query.mjs --action REUSE
node docs/product-registry/scripts/query.mjs --unverified
node docs/product-registry/scripts/query.mjs --gaps P0 --open

# Counts and baseline
node docs/product-registry/scripts/query.mjs --stats

# Machine-readable output (add --json to any query)
node docs/product-registry/scripts/query.mjs --module board --json
```

Queries are scoped: an agent working on one module should only query that module plus relevant capabilities/interactions, not read the whole registry.

### Maintain

```bash
# 1. Check registry validity (schema, IDs, refs, evidence, enums, Markdown drift)
node docs/product-registry/scripts/validate.mjs

# 2. Check staleness against HEAD / origin/develop / worktree fingerprints
node docs/product-registry/scripts/check-stale.mjs
node docs/product-registry/scripts/check-stale.mjs --json

# 3. After editing canonical JSON, regenerate Markdown (deterministic)
node docs/product-registry/scripts/generate.mjs
# Confirm generated files are in sync without writing:
node docs/product-registry/scripts/generate.mjs --check
```

Never hand-edit generated tables in `PRODUCT_MAP.md`, `SCREEN_REGISTRY.md`, `FEATURE_REGISTRY.md`, `INTERACTION_REGISTRY.md`, `DESIGN_DECISIONS.md`, `IMPLEMENTATION_MATRIX.md`, `GAP_BACKLOG.md`. Edit `data/*.json`, then `generate.mjs`, then `validate.mjs`.

## 5. Status taxonomy (independent axes)

| Axis | Values |
|---|---|
| Implementation status | `IMPLEMENTED`, `PARTIAL`, `VISUAL_ONLY`, `NOT_IMPLEMENTED`, `SPEC_ONLY`, `UNKNOWN`, `NOT_APPLICABLE` |
| Data binding | `STATIC`, `FIXTURE`, `LOCAL_STATE`, `COMPOSED`, `API_CONNECTED`, `REALTIME_CONNECTED`, `UNKNOWN`, `NOT_APPLICABLE` |
| Verification | `SOURCE_VERIFIED`, `RUNTIME_VERIFIED`, `TEST_VERIFIED`, `NOT_VERIFIED`, `STALE`, `FAILED` |
| Design | `APPROVED`, `PROPOSED`, `REJECTED`, `SUPERSEDED`, `NEEDS_REVIEW`, `UNKNOWN` |
| Next action | `PRESERVE`, `REUSE`, `RESTORE`, `CONNECT`, `MERGE`, `EXTEND`, `ALIGN`, `NEW`, `DEFER`, `INVESTIGATE` |
| Gap lifecycle | `OPEN`, `PARTIALLY_RESOLVED`, `RESOLVED`, `DUPLICATE`, `INVALIDATED`, `DEFERRED`, `NEEDS_REVERIFICATION` |

Rules enforced by `validate.mjs`:
- Each **surface** has its own status; never a single global `IMPLEMENTED` for backend/frontend/gallery/prototype.
- `IMPLEMENTED` requires evidence (file path at ref, test, runtime observation or screenshot).
- `NOT_IMPLEMENTED` requires checked scope evidence; if missing use `UNKNOWN`. Do not treat `NOT_VERIFIED` as `NOT_IMPLEMENTED`.
- `APPROVED` requires approval evidence (a linked approved decision or explicit approval file).
- `nextAction: NEW` requires proven duplicate check across production, prototype and gallery.
- `RESOLVED` gap requires verification evidence (test/runtime/source).
- Evidence paths must exist on the stated ref (`worktree` or `origin/develop`).

## 6. Agent rules summary (full rules: `.agents/rules/product-registry.md`)

**Before UI/prototype/feature planning/frontend migration work:**
1. Read this README.
2. Run `node docs/product-registry/scripts/check-stale.mjs`.
3. Query the relevant module/capability/screen.
4. Read only needed evidence; confirm what already exists before assuming missing.
5. Check reusable implementations and decide next action.
6. Report what exists and what is truly missing.

**Before proposing a new screen or capability:**
- Check production frontend, prototype (`#product`), gallery, wireframes, design decisions and related capabilities/interactions.
- Explain why existing implementations cannot satisfy the requirement.
- Prefer `REUSE`/`EXTEND`/`MERGE`/`ALIGN` over `NEW`.

**After changing source or docs:**
1. Update canonical JSON records and evidence.
2. Update gap lifecycle (never close a gap just because a file/component exists).
3. Run `generate.mjs`, then `validate.mjs`, then `check-stale.mjs`.
4. Report anything still not `RUNTIME_VERIFIED`/`TEST_VERIFIED`.

Do not re-run a full audit for a few changed files. Use `check-stale.mjs` affected list and `query.mjs --module/--screen`.

## 7. Known limitations

- No new runtime tests, browser matrix, screenshots, backend/DB or production API calls were ran for this registry. Evidence is source inspection from `origin/develop` and the worktree plus reused local prototype evidence from `2026-12-22` (`docs/component-gallery/audit/evidence/`). Findings marked `RUNTIME_VERIFIED`/`TEST_VERIFIED` are only as good as that reused evidence and their fingerprints.
- Prototype `RUNTIME_VERIFIED` means local Chromium fixture checks only, not server auth/permissions/realtime/T-085.
- Source files changed after baseline are reported by `check-stale.mjs`; statuses are not auto-updated.
- `UNKNOWN`/`NOT_VERIFIED` counts and detailed coverage per axis are in [VERIFICATION_REPORT.md](VERIFICATION_REPORT.md).
