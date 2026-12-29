import { ApiError, type BulkTaskItemResult } from '../types/board';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { translate } from '../i18n/translate';
import type { Translate } from '../utils/translate';

/** Maps Filter Preset backend ProblemDetail codes to clean Vietnamese UI copy. */
export function filterPresetErrorMessage(reason: unknown, fallback?: string, t: Translate = translate): string {
  const fallbackText = fallback ?? t('boardBulkErrors.couldNotUpdateTheSaved');
  const code = problemCode(reason);
  if (code === 'FILTER_PRESET_NAME_REQUIRED') return t('boardBulkErrors.enterAValidFilterName');
  if (code === 'FILTER_PRESET_NAME_TOO_LONG') return t('boardBulkErrors.filterNamesCanBeAt');
  if (code === 'FILTER_PRESET_NAME_TAKEN') return t('boardBulkErrors.aFilterWithThisName');
  if (code === 'FILTER_PRESET_LIMIT_REACHED') return t('boardBulkErrors.theLimitOf25Filters');
  if (code === 'FILTER_PRESET_FORBIDDEN') return t('boardBulkErrors.onlyWorkspaceAdminsOrOwners');
  if (code === 'INVALID_FILTER_CRITERIA' || code === 'INVALID_FILTER_SCOPE') return t('boardBulkErrors.theFilterCriteriaAreNot');
  if (code === 'BOARD_ARCHIVED') return t('boardBulkErrors.theBoardIsArchivedSo');
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (code === 'PAYLOAD_TOO_LARGE') return t('boardBulkErrors.theFilterDataIsToo');
  if (code === 'PERMISSION_CHECK_UNAVAILABLE') return t('boardBulkErrors.couldNotVerifyYourAccess');
  if (reason instanceof ApiError) {
    if (reason.status === 401) return t('boardBulkErrors.yourSessionHasExpiredPlease');
    if (reason.status === 403) return t('boardBulkErrors.onlyWorkspaceAdminsOrOwners');
    if (reason.status === 404) return t('boardBulkErrors.theFilterOrBoardNo');
  }
  return fallbackText;
}

/** Maps Bulk Action request-level ProblemDetail codes to clean Vietnamese UI copy. */
export function bulkActionErrorMessage(reason: unknown, fallback?: string, t: Translate = translate): string {
  const fallbackText = fallback ?? t('boardBulkErrors.couldNotPerformTheBulk');
  const code = problemCode(reason);
  if (code === 'INVALID_TASK_IDS') return t('boardBulkErrors.selectAtLeastOneValid');
  if (code === 'BULK_LIMIT_EXCEEDED') return t('boardBulkErrors.atMost50TasksCan');
  if (code === 'DESTINATION_COLUMN_REQUIRED') return t('boardBulkErrors.selectADestinationColumn');
  if (code === 'PRIORITY_REQUIRED') return t('boardBulkErrors.selectThePriorityToApply');
  if (code === 'INVALID_ASSIGNEE') return t('boardBulkErrors.theAssigneeIsNotIn');
  if (code === 'BOARD_ARCHIVED') return t('boardBulkErrors.theBoardIsArchivedSo2');
  if (code === 'BOARD_BUSY') return t('boardBulkErrors.someoneElseIsUpdatingThe');
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (code === 'PAYLOAD_TOO_LARGE') return t('boardBulkErrors.theRequestIsTooLarge');
  if (reason instanceof ApiError) {
    if (reason.status === 401) return t('boardBulkErrors.yourSessionHasExpiredPlease');
    if (reason.status === 403) return t('boardBulkErrors.youDoNotHavePermission');
    if (reason.status === 404) return t('boardBulkErrors.theDestinationColumnOrBoard');
  }
  return fallbackText;
}

/** Maps a single bulk item failure errorCode to concise Vietnamese text. */
export function bulkItemFailureLabel(item: Pick<BulkTaskItemResult, 'errorCode'>, t: Translate): string {
  switch (item.errorCode) {
    case 'TASK_NOT_FOUND':
      return t('boardBulkErrors.noLongerExistsOnThe');
    case 'TASK_ARCHIVED':
      return t('boardBulkErrors.hasBeenArchived');
    case 'TASK_LIMIT_REACHED':
      return t('boardBulkErrors.theDestinationColumnHasReached');
    default:
      return t('boardBulkErrors.couldNotBeUpdated');
  }
}

/** Maps Undo revert failures (409/412/404/network) to crisp Vietnamese guidance. */
export function undoErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'TASK_CHANGED' || code === 'PRECONDITION_REQUIRED' || code === 'INVALID_POSITION') {
    return t('boardBulkErrors.cannotUndoBecauseTheTask');
  }
  if (code === 'TASK_ARCHIVED') {
    return t('boardBulkErrors.cannotUndoBecauseTheTask2');
  }
  if (code === 'TASK_LIMIT_REACHED') {
    return t('boardBulkErrors.cannotUndoBecauseTheOriginal');
  }
  if (code === 'BOARD_ARCHIVED') {
    return t('boardBulkErrors.cannotUndoBecauseTheBoard');
  }
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError) {
    if (reason.status === 409 || reason.status === 412) {
      return t('boardBulkErrors.cannotUndoBecauseTheData');
    }
    if (reason.status === 404) {
      return t('boardBulkErrors.cannotUndoBecauseTheTask3');
    }
    if (reason.status === 401) {
      return t('boardBulkErrors.yourSessionHasExpiredPlease');
    }
  }
  return t('boardBulkErrors.cannotUndoBecauseOfA');
}
