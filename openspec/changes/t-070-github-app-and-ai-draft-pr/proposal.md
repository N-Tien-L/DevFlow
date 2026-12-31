# Proposal

## Why

Workspace owners and admins currently connect repositories by copying a per-repository webhook URL and secret into GitHub. GitHub App onboarding can replace those manual steps for new or upgraded connections and let eligible users review an AI-generated patch before requesting a draft pull request.

## What Changes

- Resume verified manual delivery during GitHub permission removal with a persistent warning. Limit each preview to 10 files, 100 KB of diff and 15 minutes. Delete the patch at expiry and retain only minimal publish outcome metadata for 30 days.

- Protect consent screens against framing, keep private diffs out of caches and logs, and serialize cancellation with publication. Keep publication metadata free of task references. Track outstanding GitHub permissions during rollback.
- Add owner/admin installation, callback verification, and repository selection in the workspace repository settings. Require GitHub repository administration rights to map selected repositories to boards and support an explicit upgrade of an existing connection.
- Accept signed GitHub App deliveries through a dedicated production HTTPS endpoint. Use the established Git and CI ingestion pipeline for authorized repository deliveries and track installation access changes.
- Add a default-off AI draft PR setting per App-backed repository. A workspace member with GitHub write access can explicitly request a preview for a linked failed CI attempt, review the exact diff and target, and separately confirm creation of a GitHub draft PR.
- Preserve the manual option and existing links, health history, Git/CI behavior, and suggested-fix and checklist flows.

English translation of the acceptance criteria from [T-070](https://trello.com/c/wcpUPq1o/80-t-070-implement-github-app-installation-flow-phase-2-opt-in-ai-draft-pr-preview).

> Users can install the GitHub App and successfully complete the installation callback.
>
> GitHub webhooks are authenticated and processed through production HTTPS configuration.
>
> Draft PR creation runs only when a user actively opts in.
>
> A diff is shown for human review and confirmation before the draft PR is created.

## Capabilities

### New Capabilities

- `ai-draft-pull-requests` adds repository opt-in, a task-scoped immutable diff preview, explicit confirmation, and recoverable draft-only publishing.

### Modified Capabilities

- `github-repository-onboarding` adds GitHub App installation, scoped repository selection, connection upgrade, signed ingestion, and lifecycle status alongside manual onboarding.

## Impact

- Git & CI (Xuan Le, module owner) owns installation authorization, bindings, ingress, GitHub writes, operational status, and the publish record. Tien Lam is the T-070 ticket owner.
- AI (Tien Lam) owns structured remediation generation. Frontend work for this ticket (Tien Lam, with Git & CI ownership review) covers repository settings and the task's AI fix panel.
- Board (Xuan Le) and Auth (Tien Lam) supply existing task, role, and workspace lifecycle checks. The deployment order is the current refresh-token baseline, then T-072 MFA and active sessions, then T-070 Git & CI migrations.
- Out of scope are MFA/session implementation, GitHub sign-in changes, non-GitHub providers, automatic fixes, editing or merging PRs, and adding publishing actions to chat or MCP.
