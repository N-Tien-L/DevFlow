# board-timeline-calendar-and-wip Specification

## Purpose

Adds task start/due date scheduling, soft per-column Work-in-Progress (WIP) limits with visual overload warnings, and synchronized Timeline (Gantt) and Calendar views on DevFlow boards.

## Requirements

### Requirement: Tasks support optional start dates validated against due dates
Tasks SHALL store an optional `startDate` (`TIMESTAMPTZ NULL`) exposed on task responses and editable via task create/update endpoints and `PATCH /api/v1/tasks/{taskId}/schedule` (requiring `If-Match`). When both `startDate` and `dueDate` are present, `startDate` SHALL be on or before `dueDate` with years in `1..9999`, and mutations SHALL emit STOMP `CARD_UPDATED` frames.

#### Scenario: Updating task schedule persists start and due dates with ETag concurrency
- **WHEN** a board member creates or patches a task with `startDate` earlier than or equal to `dueDate` and a matching `If-Match` header
- **THEN** the API persists both timestamps, increments task version, broadcasts `CARD_UPDATED`, and returns the updated task

#### Scenario: Inverted date range, out-of-range year, missing ETag, or foreign task is rejected
- **WHEN** a caller submits `startDate > dueDate`, a year outside `1..9999`, omits or mismatches `If-Match` on schedule PATCH, targets an archived board/task, or accesses a foreign workspace
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`400`, `428`, `412`, `409`, or generic `404`) and leaves the task unchanged

### Requirement: Columns support configurable soft WIP limits with visual overload warnings
Board members SHALL configure an optional `wipLimit` (`1..500`, or `null` to clear) per column via column create and `PATCH /api/v1/columns/{columnId}`. When active tasks in a column exceed `wipLimit`, Kanban and Timeline headers SHALL display an accessible visual overload warning while existing Kanban drag-and-drop, creation, and move workflows SHALL remain fully usable.

#### Scenario: Configuring and clearing a column WIP limit updates live Kanban warnings
- **WHEN** a member sets `wipLimit: 2` on `In Progress`, moves a 3rd active task into that column, and later clears `wipLimit` to `null`
- **THEN** the column allows the 3rd task, renders an accessible WIP overload warning (`3/2`), broadcasts `COLUMN_UPDATED`, and removes the warning once cleared

#### Scenario: Invalid WIP limit, archived board, or foreign column is rejected
- **WHEN** a caller submits `wipLimit: 0`, `-1`, `501`, a non-integer JSON value, targets an archived board, or accesses a foreign workspace column
- **THEN** the API returns safe RFC 7807 `ProblemDetail` (`400`, `409`, or generic `404`) without mutating the column

### Requirement: Board schedule API queries scheduled tasks within a bounded date window
Board members SHALL query `GET /api/v1/boards/{boardId}/schedule?from=YYYY-MM-DD&to=YYYY-MM-DD` (max 366-day range) to retrieve active tasks overlapping `[from, to]`, unscheduled active task count, column WIP metadata, and dependency links (`blockedByTaskIds`). The endpoint SHALL verify workspace membership before opening a bounded read-only transaction and enforce analytics rate limits.

#### Scenario: Querying schedule returns overlapping tasks and column WIP counts
- **WHEN** a member requests a 31-day board schedule window containing tasks with both dates, single-date tasks, and unscheduled tasks
- **THEN** the API returns all active tasks whose `[startDate, dueDate]` span overlaps `[from, to]`, reports `unscheduledCount`, and includes per-column `wipLimit` and `activeTaskCount`

#### Scenario: Invalid range, oversized span, foreign board, or rate limit is rejected
- **WHEN** a caller requests `from > to`, a span exceeding 366 days, malformed ISO dates, a foreign board, or exceeds the rate budget
- **THEN** the API returns `400`, generic `404`, or `429` with `Retry-After` and safe `ProblemDetail`

### Requirement: Timeline (Gantt) and Calendar views render synchronized scheduled tasks
`BoardViewSwitcher` SHALL support `kanban`, `list`, `timeline`, and `calendar` modes sharing active board filters and live STOMP updates. `BoardTimelineView` SHALL render task bars by start/due span with zoom controls, while `BoardCalendarView` SHALL render tasks by date across navigable month/week periods; clicking any scheduled task SHALL open `TaskDetailModal` cleanly.

#### Scenario: Switching between Timeline and Calendar reflects dates, filters, and live updates
- **WHEN** a member switches to Timeline view to inspect multi-day bars, switches to Calendar view to navigate months, and edits a task's dates in `TaskDetailModal`
- **THEN** both views update accurately according to active filters and STOMP updates without disrupting Kanban state

#### Scenario: Unscheduled tasks and schedule load errors render clear Vietnamese feedback
- **WHEN** tasks have no dates or the schedule request fails with a server/rate-limit error
- **THEN** Timeline and Calendar views surface unscheduled-task counts cleanly and show a localized Vietnamese error banner with retry controls without crashing
