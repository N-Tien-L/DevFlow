# Design

## Context

Baseline develop 56f6f647 includes PR #121. The prototype branch at bad8a644 supplies visual references in docs/product-registry/evidence/batch-2, OWNER_APPROVALS.md and docs/component-gallery/src/product. Batch 2 approved fixture settings and audit only. Match SCR-SHELL-001/002 and SCR-WORK-004 through 007 against real data. Personal preferences are the account subset of CAP-NOTIF-002.

## Goals / Non-Goals

Make context, actions and recovery predictable at 360 and 1440 px in both themes and VI/EN. Keep existing routes and page controllers. Exclude fixture imports, persona switches, external provider calls during smoke tests, and changes to delivery or membership rules.

## Decisions

1. Reuse App.tsx, RequireAuth, WorkspaceShell, its mobile dialog and PR-0 UiPrimitives. Use a shared section header and local navigation with aria-current. Keep a single navigation landmark per visible menu with distinct labels. A second router would lose deep links and duplicate workspace selection. Preserve keyboard shortcuts, skip links and existing unsaved-change guards.
2. Keep /workspaces/:workspaceId/{settings,audit-logs,repositories,webhooks} and /account. Resolve roles through boardApi in the active workspace. Key protected view state by workspace and session, abort requests and discard stale completions including blobs. Clear sensitive state on permission loss. Server checks remain authoritative even for direct URLs.
3. WorkspaceSettingsPage and WorkspaceAuditLogPage retain workspaceSettingsApi and types/audit.ts. Preserve omitted versus nullable patch fields, NFC comparison for confirmation with the original unmodified input sent to DELETE, field errors and owner-only delete. Keep AUTH/BOARD filters and cutoff stable across paging and export. Explicit refresh renews the snapshot. Preserve formula-safe server files and blob cleanup.
4. WorkspaceWebhookSettingsPage uses workspaceWebhookApi and types/webhook.ts for Slack, Discord and Teams. Keep create, metadata edit, replace URL, enable, test and confirmed delete. RepositoryConnectionsPage uses gitciApi for GitHub list, registration and rotation. Preserve previousValidUntil. Never persist secrets or include them in URLs, logs, screenshots or toasts.
5. NotificationSettingsSection stays under account. Use notificationApi and types/notification.ts for version, channels, zoneId, digestTime and preview. Map transport and parser errors to localized UI copy. Preserve invalid-field feedback and reload after conflicts or uncertain saves.

## Risks / Trade-offs

Shared shell changes can affect all signed-in pages. Test board and account entry as regressions. Reuse authenticated requests, server validation, ProblemDetail and Retry-After. Preserve existing timeouts and breaker reporting. Avoid replaying mutations after uncertain failures. No new telemetry, PII logging, metrics, DevFlowEvent, schema, table ownership or migration changes. Existing backend observability and provider resilience remain unchanged.

## Migration Plan

Review responsive states against the scoped Registry evidence before coding. Verify each route with real local data and synthetic secrets. Stub provider boundaries for failure tests. Revert the frontend PR as a unit if role isolation, navigation, exports or masking regress. No data rollback is required.

## Open Questions

Owner sign-off on PR-1 before implementation covers the proposed shell, integrations and personal preferences alongside the settings and audit layout. No production approval inferred from fixture evidence.
