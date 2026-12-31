import { problemCode } from '../../../api/problemDetail';
import { boardCrudErrorMessage } from '../../../board/boardValidation';
import { ApiError } from '../../../types/board';
import type { Translate } from '../../../utils/translate';

export function errorText(reason: unknown, t: Translate) {
  if (reason instanceof ApiError) {
    const code = problemCode(reason);
    if (code === 'INVALID_DATE_RANGE') return t('boardValidation.theStartDateMustBe');
    if (reason.status === 401) return t('taskDetail.yourSessionHasExpiredSign');
    if (reason.status === 403) return t('taskDetail.youDoNotHavePermission');
    if (reason.status === 404) return t('taskDetail.theTaskNoLongerExists');
    if (reason.status === 409) return t('taskDetail.theBoardIsBeingUpdated');
    if (reason.status === 412) return t('taskDetail.someoneElseUpdatedTheTask');
    if (reason.status === 413) return t('taskDetail.theContentIsLargerThan');
    if (reason.status === 428) return t('boardValidation.loadTheLatestVersionOf');
    if (reason.status === 429) return t('boardBulkErrors.youAreDoingThatToo', { value: reason.problem?.retryAfterSeconds ?? 5 });
    if (reason.status === 0 || reason.uncertain) return t('taskDetail.itIsUnknownWhetherThe');
    return boardCrudErrorMessage(reason, undefined, t);
  }
  if (reason instanceof Error && reason.message) return reason.message;
  return t('taskDetail.couldNotReachTheServer');
}
