# HTTP ở develop · đối chiếu Appendix D của T-085

Quét annotation trực tiếp trên controller, tách cả alias. Chỉ ghi type nhận diện được, header và validation xem dòng handler. Không bao gồm STOMP, filter, actuator, MCP hoặc endpoint đăng ký động. Demo là kế hoạch, chưa phải quyền chạy. Required vẫn cần xác minh, Optional đóng mặc định.

GAP theo nhóm controller để dò phạm vi, không suy ra mỗi verb phải có UI riêng. ProjectQuery và TaskBreakdown có UX liên quan qua chat STOMP. Không giả định SPA gọi trực tiếp hai REST route này.

| Verb | Đường dẫn | Symbol | Kết quả và đầu vào | Demo | Liên quan |
|---|---|---|---|---|---|
| GET | `/api/v1/ai/health` | AiHealthController L13 | `Map<String, String> health ← path/query hoặc xem chữ ký` | Required | Ops / health / ingestion |
| POST | `/api/v1/ai/task-breakdown` | TaskBreakdownController L31 | `TaskBreakdownProposal proposeTaskBreakdown ← TaskBreakdownRequest` | Optional | GAP-046 |
| POST | `/api/v1/ai/board-drafts` | BoardDraftController L30 | `BoardDraftProposal proposeBoardDraft ← BoardDraftRequest` | Optional | GAP-044 |
| POST | `/api/v1/ai/tasks/{taskId}/checklist` | AiChecklistController L36 | `AiChecklistProposal proposeChecklist ← AiChecklistRequest` | Optional | GAP-045 |
| POST | `/api/v1/ai/tasks/{taskId}/suggested-fix` | SuggestedFixController L35 | `SuggestedFix suggestFix ← SuggestedFixRequest` | Optional | GAP-045 |
| POST | `/api/v1/ai/project-query` | ProjectQueryController L30 | `ProjectQueryAnswer answerProjectQuery ← ProjectQueryRequest` | Optional | GAP-046 |
| POST | `/api/v1/ai/tasks/{taskId}/summary` | TaskSummaryController L33 | `TaskSummaryProposal summarizeTask ← TaskSummaryRequest` | Optional | GAP-043 |
| POST | `/api/v1/auth/register` | AuthController L75 | `ResponseEntity<RegisterResponse> register ← RegisterRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/verify-email` | AuthController L85 | `ResponseEntity<MessageResponse> verifyEmail ← VerifyEmailRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/resend-verification` | AuthController L93 | `ResponseEntity<MessageResponse> resendVerification ← ResendVerificationRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/forgot-password` | AuthController L103 | `ResponseEntity<MessageResponse> forgotPassword ← ForgotPasswordRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/reset-password` | AuthController L113 | `ResponseEntity<MessageResponse> resetPassword ← ResetPasswordRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/login` | AuthController L122 | `ResponseEntity<SignInResponse> login ← LoginRequest` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/refresh` | AuthController L139 | `ResponseEntity<AuthResponse> refresh ← RefreshTokenRequest` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| GET | `/api/v1/auth/me` | AuthController L148 | `ResponseEntity<UserSummary> getCurrentUser ← path/query hoặc xem chữ ký` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| DELETE | `/api/v1/auth/me` | AuthController L158 | `ResponseEntity<Void> deleteAccount ← DeleteAccountRequest` | Closed | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| GET | `/api/v1/auth/workspaces` | AuthController L170 | `ResponseEntity<List<WorkspaceSummary>> getUserWorkspaces ← path/query hoặc xem chữ ký` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| GET | `/api/v1/auth/workspaces/{workspaceId}/members` | AuthController L176 | `ResponseEntity<WorkspaceMemberPageResponse> getWorkspaceMembers ← path/query hoặc xem chữ ký` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| POST | `/api/v1/auth/logout` | AuthController L190 | `ResponseEntity<Void> logout ← LogoutRequest` | Required | GAP-001 GAP-004 GAP-005 GAP-006 GAP-009 GAP-012 GAP-056 |
| PATCH | `/api/v1/auth/me` | AuthController L198 | `ResponseEntity<UserSummary> updateProfile ← UpdateProfileRequest` | Required | API ngoài SPA · GAP-056 |
| POST | `/api/v1/auth/change-password` | AuthController L208 | `ResponseEntity<AuthResponse> changePassword ← ChangePasswordRequest` | Required | API ngoài SPA · GAP-056 |
| GET | `/api/v1/auth/health` | AuthHealthController L22 | `ResponseEntity<Map<String, String>> health ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| GET | `/api/v1/auth/me/sessions` | BrowserSessionController L31 | `ResponseEntity<BrowserSessionService.SessionPage> list ← path/query hoặc xem chữ ký` | Required | GAP-007 GAP-056 |
| DELETE | `/api/v1/auth/me/sessions` | BrowserSessionController L38 | `ResponseEntity<Void> revokeOthers ← path/query hoặc xem chữ ký` | Required | API ngoài SPA · GAP-056 |
| DELETE | `/api/v1/auth/me/sessions/{sessionId}` | BrowserSessionController L45 | `ResponseEntity<Void> revoke ← path/query hoặc xem chữ ký` | Required | GAP-007 GAP-056 |
| GET | `/api/v1/auth/providers` | GitHubOAuthController L89 | `AuthProvidersResponse providers ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/oauth/github/authorize` | GitHubOAuthController L94 | `ResponseEntity<OAuthStartResponse> authorize ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/oauth/mobile/authorize` | GitHubOAuthController L100 | `ResponseEntity<OAuthStartResponse> mobileAuthorize ← MobileOAuthAuthorizeRequest` | Required | API ngoài SPA · GAP-056 |
| POST | `/api/v1/auth/oauth/github/link` | GitHubOAuthController L118 | `ResponseEntity<OAuthStartResponse> link ← path/query hoặc xem chữ ký` | Closed | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/oauth/github/reauth` | GitHubOAuthController L124 | `ResponseEntity<OAuthStartResponse> reauth ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/me/mfa/enrollment/github/authorize` | GitHubOAuthController L130 | `ResponseEntity<OAuthStartResponse> mfaAuthorize ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| GET | `/api/v1/auth/oauth/github/callback` | GitHubOAuthController L137 | `ResponseEntity<Void> callback ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/oauth/exchange` | GitHubOAuthController L163 | `ResponseEntity<SignInResponse> exchange ← OAuthExchangeRequest` | Required | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/oauth/mobile/exchange` | GitHubOAuthController L175 | `ResponseEntity<SignInResponse> mobileExchange ← MobileOAuthExchangeRequest` | Required | API ngoài SPA · GAP-056 |
| GET | `/api/v1/auth/me/sign-in-methods` | GitHubOAuthController L191 | `SignInMethodsResponse signInMethods ← path/query hoặc xem chữ ký` | Required | GAP-002 GAP-006 GAP-007 |
| DELETE | `/api/v1/auth/identities/github` | GitHubOAuthController L196 | `ResponseEntity<Void> unlink ← path/query hoặc xem chữ ký` | Closed | GAP-002 GAP-006 GAP-007 |
| POST | `/api/v1/auth/tokens` | PersonalAccessTokenController L39 | `ResponseEntity<CreatedPersonalAccessTokenResponse> create ← CreatePersonalAccessTokenRequest` | Closed | GAP-008 |
| GET | `/api/v1/auth/tokens` | PersonalAccessTokenController L51 | `ResponseEntity<List<PersonalAccessTokenSummary>> list ← path/query hoặc xem chữ ký` | Closed | GAP-008 |
| DELETE | `/api/v1/auth/tokens/{tokenId}` | PersonalAccessTokenController L59 | `ResponseEntity<Void> revoke ← path/query hoặc xem chữ ký` | Closed | GAP-008 |
| POST | `/api/v1/auth/workspaces` | WorkspaceController L48 | `ResponseEntity<WorkspaceSummary> createWorkspace ← CreateWorkspaceRequest` | Closed | GAP-009 GAP-010 GAP-012 |
| POST | `/api/v1/auth/workspaces/{workspaceId}/transfer-ownership` | WorkspaceController L58 | `ResponseEntity<WorkspaceSummary> transferOwnership ← TransferWorkspaceOwnershipRequest` | Closed | GAP-009 GAP-010 GAP-012 |
| PATCH | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}/role` | WorkspaceController L67 | `ResponseEntity<Void> updateMemberRole ← UpdateWorkspaceMemberRoleRequest` | Closed | GAP-009 GAP-010 GAP-012 |
| DELETE | `/api/v1/auth/workspaces/{workspaceId}/members/{memberId}` | WorkspaceController L78 | `ResponseEntity<Void> removeMember ← path/query hoặc xem chữ ký` | Closed | GAP-009 GAP-010 GAP-012 |
| POST | `/api/v1/auth/workspaces/{workspaceId}/invitations` | WorkspaceController L90 | `ResponseEntity<WorkspaceInvitationSummary> invite ← CreateInvitationRequest` | Closed | GAP-009 GAP-010 GAP-012 |
| GET | `/api/v1/auth/workspaces/{workspaceId}/invitations` | WorkspaceController L102 | `ResponseEntity<List<WorkspaceInvitationSummary>> listPendingInvitations ← path/query hoặc xem chữ ký` | Closed | GAP-009 GAP-010 GAP-012 |
| DELETE | `/api/v1/auth/workspaces/{workspaceId}/invitations/{invitationId}` | WorkspaceController L111 | `ResponseEntity<Void> revokeInvitation ← path/query hoặc xem chữ ký` | Closed | GAP-009 GAP-010 GAP-012 |
| GET | `/api/v1/auth/invitations/preview` | WorkspaceController L124 | `ResponseEntity<WorkspaceInvitationPreviewResponse> previewInvitation ← path/query hoặc xem chữ ký` | Closed | API ngoài SPA · GAP-056 |
| POST | `/api/v1/auth/invitations/accept` | WorkspaceController L137 | `ResponseEntity<WorkspaceSummary> acceptInvitation ← AcceptInvitationRequest` | Closed | GAP-009 GAP-010 GAP-012 |
| POST | `/api/v1/auth/mfa/challenge/verify` | MfaChallengeController L24 | `ResponseEntity<AuthResponse> verify ← MfaVerifyRequest` | Required | GAP-003 |
| GET | `/api/v1/auth/me/mfa` | MfaController L47 | `ResponseEntity<MfaFactors.Settings> settings ← path/query hoặc xem chữ ký` | Required | GAP-007 |
| POST | `/api/v1/auth/me/mfa/enrollment` | MfaController L53 | `ResponseEntity<MfaEnrollmentService.Provisioning> start ← StartRequest` | Required | GAP-007 |
| POST | `/api/v1/auth/me/mfa/enrollment/confirm` | MfaController L66 | `ResponseEntity<MfaEnrollmentService.RecoveryBatch> confirm ← ConfirmRequest` | Required | GAP-007 |
| POST | `/api/v1/auth/me/mfa/recovery-codes/replace` | MfaController L74 | `ResponseEntity<MfaEnrollmentService.RecoveryBatch> replace ← CodeRequest` | Required | GAP-007 |
| GET | `/api/v1/audit-logs` | WorkspaceAuditController L29 | `ResponseEntity<AuditLogPageResponse> list ← path/query hoặc xem chữ ký` | Closed | GAP-014 |
| GET | `/api/v1/audit-logs/export` | WorkspaceAuditController L44 | `void export ← path/query hoặc xem chữ ký` | Closed | GAP-014 |
| GET | `/api/v1/workspaces/{workspaceId}/settings` | WorkspaceSettingsController L49 | `ResponseEntity<WorkspaceSettingsResponse> getSettings ← path/query hoặc xem chữ ký` | Required | GAP-013 |
| PATCH | `/api/v1/workspaces/{workspaceId}` | WorkspaceSettingsController L56 | `ResponseEntity<WorkspaceSettingsResponse> patchSettings ← path/query hoặc xem chữ ký` | Closed | GAP-013 |
| DELETE | `/api/v1/workspaces/{workspaceId}` | WorkspaceSettingsController L65 | `ResponseEntity<Void> deleteWorkspace ← DeleteWorkspaceRequest` | Closed | GAP-013 |
| GET | `/api/v1/boards/{boardId}/backlog` | BacklogController L28 | `BacklogResponse getBacklog ← path/query hoặc xem chữ ký` | Closed | GAP-023 |
| PATCH | `/api/v1/boards/{boardId}/backlog/rank` | BacklogController L33 | `ReorderBacklogTaskResponse reorderBacklogTask ← ReorderBacklogTaskRequest` | Closed | GAP-023 |
| GET | `/api/v1/boards/{boardId}/progress` | BoardAnalyticsController L23 | `BoardProgressResponse getBoardProgress ← path/query hoặc xem chữ ký` | Closed | GAP-018 GAP-037 |
| GET | `/api/v1/boards/{boardId}/activity` | BoardAnalyticsController L30 | `BoardActivityPageResponse listBoardActivity ← path/query hoặc xem chữ ký` | Required | GAP-018 GAP-037 |
| GET | `/api/v1/tasks/{taskId}/activity` | BoardAnalyticsController L38 | `BoardActivityPageResponse listTaskActivity ← path/query hoặc xem chữ ký` | Required | GAP-018 GAP-037 |
| GET | `/api/v1/boards/{boardId}/automation-rules` | BoardAutomationController L36 | `List<BoardAutomationRuleResponse> listRules ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| GET | `/api/v1/boards/{boardId}/automation-rules/executions` | BoardAutomationController L41 | `List<BoardAutomationExecutionResponse> listExecutions ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| POST | `/api/v1/boards/{boardId}/automation-rules` | BoardAutomationController L46 | `ResponseEntity<BoardAutomationRuleResponse> createRule ← CreateAutomationRuleRequest` | Closed | GAP-026 |
| PATCH | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` | BoardAutomationController L56 | `BoardAutomationRuleResponse updateRule ← PatchAutomationRuleRequest` | Closed | GAP-026 |
| DELETE | `/api/v1/boards/{boardId}/automation-rules/{ruleId}` | BoardAutomationController L65 | `ResponseEntity<Void> deleteRule ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| POST | `/api/v1/boards/{boardId}/bulk-actions` | BoardBulkActionController L28 | `BoardBulkActionResponse executeBulkAction ← BoardBulkActionRequest` | Closed | GAP-022 GAP-030 |
| POST | `/api/v1/boards` | BoardController L42 | `ResponseEntity<BoardResponse> createBoard ← CreateBoardRequest` | Required | GAP-009 GAP-019 GAP-020 GAP-044 |
| POST | `/api/v1/workspaces/{workspaceId}/boards/from-draft` | BoardController L48 | `ResponseEntity<BoardResponse> createBoardFromDraft ← CreateBoardFromDraftRequest` | Optional | GAP-009 GAP-019 GAP-020 GAP-044 |
| GET | `/api/v1/workspaces/{workspaceId}/boards` | BoardController L61 | `BoardPageResponse listBoards ← path/query hoặc xem chữ ký` | Required | GAP-009 GAP-019 GAP-020 GAP-044 |
| GET | `/api/v1/boards/{boardId}` | BoardController L70 | `BoardResponse getBoard ← path/query hoặc xem chữ ký` | Required | GAP-009 GAP-019 GAP-020 GAP-044 |
| PATCH | `/api/v1/boards/{boardId}` | BoardController L75 | `BoardResponse updateBoard ← PatchBoardRequest` | Required | GAP-009 GAP-019 GAP-020 GAP-044 |
| DELETE | `/api/v1/boards/{boardId}` | BoardController L81 | `ResponseEntity<Void> deleteBoard ← path/query hoặc xem chữ ký` | Closed | GAP-009 GAP-019 GAP-020 GAP-044 |
| GET | `/api/v1/boards/{boardId}/custom-fields` | BoardCustomFieldController L38 | `List<BoardCustomFieldResponse> listFields ← path/query hoặc xem chữ ký` | Closed | GAP-027 |
| POST | `/api/v1/boards/{boardId}/custom-fields` | BoardCustomFieldController L43 | `ResponseEntity<BoardCustomFieldResponse> createField ← CreateBoardCustomFieldRequest` | Closed | GAP-027 |
| PATCH | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` | BoardCustomFieldController L53 | `BoardCustomFieldResponse updateField ← PatchBoardCustomFieldRequest` | Closed | GAP-027 |
| DELETE | `/api/v1/boards/{boardId}/custom-fields/{fieldId}` | BoardCustomFieldController L62 | `ResponseEntity<Void> deleteField ← path/query hoặc xem chữ ký` | Closed | GAP-027 |
| GET | `/api/v1/tasks/{taskId}/custom-fields` | BoardCustomFieldController L71 | `TaskCustomFieldsResponse getTaskValues ← path/query hoặc xem chữ ký` | Closed | GAP-027 |
| PUT | `/api/v1/tasks/{taskId}/custom-fields` | BoardCustomFieldController L76 | `TaskCustomFieldsResponse putTaskValues ← UpdateTaskCustomFieldValuesRequest` | Closed | GAP-027 |
| GET | `/api/v1/boards/{boardId}/export/csv` | BoardExportController L30 | `ResponseEntity<byte[]> exportCsv ← path/query hoặc xem chữ ký` | Closed | GAP-028 |
| GET | `/api/v1/boards/{boardId}/export/pdf` | BoardExportController L39 | `ResponseEntity<byte[]> exportPdf ← path/query hoặc xem chữ ký` | Closed | GAP-028 |
| GET | `/api/v1/boards/{boardId}/filter-presets` | BoardFilterPresetController L33 | `BoardFilterPresetListResponse listPresets ← path/query hoặc xem chữ ký` | Closed | GAP-021 |
| GET | `/api/v1/boards/{boardId}/filters` | BoardFilterPresetController L33 | `BoardFilterPresetListResponse listPresets ← path/query hoặc xem chữ ký` | Closed | GAP-021 |
| POST | `/api/v1/boards/{boardId}/filter-presets` | BoardFilterPresetController L38 | `ResponseEntity<BoardFilterPresetResponse> createPreset ← CreateBoardFilterPresetRequest` | Closed | GAP-021 |
| DELETE | `/api/v1/boards/{boardId}/filter-presets/{presetId}` | BoardFilterPresetController L48 | `ResponseEntity<Void> deletePreset ← path/query hoặc xem chữ ký` | Closed | GAP-021 |
| GET | `/api/v1/boards/health` | BoardHealthController L13 | `Map<String, String> health ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| GET | `/api/v1/boards/{boardId}/labels` | BoardLabelController L32 | `List<LabelResponse> listLabels ← path/query hoặc xem chữ ký` | Closed | GAP-032 |
| POST | `/api/v1/boards/{boardId}/labels` | BoardLabelController L37 | `ResponseEntity<LabelResponse> createLabel ← CreateLabelRequest` | Closed | GAP-032 |
| PATCH | `/api/v1/boards/{boardId}/labels/{labelId}` | BoardLabelController L46 | `LabelResponse updateLabel ← PatchLabelRequest` | Closed | GAP-032 |
| DELETE | `/api/v1/boards/{boardId}/labels/{labelId}` | BoardLabelController L54 | `ResponseEntity<Void> deleteLabel ← path/query hoặc xem chữ ký` | Closed | GAP-032 |
| PUT | `/api/v1/tasks/{taskId}/labels/{labelId}` | BoardLabelController L62 | `ResponseEntity<Void> attachLabel ← path/query hoặc xem chữ ký` | Closed | GAP-032 |
| DELETE | `/api/v1/tasks/{taskId}/labels/{labelId}` | BoardLabelController L70 | `ResponseEntity<Void> detachLabel ← path/query hoặc xem chữ ký` | Closed | GAP-032 |
| GET | `/api/v1/boards/{boardId}/presence` | BoardPresenceController L23 | `ResponseEntity<BoardPresenceResponse> getBoardPresence ← path/query hoặc xem chữ ký` | Required | GAP-037 |
| GET | `/api/v1/boards/{boardId}/recurring-tasks` | BoardRecurringTaskController L35 | `List<RecurringTaskResponse> listSchedules ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| POST | `/api/v1/boards/{boardId}/recurring-tasks` | BoardRecurringTaskController L40 | `ResponseEntity<RecurringTaskResponse> createSchedule ← CreateRecurringTaskRequest` | Closed | GAP-026 |
| PATCH | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` | BoardRecurringTaskController L50 | `RecurringTaskResponse updateSchedule ← PatchRecurringTaskRequest` | Closed | GAP-026 |
| DELETE | `/api/v1/boards/{boardId}/recurring-tasks/{recurringTaskId}` | BoardRecurringTaskController L59 | `ResponseEntity<Void> deleteSchedule ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| GET | `/api/v1/boards/{boardId}/reports/cycle-time` | BoardReportsController L25 | `DurationReportResponse getCycleTime ← path/query hoặc xem chữ ký` | Closed | GAP-025 |
| GET | `/api/v1/boards/{boardId}/reports/lead-time` | BoardReportsController L33 | `DurationReportResponse getLeadTime ← path/query hoặc xem chữ ký` | Closed | GAP-025 |
| GET | `/api/v1/boards/{boardId}/reports/cfd` | BoardReportsController L41 | `CfdReportResponse getCfd ← path/query hoặc xem chữ ký` | Closed | GAP-025 |
| GET | `/api/v1/boards/{boardId}/reports/burndown` | BoardReportsController L49 | `BurndownReportResponse getBurndown ← path/query hoặc xem chữ ký` | Closed | GAP-025 |
| GET | `/api/v1/boards/{boardId}/reports/workload` | BoardReportsController L56 | `WorkloadReportResponse getWorkload ← path/query hoặc xem chữ ký` | Closed | GAP-025 |
| GET | `/api/v1/boards/{boardId}/schedule` | BoardScheduleController L22 | `BoardScheduleResponse getSchedule ← path/query hoặc xem chữ ký` | Closed | GAP-024 |
| GET | `/api/v1/boards/{boardId}/task-templates` | BoardTaskTemplateController L37 | `List<TaskTemplateResponse> listTemplates ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| POST | `/api/v1/boards/{boardId}/task-templates` | BoardTaskTemplateController L42 | `ResponseEntity<TaskTemplateResponse> createTemplate ← CreateTaskTemplateRequest` | Closed | GAP-026 |
| PATCH | `/api/v1/boards/{boardId}/task-templates/{templateId}` | BoardTaskTemplateController L52 | `TaskTemplateResponse updateTemplate ← PatchTaskTemplateRequest` | Closed | GAP-026 |
| DELETE | `/api/v1/boards/{boardId}/task-templates/{templateId}` | BoardTaskTemplateController L61 | `ResponseEntity<Void> deleteTemplate ← path/query hoặc xem chữ ký` | Closed | GAP-026 |
| POST | `/api/v1/columns/{columnId}/tasks/from-template` | BoardTaskTemplateController L70 | `ResponseEntity<TaskResponse> createTaskFromTemplate ← CreateTaskFromTemplateRequest` | Closed | GAP-026 |
| POST | `/api/v1/boards/{boardId}/columns` | ColumnController L32 | `ResponseEntity<ColumnResponse> createColumn ← CreateColumnRequest` | Required | GAP-019 |
| GET | `/api/v1/boards/{boardId}/columns` | ColumnController L39 | `List<ColumnResponse> listColumns ← path/query hoặc xem chữ ký` | Required | GAP-019 |
| GET | `/api/v1/columns/{columnId}` | ColumnController L44 | `ColumnResponse getColumn ← path/query hoặc xem chữ ký` | Required | GAP-019 |
| PATCH | `/api/v1/columns/{columnId}` | ColumnController L49 | `ColumnResponse updateColumn ← PatchColumnRequest` | Required | GAP-019 |
| PATCH | `/api/v1/columns/{columnId}/reorder` | ColumnController L55 | `List<ColumnResponse> reorderColumn ← ReorderColumnRequest` | Required | GAP-019 |
| DELETE | `/api/v1/columns/{columnId}` | ColumnController L61 | `ResponseEntity<Void> deleteColumn ← path/query hoặc xem chữ ký` | Closed | GAP-019 |
| GET | `/api/v1/boards/{boardId}/sprints` | SprintController L37 | `List<SprintResponse> listSprints ← path/query hoặc xem chữ ký` | Closed | GAP-023 |
| POST | `/api/v1/boards/{boardId}/sprints` | SprintController L42 | `ResponseEntity<SprintResponse> createSprint ← CreateSprintRequest` | Closed | GAP-023 |
| PATCH | `/api/v1/sprints/{sprintId}` | SprintController L51 | `SprintResponse updateSprint ← PatchSprintRequest` | Closed | GAP-023 |
| POST | `/api/v1/sprints/{sprintId}/tasks` | SprintController L59 | `SprintResponse assignTasks ← AssignSprintTasksRequest` | Closed | GAP-023 |
| DELETE | `/api/v1/sprints/{sprintId}/tasks` | SprintController L67 | `SprintResponse removeTasks ← AssignSprintTasksRequest` | Closed | GAP-023 |
| DELETE | `/api/v1/sprints/{sprintId}/tasks/{taskId}` | SprintController L75 | `SprintResponse removeSingleTask ← path/query hoặc xem chữ ký` | Closed | GAP-023 |
| POST | `/api/v1/sprints/{sprintId}/start` | SprintController L83 | `SprintResponse startSprint ← StartSprintRequest` | Closed | GAP-023 |
| POST | `/api/v1/sprints/{sprintId}/complete` | SprintController L91 | `CompleteSprintResponse completeSprint ← CompleteSprintRequest` | Closed | GAP-023 |
| POST | `/api/v1/tasks/{taskId}/attachments/presign` | TaskAttachmentController L34 | `ResponseEntity<PresignTaskAttachmentResponse> presignUpload ← PresignTaskAttachmentRequest` | Optional | GAP-036 |
| POST | `/api/v1/tasks/{taskId}/attachments` | TaskAttachmentController L44 | `ResponseEntity<TaskAttachmentResponse> confirmUpload ← ConfirmTaskAttachmentRequest` | Optional | GAP-036 |
| GET | `/api/v1/tasks/{taskId}/attachments` | TaskAttachmentController L54 | `ResponseEntity<TaskAttachmentListResponse> listAttachments ← path/query hoặc xem chữ ký` | Optional | GAP-036 |
| GET | `/api/v1/attachments/{id}/download` | TaskAttachmentController L61 | `ResponseEntity<TaskAttachmentDownloadResponse> downloadAttachment ← path/query hoặc xem chữ ký` | Optional | GAP-036 |
| DELETE | `/api/v1/attachments/{id}` | TaskAttachmentController L72 | `ResponseEntity<Void> deleteAttachment ← path/query hoặc xem chữ ký` | Optional | GAP-036 |
| GET | `/api/v1/tasks/{taskId}/checklist-items` | TaskChecklistController L35 | `List<TaskChecklistItemResponse> listItems ← path/query hoặc xem chữ ký` | Closed | GAP-035 |
| POST | `/api/v1/tasks/{taskId}/checklist-items` | TaskChecklistController L40 | `ResponseEntity<TaskChecklistItemResponse> createItem ← CreateChecklistItemRequest` | Closed | GAP-035 |
| PATCH | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` | TaskChecklistController L50 | `TaskChecklistItemResponse updateItem ← PatchChecklistItemRequest` | Closed | GAP-035 |
| DELETE | `/api/v1/tasks/{taskId}/checklist-items/{itemId}` | TaskChecklistController L59 | `ResponseEntity<Void> deleteItem ← path/query hoặc xem chữ ký` | Closed | GAP-035 |
| POST | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions` | TaskCommentReactionController L32 | `ResponseEntity<CommentReactionsResponse> addReaction ← AddCommentReactionRequest` | Closed | GAP-034 |
| DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}/reactions/{emoji}` | TaskCommentReactionController L48 | `ResponseEntity<CommentReactionsResponse> removeReaction ← path/query hoặc xem chữ ký` | Closed | GAP-034 |
| POST | `/api/v1/columns/{columnId}/tasks` | TaskController L52 | `ResponseEntity<TaskResponse> createTask ← CreateTaskRequest` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| GET | `/api/v1/columns/{columnId}/tasks` | TaskController L61 | `TaskPageResponse listTasks ← path/query hoặc xem chữ ký` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| GET | `/api/v1/boards/{boardId}/tasks/archived` | TaskController L69 | `ArchivedTaskPageResponse listArchived ← path/query hoặc xem chữ ký` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PUT | `/api/v1/tasks/{taskId}/archive` | TaskController L77 | `ResponseEntity<TaskResponse> archive ← path/query hoặc xem chữ ký` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| DELETE | `/api/v1/tasks/{taskId}/archive` | TaskController L83 | `ResponseEntity<TaskResponse> restore ← path/query hoặc xem chữ ký` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| GET | `/api/v1/tasks/{taskId}` | TaskController L100 | `ResponseEntity<TaskResponse> getTask ← path/query hoặc xem chữ ký` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PUT | `/api/v1/tasks/{taskId}` | TaskController L106 | `ResponseEntity<TaskResponse> replaceTask ← UpdateTaskRequest` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PATCH | `/api/v1/tasks/{taskId}` | TaskController L117 | `ResponseEntity<TaskResponse> patchTaskEstimation ← PatchTaskEstimationRequest` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PATCH | `/api/v1/tasks/{taskId}/schedule` | TaskController L132 | `ResponseEntity<TaskResponse> patchTaskSchedule ← PatchTaskScheduleRequest` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| GET | `/api/v1/tasks/{taskId}/comments` | TaskController L147 | `TaskCommentPageResponse listComments ← path/query hoặc xem chữ ký` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| POST | `/api/v1/tasks/{taskId}/comments` | TaskController L154 | `ResponseEntity<TaskCommentResponse> createComment ← CreateTaskCommentRequest` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PATCH | `/api/v1/tasks/{taskId}/comments/{commentId}` | TaskController L163 | `ResponseEntity<TaskCommentResponse> editComment ← UpdateTaskCommentRequest` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| DELETE | `/api/v1/tasks/{taskId}/comments/{commentId}` | TaskController L176 | `ResponseEntity<Void> deleteComment ← path/query hoặc xem chữ ký` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| DELETE | `/api/v1/tasks/{taskId}` | TaskController L193 | `ResponseEntity<Void> deleteTask ← path/query hoặc xem chữ ký` | Closed | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| PATCH | `/api/v1/tasks/{taskId}/move` | TaskController L201 | `TaskMoveResponse moveTask ← MoveTaskRequest` | Required | GAP-024 GAP-029 GAP-030 GAP-031 GAP-033 GAP-034 |
| GET | `/api/v1/workspaces/{workspaceId}/tasks/search` | TaskDiscoveryController L25 | `ResponseEntity<WorkspaceTaskSearchPageResponse> search ← path/query hoặc xem chữ ký` | Required | GAP-015 GAP-017 |
| GET | `/api/v1/tasks/me` | TaskDiscoveryController L36 | `ResponseEntity<MyTaskPageResponse> myTasks ← path/query hoặc xem chữ ký` | Required | GAP-015 GAP-017 |
| GET | `/api/v1/tasks/{taskId}/links` | TaskLinkController L31 | `TaskLinksResponse listLinks ← path/query hoặc xem chữ ký` | Closed | GAP-033 |
| POST | `/api/v1/tasks/{taskId}/links` | TaskLinkController L36 | `ResponseEntity<TaskLinkResponse> createLink ← CreateTaskLinkRequest` | Closed | GAP-033 |
| DELETE | `/api/v1/tasks/{taskId}/links/{linkId}` | TaskLinkController L46 | `ResponseEntity<Void> deleteLink ← path/query hoặc xem chữ ký` | Closed | GAP-033 |
| GET | `/api/v1/tasks/{taskId}/watchers` | TaskWatcherController L29 | `TaskWatchersResponse getWatchers ← path/query hoặc xem chữ ký` | Closed | GAP-035 |
| POST | `/api/v1/tasks/{taskId}/watchers` | TaskWatcherController L34 | `ResponseEntity<TaskWatchersResponse> subscribe ← path/query hoặc xem chữ ký` | Closed | GAP-035 |
| DELETE | `/api/v1/tasks/{taskId}/watchers` | TaskWatcherController L45 | `ResponseEntity<Void> unsubscribe ← path/query hoặc xem chữ ký` | Closed | GAP-035 |
| GET | `/api/v1/gitci/failures/clusters` | CiFailureClusterController L54 | `ResponseEntity<CiFailureClusterPage> list ← path/query hoặc xem chữ ký` | Closed | GAP-040 |
| POST | `/api/v1/gitci/failures/cluster` | CiFailureClusterController L78 | `ResponseEntity<?> submit ← CiFailureClusterRequest` | Closed | GAP-040 |
| GET | `/api/v1/gitci/health` | GitCiHealthController L13 | `Map<String, String> health ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/task-summaries` | GitCiReadController L32 | `TaskGitSummaryBatchResponse getTaskSummaries ← path/query hoặc xem chữ ký` | Required | GAP-039 GAP-041 GAP-042 GAP-051 |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/activity` | GitCiReadController L40 | `TaskGitActivityResponse getTaskActivity ← path/query hoặc xem chữ ký` | Required | GAP-039 GAP-041 GAP-042 GAP-051 |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | GitHubRepositoryOnboardingController L32 | `GitHubRepositoryConnectionListResponse list ← path/query hoặc xem chữ ký` | Required | GAP-038 |
| POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories` | GitHubRepositoryOnboardingController L37 | `ResponseEntity<CreatedGitHubRepositoryResponse> register ← RegisterGitHubRepositoryRequest` | Required | GAP-038 |
| POST | `/api/v1/gitci/workspaces/{workspaceId}/repositories/{repositoryId}/rotate-secret` | GitHubRepositoryOnboardingController L48 | `ResponseEntity<RotatedGitHubRepositorySecretResponse> rotate ← path/query hoặc xem chữ ký` | Closed | GAP-038 |
| POST | `/api/v1/gitci/webhook/github` | GitHubWebhookController L38 | `ResponseEntity<?> receive ← HttpServletRequest` | Required | Ops / health / ingestion |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed` | GitOutboxOpsController L26 | `GitOutboxFailedPageResponse listFailed ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/{eventId}/requeue` | GitOutboxOpsController L36 | `RequeueFailedOutboxResponse requeueById ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| POST | `/api/v1/gitci/workspaces/{workspaceId}/outbox/failed/requeue` | GitOutboxOpsController L43 | `RequeueFailedOutboxResponse requeueByFilter ← RequeueFailedOutboxRequest` | Closed | Ops / health / ingestion |
| POST | `/api/v1/gitci/webhooks/git` | GitWebhookController L22 | `ResponseEntity<Map<String, String>> gitWebhook ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| POST | `/api/v1/gitci/webhooks/ci` | GitWebhookController L28 | `ResponseEntity<Map<String, String>> ciWebhook ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-request` | TaskPullRequestController L24 | `ResponseEntity<TaskPullRequestListResponse> list ← path/query hoặc xem chữ ký` | Required | GAP-039 GAP-041 GAP-042 GAP-051 |
| GET | `/api/v1/gitci/workspaces/{workspaceId}/tasks/{taskId}/pull-requests/{prId}/checks` | TaskPullRequestController L33 | `ResponseEntity<TaskPullRequestDetailsResponse> details ← path/query hoặc xem chữ ký` | Required | GAP-039 GAP-041 GAP-042 GAP-051 |
| GET | `/api/v1/workspaces/{workspaceId}/webhooks` | ChatWebhookController L40 | `ResponseEntity<List<ChatWebhookDestinationResponse>> list ← path/query hoặc xem chữ ký` | Closed | GAP-050 |
| POST | `/api/v1/workspaces/{workspaceId}/webhooks` | ChatWebhookController L47 | `ResponseEntity<ChatWebhookDestinationResponse> create ← UpsertRequest` | Closed | GAP-050 |
| PUT | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` | ChatWebhookController L55 | `ResponseEntity<ChatWebhookDestinationResponse> update ← UpsertRequest` | Closed | GAP-050 |
| DELETE | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}` | ChatWebhookController L64 | `ResponseEntity<Void> delete ← path/query hoặc xem chữ ký` | Closed | GAP-050 |
| POST | `/api/v1/workspaces/{workspaceId}/webhooks/{webhookId}/test` | ChatWebhookController L80 | `ResponseEntity<ChatWebhookTestResponse> test ← path/query hoặc xem chữ ký` | Closed | GAP-050 |
| GET | `/api/v1/notifications` | NotificationController L32 | `NotificationPage list ← path/query hoặc xem chữ ký` | Required | GAP-047 GAP-048 |
| GET | `/api/v1/notifications/unread-count` | NotificationController L39 | `Map<String, Long> unreadCount ← path/query hoặc xem chữ ký` | Required | GAP-047 GAP-048 |
| PATCH | `/api/v1/notifications/{id}/read` | NotificationController L44 | `NotificationResponse markRead ← path/query hoặc xem chữ ký` | Required | GAP-047 GAP-048 |
| POST | `/api/v1/notifications/read-all` | NotificationController L49 | `Map<String, Integer> markAllRead ← path/query hoặc xem chữ ký` | Required | GAP-047 GAP-048 |
| DELETE | `/api/v1/notifications/{id}` | NotificationController L54 | `ResponseEntity<Void> delete ← path/query hoặc xem chữ ký` | Required | API ngoài SPA · GAP-057 |
| POST | `/api/v1/notifications/devices` | NotificationDeviceController L36 | `ResponseEntity<NotificationDeviceResponse> register ← RegisterDeviceRequest` | Required | GAP-057 |
| GET | `/api/v1/notifications/devices` | NotificationDeviceController L45 | `ResponseEntity<List<NotificationDeviceResponse>> list ← path/query hoặc xem chữ ký` | Required | GAP-057 |
| DELETE | `/api/v1/notifications/devices/{deviceId}` | NotificationDeviceController L51 | `ResponseEntity<Void> delete ← path/query hoặc xem chữ ký` | Required | GAP-057 |
| GET | `/api/v1/notifications/health` | NotificationHealthController L13 | `Map<String, String> health ← path/query hoặc xem chữ ký` | Closed | Ops / health / ingestion |
| GET | `/api/v1/notifications/preferences` | NotificationSettingsController L49 | `ResponseEntity<NotificationPreferences> preferences ← xem handler` | Required | GAP-049 GAP-057 |
| PUT | `/api/v1/notifications/preferences` | NotificationSettingsController L55 | `ResponseEntity<NotificationPreferences> preferences ← PreferencesRequest` | Required | GAP-049 GAP-057 |
| GET | `/api/v1/notifications/mutes` | NotificationSettingsController L75 | `ResponseEntity<List<NotificationMuteEntry>> mutes ← path/query hoặc xem chữ ký` | Required | API ngoài SPA · GAP-057 |
| GET | `/api/v1/notifications/mute` | NotificationSettingsController L82 | `ResponseEntity<NotificationSettingsService.MuteStatus> mute ← path/query hoặc xem chữ ký` | Required | GAP-049 GAP-057 |
| POST | `/api/v1/notifications/mute` | NotificationSettingsController L90 | `ResponseEntity<Void> mute ← MuteRequest` | Required | GAP-049 GAP-057 |
| GET | `/api/v1/notifications/digest/preview` | NotificationSettingsController L98 | `ResponseEntity<NotificationDigestPreview> preview ← path/query hoặc xem chữ ký` | Closed | GAP-049 GAP-057 |

