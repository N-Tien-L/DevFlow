import { ApiError, type BulkTaskItemResult } from '../types/board';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';

/** Maps Filter Preset backend ProblemDetail codes to clean Vietnamese UI copy. */
export function filterPresetErrorMessage(reason: unknown, fallback = 'Không thể cập nhật bộ lọc đã lưu.'): string {
  const code = problemCode(reason);
  if (code === 'FILTER_PRESET_NAME_REQUIRED') return 'Vui lòng nhập tên bộ lọc hợp lệ.';
  if (code === 'FILTER_PRESET_NAME_TOO_LONG') return 'Tên bộ lọc tối đa 80 ký tự.';
  if (code === 'FILTER_PRESET_NAME_TAKEN') return 'Đã có bộ lọc cùng tên trong phạm vi này.';
  if (code === 'FILTER_PRESET_LIMIT_REACHED') return 'Đã đạt giới hạn 25 bộ lọc cho phạm vi này.';
  if (code === 'FILTER_PRESET_FORBIDDEN') return 'Chỉ quản trị viên hoặc chủ workspace mới được quản lý bộ lọc chung của bảng.';
  if (code === 'INVALID_FILTER_CRITERIA' || code === 'INVALID_FILTER_SCOPE') return 'Điều kiện bộ lọc không hợp lệ.';
  if (code === 'BOARD_ARCHIVED') return 'Board đã lưu trữ nên không thể thay đổi bộ lọc.';
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return `Bạn thao tác quá nhanh. Thử lại sau ${retryAfterSeconds(reason) ?? 5} giây.`;
  }
  if (code === 'PAYLOAD_TOO_LARGE') return 'Dữ liệu bộ lọc vượt quá kích thước cho phép.';
  if (code === 'PERMISSION_CHECK_UNAVAILABLE') return 'Không thể xác minh quyền truy cập lúc này. Vui lòng thử lại.';
  if (reason instanceof ApiError) {
    if (reason.status === 401) return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    if (reason.status === 403) return 'Chỉ quản trị viên hoặc chủ workspace mới được quản lý bộ lọc chung của bảng.';
    if (reason.status === 404) return 'Bộ lọc hoặc bảng không còn tồn tại.';
  }
  return fallback;
}

/** Maps Bulk Action request-level ProblemDetail codes to clean Vietnamese UI copy. */
export function bulkActionErrorMessage(reason: unknown, fallback = 'Không thể thực hiện thao tác hàng loạt.'): string {
  const code = problemCode(reason);
  if (code === 'INVALID_TASK_IDS') return 'Vui lòng chọn ít nhất 1 công việc hợp lệ.';
  if (code === 'BULK_LIMIT_EXCEEDED') return 'Chỉ có thể xử lý tối đa 50 công việc trong một lượt.';
  if (code === 'DESTINATION_COLUMN_REQUIRED') return 'Vui lòng chọn cột đích để di chuyển.';
  if (code === 'PRIORITY_REQUIRED') return 'Vui lòng chọn độ ưu tiên cần áp dụng.';
  if (code === 'INVALID_ASSIGNEE') return 'Người phụ trách không thuộc workspace này.';
  if (code === 'BOARD_ARCHIVED') return 'Board đã lưu trữ nên không thể cập nhật công việc.';
  if (code === 'BOARD_BUSY') return 'Board đang có người khác cập nhật. Vui lòng thử lại sau giây lát.';
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return `Bạn thao tác quá nhanh. Thử lại sau ${retryAfterSeconds(reason) ?? 5} giây.`;
  }
  if (code === 'PAYLOAD_TOO_LARGE') return 'Yêu cầu vượt quá kích thước cho phép.';
  if (reason instanceof ApiError) {
    if (reason.status === 401) return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    if (reason.status === 403) return 'Bạn không có quyền thực hiện thao tác này.';
    if (reason.status === 404) return 'Cột đích hoặc bảng không còn tồn tại.';
  }
  return fallback;
}

/** Maps a single bulk item failure errorCode to concise Vietnamese text. */
export function bulkItemFailureLabel(item: Pick<BulkTaskItemResult, 'errorCode'>): string {
  switch (item.errorCode) {
    case 'TASK_NOT_FOUND':
      return 'không còn tồn tại trên bảng';
    case 'TASK_ARCHIVED':
      return 'đã được lưu trữ';
    case 'TASK_LIMIT_REACHED':
      return 'cột đích đã đạt giới hạn công việc';
    default:
      return 'không thể cập nhật';
  }
}

/** Maps Undo revert failures (409/412/404/network) to crisp Vietnamese guidance. */
export function undoErrorMessage(reason: unknown): string {
  const code = problemCode(reason);
  if (code === 'TASK_CHANGED' || code === 'PRECONDITION_REQUIRED' || code === 'INVALID_POSITION') {
    return 'Không thể hoàn tác vì công việc vừa được thay đổi bởi thao tác khác. Dữ liệu bảng đã được đồng bộ lại.';
  }
  if (code === 'TASK_ARCHIVED') {
    return 'Không thể hoàn tác vì công việc đã bị lưu trữ. Dữ liệu bảng đã được đồng bộ lại.';
  }
  if (code === 'TASK_LIMIT_REACHED') {
    return 'Không thể hoàn tác vì cột cũ đã đầy. Dữ liệu bảng đã được đồng bộ lại.';
  }
  if (code === 'BOARD_ARCHIVED') {
    return 'Không thể hoàn tác vì bảng đã được lưu trữ.';
  }
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return `Bạn thao tác quá nhanh. Thử lại sau ${retryAfterSeconds(reason) ?? 5} giây.`;
  }
  if (reason instanceof ApiError) {
    if (reason.status === 409 || reason.status === 412) {
      return 'Không thể hoàn tác do dữ liệu vừa thay đổi đồng thời. Bảng đã được tải lại trạng thái mới nhất.';
    }
    if (reason.status === 404) {
      return 'Không thể hoàn tác vì công việc hoặc cột cũ không còn tồn tại. Dữ liệu bảng đã được tải lại.';
    }
    if (reason.status === 401) {
      return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    }
  }
  return 'Không thể hoàn tác do lỗi kết nối hoặc máy chủ. Dữ liệu bảng đang được đồng bộ lại.';
}
