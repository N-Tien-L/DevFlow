# Contributing to DevFlow

Start from the remote integration branch. Replace the example branch name with your own.

```bash
git fetch origin
git switch -c docs/update-runbook origin/develop
```

Use `feature/T-<id>-<slug>` or `fix/T-<id>-<slug>` for tickets and `docs/<slug>` or `chore/<slug>` for maintenance.
For behavior changes, review the proposal, delta specs, design and tasks in [OpenSpec](openspec/changes/) with the owner before implementation. Add a regression test for a fix.

Use Conventional Commits with an imperative summary, for example `fix(board): preserve filters after refresh`.
See the [Git workflow](.agents/rules/git-workflow.md) and [module boundaries](.agents/rules/module-boundaries.md).

## Before opening a pull request

Use JDK 21, Docker and Node.js 22. Run from the repository root.

```bash
(cd backend && ./gradlew :verifyModuleBoundaries && ./gradlew check)
(cd frontend && npm ci && npm run lint && npm test && npm run build)
npx --yes @fission-ai/openspec@2.2.0 validate --all --strict --no-interactive
```

Run `scripts/split/check.sh` separately for split-stack changes. Check the [CI workflow](.github/workflows/ci.yml) for path-specific jobs.
Keep credentials, local configuration and personal data out of commits and test output.

Target **develop** with `gh pr create --base develop`. Reserve `main` for releases.
For tracked work, title the PR `[T-XXX] <imperative summary>`. Follow the [PR template](.github/pull_request_template.md), link the ticket and record checks run, results and any gaps.
