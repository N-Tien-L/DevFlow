import { ApiError } from '../types/board';
import type { BoardActivityItem, WorkspaceMember } from '../types/board';
import { translate } from '../i18n/translate';
import type { Translate } from './translate';
import type { MessageKey } from '../i18n/messages.vi';

export const DELETED_USER_ID = '00000000-0000-0000-0000-000000000000';

const FIELD_LABELS: Record<string, MessageKey> = {
  title: 'activityFormat.title',
  description: 'activityFormat.description',
  priority: 'activityFormat.priority',
  assigneeId: 'activityFormat.assignee',
  dueDate: 'activityFormat.dueDate',
  comments: 'activityFormat.comments',
  columnId: 'activityFormat.column',
  position: 'activityFormat.position',
  name: 'activityFormat.name',
  statusCategory: 'activityFormat.statusCategory',
  archived: 'activityFormat.archiveStatus',
  workspaceId: 'activityFormat.workspace',
  issueType: 'activityFormat.issueType',
  storyPoints: 'activityFormat.storyPoints',
  links: 'activityFormat.dependencyLinks',
  checklist: 'activityFormat.subtaskList',
  watchers: 'activityFormat.watchers',
  backlogRank: 'activityFormat.backlogOrder',
  sprints: 'activityFormat.sprint',
  sprintId: 'activityFormat.sprint',
  assigneeIds: 'activityFormat.assignee',
  labels: 'activityFormat.labels',
  attachments: 'activityFormat.attachments',
  customFields: 'activityFormat.customFields',
  defaultBoardId: 'activityFormat.defaultBoard',
  role: 'activityFormat.role',
  ownerId: 'activityFormat.owner',
  status: 'activityFormat.status',
  startDate: 'activityFormat.startDate',
  endDate: 'activityFormat.endDate',
  goal: 'activityFormat.goal',
  wipLimit: 'activityFormat.wipLimit',
  column: 'activityFormat.column',
  automationRules: 'activityFormat.automationRules',
  recurringTasks: 'activityFormat.recurringTasks',
  taskTemplates: 'activityFormat.taskTemplates',
  filterPresets: 'activityFormat.filterPresets',
  tags: 'activityFormat.labels',
  tagMappings: 'activityFormat.labels',
  board: 'activityFormat.board',
  boardId: 'activityFormat.board',
  columns: 'activityFormat.column',
  task: 'boardPage.task',
  tasks: 'boardPage.task',
  color: 'activityFormat.color',
  scope: 'activityFormat.scope',
  deleted: 'activityFormat.deletionState',
};

export function resolveActivityActorName(
  item: Pick<BoardActivityItem, 'actorId' | 'cause'>,
  membersById: Map<string, WorkspaceMember>,
  t: Translate = translate,
): { label: string; isGit: boolean; isDeleted: boolean; avatarUrl: string | null } {
  if (item.cause === 'GIT' || item.actorId === null) {
    return { label: t('activityFormat.gitAutomation'), isGit: true, isDeleted: false, avatarUrl: null };
  }
  if (item.actorId === DELETED_USER_ID) {
    return { label: t('activityFormat.deletedUser'), isGit: false, isDeleted: true, avatarUrl: null };
  }
  const member = membersById.get(item.actorId);
  if (member) {
    return { label: member.fullName, isGit: false, isDeleted: false, avatarUrl: member.avatarUrl };
  }
  return { label: t('activityFormat.workspaceMember'), isGit: false, isDeleted: false, avatarUrl: null };
}

export function formatChangedFields(fields: string[], t: Translate = translate): string {
  if (!fields || fields.length === 0) return '';
  return [...new Set(fields.map((field) => (Object.hasOwn(FIELD_LABELS, field) ? t(FIELD_LABELS[field]) : field)))].join(', ');
}

export function describeActivityAction(item: BoardActivityItem, includeResource = true, t: Translate = translate): string {
  const resourceKind = item.resourceType === 'BOARD'
    ? t('activityFormat.board')
    : item.resourceType === 'COLUMN'
      ? t('activityFormat.column')
      : t('boardPage.task');
  const target = includeResource
    ? (item.resourceLabel ? `${resourceKind} "${item.resourceLabel}"` : resourceKind)
    : resourceKind;

  switch (item.action) {
    case 'CREATE':
      return t('activityFormat.created', { target });
    case 'DELETE':
      return t('activityFormat.deleted', { target });
    case 'ARCHIVE':
      return t('activityFormat.archived', { target });
    case 'RESTORE':
      return t('activityFormat.restored', { target });
    case 'REORDER':
      return t('activityFormat.reordered', { target });
    case 'LINK_CREATED':
      return t('activityFormat.addedADependencyLinkTo', { target });
    case 'LINK_DELETED':
      return t('activityFormat.removedADependencyLinkFrom', { target });
    case 'MOVE': {
      const from = item.sourceColumnName ?? t('activityFormat.previousColumn');
      const to = item.destinationColumnName ?? t('boardPage.newColumn');
      if (item.sourceColumnId && item.sourceColumnId === item.destinationColumnId) {
        return t('activityFormat.reorderedWithinColumn', { to });
      }
      const verb = item.cause === 'GIT' ? t('activityFormat.automaticallyMoved') : t('activityFormat.moved');
      return includeResource
        ? t('activityFormat.from', { verb, target, from, to })
        : t('activityFormat.from2', { verb, from, to });
    }
    case 'UPDATE': {
      if (item.commentOperation === 'EDIT') return includeResource ? t('activityFormat.editedACommentOn', { target }) : t('activityFormat.editedAComment');
      if (item.commentOperation === 'DELETE') return includeResource ? t('activityFormat.deletedACommentOn', { target }) : t('activityFormat.deletedAComment');
      if (item.changedFields.length === 1 && item.changedFields[0] === 'comments') {
        return includeResource ? t('activityFormat.commentedOn', { target }) : t('activityFormat.addedAComment');
      }
      const fieldsText = formatChangedFields(item.changedFields, t);
      if (fieldsText) {
        return includeResource
          ? t('activityFormat.updatedOf', { fieldsText, target })
          : t('activityFormat.updated', { fieldsText });
      }
      return t('activityFormat.updated2', { target });
    }
    default:
      return t('activityFormat.performedAnActionOn', { action: item.action, target });
  }
}

export function formatAnalyticsError(reason: unknown, t: Translate = translate): string {
  if (reason instanceof ApiError) {
    if (reason.status === 429) {
      const wait = reason.problem?.retryAfterSeconds;
      return wait
        ? t('activityFormat.tooManyDataRequestsPlease', { wait })
        : t('activityFormat.tooManyDataRequestsPlease2');
    }
  }
  return t('activityFormat.couldNotLoadProgressAnd');
}
