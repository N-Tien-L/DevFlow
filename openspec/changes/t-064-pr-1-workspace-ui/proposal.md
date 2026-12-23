# Proposal

## Why

PR #121 landed shared foundations on develop at 56f6f647. Workspace administration still spans separate production pages. Bring the reviewed Batch 2 settings and audit hierarchy into those routes and make the other tools reachable on small screens without introducing a second source of workspace state.

Historical acceptance from [T-064](https://trello.com/c/SV1gebF6/91-t-064-build-workspace-settings-security-audit-log-viewer-export-ui), quoted from its archived proposal. This migration does not reopen the ticket.

> Owner/admin đổi tên workspace, đặt board mặc định và xoá workspace (có xác nhận + kiểm tra quyền) thành công.
>
> Audit log viewer phân trang và lọc theo actor/action/khoảng ngày, hiển thị đúng dữ liệu và giữ filter trên URL.
>
> Export CSV/JSON trả file đúng tập dữ liệu đang lọc và escape đúng ký tự nguy hiểm.
>
> User không có quyền admin nhận 403 khi xem audit log hoặc sửa cài đặt workspace.

The shipped workspace-settings-and-audit-log spec resolves the first criterion more narrowly. Only OWNER may delete.

## What Changes

- Use the existing responsive shell and a consistent current-section indicator, workspace context and recovery actions across settings, audit, repository and chat webhook screens.
- Apply the proposed visual treatment to personal notification preferences in their current account location. Preserve digest preview and personal scope.
- Retain production data access and permissions. The owner approved this migration scope before implementation. Prototype approval only covers fixtures.

## Capabilities

### New Capabilities

- `workspace-administration-navigation` — navigation, focus, context isolation and visible operation outcomes across administrative surfaces.

### Modified Capabilities

None. The UI scenarios exercise existing contracts, including the account subset of CAP-NOTIF-002. Existing workspace-settings-and-audit-log, github-repository-onboarding and chat-webhook-alerts contracts remain binding.

## Impact

React frontend only. Tien Lam owns auth and notification contracts. Xuan Le owns board and gitci contracts. No API, backend, event, permission, dependency or database change. Exclude board views, report colors, inbox, member management, global search, new providers, new routes and prototype data adapters.
