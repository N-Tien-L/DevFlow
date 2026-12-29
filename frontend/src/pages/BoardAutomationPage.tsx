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
import { useBoardShell } from '../components/layout/useBoardShell';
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
  ISSUE_TYPE_KEY,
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
import { translate } from '../i18n/translate';
import { useI18n, type I18nContextValue, type Locale, type MessageKey } from '../i18n/I18nProvider';

type AutomationTab = 'rules' | 'templates' | 'recurring' | 'history';

const TRIGGER_LABELS: Record<AutomationTriggerType, MessageKey> = {
  TASK_CREATED: 'automation.triggerCreated',
  TASK_MOVED_TO_COLUMN: 'automation.triggerColumn',
  TASK_MOVED_TO_CATEGORY: 'automation.triggerCategory',
  TASK_PRIORITY_CHANGED: 'automation.triggerPriority',
  TASK_ASSIGNED: 'automation.triggerAssigned',
  CHECKLIST_COMPLETED: 'automation.triggerChecklist',
};

const ACTION_LABELS: Record<AutomationActionType, MessageKey> = {
  MOVE_TO_COLUMN: 'automation.actionMove',
  SET_PRIORITY: 'automation.actionPriority',
  ASSIGN_USER: 'automation.actionAssign',
  ADD_LABEL: 'automation.actionLabel',
  ADD_COMMENT: 'automation.actionComment',
};

const EXECUTION_STATUS_META: Record<
  AutomationExecutionStatus,
  { label: MessageKey; tone: 'success' | 'warning' | 'danger' }
> = {
  SUCCEEDED: { label: 'automation.succeeded', tone: 'success' },
  SKIPPED_DEPTH_LIMIT: { label: 'automation.depthBlocked', tone: 'warning' },
  FAILED: { label: 'automation.failed', tone: 'danger' },
};

function executionMeta(status: AutomationExecutionStatus) {
  return Object.hasOwn(EXECUTION_STATUS_META, status)
    ? EXECUTION_STATUS_META[status]
    : { label: 'automation.unknownStatus' as const, tone: 'warning' as const };
}

const EXECUTION_REASON_LABELS: Record<string, MessageKey> = {
  MAX_DEPTH_EXCEEDED: 'automation.reasonDepth',
  CYCLE_DETECTED: 'automation.reasonCycle',
  COLUMN_NOT_CONFIGURED: 'automation.reasonNoColumn',
  COLUMN_NOT_FOUND: 'automation.reasonColumnGone',
  TASK_LIMIT_REACHED: 'automation.reasonColumnFull',
  PRIORITY_NOT_CONFIGURED: 'automation.reasonNoPriority',
  LABEL_NOT_FOUND: 'automation.reasonLabelGone',
  TASK_LABEL_LIMIT_REACHED: 'automation.reasonLabelLimit',
  ASSIGNEE_NOT_MEMBER: 'automation.reasonNotMember',
  COMMENT_INVALID: 'automation.reasonBadComment',
  ALREADY_IN_COLUMN: 'automation.reasonInColumn',
  ALREADY_AT_PRIORITY: 'automation.reasonAtPriority',
  ALREADY_ASSIGNED: 'automation.reasonAssigned',
  LABEL_ALREADY_ATTACHED: 'automation.reasonLabelled',
  PERMISSION_CHECK_UNAVAILABLE: 'automation.reasonPermission',
  SERVICE_UNAVAILABLE: 'automation.reasonUnavailable',
  ACTION_EXECUTION_ERROR: 'automation.reasonError',
  BOARD_ARCHIVED: 'automation.reasonBoardArchived',
  TASK_ARCHIVED: 'automation.reasonTaskArchived',
};

function formatExecutionReason(
  reason: string | null,
  status: AutomationExecutionStatus,
  t: I18nContextValue['t'],
): string {
  if (!reason) return '—';
  const mapped = EXECUTION_REASON_LABELS[reason];
  if (mapped) return t(mapped);
  if (status === 'SKIPPED_DEPTH_LIMIT') return t('automation.blockedDepth');
  if (status === 'FAILED') return t('automation.actionFailed');
  return t('automation.handled');
}

const CADENCE_LABELS: Record<RecurringCadence, MessageKey> = {
  DAILY: 'automation.daily',
  WEEKLY: 'automation.weekly',
  MONTHLY: 'automation.monthly',
};

const DAY_OF_WEEK_OPTIONS: ReadonlyArray<{ value: number; label: MessageKey }> = [
  { value: 1, label: 'automation.mon' },
  { value: 2, label: 'automation.tue' },
  { value: 3, label: 'automation.wed' },
  { value: 4, label: 'automation.thu' },
  { value: 5, label: 'automation.fri' },
  { value: 6, label: 'automation.sat' },
  { value: 7, label: 'automation.sun' },
];

const STATUS_CATEGORIES: ColumnStatusCategory[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'];
const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];

function formatDateTime(iso: string | null, t: I18nContextValue['t'], locale: Locale): string {
  if (!iso) return t('automation.neverRun');
  const date = new Date(iso);
  if (!Number.isFinite(date.getTime())) return iso;
  return date.toLocaleString(locale, {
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
  const { t } = useI18n();
  const { boardId } = useParams();

  if (!boardId) {
    return (
      <main className="mx-auto max-w-5xl px-4 py-10">
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title={t('automation.noBoard')}
          description={t('automation.noBoardHint')}
          actions={(
            <Link
              to="/boards"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
            >
              <span>{t('automation.toBoards')}</span>
            </Link>
          )}
        />
      </main>
    );
  }

  return <BoardAutomationPageContent key={boardId} boardId={boardId} />;
}

function BoardAutomationPageContent({ boardId }: { boardId: string }) {
  const { t, locale } = useI18n();
  const { user, ready: authReady, request, sessionGeneration } = useAuth();

  const [activeTab, setActiveTab] = useState<AutomationTab>('rules');
  const [board, setBoard] = useState<BoardResponse | null>(null);
  useBoardShell(request, board);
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
    { id: 'rules', label: t('automation.tabRules'), count: rules.length, icon: SparklesIcon },
    { id: 'templates', label: t('automation.tabTemplates'), count: templates.length, icon: CheckSquareIcon },
    { id: 'recurring', label: t('automation.tabRecurring'), count: recurringTasks.length, icon: ClockIcon },
    { id: 'history', label: t('automation.tabHistory'), count: executions.length, icon: HistoryIcon },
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
      setError(boardCrudErrorMessage(reason, translate('automation.loadFailed')));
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
        onError(boardCrudErrorMessage(reason, t('automation.saveFailed')));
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
      setRuleFormError(t('automation.needRuleName'));
      return;
    }

    const triggerConfig: Partial<AutomationTriggerConfig> = {};
    if (triggerType === 'TASK_MOVED_TO_COLUMN') {
      if (!triggerColumnId) {
        setRuleFormError(t('automation.needTriggerColumn'));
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
        setRuleFormError(t('automation.needTargetColumn'));
        return;
      }
      actionConfig.columnId = actionColumnId;
    } else if (actionType === 'SET_PRIORITY') {
      actionConfig.priority = actionPriority;
    } else if (actionType === 'ASSIGN_USER') {
      if (!actionAssigneeId) {
        setRuleFormError(t('automation.needAssignee'));
        return;
      }
      actionConfig.assigneeId = actionAssigneeId;
    } else if (actionType === 'ADD_LABEL') {
      if (!actionLabelId) {
        setRuleFormError(t('automation.needLabel'));
        return;
      }
      actionConfig.labelId = actionLabelId;
    } else if (actionType === 'ADD_COMMENT') {
      if (!actionComment.trim()) {
        setRuleFormError(t('automation.needComment'));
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
      setTplFormError(t('automation.needTemplateName'));
      return;
    }
    const checklistItems = tplChecklistText
      .split('\n')
      .map((line) => line.trim())
      .filter((line) => line.length > 0);
    if (checklistItems.length > 20) {
      setTplFormError(t('automation.checklistLimit'));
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
      setRecFormError(t('automation.needTaskTitle'));
      return;
    }
    if (!recColumnId) {
      setRecFormError(t('automation.needTargetColumn'));
      return;
    }
    const maxInterval = recCadence === 'DAILY' ? 30 : 12;
    const parsedInterval = /^\d+$/.test(recInterval.trim()) ? Number.parseInt(recInterval.trim(), 10) : Number.NaN;
    if (!Number.isFinite(parsedInterval) || parsedInterval < 1 || parsedInterval > maxInterval) {
      setRecFormError(t('automation.intervalRange', { maxInterval }));
      return;
    }

    let parsedDayOfWeek: number | null = null;
    if (recCadence === 'WEEKLY') {
      parsedDayOfWeek = /^\d+$/.test(recDayOfWeek.trim()) ? Number.parseInt(recDayOfWeek.trim(), 10) : Number.NaN;
      if (!Number.isFinite(parsedDayOfWeek) || parsedDayOfWeek < 1 || parsedDayOfWeek > 7) {
        setRecFormError(t('automation.weekdayRange'));
        return;
      }
    }

    let parsedDayOfMonth: number | null = null;
    if (recCadence === 'MONTHLY') {
      parsedDayOfMonth = /^\d+$/.test(recDayOfMonth.trim()) ? Number.parseInt(recDayOfMonth.trim(), 10) : Number.NaN;
      if (!Number.isFinite(parsedDayOfMonth) || parsedDayOfMonth < 1 || parsedDayOfMonth > 28) {
        setRecFormError(t('automation.monthDayRange'));
        return;
      }
    }

    let nextRunIso: string | null = null;
    if (recNextRunLocal.trim()) {
      const parsed = new Date(recNextRunLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setRecFormError(t('automation.badNextRun'));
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
    const base = t(TRIGGER_LABELS[rule.triggerType]);
    if (rule.triggerType === 'TASK_MOVED_TO_COLUMN' && rule.triggerConfig.columnId) {
      const col = columnsById.get(rule.triggerConfig.columnId);
      return `${base}: ${col?.name ?? t('automation.deletedColumn')}`;
    }
    if (rule.triggerType === 'TASK_MOVED_TO_CATEGORY' && rule.triggerConfig.statusCategory) {
      return `${base}: ${t(STATUS_CATEGORY_META[rule.triggerConfig.statusCategory].key)}`;
    }
    if (rule.triggerType === 'TASK_PRIORITY_CHANGED' && rule.triggerConfig.priority) {
      return `${base}: ${PRIORITY_LABEL[rule.triggerConfig.priority]}`;
    }
    if (rule.triggerType === 'TASK_ASSIGNED' && rule.triggerConfig.assigneeId) {
      const member = membersById.get(rule.triggerConfig.assigneeId);
      return `${base}: ${member?.fullName ?? t('shell.member')}`;
    }
    return base;
  };

  const describeAction = (rule: BoardAutomationRule): string => {
    const base = t(ACTION_LABELS[rule.actionType]);
    if (rule.actionType === 'MOVE_TO_COLUMN' && rule.actionConfig.columnId) {
      const col = columnsById.get(rule.actionConfig.columnId);
      return `${base}: ${col?.name ?? t('automation.deletedColumn')}`;
    }
    if (rule.actionType === 'SET_PRIORITY' && rule.actionConfig.priority) {
      return `${base}: ${PRIORITY_LABEL[rule.actionConfig.priority]}`;
    }
    if (rule.actionType === 'ASSIGN_USER' && rule.actionConfig.assigneeId) {
      const member = membersById.get(rule.actionConfig.assigneeId);
      return `${base}: ${member?.fullName ?? t('shell.member')}`;
    }
    if (rule.actionType === 'ADD_LABEL' && rule.actionConfig.labelId) {
      const label = labelsById.get(rule.actionConfig.labelId);
      return `${base}: ${label?.name ?? t('automation.deletedLabel')}`;
    }
    if (rule.actionType === 'ADD_COMMENT' && rule.actionConfig.content) {
      return `${base}: "${rule.actionConfig.content}"`;
    }
    return base;
  };

  const describeCadence = (schedule: RecurringTaskSchedule): string => {
    if (schedule.cadence === 'DAILY') {
      return schedule.intervalValue === 1 ? t('automation.daily') : t('automation.everyDays', { intervalValue: schedule.intervalValue });
    }
    if (schedule.cadence === 'WEEKLY') {
      const dayLabel = t(DAY_OF_WEEK_OPTIONS.find((item) => item.value === schedule.dayOfWeek)?.label ?? 'automation.mon');
      return schedule.intervalValue === 1
        ? t('automation.weeklyOn', { dayLabel })
        : t('automation.everyWeeksOn', { intervalValue: schedule.intervalValue, dayLabel });
    }
    return schedule.intervalValue === 1
      ? t('automation.monthlyOn', { value: schedule.dayOfMonth ?? 1 })
      : t('automation.everyMonthsOn', { intervalValue: schedule.intervalValue, value: schedule.dayOfMonth ?? 1 });
  };

  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl px-3 py-5 text-[var(--df-ink)] sm:px-6 sm:py-7 lg:pb-20">
      <header className="mb-5">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <h1 className="min-w-0 flex flex-col-reverse text-2xl leading-tight font-bold tracking-tight break-words sm:text-[1.75rem]">
            {board && (
              <>
                <span className="mt-1 block text-sm font-medium tracking-normal text-[var(--df-ink-muted)]">{board.name}</span>
                <span className="sr-only">{' · '}</span>
              </>
            )}
            {t('subnav.automation')}
          </h1>
          <button
            type="button"
            onClick={() => void loadAll()}
            disabled={loading || busy}
            aria-label={t('automation.refreshData')}
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-100 bg-white px-3 text-xs font-semibold text-slate-600 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:opacity-50"
          >
            <RefreshIcon className="size-3.5" />
            <span>{t('automation.refresh')}</span>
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
              {t('automation.readOnly')}
            </span>
          </div>
        )}

        {!loading && !error && board?.archived && (
          <div
            role="status"
            className="flex items-start gap-2.5 rounded-2xl border border-amber-200 bg-amber-50 dark:bg-amber-950/50 px-4 py-3 text-sm text-amber-900 dark:text-amber-200"
          >
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
            <span>{t('automation.archived')}</span>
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
              aria-label={t('automation.closeError')}
              className="rounded-lg p-1 text-rose-600 dark:text-rose-200 hover:bg-rose-100 dark:hover:bg-rose-900"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        )}

        {/* Section Tabs */}
        <div
          role="tablist"
          aria-label={t('automation.sections')}
          className="grid w-full grid-cols-2 gap-1 rounded-xl bg-[var(--df-surface-subtle)] p-1 sm:flex sm:w-fit"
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
                  'inline-flex min-h-10 items-center gap-1.5 rounded-lg px-3 text-xs font-semibold',
                  selected
                    ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-xs'
                    : 'text-[var(--df-ink-secondary)] hover:text-[var(--df-ink)]',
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
            <span>{t('automation.loading')}</span>
          </div>
        ) : error ? (
          <EmptyStatePanel
            icon={<AlertCircleIcon className="size-6" />}
            title={t('automation.pageFailed')}
            description={error}
            actions={(
              <button
                type="button"
                onClick={() => void loadAll()}
                className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
              >
                <RefreshIcon className="size-4" />
                <span>{t('common.retry')}</span>
              </button>
            )}
          />
        ) : (
          <>
            {/* TAB 1: AUTOMATION RULES */}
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
                      <h2 className="text-base font-bold text-slate-950">{t('automation.tabRules')}</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        {t('automation.rulesHint')}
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
                        <span>{t('automation.newRule')}</span>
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
                          {editingRuleId ? t('automation.editRule') : t('automation.addRule')}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setRuleFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label={t('automation.closeRule')}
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
                          {t('automation.ruleName')}
                          <input
                            type="text"
                            maxLength={120}
                            value={ruleName}
                            onChange={(e) => setRuleName(e.target.value)}
                            placeholder={t('automation.ruleNameExample')}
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
                          <span>{t('automation.enableNow')}</span>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2">
                        <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                          <label className="block text-xs font-semibold text-slate-700">
                            {t('automation.triggerHeading')}
                            <select
                              aria-label={t('automation.trigger')}
                              value={triggerType}
                              onChange={(e) => setTriggerType(e.target.value as AutomationTriggerType)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs font-medium text-slate-900"
                            >
                              {(Object.keys(TRIGGER_LABELS) as AutomationTriggerType[]).map((key) => (
                                <option key={key} value={key}>{t(TRIGGER_LABELS[key])}</option>
                              ))}
                            </select>
                          </label>

                          {triggerType === 'TASK_MOVED_TO_COLUMN' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.triggerColumnLabel')}
                              <select
                                aria-label={t('automation.triggerColumnLabel')}
                                value={triggerColumnId}
                                onChange={(e) => setTriggerColumnId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">{t('automation.pickTriggerColumn')}</option>
                                {(board?.columns ?? []).map((col) => (
                                  <option key={col.id} value={col.id}>{col.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {triggerType === 'TASK_MOVED_TO_CATEGORY' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.category')}
                              <select
                                aria-label={t('automation.triggerCategoryLabel')}
                                value={triggerCategory}
                                onChange={(e) => setTriggerCategory(e.target.value as ColumnStatusCategory)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                {STATUS_CATEGORIES.map((cat) => (
                                  <option key={cat} value={cat}>{t(STATUS_CATEGORY_META[cat].key)}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {triggerType === 'TASK_PRIORITY_CHANGED' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.newPriority')}
                              <select
                                aria-label={t('automation.triggerPriorityLabel')}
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
                              {t('automation.assigneeOptional')}
                              <select
                                aria-label={t('automation.triggerAssignee')}
                                value={triggerAssigneeId}
                                onChange={(e) => setTriggerAssigneeId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">{t('automation.anyMember')}</option>
                                {members.map((member) => (
                                  <option key={member.userId} value={member.userId}>{member.fullName}</option>
                                ))}
                              </select>
                            </label>
                          )}
                        </div>

                        <div className="space-y-2 rounded-xl border border-slate-200 bg-white p-3">
                          <label className="block text-xs font-semibold text-slate-700">
                            {t('automation.actionHeading')}
                            <select
                              aria-label={t('automation.action')}
                              value={actionType}
                              onChange={(e) => setActionType(e.target.value as AutomationActionType)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs font-medium text-slate-900"
                            >
                              {(Object.keys(ACTION_LABELS) as AutomationActionType[]).map((key) => (
                                <option key={key} value={key}>{t(ACTION_LABELS[key])}</option>
                              ))}
                            </select>
                          </label>

                          {actionType === 'MOVE_TO_COLUMN' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.targetColumn')}
                              <select
                                aria-label={t('automation.actionColumn')}
                                value={actionColumnId}
                                onChange={(e) => setActionColumnId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">{t('automation.pickTargetColumn')}</option>
                                {(board?.columns ?? []).map((col) => (
                                  <option key={col.id} value={col.id}>{col.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'SET_PRIORITY' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.applyPriority')}
                              <select
                                aria-label={t('automation.actionPriorityLabel')}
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
                              {t('automation.assignee')}
                              <select
                                aria-label={t('automation.actionMember')}
                                value={actionAssigneeId}
                                onChange={(e) => setActionAssigneeId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">{t('automation.pickMember')}</option>
                                {members.map((member) => (
                                  <option key={member.userId} value={member.userId}>{member.fullName}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'ADD_LABEL' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.labelToAdd')}
                              <select
                                aria-label={t('automation.actionLabelField')}
                                value={actionLabelId}
                                onChange={(e) => setActionLabelId(e.target.value)}
                                className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                              >
                                <option value="">{t('automation.pickLabel')}</option>
                                {labels.map((label) => (
                                  <option key={label.id} value={label.id}>{label.name}</option>
                                ))}
                              </select>
                            </label>
                          )}

                          {actionType === 'ADD_COMMENT' && (
                            <label className="block text-xs font-semibold text-slate-700">
                              {t('automation.commentLabel')}
                              <textarea
                                rows={2}
                                maxLength={1000}
                                value={actionComment}
                                onChange={(e) => setActionComment(e.target.value)}
                                placeholder={t('automation.commentExample')}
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
                          {t('common.cancel')}
                        </button>
                        <button
                          type="submit"
                          disabled={busy}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                        >
                          {busy && <LoadingSpinner className="size-3.5 text-white" />}
                          <span>{editingRuleId ? t('automation.saveRule') : t('automation.createRule')}</span>
                        </button>
                      </div>
                    </form>
                  )}

                  {rules.length === 0 ? (
                    <EmptyStatePanel
                      icon={<SparklesIcon className="size-6" />}
                      title={t('automation.noRules')}
                      description={t('automation.noRulesHint')}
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
                                  {rule.enabled ? t('automation.on') : t('automation.off')}
                                </Badge>
                              </div>
                              <p className="mt-1 text-xs text-slate-600">
                                <span className="font-medium text-slate-800">{describeTrigger(rule)}</span>
                                {' → '}
                                <span className="font-medium text-indigo-700">{describeAction(rule)}</span>
                              </p>
                              {execution && (
                                <div className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-slate-600">
                                  <span>{t('automation.lastRun')}</span>
                                  <Badge tone={executionMeta(execution.status).tone}>
                                    {t(executionMeta(execution.status).label)}
                                  </Badge>
                                  <span>{formatDateTime(execution.executedAt, t, locale)}</span>
                                  {execution.status !== 'SUCCEEDED' && (
                                    <span className="break-words">{formatExecutionReason(execution.reason, execution.status, t)}</span>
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
                                  {rule.enabled ? t('automation.turnOff') : t('automation.turnOn')}
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.editRuleNamed', { name: rule.name })}
                                  onClick={() => openEditRuleForm(rule)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:bg-slate-50 hover:text-indigo-600 disabled:opacity-50"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.deleteRuleNamed', { name: rule.name })}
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
              </div>
            )}

            {/* TAB 4: EXECUTION HISTORY */}
            {activeTab === 'history' && (
              <div id="automation-panel-history" role="tabpanel" aria-labelledby="automation-tab-history">
                <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                  <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2">
                      <HistoryIcon className="size-4 text-slate-500" />
                      <h2 className="text-sm font-bold text-slate-950">{t('automation.history')}</h2>
                    </div>
                    <button
                      type="button"
                      onClick={() => void handleRefreshExecutions()}
                      disabled={busy}
                      className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
                    >
                      <RefreshIcon className="size-3.5" />
                      <span>{t('automation.reloadHistory')}</span>
                    </button>
                  </div>

                  {executions.length === 0 ? (
                    <p className="py-6 text-center text-xs text-slate-500">
                      {t('automation.noHistory')}
                    </p>
                  ) : (
                    <div
                      className="overflow-x-auto focus-visible:outline-2 focus-visible:outline-indigo-500"
                      role="region"
                      aria-label={t('automation.historyTable')}
                      tabIndex={0}
                    >
                      <table className="w-full min-w-[32rem] text-left text-xs">
                        <thead className="border-b border-slate-200 text-[11px] uppercase tracking-wider text-slate-500">
                          <tr>
                            <th className="py-2 pr-3">{t('audit.colTime')}</th>
                            <th className="py-2 pr-3">{t('automation.colRule')}</th>
                            <th className="py-2 pr-3">{t('automation.colDepth')}</th>
                            <th className="py-2 pr-3">{t('automation.colStatus')}</th>
                            <th className="py-2">{t('automation.colDetail')}</th>
                          </tr>
                        </thead>
                        <tbody className="divide-y divide-slate-100">
                          {executions.map((entry) => {
                            const meta = executionMeta(entry.status);
                            return (
                              <tr key={entry.id}>
                                <td className="whitespace-nowrap py-2.5 pr-3 text-slate-600">
                                  {formatDateTime(entry.executedAt, t, locale)}
                                </td>
                                <td className="py-2.5 pr-3 font-medium text-slate-900">
                                  {entry.ruleName ?? t('automation.deletedRule')}
                                </td>
                                <td className="py-2.5 pr-3 tabular-nums text-slate-600">{entry.depth}</td>
                                <td className="py-2.5 pr-3">
                                  <Badge tone={meta.tone}>{t(meta.label)}</Badge>
                                </td>
                                <td className="py-2.5 text-slate-600">
                                  {formatExecutionReason(entry.reason, entry.status, t)}
                                  {entry.triggerTaskId && (
                                    <Link
                                      to={`/boards/${boardId}?task=${encodeURIComponent(entry.triggerTaskId)}`}
                                      className="mt-1 block w-fit font-semibold text-indigo-700 hover:underline"
                                    >
                                      {t('automation.openTask')}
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
                      <h2 className="text-base font-bold text-slate-950">{t('automation.tabTemplates')}</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        {t('automation.templatesHint')}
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
                        <span>{t('automation.newTemplate')}</span>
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
                          {editingTemplateId ? t('automation.editTemplate') : t('automation.addTemplate')}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setTemplateFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label={t('automation.closeTemplate')}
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
                          {t('automation.templateName')}
                          <input
                            type="text"
                            maxLength={120}
                            value={tplName}
                            onChange={(e) => setTplName(e.target.value)}
                            placeholder={t('automation.templateExample')}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-900"
                          />
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.defaultType')}
                          <select
                            aria-label={t('automation.defaultTypeLabel')}
                            value={tplIssueType}
                            onChange={(e) => setTplIssueType(e.target.value as TaskIssueType)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {ISSUE_TYPES.map((type) => (
                              <option key={type} value={type}>{t(ISSUE_TYPE_KEY[type])}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.defaultPriority')}
                          <select
                            aria-label={t('automation.defaultPriorityLabel')}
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
                          {t('automation.defaultPoints')}
                          <select
                            aria-label={t('automation.defaultPoints')}
                            value={tplStoryPoints}
                            onChange={(e) => setTplStoryPoints(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">{t('automation.noPreset')}</option>
                            {FIBONACCI_STORY_POINTS.map((sp) => (
                              <option key={sp} value={String(sp)}>{sp}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <label className="block text-xs font-semibold text-slate-700">
                        {t('automation.templateBody')}
                        <textarea
                          rows={4}
                          value={tplDescription}
                          onChange={(e) => setTplDescription(e.target.value)}
                          placeholder={t('automation.templateBodyExample')}
                          className="mt-1 w-full rounded-xl border border-slate-300 bg-white p-2.5 text-xs font-mono"
                        />
                      </label>

                      <label className="block text-xs font-semibold text-slate-700">
                        {t('automation.checklist')}
                        <textarea
                          rows={4}
                          value={tplChecklistText}
                          onChange={(e) => setTplChecklistText(e.target.value)}
                          placeholder={t('automation.checklistExample')}
                          className="mt-1 w-full rounded-xl border border-slate-300 bg-white p-2.5 text-xs"
                        />
                      </label>

                      <div className="flex justify-end gap-2">
                        <button
                          type="button"
                          onClick={() => setTemplateFormOpen(false)}
                          className="min-h-9 rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700"
                        >
                          {t('common.cancel')}
                        </button>
                        <button
                          type="submit"
                          disabled={busy}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                        >
                          {busy && <LoadingSpinner className="size-3.5 text-white" />}
                          <span>{editingTemplateId ? t('automation.saveTemplate') : t('automation.createTemplate')}</span>
                        </button>
                      </div>
                    </form>
                  )}

                  {templates.length === 0 && (
                    <EmptyStatePanel
                      icon={<CheckSquareIcon className="size-6" />}
                      title={t('automation.noTemplates')}
                      description={t('automation.noTemplatesHint')}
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
                                <Badge tone="brand">{t('automation.defaultTemplate')}</Badge>
                              ) : (
                                <Badge tone="neutral">{t('automation.custom')}</Badge>
                              )}
                            </div>

                            {canMutate && !tpl.builtIn && (
                              <div className="flex items-center gap-1">
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.editTemplateNamed', { name: tpl.name })}
                                  onClick={() => openEditTemplateForm(tpl)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:text-indigo-600"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.deleteTemplateNamed', { name: tpl.name })}
                                  onClick={() => void handleDeleteTemplate(tpl.id)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-100 bg-white text-slate-600 hover:bg-rose-50 dark:hover:bg-rose-950/50 hover:text-rose-600 dark:hover:text-rose-200"
                                >
                                  <TrashIcon className="size-3.5" />
                                </button>
                              </div>
                            )}
                          </div>

                          <div className="mt-2 flex flex-wrap items-center gap-2 text-xs text-slate-600">
                            <span>{t('automation.type')}{' '}<strong>{t(ISSUE_TYPE_KEY[tpl.defaultIssueType])}</strong></span>
                            <span>·</span>
                            <span>{t('automation.priority')}{' '}<strong>{PRIORITY_LABEL[tpl.defaultPriority]}</strong></span>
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
                      <h2 className="text-base font-bold text-slate-950">{t('automation.tabRecurring')}</h2>
                      <p className="mt-0.5 text-xs text-slate-500">
                        {t('automation.recurringHint')}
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
                        <span>{t('automation.newSchedule')}</span>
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
                          {editingRecurringId ? t('automation.editSchedule') : t('automation.addSchedule')}
                        </h3>
                        <button
                          type="button"
                          onClick={() => setRecurringFormOpen(false)}
                          className="rounded-lg p-1 text-slate-500 hover:bg-white hover:text-slate-900"
                          aria-label={t('automation.closeSchedule')}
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
                          {t('ai.boardDraft.taskTitlePlaceholder')}
                          <input
                            type="text"
                            maxLength={255}
                            value={recTitle}
                            onChange={(e) => setRecTitle(e.target.value)}
                            placeholder={t('automation.titleExample')}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-3 text-sm text-slate-900"
                          />
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.createColumn')}
                          <select
                            aria-label={t('automation.recurringColumn')}
                            value={recColumnId}
                            onChange={(e) => setRecColumnId(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">{t('automation.pickTargetColumn')}</option>
                            {(board?.columns ?? []).map((col) => (
                              <option key={col.id} value={col.id}>{col.name}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.cadence')}
                          <select
                            aria-label={t('automation.cadenceLabel')}
                            value={recCadence}
                            onChange={(e) => setRecCadence(e.target.value as RecurringCadence)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {(Object.keys(CADENCE_LABELS) as RecurringCadence[]).map((key) => (
                              <option key={key} value={key}>{t(CADENCE_LABELS[key])}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.intervalPrefix')}{recCadence === 'DAILY' ? t('automation.intervalDays') : recCadence === 'WEEKLY' ? t('automation.intervalWeeks') : t('automation.intervalMonths')})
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
                            {t('automation.weekday')}
                            <select
                              aria-label={t('automation.weekday')}
                              value={recDayOfWeek}
                              onChange={(e) => setRecDayOfWeek(e.target.value)}
                              className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                            >
                              {DAY_OF_WEEK_OPTIONS.map((opt) => (
                                <option key={opt.value} value={String(opt.value)}>{t(opt.label)}</option>
                              ))}
                            </select>
                          </label>
                        )}

                        {recCadence === 'MONTHLY' && (
                          <label className="block text-xs font-semibold text-slate-700">
                            {t('automation.monthDay')}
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
                          {t('automation.attachTemplate')}
                          <select
                            aria-label={t('automation.recurringTemplate')}
                            value={recTemplateId}
                            onChange={(e) => handleRecurringTemplateChange(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">{t('automation.noTemplate')}</option>
                            {templates.map((tpl) => (
                              <option key={tpl.id} value={tpl.id}>{tpl.name}</option>
                            ))}
                          </select>
                        </label>
                      </div>

                      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.priorityField')}
                          <select
                            aria-label={t('automation.recurringPriority')}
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
                          {t('automation.typeField')}
                          <select
                            aria-label={t('automation.recurringType')}
                            value={recIssueType}
                            onChange={(e) => setRecIssueType(e.target.value as TaskIssueType)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            {ISSUE_TYPES.map((type) => (
                              <option key={type} value={type}>{t(ISSUE_TYPE_KEY[type])}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.owner')}
                          <select
                            aria-label={t('automation.recurringOwner')}
                            value={recAssigneeId}
                            onChange={(e) => setRecAssigneeId(e.target.value)}
                            className="mt-1 min-h-9 w-full rounded-xl border border-slate-300 bg-white px-2.5 text-xs"
                          >
                            <option value="">{t('board.filters.unassigned')}</option>
                            {members.map((member) => (
                              <option key={member.userId} value={member.userId}>{member.fullName}</option>
                            ))}
                          </select>
                        </label>
                        <label className="block text-xs font-semibold text-slate-700">
                          {t('automation.nextRunOptional')}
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
                          <span>{t('automation.enableSchedule')}</span>
                        </label>

                        <div className="flex gap-2">
                          <button
                            type="button"
                            onClick={() => setRecurringFormOpen(false)}
                            className="min-h-9 rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700"
                          >
                            {t('common.cancel')}
                          </button>
                          <button
                            type="submit"
                            disabled={busy}
                            className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
                          >
                            {busy && <LoadingSpinner className="size-3.5 text-white" />}
                            <span>{editingRecurringId ? t('automation.saveSchedule') : t('automation.createSchedule')}</span>
                          </button>
                        </div>
                      </div>
                    </form>
                  )}

                  {recurringTasks.length === 0 ? (
                    <EmptyStatePanel
                      icon={<CalendarIcon className="size-6" />}
                      title={t('automation.noSchedules')}
                      description={t('automation.noSchedulesHint')}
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
                                  {schedule.enabled ? t('automation.running') : t('automation.paused')}
                                </Badge>
                                <Badge tone="brand">{describeCadence(schedule)}</Badge>
                              </div>
                              <div className="mt-1 flex flex-wrap items-center gap-x-3 gap-y-1 text-xs text-slate-600">
                                <span>{t('automation.colLabel')}{' '}<strong>{col?.name ?? '—'}</strong></span>
                                {tpl && <span>{t('automation.templateLabel')}{' '}<strong>{tpl.name}</strong></span>}
                                {assignee && <span>{t('automation.ownerLabel')}{' '}<strong>{assignee.fullName}</strong></span>}
                                <span>{t('automation.nextLabel')}{' '}<strong>{formatDateTime(schedule.nextRunAt, t, locale)}</strong></span>
                                <span>{t('automation.lastLabel')}{' '}<strong>{formatDateTime(schedule.lastRunAt, t, locale)}</strong></span>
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
                                  {schedule.enabled ? t('automation.paused') : t('automation.resume')}
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.editScheduleNamed', { title: schedule.title })}
                                  onClick={() => openEditRecurringForm(schedule)}
                                  className="inline-flex size-8 items-center justify-center rounded-lg border border-slate-200 bg-white text-slate-600 hover:text-indigo-600 disabled:opacity-50"
                                >
                                  <EditPencilIcon className="size-3.5" />
                                </button>
                                <button
                                  type="button"
                                  disabled={busy}
                                  aria-label={t('automation.deleteScheduleNamed', { title: schedule.title })}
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
