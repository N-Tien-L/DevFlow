// Demo-only data. This module is never imported by the application bundle.
export const user = { id: 'dev-a', fullName: 'Nguyễn Văn An', email: 'demo@example.test', avatarUrl: null };
export const boardId = '11111111-1111-4111-8111-111111111111';
export const workspaceId = '33333333-3333-4333-8333-333333333333';
const taskId = (i) => '22222222-2222-4222-8222-' + String(i).padStart(12, '0');
const workspace = { id: workspaceId, name: 'Sản phẩm số', role: 'OWNER', slug: 'san-pham-so' };
const day = (n) => new Date(Date.now() + n * 86400000).toISOString();
const date = (n) => day(n).slice(0, 10);
const page = (items) => ({
  items,
  page: 0,
  size: 100,
  totalPages: Math.ceil(items.length / 100),
  totalElements: items.length,
});
const titles = [
  'Thiết kế API thanh toán VNPay',
  'Cập nhật số dư sau hoàn tiền',
  'Kiểm tra kết nối liên ngân hàng',
  'Tối ưu truy vấn giao dịch',
  'Viết tài liệu cấu hình MCP',
  'Hiển thị PR và CI trong chi tiết công việc',
  'Sửa liên kết trong thông báo',
  'Thêm lịch và dòng thời gian',
  'Xác thực trước khi xóa tài khoản',
  'Đối soát thanh toán cuối ngày',
  'Đánh giá phiên bản thử nghiệm',
];
const channels = Object.fromEntries(
  ['ASSIGNMENT', 'COMMENT', 'MENTION', 'CI_FAILURE', 'DEADLINE_RISK'].map((key) => [
    key,
    { inApp: true, email: 'DAILY' },
  ]),
);
const zoneId = 'Asia/Ho_Chi_Minh';
const repositoryName = 'devflow/payments';
const pr = {
  id: 'pr-1',
  prNumber: 42,
  title: 'Đối soát thanh toán VNPay',
  status: 'OPEN',
  url: null,
  sourceBranch: 'feature/payments',
  updatedAt: day(-1),
  repositoryName,
};
const ci = {
  status: 'SUCCESS',
  providerConclusion: 'success',
  failedRunCount: 0,
  runId: '147',
  runAttempt: 1,
  commitSha: 'a'.repeat(40),
  repositoryName,
  url: null,
  finishedAt: day(0),
  staleForLatestCommit: false,
};
const git = {
  taskId: taskId(1),
  commitCount: 0,
  latestCommit: null,
  prCount: 1,
  openPrCount: 1,
  primaryPr: pr,
  ci,
};

export function createDemo() {
  const createdAt = day(-5),
    updatedAt = day(0),
    createdBy = user.id;
  const columns = ['Cần làm', 'Đang làm', 'Chờ duyệt', 'Hoàn thành'].map((name, i) => ({
    id: 'c-' + (i + 1),
    boardId,
    name,
    position: i,
    wipLimit: null,
    statusCategory: ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'][i],
  }));
  const board = {
    id: boardId,
    name: 'Nền tảng thanh toán',
    workspaceId,
    columns,
    archived: false,
    description: null,
    createdAt,
    updatedAt,
  };
  const label = { id: 'l-1', name: 'Thanh toán', color: '#147568', boardId };
  let sequence = 0;
  function makeTask(input, columnId) {
    const i = ++sequence;
    return {
      id: taskId(i),
      taskKey: 'T-' + String(i).padStart(3, '0'),
      boardId,
      workspaceId,
      createdAt,
      updatedAt,
      version: 0,
      position: i,
      title: input.title,
      description: input.description ?? null,
      priority: input.priority ?? 'MEDIUM',
      issueType: input.issueType ?? 'TASK',
      storyPoints: input.storyPoints ?? null,
      assigneeId: input.assigneeId ?? null,
      startDate: input.startDate ?? null,
      dueDate: input.dueDate ?? null,
      labels: [],
      blocked: false,
      blockedByCount: 0,
      blockedByTaskIds: [],
      attachmentCount: 0,
      checklistTotal: 0,
      checklistCompleted: 0,
      backlogRank: String(i).padStart(6, '0'),
      sprintId: null,
      archived: false,
      archivedAt: null,
      archivedBy: null,
      columnId,
    };
  }
  const tasks = titles.map((title, i) =>
    makeTask(
      {
        title,
        assigneeId: user.id,
        description: 'Đối chiếu dữ liệu với ngân hàng và cập nhật trạng thái thanh toán cho đơn hàng.',
        startDate: day(i - 5),
        dueDate: day(i - 2),
        storyPoints: [2, 3, 5][i % 3],
        priority: ['HIGH', 'MEDIUM', 'LOW'][i % 3],
        issueType: i % 3 === 1 ? 'BUG' : 'TASK',
      },
      columns[i < 3 ? 0 : i < 5 ? 1 : i < 7 ? 2 : 3].id,
    ),
  );
  Object.assign(tasks[0], { labels: [label], checklistTotal: 1 });
  Object.assign(tasks[10], { archived: true, archivedAt: day(-1), archivedBy: user.id });
  tasks[3].sprintId = 's-1';
  const rule = {
    id: 'r-1',
    boardId,
    name: 'Ưu tiên việc chờ duyệt',
    enabled: true,
    triggerType: 'TASK_MOVED_TO_CATEGORY',
    triggerConfig: { statusCategory: 'IN_REVIEW' },
    actionType: 'SET_PRIORITY',
    actionConfig: { priority: 'HIGH' },
    createdAt,
    updatedAt,
    createdBy,
  };
  const template = {
    id: 'tpl-1',
    boardId,
    name: 'Kiểm thử thanh toán',
    descriptionTemplate: 'Kiểm tra giao dịch mới',
    defaultIssueType: 'TASK',
    defaultPriority: 'HIGH',
    defaultStoryPoints: 3,
    checklistItems: ['Chạy kiểm thử', 'Đối chiếu kết quả'],
    builtIn: false,
    builtInKey: null,
    createdAt,
    updatedAt,
    createdBy,
  };
  const notices = tasks
    .slice(0, 3)
    .map((t, i) => ({
      id: 'n-' + i,
      eventId: 'event-' + i,
      workspaceId,
      type: 'TASK_ASSIGNED',
      title: 'Bạn được giao ' + t.taskKey,
      content: t.title,
      referenceId: t.id,
      isRead: false,
      readAt: null,
      createdAt: day(-i),
    }));
  const collections = {
    'auth/workspaces/w-1/invitations': [
      {
        id: 'invite',
        workspaceId,
        email: 'minh@example.test',
        role: 'MEMBER',
        invitedBy: user.id,
        status: 'PENDING',
        createdAt,
        expiresAt: day(3),
      },
    ],
    'boards/b-1/labels': [label],
    'boards/b-1/custom-fields': [],
    'boards/b-1/task-templates': [template],
    'boards/b-1/automation-rules': [rule],
    'boards/b-1/recurring-tasks': [
      {
        ...tasks[0],
        id: 'rec-1',
        title: 'Đối soát cuối tuần',
        templateId: template.id,
        cadence: 'WEEKLY',
        intervalValue: 1,
        dayOfWeek: 5,
        dayOfMonth: null,
        nextRunAt: day(3),
        lastRunAt: day(-4),
        enabled: true,
        createdBy,
      },
    ],
  };
  const activity = {
    id: 'a-1',
    action: 'TASK_CREATED',
    resourceType: 'TASK',
    resourceId: taskId(1),
    resourceLabel: titles[0],
    actorId: user.id,
    cause: 'MANUAL',
    changedFields: [],
    createdAt,
    sourceColumnId: null,
    destinationColumnId: 'c-1',
    destinationColumnName: columns[0].name,
    sourceColumnName: null,
    commentId: null,
    commentOperation: null,
  };
  const data = {
    'auth/me': user,
    'auth/workspaces': [workspace],
    'auth/providers': { github: { enabled: false } },
    'auth/me/sign-in-methods': { hasPassword: true, github: null },
    'auth/tokens': [],
    'auth/workspaces/w-1/members': page([
      { userId: user.id, role: 'OWNER', fullName: user.fullName, avatarUrl: null },
      { userId: 'dev-b', fullName: 'Lê Mai Anh', role: 'MEMBER', avatarUrl: null },
    ]),
    'workspaces/w-1/boards': page([board]),
    'boards/b-1': board,
    'boards/b-1/columns': columns,
    'boards/b-1/automation-rules/executions': [
      {
        id: 'e-1',
        boardId,
        ruleId: rule.id,
        ruleName: rule.name,
        triggerTaskId: taskId(6),
        status: 'SUCCEEDED',
        depth: 1,
        reason: null,
        executedAt: day(-1),
      },
    ],
    'boards/b-1/activity': page([activity]),
    'boards/b-1/filter-presets': { boardId, presets: [] },
    notifications: { content: notices, page: 0, size: 20, hasNext: false },
    'notifications/preferences': { version: 0, zoneId, digestTime: '08:00', channels },
    'notifications/digest/preview': {
      zoneId,
      localDate: date(0),
      scheduledAt: day(1),
      total: 1,
      truncated: false,
      items: [{ category: 'ASSIGNMENT', occurredAt: day(0), workspaceId, taskId: taskId(1) }],
    },
    'gitci/workspaces/w-1/repositories': {
      repositories: [
        {
          id: '44444444-4444-4444-8444-444444444444',
          workspaceId,
          boardId,
          repository: repositoryName,
          repositoryUrl: 'https://github.com/' + repositoryName,
          callbackUrl:
            'https://devflow.example.test/api/v1/gitci/webhook/github?repositoryId=44444444-4444-4444-8444-444444444444',
          status: 'VERIFIED',
          verified: true,
          previousSecretValidUntil: null,
          managedSecret: true,
          lastDeliveryAt: day(0),
          recentFailureCount: 0,
        },
      ],
    },
    'gitci/workspaces/w-1/task-summaries': { workspaceId, items: [git] },
    ['tasks/' + taskId(1) + '/checklist-items']: [
      {
        id: 'step-1',
        taskId: taskId(1),
        title: 'Kiểm thử hoàn tiền',
        completed: false,
        position: 0,
        createdBy,
        createdAt,
        updatedAt,
      },
    ],
    ['tasks/' + taskId(1) + '/comments']: page([
      {
        id: 'comment-1',
        taskId: taskId(1),
        authorId: 'dev-b',
        content: 'Mình đã cập nhật dữ liệu kiểm thử.',
        mentions: [],
        createdAt,
        updatedAt,
        editedAt: null,
        version: 0,
      },
    ]),
  };
  const muted = new Set();
  return (method, path, query, input = {}) => {
    path = path.replace('boards/' + boardId, 'boards/b-1').replace('workspaces/' + workspaceId, 'workspaces/w-1');
    const [scope, id, sub, child, extra] = path.split('/');
    const get = method === 'GET';
    if (get && Object.hasOwn(data, path)) return data[path];
    if (path === 'notifications/preferences' && method === 'PUT')
      return (data[path] = { ...input, version: data[path].version + 1 });
    if (path === 'notifications/mute') {
      const target = get ? query.targetId : input.targetId;
      if (method === 'POST') input.muted ? muted.add(target) : muted.delete(target);
      return { muted: muted.has(target), effectiveMuted: muted.has(target) };
    }
    if (path === 'notifications/unread-count') return { count: notices.filter((n) => !n.isRead).length };
    if (scope === 'notifications' && (sub === 'read' || id === 'read-all') && !get) {
      const selected = notices.filter((n) => n.id === id || id === 'read-all');
      selected.forEach((n) => Object.assign(n, { isRead: true, readAt: day(0) }));
      return sub === 'read' ? selected[0] : { updated: selected.length };
    }
    for (const [base, items] of Object.entries(collections)) {
      if (base === path) {
        if (get) return items;
        if (method === 'POST') {
          const item = {
            ...input,
            id: crypto.randomUUID(),
            boardId,
            workspaceId,
            createdBy,
            createdAt: day(0),
            updatedAt: day(0),
            expiresAt: day(7),
            status: 'PENDING',
          };
          items.push(item);
          return item;
        }
      }
      const idx = items.findIndex((item) => path === base + '/' + item.id);
      if (idx >= 0) {
        if (method === 'DELETE') return items.splice(idx, 1)[0];
        if (['PUT', 'PATCH'].includes(method)) return Object.assign(items[idx], input);
      }
    }
    for (const task of tasks) {
      const col = columns.find((c) => c.id === task.columnId);
      task.columnName = col.name;
      task.statusCategory = col.statusCategory;
    }
    const active = tasks.filter((t) => !t.archived);
    if (scope === 'columns' && sub === 'tasks' && columns.some((c) => c.id === id)) {
      if (get) return page(active.filter((t) => t.columnId === id).sort((a, b) => a.position - b.position));
      if (method === 'POST') {
        const preset = collections['boards/b-1/task-templates'].find((item) => item.id === input.templateId);
        if (child === 'from-template' && !preset) return;
        const t = makeTask(
          {
            title: preset?.name,
            description: preset?.descriptionTemplate,
            priority: preset?.defaultPriority,
            issueType: preset?.defaultIssueType,
            storyPoints: preset?.defaultStoryPoints,
            ...input,
          },
          id,
        );
        if (preset) {
          const items = preset.checklistItems.map((title, position) => ({
            id: crypto.randomUUID(),
            taskId: t.id,
            title,
            completed: false,
            position,
            createdBy,
            createdAt: day(0),
            updatedAt: day(0),
          }));
          t.checklistTotal = items.length;
          data['tasks/' + t.id + '/checklist-items'] = items;
        }
        tasks.push(t);
        return t;
      }
    }
    if (get && (path === 'tasks/me' || path === 'workspaces/w-1/tasks/search')) {
      return page(
        active
          .filter(
            (t) =>
              (path !== 'tasks/me' || t.assigneeId === user.id) &&
              (!query.status || query.status === t.statusCategory) &&
              (!query.priority || query.priority === t.priority) &&
              (t.taskKey + ' ' + t.title).toLowerCase().includes((query.q || '').toLowerCase()),
          )
          .map((t) => ({
            ...t,
            taskId: t.id,
            status: t.statusCategory,
            workspaceName: workspace.name,
            boardName: board.name,
          })),
      );
    }
    if (scope === 'tasks') {
      const t = tasks.find((t) => t.id === id);
      if (!t) return;
      if (!sub && get) return t;
      if (sub === 'checklist-items') {
        const items = (data['tasks/' + t.id + '/checklist-items'] ??= []);
        if (get) return items;
        let item = items.find((entry) => entry.id === child);
        if (method === 'POST') {
          item = {
            id: crypto.randomUUID(),
            taskId: id,
            title: input.title,
            completed: false,
            position: items.length,
            createdBy,
            createdAt: day(0),
            updatedAt: day(0),
          };
          items.push(item);
        } else if (item && method === 'PATCH') Object.assign(item, input, { updatedAt: day(0) });
        else if (item && method === 'DELETE') items.splice(items.indexOf(item), 1);
        else return;
        t.checklistTotal = items.length;
        t.checklistCompleted = items.filter((entry) => entry.completed).length;
        return item;
      }
      if (sub === 'labels' && ['PUT', 'DELETE'].includes(method)) {
        const target = collections['boards/b-1/labels'].find((item) => item.id === child);
        if (!target) return;
        t.labels = t.labels.filter((l) => l.id !== child);
        if (method === 'PUT') t.labels.push(target);
        return t;
      }
      if (!sub && method === 'DELETE') return tasks.splice(tasks.indexOf(t), 1)[0];
      if (sub === 'archive' && ['PUT', 'DELETE'].includes(method))
        return Object.assign(t, {
          archived: method === 'PUT',
          archivedAt: method === 'PUT' ? day(0) : null,
          version: t.version + 1,
        });
      if (
        (!sub && ['PUT', 'PATCH'].includes(method)) ||
        (['move', 'schedule'].includes(sub) && method === 'PATCH')
      ) {
        if (input.columnId && !columns.some((c) => c.id === input.columnId)) return;
        return Object.assign(t, input, {
          version: t.version + 1,
          updatedAt: day(0),
          archivedAt: input.archived ? day(0) : null,
        });
      }
      if (sub === 'watchers') {
        if (!get || !data[path]) {
          const watching = method === 'POST';
          data[path] = { taskId: id, watcherCount: +watching, watching, watcherIds: watching ? [user.id] : [] };
        }
        return data[path];
      }
      if (sub === 'comments' && method === 'POST') {
        const item = {
          id: crypto.randomUUID(),
          taskId: id,
          authorId: user.id,
          content: input.content,
          createdAt: day(0),
          updatedAt: day(0),
          editedAt: null,
          version: 0,
        };
        data[path] = page([item, ...(data[path]?.items ?? [])]);
        return item;
      }
      if (get)
        return {
          comments: page([]),
          activity: page([{ ...activity, resourceId: id, resourceLabel: t.title }]),
          links: { taskId: id, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] },
          attachments: {
            items: [],
            workspaceUsedBytes: 0,
            workspaceQuotaBytes: 100000000,
            maxFileBytes: 5000000,
            maxAttachmentsPerTask: 5,
          },
          'checklist-items': [],
          'custom-fields': { taskId: id, boardId, fields: [] },
        }[sub];
    }
    if (!get) return;
    if (scope === 'gitci' && child === 'tasks') {
      const linked = extra === git.taskId;
      const pullRequests = linked ? [pr] : [];
      if (path.endsWith('/activity'))
        return {
          workspaceId,
          taskId: extra,
          summary: linked ? git : null,
          totalCommits: 0,
          commits: [],
          totalPullRequests: pullRequests.length,
          pullRequests,
          totalCiRuns: +linked,
          ciRuns: linked ? [{ ...ci, startedAt: day(-1), repositoryId: null, failureId: null }] : [],
        };
      if (path.endsWith('/pull-request'))
        return { workspaceId, taskId: extra, page: 0, hasMore: false, pullRequests };
      if (path.endsWith('/checks'))
        return {
          workspaceId,
          taskId: extra,
          prId: pr.id,
          headSha: ci.commitSha,
          reviewAvailability: 'AVAILABLE',
          checksAvailability: 'AVAILABLE',
          reviewers: [{ login: 'mai', state: 'APPROVED' }],
          checks: [
            {
              id: '147',
              name: 'Build',
              status: 'COMPLETED',
              conclusion: 'SUCCESS',
              durationMillis: 48000,
              logUrl: null,
              checkUrl: null,
            },
          ],
        };
    }
    if (scope === 'boards' && id === 'b-1') {
      if (sub === 'tasks' && child === 'archived') return page(tasks.filter((t) => t.archived));
      return planning(sub, child, columns, active, query);
    }
  };
}

function planning(view, report, columns, tasks, query) {
  const generatedAt = day(0);
  const metrics = columns.map((c) => ({
    ...c,
    columnId: c.id,
    taskCount: tasks.filter((t) => t.columnId === c.id).length,
  }));
  const [todoTasks, inProgressTasks, inReviewTasks, doneTasks] = metrics.map((c) => c.taskCount);
  const totalTasks = tasks.length,
    pendingTasks = totalTasks - doneTasks;
  const overdueCount = tasks.filter(
    (t) => t.dueDate && t.dueDate < generatedAt && t.statusCategory !== 'DONE',
  ).length;
  const base = { workspaceId, boardId, generatedAt, windowDays: 30 };
  const points = (items) => items.reduce((sum, t) => sum + (t.storyPoints || 0), 0);
  const backlog = tasks.filter((t) => !t.sprintId && t.statusCategory !== 'DONE');
  const sprintTasks = tasks.filter((t) => t.sprintId);
  const sprint = {
    id: 's-1',
    boardId,
    name: 'Sprint 12',
    status: 'ACTIVE',
    goal: 'Kiểm tra thanh toán',
    startDate: date(-5),
    endDate: date(7),
    createdAt: day(-5),
    updatedAt: generatedAt,
    startedAt: day(-5),
    completedAt: null,
    createdBy: user.id,
    totalTaskCount: sprintTasks.length,
    doneTaskCount: 0,
    totalStoryPoints: points(sprintTasks),
    doneStoryPoints: 0,
    tasks: sprintTasks,
  };
  const series = Array.from({ length: 6 }, (_, i) => ({
    date: date(i - 5),
    todoCount: todoTasks + Math.max(0, doneTasks - i),
    inProgressCount: inProgressTasks,
    inReviewCount: inReviewTasks,
    doneCount: Math.min(i, doneTasks),
    createdCount: i ? 0 : totalTasks,
    completedCount: i > 0 && i <= doneTasks ? 1 : 0,
    gitAutoMovesCount: 0,
  }));
  switch (view) {
    case 'backlog':
      return { ...base, totalCount: backlog.length, totalStoryPoints: points(backlog), items: backlog };
    case 'sprints':
      return [sprint];
    case 'schedule':
      return {
        ...base,
        from: query.from || date(-15),
        to: query.to || date(15),
        unscheduledCount: tasks.filter((t) => !t.dueDate).length,
        truncated: false,
        columns: metrics.map((c) => ({ ...c, activeTaskCount: c.taskCount, wipExceeded: false })),
        tasks,
      };
    case 'progress':
      return {
        ...base,
        totalTasks,
        doneTasks,
        pendingTasks,
        todoTasks,
        inProgressTasks,
        inReviewTasks,
        overdueTasks: overdueCount,
        unassignedTasks: tasks.filter((t) => !t.assigneeId).length,
        completionRatePercent: totalTasks ? Math.round((100 * doneTasks) / totalTasks) : 0,
        columns: metrics,
        dailySeries: series,
        priorities: ['LOW', 'MEDIUM', 'HIGH'].map((priority) => {
          const items = tasks.filter((t) => t.priority === priority);
          const doneCount = items.filter((t) => t.statusCategory === 'DONE').length;
          return { priority, totalCount: items.length, doneCount, pendingCount: items.length - doneCount };
        }),
      };
    case 'reports': {
      if (report === 'cfd') return { ...base, series };
      if (report === 'burndown')
        return {
          ...base,
          sprintId: sprint.id,
          sprintName: sprint.name,
          sprintStatus: sprint.status,
          startDate: sprint.startDate,
          endDate: sprint.endDate,
          totalTasks: sprintTasks.length,
          completedTasks: 0,
          totalStoryPoints: sprint.totalStoryPoints,
          completedStoryPoints: 0,
          series: series.map((s, i) => ({
            date: s.date,
            idealRemainingPoints: sprint.totalStoryPoints * (1 - i / 12),
            actualRemainingPoints: sprint.totalStoryPoints,
            idealRemainingTasks: sprintTasks.length * (1 - i / 12),
            actualRemainingTasks: sprintTasks.length,
          })),
        };
      const pending = tasks.filter((t) => t.statusCategory !== 'DONE');
      const mine = pending.filter((t) => t.assigneeId === user.id);
      if (report === 'workload')
        return {
          ...base,
          maxTasksThreshold: 5,
          maxPointsThreshold: 13,
          overloadedMemberCount: +(mine.length > 5),
          totalActiveTasks: pending.length,
          totalActiveStoryPoints: points(pending),
          unassignedTaskCount: pendingTasks - mine.length,
          unassignedStoryPoints: points(pending) - points(mine),
          members: [
            {
              assigneeId: user.id,
              assigneeName: user.fullName,
              taskCount: mine.length,
              storyPoints: points(mine),
              overdueCount,
              overloaded: mine.length > 5,
            },
          ],
        };
      if (['cycle-time', 'lead-time'].includes(report))
        return {
          ...base,
          sprintId: null,
          completedCount: doneTasks,
          averageHours: 18,
          medianHours: 16,
          p85Hours: 22,
          histogram: [
            { label: '< 4h', minHours: 0, maxHours: 4, count: 0 },
            { label: '4h - 24h', minHours: 4, maxHours: 24, count: doneTasks },
          ],
        };
    }
  }
}
