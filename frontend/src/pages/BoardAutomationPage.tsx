import { type FormEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import clsx from 'clsx';
import {
  createBoardAutomationRule,
  createBoardRecurringTask,
  createBoardTaskTemplate,
  deleteBoardAutomationRule,
  deleteBoardRecurringTask,
  deleteBoardTaskTemplate,
  getBoard,
  listBoardAutomationExecutions,
  listBoardAutomationRules,
  listBoardLabels,
  listBoardRecurringTasks,
  listBoardTaskTemplates,
  listWorkspaceMembers,
  listWorkspaces,
  updateBoardAutomationRule,
  updateBoardRecurringTask,
  updateBoardTaskTemplate,
} from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { boardCrudErrorMessage } from '../board/boardValidation';
import {
  AlertCircleIcon,
  CalendarIcon,
  CheckSquareIcon,
  ClockIcon,
  EditPencilIcon,
  HistoryIcon,
  InfoIcon,
  PlusIcon,
  RefreshIcon,
  SparklesIcon,
  TrashIcon,
  XIcon,
} from '../components/common/Icons';
import {
  Badge,
  EmptyStatePanel,
  ISSUE_TYPE_LABEL,
  LoadingSpinner,
  PRIORITY_LABEL,
  STATUS_CATEGORY_META,
} from '../components/common/UiPrimitives';
import {
  FIBONACCI_STORY_POINTS,
  type AutomationActionConfig,
  type AutomationActionType,
  type AutomationExecutionStatus,
  type AutomationTriggerConfig,
  type AutomationTriggerType,
  type BoardAutomationExecution,
  type BoardAutomationRule,
  type BoardLabel,
  type BoardResponse,
  type ColumnStatusCategory,
  type RecurringCadence,
  type RecurringTaskSchedule,
  type TaskIssueType,
  type TaskPriority,
  type TaskTemplate,
  type WorkspaceMember,
} from '../types/board';

type AutomationTab = 'rules' | 'templates' | 'recurring';

const TRIGGER_LABELS: Record<AutomationTriggerType, string> = {
  TASK_CREATED: 'Khi tạo công việc mới',
  TASK_MOVED_TO_COLUMN: 'Khi chuyển vào cột cụ thể',
  TASK_MOVED_TO_CATEGORY: 'Khi chuyển vào nhóm trạng thái',
  TASK_PRIORITY_CHANGED: 'Khi đổi độ ưu tiên',
  TASK_ASSIGNED: 'Khi giao người phụ trách',
  CHECKLIST_COMPLETED: 'Khi hoàn thành toàn bộ checklist',
};

const ACTION_LABELS: Record<AutomationActionType, string> = {
  MOVE_TO_COLUMN: 'Chuyển sang cột',
  SET_PRIORITY: 'Đặt độ ưu tiên',
  ASSIGN_USER: 'Giao người phụ trách',
  ADD_LABEL: 'Gắn nhãn',
  ADD_COMMENT: 'Thêm bình luận tự động',
};

const EXECUTION_STATUS_META: Record<
  AutomationExecutionStatus,
  { label: string; tone: 'success' | 'warning' | 'danger' }
> = {
  SUCCEEDED: { label: 'Thành công', tone: 'success' },
  SKIPPED_DEPTH_LIMIT: { label: 'Chặn giới hạn đệ quy', tone: 'warning' },
  FAILED: { label: 'Thất bại', tone: 'danger' },
};

function executionMeta(status: AutomationExecutionStatus) {
  return Object.hasOwn(EXECUTION_STATUS_META, status)
    ? EXECUTION_STATUS_META[status]
    : { label: 'Chưa rõ trạng thái', tone: 'warning' as const };
}

const EXECUTION_REASON_LABELS: Record<string, string> = {
  MAX_DEPTH_EXCEEDED: 'Đạt giới hạn độ sâu đệ quy',
  CYCLE_DETECTED: 'Phát hiện vòng lặp quy tắc',
  COLUMN_NOT_CONFIGURED: 'Chưa cấu hình cột đích cho hành động',
  COLUMN_NOT_FOUND: 'Cột đích không còn tồn tại',
  TASK_LIMIT_REACHED: 'Cột đích đã đầy công việc',
  PRIORITY_NOT_CONFIGURED: 'Chưa cấu hình độ ưu tiên cho hành động',
  LABEL_NOT_FOUND: 'Nhãn không còn tồn tại',
  TASK_LABEL_LIMIT_REACHED: 'Công việc đã đạt tối đa 10 nhãn',
  ASSIGNEE_NOT_MEMBER: 'Người phụ trách không còn trong workspace',
  COMMENT_INVALID: 'Nội dung bình luận không hợp lệ',
  ALREADY_IN_COLUMN: 'Công việc đã nằm trong cột đích',
  ALREADY_AT_PRIORITY: 'Công việc đã ở mức ưu tiên này',
  ALREADY_ASSIGNED: 'Công việc đã giao cho người này',
  LABEL_ALREADY_ATTACHED: 'Nhãn đã được gắn trước đó',
  PERMISSION_CHECK_UNAVAILABLE: 'Tạm thời không kiểm tra được quyền thành viên',
  SERVICE_UNAVAILABLE: 'Dịch vụ tạm thời không khả dụng',
  ACTION_EXECUTION_ERROR: 'Không thể thực thi hành động tự động do lỗi hệ thống',
  BOARD_ARCHIVED: 'Board đang ở trạng thái lưu trữ',
  TASK_ARCHIVED: 'Công việc đã được lưu trữ',
};

function formatExecutionReason(
  reason: string | null,
  status: AutomationExecutionStatus,
): string {
  if (!reason) return '—';
  const mapped = EXECUTION_REASON_LABELS[reason];
  if (mapped) return mapped;
  if (status === 'SKIPPED_DEPTH_LIMIT') return 'Bị chặn bởi giới hạn đệ quy';
  if (status === 'FAILED') return 'Không thể thực thi hành động tự động';
  return 'Đã xử lý tự động';
}

const CADENCE_LABELS: Record<RecurringCadence, string> = {
  DAILY: 'Hàng ngày',
  WEEKLY: 'Hàng tuần',
  MONTHLY: 'Hàng tháng',
};

const DAY_OF_WEEK_OPTIONS: ReadonlyArray<{ value: number; label: string }> = [
  { value: 1, label: 'Thứ 2' },
  { value: 2, label: 'Thứ 3' },
  { value: 3, label: 'Thứ 4' },
  { value: 4, label: 'Thứ 5' },
  { value: 5, label: 'Thứ 6' },
  { value: 6, label: 'Thứ 7' },
  { value: 7, label: 'Chủ nhật' },
];

const STATUS_CATEGORIES: ColumnStatusCategory[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'];
const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];

function formatDateTime(iso: string | null): string {
  if (!iso) return 'Chưa chạy';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return iso;
  return date.toLocaleString('vi-VN', {
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  });
}

function toDatetimeLocalValue(iso: string | null): string {
  if (!iso) return '';
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return '';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export default function BoardAutomationPage() {
  const { boardId } = useParams();

  if (!boardId) {
    return (
      <main className="mx-auto max-w-5xl px-4 py-10">
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title="Chưa chọn board"
          description="Hãy mở một board trước khi quản lý quy tắc tự động hóa và mẫu công việc."
          actions={(
            <Link
              to="/boards"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
            >
              <span>Quay về danh sách Board</span>
            </Link>
          )}
        />
      </main>
    );
  }

  return <BoardAutomationPageContent key={boardId} boardId={boardId} />;
}

function BoardAutomationPageContent({ boardId }: { boardId: string }) {
  const { user, ready: authReady, request, sessionGeneration } = useAuth();

  const [activeTab, setActiveTab] = useState<AutomationTab>('rules');
  const [board, setBoard] = useState<BoardResponse | null>(null);
  const [userRole, setUserRole] = useState<string | null>(null);
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [labels, setLabels] = useState<BoardLabel[]>([]);

  const [rules, setRules] = useState<BoardAutomationRule[]>([]);
  const [executions, setExecutions] = useState<BoardAutomationExecution[]>([]);
  const [templates, setTemplates] = useState<TaskTemplate[]>([]);
  const [recurringTasks, setRecurringTasks] = useState<RecurringTaskSchedule[]>([]);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // Rule form state
  const [ruleFormOpen, setRuleFormOpen] = useState(false);
  const [editingRuleId, setEditingRuleId] = useState<string | null>(null);
  const [ruleName, setRuleName] = useState('');
  const [ruleEnabled, setRuleEnabled] = useState(true);
  const [triggerType, setTriggerType] = useState<AutomationTriggerType>('TASK_MOVED_TO_CATEGORY');
  const [triggerColumnId, setTriggerColumnId] = useState('');
  const [triggerCategory, setTriggerCategory] = useState<ColumnStatusCategory>('IN_REVIEW');
  const [triggerPriority, setTriggerPriority] = useState<TaskPriority>('URGENT');
  const [triggerAssigneeId, setTriggerAssigneeId] = useState('');
  const [actionType, setActionType] = useState<AutomationActionType>('SET_PRIORITY');
  const [actionColumnId, setActionColumnId] = useState('');
  const [actionPriority, setActionPriority] = useState<TaskPriority>('HIGH');
  const [actionAssigneeId, setActionAssigneeId] = useState('');
  const [actionLabelId, setActionLabelId] = useState('');
  const [actionComment, setActionComment] = useState('');
  const [ruleFormError, setRuleFormError] = useState<string | null>(null);

  // Template form state
  const [templateFormOpen, setTemplateFormOpen] = useState(false);
  const [editingTemplateId, setEditingTemplateId] = useState<string | null>(null);
  const [tplName, setTplName] = useState('');
  const [tplDescription, setTplDescription] = useState('');
  const [tplIssueType, setTplIssueType] = useState<TaskIssueType>('TASK');
  const [tplPriority, setTplPriority] = useState<TaskPriority>('MEDIUM');
  const [tplStoryPoints, setTplStoryPoints] = useState('');
  const [tplChecklistText, setTplChecklistText] = useState('');
  const [tplFormError, setTplFormError] = useState<string | null>(null);

  // Recurring task form state
  const [recurringFormOpen, setRecurringFormOpen] = useState(false);
  const [editingRecurringId, setEditingRecurringId] = useState<string | null>(null);
  const [recTitle, setRecTitle] = useState('');
  const [recColumnId, setRecColumnId] = useState('');
  const [recTemplateId, setRecTemplateId] = useState('');
  const [recDescription, setRecDescription] = useState('');
  const [recPriority, setRecPriority] = useState<TaskPriority>('MEDIUM');
  const [recIssueType, setRecIssueType] = useState<TaskIssueType>('TASK');
  const [recStoryPoints, setRecStoryPoints] = useState('');
  const [recAssigneeId, setRecAssigneeId] = useState('');
  const [recCadence, setRecCadence] = useState<RecurringCadence>('WEEKLY');
  const [recInterval, setRecInterval] = useState('1');
  const [recDayOfWeek, setRecDayOfWeek] = useState('1');
  const [recDayOfMonth, setRecDayOfMonth] = useState('1');
  const [recNextRunLocal, setRecNextRunLocal] = useState('');
  const [recEnabled, setRecEnabled] = useState(true);
  const [recFormError, setRecFormError] = useState<string | null>(null);

  const loadControllerRef = useRef<AbortController | null>(null);
  const generationRef = useRef(0);
  const busyRef = useRef(false);
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      loadControllerRef.current?.abort();
    };
  }, []);

  const columnsById = useMemo(
    () => new Map((board?.columns ?? []).map((col) => [col.id, col])),
    [board],
  );
  const membersById = useMemo(
    () => new Map(members.map((member) => [member.userId, member])),
    [members],
  );
  const labelsById = useMemo(
    () => new Map(labels.map((label) => [label.id, label])),
    [labels],
  );
  const templatesById = useMemo(
    () => new Map(templates.map((tpl) => [tpl.id, tpl])),
    [templates],
  );

  const latestExecutionByRule = useMemo(() => {
    const latest = new Map<string, BoardAutomationExecution>();
    for (const execution of executions) {
      if (!execution.ruleId) continue;
      const current = latest.get(execution.ruleId);
      if (!current || Date.parse(execution.executedAt) > Date.parse(current.executedAt)) {
        latest.set(execution.ruleId, execution);
      }
    }
    return latest;
  }, [executions]);
  const automationTabs = [
    { id: 'rules', label: 'Quy tắc tự động', count: rules.length, icon: SparklesIcon },
    { id: 'templates', label: 'Mẫu công việc', count: templates.length, icon: CheckSquareIcon },
    { id: 'recurring', label: 'Công việc định kỳ', count: recurringTasks.length, icon: ClockIcon },
  ] as const;

  const isAdmin = userRole === 'ADMIN' || userRole === 'OWNER';
  const canMutate = isAdmin && !board?.archived;

  const loadAll = useCallback(async () => {
    loadControllerRef.current?.abort();
    const controller = new AbortController();
    loadControllerRef.current = controller;
    const generation = ++generationRef.current;

    setLoading(true);
    setError(null);
    setActionError(null);

    try {
      const [boardRes, rulesRes, executionsRes, templatesRes, recurringRes, workspacesRes, labelsRes] =
        await Promise.all([
          getBoard(request, boardId, controller.signal),
          listBoardAutomationRules(request, boardId, controller.signal),
          listBoardAutomationExecutions(request, boardId, controller.signal),
          listBoardTaskTemplates(request, boardId, controller.signal),
          listBoardRecurringTasks(request, boardId, controller.signal),
          listWorkspaces(request, controller.signal).catch(() => []),
          listBoardLabels(request, boardId, controller.signal).catch(() => []),
        ]);
      if (!mountedRef.current || controller.signal.aborted || generation !== generationRef.current) return;

      setBoard(boardRes);
      setRules(Array.isArray(rulesRes) ? rulesRes : []);
      setExecutions(Array.isArray(executionsRes) ? executionsRes : []);
      setTemplates(Array.isArray(templatesRes) ? templatesRes : []);
      setRecurringTasks(Array.isArray(recurringRes) ? recurringRes : []);
      setLabels(Array.isArray(labelsRes) ? labelsRes : []);

      const matchedWs = Array.isArray(workspacesRes)
        ? workspacesRes.find((ws) => ws.id === boardRes.workspaceId)
        : undefined;
      if (matchedWs?.role) {
        setUserRole(matchedWs.role);
      }

      if (boardRes.columns.length > 0) {
        const firstColId = boardRes.columns[0].id;
        setTriggerColumnId((prev) => prev || firstColId);
        setActionColumnId((prev) => prev || firstColId);
        setRecColumnId((prev) => prev || firstColId);
      }
      if (Array.isArray(labelsRes) && labelsRes.length > 0) {
        setActionLabelId((prev) => prev || labelsRes[0].id);
      }

      if (boardRes.workspaceId) {
        try {
          const memberPage = await listWorkspaceMembers(request, boardRes.workspaceId, '', 0, controller.signal);
          if (mountedRef.current && !controller.signal.aborted && generation === generationRef.current) {
            const loadedMembers = Array.isArray(memberPage?.items) ? memberPage.items : [];
            setMembers(loadedMembers);
            if (!matchedWs?.role && user?.id) {
              const selfMember = loadedMembers.find((item) => item.userId === user.id);
              if (selfMember?.role) {
                setUserRole(selfMember.role);
              }
            }
          }
        } catch {
          // Optional member directory lookup
        }
      }

      setLoading(false);
    } catch (reason: unknown) {
      if (!mountedRef.current || controller.signal.aborted || generation !== generationRef.current) return;
      setError(boardCrudErrorMessage(reason, 'Không tải được dữ liệu tự động hóa của board.'));
      setLoading(false);
    }
  }, [boardId, request, user?.id]);

  useEffect(() => {
    if (!authReady || !user) return undefined;
    void loadAll();
    return () => {
      loadControllerRef.current?.abort();
    };
  }, [authReady, loadAll, sessionGeneration, user]);

  const runMutation = async (task: () => Promise<void>, onError: (message: string) => void) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    setActionError(null);
    try {
      await task();
    } catch (reason: unknown) {
      if (mountedRef.current) {
        onError(boardCrudErrorMessage(reason, 'Thao tác không thành công. Vui lòng thử lại.'));
      }
    } finally {
      busyRef.current = false;
      if (mountedRef.current) {
        setBusy(false);
      }
    }
  };

  // --- Rule handlers ---
  const openNewRuleForm = () => {
    setEditingRuleId(null);
    setRuleName('');
    setRuleEnabled(true);
    setTriggerType('TASK_MOVED_TO_CATEGORY');
    setTriggerColumnId(board?.columns[0]?.id ?? '');
    setTriggerCategory('IN_REVIEW');
    setTriggerPriority('URGENT');
    setTriggerAssigneeId('');
    setActionType('SET_PRIORITY');
    setActionColumnId(board?.columns[0]?.id ?? '');
    setActionPriority('HIGH');
    setActionAssigneeId(members[0]?.userId ?? '');
    setActionLabelId(labels[0]?.id ?? '');
    setActionComment('');
    setRuleFormError(null);
    setRuleFormOpen(true);
  };

  const openEditRuleForm = (rule: BoardAutomationRule) => {
    const firstColumnId = board?.columns[0]?.id ?? '';
    const firstMemberId = members[0]?.userId ?? '';
    const firstLabelId = labels[0]?.id ?? '';

    const savedTriggerCol = rule.triggerConfig.columnId;
    const nextTriggerCol = savedTriggerCol
      ? (columnsById.has(savedTriggerCol) ? savedTriggerCol : '')
      : (rule.triggerType === 'TASK_MOVED_TO_COLUMN' ? '' : firstColumnId);

    const savedTriggerAssignee = rule.triggerConfig.assigneeId;
    const nextTriggerAssignee = savedTriggerAssignee && membersById.has(savedTriggerAssignee)
      ? savedTriggerAssignee
      : '';

    const savedActionCol = rule.actionConfig.columnId;
    const nextActionCol = savedActionCol
      ? (columnsById.has(savedActionCol) ? savedActionCol : '')
      : (rule.actionType === 'MOVE_TO_COLUMN' ? '' : firstColumnId);

    const savedActionAssignee = rule.actionConfig.assigneeId;
    const nextActionAssignee = savedActionAssignee
      ? (membersById.has(savedActionAssignee) ? savedActionAssignee : '')
      : (rule.actionType === 'ASSIGN_USER' ? '' : firstMemberId);

    const savedActionLabel = rule.actionConfig.labelId;
    const nextActionLabel = savedActionLabel
      ? (labelsById.has(savedActionLabel) ? savedActionLabel : '')
      : (rule.actionType === 'ADD_LABEL' ? '' : firstLabelId);

    setEditingRuleId(rule.id);
    setRuleName(rule.name);
    setRuleEnabled(rule.enabled);
    setTriggerType(rule.triggerType);
    setTriggerColumnId(nextTriggerCol);
    setTriggerCategory(rule.triggerConfig.statusCategory ?? 'IN_REVIEW');
    setTriggerPriority(rule.triggerConfig.priority ?? 'URGENT');
    setTriggerAssigneeId(nextTriggerAssignee);
    setActionType(rule.actionType);
    setActionColumnId(nextActionCol);
    setActionPriority(rule.actionConfig.priority ?? 'HIGH');
    setActionAssigneeId(nextActionAssignee);
    setActionLabelId(nextActionLabel);
    setActionComment(rule.actionConfig.content ?? '');
    setRuleFormError(null);
    setRuleFormOpen(true);
  };

  const handleRuleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setRuleFormError(null);
    const trimmedName = ruleName.trim();
    if (!trimmedName) {
      setRuleFormError('Vui lòng nhập tên quy tắc tự động.');
      return;
    }

    const triggerConfig: Partial<AutomationTriggerConfig> = {};
    if (triggerType === 'TASK_MOVED_TO_COLUMN') {
      if (!triggerColumnId) {
        setRuleFormError('Vui lòng chọn cột kích hoạt.');
        return;
      }
      triggerConfig.columnId = triggerColumnId;
    } else if (triggerType === 'TASK_MOVED_TO_CATEGORY') {
      triggerConfig.statusCategory = triggerCategory;
    } else if (triggerType === 'TASK_PRIORITY_CHANGED') {
      triggerConfig.priority = triggerPriority;
    } else if (triggerType === 'TASK_ASSIGNED' && triggerAssigneeId) {
      triggerConfig.assigneeId = triggerAssigneeId;
    }

    const actionConfig: Partial<AutomationActionConfig> = {};
    if (actionType === 'MOVE_TO_COLUMN') {
      if (!actionColumnId) {
        setRuleFormError('Vui lòng chọn cột đích.');
        return;
      }
      actionConfig.columnId = actionColumnId;
    } else if (actionType === 'SET_PRIORITY') {
      actionConfig.priority = actionPriority;
    } else if (actionType === 'ASSIGN_USER') {
      if (!actionAssigneeId) {
        setRuleFormError('Vui lòng chọn thành viên phụ trách.');
        return;
      }
      actionConfig.assigneeId = actionAssigneeId;
    } else if (actionType === 'ADD_LABEL') {
      if (!actionLabelId) {
        setRuleFormError('Vui lòng chọn nhãn cần gắn.');
        return;
      }
      actionConfig.labelId = actionLabelId;
    } else if (actionType === 'ADD_COMMENT') {
      if (!actionComment.trim()) {
        setRuleFormError('Vui lòng nhập nội dung bình luận tự động.');
        return;
      }
      actionConfig.content = actionComment.trim();
    }

    await runMutation(async () => {
      if (editingRuleId) {
        const updated = await updateBoardAutomationRule(request, boardId, editingRuleId, {
          name: trimmedName,
          enabled: ruleEnabled,
          triggerType,
          triggerConfig,
          actionType,
          actionConfig,
        });
        if (!mountedRef.current) return;
        setRules((prev) => prev.map((item) => (item.id === updated.id ? updated : item)));
      } else {
        const created = await createBoardAutomationRule(request, boardId, {
          name: trimmedName,
          enabled: ruleEnabled,
          triggerType,
          triggerConfig,
          actionType,
          actionConfig,
        });
        if (!mountedRef.current) return;
        setRules((prev) => [...prev, created]);
      }
      setRuleFormOpen(false);
      setEditingRuleId(null);
    }, setRuleFormError);
  };

  const handleToggleRule = async (rule: BoardAutomationRule) => {
    await runMutation(async () => {
      const updated = await updateBoardAutomationRule(request, boardId, rule.id, { enabled: !rule.enabled });
      if (!mountedRef.current) return;
      setRules((prev) => prev.map((item) => (item.id === updated.id ? updated : item)));
    }, setActionError);
  };

  const handleDeleteRule = async (ruleId: string) => {
    await runMutation(async () => {
      await deleteBoardAutomationRule(request, boardId, ruleId);
      if (!mountedRef.current) return;
      setRules((prev) => prev.filter((item) => item.id !== ruleId));
    }, setActionError);
  };

  const handleRefreshExecutions = async () => {
    await runMutation(async () => {
      const latest = await listBoardAutomationExecutions(request, boardId);
      if (!mountedRef.current) return;
      setExecutions(Array.isArray(latest) ? latest : []);
    }, setActionError);
  };

  // --- Template handlers ---
  const openNewTemplateForm = () => {
    setEditingTemplateId(null);
    setTplName('');
    setTplDescription('');
    setTplIssueType('TASK');
    setTplPriority('MEDIUM');
    setTplStoryPoints('');
    setTplChecklistText('');
    setTplFormError(null);
    setTemplateFormOpen(true);
  };

  const openEditTemplateForm = (tpl: TaskTemplate) => {
    setEditingTemplateId(tpl.id);
    setTplName(tpl.name);
    setTplDescription(tpl.descriptionTemplate ?? '');
    setTplIssueType(tpl.defaultIssueType);
    setTplPriority(tpl.defaultPriority);
    setTplStoryPoints(tpl.defaultStoryPoints !== null ? String(tpl.defaultStoryPoints) : '');
    setTplChecklistText(tpl.checklistItems.join('\n'));
    setTplFormError(null);
    setTemplateFormOpen(true);
  };

  const handleTemplateSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setTplFormError(null);
    const trimmedName = tplName.trim();
    if (!trimmedName) {
      setTplFormError('Vui lòng nhập tên mẫu công việc.');
      return;
    }
    const checklistItems = tplChecklistText
      .split('\n')
      .map((line) => line.trim())
      .filter((line) => line.length > 0);
    if (checklistItems.length > 20) {
      setTplFormError('Mỗi mẫu công việc chỉ được chứa tối đa 20 mục checklist.');
      return;
    }

    const payload = {
      name: trimmedName,
      descriptionTemplate: tplDescription.trim() ? tplDescription : null,
      defaultIssueType: tplIssueType,
      defaultPriority: tplPriority,
      defaultStoryPoints: tplStoryPoints ? Number(tplStoryPoints) : null,
      checklistItems,
    };

    await runMutation(async () => {
      if (editingTemplateId) {
        const updated = await updateBoardTaskTemplate(request, boardId, editingTemplateId, payload);
        if (!mountedRef.current) return;
        setTemplates((prev) => prev.map((item) => (item.id === updated.id ? updated : item)));
      } else {
        const created = await createBoardTaskTemplate(request, boardId, payload);
        if (!mountedRef.current) return;
        setTemplates((prev) => [...prev, created]);
      }
      setTemplateFormOpen(false);
      setEditingTemplateId(null);
    }, setTplFormError);
  };

  const handleDeleteTemplate = async (templateId: string) => {
    await runMutation(async () => {
      await deleteBoardTaskTemplate(request, boardId, templateId);
      if (!mountedRef.current) return;
      setTemplates((prev) => prev.filter((item) => item.id !== templateId));
      setRecurringTasks((prev) =>
        prev.map((schedule) => (schedule.templateId === templateId ? { ...schedule, templateId: null } : schedule)),
      );
      setRecTemplateId((prev) => (prev === templateId ? '' : prev));
    }, setActionError);
  };

  // --- Recurring Task handlers ---
  const openNewRecurringForm = () => {
    setEditingRecurringId(null);
    setRecTitle('');
    setRecColumnId(board?.columns[0]?.id ?? '');
    setRecTemplateId('');
    setRecDescription('');
    setRecPriority('MEDIUM');
    setRecIssueType('TASK');
    setRecStoryPoints('');
    setRecAssigneeId('');
    setRecCadence('WEEKLY');
    setRecInterval('1');
    setRecDayOfWeek('1');
    setRecDayOfMonth('1');
    setRecNextRunLocal('');
    setRecEnabled(true);
    setRecFormError(null);
    setRecurringFormOpen(true);
  };

  const openEditRecurringForm = (schedule: RecurringTaskSchedule) => {
    setEditingRecurringId(schedule.id);
    setRecTitle(schedule.title);
    setRecColumnId(columnsById.has(schedule.columnId) ? schedule.columnId : '');
    setRecTemplateId(schedule.templateId && templatesById.has(schedule.templateId) ? schedule.templateId : '');
    setRecDescription(schedule.description ?? '');
    setRecPriority(schedule.priority);
    setRecIssueType(schedule.issueType);
    setRecStoryPoints(schedule.storyPoints !== null ? String(schedule.storyPoints) : '');
    setRecAssigneeId(schedule.assigneeId && membersById.has(schedule.assigneeId) ? schedule.assigneeId : '');
    setRecCadence(schedule.cadence);
    setRecInterval(String(schedule.intervalValue));
    setRecDayOfWeek(String(schedule.dayOfWeek ?? 1));
    setRecDayOfMonth(String(schedule.dayOfMonth ?? 1));
    setRecNextRunLocal(toDatetimeLocalValue(schedule.nextRunAt));
    setRecEnabled(schedule.enabled);
    setRecFormError(null);
    setRecurringFormOpen(true);
  };

  const handleRecurringTemplateChange = (nextTemplateId: string) => {
    setRecTemplateId(nextTemplateId);
    const matched = nextTemplateId ? templatesById.get(nextTemplateId) : undefined;
    if (matched) {
      setRecIssueType(matched.defaultIssueType);
      setRecPriority(matched.defaultPriority);
      setRecStoryPoints(matched.defaultStoryPoints !== null ? String(matched.defaultStoryPoints) : '');
    }
  };

  const handleRecurringSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setRecFormError(null);
    const trimmedTitle = recTitle.trim();
    if (!trimmedTitle) {
      setRecFormError('Vui lòng nhập tiêu đề công việc định kỳ.');
      return;
    }
    if (!recColumnId) {
      setRecFormError('Vui lòng chọn cột đích.');
      return;
    }
    const maxInterval = recCadence === 'DAILY' ? 30 : 12;
    const parsedInterval = /^\d+$/.test(recInterval.trim()) ? Number.parseInt(recInterval.trim(), 10) : Number.NaN;
    if (!Number.isFinite(parsedInterval) || parsedInterval < 1 || parsedInterval > maxInterval) {
      setRecFormError(`Chu kỳ lặp phải là số nguyên từ 1 đến ${maxInterval}.`);
      return;
    }

    let parsedDayOfWeek: number | null = null;
    if (recCadence === 'WEEKLY') {
      parsedDayOfWeek = /^\d+$/.test(recDayOfWeek.trim()) ? Number.parseInt(recDayOfWeek.trim(), 10) : Number.NaN;
      if (!Number.isFinite(parsedDayOfWeek) || parsedDayOfWeek < 1 || parsedDayOfWeek > 7) {
        setRecFormError('Ngày trong tuần phải từ Thứ 2 đến Chủ nhật.');
        return;
      }
    }

    let parsedDayOfMonth: number | null = null;
    if (recCadence === 'MONTHLY') {
      parsedDayOfMonth = /^\d+$/.test(recDayOfMonth.trim()) ? Number.parseInt(recDayOfMonth.trim(), 10) : Number.NaN;
      if (!Number.isFinite(parsedDayOfMonth) || parsedDayOfMonth < 1 || parsedDayOfMonth > 28) {
        setRecFormError('Ngày trong tháng phải là số nguyên từ 1 đến 28.');
        return;
      }
    }

    let nextRunIso: string | null = null;
    if (recNextRunLocal.trim()) {
      const parsed = new Date(recNextRunLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setRecFormError('Thời điểm chạy kế tiếp không hợp lệ.');
        return;
      }
      nextRunIso = parsed.toISOString();
    }

    const payload = {
      columnId: recColumnId,
      templateId: recTemplateId || null,
      title: trimmedTitle,
      description: recDescription.trim() ? recDescription : null,
      priority: recPriority,
      issueType: recIssueType,
      storyPoints: recStoryPoints ? Number(recStoryPoints) : null,
      assigneeId: recAssigneeId || null,
      cadence: recCadence,
      intervalValue: parsedInterval,
      dayOfWeek: parsedDayOfWeek,
      dayOfMonth: parsedDayOfMonth,
      nextRunAt: nextRunIso,
      enabled: recEnabled,
    };

    await runMutation(async () => {
      if (editingRecurringId) {
        const updated = await updateBoardRecurringTask(request, boardId, editingRecurringId, payload);
        if (!mountedRef.current) return;
        setRecurringTasks((prev) => prev.map((item) => (item.id === updated.id ? updated : item)));
      } else {
        const created = await createBoardRecurringTask(request, boardId, payload);
        if (!mountedRef.current) return;
        setRecurringTasks((prev) => [...prev, created]);
      }
      setRecurringFormOpen(false);
      setEditingRecurringId(null);
    }, setRecFormError);
  };

  const handleToggleRecurring = async (schedule: RecurringTaskSchedule) => {
    await runMutation(async () => {
      const updated = await updateBoardRecurringTask(request, boardId, schedule.id, { enabled: !schedule.enabled });
      if (!mountedRef.current) return;
      setRecurringTasks((prev) => prev.map((item) => (item.id === updated.id ? updated : item)));
    }, setActionError);
  };

  const handleDeleteRecurring = async (scheduleId: string) => {
    await runMutation(async () => {
      await deleteBoardRecurringTask(request, boardId, scheduleId);
      if (!mountedRef.current) return;
      setRecurringTasks((prev) => prev.filter((item) => item.id !== scheduleId));
    }, setActionError);
  };

  const describeTrigger = (rule: BoardAutomationRule): string => {
    const base = TRIGGER_LABELS[rule.triggerType];
    if (rule.triggerType === 'TASK_MOVED_TO_COLUMN' && rule.triggerConfig.columnId) {
      const col = columnsById.get(rule.triggerConfig.columnId);
      return `${base}: ${col?.name ?? 'Cột đã xóa'}`;
    }
    if (rule.triggerType === 'TASK_MOVED_TO_CATEGORY' && rule.triggerConfig.statusCategory) {
      return `${base}: ${STATUS_CATEGORY_META[rule.triggerConfig.statusCategory].label}`;
    }
    if (rule.triggerType === 'TASK_PRIORITY_CHANGED' && rule.triggerConfig.priority) {
      return `${base}: ${PRIORITY_LABEL[rule.triggerConfig.priority]}`;
    }
    if (rule.triggerType === 'TASK_ASSIGNED' && rule.triggerConfig.assigneeId) {
      const member = membersById.get(rule.triggerConfig.assigneeId);
      return `${base}: ${member?.fullName ?? 'Thành viên'}`;
    }
    return base;
  };

  const describeAction = (rule: BoardAutomationRule): string => {
    const base = ACTION_LABELS[rule.actionType];
    if (rule.actionType === 'MOVE_TO_COLUMN' && rule.actionConfig.columnId) {
      const col = columnsById.get(rule.actionConfig.columnId);
      return `${base}: ${col?.name ?? 'Cột đã xóa'}`;
    }
    if (rule.actionType === 'SET_PRIORITY' && rule.actionConfig.priority) {
      return `${base}: ${PRIORITY_LABEL[rule.actionConfig.priority]}`;
    }
    if (rule.actionType === 'ASSIGN_USER' && rule.actionConfig.assigneeId) {
      const member = membersById.get(rule.actionConfig.assigneeId);
      return `${base}: ${member?.fullName ?? 'Thành viên'}`;
    }
    if (rule.actionType === 'ADD_LABEL' && rule.actionConfig.labelId) {
      const label = labelsById.get(rule.actionConfig.labelId);
      return `${base}: ${label?.name ?? 'Nhãn đã xóa'}`;
    }
    if (rule.actionType === 'ADD_COMMENT' && rule.actionConfig.content) {
      return `${base}: "${rule.actionConfig.content}"`;
    }
    return base;
  };

  const describeCadence = (schedule: RecurringTaskSchedule): string => {
    if (schedule.cadence === 'DAILY') {
      return schedule.intervalValue === 1 ? 'Hàng ngày' : `Mỗi ${schedule.intervalValue} ngày`;
    }
    if (schedule.cadence === 'WEEKLY') {
      const dayLabel = DAY_OF_WEEK_OPTIONS.find((item) => item.value === schedule.dayOfWeek)?.label ?? 'Thứ 2';
      return schedule.intervalValue === 1
        ? `Hàng tuần (${dayLabel})`
        : `Mỗi ${schedule.intervalValue} tuần (${dayLabel})`;
    }
    return schedule.intervalValue === 1
      ? `Hàng tháng (Ngày ${schedule.dayOfMonth ?? 1})`
      : `Mỗi ${schedule.intervalValue} tháng (Ngày ${schedule.dayOfMonth ?? 1})`;
  };

  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl px-4 pb-8 text-slate-950 sm:px-6">
      <header className="mb-5 border-b border-slate-100 pt-5 pb-4">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <h1 className="min-w-0 font-display text-2xl font-extrabold tracking-tight break-words text-slate-950 sm:text-3xl">
            {board && (
              <>
                <span className="mb-1 block text-sm font-semibold tracking-normal text-slate-600">{board.name}</span>
                <span className="sr-only">{' · '}</span>
              </>
            )}
            Tự động hóa
          </h1>
          <button
            type="button"
            onClick={() => void loadAll()}
            disabled={loading || busy}
            aria-label="Làm mới dữ liệu tự động hóa"
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-100 bg-white px-3 text-xs font-semibold text-slate-600 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:opacity-50"
          >
            <RefreshIcon className="size-3.5" />
            <span>Làm mới</span>
          </button>
        </div>
      </header>

      <div className="min-w-0 space-y-5">
        {!loading && !error && !isAdmin && (
          <div
            role="status"
            className="flex items-start gap-2.5 rounded-2xl border border-sky-200 bg-sky-50 dark:bg-sky-950/50 px-4 py-3 text-sm text-sky-900 dark:text-sky-200"
          >
            <InfoIcon className="mt-0.5 size-4 shrink-0 text-sky-600" />
            <span>
              Bạn đang ở chế độ chỉ xem (Thành viên). Chỉ Quản trị viên hoặc Chủ sở hữu workspace mới có quyền tạo, chỉnh sửa hoặc xóa quy tắc tự động, mẫu công việc và lịch định kỳ.
            </span>
          </div>
        )}

        {!loading && !error && board?.archived && (
          <div
            role="status"
            className="flex items-start gap-2.5 rounded-2xl border border-amber-200 bg-amber-50 dark:bg-amber-950/50 px-4 py-3 text-sm text-amber-900 dark:text-amber-200"
          >
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
            <span>Board đang ở trạng thái lưu trữ. Hãy khôi phục board để thay đổi cấu hình tự động hóa.</span>
          </div>
        )}

        {actionError && (
          <div
            role="alert"
            className="flex items-start justify-between gap-3 rounded-2xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-4 py-3 text-sm text-rose-900 dark:text-rose-200"
          >
            <div className="flex items-start gap-2.5">
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
              <span>{actionError}</span>
            </div>
            <button
              type="button"
              onClick={() => setActionError(null)}
              aria-label="Đóng thông báo lỗi"
              className="rounded-lg p-1 text-rose-600 dark:text-rose-200 hover:bg-rose-100 dark:hover:bg-rose-900"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        )}

        {/* Section Tabs */}
        <div
          role="tablist"
          aria-label="Danh mục tự động hóa"
          className="flex flex-wrap items-center gap-1 border-b border-slate-100"
        >
          {automationTabs.map((tab, index) => {
            const Icon = tab.icon;
            const selected = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                id={`automation-tab-${tab.id}`}
                aria-selected={selected}
                aria-controls={`automation-panel-${tab.id}`}
                tabIndex={selected ? 0 : -1}
                onClick={() => setActiveTab(tab.id)}
                onKeyDown={(event) => {
                  const lastIndex = automationTabs.length - 1;
                  let nextIndex = index;
                  switch (event.key) {
                    case 'ArrowLeft': nextIndex = index === 0 ? lastIndex : index - 1; break;
                    case 'ArrowRight': nextIndex = index === lastIndex ? 0 : index + 1; break;
                    case 'Home': nextIndex = 0; break;
                    case 'End': nextIndex = lastIndex; break;
                    default: return;
                  }
                  event.preventDefault();
                  const next = automationTabs[nextIndex].id;
                  setActiveTab(next);
                  document.getElementById(`automation-tab-${next}`)?.focus();
                }}
                className={clsx(
                  '-mb-px inline-flex min-h-10 items-center gap-1.5 rounded-t-lg border-b-2 px-2.5 py-2 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-inset',
                  selected
                    ? 'border-indigo-500 bg-indigo-50 text-indigo-700'
                    : 'border-transparent text-slate-600 hover:bg-slate-50 hover:text-slate-950',
                )}
              >
                <Icon className="size-3.5 shrink-0" />
                <span>{tab.label} <span className="tabular-nums">({tab.count})</span></span>
              </button>
            );
          })}
        </div>

        {loading && !board ? (
          <div
            className="flex items-center justify-center gap-2 rounded-2xl border border-slate-200 bg-white py-16 text-sm text-slate-600"
            role="status"
          >
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>Đang tải cấu hình tự động hóa và mẫu công việc…</span>
          </div>
        ) : error ? (
          <EmptyStatePanel
            icon={<AlertCircleIcon className="size-6" />}
            title="Không tải được trang tự động hóa"
            description={error}
            actions={(
              <button
                type="button"
                onClick={() => void loadAll()}
                className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
              >
                <RefreshIcon className="size-4" />
                <span>Thử lại</span>
              </button>
            )}
          />
        ) : (
          <>
            {/* TAB 1: AUTOMATION RULES & EXECUTION LOG */}
            {activeTab === 'rules' && (
              <div
                id="automation-panel-rules"
                role="tabpanel"
                aria-labelledby="automation-tab-rules"
                className="space-y-5"
              >
                <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                  <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
                    <div>
                      <h2 className="text-base font-bold text-slate-950">Quy tắc tự động</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        Thiết lập tối đa 50 quy tắc phản ứng với sự kiện trên board.
                      </p>
                    </div>
                    {canMutate && (
                      <button
                        type="button"
                        onClick={openNewRuleForm}
                        disabled={busy}
                        className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs hover:bg-indigo-700 disabled:opacity-50"
                      >
                        <PlusIcon className="size-3.5" />
                        <span>Tạo quy tắc mới</span>
                      </button>
                    )}
                  </div>

                  {ruleFormOpen && canMutate && (
                    <form
                      onSubmit={handleRuleSubmit}
                      noValidate
                      className="mb-5 space-y-4 rounded-2xl border border-indigo-200 bg-indigo-50/40 p-4"
                    >
                      <div className="flex items-center justify-between">
                        <h3 className="text-sm font-bold text-slate-950">
                          {editingRuleId ? 'Chỉnh sửa quy tắc tự động' : 'Thêm quy tắc tự động'}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setRuleFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label="Đóng biểu mẫu quy tắc"
                        >
                          <XIcon className="size-4" />
                        </button>
                      </div>

                      {ruleFormError && (
                        <div
                          role="alert"
                          className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 p-3 text-xs font-medium text-rose-800 dark:text-rose-200"
                        >
                          <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
                          <span>{ruleFormError}</span>
                        </div>
                      )}

                      <div className="grid gap-3 sm:grid-cols-2">
                        <label className="block text-xs font-semibold text-slate-700">
                          Tên quy tắc
                          <input
                            type="text"
                            maxLength={120}
                            value={ruleName}
                            onChange={(e) => setRuleName(e.target.value)}
                            placeholder="VD: Chuyển Review -> Ưu tiên Cao"
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                          />
                        </label>
                        <label className="flex items-end gap-2 pb-2 text-xs font-semibold text-slate-700">
                          <input
                            type="checkbox"
                            checked={ruleEnabled}
                            onChange={(e) => setRuleEnabled(e.target.checked)}
                            className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500"
                          />
                          <span>Kích hoạt ngay</span>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2">
                        <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                          <label className="block text-xs font-semibold text-slate-700">
                            Điều kiện kích hoạt (Nếu)
                            <select
                              aria-label="Điều kiện kích hoạt"
                              value={triggerType}
                              onChange={(e) => setTriggerType(e.target.value as AutomationTriggerType)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs font-medium text-slate-900"
                            >
                              {(Object.keys(TRIGGER_LABELS) as AutomationTriggerType[]).map((key) => (
                                <option key={key} value={key}>{TRIGGER_LABELS[key]}</option>
                              ))}
                            </select>
                          </label>

                          {triggerType === 'TASK_MOVED_TO_COLUMN' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Cột kích hoạt
                              <select
                                aria-label="Cột kích hoạt"
                                value={triggerColumnId}
                                onChange={(e) => setTriggerColumnId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">Chọn cột kích hoạt</option>
                                {(board?.columns ?? []).map((col) => (
                                  <option key={col.id} value={col.id}>{col.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {triggerType === 'TASK_MOVED_TO_CATEGORY' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Nhóm trạng thái
                              <select
                                aria-label="Nhóm trạng thái kích hoạt"
                                value={triggerCategory}
                                onChange={(e) => setTriggerCategory(e.target.value as ColumnStatusCategory)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                {STATUS_CATEGORIES.map((cat) => (
                                  <option key={cat} value={cat}>{STATUS_CATEGORY_META[cat].label}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {triggerType === 'TASK_PRIORITY_CHANGED' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Mức ưu tiên mới
                              <select
                                aria-label="Mức ưu tiên kích hoạt"
                                value={triggerPriority}
                                onChange={(e) => setTriggerPriority(e.target.value as TaskPriority)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                {PRIORITIES.map((p) => (
                                  <option key={p} value={p}>{PRIORITY_LABEL[p]}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {triggerType === 'TASK_ASSIGNED' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Người được giao (tùy chọn)
                              <select
                                aria-label="Người được giao kích hoạt"
                                value={triggerAssigneeId}
                                onChange={(e) => setTriggerAssigneeId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">Bất kỳ thành viên nào</option>
                                {members.map((member) => (
                                  <option key={member.userId} value={member.userId}>{member.fullName}</option>
                                ))}
                              </select>
                            </label>
                          )}
                        </div>

                        <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                          <label className="block text-xs font-semibold text-slate-700">
                            Hành động tự động (Thì)
                            <select
                              aria-label="Hành động tự động"
                              value={actionType}
                              onChange={(e) => setActionType(e.target.value as AutomationActionType)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs font-medium text-slate-900"
                            >
                              {(Object.keys(ACTION_LABELS) as AutomationActionType[]).map((key) => (
                                <option key={key} value={key}>{ACTION_LABELS[key]}</option>
                              ))}
                            </select>
                          </label>

                          {actionType === 'MOVE_TO_COLUMN' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Cột đích
                              <select
                                aria-label="Cột đích hành động"
                                value={actionColumnId}
                                onChange={(e) => setActionColumnId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">Chọn cột đích</option>
                                {(board?.columns ?? []).map((col) => (
                                  <option key={col.id} value={col.id}>{col.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'SET_PRIORITY' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Độ ưu tiên áp dụng
                              <select
                                aria-label="Độ ưu tiên hành động"
                                value={actionPriority}
                                onChange={(e) => setActionPriority(e.target.value as TaskPriority)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                {PRIORITIES.map((p) => (
                                  <option key={p} value={p}>{PRIORITY_LABEL[p]}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'ASSIGN_USER' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Thành viên phụ trách
                              <select
                                aria-label="Thành viên hành động"
                                value={actionAssigneeId}
                                onChange={(e) => setActionAssigneeId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">Chọn thành viên</option>
                                {members.map((member) => (
                                  <option key={member.userId} value={member.userId}>{member.fullName}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'ADD_LABEL' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Nhãn cần gắn
                              <select
                                aria-label="Nhãn hành động"
                                value={actionLabelId}
                                onChange={(e) => setActionLabelId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">Chọn nhãn</option>
                                {labels.map((label) => (
                                  <option key={label.id} value={label.id}>{label.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'ADD_COMMENT' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              Nội dung bình luận (tối đa 1.000 ký tự)
                              <textarea
                                rows={2}
                                maxLength={1000}
                                value={actionComment}
                                onChange={(e) => setActionComment(e.target.value)}
                                placeholder="VD: Đã chuyển sang bước review, vui lòng kiểm tra CI."
                                className="mt-1 w-full rounded-xl border border-slate-300 bg-white p-2 text-xs"
                              />
                            </label>
                          )}
                        </div>
                      </div>

                      <div className="flex justify-end gap-2">
                        <button
                          type="button"
                          onClick={() => setRuleFormOpen(false)}
                          className="min-h-9 rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700 hover:bg-slate-50"
                        >
                          Hủy
                        </button>
                        <button
                          type="submit"
                          disabled={busy}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                        >
                          {busy && <LoadingSpinner className="size-3.5 text-white" />}
                          <span>{editingRuleId ? 'Lưu quy tắc' : 'Tạo quy tắc'}</span>
                        </button>
                      </div>
                    </form>
                  )}

                  {rules.length === 0 ? (
                    <EmptyStatePanel
                      icon={<SparklesIcon className="size-6" />}
                      title="Chưa có quy tắc tự động nào"
                      description="Tạo quy tắc đầu tiên để tự động gán độ ưu tiên, người phụ trách, nhãn hoặc chuyển cột khi công việc thay đổi."
                    />
                  ) : (
                    <ul className="divide-y divide-slate-200/80">
                      {rules.map((rule) => {
                        const execution = latestExecutionByRule.get(rule.id);
                        return (
                          <li key={rule.id} className="flex flex-wrap items-center justify-between gap-3 py-3.5">
                            <div className="min-w-0 flex-1">
                              <div className="flex flex-wrap items-center gap-2">
                                <span className="font-semibold break-words text-slate-950">{rule.name}</span>
                                <Badge tone={rule.enabled ? 'success' : 'neutral'}>
                                  {rule.enabled ? 'Đang bật' : 'Đã tắt'}
                                </Badge>
                              </div>
                              <p className="mt-1 text-xs text-slate-600">
                                <span className="font-medium text-slate-800">{describeTrigger(rule)}</span>
                                {' → '}
                                <span className="font-medium text-indigo-700">{describeAction(rule)}</span>
                              </p>
                              {execution && (
                                <div className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-slate-600">
                                  <span>Lần chạy gần nhất</span>
                                  <Badge tone={executionMeta(execution.status).tone}>
                                    {executionMeta(execution.status).label}
                                  </Badge>
                                  <span>{formatDateTime(execution.executedAt)}</span>
                                  {execution.status !== 'SUCCEEDED' && (
                                    <span className="break-words">{formatExecutionReason(execution.reason, execution.status)}</span>
                                  )}
                                </div>
                              )}
                            </div>

                            {canMutate && (
                              <div className="flex items-center gap-1.5">
                                <button
                                  type="button"
                                  disabled={busy}
                                  onClick={() => void handleToggleRule(rule)}
                                  className="min-h-8 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                                >
                                  {rule.enabled ? 'Tắt' : 'Bật'}
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Sửa quy tắc ${rule.name}`}
                                  onClick={() => openEditRuleForm(rule)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:bg-slate-50 hover:text-indigo-600 disabled:opacity-50"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Xóa quy tắc ${rule.name}`}
                                  onClick={() => void handleDeleteRule(rule.id)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-100 bg-white text-slate-600 hover:bg-rose-50 dark:hover:bg-rose-950/50 hover:text-rose-600 dark:hover:text-rose-200 disabled:opacity-50"
                                >
                                  <TrashIcon className="size-3.5" />
                                </button>
                              </div>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  )}
                </section>

                {/* Recent Execution History */}
                <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                  <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <HistoryIcon className="size-4 text-slate-500" />
                      <h2 className="text-sm font-bold text-slate-950">Lịch sử thực thi gần đây (50 lượt mới nhất)</h2>
                    </div>
                    <button
                      type="button"
                      onClick={() => void handleRefreshExecutions()}
                      disabled={busy}
                      className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                    >
                      <RefreshIcon className="size-3.5" />
                      <span>Tải lại lịch sử</span>
                    </button>
                  </div>

                  {executions.length === 0 ? (
                    <p className="py-6 text-center text-xs text-slate-500">
                      Chưa có lượt thực thi tự động nào được ghi nhận trên board này.
                    </p>
                  ) : (
                    <div
                      className="overflow-x-auto focus-visible:outline-2 focus-visible:outline-indigo-500"
                      role="region"
                      aria-label="Bảng lịch sử thực thi"
                      tabIndex={0}
                    >
                      <table className="w-full min-w-[32rem] text-left text-xs">
                        <thead className="border-b border-slate-200 text-[11px] uppercase tracking-wider text-slate-500">
                          <tr>
                            <th className="py-2 pr-3">Thời gian</th>
                            <th className="py-2 pr-3">Quy tắc</th>
                            <th className="py-2 pr-3">Độ sâu</th>
                            <th className="py-2 pr-3">Trạng thái</th>
                            <th className="py-2">Chi tiết</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-100">
                          {executions.map((entry) => {
                            const meta = executionMeta(entry.status);
                            return (
                              <tr key={entry.id}>
                                <td className="whitespace-nowrap py-2.5 pr-3 text-slate-600">
                                  {formatDateTime(entry.executedAt)}
                                </td>
                                <td className="py-2.5 pr-3 font-medium text-slate-900">
                                  {entry.ruleName ?? 'Quy tắc đã xóa'}
                                </td>
                                <td className="py-2.5 pr-3 tabular-nums text-slate-600">{entry.depth}</td>
                                <td className="py-2.5 pr-3">
                                  <Badge tone={meta.tone}>{meta.label}</Badge>
                                </td>
                                <td className="py-2.5 text-slate-600">
                                  {formatExecutionReason(entry.reason, entry.status)}
                                  {entry.triggerTaskId && (
                                    <Link
                                      to={`/boards/${boardId}?task=${encodeURIComponent(entry.triggerTaskId)}`}
                                      className="mt-1 block w-fit font-semibold text-indigo-700 hover:underline"
                                    >
                                      Mở công việc
                                    </Link>
                                  )}
                                </td>
                              </tr>
                            );
                          })}
                        </tbody>
                      </table>
                    </div>
                  )}
                </section>
              </div>
            )}

            {/* TAB 2: TASK TEMPLATES */}
            {activeTab === 'templates' && (
              <div
                id="automation-panel-templates"
                role="tabpanel"
                aria-labelledby="automation-tab-templates"
                className="space-y-5"
              >
                <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                  <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
                    <div>
                      <h2 className="text-base font-bold text-slate-950">Mẫu công việc</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        Gồm 2 mẫu mặc định (Bug / Feature) và tối đa 30 mẫu tùy chỉnh kèm checklist tự động khi tạo thẻ.
                      </p>
                    </div>
                    {canMutate && (
                      <button
                        type="button"
                        onClick={openNewTemplateForm}
                        disabled={busy}
                        className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs hover:bg-indigo-700 disabled:opacity-50"
                      >
                        <PlusIcon className="size-3.5" />
                        <span>Tạo mẫu tùy chỉnh</span>
                      </button>
                    )}
                  </div>

                  {templateFormOpen && canMutate && (
                    <form
                      onSubmit={handleTemplateSubmit}
                      noValidate
                      className="mb-5 space-y-4 rounded-2xl border border-indigo-200 bg-indigo-50/40 p-4"
                    >
                      <div className="flex items-center justify-between">
                        <h3 className="text-sm font-bold text-slate-950">
                          {editingTemplateId ? 'Chỉnh sửa mẫu công việc' : 'Thêm mẫu công việc tùy chỉnh'}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setTemplateFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label="Đóng biểu mẫu template"
                        >
                          <XIcon className="size-4" />
                        </button>
                      </div>

                      {tplFormError && (
                        <div
                          role="alert"
                          className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 p-3 text-xs font-medium text-rose-800 dark:text-rose-200"
                        >
                          <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
                          <span>{tplFormError}</span>
                        </div>
                      )}

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                        <label className="block text-xs font-semibold text-slate-700 sm:col-span-2">
                          Tên mẫu
                          <input
                            type="text"
                            maxLength={120}
                            value={tplName}
                            onChange={(e) => setTplName(e.target.value)}
                            placeholder="VD: Triển khai bản phát hành"
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-900"
                          />
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Loại mặc định
                          <select
                            aria-label="Loại công việc mặc định"
                            value={tplIssueType}
                            onChange={(e) => setTplIssueType(e.target.value as TaskIssueType)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {ISSUE_TYPES.map((type) => (
                              <option key={type} value={type}>{ISSUE_TYPE_LABEL[type]}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Ưu tiên mặc định
                          <select
                            aria-label="Độ ưu tiên mặc định"
                            value={tplPriority}
                            onChange={(e) => setTplPriority(e.target.value as TaskPriority)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {PRIORITIES.map((p) => (
                              <option key={p} value={p}>{PRIORITY_LABEL[p]}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2">
                        <label className="block text-xs font-semibold text-slate-700">
                          Story Points mặc định
                          <select
                            aria-label="Story Points mặc định"
                            value={tplStoryPoints}
                            onChange={(e) => setTplStoryPoints(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">Không đặt sẵn</option>
                            {FIBONACCI_STORY_POINTS.map((sp) => (
                              <option key={sp} value={String(sp)}>{sp}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <label className="block text-xs font-semibold text-slate-700">
                        Mô tả mẫu (Markdown)
                        <textarea
                          rows={4}
                          value={tplDescription}
                          onChange={(e) => setTplDescription(e.target.value)}
                          placeholder="## Mục tiêu&#10;- ..."
                          className="mt-1 w-full rounded-xl border border-slate-300 bg-white p-2.5 text-xs font-mono"
                        />
                      </label>

                      <label className="block text-xs font-semibold text-slate-700">
                        Danh sách checklist mặc định (mỗi dòng 1 mục, tối đa 20 mục)
                        <textarea
                          rows={4}
                          value={tplChecklistText}
                          onChange={(e) => setTplChecklistText(e.target.value)}
                          placeholder="Kiểm tra migration&#10;Chạy smoke test"
                          className="mt-1 w-full rounded-xl border border-slate-300 bg-white p-2.5 text-xs"
                        />
                      </label>

                      <div className="flex justify-end gap-2">
                        <button
                          type="button"
                          onClick={() => setTemplateFormOpen(false)}
                          className="min-h-9 rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700"
                        >
                          Hủy
                        </button>
                        <button
                          type="submit"
                          disabled={busy}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                        >
                          {busy && <LoadingSpinner className="size-3.5 text-white" />}
                          <span>{editingTemplateId ? 'Lưu mẫu' : 'Tạo mẫu'}</span>
                        </button>
                      </div>
                    </form>
                  )}

                  {templates.length === 0 && (
                    <EmptyStatePanel
                      icon={<CheckSquareIcon className="size-6" />}
                      title="Chưa có mẫu công việc"
                      description="Mẫu lưu sẵn loại, độ ưu tiên và checklist để dùng khi tạo thẻ."
                    />
                  )}
                  <div className="grid gap-3 md:grid-cols-2">
                    {templates.map((tpl) => (
                      <article
                        key={tpl.id}
                        className="flex min-w-0 flex-col justify-between rounded-xl border border-slate-100 bg-slate-50 p-4"
                      >
                        <div>
                          <div className="flex items-start justify-between gap-2">
                            <div className="flex flex-wrap items-center gap-2">
                              <h3 className="min-w-0 font-semibold break-words text-slate-950">{tpl.name}</h3>
                              {tpl.builtIn ? (
                                <Badge tone="brand">Mẫu mặc định</Badge>
                              ) : (
                                <Badge tone="neutral">Tùy chỉnh</Badge>
                              )}
                            </div>

                            {canMutate && !tpl.builtIn && (
                              <div className="flex items-center gap-1">
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Sửa mẫu ${tpl.name}`}
                                  onClick={() => openEditTemplateForm(tpl)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:text-indigo-600"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Xóa mẫu ${tpl.name}`}
                                  onClick={() => void handleDeleteTemplate(tpl.id)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-100 bg-white text-slate-600 hover:bg-rose-50 dark:hover:bg-rose-950/50 hover:text-rose-600 dark:hover:text-rose-200"
                                >
                                  <TrashIcon className="size-3.5" />
                                </button>
                              </div>
                            )}
                          </div>

                          <div className="mt-2 flex flex-wrap items-center gap-2 text-xs text-slate-600">
                            <span>Loại: <strong>{ISSUE_TYPE_LABEL[tpl.defaultIssueType]}</strong></span>
                            <span>·</span>
                            <span>Ưu tiên: <strong>{PRIORITY_LABEL[tpl.defaultPriority]}</strong></span>
                            {tpl.defaultStoryPoints !== null && (
                              <>
                                <span>·</span>
                                <span><strong>{tpl.defaultStoryPoints} SP</strong></span>
                              </>
                            )}
                          </div>

                          {tpl.checklistItems.length > 0 && (
                            <ul className="mt-3 space-y-1 text-xs text-slate-700">
                              {tpl.checklistItems.map((item, idx) => (
                                <li key={`${tpl.id}-chk-${idx}`} className="flex items-center gap-1.5">
                                  <CheckSquareIcon className="size-3.5 shrink-0 text-indigo-700" />
                                  <span className="truncate">{item}</span>
                                </li>
                              ))}
                            </ul>
                          )}
                        </div>
                      </article>
                    ))}
                  </div>
                </section>
              </div>
            )}

            {/* TAB 3: RECURRING TASKS */}
            {activeTab === 'recurring' && (
              <div
                id="automation-panel-recurring"
                role="tabpanel"
                aria-labelledby="automation-tab-recurring"
                className="space-y-5"
              >
                <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                  <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
                    <div>
                      <h2 className="text-base font-bold text-slate-950">Công việc định kỳ</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        Lên lịch tạo thẻ hằng ngày, hằng tuần hoặc hằng tháng.
                      </p>
                    </div>
                    {canMutate && (
                      <button
                        type="button"
                        onClick={openNewRecurringForm}
                        disabled={busy}
                        className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs hover:bg-indigo-700 disabled:opacity-50"
                      >
                        <PlusIcon className="size-3.5" />
                        <span>Tạo lịch định kỳ</span>
                      </button>
                    )}
                  </div>

                  {recurringFormOpen && canMutate && (
                    <form
                      onSubmit={handleRecurringSubmit}
                      noValidate
                      className="mb-5 space-y-4 rounded-2xl border border-indigo-200 bg-indigo-50/40 p-4"
                    >
                      <div className="flex items-center justify-between">
                        <h3 className="text-sm font-bold text-slate-950">
                          {editingRecurringId ? 'Chỉnh sửa lịch định kỳ' : 'Thêm lịch công việc định kỳ'}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setRecurringFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label="Đóng biểu mẫu công việc định kỳ"
                        >
                          <XIcon className="size-4" />
                        </button>
                      </div>

                      {recFormError && (
                        <div
                          role="alert"
                          className="flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 p-3 text-xs font-medium text-rose-800 dark:text-rose-200"
                        >
                          <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
                          <span>{recFormError}</span>
                        </div>
                      )}

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
                        <label className="block text-xs font-semibold text-slate-700 sm:col-span-2">
                          Tiêu đề công việc
                          <input
                            type="text"
                            maxLength={255}
                            value={recTitle}
                            onChange={(e) => setRecTitle(e.target.value)}
                            placeholder="VD: Kiểm tra phát hành cuối tuần"
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-900"
                          />
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Cột tạo mới
                          <select
                            aria-label="Cột tạo mới định kỳ"
                            value={recColumnId}
                            onChange={(e) => setRecColumnId(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">Chọn cột đích</option>
                            {(board?.columns ?? []).map((col) => (
                              <option key={col.id} value={col.id}>{col.name}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                        <label className="block text-xs font-semibold text-slate-700">
                          Chu kỳ
                          <select
                            aria-label="Chu kỳ lặp"
                            value={recCadence}
                            onChange={(e) => setRecCadence(e.target.value as RecurringCadence)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {(Object.keys(CADENCE_LABELS) as RecurringCadence[]).map((key) => (
                              <option key={key} value={key}>{CADENCE_LABELS[key]}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Khoảng lặp ({recCadence === 'DAILY' ? '1–30 ngày' : recCadence === 'WEEKLY' ? '1–12 tuần' : '1–12 tháng'})
                          <input
                            type="number"
                            min={1}
                            max={recCadence === 'DAILY' ? 30 : 12}
                            value={recInterval}
                            onChange={(e) => setRecInterval(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          />
                        </label>

                        {recCadence === 'WEEKLY' && (
                          <label className="block text-xs font-semibold text-slate-700">
                            Ngày trong tuần
                            <select
                              aria-label="Ngày trong tuần"
                              value={recDayOfWeek}
                              onChange={(e) => setRecDayOfWeek(e.target.value)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                            >
                              {DAY_OF_WEEK_OPTIONS.map((opt) => (
                                <option key={opt.value} value={String(opt.value)}>{opt.label}</option>
                              ))}
                            </select>
                          </label>
                        )}

                        {recCadence === 'MONTHLY' && (
                          <label className="block text-xs font-semibold text-slate-700">
                            Ngày trong tháng (1–28)
                            <input
                              type="number"
                              min={1}
                              max={28}
                              value={recDayOfMonth}
                              onChange={(e) => setRecDayOfMonth(e.target.value)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                            />
                          </label>
                        )}

                        <label className="block text-xs font-semibold text-slate-700">
                          Gắn mẫu (tùy chọn)
                          <select
                            aria-label="Mẫu liên kết định kỳ"
                            value={recTemplateId}
                            onChange={(e) => handleRecurringTemplateChange(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">Không dùng mẫu</option>
                            {templates.map((tpl) => (
                              <option key={tpl.id} value={tpl.id}>{tpl.name}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                        <label className="block text-xs font-semibold text-slate-700">
                          Độ ưu tiên
                          <select
                            aria-label="Độ ưu tiên định kỳ"
                            value={recPriority}
                            onChange={(e) => setRecPriority(e.target.value as TaskPriority)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {PRIORITIES.map((p) => (
                              <option key={p} value={p}>{PRIORITY_LABEL[p]}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Loại công việc
                          <select
                            aria-label="Loại công việc định kỳ"
                            value={recIssueType}
                            onChange={(e) => setRecIssueType(e.target.value as TaskIssueType)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {ISSUE_TYPES.map((type) => (
                              <option key={type} value={type}>{ISSUE_TYPE_LABEL[type]}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Người phụ trách
                          <select
                            aria-label="Người phụ trách định kỳ"
                            value={recAssigneeId}
                            onChange={(e) => setRecAssigneeId(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">Chưa giao</option>
                            {members.map((member) => (
                              <option key={member.userId} value={member.userId}>{member.fullName}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          Lần chạy kế tiếp (tùy chọn)
                          <input
                            type="datetime-local"
                            value={recNextRunLocal}
                            onChange={(e) => setRecNextRunLocal(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          />
                        </label>
                      </div>

                      <div className="flex flex-wrap items-center justify-between gap-3">
                        <label className="flex items-center gap-2 text-xs font-semibold text-slate-700">
                          <input
                            type="checkbox"
                            checked={recEnabled}
                            onChange={(e) => setRecEnabled(e.target.checked)}
                            className="size-4 rounded border-slate-300 text-indigo-600"
                          />
                          <span>Bật lịch định kỳ</span>
                        </label>

                        <div className="flex gap-2">
                          <button
                            type="button"
                            onClick={() => setRecurringFormOpen(false)}
                            className="min-h-9 rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700"
                          >
                            Hủy
                          </button>
                          <button
                            type="submit"
                            disabled={busy}
                            className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                          >
                            {busy && <LoadingSpinner className="size-3.5 text-white" />}
                            <span>{editingRecurringId ? 'Lưu lịch' : 'Tạo lịch'}</span>
                          </button>
                        </div>
                      </div>
                    </form>
                  )}

                  {recurringTasks.length === 0 ? (
                    <EmptyStatePanel
                      icon={<CalendarIcon className="size-6" />}
                      title="Chưa có lịch công việc định kỳ"
                      description="Lên lịch tự động tạo công việc triage, release checklist hoặc báo cáo định kỳ cho đội ngũ."
                    />
                  ) : (
                    <ul className="divide-y divide-slate-200/80">
                      {recurringTasks.map((schedule) => {
                        const col = columnsById.get(schedule.columnId);
                        const tpl = schedule.templateId ? templatesById.get(schedule.templateId) : null;
                        const assignee = schedule.assigneeId ? membersById.get(schedule.assigneeId) : null;
                        return (
                          <li key={schedule.id} className="flex flex-wrap items-center justify-between gap-3 py-3.5">
                            <div className="min-w-0 flex-1">
                              <div className="flex flex-wrap items-center gap-2">
                                <span className="min-w-0 font-semibold break-words text-slate-950">{schedule.title}</span>
                                <Badge tone={schedule.enabled ? 'success' : 'neutral'}>
                                  {schedule.enabled ? 'Đang chạy' : 'Tạm dừng'}
                                </Badge>
                                <Badge tone="brand">{describeCadence(schedule)}</Badge>
                              </div>
                              <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-slate-600">
                                <span>Cột: <strong>{col?.name ?? '—'}</strong></span>
                                {tpl && <span>Mẫu: <strong>{tpl.name}</strong></span>}
                                {assignee && <span>Phụ trách: <strong>{assignee.fullName}</strong></span>}
                                <span>Chạy kế tiếp: <strong>{formatDateTime(schedule.nextRunAt)}</strong></span>
                                <span>Lần cuối: <strong>{formatDateTime(schedule.lastRunAt)}</strong></span>
                              </div>
                            </div>

                            {canMutate && (
                              <div className="flex items-center gap-1.5">
                                <button
                                  type="button"
                                  disabled={busy}
                                  onClick={() => void handleToggleRecurring(schedule)}
                                  className="min-h-8 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                                >
                                  {schedule.enabled ? 'Tạm dừng' : 'Bật lại'}
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Sửa lịch ${schedule.title}`}
                                  onClick={() => openEditRecurringForm(schedule)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:text-indigo-600 disabled:opacity-50"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={`Xóa lịch ${schedule.title}`}
                                  onClick={() => void handleDeleteRecurring(schedule.id)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-100 bg-white text-slate-600 hover:bg-rose-50 dark:hover:bg-rose-950/50 hover:text-rose-600 dark:hover:text-rose-200 disabled:opacity-50"
                                >
                                  <TrashIcon className="size-3.5" />
                                </button>
                              </div>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  )}
                </section>
              </div>
            )}
          </>
        )}
      </div>
    </main>
  );
}
