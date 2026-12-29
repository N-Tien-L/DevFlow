## Why

The prototype has a page "Sprint" that shows one sprint by day. Production has no such page: the switch "Lịch tháng | Sprint" in the calendar leads to sprint planning, which shows no days.

## What Changes

- Add the page `/boards/:boardId/sprint`, its entry in the sidebar group "Kế hoạch" and its breadcrumb. The switch in the calendar leads to it.
- Show one sprint by day: name, dates, goal, completed tasks, a range of 7, 15 or 30 days, a status filter, and one row per task with a bar in the colour of its status.
- Open the active sprint, or else the next planned one, and let the user choose another sprint of the board.
- Edit the dates of a task in its row, with the same version check as in the timeline.

Differences from the prototype: it knows one sprint, has no sprint dates or goal, and stores days without a time. Production shows the real sprint and keeps the time of each date.

## Capabilities

### Modified Capabilities

- `workspace-interface`: introduced by the unarchived change `devflow-redesign-c`. This change adds one requirement and removes none.

## Impact

Frontend only: one page, its components and its texts. It uses the existing requests for the board, its sprints and the schedule of a task. No API, migration or dependency changes. Reverting the commit removes the page and restores the old link.

Author: Tien Lam (@tienlam15)
