# DevFlow Vertical-Slice Agent Workflow

Standard workflow for scoping, briefing, and deterministically verifying bounded coding-agent slices on DevFlow. Keep private model routing and spend limits in local operator policy (`DISPATCH.md` / `policy.json`), never in shared repository files.

## 1. Slice Sizing Criteria (Goldilocks Vertical Slice)
- **Micro (`<= 3` files, `< 100` lines diff):** Handle inline without dispatching a worker.
- **Standard vertical slice:** **`4–8` logic files** (Controller/Service/Repo/Core Test, excluding thin `< 25`-line DTO/record/exception files) within a **single `-impl` module** or frontend feature folder.
- **Invariant atomicity:** Slice vertically by end-to-end behavior (test + implementation), never horizontally by technical layer. Keep anything sharing one `@Transactional` boundary, advisory lock hierarchy, or multi-module rollback inside a single slice.
- **Closed contracts:** Freeze `*-api`, `DevFlowEvent`, Flyway schema, and RFC 7807 `ProblemDetail` error codes before dispatching. Never expect a worker to guess contracts or edit outside its write scope.
- **Risk boundary:** Security-critical, auth core, distributed locking, Flyway migrations, and multi-module rollback slices remain on high-assurance lanes with independent cross-family review.

## 2. Five-Step Orchestrator Loop
1. **Generate Symbol Map (`scripts/agents/gen_symbol_map.py`):**
   ```bash
   python3 scripts/agents/gen_symbol_map.py \
     backend/auth-api/src/main backend/auth-impl/src/main --lang java \
     --out /tmp/symbol-map.md
   ```
   Embed only the relevant anchor files (~2–6 KB) plus relevant read-only Flyway migration SQL paths into the brief.
2. **Author & Lock Frozen Acceptance Tests (anti-reward-hacking):**
   Write a focused acceptance test file covering positive, negative (`403`/`400`), and boundary paths in `Given / When / Then` form, confirm it compiles and fails (`RED`) for the missing behavior, commit it on the base commit, and lock its SHA-256 hash:
   ```bash
   python3 scripts/agents/verify_slice.py --repo . \
     --lock-frozen backend/<mod>-impl/src/test/java/.../FrozenAcceptanceTest.java \
     --manifest /tmp/frozen-slice.json
   ```
3. **Dispatch with a 3-Tier Self-Contained Brief:**
   - **Tier 1 (Scope & Guardrails):** Single objective, explicit out-of-scope list, commit SHA + baseline test count, allowed write globs, forbidden read/write paths, and approved limits.
   - **Tier 2 (Anchored Context):** Frozen Acceptance Test path (read-only, DO NOT MODIFY), compact Symbol Map, frozen API/event/RFC 7807 contracts, nearest sample test.
   - **Tier 3 (Acceptance & Stop Gate):** `Given / When / Then` AC list, minimum new test delta (`baseline + N_new`), fast targeted test command + final full module verification command, stop-on-eligible-green, and 6-field Return Packet (< 250 words).
4. **Verify Deterministically (`scripts/agents/verify_slice.py`):**
   Create one `slice-<id>.json` per worker (`slice_id`, `repo`, `allow_globs`, `manifest`, `run_cmd`, `cmd_cwd`, `junit_dir`, `baseline_tests`, `min_new_tests`) to eliminate cross-worker parameter mixups, then run:
   ```bash
   python3 scripts/agents/verify_slice.py --slice-config /tmp/slice-<id>.json
   ```
   The gate fails automatically on scope violations, modified Frozen Tests, added `@Disabled`/`@Ignore`/stubs, removed assertions in existing tests, or false-green test counts (`executed < baseline + min_new_tests`).
5. **Independent Review & Anti-Slop Checklist (before PR):**
   Run an independent read-only review checking security, module boundaries, regressions, and 5 anti-slop rules:
   - No narrating/obvious comments (keep only "why" comments for invariants/locks/edge cases).
   - No single-use empty wrappers or premature abstractions.
   - No silent `catch (Exception)` swallowing errors or bypassing RFC 7807 `ProblemDetail`.
   - No unrelated formatting/import churn outside slice scope.
   - No dead code, stubs, `@Disabled`, or unused helpers.

## 3. Worktree Preflight, Material Checklist & Test Tiers
- **Sequential slices on one ticket:** Reuse `--worktree current` to preserve `node_modules`, `.gradle`, and clean linear commits (`limits.gradle = 1`).
- **Parallel disjoint lanes (`--worktree new-child`):** Commit Frozen Tests first, ensure `frontend/node_modules` is installed for frontend lanes, and keep briefs 100% self-contained (never rely on gitignored local notes).
- **Pre-dispatch 6-item Material Checklist:** (1) Java 21 `JAVA_HOME` / Node + `node_modules`; (2) Clean worktree + green baseline test count; (3) Symbol Map + read-only Flyway SQL + OpenSpec target section; (4) Committed Frozen Test + nearest sample test + mock contract; (5) Explicit `allow_globs` + forbidden paths; (6) No competing Gradle run.
- **Test & Docker Ownership:**
  - *Worker slice:* Unit + isolated H2/MockMvc/Vitest tests (no `.env`, no Docker Compose stack).
  - *PG-specific locks/SQL:* Lightweight Testcontainers PostgreSQL (ephemeral random port).
  - *Full Docker Compose + `./scripts/smoke/smoke-test.sh`:* Run once at ticket completion on the main integration worktree (`limits.dockerStacks = 1`), never by individual slice workers.
