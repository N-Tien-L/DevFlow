## Why

The approved prototype has a page "Phân tích AI" that gathers the failed CI of a board. The app shows CI only on the cards and inside one task at a time, so nobody sees which tasks of a board fail or which failures belong together.

## What Changes

- Add the route `/boards/:boardId/ci-analysis` and the sidebar entry "Phân tích AI" between "Tự động hóa" and "Thông báo".
- List the tasks of the board that have a CI run, with tabs for failed, passed and all.
- Show the Git and CI activity and the AI suggestion of one task, with the components of the task dialog.
- Show the CI failure groups of a repository, and send a failed run to grouping where the API offers it.
- Leave out what has no backend: assignment of failures, retest, handoff, history of fixes, job stages and log lines, and the simulation controls of the prototype.

## Capabilities

### New Capabilities

- `board-ci-analysis-page`: the page that shows the CI results, the analysis and the failure groups of one board.

### Modified Capabilities

None.

## Impact

Frontend only. It uses existing endpoints and adds no dependency, API or migration. `CiFailureClustersPanel` gets two optional props; the task dialog keeps its defaults.
