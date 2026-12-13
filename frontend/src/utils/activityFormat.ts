import { ApiError } from '../types/board';
import type { BoardActivityItem, WorkspaceMember } from '../types/board';

export const DELETED_USER_ID = '00000000-0000-0000-0000-000000000000';

const FIELD_LABELS: Record<string, string> = {
  title: 'tiêu đề',
  description: 'mô tả',
  priority: 'độ ưu tiên',
  assigneeId: 'người phụ trách',
  dueDate: 'hạn chót',
  comments: 'bình luận',
  columnId: 'cột',
  position: 'vị trí',
  name: 'tên',
  statusCategory: 'nhóm trạng thái',
  archived: 'trạng thái lưu trữ',
  workspaceId: 'workspace',
  issueType: 'loại công việc',
  storyPoints: 'story points',
  links: 'liên kết phụ thuộc',
  checklist: 'danh sách công việc con',
  watchers: 'người theo dõi',
  backlogRank: 'thứ tự backlog',
  sprints: 'sprint',
};

export function resolveActivityActorName(
  item: Pick<BoardActivityItem, 'actorId' | 'cause'>,
  membersById: Map<string, WorkspaceMember>,
): { label: string; isGit: boolean; isDeleted: boolean; avatarUrl: string | null } {
  if (item.cause === 'GIT' || item.actorId === null) {
    return { label: 'Tự động hóa Git', isGit: true, isDeleted: false, avatarUrl: null };
  }
  if (item.actorId === DELETED_USER_ID) {
    return { label: 'Người dùng đã xóa', isGit: false, isDeleted: true, avatarUrl: null };
  }
  const member = membersById.get(item.actorId);
  if (member) {
    return { label: member.fullName, isGit: false, isDeleted: false, avatarUrl: member.avatarUrl };
  }
  return { label: 'Thành viên workspace', isGit: false, isDeleted: false, avatarUrl: null };
}

export function formatChangedFields(fields: string[]): string {
  if (!fields || fields.length === 0) return '';
  return fields.map((field) => FIELD_LABELS[field] ?? field).join(', ');
}

export function describeActivityAction(item: BoardActivityItem, includeResource = true): string {
  const resourceKind = item.resourceType === 'BOARD'
    ? 'bảng'
    : item.resourceType === 'COLUMN'
      ? 'cột'
      : 'công việc';
  const target = includeResource
    ? (item.resourceLabel ? `${resourceKind} "${item.resourceLabel}"` : resourceKind)
    : resourceKind;

  switch (item.action) {
    case 'CREATE':
      return `đã tạo ${target}`;
    case 'DELETE':
      return `đã xóa ${target}`;
    case 'ARCHIVE':
      return `đã lưu trữ ${target}`;
    case 'RESTORE':
      return `đã khôi phục ${target}`;
    case 'REORDER':
      return `đã sắp xếp lại ${target}`;
    case 'LINK_CREATED':
      return `đã thêm liên kết phụ thuộc cho ${target}`;
    case 'LINK_DELETED':
      return `đã gỡ liên kết phụ thuộc khỏi ${target}`;
    case 'MOVE': {
      const from = item.sourceColumnName ?? 'cột trước';
      const to = item.destinationColumnName ?? 'cột mới';
      if (item.sourceColumnId && item.sourceColumnId === item.destinationColumnId) {
        return `đã sắp xếp lại vị trí trong cột ${to}`;
      }
      const verb = item.cause === 'GIT' ? 'tự động chuyển' : 'đã chuyển';
      return includeResource
        ? `${verb} ${target} từ ${from} -> ${to}`
        : `${verb} từ ${from} -> ${to}`;
    }
    case 'UPDATE': {
      if (item.commentOperation === 'EDIT') return includeResource ? `đã sửa bình luận trên ${target}` : 'đã sửa bình luận';
      if (item.commentOperation === 'DELETE') return includeResource ? `đã xóa bình luận trên ${target}` : 'đã xóa bình luận';
      if (item.changedFields.length === 1 && item.changedFields[0] === 'comments') {
        return includeResource ? `đã bình luận trên ${target}` : 'đã thêm bình luận';
      }
      const fieldsText = formatChangedFields(item.changedFields);
      if (fieldsText) {
        return includeResource
          ? `đã cập nhật ${fieldsText} của ${target}`
          : `đã cập nhật ${fieldsText}`;
      }
      return `đã cập nhật ${target}`;
    }
    default:
      return `đã thao tác (${item.action}) trên ${target}`;
  }
}

export function formatAnalyticsError(reason: unknown): string {
  if (reason instanceof ApiError) {
    if (reason.status === 429) {
      const wait = reason.problem?.retryAfterSeconds;
      return wait
        ? `Quá nhiều yêu cầu tải dữ liệu. Vui lòng thử lại sau ${wait} giây.`
        : 'Quá nhiều yêu cầu tải dữ liệu. Vui lòng thử lại sau ít phút.';
    }
    if (reason.problem?.detail) {
      return reason.problem.detail;
    }
    return reason.message;
  }
  return 'Không thể tải dữ liệu tiến độ và lịch sử lúc này.';
}
