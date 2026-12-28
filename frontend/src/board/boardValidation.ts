import { isFeatureAvailable } from '../config/features';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { ApiError, type ColumnStatusCategory } from '../types/board';
import { translate } from '../i18n/translate';
import type { Translate } from '../utils/translate';
import type { MessageKey } from '../i18n/messages.vi';

export const BOARD_NAME_MAX_LENGTH = 255;
export const BOARD_DESCRIPTION_MAX_LENGTH = 10_000;
export const COLUMN_NAME_MAX_LENGTH = 100;
export const COLUMN_WIP_LIMIT_MIN = 1;
export const COLUMN_WIP_LIMIT_MAX = 500;
export const TASK_TITLE_MAX_LENGTH = 255;
export const TASK_DESCRIPTION_MAX_LENGTH = 10_000;
export const MAX_TASK_ASSIGNEES = 10;

export function normalizeAssigneeIds(
  assigneeIds?: readonly string[] | null,
  fallbackAssigneeId?: string | null,
): string[] {
  const source = assigneeIds != null
    ? assigneeIds
    : fallbackAssigneeId
      ? [fallbackAssigneeId]
      : [];
  const seen = new Set<string>();
  const result: string[] = [];
  for (const raw of source) {
    const id = typeof raw === 'string' ? raw.trim() : '';
    if (!id || seen.has(id)) continue;
    seen.add(id);
    result.push(id);
  }
  return result;
}

export function resolveTaskAssigneeIds(task: {
  assigneeId?: string | null;
  assigneeIds?: readonly string[] | null;
}): string[] {
  return normalizeAssigneeIds(task.assigneeIds, task.assigneeId);
}

export function sameAssigneeIdList(left: readonly string[], right: readonly string[]): boolean {
  if (left.length !== right.length) return false;
  for (let i = 0; i < left.length; i += 1) {
    if (left[i] !== right[i]) return false;
  }
  return true;
}

export const DEFAULT_KANBAN_COLUMNS: ReadonlyArray<{
  name: string;
  nameKey: MessageKey;
  statusCategory: ColumnStatusCategory;
}> = [
  { name: translate('boardValidation.toDo'), nameKey: 'boardValidation.toDo', statusCategory: 'TODO' },
  { name: translate('boardValidation.inProgress'), nameKey: 'boardValidation.inProgress', statusCategory: 'IN_PROGRESS' },
  { name: translate('boardValidation.inReview'), nameKey: 'boardValidation.inReview', statusCategory: 'IN_REVIEW' },
  { name: translate('boardValidation.done'), nameKey: 'boardValidation.done', statusCategory: 'DONE' },
];

function codePointLength(value: string) {
  return [...value].length;
}

export function validateBoardName(value: string, t: Translate = translate): string | undefined {
  const name = value.trim();
  if (!name) return t('boardValidation.enterABoardName');
  if (codePointLength(name) > BOARD_NAME_MAX_LENGTH) {
    return t('boardValidation.boardNamesCannotBeLonger', { boardNameMaxLength: BOARD_NAME_MAX_LENGTH });
  }
  return undefined;
}

export function validateBoardDescription(value: string, t: Translate = translate): string | undefined {
  if (codePointLength(value) > BOARD_DESCRIPTION_MAX_LENGTH) {
    return t('boardValidation.boardDescriptionsCannotBeLonger', { count: BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale')) });
  }
  return undefined;
}

export function validateColumnName(value: string, t: Translate = translate): string | undefined {
  const name = value.trim();
  if (!name) return t('boardValidation.enterAColumnName');
  if (codePointLength(name) > COLUMN_NAME_MAX_LENGTH) {
    return t('boardValidation.columnNamesCannotBeLonger', { columnNameMaxLength: COLUMN_NAME_MAX_LENGTH });
  }
  return undefined;
}

export function validateColumnWipLimit(raw: string, t: Translate = translate): { value: number | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { value: null };
  }
  if (!/^\d+$/.test(trimmed)) {
    return {
      value: null,
      error: t('boardValidation.theWipLimitMustBe', { columnWipLimitMin: COLUMN_WIP_LIMIT_MIN, columnWipLimitMax: COLUMN_WIP_LIMIT_MAX }),
    };
  }
  const parsed = Number(trimmed);
  if (!Number.isSafeInteger(parsed) || parsed < COLUMN_WIP_LIMIT_MIN || parsed > COLUMN_WIP_LIMIT_MAX) {
    return {
      value: null,
      error: t('boardValidation.theWipLimitMustBe', { columnWipLimitMin: COLUMN_WIP_LIMIT_MIN, columnWipLimitMax: COLUMN_WIP_LIMIT_MAX }),
    };
  }
  return { value: parsed };
}

export function validateScheduleRange(startIso: string | null, dueIso: string | null, t: Translate = translate): string | undefined {
  if (!startIso || !dueIso) return undefined;
  const startMs = Date.parse(startIso);
  const dueMs = Date.parse(dueIso);
  if (Number.isNaN(startMs) || Number.isNaN(dueMs)) {
    return t('boardValidation.theStartDateOrDue');
  }
  if (startMs > dueMs) {
    return t('boardValidation.theStartDateMustBe');
  }
  return undefined;
}

export function validateTaskTitle(value: string, t: Translate = translate): string | undefined {
  const title = value.trim();
  if (!title) return t('boardValidation.enterATaskTitle');
  if (codePointLength(title) > TASK_TITLE_MAX_LENGTH) {
    return t('boardValidation.taskTitlesCannotBeLonger', { taskTitleMaxLength: TASK_TITLE_MAX_LENGTH });
  }
  return undefined;
}

export function validateTaskDescription(value: string, t: Translate = translate): string | undefined {
  if (codePointLength(value) > TASK_DESCRIPTION_MAX_LENGTH) {
    return t('boardValidation.taskDescriptionsCannotBeLonger', { count: TASK_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale')) });
  }
  return undefined;
}

export type BoardCrudField =
  | 'boardName'
  | 'boardDescription'
  | 'columnName'
  | 'columnStatusCategory'
  | 'columnWipLimit'
  | 'taskTitle'
  | 'taskDescription';

/**
 * Converts a server Bean Validation field key into localized Vietnamese copy (never renders raw English
 * Hibernate Validator messages such as "must not be blank" or "size must be between 0 and 100").
 */
export function localizedFieldError(field: BoardCrudField, value = '', t: Translate = translate): string {
  switch (field) {
    case 'boardName':
      return validateBoardName(value, t) ?? t('boardValidation.theBoardNameNeedsVisible', { boardNameMaxLength: BOARD_NAME_MAX_LENGTH });
    case 'boardDescription':
      return validateBoardDescription(value, t) ?? t('boardValidation.theBoardDescriptionIsNot');
    case 'columnName':
      return validateColumnName(value, t) ?? t('boardValidation.theColumnNameIsNot', { columnNameMaxLength: COLUMN_NAME_MAX_LENGTH });
    case 'columnStatusCategory':
      return t('boardValidation.selectAValidStatusCategory');
    case 'columnWipLimit':
      return validateColumnWipLimit(value, t).error
        ?? t('boardValidation.theWipLimitMustBe', { columnWipLimitMin: COLUMN_WIP_LIMIT_MIN, columnWipLimitMax: COLUMN_WIP_LIMIT_MAX });
    case 'taskTitle':
      return validateTaskTitle(value, t) ?? t('boardValidation.theTaskTitleIsNot', { taskTitleMaxLength: TASK_TITLE_MAX_LENGTH });
    case 'taskDescription':
      return validateTaskDescription(value, t) ?? t('boardValidation.theTaskDescriptionIsNot');
  }
}

/**
 * Maps Board/Column/Task API failures to Vietnamese user-facing copy by branching on
 * RFC 7807 `ProblemDetail.code` and HTTP status (never on raw server message strings).
 */
export function boardCrudErrorMessage(
  reason: unknown,
  fallback?: string,
  t: Translate = translate,
): string {
  const fallbackText = fallback ?? t('boardValidation.theActionFailedPleaseTry');
  if (reason instanceof ApiError) {
    if (reason.uncertain || reason.status === 0) {
      return t('boardValidation.theConnectionDroppedSoIt');
    }
    const code = problemCode(reason);
    switch (code) {
      case 'BOARD_ARCHIVED':
        return t('boardValidation.theBoardIsArchivedAnd');
      case 'BOARD_BUSY':
        return t('boardValidation.anotherActionIsUpdatingThe');
      case 'COLUMN_NOT_EMPTY':
        return isFeatureAvailable('taskDeletion')
          ? t('boardValidation.theColumnStillHasTasks')
          : t('boardValidation.theColumnStillHasTasks2');
      case 'COLUMN_LIMIT_REACHED':
        return t('boardValidation.theBoardHasReachedThe');
      case 'TASK_LIMIT_REACHED':
        return t('boardValidation.theDestinationColumnHasReached');
      case 'TASK_KEY_RANGE_EXHAUSTED':
        return t('boardValidation.theWorkspaceHasUsedUp');
      case 'FIELD_REQUIRED':
        return t('boardValidation.requiredFieldsCannotBeEmpty');
      case 'FIELD_TOO_LONG':
        return t('boardValidation.theContentIsLongerThan');
      case 'DESCRIPTION_TOO_LONG':
        return t('boardValidation.theDescriptionCannotBeLonger', { count: BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale')) });
      case 'VALIDATION_FAILED':
        return t('boardValidation.someFieldsAreNotValid');
      case 'INVALID_ASSIGNEE':
        return t('boardValidation.theSelectedAssigneeIsNo');
      case 'ASSIGNEE_LIMIT_EXCEEDED':
        return t('boardValidation.eachTaskCanHaveAt', { maxTaskAssignees: MAX_TASK_ASSIGNEES });
      case 'INVALID_DUE_DATE':
        return t('boardValidation.theDueDateIsNot');
      case 'INVALID_DATE_RANGE':
        return t('boardValidation.theDateRangeIsNot');
      case 'INVALID_WIP_LIMIT':
        return t('boardValidation.theWipLimitMustBe', { columnWipLimitMin: COLUMN_WIP_LIMIT_MIN, columnWipLimitMax: COLUMN_WIP_LIMIT_MAX });
      case 'INVALID_STORY_POINTS':
        return t('boardValidation.storyPointsMustBe1');
      case 'ISSUE_TYPE_REQUIRED':
        return t('boardValidation.theIssueTypeIsRequired');
      case 'PRECONDITION_REQUIRED':
        return t('boardValidation.loadTheLatestVersionOf');
      case 'TASK_CHANGED':
        return t('boardValidation.someoneElseUpdatedTheTask');
      case 'INVALID_IF_MATCH':
        return t('boardValidation.theTaskVersionEtagIs');
      case 'DISCOVERY_UNAVAILABLE':
        return t('boardValidation.theSystemIsBusyLoading');
      case 'TASK_ARCHIVED':
        return t('boardValidation.theTaskIsArchivedAnd');
      case 'AUTOMATION_FORBIDDEN':
        return t('boardValidation.onlyWorkspaceAdminsOrOwners');
      case 'AUTOMATION_RULE_LIMIT_REACHED':
        return t('boardValidation.theBoardHasReachedThe2');
      case 'INVALID_TRIGGER_TYPE':
      case 'INVALID_TRIGGER_CONFIG':
        return t('boardValidation.theTriggerConfigurationIsNot');
      case 'INVALID_ACTION_TYPE':
      case 'INVALID_ACTION_CONFIG':
        return t('boardValidation.theActionConfigurationIsNot');
      case 'TASK_TEMPLATE_FORBIDDEN':
        return t('boardValidation.onlyWorkspaceAdminsOrOwners2');
      case 'BUILT_IN_TEMPLATE_IMMUTABLE':
        return t('boardValidation.builtInTemplatesBugFeature');
      case 'TASK_TEMPLATE_LIMIT_REACHED':
        return t('boardValidation.theBoardHasReachedThe3');
      case 'TASK_TEMPLATE_NAME_TAKEN':
        return t('boardValidation.aTaskTemplateWithThis');
      case 'TEMPLATE_CHECKLIST_LIMIT_EXCEEDED':
        return t('boardValidation.eachTaskTemplateCanHave');
      case 'TEMPLATE_CHECKLIST_ITEM_INVALID':
        return t('boardValidation.templateChecklistItemsNeedVisible');
      case 'INVALID_TEMPLATE':
        return t('boardValidation.theSelectedTaskTemplateIs');
      case 'RECURRING_TASK_FORBIDDEN':
        return t('boardValidation.onlyWorkspaceAdminsOrOwners3');
      case 'RECURRING_TASK_LIMIT_REACHED':
        return t('boardValidation.theBoardHasReachedThe4');
      case 'INVALID_RECURRENCE_CONFIG':
        return t('boardValidation.theRecurrenceIsNotValid');
      case 'INVALID_COLUMN':
        return t('boardValidation.theSelectedColumnNoLonger');
      case 'WORKSPACE_ACCESS_DENIED':
        return t('boardValidation.youDoNotHavePermission');
      case 'RESOURCE_NOT_FOUND':
        return t('boardValidation.theDataNoLongerExists');
      case 'ROUTE_CLOSED':
        return t('boardValidation.thisDeploymentDoesNotSupport');
      case 'PERMISSION_CHECK_UNAVAILABLE':
        return t('boardValidation.workspacePermissionsCannotBeChecked');
      case 'RATE_LIMIT_EXCEEDED': {
        const wait = retryAfterSeconds(reason) ?? 5;
        return t('boardValidation.youAreDoingThatToo', { wait });
      }
      default:
        break;
    }
    if (reason.status === 401) return t('boardBulkErrors.yourSessionHasExpiredPlease');
    if (reason.status === 403) return t('boardBulkErrors.youDoNotHavePermission');
    if (reason.status === 404) return t('boardValidation.theDataNoLongerExists2');
    if (reason.status === 429) {
      const wait = retryAfterSeconds(reason) ?? 5;
      return t('boardValidation.youAreDoingThatToo', { wait });
    }
    if (reason.status >= 500) return t('boardValidation.theServerIsHavingA');
  }
  return fallbackText;
}
