# Registry Changelog

Manual history of the DevFlow Product Registry. Canonical data lives in `data/*.json`; this file records registry engineering sessions.

## 2026-12-22 — Initial Product Registry (inventory + registry engineering + documentation only)

### Baseline
- Branch `feature/devflow-ui-prototype` at HEAD `a20a597715ab81f264e39ea872e0e7e6154540de` plus captured uncommitted worktree changes; `origin/develop` at `91d6d5c1f8c4d4921d3f214111c8d407b7891747`, merge base `8aa42ec131441d523938eb2a4f9f22d2f7924eb0` (`1 ahead, 25 behind`).
- Fingerprints captured for 61 non-binary worktree snapshot files (modified + untracked source, tests and audit evidence). 7 previously recorded batch-1.5 source hashes differed from current worktree and were refreshed into the baseline fingerprint list.

### Added
- Canonical JSON data: `docs/product-registry/data/metadata.json`, `screens.json`, `capabilities.json`, `interactions.json`, `decisions.json`, `gaps.json`.
- JSON schemas under `docs/product-registry/schemas/`.
- Node.js built-in scripts: `lib.mjs`, `validate.mjs`, `generate.mjs` (with `--check`), `query.mjs`, `check-stale.mjs`.
- Generated Markdown: `PRODUCT_MAP.md`, `SCREEN_REGISTRY.md`, `FEATURE_REGISTRY.md`, `INTERACTION_REGISTRY.md`, `DESIGN_DECISIONS.md`, `IMPLEMENTATION_MATRIX.md`, `GAP_BACKLOG.md`.
- Hand-written docs: `README.md`, `CHANGELOG.md`, `VERIFICATION_REPORT.md`.
- Project rule `.agents/rules/product-registry.md` and short AGENTS.md section (usage guidance for agents).
- Links added to `docs/component-gallery/README.md` and transition status added to `docs/component-gallery/PROTOTYPE_REGISTRY.md` (history preserved; no historical file deleted/overwritten).

### Counts
- 47 logical screens; 73 capabilities; 81 interactions; 23 design decisions; 60 gap records (58 existing GAP-001..GAP-058 + 2 registry-discovered GAP-059/GAP-060, with GAP-058 T-085 restricted demo kept separate).
- 21 production routes + wildcard mapped; 26 prototype routes/states mapped; 4 frontend demo route behaviors mapped; gallery/design-review/wireframes explicitly excluded as non-product surfaces.

### Registry-discovered gaps / drift
- `GAP-059` (P1, OPEN) + `DEC-017`: auth illustration responsive behavior drift (`AuthLayout` mobile `h-28` strip + `md` split vs prototype hidden below `55rem`).
- `GAP-060` (P1, OPEN) + `DEC-023`: prototype task title `maxLength=160` and comment `1500` vs production `255`/`5000`.
- `DEC-018`: status/chart CSS token parity between `DESIGN_SYSTEM.md`/gallery and production `index.css` needs review.

### Validation
- `node docs/product-registry/scripts/validate.mjs` → ok, 0 errors, 0 warnings.
- `generate.mjs` deterministic (second run `changed: 0`).
- `check-stale.mjs` → `IN_SYNC` against captured baseline; probe with temporary new source file detected as `NEEDS_REVERIFICATION`, then restored to `IN_SYNC`.
- No product UI, prototype source, backend, OpenSpec or database was modified.
