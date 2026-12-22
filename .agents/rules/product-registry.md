# Product Registry — agent rules

The DevFlow Product Registry at `docs/product-registry/` is the canonical Source of Truth for what screens, capabilities, interactions, design decisions and gaps exist, where they exist, and how well they are verified. Machine-readable JSON under `docs/product-registry/data/` is authoritative; generated Markdown tables come from `scripts/generate.mjs`.

Use these rules for any work touching UI, prototype, feature planning, frontend migration, design review or gap triage. Work inline by default; keep the session local; do not dispatch workers unless approved per AGENTS.md.

## Before starting (any UI / prototype / feature / migration task)

1. **Read** `docs/product-registry/README.md` (short).
2. **Check freshness**:
   ```bash
   node docs/product-registry/scripts/check-stale.mjs
   ```
   If it reports `NEEDS_REVERIFICATION`, review the affected list for your scope. Do not assume whole registry is stale.
3. **Query the relevant module/capability/screen** — do not read the entire registry:
   ```bash
   node docs/product-registry/scripts/query.mjs --module <module>
   node docs/product-registry/scripts/query.mjs --screen <SCR-ID>
   node docs/product-registry/scripts/query.mjs --capability <CAP-ID>
   node docs/product-registry/scripts/query.mjs --interaction <INT-ID>
   node docs/product-registry/scripts/query.mjs --search "<term>"
   node docs/product-registry/scripts/query.mjs --gaps P0
   node docs/product-registry/scripts/query.mjs --json   # add --json to any query for machine-readable output
   ```
4. **Read only the needed evidence** (source refs, tests, audit evidence) named by the query result.
5. **Check reusable implementations** across all surfaces: production frontend (`origin/develop:frontend/src/`), backend, frontend demo, prototype (`#product`), gallery, wireframes, design decisions. Do not judge something missing from one surface.
6. **Choose the next action** from the taxonomy (`PRESERVE|REUSE|RESTORE|CONNECT|MERGE|EXTEND|ALIGN|NEW|DEFER|INVESTIGATE`) and report what already exists vs what is truly missing.

## Before proposing a new screen or capability (`NEW`)

Check and record:
- production frontend routes/pages/components and API client,
- product prototype routes/pages/overlays,
- component gallery variants,
- wireframes and historical design alternatives,
- relevant design decisions (`DESIGN_DECISIONS.md`) and approvals,
- related capabilities and interactions (status per surface and missing states).

Only use `NEW` when:
- all relevant sources were checked and no existing implementation/design can satisfy the requirement, and
- a real product requirement exists (not just a nice-to-have), and
- you can explain why existing implementations cannot be reused/extended.

Prefer `REUSE`, `EXTEND`, `MERGE`, `ALIGN`, `CONNECT` over `NEW` when production/gallery/prototype partially covers it. Never create a duplicate implementation because two routers or two libraries differ; record the duplication and propose alignment.

## Status discipline

- Use independent per-surface status (backend / productionFrontend / frontendDemo / gallery / prototype): `IMPLEMENTED`, `PARTIAL`, `VISUAL_ONLY`, `NOT_IMPLEMENTED`, `SPEC_ONLY`, `UNKNOWN`, `NOT_APPLICABLE`.
- Data binding: `STATIC`, `FIXTURE`, `LOCAL_STATE`, `COMPOSED`, `API_CONNECTED`, `REALTIME_CONNECTED`, `UNKNOWN`, `NOT_APPLICABLE`.
- Verification: `SOURCE_VERIFIED`, `RUNTIME_VERIFIED`, `TEST_VERIFIED`, `NOT_VERIFIED`, `STALE`, `FAILED`.
- Design: `APPROVED`, `PROPOSED`, `REJECTED`, `SUPERSEDED`, `NEEDS_REVIEW`, `UNKNOWN`.
- `IMPLEMENTED` requires evidence. `NOT_IMPLEMENTED` requires evidence of checked scope; if not found/checked use `UNKNOWN`. Never treat `NOT_VERIFIED` as `NOT_IMPLEMENTED`.
- Prototype mock interactions are `LOCAL_STATE`/`PARTIAL`, not production parity. Prototype evidence is review-only.
- `APPROVED` design requires approval evidence; do not infer approval.
- Mark `DESIGN_DRIFT` and add/update gap when implementation differs from an approved decision. Do not fix UI drift unless the task is explicitly to implement/fix.

## After changing anything (source, prototype, tests, design docs)

1. Update canonical JSON records in `docs/product-registry/data/` for affected screens/capabilities/interactions/decisions/gaps:
   - change per-surface status/dataBinding/verification,
   - add evidence (git ref + path + symbol/line/test/runtime/screenshot/OpenSpec scenario) and update `lastVerifiedAt`/`sourceRevision`,
   - update implemented/missing states, known limitations and `nextAction`.
2. Update gap lifecycle:
   - `OPEN`, `PARTIALLY_RESOLVED`, `RESOLVED`, `DUPLICATE`, `INVALIDATED`, `DEFERRED`, `NEEDS_REVERIFICATION`.
   - Never close a gap (`RESOLVED`) only because a file/component was created; require verification evidence.
   - If an old finding is wrong because the capability exists elsewhere, use `INVALIDATED` with evidence (do not delete history).
   - If several gaps share a root cause, link them to the root gap.
   - Keep T-085 restricted demo (`GAP-058`) separate from full-product gaps.
3. Regenerate and validate:
   ```bash
   node docs/product-registry/scripts/generate.mjs
   node docs/product-registry/scripts/validate.mjs
   node docs/product-registry/scripts/check-stale.mjs
   ```
4. Report items still `UNKNOWN`, `NOT_VERIFIED`, `SOURCE_VERIFIED` (source-only) or `STALE`. Do not claim PASS from guesswork; report evidence only.

## Token efficiency

- Do not read the whole registry or all generated Markdown for a small module task: use `query.mjs` filters and `--json`/`--full` only when needed.
- Do not re-run a full audit when only a few files changed; use `check-stale.mjs` affected list and targeted evidence verification.
- Do not create duplicate screenshots or long audit prose just to restate the registry.
- Do not store credentials, tokens, secrets, PII or real data in registry files or evidence.

## Scope boundaries

- Registry edits are allowed in `docs/product-registry/**`, `.agents/rules/product-registry.md`, `AGENTS.md` (usage section only), `docs/component-gallery/README.md` (link only), and `docs/component-gallery/PROTOTYPE_REGISTRY.md` (transition status/link only).
- Do not modify product UI, prototype source, backend, OpenSpec or database as part of registry maintenance. Historical docs must not be deleted/overwritten.
- These scripts use Node.js built-ins only; do not add dependencies for registry work.
