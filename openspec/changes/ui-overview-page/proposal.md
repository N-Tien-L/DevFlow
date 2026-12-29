## Why

The approved prototype opens a board with an overview ("Tổng quan"). Production has no such page, so people collect their own work, the sprint and failed CI from four different screens.

## What Changes

- Add the route `/boards/:boardId/overview` and the first sidebar entry of the group "Công việc". Sign-in still leads to the Kanban board.
- Show the open tasks of the signed-in person, the progress of the active sprint, the tasks per person, the latest activity and a red bar for failed CI.
- Offer the views "Lập trình viên" and "Trưởng nhóm" of the prototype. Both use the same data and change no permission.

**Not included**, because no backend exists: "Chờ tôi review", pins, "Tuỳ chỉnh" and CI ownership.

## Capabilities

### New Capabilities

- `board-overview`: one page that summarises a board for a member.

## Impact

Frontend only. The page reads existing endpoints: board, backlog, sprints, activity, members and Git summaries. All task numbers come from the backlog and the sprints, which together hold every task that is not archived, so the cards cannot contradict each other. `GET /tasks/me`, `/progress` and `/reports/workload` are not called: the first cannot be limited to one board, and the other two would repeat numbers from a second point in time and contain no finished tasks per person.
