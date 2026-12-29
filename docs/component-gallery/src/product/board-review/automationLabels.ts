import type { ActionType, AutomationExecution, AutomationRule, Cadence, TriggerType } from "./automation";
import type { State, Work } from "./model";
import type { LabelDef } from "./labelsDeps";

type Text = readonly [string, string];
type Translate = (vi: string, en: string) => string;

export const triggerLabels: Record<TriggerType, Text> = {
  TASK_CREATED: ["Khi tạo công việc", "When a task is created"],
  TASK_MOVED_TO_COLUMN: ["Khi chuyển vào cột", "When a task moves to a column"],
  TASK_MOVED_TO_CATEGORY: ["Khi chuyển vào nhóm trạng thái", "When a task moves to a status group"],
  TASK_PRIORITY_CHANGED: ["Khi đổi độ ưu tiên thành", "When the priority changes to"],
  TASK_ASSIGNED: ["Khi giao cho", "When a task is assigned to"],
  CHECKLIST_COMPLETED: ["Khi hoàn thành checklist", "When the checklist is completed"],
};

export const actionLabels: Record<ActionType, Text> = {
  MOVE_TO_COLUMN: ["Chuyển sang cột", "Move to column"],
  SET_PRIORITY: ["Đặt độ ưu tiên", "Set priority"],
  ASSIGN_USER: ["Giao cho", "Assign to"],
  ADD_LABEL: ["Gắn nhãn", "Add label"],
  ADD_COMMENT: ["Thêm bình luận", "Add comment"],
};

export const priorityLabels: Record<Work["priority"], Text> = {
  low: ["Thấp", "Low"], medium: ["Trung bình", "Medium"], high: ["Cao", "High"], urgent: ["Khẩn cấp", "Urgent"],
};

export const typeLabels: Record<Work["type"], Text> = {
  TASK: ["Công việc", "Task"], BUG: ["Lỗi", "Bug"], FEATURE: ["Tính năng", "Feature"], CHORE: ["Việc vặt", "Chore"],
};

export const statusLabels: Record<State["boards"][number]["columns"][number]["status"], Text> = {
  TODO: ["Chờ làm", "To do"], IN_PROGRESS: ["Đang làm", "In progress"], IN_REVIEW: ["Chờ review", "In review"], DONE: ["Hoàn thành", "Done"],
};

export const sprintStatusLabels: Record<"PLANNED" | "ACTIVE" | "COMPLETED", Text> = {
  PLANNED: ["Kế hoạch", "Planned"], ACTIVE: ["Đang chạy", "Active"], COMPLETED: ["Đã xong", "Completed"],
};

export const cadenceLabels: Record<Cadence, Text> = {
  DAILY: ["Hằng ngày", "Daily"], WEEKLY: ["Hằng tuần", "Weekly"], MONTHLY: ["Hằng tháng", "Monthly"],
};

export const weekdays: Text[] = [
  ["Thứ Hai", "Monday"], ["Thứ Ba", "Tuesday"], ["Thứ Tư", "Wednesday"], ["Thứ Năm", "Thursday"],
  ["Thứ Sáu", "Friday"], ["Thứ Bảy", "Saturday"], ["Chủ nhật", "Sunday"],
];

export const executionLabels: Record<AutomationExecution["status"], Text> = {
  SUCCEEDED: ["Thành công", "Succeeded"],
  FAILED: ["Thất bại", "Failed"],
  SKIPPED_DEPTH_LIMIT: ["Dừng do lặp", "Stopped by loop limit"],
};

const reasons: Record<string, Text> = {
  MAX_DEPTH_EXCEEDED: ["Các quy tắc gọi nhau quá nhiều lớp", "Rules triggered each other too many times"],
  CYCLE_DETECTED: ["Các quy tắc gọi vòng lại nhau", "Rules triggered each other in a loop"],
  COLUMN_NOT_CONFIGURED: ["Chưa chọn cột đích", "No destination column is set"],
  COLUMN_NOT_FOUND: ["Cột đích không còn tồn tại", "The destination column no longer exists"],
  TASK_LIMIT_REACHED: ["Cột đích đã đầy", "The destination column is full"],
  PRIORITY_NOT_CONFIGURED: ["Chưa chọn độ ưu tiên", "No priority is set"],
  LABEL_NOT_FOUND: ["Nhãn không còn tồn tại", "The label no longer exists"],
  TASK_LABEL_LIMIT_REACHED: ["Công việc đã có tối đa 10 nhãn", "The task already has 10 labels"],
  ASSIGNEE_NOT_MEMBER: ["Người được giao không còn trong workspace", "The assignee is no longer in the workspace"],
  COMMENT_INVALID: ["Nội dung bình luận không hợp lệ", "The comment is not valid"],
  ALREADY_IN_COLUMN: ["Công việc đã ở cột này", "The task was already in this column"],
  ALREADY_AT_PRIORITY: ["Công việc đã ở mức ưu tiên này", "The task already had this priority"],
  ALREADY_ASSIGNED: ["Công việc đã giao cho người này", "The task was already assigned to this person"],
  LABEL_ALREADY_ATTACHED: ["Nhãn đã được gắn trước đó", "The label was already attached"],
  PERMISSION_CHECK_UNAVAILABLE: ["Chưa kiểm tra được quyền thành viên", "Member permissions could not be checked"],
  SERVICE_UNAVAILABLE: ["Dịch vụ tạm thời gián đoạn", "The service was temporarily unavailable"],
  BOARD_ARCHIVED: ["Board đã lưu trữ", "The board is archived"],
  TASK_ARCHIVED: ["Công việc đã lưu trữ", "The task is archived"],
};

export function reasonText({ reason, status }: AutomationExecution, t: Translate) {
  if (!reason) return "";
  const known = Object.hasOwn(reasons, reason) ? reasons[reason] : null;
  if (known) return t(known[0], known[1]);
  return status === "SUCCEEDED" ? "" : t("Hành động không chạy được", "The action could not run");
}

export function options<K extends string>(labels: Record<K, Text>, keys: readonly K[], t: Translate) {
  return keys.map(key => {
    const [vi, en]: Text = labels[key];
    return [key, t(vi, en)] as const;
  });
}

/** Readable name for the value a trigger or action points to. */
export function valueText(
  type: AutomationRule["triggerType"] | AutomationRule["actionType"], value: string,
  { columns, labels, members, t }: { columns: { id: string; name: string }[]; labels: LabelDef[]; members: { initials: string; name: string }[]; t: Translate },
) {
  const missing = t("(không còn tồn tại)", "(no longer exists)");
  switch (type) {
    case "TASK_MOVED_TO_COLUMN": case "MOVE_TO_COLUMN": return columns.find(item => item.id === value)?.name ?? missing;
    case "TASK_MOVED_TO_CATEGORY": return t(...statusLabels[value as keyof typeof statusLabels]);
    case "TASK_PRIORITY_CHANGED": case "SET_PRIORITY": return t(...priorityLabels[value as Work["priority"]]);
    case "TASK_ASSIGNED": case "ASSIGN_USER": return !value ? t("bất kỳ ai", "anyone") : members.find(item => item.initials === value)?.name ?? missing;
    case "ADD_LABEL": return labels.find(item => item.id === value)?.name ?? missing;
    case "ADD_COMMENT": return `“${value}”`;
    default: return "";
  }
}
