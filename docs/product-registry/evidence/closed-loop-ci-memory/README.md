# CAP-GITCI-005: how a CI failure was solved

Source review of 2026-12-29 on `feature/T-085-ci-memory`. The files are not on `develop` yet, so the record points here. After
the merge, replace this reference with `develop` references to the files below.

| Part | File |
|---|---|
| Routes | `backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureResolutionController.java` |
| Rules and storage | `backend/gitci-impl/src/main/java/io/devflow/gitci/internal/CiFailureResolutionStore.java` |
| Card on the page and in the task dialog | `frontend/src/components/ciAnalysis/CiResolutionCard.tsx` |
| List of waiting texts | `frontend/src/components/ciAnalysis/CiWaitingResolutionsCard.tsx` |
| Behaviour | `openspec/changes/archive/2026-12-31-closed-loop-ci-memory/specs/ci-resolution-memory/spec.md` |
| Tests | `backend/app/src/test/java/io/devflow/gitci/internal/CiFailureResolutionIntegrationTest.java`, `backend/service-gitci/src/test/java/io/devflow/split/GitCiSplitHttpIntegrationTest.java`, `frontend/src/components/ciAnalysis/CiResolutionCard.test.tsx` |
