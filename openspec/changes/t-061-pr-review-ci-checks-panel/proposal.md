# Proposal

## Why

Developers waiting for a review or CI need to see what is holding up a linked PR from the task detail modal. The current Git activity view provides PR lifecycle state and workflow attempts, which leave reviewer decisions and individual check runs unknown.

## What Changes

- Add an on-demand Pull Request tab to the task modal. Show linked GitHub PRs, default to the first PR using the existing activity ordering, and load review and check data for the selected PR.
- Add authenticated, workspace-and-task-scoped GitCI reads for linked PR metadata and individual PR details. Fetch review decisions and check runs from GitHub when the tab needs them.
- Render a separate state for an unlinked task, an empty review or check list, and provider data that is unavailable. Cache successful reads in memory per session, workspace and task, with a nested PR entry.
- Enable exact GitHub Actions job log links when the provider response identifies the job and its URL passes validation. Show the GitHub check page separately when direct logs are unavailable.

### Acceptance criteria

From [Trello T-061](https://trello.com/c/6Jdem5C3):

> TaskDetailModal hiển thị reviewer và trạng thái review (approved / changes requested / pending) đọc từ dữ liệu `gitci`.
>
> Danh sách check runs hiển thị đúng status/conclusion và link log mở đúng run tương ứng.
>
> Task chưa có PR hiển thị empty state rõ ràng, không phát sinh lỗi console hay request lỗi.
>
> Dữ liệu được lazy-load và cache theo task, không gọi API lặp lại khi mở/đóng modal nhiều lần.

## Capabilities

### New Capabilities

- `task-pull-request-details`: Selected PR reviewer decisions and check runs in the task modal, including access control, safe links and cache behavior.

### Modified Capabilities

None.

## Impact

- GitCI and Board backend owners are Xuan Le. Tien Lam owns the Trello ticket and its frontend delivery. GitCI owns the endpoints and GitHub adapter. Board owns task-to-workspace verification. The SPA owns the task modal and its session cache.
- GitHub.com requires an opt-in read-only GitHub App installation bound to each connected repository. The deployment provisions the App key and bindings. Provider requests use existing task-to-PR associations.
- Out of scope: provider writes, review bodies, download or proxy of log contents, external-provider log hosts, legacy commit statuses, GitHub Enterprise Server, checks whose run exists only on a fork or synthetic merge commit, and automatic GitHub App onboarding.
- **Owner decision**: approve the new installation-based integration and provision a test installation, or revise the ticket to use a different data source. Confirm the supported check/link coverage and the bounded freshness described in the design.
