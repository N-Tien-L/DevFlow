export type TaskPriority = 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT';

export type TaskIssueType = 'TASK' | 'BUG' | 'FEATURE' | 'CHORE';

export type TaskLinkDirection = 'BLOCKS' | 'BLOCKED_BY';

export const FIBONACCI_STORY_POINTS = [1, 2, 3, 5, 8, 13, 21] as const;

export type ColumnStatusCategory = 'TODO' | 'IN_PROGRESS' | 'IN_REVIEW' | 'DONE';

export type BoardViewMode = 'kanban' | 'list' | 'timeline' | 'calendar';

export type FilterPresetScope = 'USER' | 'BOARD';

export type FilterDueOption = 'OVERDUE' | 'TODAY' | 'THIS_WEEK';

export interface BoardFilterCriteria {
  text: string | null;
  assigneeId: string | null;
  priority: TaskPriority | null;
  labelIds: string[];
  due: FilterDueOption | null;
  issueType: TaskIssueType | null;
  blockedOnly: boolean | null;
}

export interface BoardFilterPreset {
  id: string;
  boardId: string;
  ownerUserId: string;
  scope: FilterPresetScope;
  name: string;
  criteria: BoardFilterCriteria;
  createdAt: string;
  updatedAt: string;
}

export interface BoardFilterPresetListResponse {
  boardId: string;
  presets: BoardFilterPreset[];
}

export type BoardBulkActionType = 'MOVE' | 'ASSIGN' | 'PRIORITY' | 'ARCHIVE';

export type BulkTaskOutcomeStatus = 'SUCCEEDED' | 'FAILED';

export interface BoardBulkActionRequest {
  action: BoardBulkActionType;
  taskIds: string[];
  destinationColumnId?: string | null;
  assigneeId?: string | null;
  assigneeIds?: string[] | null;
  priority?: TaskPriority | null;
  archived?: boolean | null;
}

export interface BulkTaskItemResult {
  taskId: string;
  status: BulkTaskOutcomeStatus;
  errorCode: string | null;
  message: string | null;
}

export interface BoardBulkActionResponse {
  boardId: string;
  action: BoardBulkActionType;
  totalCount: number;
  succeededCount: number;
  failedCount: number;
  results: BulkTaskItemResult[];
}

export interface UserSummary {
  id: string;
  email: string;
  fullName: string;
  avatarUrl: string | null;
}

export interface WorkspaceSummary {
  id: string;
  name: string;
  slug: string;
  role: string;
  createdAt: string;
  /** Optional soft default-board hint; callers must verify the board is active before opening it. */
  defaultBoardId?: string | null;
}

export interface AuthResponse {
  accessToken: string;
  refreshToken: string;
  tokenType: string;
  expiresIn: number;
  user: UserSummary;
}

export interface ColumnResponse {
  id: string;
  boardId: string;
  name: string;
  position: number;
  statusCategory: ColumnStatusCategory;
  createdAt: string;
  updatedAt: string;
  wipLimit?: number | null;
}

export interface TaskLabel {
  id: string;
  name: string;
  color: string;
}

export interface BoardLabel extends TaskLabel {
  boardId: string;
}

export interface TaskChecklistItem {
  id: string;
  taskId: string;
  title: string;
  completed: boolean;
  position: number;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
}

export interface TaskWatchersResponse {
  taskId: string;
  watcherCount: number;
  watching: boolean;
  watcherIds: string[];
}

export interface TaskListItem {
  id: string;
  taskKey: string;
  columnId: string;
  title: string;
  archived?: boolean;
  priority: TaskPriority;
  assigneeId: string | null;
  assigneeIds?: string[];
  startDate?: string | null;
  dueDate: string | null;
  position: number;
  statusCategory: ColumnStatusCategory;
  updatedAt: string;
  labels: TaskLabel[];
  issueType?: TaskIssueType;
  storyPoints?: number | null;
  blockedByCount?: number;
  blocked?: boolean;
  checklistCompleted?: number;
  checklistTotal?: number;
  attachmentCount?: number;
  sprintId?: string | null;
  backlogRank?: string | null;
}

export interface TaskLinkItem {
  linkId: string;
  taskId: string;
  taskKey: string | null;
  title: string;
  columnId: string;
  statusCategory: ColumnStatusCategory;
  issueType: TaskIssueType;
  storyPoints: number | null;
  archived: boolean;
  createdAt: string;
}

export interface TaskLinkResponse {
  id: string;
  boardId: string;
  blockerTaskId: string;
  blockedTaskId: string;
  direction: TaskLinkDirection;
  target: TaskLinkItem;
  createdAt: string;
}

export interface TaskLinksResponse {
  taskId: string;
  blockedByCount: number;
  blocked: boolean;
  blocks: TaskLinkItem[];
  blockedBy: TaskLinkItem[];
}

export interface TaskDetail extends TaskListItem {
  boardId: string;
  workspaceId: string;
  description: string | null;
  createdAt: string;
  version: number;
  archived: boolean;
  archivedAt: string | null;
  archivedBy: string | null;
}

export interface ArchivedCard {
  id: string;
  taskKey: string | null;
  columnId: string;
  title: string;
  archivedAt: string;
  version: number;
}

export interface ArchivedCardPage {
  items: ArchivedCard[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  restoreAllowed: boolean;
}

export interface WorkspaceMember {
  userId: string;
  fullName: string;
  avatarUrl: string | null;
  role?: 'OWNER' | 'ADMIN' | 'MEMBER';
}

export interface WorkspaceMemberPage {
  items: WorkspaceMember[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface TaskCommentMention {
  userId: string;
  start: number;
  end: number;
}

export type CommentReactionEmoji = 'THUMBS_UP' | 'HEART' | 'LAUGH' | 'HOORAY' | 'ROCKET' | 'EYES';

export interface CommentReactionSummary {
  emoji: CommentReactionEmoji;
  count: number;
  reactedByMe: boolean;
}

export interface CommentReactionsResponse {
  taskId: string;
  commentId: string;
  reactions: CommentReactionSummary[];
}

export interface BoardPresenceResponse {
  boardId: string;
  activeUserIds: string[];
  memberCount: number;
  updatedAt: string;
}

export interface TaskComment {
  id: string;
  taskId: string;
  authorId: string;
  content: string;
  mentions?: TaskCommentMention[];
  reactions?: CommentReactionSummary[];
  createdAt: string;
  updatedAt: string;
  editedAt: string | null;
  version: number;
  /** Files of this comment. */
  attachments?: TaskAttachment[];
}

export interface TaskCommentPage {
  items: TaskComment[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface TaskAttachment {
  id: string;
  taskId: string;
  filename: string;
  contentType: string;
  byteSize: number;
  uploaderId: string;
  createdAt: string;
  image: boolean;
  /** Set when the file belongs to a comment. */
  commentId?: string | null;
}

export interface TaskAttachmentListResponse {
  items: TaskAttachment[];
  workspaceUsedBytes: number;
  workspaceQuotaBytes: number;
  maxFileBytes: number;
  maxAttachmentsPerTask: number;
}

export interface PresignTaskAttachmentResponse {
  attachmentId: string;
  uploadUrl: string;
  expiresAt: string;
  requiredHeaders: Record<string, string>;
  sanitizedFilename: string;
  contentType: string;
  byteSize: number;
}

export interface TaskAttachmentDownloadResponse {
  attachmentId: string;
  downloadUrl: string;
  expiresAt: string;
  contentType: string;
  filename: string;
  byteSize: number;
}

export interface TaskPageResponse {
  items: TaskListItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface WorkspaceTaskSearchItem {
  taskId: string;
  workspaceId: string;
  boardId: string;
  boardName: string;
  taskKey: string;
  title: string;
  status: ColumnStatusCategory;
  priority: TaskPriority;
  dueDate: string | null;
}

export interface WorkspaceTaskSearchPageResponse {
  items: WorkspaceTaskSearchItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface MyTaskItem {
  taskId: string;
  taskKey: string;
  title: string;
  columnId: string;
  boardId: string;
  boardName: string;
  workspaceId: string;
  workspaceName: string | null;
  status: ColumnStatusCategory;
  priority: TaskPriority;
  dueDate: string | null;
}

export interface MyTaskPageResponse {
  items: MyTaskItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface MyTasksQuery {
  workspaceId?: string;
  priority?: TaskPriority;
  status?: ColumnStatusCategory;
  dueFrom?: string;
  dueTo?: string;
  /** IANA zone that dueFrom/dueTo are calendar days in; the server assumes UTC without it. */
  timeZone?: string;
  sort?: 'dueDate' | 'priority' | 'status';
  direction?: 'asc' | 'desc';
  page?: number;
  size?: number;
}

export interface BoardResponse {
  id: string;
  workspaceId: string;
  name: string;
  description: string | null;
  archived: boolean;
  createdAt: string;
  updatedAt: string;
  columns: ColumnResponse[];
}

export interface BoardPageResponse {
  items: BoardSummary[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export type BoardSummary = Omit<BoardResponse, 'columns'>;

export interface BoardColumn extends ColumnResponse {
  tasks: TaskListItem[];
  totalElements: number;
  totalPages: number;
  loadedPages: number;
  complete: boolean;
  loading: boolean;
  error: string | null;
}

export interface BoardState extends Omit<BoardResponse, 'columns'> {
  columns: BoardColumn[];
}

export interface BoardActivityItem {
  id: string;
  action: string;
  resourceType: 'BOARD' | 'COLUMN' | 'TASK' | string;
  resourceId: string;
  resourceLabel: string | null;
  actorId: string | null;
  cause: 'MANUAL' | 'GIT' | string;
  changedFields: string[];
  sourceColumnId: string | null;
  sourceColumnName: string | null;
  destinationColumnId: string | null;
  destinationColumnName: string | null;
  createdAt: string;
  commentId: string | null;
  commentOperation: 'EDIT' | 'DELETE' | null;
}

export interface BoardActivityPageResponse {
  items: BoardActivityItem[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

export interface BoardProgressColumnMetric {
  columnId: string;
  name: string;
  statusCategory: ColumnStatusCategory;
  taskCount: number;
}

export interface BoardProgressPriorityMetric {
  priority: TaskPriority;
  totalCount: number;
  doneCount: number;
  pendingCount: number;
}

export interface BoardProgressDayPoint {
  date: string;
  createdCount: number;
  completedCount: number;
  gitAutoMovesCount: number;
}

export interface BoardProgressResponse {
  boardId: string;
  workspaceId: string;
  generatedAt: string;
  windowDays: number;
  totalTasks: number;
  doneTasks: number;
  pendingTasks: number;
  todoTasks: number;
  inProgressTasks: number;
  inReviewTasks: number;
  overdueTasks: number;
  unassignedTasks: number;
  completionRatePercent: number;
  columns: BoardProgressColumnMetric[];
  priorities: BoardProgressPriorityMetric[];
  dailySeries: BoardProgressDayPoint[];
}

export type SprintStatus = 'PLANNED' | 'ACTIVE' | 'COMPLETED';

export type SprintUnfinishedAction = 'MOVE_TO_BACKLOG' | 'MOVE_TO_NEXT_SPRINT';

export interface BacklogTaskItem {
  id: string;
  taskKey: string | null;
  columnId: string;
  columnName: string;
  statusCategory: ColumnStatusCategory;
  title: string;
  priority: TaskPriority;
  issueType: TaskIssueType;
  storyPoints: number | null;
  assigneeId: string | null;
  assigneeIds?: string[];
  startDate?: string | null;
  dueDate: string | null;
  sprintId: string | null;
  backlogRank: string | null;
  labels: TaskLabel[];
  blockedByCount: number;
  blocked: boolean;
  checklistCompleted: number;
  checklistTotal: number;
  attachmentCount: number;
  createdAt: string;
  updatedAt: string;
}

export interface BacklogResponse {
  boardId: string;
  workspaceId: string;
  totalCount: number;
  totalStoryPoints: number;
  items: BacklogTaskItem[];
}

export interface ReorderBacklogTaskResponse {
  taskId: string;
  boardId: string;
  backlogRank: string;
  rebalanced: boolean;
}

export interface SprintResponse {
  id: string;
  boardId: string;
  name: string;
  goal: string | null;
  status: SprintStatus;
  startDate: string | null;
  endDate: string | null;
  startedAt: string | null;
  completedAt: string | null;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
  totalTaskCount: number;
  doneTaskCount: number;
  totalStoryPoints: number;
  doneStoryPoints: number;
  tasks: BacklogTaskItem[];
}

export interface CompleteSprintResponse {
  sprint: SprintResponse;
  completedTaskCount: number;
  completedStoryPoints: number;
  movedTaskCount: number;
  movedStoryPoints: number;
  unfinishedAction: SprintUnfinishedAction;
  targetSprintId: string | null;
}

export interface DurationHistogramBucket {
  label: string;
  minHours: number;
  maxHours: number | null;
  count: number;
}

export interface DurationReportResponse {
  boardId: string;
  sprintId: string | null;
  generatedAt: string;
  windowDays: number;
  completedCount: number;
  averageHours: number;
  medianHours: number;
  p85Hours: number;
  histogram: DurationHistogramBucket[];
}

export interface CfdDayPoint {
  date: string;
  todoCount: number;
  inProgressCount: number;
  inReviewCount: number;
  doneCount: number;
}

export interface CfdReportResponse {
  boardId: string;
  sprintId: string | null;
  generatedAt: string;
  windowDays: number;
  series: CfdDayPoint[];
}

export interface BurndownDayPoint {
  date: string;
  idealRemainingPoints: number;
  actualRemainingPoints: number | null;
  idealRemainingTasks: number;
  actualRemainingTasks: number | null;
}

export interface BurndownReportResponse {
  boardId: string;
  sprintId: string | null;
  sprintName: string | null;
  sprintStatus: SprintStatus | null;
  startDate: string | null;
  endDate: string | null;
  generatedAt: string;
  totalTasks: number;
  completedTasks: number;
  totalStoryPoints: number;
  completedStoryPoints: number;
  series: BurndownDayPoint[];
}

export interface WorkloadMemberItem {
  assigneeId: string;
  assigneeName: string | null;
  taskCount: number;
  storyPoints: number;
  overdueCount: number;
  overloaded: boolean;
}

export interface WorkloadReportResponse {
  boardId: string;
  sprintId: string | null;
  generatedAt: string;
  maxTasksThreshold: number;
  maxPointsThreshold: number;
  totalActiveTasks: number;
  totalActiveStoryPoints: number;
  unassignedTaskCount: number;
  unassignedStoryPoints: number;
  unassignedOverdueCount: number;
  overloadedMemberCount: number;
  members: WorkloadMemberItem[];
}

export interface BoardScheduleColumnItem {
  columnId: string;
  name: string;
  statusCategory: ColumnStatusCategory;
  wipLimit: number | null;
  activeTaskCount: number;
  wipExceeded: boolean;
}

export interface BoardScheduleTaskItem {
  id: string;
  taskKey: string | null;
  columnId: string;
  columnName: string;
  statusCategory: ColumnStatusCategory;
  title: string;
  priority: TaskPriority;
  issueType: TaskIssueType;
  storyPoints: number | null;
  assigneeId: string | null;
  assigneeIds?: string[];
  startDate: string | null;
  dueDate: string | null;
  position: number;
  version: number;
  updatedAt: string;
  labels: TaskLabel[];
  blockedByCount: number;
  blocked: boolean;
  blockedByTaskIds: string[];
}

export interface BoardScheduleResponse {
  boardId: string;
  workspaceId: string;
  from: string;
  to: string;
  generatedAt: string;
  unscheduledCount: number;
  truncated: boolean;
  columns: BoardScheduleColumnItem[];
  tasks: BoardScheduleTaskItem[];
}

export type AutomationTriggerType =
  | 'TASK_CREATED'
  | 'TASK_MOVED_TO_COLUMN'
  | 'TASK_MOVED_TO_CATEGORY'
  | 'TASK_PRIORITY_CHANGED'
  | 'TASK_ASSIGNED'
  | 'CHECKLIST_COMPLETED';

export type AutomationActionType =
  | 'MOVE_TO_COLUMN'
  | 'SET_PRIORITY'
  | 'ASSIGN_USER'
  | 'ADD_LABEL'
  | 'ADD_COMMENT';

export type AutomationExecutionStatus = 'SUCCEEDED' | 'FAILED' | 'SKIPPED_DEPTH_LIMIT';

export interface AutomationTriggerConfig {
  columnId: string | null;
  statusCategory: ColumnStatusCategory | null;
  priority: TaskPriority | null;
  assigneeId: string | null;
}

export interface AutomationActionConfig {
  columnId: string | null;
  priority: TaskPriority | null;
  assigneeId: string | null;
  labelId: string | null;
  content: string | null;
}

export interface BoardAutomationRule {
  id: string;
  boardId: string;
  name: string;
  enabled: boolean;
  triggerType: AutomationTriggerType;
  triggerConfig: AutomationTriggerConfig;
  actionType: AutomationActionType;
  actionConfig: AutomationActionConfig;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface BoardAutomationExecution {
  id: string;
  boardId: string;
  ruleId: string | null;
  ruleName: string | null;
  triggerTaskId: string | null;
  depth: number;
  status: AutomationExecutionStatus;
  reason: string | null;
  executedAt: string;
}

export interface TaskTemplate {
  id: string;
  boardId: string;
  name: string;
  descriptionTemplate: string | null;
  defaultIssueType: TaskIssueType;
  defaultPriority: TaskPriority;
  defaultStoryPoints: number | null;
  checklistItems: string[];
  builtIn: boolean;
  builtInKey: string | null;
  createdBy: string | null;
  createdAt: string;
  updatedAt: string;
}

export type RecurringCadence = 'DAILY' | 'WEEKLY' | 'MONTHLY';

export interface RecurringTaskSchedule {
  id: string;
  boardId: string;
  columnId: string;
  templateId: string | null;
  title: string;
  description: string | null;
  priority: TaskPriority;
  issueType: TaskIssueType;
  storyPoints: number | null;
  assigneeId: string | null;
  cadence: RecurringCadence;
  intervalValue: number;
  dayOfWeek: number | null;
  dayOfMonth: number | null;
  nextRunAt: string;
  lastRunAt: string | null;
  enabled: boolean;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export type CustomFieldType = 'TEXT' | 'NUMBER' | 'SELECT' | 'DATE';

export interface BoardCustomField {
  id: string;
  boardId: string;
  name: string;
  fieldType: CustomFieldType;
  options: string[];
  required: boolean;
  position: number;
  createdBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface TaskCustomFieldEntry {
  fieldId: string;
  name: string;
  fieldType: CustomFieldType;
  options: string[];
  required: boolean;
  position: number;
  value: string | number | null;
  updatedAt: string | null;
}

export interface TaskCustomFieldsResponse {
  taskId: string;
  boardId: string;
  fields: TaskCustomFieldEntry[];
}

export interface TaskCustomFieldValueSubmission {
  fieldId: string;
  value: string | number | null;
}

export type BoardExportFormat = 'csv' | 'pdf';

export interface BoardExportDownload {
  blob: Blob;
  filename: string;
  contentType: string;
}

export interface ProblemDetail {
  type?: string;
  title?: string;
  status?: number;
  detail?: string;
  instance?: string;
  code?: string;
  correlationId?: string;
  retryAfterSeconds?: number;
  /** Field name to server validation message, from Bean Validation or domain field checks. */
  errors?: Record<string, string>;
  /** Workspaces that block an account deletion (409 `WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED`). */
  workspaces?: OwnershipBlockingWorkspace[];
}

/** A workspace the caller still owns while `otherMembers` others belong to it (auth `BlockingWorkspace`). */
export interface OwnershipBlockingWorkspace {
  id: string;
  name: string;
  otherMembers: number;
}

export class ApiError extends Error {
  readonly status: number;
  readonly problem?: ProblemDetail;
  readonly uncertain: boolean;

  constructor(
    message: string,
    status: number,
    problem?: ProblemDetail,
    uncertain = false,
  ) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.problem = problem;
    this.uncertain = uncertain;
  }
}

export function isTaskPriority(value: string): value is TaskPriority {
  return ['LOW', 'MEDIUM', 'HIGH', 'URGENT'].includes(value);
}

export function isTaskIssueType(value: string): value is TaskIssueType {
  return ['TASK', 'BUG', 'FEATURE', 'CHORE'].includes(value);
}

export function isColumnStatusCategory(value: string): value is ColumnStatusCategory {
  return ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'].includes(value);
}
