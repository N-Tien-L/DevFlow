# DevFlow documentation

Start with the [repository overview and local setup](../README.md). Check the [changelog](../CHANGELOG.md) for release scope.

| Question | Best source |
| --- | --- |
| What should the product do? | [Product specification](PRODUCT_SPEC.md) · [Tiếng Việt](PRODUCT_SPEC_VI.md) for the baseline, [OpenSpec specs](../openspec/specs/) for capability requirements |
| How are the domains connected? | [Architecture](ARCHITECTURE.md) · [Tiếng Việt](ARCHITECTURE_VI.md). The module and event diagrams also describe the comparison monolith. |
| What runs on this branch? | [Backend modules](../backend/settings.gradle.kts), [split Compose](../compose.split.yml), [web overlay](../compose.split.web.yml) and [frontend](../frontend/README.md) define the implementation. Check these when translations or plans differ. |
| How do I operate it? | [Local split runbook](../scripts/split/README.md), [limitations](SPLIT_STACK_LIMITATIONS.md), [hosted deployment guide](DEPLOY_SPLIT.md) and [MCP setup](MCP_CLIENT_SETUP.md) |
| How do I verify it? | [QA setup](../scripts/qa/README.md), [P0 smoke scenarios in Vietnamese](e2e/P0_SMOKE_VI.md), [CI workflow](../.github/workflows/ci.yml) and [load harness](../loadtest/README.md) |

## Plans and historical evidence

- The [implementation plan](IMPLEMENTATION_PLAN.md) and [Vietnamese version](IMPLEMENTATION_PLAN_VI.md) describe the roadmap. [Archived changes](../openspec/changes/archive/) preserve decisions and can still contain open acceptance tasks.
- The [December 10 smoke report](smoke/REPORT-2026-12-10.md) and [T-050 measurements](../openspec/changes/archive/2026-12-09-t-050-enable-virtual-threads/evidence/RESULTS.md) apply to their recorded builds and environments.
- The [Product Registry](product-registry/README.md) distinguishes frontend evidence, prototypes and component reviews. Check the capture's origin before using it to describe a release.
