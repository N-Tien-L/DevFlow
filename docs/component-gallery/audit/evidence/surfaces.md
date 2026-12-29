# Chỉ mục nguồn · frontend/src ở develop

Đồ thị tham chiếu tĩnh theo tên file/JSX, sau đó là các symbol client và nơi có tham chiếu. Có thể trùng tên type, import gián tiếp hoặc lazy. Không dùng số file hoặc số hàm để tính parity.

| File | Tham chiếu ở | Thành phần con |
|---|---|---|
| App.tsx | main.tsx | AccountPage, AuthProvider, BacklogSprintPage, BoardAutomationPage, BoardPage, BoardReportsPage, ChatPanel, EmailVerificationPage, ForgotPasswordPage, GitHubCallbackPage, GlobalSearch, I18nProvider, InvitationAcceptPage, LoginPage, MyTasksPage, PageBoundary, RegisterPage, RepositoryConnectionsPage, ResetPasswordPage, WorkspaceAuditLogPage, WorkspaceCreatePage, WorkspaceManagementPage, WorkspaceSelectionPage, WorkspaceSettingsPage, WorkspaceShell, WorkspaceWebhookSettingsPage |
| auth/AuthProvider.tsx | App.tsx, components/ChatPanel.tsx, components/account/BrowserSessionsSection.tsx, components/account/ConnectedAccounts.tsx, components/account/DeleteAccountDialog.tsx, components/account/MfaSettingsSection.tsx, components/account/NotificationSettingsSection.tsx, components/account/PersonalAccessTokenSection.tsx, components/auth/MfaChallengeForm.tsx, components/board/AiBoardDraftModal.tsx, components/board/BoardCalendarView.tsx, components/board/BoardCustomFieldsModal.tsx, components/board/BoardExportMenu.tsx, components/board/BoardInsightsPanel.tsx, components/board/BoardLabelsModal.tsx, components/board/BoardPresenceBar.tsx, components/board/BoardSettingsModal.tsx, components/board/BoardTimelineView.tsx, components/board/CiFailureClustersPanel.tsx, components/board/ColumnModal.tsx, components/board/CommentReactionsBar.tsx, components/board/CreateBoardModal.tsx, components/board/CreateTaskModal.tsx, components/board/TaskActivityHistorySection.tsx, components/board/TaskAiFixSection.tsx, components/board/TaskAttachmentsSection.tsx, components/board/TaskChecklistSection.tsx, components/board/TaskCustomFieldsSection.tsx, components/board/TaskDependenciesSection.tsx, components/board/TaskDetailModal.tsx, components/board/TaskGitActivitySection.tsx, components/board/TaskLabelPicker.tsx, components/board/TaskPullRequestPanel.tsx, components/board/TaskSummarySection.tsx, components/layout/WorkspaceShell.tsx, components/notification/NotificationBell.tsx, components/notification/NotificationMuteMenu.tsx, components/search/GlobalSearch.tsx, hooks/useNotificationSync.ts, hooks/useSignInMethods.ts, pages/AccountPage.tsx, pages/BacklogSprintPage.tsx, pages/BoardAutomationPage.tsx, pages/BoardPage.tsx, pages/BoardReportsPage.tsx, pages/EmailVerificationPage.tsx, pages/GitHubCallbackPage.tsx, pages/InvitationAcceptPage.tsx, pages/LoginPage.tsx, pages/MyTasksPage.tsx, pages/RepositoryConnectionsPage.tsx, pages/ResetPasswordPage.tsx, pages/WorkspaceAuditLogPage.tsx, pages/WorkspaceCreatePage.tsx, pages/WorkspaceManagementPage.tsx, pages/WorkspaceSelectionPage.tsx, pages/WorkspaceSettingsPage.tsx, pages/WorkspaceWebhookSettingsPage.tsx | — |
| components/ChatPanel.tsx | App.tsx | ChatInput, MessageList |
| components/account/BrowserSessionsSection.tsx | pages/AccountPage.tsx | SessionList |
| components/account/ConnectedAccounts.tsx | pages/AccountPage.tsx | — |
| components/account/DeleteAccountDialog.tsx | pages/AccountPage.tsx | — |
| components/account/MfaSettingsSection.tsx | pages/AccountPage.tsx | RecoveryCodes |
| components/account/NotificationSettingsSection.tsx | pages/AccountPage.tsx | — |
| components/account/PersonalAccessTokenSection.tsx | pages/AccountPage.tsx | — |
| components/account/RecoveryCodes.tsx | components/account/MfaSettingsSection.tsx, pages/LoginPage.tsx | — |
| components/account/SessionList.tsx | components/account/BrowserSessionsSection.tsx | — |
| components/account/SettingsPage.tsx | pages/AccountPage.tsx, pages/RepositoryConnectionsPage.tsx, pages/WorkspaceAuditLogPage.tsx, pages/WorkspaceCreatePage.tsx, pages/WorkspaceManagementPage.tsx, pages/WorkspaceSelectionPage.tsx, pages/WorkspaceSettingsPage.tsx | — |
| components/auth/AuthLayout.tsx | components/auth/MfaChallengeForm.tsx, pages/EmailVerificationPage.tsx, pages/ForgotPasswordPage.tsx, pages/GitHubCallbackPage.tsx, pages/InvitationAcceptPage.tsx, pages/LoginPage.tsx, pages/RegisterPage.tsx, pages/ResetPasswordPage.tsx | ThemeToggle |
| components/auth/FormControls.tsx | components/account/ConnectedAccounts.tsx, components/account/DeleteAccountDialog.tsx, components/account/MfaSettingsSection.tsx, components/account/NotificationSettingsSection.tsx, components/account/PersonalAccessTokenSection.tsx, components/account/RecoveryCodes.tsx, components/auth/GitHubSignIn.tsx, components/auth/MfaChallengeForm.tsx, components/auth/ResendVerification.tsx, components/auth/TurnstileField.tsx, pages/AccountPage.tsx, pages/EmailVerificationPage.tsx, pages/ForgotPasswordPage.tsx, pages/InvitationAcceptPage.tsx, pages/LoginPage.tsx, pages/RegisterPage.tsx, pages/RepositoryConnectionsPage.tsx, pages/ResetPasswordPage.tsx, pages/WorkspaceAuditLogPage.tsx, pages/WorkspaceCreatePage.tsx, pages/WorkspaceManagementPage.tsx, pages/WorkspaceSelectionPage.tsx, pages/WorkspaceSettingsPage.tsx | — |
| components/auth/GitHubSignIn.tsx | pages/LoginPage.tsx, pages/RegisterPage.tsx | — |
| components/auth/MfaChallengeForm.tsx | pages/GitHubCallbackPage.tsx, pages/LoginPage.tsx | AuthLayout |
| components/auth/PasswordChecklist.tsx | pages/RegisterPage.tsx, pages/ResetPasswordPage.tsx | — |
| components/auth/ResendVerification.tsx | pages/EmailVerificationPage.tsx, pages/LoginPage.tsx, pages/RegisterPage.tsx | — |
| components/auth/TurnstileField.tsx | pages/ForgotPasswordPage.tsx, pages/LoginPage.tsx, pages/RegisterPage.tsx | — |
| components/board/AiBoardDraftModal.tsx | pages/BoardPage.tsx | — |
| components/board/ArchivedCardsDrawer.tsx | pages/BoardPage.tsx | — |
| components/board/BoardCalendarView.tsx | pages/BoardPage.tsx | — |
| components/board/BoardColumnView.tsx | pages/BoardPage.tsx | TaskCard |
| components/board/BoardCustomFieldsModal.tsx | pages/BoardPage.tsx | — |
| components/board/BoardExportMenu.tsx | pages/BoardPage.tsx | — |
| components/board/BoardInsightsPanel.tsx | pages/BoardPage.tsx | — |
| components/board/BoardLabelsModal.tsx | pages/BoardPage.tsx | — |
| components/board/BoardListView.tsx | pages/BoardPage.tsx | BoardTaskPreview |
| components/board/BoardPresenceBar.tsx | pages/BoardPage.tsx | — |
| components/board/BoardSettingsModal.tsx | pages/BoardPage.tsx | — |
| components/board/BoardSubNav.tsx | components/layout/WorkspaceShell.tsx | — |
| components/board/BoardTaskPreview.tsx | components/board/BoardListView.tsx | TaskGitBadges |
| components/board/BoardTimelineView.tsx | pages/BoardPage.tsx | — |
| components/board/BoardViewSwitcher.tsx | pages/BoardPage.tsx | — |
| components/board/BulkActionToolbar.tsx | components/board/BoardListView.tsx, pages/BoardPage.tsx | — |
| components/board/CiFailureClustersPanel.tsx | components/board/TaskGitActivitySection.tsx | — |
| components/board/ColumnModal.tsx | pages/BoardPage.tsx | — |
| components/board/CommentReactionsBar.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/CreateBoardModal.tsx | pages/BoardPage.tsx | — |
| components/board/CreateTaskModal.tsx | pages/BoardPage.tsx | — |
| components/board/FilterPresetsBar.tsx | pages/BoardPage.tsx | — |
| components/board/KeyboardShortcutsHelpModal.tsx | pages/BoardPage.tsx | — |
| components/board/ReportCharts.tsx | pages/BoardReportsPage.tsx | — |
| components/board/TaskActivityHistorySection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskAiFixSection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskAttachmentsSection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskCard.tsx | components/board/BoardColumnView.tsx | TaskGitBadges |
| components/board/TaskChecklistSection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskCustomFieldsSection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskDependenciesSection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskDetailModal.tsx | pages/BoardPage.tsx | CommentReactionsBar, NotificationMuteMenu, TaskActivityHistorySection, TaskAiFixSection, TaskAttachmentsSection, TaskChecklistSection, TaskCustomFieldsSection, TaskDependenciesSection, TaskGitActivitySection, TaskLabelPicker, TaskPullRequestPanel, TaskSummarySection |
| components/board/TaskGitActivitySection.tsx | components/board/TaskDetailModal.tsx | CiFailureClustersPanel |
| components/board/TaskGitBadges.tsx | components/board/BoardTaskPreview.tsx, components/board/TaskCard.tsx, components/board/TaskGitActivitySection.tsx | — |
| components/board/TaskLabelPicker.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskPullRequestPanel.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/TaskSummarySection.tsx | components/board/TaskDetailModal.tsx | — |
| components/board/UndoToast.tsx | pages/BoardPage.tsx | — |
| components/chat/ChatInput.tsx | components/ChatPanel.tsx | — |
| components/chat/MarkdownRenderer.tsx | components/chat/MessageList.tsx | — |
| components/chat/MessageList.tsx | components/ChatPanel.tsx | MarkdownRenderer, TaskProposalCard |
| components/chat/TaskProposalCard.tsx | components/chat/MessageList.tsx | — |
| components/common/Icons.tsx | App.tsx, components/ChatPanel.tsx, components/account/ConnectedAccounts.tsx, components/account/DeleteAccountDialog.tsx, components/auth/AuthLayout.tsx, components/auth/FormControls.tsx, components/auth/GitHubSignIn.tsx, components/auth/PasswordChecklist.tsx, components/auth/TurnstileField.tsx, components/board/AiBoardDraftModal.tsx, components/board/BoardCalendarView.tsx, components/board/BoardColumnView.tsx, components/board/BoardCustomFieldsModal.tsx, components/board/BoardExportMenu.tsx, components/board/BoardInsightsPanel.tsx, components/board/BoardLabelsModal.tsx, components/board/BoardListView.tsx, components/board/BoardSettingsModal.tsx, components/board/BoardSubNav.tsx, components/board/BoardTaskPreview.tsx, components/board/BoardTimelineView.tsx, components/board/BoardViewSwitcher.tsx, components/board/BulkActionToolbar.tsx, components/board/ColumnModal.tsx, components/board/CreateBoardModal.tsx, components/board/CreateTaskModal.tsx, components/board/FilterPresetsBar.tsx, components/board/KeyboardShortcutsHelpModal.tsx, components/board/ReportCharts.tsx, components/board/TaskActivityHistorySection.tsx, components/board/TaskAiFixSection.tsx, components/board/TaskAttachmentsSection.tsx, components/board/TaskCard.tsx, components/board/TaskChecklistSection.tsx, components/board/TaskCustomFieldsSection.tsx, components/board/TaskDependenciesSection.tsx, components/board/TaskDetailModal.tsx, components/board/TaskGitActivitySection.tsx, components/board/TaskGitBadges.tsx, components/board/TaskLabelPicker.tsx, components/board/TaskPullRequestPanel.tsx, components/board/TaskSummarySection.tsx, components/board/UndoToast.tsx, components/chat/ChatInput.tsx, components/chat/MessageList.tsx, components/chat/TaskProposalCard.tsx, components/common/UiPrimitives.tsx, components/layout/BoardProgress.tsx, components/layout/BoardTopBar.tsx, components/layout/WorkspaceShell.tsx, components/notification/NotificationDropdown.tsx, components/notification/NotificationMuteMenu.tsx, components/search/GlobalSearch.tsx, pages/AccountPage.tsx, pages/BacklogSprintPage.tsx, pages/BoardAutomationPage.tsx, pages/BoardPage.tsx, pages/BoardReportsPage.tsx, pages/InvitationAcceptPage.tsx, pages/LoginPage.tsx, pages/MyTasksPage.tsx, pages/WorkspaceSelectionPage.tsx | — |
| components/common/PageBoundary.tsx | App.tsx | — |
| components/common/ThemeToggle.tsx | components/auth/AuthLayout.tsx, components/layout/WorkspaceShell.tsx | — |
| components/common/UiPrimitives.tsx | App.tsx, components/ChatPanel.tsx, components/account/ConnectedAccounts.tsx, components/account/DeleteAccountDialog.tsx, components/auth/FormControls.tsx, components/auth/GitHubSignIn.tsx, components/auth/ResendVerification.tsx, components/auth/TurnstileField.tsx, components/board/AiBoardDraftModal.tsx, components/board/BoardCalendarView.tsx, components/board/BoardColumnView.tsx, components/board/BoardCustomFieldsModal.tsx, components/board/BoardExportMenu.tsx, components/board/BoardInsightsPanel.tsx, components/board/BoardLabelsModal.tsx, components/board/BoardListView.tsx, components/board/BoardPresenceBar.tsx, components/board/BoardSettingsModal.tsx, components/board/BoardTaskPreview.tsx, components/board/BoardTimelineView.tsx, components/board/BulkActionToolbar.tsx, components/board/ColumnModal.tsx, components/board/CreateBoardModal.tsx, components/board/CreateTaskModal.tsx, components/board/FilterPresetsBar.tsx, components/board/ReportCharts.tsx, components/board/TaskActivityHistorySection.tsx, components/board/TaskAiFixSection.tsx, components/board/TaskAttachmentsSection.tsx, components/board/TaskCard.tsx, components/board/TaskChecklistSection.tsx, components/board/TaskCustomFieldsSection.tsx, components/board/TaskDependenciesSection.tsx, components/board/TaskDetailModal.tsx, components/board/TaskGitActivitySection.tsx, components/board/TaskGitBadges.tsx, components/board/TaskLabelPicker.tsx, components/board/TaskPullRequestPanel.tsx, components/board/TaskSummarySection.tsx, components/board/UndoToast.tsx, components/chat/TaskProposalCard.tsx, components/layout/BoardTopBar.tsx, components/layout/WorkspaceShell.tsx, components/search/GlobalSearch.tsx, pages/AccountPage.tsx, pages/BacklogSprintPage.tsx, pages/BoardAutomationPage.tsx, pages/BoardPage.tsx, pages/BoardReportsPage.tsx, pages/EmailVerificationPage.tsx, pages/GitHubCallbackPage.tsx, pages/InvitationAcceptPage.tsx, pages/MyTasksPage.tsx, pages/RepositoryConnectionsPage.tsx, pages/WorkspaceAuditLogPage.tsx, pages/WorkspaceManagementPage.tsx, pages/WorkspaceSelectionPage.tsx, pages/WorkspaceSettingsPage.tsx, pages/WorkspaceWebhookSettingsPage.tsx | — |
| components/layout/BoardProgress.tsx | pages/BoardPage.tsx | — |
| components/layout/BoardTopBar.tsx | pages/BoardPage.tsx | NotificationBell |
| components/layout/WorkspaceShell.tsx | App.tsx | BoardSubNav, GlobalSearch, ThemeToggle |
| components/notification/NotificationBell.tsx | components/layout/BoardTopBar.tsx | NotificationDropdown |
| components/notification/NotificationDropdown.tsx | components/notification/NotificationBell.tsx | NotificationItem |
| components/notification/NotificationItem.tsx | components/notification/NotificationDropdown.tsx | — |
| components/notification/NotificationMuteMenu.tsx | components/board/TaskDetailModal.tsx, pages/BoardPage.tsx | — |
| components/search/GlobalSearch.tsx | App.tsx, components/layout/WorkspaceShell.tsx | — |
| i18n/I18nProvider.tsx | App.tsx, auth/workspaceRole.ts, components/ChatPanel.tsx, components/board/AiBoardDraftModal.tsx, components/board/BoardPresenceBar.tsx, components/board/BoardSubNav.tsx, components/board/BoardViewSwitcher.tsx, components/board/CommentReactionsBar.tsx, components/board/KeyboardShortcutsHelpModal.tsx, components/board/TaskSummarySection.tsx, components/common/ThemeToggle.tsx, components/common/UiPrimitives.tsx, components/layout/BoardTopBar.tsx, components/layout/WorkspaceShell.tsx, components/search/GlobalSearch.tsx, pages/BoardPage.tsx, pages/WorkspaceAuditLogPage.tsx, pages/WorkspaceSettingsPage.tsx | I18nProvider |
| main.tsx | gốc / kiểm tra import | App |
| pages/AccountPage.tsx | App.tsx | BrowserSessionsSection, ConnectedAccounts, DeleteAccountDialog, MfaSettingsSection, NotificationSettingsSection, PersonalAccessTokenSection, SettingsPage |
| pages/BacklogSprintPage.tsx | App.tsx | — |
| pages/BoardAutomationPage.tsx | App.tsx | — |
| pages/BoardPage.tsx | App.tsx | AiBoardDraftModal, ArchivedCardsDrawer, BoardCalendarView, BoardColumnView, BoardCustomFieldsModal, BoardExportMenu, BoardInsightsPanel, BoardLabelsModal, BoardListView, BoardPresenceBar, BoardProgress, BoardSettingsModal, BoardTimelineView, BoardTopBar, BoardViewSwitcher, BulkActionToolbar, ColumnModal, CreateBoardModal, CreateTaskModal, FilterPresetsBar, KeyboardShortcutsHelpModal, NotificationMuteMenu, TaskDetailModal, UndoToast |
| pages/BoardReportsPage.tsx | App.tsx | — |
| pages/EmailVerificationPage.tsx | App.tsx | AuthLayout, ResendVerification |
| pages/ForgotPasswordPage.tsx | App.tsx | AuthLayout, TurnstileField |
| pages/GitHubCallbackPage.tsx | App.tsx | AuthLayout, MfaChallengeForm |
| pages/InvitationAcceptPage.tsx | App.tsx | AuthLayout |
| pages/LoginPage.tsx | App.tsx | AuthLayout, GitHubSignIn, MfaChallengeForm, RecoveryCodes, ResendVerification, TurnstileField |
| pages/MyTasksPage.tsx | App.tsx | — |
| pages/RegisterPage.tsx | App.tsx | AuthLayout, GitHubSignIn, PasswordChecklist, ResendVerification, TurnstileField |
| pages/RepositoryConnectionsPage.tsx | App.tsx | SettingsPage |
| pages/ResetPasswordPage.tsx | App.tsx | AuthLayout, PasswordChecklist |
| pages/WorkspaceAuditLogPage.tsx | App.tsx | SettingsPage |
| pages/WorkspaceCreatePage.tsx | App.tsx | SettingsPage |
| pages/WorkspaceManagementPage.tsx | App.tsx | SettingsPage |
| pages/WorkspaceSelectionPage.tsx | App.tsx | SettingsPage |
| pages/WorkspaceSettingsPage.tsx | App.tsx | SettingsPage |
| pages/WorkspaceWebhookSettingsPage.tsx | App.tsx | — |

| Địa chỉ | Client | Tham chiếu ngoài file |
|---|---|---|
| api/accountApi.ts:13 | deleteAccount | DeleteAccountDialog |
| api/aiApi.ts:18 | AI_REQUEST_TIMEOUT_MS | không thấy gọi ngoài file |
| api/aiApi.ts:60 | requestSuggestedFix | TaskAiFixSection |
| api/aiApi.ts:72 | requestAiChecklist | TaskAiFixSection |
| api/aiApi.ts:84 | summarizeTask | TaskSummarySection |
| api/aiApi.ts:103 | proposeBoardDraft | AiBoardDraftModal |
| api/authApi.ts:48 | isMfaChallenge | AuthProvider, GitHubCallbackPage |
| api/authApi.ts:127 | register | App, ResendVerification, InvitationAcceptPage, LoginPage, RegisterPage |
| api/authApi.ts:137 | verifyEmail | EmailVerificationPage |
| api/authApi.ts:141 | resendVerification | ResendVerification |
| api/authApi.ts:145 | forgotPassword | ForgotPasswordPage |
| api/authApi.ts:153 | resetPassword | ResetPasswordPage |
| api/authApi.ts:166 | login | App, taskPullRequestApi, AuthProvider, invitation, returnTo, routerState, ConnectedAccounts, DeleteAccountDialog, ResendVerification, TaskPullRequestPanel, EmailVerificationPage, ForgotPasswordPage, GitHubCallbackPage, InvitationAcceptPage, LoginPage, RegisterPage, ResetPasswordPage, auth |
| api/authApi.ts:172 | verifyMfaChallenge | MfaChallengeForm |
| api/authApi.ts:176 | refreshTokens | AuthProvider |
| api/authApi.ts:183 | getProviders | useGitHubProvider |
| api/authApi.ts:188 | startGitHub | GitHubSignIn |
| api/authApi.ts:193 | exchangeHandoff | GitHubCallbackPage |
| api/authApi.ts:200 | startGitHubFlow | ConnectedAccounts, DeleteAccountDialog |
| api/authApi.ts:204 | getSignInMethods | useSignInMethods |
| api/authApi.ts:209 | unlinkGitHub | ConnectedAccounts |
| api/authApi.ts:213 | listWorkspaceInvitations | WorkspaceManagementPage |
| api/authApi.ts:217 | createWorkspaceInvitation | WorkspaceManagementPage |
| api/authApi.ts:231 | revokeWorkspaceInvitation | WorkspaceManagementPage |
| api/authApi.ts:238 | updateWorkspaceMemberRole | WorkspaceManagementPage |
| api/authApi.ts:252 | removeWorkspaceMember | WorkspaceManagementPage |
| api/authApi.ts:259 | transferWorkspaceOwnership | WorkspaceManagementPage |
| api/authApi.ts:272 | listPersonalAccessTokens | PersonalAccessTokenSection |
| api/authApi.ts:276 | createPersonalAccessToken | PersonalAccessTokenSection |
| api/authApi.ts:289 | revokePersonalAccessToken | PersonalAccessTokenSection |
| api/authApi.ts:320 | getMfaSettings | AuthProvider, MfaSettingsSection |
| api/authApi.ts:324 | startMfaGitHubEnrollment | MfaSettingsSection |
| api/authApi.ts:330 | startMfaEnrollment | MfaSettingsSection |
| api/authApi.ts:355 | confirmMfaEnrollment | MfaSettingsSection |
| api/authApi.ts:359 | replaceMfaRecoveryCodes | MfaSettingsSection |
| api/authApi.ts:363 | listBrowserSessions | BrowserSessionsSection |
| api/authApi.ts:372 | revokeBrowserSession | BrowserSessionsSection |
| api/boardApi.ts:81 | listWorkspaces | GlobalSearch, useChatBoardContext, BoardAutomationPage, BoardPage, InvitationAcceptPage, MyTasksPage, RepositoryConnectionsPage, WorkspaceManagementPage, WorkspaceSelectionPage, WorkspaceSettingsPage, WorkspaceWebhookSettingsPage |
| api/boardApi.ts:86 | acceptInvitation | InvitationAcceptPage |
| api/boardApi.ts:93 | createWorkspace | WorkspaceCreatePage |
| api/boardApi.ts:100 | listBoards | useChatBoardContext, BoardPage, RepositoryConnectionsPage, WorkspaceSettingsPage |
| api/boardApi.ts:104 | createBoard | CreateBoardModal, BoardTopBar, messages, messages |
| api/boardApi.ts:142 | createBoardFromDraft | AiBoardDraftModal |
| api/boardApi.ts:176 | updateBoard | BoardSettingsModal |
| api/boardApi.ts:195 | deleteBoard | BoardSettingsModal |
| api/boardApi.ts:201 | getBoard | boardSyncCoordinator, useChatBoardContext, BacklogSprintPage, BoardAutomationPage, BoardPage, BoardReportsPage |
| api/boardApi.ts:205 | listColumns | không thấy gọi ngoài file |
| api/boardApi.ts:209 | createColumn | ColumnModal, CreateBoardModal, BoardPage |
| api/boardApi.ts:229 | updateColumn | ColumnModal, BoardPage |
| api/boardApi.ts:248 | deleteColumn | ColumnModal |
| api/boardApi.ts:254 | listTasks | boardSyncCoordinator |
| api/boardApi.ts:258 | moveTask | AiBoardDraftModal, BoardPage |
| api/boardApi.ts:272 | reorderColumn | BoardPage |
| api/boardApi.ts:279 | listArchivedCards | ArchivedCardsDrawer |
| api/boardApi.ts:283 | setTaskArchived | ArchivedCardsDrawer, TaskDetailModal, BoardPage |
| api/boardApi.ts:293 | getTaskDetail | BoardTaskPreview, TaskDetailModal, BoardPage |
| api/boardApi.ts:297 | updateTaskDetail | TaskDetailModal |
| api/boardApi.ts:316 | patchTaskSchedule | BoardTimelineView |
| api/boardApi.ts:338 | getBoardSchedule | BoardCalendarView, BoardTimelineView |
| api/boardApi.ts:354 | patchTaskEstimation | TaskDetailModal |
| api/boardApi.ts:376 | listTaskLinks | TaskDependenciesSection |
| api/boardApi.ts:380 | createTaskLink | TaskDependenciesSection |
| api/boardApi.ts:399 | deleteTaskLink | TaskDependenciesSection |
| api/boardApi.ts:406 | listWorkspaceMembers | TaskDetailModal, BacklogSprintPage, BoardAutomationPage, BoardPage, BoardReportsPage, WorkspaceManagementPage |
| api/boardApi.ts:417 | listTaskComments | TaskDetailModal |
| api/boardApi.ts:421 | createTaskComment | TaskDetailModal |
| api/boardApi.ts:433 | editTaskComment | TaskDetailModal |
| api/boardApi.ts:442 | deleteTaskComment | TaskDetailModal |
| api/boardApi.ts:450 | createTask | CreateTaskModal, TaskProposalCard |
| api/boardApi.ts:470 | deleteTask | TaskDetailModal |
| api/boardApi.ts:476 | listBoardLabels | BoardLabelsModal, TaskLabelPicker, BoardAutomationPage, BoardPage |
| api/boardApi.ts:480 | createBoardLabel | BoardLabelsModal |
| api/boardApi.ts:491 | updateBoardLabel | BoardLabelsModal |
| api/boardApi.ts:506 | deleteBoardLabel | BoardLabelsModal |
| api/boardApi.ts:510 | attachTaskLabel | TaskLabelPicker |
| api/boardApi.ts:514 | detachTaskLabel | TaskLabelPicker |
| api/boardApi.ts:518 | listTaskChecklistItems | TaskChecklistSection |
| api/boardApi.ts:522 | createTaskChecklistItem | TaskAiFixSection, TaskChecklistSection |
| api/boardApi.ts:530 | updateTaskChecklistItem | TaskChecklistSection |
| api/boardApi.ts:548 | deleteTaskChecklistItem | TaskChecklistSection |
| api/boardApi.ts:555 | getTaskWatchers | TaskDetailModal |
| api/boardApi.ts:559 | subscribeTaskWatcher | TaskDetailModal |
| api/boardApi.ts:566 | unsubscribeTaskWatcher | TaskDetailModal |
| api/boardApi.ts:573 | getBoardProgress | BoardInsightsPanel |
| api/boardApi.ts:582 | listBoardActivity | BoardInsightsPanel |
| api/boardApi.ts:595 | listTaskActivity | TaskActivityHistorySection |
| api/boardApi.ts:608 | searchWorkspaceTasks | GlobalSearch |
| api/boardApi.ts:627 | listMyTasks | MyTasksPage |
| api/boardApi.ts:658 | inferAttachmentContentType | không thấy gọi ngoài file |
| api/boardApi.ts:675 | listTaskAttachments | TaskAttachmentsSection |
| api/boardApi.ts:679 | presignTaskAttachment | không thấy gọi ngoài file |
| api/boardApi.ts:692 | confirmTaskAttachment | không thấy gọi ngoài file |
| api/boardApi.ts:705 | getTaskAttachmentDownloadUrl | TaskAttachmentsSection |
| api/boardApi.ts:718 | deleteTaskAttachment | TaskAttachmentsSection |
| api/boardApi.ts:743 | uploadFileToPresignedUrl | không thấy gọi ngoài file |
| api/boardApi.ts:772 | uploadTaskAttachment | TaskAttachmentsSection |
| api/boardApi.ts:799 | listBoardFilterPresets | BoardPage |
| api/boardApi.ts:803 | createBoardFilterPreset | BoardPage |
| api/boardApi.ts:824 | deleteBoardFilterPreset | BoardPage |
| api/boardApi.ts:836 | executeBoardBulkAction | BoardPage |
| api/boardApi.ts:859 | getBoardBacklog | BacklogSprintPage |
| api/boardApi.ts:863 | reorderBacklogTask | BacklogSprintPage |
| api/boardApi.ts:884 | listBoardSprints | BacklogSprintPage, BoardReportsPage |
| api/boardApi.ts:888 | createSprint | BacklogSprintPage |
| api/boardApi.ts:910 | updateSprint | BacklogSprintPage |
| api/boardApi.ts:933 | assignTasksToSprint | BacklogSprintPage |
| api/boardApi.ts:946 | removeTasksFromSprint | BacklogSprintPage |
| api/boardApi.ts:959 | startSprint | BacklogSprintPage |
| api/boardApi.ts:977 | completeSprint | BacklogSprintPage |
| api/boardApi.ts:999 | getCycleTimeReport | BoardReportsPage |
| api/boardApi.ts:1012 | getLeadTimeReport | BoardReportsPage |
| api/boardApi.ts:1025 | getCfdReport | BoardReportsPage |
| api/boardApi.ts:1038 | getBurndownReport | BoardReportsPage |
| api/boardApi.ts:1050 | getWorkloadReport | BoardReportsPage |
| api/boardApi.ts:1066 | listBoardAutomationRules | BoardAutomationPage |
| api/boardApi.ts:1070 | listBoardAutomationExecutions | BoardAutomationPage |
| api/boardApi.ts:1074 | createBoardAutomationRule | BoardAutomationPage |
| api/boardApi.ts:1101 | updateBoardAutomationRule | BoardAutomationPage |
| api/boardApi.ts:1129 | deleteBoardAutomationRule | BoardAutomationPage |
| api/boardApi.ts:1141 | listBoardTaskTemplates | CreateTaskModal, BoardAutomationPage |
| api/boardApi.ts:1145 | createBoardTaskTemplate | BoardAutomationPage |
| api/boardApi.ts:1172 | updateBoardTaskTemplate | BoardAutomationPage |
| api/boardApi.ts:1200 | deleteBoardTaskTemplate | BoardAutomationPage |
| api/boardApi.ts:1212 | createTaskFromTemplate | CreateTaskModal |
| api/boardApi.ts:1242 | listBoardRecurringTasks | BoardAutomationPage |
| api/boardApi.ts:1246 | createBoardRecurringTask | BoardAutomationPage |
| api/boardApi.ts:1290 | updateBoardRecurringTask | BoardAutomationPage |
| api/boardApi.ts:1334 | deleteBoardRecurringTask | BoardAutomationPage |
| api/boardApi.ts:1348 | listBoardCustomFields | BoardCustomFieldsModal |
| api/boardApi.ts:1352 | createBoardCustomField | BoardCustomFieldsModal |
| api/boardApi.ts:1378 | updateBoardCustomField | BoardCustomFieldsModal |
| api/boardApi.ts:1402 | deleteBoardCustomField | BoardCustomFieldsModal |
| api/boardApi.ts:1414 | getTaskCustomFields | TaskCustomFieldsSection |
| api/boardApi.ts:1418 | updateTaskCustomFields | TaskCustomFieldsSection |
| api/boardApi.ts:1463 | downloadBoardExport | BoardExportMenu |
| api/boardApi.ts:1556 | triggerBlobDownload | BoardExportMenu |
| api/boardApi.ts:1572 | getBoardPresence | BoardPresenceBar |
| api/boardApi.ts:1580 | addCommentReaction | CommentReactionsBar |
| api/boardApi.ts:1597 | removeCommentReaction | CommentReactionsBar |
| api/gitciApi.ts:23 | GIT_SUMMARY_BATCH_SIZE | không thấy gọi ngoài file |
| api/gitciApi.ts:26 | CI_FAILURE_CLUSTER_MAX_PAGE | CiFailureClustersPanel |
| api/gitciApi.ts:28 | chunkTaskIds | không thấy gọi ngoài file |
| api/gitciApi.ts:42 | fetchTaskGitSummaries | useBoardGitSummaries |
| api/gitciApi.ts:68 | fetchTaskGitActivity | TaskGitActivitySection |
| api/gitciApi.ts:82 | fetchCiFailureClusters | CiFailureClustersPanel |
| api/gitciApi.ts:104 | submitCiFailureCluster | CiFailureClustersPanel |
| api/gitciApi.ts:123 | registerGitHubRepository | RepositoryConnectionsPage |
| api/gitciApi.ts:143 | fetchGitHubRepositories | RepositoryConnectionsPage |
| api/gitciApi.ts:156 | rotateGitHubRepositorySecret | RepositoryConnectionsPage |
| api/notificationApi.ts:15 | listNotifications | notificationStore |
| api/notificationApi.ts:28 | getUnreadCount | notificationStore |
| api/notificationApi.ts:35 | markAsRead | NotificationDropdown, notificationStore |
| api/notificationApi.ts:46 | markAllAsRead | NotificationDropdown, notificationStore |
| api/notificationApi.ts:56 | getNotificationPreferences | NotificationSettingsSection |
| api/notificationApi.ts:63 | saveNotificationPreferences | NotificationSettingsSection |
| api/notificationApi.ts:75 | getNotificationMute | NotificationMuteMenu |
| api/notificationApi.ts:84 | setNotificationMute | NotificationMuteMenu |
| api/notificationApi.ts:97 | getNotificationDigestPreview | NotificationSettingsSection |
| api/problemDetail.ts:4 | AuthErrorCode | AuthMutationRetryRequired, AuthProvider, accountDeletion, authErrorMessage, invitation, passwordReset, BrowserSessionsSection, ConnectedAccounts, MfaSettingsSection, NotificationSettingsSection, MfaChallengeForm, ResendVerification, AiBoardDraftModal, BoardCalendarView, BoardCustomFieldsModal, BoardExportMenu, BoardSettingsModal, BoardTimelineView, ColumnModal, CreateBoardModal, CreateTaskModal, TaskCustomFieldsSection, TaskDetailModal, NotificationMuteMenu, EmailVerificationPage, GitHubCallbackPage, LoginPage, RegisterPage, WorkspaceCreatePage |
| api/problemDetail.ts:94 | parseRetryAfter | không thấy gọi ngoài file |
| api/problemDetail.ts:109 | parseProblemDetail | boardApi, workspaceSettingsApi |
| api/problemDetail.ts:130 | problemMessage | boardApi, workspaceSettingsApi, AiBoardDraftModal, TaskAiFixSection, TaskSummarySection, TaskProposalCard |
| api/problemDetail.ts:138 | readJsonResponse | authApi, AuthProvider |
| api/problemDetail.ts:167 | problemCode | AuthProvider, accountDeletion, invitation, passwordReset, boardBulkErrors, boardValidation, BrowserSessionsSection, ConnectedAccounts, MfaSettingsSection, MfaChallengeForm, ResendVerification, AiBoardDraftModal, BoardCalendarView, BoardCustomFieldsModal, BoardExportMenu, BoardLabelsModal, BoardSettingsModal, BoardTimelineView, ColumnModal, CommentReactionsBar, CreateBoardModal, CreateTaskModal, TaskAiFixSection, TaskAttachmentsSection, TaskChecklistSection, TaskCustomFieldsSection, TaskDependenciesSection, TaskDetailModal, TaskLabelPicker, TaskSummarySection, BacklogSprintPage, BoardReportsPage, EmailVerificationPage, GitHubCallbackPage, LoginPage, RegisterPage, WorkspaceCreatePage, taskPullRequestCache |
| api/problemDetail.ts:171 | hasProblemCode | NotificationSettingsSection, NotificationMuteMenu, RepositoryConnectionsPage, WorkspaceAuditLogPage, WorkspaceSettingsPage, WorkspaceWebhookSettingsPage |
| api/problemDetail.ts:175 | fieldErrors | accountDeletion, passwordReset, NotificationSettingsSection, BoardSettingsModal, ColumnModal, CreateBoardModal, CreateTaskModal, RegisterPage, WorkspaceCreatePage, WorkspaceSettingsPage, WorkspaceWebhookSettingsPage |
| api/problemDetail.ts:179 | retryAfterSeconds | retryDelay, AuthProvider, accountDeletion, authErrorMessage, invitation, passwordReset, boardBulkErrors, boardValidation, BrowserSessionsSection, DeleteAccountDialog, MfaSettingsSection, NotificationSettingsSection, MfaChallengeForm, ResendVerification, AiBoardDraftModal, ArchivedCardsDrawer, BoardCalendarView, BoardCustomFieldsModal, BoardExportMenu, BoardLabelsModal, BoardSettingsModal, BoardTimelineView, CiFailureClustersPanel, ColumnModal, CommentReactionsBar, CreateBoardModal, CreateTaskModal, TaskAiFixSection, TaskAttachmentsSection, TaskChecklistSection, TaskCustomFieldsSection, TaskDependenciesSection, TaskDetailModal, TaskGitActivitySection, TaskLabelPicker, TaskPullRequestPanel, TaskSummarySection, NotificationMuteMenu, GlobalSearch, useBoardGitSummaries, BacklogSprintPage, BoardPage, BoardReportsPage, EmailVerificationPage, ForgotPasswordPage, InvitationAcceptPage, LoginPage, MyTasksPage, RegisterPage, ResetPasswordPage, WorkspaceAuditLogPage, WorkspaceCreatePage, WorkspaceSettingsPage, WorkspaceWebhookSettingsPage, taskPullRequestCache, board, activityFormat |
| api/retryDelay.ts:2 | RETRY_BASE_MS | không thấy gọi ngoài file |
| api/retryDelay.ts:4 | RETRY_CAP_MS | không thấy gọi ngoài file |
| api/retryDelay.ts:6 | RETRY_JITTER_RATIO | không thấy gọi ngoài file |
| api/retryDelay.ts:19 | retryDelayMs | BoardPage |
| api/taskPullRequestApi.ts:53 | readPullRequestPage | taskPullRequestCache |
| api/taskPullRequestApi.ts:68 | readPullRequestDetails | taskPullRequestCache |
| api/taskPullRequestApi.ts:90 | scopedGitHubCheckLink | TaskPullRequestPanel |
| api/workspaceSettingsApi.ts:19 | getWorkspaceSettings | WorkspaceSettingsPage |
| api/workspaceSettingsApi.ts:27 | updateWorkspaceSettings | WorkspaceSettingsPage |
| api/workspaceSettingsApi.ts:44 | deleteWorkspace | WorkspaceSettingsPage |
| api/workspaceSettingsApi.ts:74 | listAuditLogs | WorkspaceAuditLogPage |
| api/workspaceSettingsApi.ts:82 | buildAuditExportQuery | không thấy gọi ngoài file |
| api/workspaceSettingsApi.ts:123 | downloadAuditLogExport | WorkspaceAuditLogPage |
| api/workspaceSettingsApi.ts:213 | triggerAuditExportDownload | WorkspaceAuditLogPage |
| api/workspaceWebhookApi.ts:22 | listChatWebhooks | WorkspaceWebhookSettingsPage |
| api/workspaceWebhookApi.ts:32 | createChatWebhook | WorkspaceWebhookSettingsPage |
| api/workspaceWebhookApi.ts:50 | updateChatWebhook | WorkspaceWebhookSettingsPage |
| api/workspaceWebhookApi.ts:64 | deleteChatWebhook | WorkspaceWebhookSettingsPage |
| api/workspaceWebhookApi.ts:77 | testChatWebhook | WorkspaceWebhookSettingsPage |
