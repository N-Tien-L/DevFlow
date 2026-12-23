# PR-0 merge verification and PR-1 source map · 2026-12-23

[PR #121](https://github.com/N-Tien-L/DevFlow/pull/121) merged into develop as 56f6f647. [PR CI](https://github.com/N-Tien-L/DevFlow/actions/runs/51228238500) and [develop CI](https://github.com/N-Tien-L/DevFlow/actions/runs/51228584010) passed. The frontend diff against e9cb0b39 contains exactly the seven paths in [local verification](results.json). SHA-256 of every merged blob matches the tested file. [Snapshot and prior drift](merge.json) also pin the PR-1 source files. No live deployment or new browser run is claimed.

DEC-013 confirms reuse of UiPrimitives and existing dialogs. DEC-018 confirms semantic badge foregrounds and theme variables. ReportCharts adoption remains open for Reports. The local OpenSpec archive is separate from the remote baseline.

## PR-1 scope at 56f6f647

| Registry | Production source under frontend/src | Contract to preserve |
| --- | --- | --- |
| CAP-SHELL-001 | App.tsx, components/layout/WorkspaceShell.tsx | RequireAuth, current routes, rail and mobile dialog |
| CAP-WORK-002 | WorkspaceSettingsPage, workspaceSettingsApi | Manager patch, nullable defaultBoardId, owner-only confirmed deletion |
| CAP-WORK-007 | WorkspaceAuditLogPage, workspaceSettingsApi | Filtered server pages, cutoff, page-free CSV/JSON exports |
| CAP-WORK-005 | RepositoryConnectionsPage, gitciApi | GET list, POST registration with repository and boardId, POST rotation, one-time secret |
| CAP-WORK-006 | WorkspaceWebhookSettingsPage, workspaceWebhookApi | maskedUrl for display, omit url on metadata-only PUT, test and delete |
| CAP-NOTIF-002 | NotificationSettingsSection, notificationApi | Personal versioned preferences and digest preview. Mute controls excluded |

The old migration plan calls the repository client repositoryApi. Use gitciApi. Board client and type changes since 91d6d5c add optional task assignee IDs. They do not alter workspace or board listing inputs. Batch 2 approval covers fixture layouts only.

## Remaining verification

The comparison from 91d6d5c covered 64 changed paths across #120 and #121. The source snapshot advances the comparison point. The path list and affected records remain in merge.json for cross-slice follow-up. Multiple-assignee workflows and unrelated records have not been re-certified. All 72 stale historical evidence entries retain their original fingerprints. No capability moves to READY. Recheck role changes, actual responses and visual states on a local stack during PR-1.
