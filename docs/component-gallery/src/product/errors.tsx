import { useGallery } from "@/gallery";

/** Readable text for the error codes the board models throw. The API client maps the same codes from ProblemDetail. */
const messages: Record<string, readonly [string, string]> = {
  NOT_FOUND: ["Nội dung này không còn tồn tại hoặc bạn không còn quyền xem.", "This item no longer exists or you can no longer view it."],
  TASK_NOT_FOUND: ["Công việc không còn trên board này.", "This task is no longer on the board."],
  FORBIDDEN: ["Bạn không có quyền thực hiện thao tác này.", "You do not have permission to do this."],
  BOARD_ARCHIVED: ["Board đã lưu trữ nên không thể thay đổi.", "This board is archived and cannot be changed."],
  TASK_ARCHIVED: ["Công việc đã lưu trữ. Hãy khôi phục trước khi thay đổi.", "This task is archived. Restore it before making changes."],
  REMOTE_DELETED: ["Công việc đã bị xóa từ phiên khác.", "This task was deleted in another session."],
  VERSION_CONFLICT: ["Công việc vừa được cập nhật ở nơi khác. Tải bản mới rồi thử lại.", "This task was just updated elsewhere. Load the latest version and try again."],
  CONFLICT: ["Dữ liệu vừa thay đổi. Hãy tải lại rồi thử lại.", "The data just changed. Reload and try again."],
  RATE_LIMITED: ["Bạn thao tác quá nhanh. Hãy đợi một chút rồi thử lại.", "You are doing this too quickly. Wait a moment and try again."],
  TEMPORARILY_UNAVAILABLE: ["Dịch vụ tạm thời không khả dụng. Hãy thử lại.", "The service is temporarily unavailable. Try again."],
  SEND_FAILED: ["Chưa gửi được. Nội dung của bạn vẫn còn, hãy thử lại.", "Not sent. Your text is still here, so try again."],
  COLUMN_NOT_EMPTY: ["Chuyển hoặc lưu trữ hết công việc trước khi xóa cột.", "Move or archive every task before deleting this column."],
  COLUMN_NOT_FOUND: ["Cột không còn tồn tại.", "This column no longer exists."],
  COLUMN_LIMIT_REACHED: ["Một board có tối đa 100 cột.", "A board can have up to 100 columns."],
  STATUS_CATEGORY_REQUIRED: ["Chọn nhóm trạng thái cho cột.", "Choose a status category for the column."],
  INVALID_WIP_LIMIT: ["Giới hạn WIP phải từ 1 đến 500.", "The WIP limit must be between 1 and 500."],
  INVALID_NAME: ["Tên không được để trống và không vượt giới hạn.", "Enter a name within the length limit."],
  NAME_MISMATCH: ["Tên nhập vào chưa khớp.", "The name you entered does not match."],
  INVALID_TITLE: ["Tiêu đề cần từ 1 đến 255 ký tự.", "The title must be 1 to 255 characters."],
  INVALID_DESCRIPTION: ["Mô tả tối đa 10.000 ký tự.", "The description can be up to 10,000 characters."],
  INVALID_ASSIGNEE: ["Người nhận không thuộc workspace này.", "The assignee is not a member of this workspace."],
  INVALID_STORY_POINTS: ["Story point phải là số nguyên từ 0 đến 100.", "Story points must be a whole number from 0 to 100."],
  INVALID_PRIORITY: ["Độ ưu tiên không hợp lệ.", "The priority is not valid."],
  INVALID_START_DATE: ["Ngày bắt đầu không hợp lệ.", "The start date is not valid."],
  INVALID_DUE_DATE: ["Hạn hoàn thành không hợp lệ.", "The due date is not valid."],
  INVALID_DATE: ["Ngày không hợp lệ.", "The date is not valid."],
  INVALID_DATE_RANGE: ["Ngày kết thúc phải bằng hoặc sau ngày bắt đầu.", "The end date must be on or after the start date."],
  INVALID_TASK_IDS: ["Chọn ít nhất một công việc.", "Select at least one task."],
  BULK_LIMIT_EXCEEDED: ["Mỗi lượt xử lý tối đa 50 công việc.", "You can update up to 50 tasks at a time."],
  INVALID_FILTER_CRITERIA: ["Điều kiện lọc không hợp lệ.", "The filter is not valid."],
  FILTER_PRESET_NAME_CONFLICT: ["Đã có bộ lọc cùng tên trong phạm vi này.", "A preset with this name already exists in this scope."],
  FILTER_PRESET_LIMIT_REACHED: ["Mỗi phạm vi có tối đa 25 bộ lọc.", "Each scope can have up to 25 presets."],
  LABEL_NAME_TAKEN: ["Board đã có nhãn cùng tên.", "The board already has a label with this name."],
  LABEL_LIMIT_REACHED: ["Một board có tối đa 50 nhãn.", "A board can have up to 50 labels."],
  TASK_LABEL_LIMIT_REACHED: ["Một công việc có tối đa 10 nhãn.", "A task can have up to 10 labels."],
  INVALID_LABEL_NAME: ["Tên nhãn cần từ 1 đến 50 ký tự.", "The label name must be 1 to 50 characters."],
  INVALID_LABEL_COLOR: ["Màu nhãn không hợp lệ.", "The label color is not valid."],
  TASK_SELF_LINK: ["Công việc không thể phụ thuộc vào chính nó.", "A task cannot depend on itself."],
  TASK_DEPENDENCY_CYCLE: ["Không thể thêm vì sẽ tạo vòng lặp phụ thuộc.", "This would create a circular dependency."],
  TASK_LINK_ALREADY_EXISTS: ["Hai công việc này đã được liên kết.", "These tasks are already linked."],
  TASK_LINK_LIMIT_REACHED: ["Mỗi chiều có tối đa 25 liên kết.", "Each direction can have up to 25 links."],
  ACTIVE_SPRINT_EXISTS: ["Board đang có một sprint hoạt động. Hãy hoàn tất sprint đó trước.", "The board already has an active sprint. Complete it first."],
  INVALID_SPRINT_STATE: ["Sprint đã đổi trạng thái nên không làm được thao tác này.", "The sprint changed state, so this action is not available."],
  INVALID_DESTINATION_SPRINT: ["Sprint đích không còn nhận công việc.", "The destination sprint no longer accepts tasks."],
  SPRINT_NOT_FOUND: ["Sprint không còn tồn tại.", "This sprint no longer exists."],
  SPRINT_LIMIT_REACHED: ["Board đã đạt số sprint tối đa.", "The board has reached its sprint limit."],
  TASK_NOT_IN_BACKLOG: ["Công việc không còn trong backlog.", "This task is no longer in the backlog."],
  INVALID_GOAL: ["Mục tiêu sprint quá dài.", "The sprint goal is too long."],
  INVALID_POSITION: ["Vị trí vừa thay đổi. Hãy tải lại rồi thử lại.", "The position just changed. Reload and try again."],
  INVALID_WINDOW: ["Khoảng ngày không hợp lệ.", "The date window is not valid."],
  INVALID_THRESHOLD: ["Ngưỡng phải là số nguyên trong khoảng cho phép.", "The threshold must be a whole number within the allowed range."],
  NETWORK_ERROR: ["Không tải được dữ liệu. Kiểm tra kết nối rồi thử lại.", "Could not load the data. Check your connection and try again."],
  EXPORT_LIMIT_EXCEEDED: ["Board vượt giới hạn xuất dữ liệu.", "The board exceeds the export limit."],
  AUTOMATION_RULE_LIMIT_REACHED: ["Một board có tối đa 50 quy tắc.", "A board can have up to 50 rules."],
  INVALID_TRIGGER_TYPE: ["Sự kiện kích hoạt không hợp lệ.", "The trigger is not valid."],
  INVALID_TRIGGER_CONFIG: ["Chọn điều kiện cho sự kiện kích hoạt.", "Choose a condition for the trigger."],
  INVALID_ACTION_TYPE: ["Hành động không hợp lệ.", "The action is not valid."],
  INVALID_ACTION_CONFIG: ["Chọn hoặc nhập giá trị cho hành động.", "Choose or enter a value for the action."],
  TASK_TEMPLATE_LIMIT_REACHED: ["Một board có tối đa 30 mẫu tự tạo.", "A board can have up to 30 custom templates."],
  BUILT_IN_TEMPLATE_IMMUTABLE: ["Không thể sửa hoặc xóa mẫu có sẵn.", "Built-in templates cannot be edited or deleted."],
  TASK_TEMPLATE_NAME_TAKEN: ["Board đã có mẫu cùng tên.", "The board already has a template with this name."],
  TEMPLATE_CHECKLIST_LIMIT_EXCEEDED: ["Checklist của mẫu có tối đa 20 mục.", "A template checklist can have up to 20 items."],
  TEMPLATE_CHECKLIST_ITEM_INVALID: ["Mỗi mục checklist có tối đa 200 ký tự.", "Each checklist item can be up to 200 characters."],
  INVALID_TEMPLATE: ["Mẫu đã chọn không còn trên board này.", "The selected template is no longer on this board."],
  INVALID_COLUMN: ["Cột đã chọn không còn trên board này.", "The selected column is no longer on this board."],
  INVALID_TASK_TYPE: ["Loại công việc không hợp lệ.", "The task type is not valid."],
  RECURRING_TASK_LIMIT_REACHED: ["Một board có tối đa 30 lịch lặp.", "A board can have up to 30 recurring schedules."],
  RECURRING_DISABLED: ["Lịch lặp đang tắt.", "This recurring schedule is disabled."],
  INVALID_RECURRENCE_CONFIG: ["Chu kỳ không hợp lệ. Hằng ngày: 1–30 ngày. Hằng tuần, hằng tháng: 1–12. Ngày trong tháng: 1–28.", "The recurrence is not valid. Daily: 1–30 days. Weekly and monthly: 1–12. Day of month: 1–28."],
  CUSTOM_FIELD_NAME_CONFLICT: ["Board đã có trường cùng tên.", "The board already has a field with this name."],
  CUSTOM_FIELD_LIMIT_REACHED: ["Board đã đạt số trường tùy chỉnh tối đa.", "The board has reached its custom field limit."],
  CUSTOM_FIELD_NOT_FOUND: ["Trường tùy chỉnh không còn tồn tại.", "This custom field no longer exists."],
  CUSTOM_FIELD_REQUIRED: ["Điền đủ các trường bắt buộc.", "Fill in every required field."],
  INVALID_CUSTOM_FIELD_TYPE: ["Loại trường không hợp lệ.", "The field type is not valid."],
  INVALID_SELECT_OPTIONS: ["Danh sách lựa chọn không hợp lệ.", "The list of options is not valid."],
  INVALID_SELECT_OPTION: ["Lựa chọn không còn trong danh sách.", "This option is no longer in the list."],
  INVALID_FIELD_VALUE: ["Giá trị không đúng với loại trường.", "The value does not match the field type."],
};

export function errorText(code: string, t: (vi: string, en: string) => string) {
  const known = messages[code];
  if (known) return t(...known);
  // Text that already reads as a sentence passes through. An unknown code gets a general message.
  return /^[A-Z][A-Z0-9_]+$/.test(code)
    ? t("Chưa thực hiện được. Hãy thử lại.", "That did not work. Try again.")
    : code;
}

export function ErrorText({ code }: { code: string }) {
  const { t } = useGallery();
  return <span data-error-code={code}>{errorText(code, t)}</span>;
}
