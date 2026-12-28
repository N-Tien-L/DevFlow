import { isFeatureAvailable } from '../config/features';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { ApiError, type ColumnStatusCategory } from '../types/board';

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
  statusCategory: ColumnStatusCategory;
}> = [
  { name: 'Cần làm', statusCategory: 'TODO' },
  { name: 'Đang làm', statusCategory: 'IN_PROGRESS' },
  { name: 'Chờ duyệt', statusCategory: 'IN_REVIEW' },
  { name: 'Hoàn thành', statusCategory: 'DONE' },
];

function codePointLength(value: string) {
  return [...value].length;
}

export function validateBoardName(value: string): string | undefined {
  const name = value.trim();
  if (!name) return 'Vui lòng nhập tên board.';
  if (codePointLength(name) > BOARD_NAME_MAX_LENGTH) {
    return `Tên board không được dài quá ${BOARD_NAME_MAX_LENGTH} ký tự.`;
  }
  return undefined;
}

export function validateBoardDescription(value: string): string | undefined {
  if (codePointLength(value) > BOARD_DESCRIPTION_MAX_LENGTH) {
    return `Mô tả board không được dài quá ${BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString('vi-VN')} ký tự.`;
  }
  return undefined;
}

export function validateColumnName(value: string): string | undefined {
  const name = value.trim();
  if (!name) return 'Vui lòng nhập tên cột.';
  if (codePointLength(name) > COLUMN_NAME_MAX_LENGTH) {
    return `Tên cột không được dài quá ${COLUMN_NAME_MAX_LENGTH} ký tự.`;
  }
  return undefined;
}

export function validateColumnWipLimit(raw: string): { value: number | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) {
    return { value: null };
  }
  if (!/^\d+$/.test(trimmed)) {
    return {
      value: null,
      error: `Giới hạn WIP phải là số nguyên từ ${COLUMN_WIP_LIMIT_MIN} đến ${COLUMN_WIP_LIMIT_MAX} hoặc để trống.`,
    };
  }
  const parsed = Number(trimmed);
  if (!Number.isSafeInteger(parsed) || parsed < COLUMN_WIP_LIMIT_MIN || parsed > COLUMN_WIP_LIMIT_MAX) {
    return {
      value: null,
      error: `Giới hạn WIP phải là số nguyên từ ${COLUMN_WIP_LIMIT_MIN} đến ${COLUMN_WIP_LIMIT_MAX} hoặc để trống.`,
    };
  }
  return { value: parsed };
}

export function validateScheduleRange(startIso: string | null, dueIso: string | null): string | undefined {
  if (!startIso || !dueIso) return undefined;
  const startMs = Date.parse(startIso);
  const dueMs = Date.parse(dueIso);
  if (Number.isNaN(startMs) || Number.isNaN(dueMs)) {
    return 'Ngày bắt đầu hoặc hạn hoàn thành không hợp lệ.';
  }
  if (startMs > dueMs) {
    return 'Ngày bắt đầu phải trước hoặc bằng hạn hoàn thành.';
  }
  return undefined;
}

export function validateTaskTitle(value: string): string | undefined {
  const title = value.trim();
  if (!title) return 'Vui lòng nhập tiêu đề công việc.';
  if (codePointLength(title) > TASK_TITLE_MAX_LENGTH) {
    return `Tiêu đề công việc không được dài quá ${TASK_TITLE_MAX_LENGTH} ký tự.`;
  }
  return undefined;
}

export function validateTaskDescription(value: string): string | undefined {
  if (codePointLength(value) > TASK_DESCRIPTION_MAX_LENGTH) {
    return `Mô tả công việc không được dài quá ${TASK_DESCRIPTION_MAX_LENGTH.toLocaleString('vi-VN')} ký tự.`;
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
export function localizedFieldError(field: BoardCrudField, value = ''): string {
  switch (field) {
    case 'boardName':
      return validateBoardName(value) ?? `Tên board cần có ký tự hiển thị (tối đa ${BOARD_NAME_MAX_LENGTH} ký tự, không chỉ gồm thẻ HTML hay khoảng trắng).`;
    case 'boardDescription':
      return validateBoardDescription(value) ?? 'Mô tả board chưa hợp lệ. Vui lòng kiểm tra lại.';
    case 'columnName':
      return validateColumnName(value) ?? `Tên cột không hợp lệ (tối đa ${COLUMN_NAME_MAX_LENGTH} ký tự và phải có ký tự hiển thị).`;
    case 'columnStatusCategory':
      return 'Vui lòng chọn nhóm trạng thái hợp lệ cho cột.';
    case 'columnWipLimit':
      return validateColumnWipLimit(value).error
        ?? `Giới hạn WIP phải là số nguyên từ ${COLUMN_WIP_LIMIT_MIN} đến ${COLUMN_WIP_LIMIT_MAX} hoặc để trống.`;
    case 'taskTitle':
      return validateTaskTitle(value) ?? `Tiêu đề công việc không hợp lệ (tối đa ${TASK_TITLE_MAX_LENGTH} ký tự và phải có ký tự hiển thị).`;
    case 'taskDescription':
      return validateTaskDescription(value) ?? 'Mô tả công việc chưa hợp lệ. Vui lòng kiểm tra lại.';
  }
}

/**
 * Maps Board/Column/Task API failures to Vietnamese user-facing copy by branching on
 * RFC 7807 `ProblemDetail.code` and HTTP status (never on raw server message strings).
 */
export function boardCrudErrorMessage(
  reason: unknown,
  fallback = 'Thao tác không thành công. Vui lòng thử lại.',
): string {
  if (reason instanceof ApiError) {
    if (reason.uncertain || reason.status === 0) {
      return 'Chưa xác định được máy chủ đã lưu thay đổi hay chưa do mất kết nối. Hãy kiểm tra lại trước khi thử lại.';
    }
    const code = problemCode(reason);
    switch (code) {
      case 'BOARD_ARCHIVED':
        return 'Board đang ở trạng thái lưu trữ nên không thể thay đổi. Hãy khôi phục board trước.';
      case 'BOARD_BUSY':
        return 'Board đang được cập nhật bởi thao tác khác. Vui lòng thử lại sau giây lát.';
      case 'COLUMN_NOT_EMPTY':
        return isFeatureAvailable('taskDeletion')
          ? 'Cột vẫn còn công việc nên chưa thể xóa hoặc đổi nhóm trạng thái. Hãy chuyển hoặc xóa công việc trước.'
          : 'Cột vẫn còn công việc nên chưa thể đổi nhóm trạng thái. Hãy chuyển công việc sang cột khác trước.';
      case 'COLUMN_LIMIT_REACHED':
        return 'Board đã đạt giới hạn tối đa 100 cột.';
      case 'TASK_LIMIT_REACHED':
        return 'Cột đích đã đạt giới hạn số lượng công việc.';
      case 'TASK_KEY_RANGE_EXHAUSTED':
        return 'Workspace đã sử dụng hết giới hạn mã công việc (9999).';
      case 'FIELD_REQUIRED':
        return 'Thông tin bắt buộc không được để trống hoặc chỉ gồm thẻ HTML.';
      case 'FIELD_TOO_LONG':
        return 'Nội dung vượt quá độ dài tối đa cho phép.';
      case 'DESCRIPTION_TOO_LONG':
        return `Mô tả không được vượt quá ${BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString('vi-VN')} ký tự.`;
      case 'VALIDATION_FAILED':
        return 'Một số trường thông tin chưa hợp lệ. Vui lòng kiểm tra lại.';
      case 'INVALID_ASSIGNEE':
        return 'Người phụ trách được chọn không còn thuộc workspace này.';
      case 'ASSIGNEE_LIMIT_EXCEEDED':
        return `Mỗi công việc chỉ có thể giao tối đa ${MAX_TASK_ASSIGNEES} người phụ trách.`;
      case 'INVALID_DUE_DATE':
        return 'Hạn chót không hợp lệ. Vui lòng chọn ngày giờ hợp lệ.';
      case 'INVALID_DATE_RANGE':
        return 'Khoảng thời gian không hợp lệ. Ngày bắt đầu phải trước hoặc bằng hạn hoàn thành.';
      case 'INVALID_WIP_LIMIT':
        return `Giới hạn WIP phải là số nguyên từ ${COLUMN_WIP_LIMIT_MIN} đến ${COLUMN_WIP_LIMIT_MAX} hoặc để trống.`;
      case 'INVALID_STORY_POINTS':
        return 'Story Points phải là một trong các giá trị 1, 2, 3, 5, 8, 13, 21 hoặc để trống.';
      case 'ISSUE_TYPE_REQUIRED':
        return 'Loại công việc không được để trống.';
      case 'PRECONDITION_REQUIRED':
        return 'Cần tải phiên bản mới nhất của công việc trước khi lưu.';
      case 'TASK_CHANGED':
        return 'Công việc đã được người khác cập nhật. Vui lòng tải lại trước khi thử tiếp.';
      case 'INVALID_IF_MATCH':
        return 'Phiên bản công việc (ETag) không hợp lệ. Vui lòng tải lại công việc.';
      case 'DISCOVERY_UNAVAILABLE':
        return 'Hệ thống đang bận khi tải dữ liệu lịch. Vui lòng thử lại sau.';
      case 'TASK_ARCHIVED':
        return 'Công việc đã lưu trữ nên không thể thay đổi.';
      case 'AUTOMATION_FORBIDDEN':
        return 'Chỉ quản trị viên hoặc chủ sở hữu workspace mới có thể quản lý quy tắc tự động.';
      case 'AUTOMATION_RULE_LIMIT_REACHED':
        return 'Board đã đạt giới hạn tối đa 50 quy tắc tự động.';
      case 'INVALID_TRIGGER_TYPE':
      case 'INVALID_TRIGGER_CONFIG':
        return 'Cấu hình điều kiện kích hoạt (trigger) chưa hợp lệ hoặc đối tượng không thuộc board này.';
      case 'INVALID_ACTION_TYPE':
      case 'INVALID_ACTION_CONFIG':
        return 'Cấu hình hành động tự động (action) chưa hợp lệ hoặc đối tượng không thuộc board này.';
      case 'TASK_TEMPLATE_FORBIDDEN':
        return 'Chỉ quản trị viên hoặc chủ sở hữu workspace mới có thể quản lý mẫu công việc.';
      case 'BUILT_IN_TEMPLATE_IMMUTABLE':
        return 'Mẫu mặc định (Bug / Feature) không thể chỉnh sửa hoặc xóa.';
      case 'TASK_TEMPLATE_LIMIT_REACHED':
        return 'Board đã đạt giới hạn tối đa 30 mẫu công việc tùy chỉnh.';
      case 'TASK_TEMPLATE_NAME_TAKEN':
        return 'Tên mẫu công việc đã tồn tại trên board này.';
      case 'TEMPLATE_CHECKLIST_LIMIT_EXCEEDED':
        return 'Mỗi mẫu công việc chỉ được chứa tối đa 20 mục checklist.';
      case 'TEMPLATE_CHECKLIST_ITEM_INVALID':
        return 'Mục checklist trong mẫu phải có nội dung hiển thị (tối đa 200 ký tự).';
      case 'INVALID_TEMPLATE':
        return 'Mẫu công việc được chọn không hợp lệ hoặc không thuộc board này.';
      case 'RECURRING_TASK_FORBIDDEN':
        return 'Chỉ quản trị viên hoặc chủ sở hữu workspace mới có thể quản lý công việc định kỳ.';
      case 'RECURRING_TASK_LIMIT_REACHED':
        return 'Board đã đạt giới hạn tối đa 30 lịch công việc định kỳ.';
      case 'INVALID_RECURRENCE_CONFIG':
        return 'Cấu hình chu kỳ lặp chưa hợp lệ (Hàng ngày: 1–30 ngày; Hàng tuần: thứ 2–CN; Hàng tháng: ngày 1–28).';
      case 'INVALID_COLUMN':
        return 'Cột được chọn không còn tồn tại trên board này.';
      case 'WORKSPACE_ACCESS_DENIED':
        return 'Bạn không có quyền thao tác trong workspace này.';
      case 'RESOURCE_NOT_FOUND':
        return 'Dữ liệu không còn tồn tại hoặc bạn không có quyền truy cập.';
      case 'ROUTE_CLOSED':
        return 'Bản triển khai này không hỗ trợ thao tác vừa chọn.';
      case 'PERMISSION_CHECK_UNAVAILABLE':
        return 'Hệ thống tạm thời chưa kiểm tra được quyền workspace. Vui lòng thử lại sau.';
      case 'RATE_LIMIT_EXCEEDED': {
        const wait = retryAfterSeconds(reason) ?? 5;
        return `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${wait} giây.`;
      }
      default:
        break;
    }
    if (reason.status === 401) return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    if (reason.status === 403) return 'Bạn không có quyền thực hiện thao tác này.';
    if (reason.status === 404) return 'Dữ liệu không còn tồn tại hoặc đã bị xóa.';
    if (reason.status === 429) {
      const wait = retryAfterSeconds(reason) ?? 5;
      return `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${wait} giây.`;
    }
    if (reason.status >= 500) return 'Máy chủ đang gặp sự cố tạm thời. Vui lòng thử lại sau.';
  }
  return fallback;
}
