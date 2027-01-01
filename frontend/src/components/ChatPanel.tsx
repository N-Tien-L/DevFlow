import { useI18n, type Locale, type MessageKey } from '../i18n/I18nProvider';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { matchPath, useLocation } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { runAssistantAction } from '../api/aiApi';
import { fetchAiFeatures } from '../api/askApi';
import { fetchTaskCiStatus } from '../api/gitciApi';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAssistantStore, type AssistantContext } from '../stores/assistantStore';
import type { AssistantAction } from '../types/ai';
import type { TaskCiState } from '../types/gitci';
import { useChatBoardContext } from '../hooks/useChatBoardContext';
import { useChatWebSocket } from '../hooks/useChatWebSocket';
import type { ActionTarget, ChatConnectionStatus, ChatFrame, ChatMessage, ProposedTask } from '../types/chat';
import { translate } from '../i18n/translate';
import { dateLocale } from '../utils/translate';
import { AskPanelBody, type AskPanelHandle } from './ask/AskPanelBody';
import { SCOPE_CLASS } from './ask/askShared';
import { ChatInput } from './chat/ChatInput';
import { actionTurn, recentTurns, withHistory } from './chat/chatHistory';
import { applyFrame, chatErrorMessage, createPendingStream, isRetryable, type PendingStream } from './chat/chatStream';
import { MessageList } from './chat/MessageList';
import { PlanTasksModal } from './planning/PlanTasksModal';
import { TaskHelpPanel } from './taskHelp/TaskHelpPanel';
import { HomeIcon, RefreshIcon, SparklesIcon, XIcon } from './common/Icons';
import { Badge, type BadgeTone } from './common/UiPrimitives';

/** No frame for this long while waiting for an answer: give up and offer a retry (LLM worst case is ~60 s). */
const ANSWER_TIMEOUT_MS = 90_000;

const STATUS_BADGE: Record<ChatConnectionStatus, { label: MessageKey; tone: BadgeTone; dot: string }> = {
  idle: { label: 'chat.status.idle', tone: 'neutral', dot: 'bg-[var(--df-ink-muted)]' },
  connecting: { label: 'chat.status.connecting', tone: 'warning', dot: 'bg-[var(--warning)] animate-pulse' },
  reconnecting: { label: 'chat.status.reconnecting', tone: 'warning', dot: 'bg-[var(--warning)] animate-pulse' },
  connected: { label: 'chat.status.connected', tone: 'success', dot: 'bg-[var(--success)]' },
  offline: { label: 'chat.status.offline', tone: 'danger', dot: 'bg-[var(--destructive)]' },
  error: { label: 'chat.status.error', tone: 'danger', dot: 'bg-[var(--destructive)]' },
};

/** From this many messages a conversation is long enough to be worth a summary. */
const LONG_CONVERSATION = 6;

/** At most three actions that fit how CI stands for the task. */
function actionsFor(state: TaskCiState, long: boolean): AssistantAction[] {
  const actions: AssistantAction[] = state === 'FAILING'
    ? ['CREATE_CHECKLIST', 'EXPLAIN_MORE', 'DRAFT_FIX']
    : state === 'FIXED' ? ['DRAFT_FIX', 'SUMMARIZE_CHANGES'] : ['CREATE_CHECKLIST', 'WHAT_BLOCKS', 'DRAFT_COMMENT'];
  return long ? [...actions.slice(0, 2), 'SUMMARIZE_TASK'] : actions;
}

/** A dialog that only lifts the panel into the top layer: no box, no backdrop of its own. */
const LAYER_CLASS = 'fixed inset-0 m-0 h-dvh max-h-none w-screen max-w-none overflow-hidden border-0 bg-transparent p-0 text-[var(--df-ink)] backdrop:bg-transparent';

const FOCUSABLE =
  'a[href], button:not([disabled]), textarea:not([disabled]), input:not([disabled]), select:not([disabled]), [tabindex]:not([tabindex="-1"])';

function newId() {
  if (typeof crypto.randomUUID === 'function') return crypto.randomUUID();
  // randomUUID needs a secure context; getRandomValues does not.
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

function timeLabel(locale: Locale) {
  return new Date().toLocaleTimeString(dateLocale(locale), { hour: '2-digit', minute: '2-digit' });
}

export default function ChatPanel() {
  const { t, locale } = useI18n();
  const { user, request, getValidAccessToken } = useAuth();
  const location = useLocation();
  const isOpen = useAssistantStore((state) => state.open);
  const context = useAssistantStore((state) => state.context);
  const { planning, planner, openPlanner, closePlanner } = useAssistantStore();
  // Stay connected once opened, so closing the drawer does not drop an answer that is still streaming.
  const [activated, setActivated] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [streaming, setStreaming] = useState(false);
  const [ci, setCi] = useState<{ taskId: string; state: TaskCiState; missing: boolean } | null>(null);
  const [layered, setLayered] = useState(false);
  const [projectAsk, setProjectAsk] = useState(false);
  const [taskHelp, setTaskHelp] = useState(false);
  /** A task is open but the question is about the project. */
  const [beyondTask, setBeyondTask] = useState(false);
  /** The project panel was opened from a task and keeps its answers while the task is asked about. */
  const [widened, setWidened] = useState(false);
  const [askStart, setAskStart] = useState<{ scope: 'board' | 'all'; question?: string }>();
  /** A greeting or a request to plan work moved from the project questions to the chat. */
  const [chatting, setChatting] = useState(false);
  const [queued, setQueued] = useState<string | null>(null);
  const askRef = useRef<AskPanelHandle>(null);
  const anchorRef = useRef<HTMLDivElement>(null);
  const [host] = useState(() => Object.assign(document.createElement('div'), { className: 'contents' }));
  const actionRef = useRef<{ id: string; controller: AbortController } | null>(null);
  const conversationTaskRef = useRef<string | null>(null);
  const handledContextRef = useRef<AssistantContext | null>(null);

  const pendingRef = useRef<PendingStream | null>(null);
  const timeoutRef = useRef<number | undefined>(undefined);
  const launcherRef = useRef<HTMLButtonElement>(null);
  const panelRef = useRef<HTMLElement>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);

  const board = useChatBoardContext(request, isOpen, location.pathname, location.search);

  const patchMessage = useCallback((id: string, patch: Partial<ChatMessage> | ((message: ChatMessage) => Partial<ChatMessage>)) => {
    setMessages((previous) =>
      previous.map((message) =>
        message.id === id ? { ...message, ...(typeof patch === 'function' ? patch(message) : patch) } : message,
      ),
    );
  }, []);

  const clearAnswerTimeout = () => {
    if (timeoutRef.current !== undefined) window.clearTimeout(timeoutRef.current);
    timeoutRef.current = undefined;
  };

  /** Ends the pending answer; frames that still arrive for it are ignored. */
  const finish = useCallback((patch: Partial<ChatMessage>) => {
    const pending = pendingRef.current;
    if (!pending) return;
    pendingRef.current = null;
    clearAnswerTimeout();
    setStreaming(false);
    patchMessage(pending.messageId, patch);
  }, [patchMessage]);

  const fail = useCallback((message: string, retryable = true) => {
    const question = pendingRef.current?.question;
    finish({ status: 'error', content: message, retryText: retryable ? question : undefined });
  }, [finish]);

  const armTimeout = useCallback(() => {
    clearAnswerTimeout();
    timeoutRef.current = window.setTimeout(
      () => fail(translate('chat.noReply')),
      ANSWER_TIMEOUT_MS,
    );
  }, [fail]);

  const handleFrame = useCallback((frame: ChatFrame) => {
    const pending = pendingRef.current;
    const update = applyFrame(pending, frame);
    if (!pending || update.kind === 'ignore') return;
    armTimeout();
    switch (update.kind) {
      case 'text':
        if (update.text) patchMessage(pending.messageId, (message) => ({ content: message.content + update.text }));
        if (update.done) finish({ status: 'done', offline: pending.offline });
        break;
      case 'proposal':
        patchMessage(pending.messageId, { content: update.content, proposals: update.proposals });
        if (update.done) finish({ status: 'done', offline: pending.offline });
        break;
      case 'cancelled':
        finish({ status: 'cancelled' });
        break;
      case 'error':
        fail(chatErrorMessage(update.code, update.message), isRetryable(update.code));
        break;
    }
  }, [armTimeout, fail, finish, patchMessage]);

  const { status, sendMessage, cancelStream, reconnect } = useChatWebSocket({
    enabled: Boolean(user) && activated,
    getValidAccessToken,
    onFrame: handleFrame,
  });

  // A dropped socket loses the answer in flight: the server does not replay it to the new session.
  useEffect(() => {
    if (status !== 'connected' && pendingRef.current) {
      fail(translate('chat.lostWhileAnswering'));
    }
  }, [status, fail]);

  useEffect(() => () => clearAnswerTimeout(), []);

  const connected = status === 'connected';
  const workspaceId = context?.workspaceId ?? board.workspaceId;
  const canSend = connected && !streaming && Boolean(workspaceId);
  /** The panel shows the project questions instead of the chat. */
  const asking = projectAsk && !chatting && (!context || beyondTask);
  const canWiden = projectAsk && taskHelp && Boolean(context);
  // With a scope row the place is there already.
  const showPlace = !asking && !canWiden;
  const onBoard = Boolean(board.boardId) && matchPath('/boards/:boardId/*', location.pathname)?.params.boardId === board.boardId;
  const boardHere = onBoard ? board.boardId ?? undefined : undefined;

  const send = (text: string) => {
    const question = text.trim();
    if (!question || !workspaceId || streaming) return;
    // The suggestion and submit buttons unmount while streaming. Keep Escape and Tab inside the drawer.
    inputRef.current?.focus();
    const conversationId = newId();
    const answerId = newId();
    setMessages((previous) => [
      ...previous,
      { id: newId(), role: 'user', content: question, timestamp: timeLabel(locale) },
      { id: answerId, role: 'assistant', content: '', timestamp: timeLabel(locale), status: 'streaming', workspaceId: workspaceId },
    ]);
    pendingRef.current = createPendingStream(conversationId, answerId, question);
    setStreaming(true);
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    // A browser that does not know its zone says so with this name, which the server would refuse.
    const timeZone = zone === 'Etc/Unknown' ? undefined : zone;
    const contextTaskId = context && !beyondTask ? context.taskId : undefined;
    const frame = { conversationId, workspaceId, message: question, timeZone, ...(contextTaskId ? { contextTaskId } : {}) };
    if (!sendMessage(withHistory(frame, recentTurns(messages, workspaceId)))) {
      fail(t('chat.notConnected'));
      return;
    }
    armTimeout();
  };

  // The connection may still be opening when a question comes from the project panel.
  useEffect(() => {
    if (queued === null || !canSend) return;
    setQueued(null);
    send(queued);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [queued, canSend]);

  useEffect(() => {
    const controller = new AbortController();
    void fetchAiFeatures(request, controller.signal).then((features) => {
      if (!controller.signal.aborted) {
        setProjectAsk(features.projectAsk);
        setTaskHelp(features.taskHelp);
        useAssistantStore.getState().setPlanning(features.planning);
      }
    });
    return () => controller.abort();
  }, [request]);

  const cancel = () => {
    const action = actionRef.current;
    if (action) {
      actionRef.current = null;
      action.controller.abort();
      setStreaming(false);
      patchMessage(action.id, { status: 'cancelled' });
      return;
    }
    const pending = pendingRef.current;
    if (!pending) return;
    cancelStream(pending.conversationId);
    finish({ status: 'cancelled' });
  };

  const goHome = () => {
    if (asking) {
      askRef.current?.goHome();
    } else {
      cancel();
      setMessages([]);
      setQueued(null);
      setChatting(false);
    }
    requestAnimationFrame(() => inputRef.current?.focus());
  };

  const resetConversation = () => {
    cancel();
    setMessages([]);
    inputRef.current?.focus();
  };

  const runAction = (action: AssistantAction, target: ActionTarget, earlier: ChatMessage[], revision?: { instruction: string; draft: string }, titleOnly = false) => {
    if (actionRef.current || pendingRef.current) return;
    inputRef.current?.focus();
    const answerId = newId();
    const controller = new AbortController();
    actionRef.current = { id: answerId, controller };
    const history = recentTurns(earlier, target.workspaceId);
    const { taskId, taskKey, workspaceId: targetWorkspaceId, projectId } = target;
    setMessages((previous) => [
      ...previous,
      { id: newId(), role: 'user', content: revision?.instruction ?? t(`assistant.action.${action}`), timestamp: timeLabel(locale) },
      {
        id: answerId, role: 'assistant', content: '', timestamp: timeLabel(locale), status: 'streaming', workspaceId: targetWorkspaceId,
        target: { taskId, taskKey, workspaceId: targetWorkspaceId, projectId },
      },
    ]);
    setStreaming(true);
    // An answer that comes after a cancel or a new context is not the current action any more.
    const settle = (patch: Partial<ChatMessage>) => {
      if (actionRef.current?.id !== answerId) return;
      actionRef.current = null;
      setStreaming(false);
      patchMessage(answerId, patch);
    };
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    const timeZone = zone === 'Etc/Unknown' ? undefined : zone;
    runAssistantAction(request, taskId, { action, language: locale, ...(timeZone ? { timeZone } : {}),
      ...(history.length ? { history } : {}),
      // A change of a draft is about more than a title.
      ...(revision ? { revision: actionTurn(revision.instruction, revision.draft) } : {}),
      ...(titleOnly || revision ? { titleOnly: true } : {}) }, controller.signal)
      .then((card) => settle({ status: 'done', content: t(`assistant.intro.${card.kind}`), card, ...(revision ? { revised: true } : {}) }))
      .catch((reason: unknown) => {
        if (problemCode(reason) === 'AI_CHECKLIST_COMPLETE') {
          settle({ status: 'done', content: t('taskHelp.checklistComplete') });
          return;
        }
        if (problemCode(reason) === 'AI_CHECKLIST_NEEDS_DETAIL') {
          settle({ status: 'done', content: t('assistant.needsDetail'), needsDetail: true });
          return;
        }
        const seconds = retryAfterSeconds(reason);
        settle({
          status: 'error',
          content: problemCode(reason) === 'AI_RATE_LIMITED' && seconds
            ? t('assistant.rateLimited', { seconds })
            : t('assistant.failed'),
          retryAction: action,
        });
      });
  };

  // A conversation belongs to one task: opening another one starts again.
  useEffect(() => {
    if (!context) {
      if (actionRef.current) cancel();
      return;
    }
    let earlier = messages;
    setBeyondTask(false);
    if (conversationTaskRef.current !== context.taskId) {
      conversationTaskRef.current = context.taskId;
      cancel();
      setMessages([]);
      earlier = [];
    }
    const action = context.initialAction;
    if (!isOpen || !action || handledContextRef.current === context) return;
    handledContextRef.current = context;
    useAssistantStore.setState({ context: { ...context, initialAction: undefined } });
    // The button was pressed after the question, so it goes before an answer that still comes.
    cancel();
    runAction(action, context, earlier);
    // Only a new context or opening the panel starts this.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [context, isOpen]);

  const taskId = context?.taskId;
  const taskWorkspaceId = context?.workspaceId;
  useEffect(() => {
    if (!isOpen || !taskId || !taskWorkspaceId) return undefined;
    const controller = new AbortController();
    setCi(null);
    fetchTaskCiStatus(request, taskWorkspaceId, taskId, controller.signal)
      .then((value) => { if (!controller.signal.aborted) setCi({ taskId, state: value.state, missing: false }); })
      .catch(() => { if (!controller.signal.aborted) setCi({ taskId, state: 'NONE', missing: true }); });
    return () => controller.abort();
  }, [isOpen, request, taskId, taskWorkspaceId]);

  const open = () => {
    // A context of another board would only mislead here.
    if (context && !location.pathname.startsWith(`/boards/${context.projectId}`)) useAssistantStore.getState().clearContext();
    useAssistantStore.setState({ open: true });
  };

  const close = () => {
    useAssistantStore.getState().close();
    requestAnimationFrame(() => launcherRef.current?.focus());
  };

  useEffect(() => {
    if (isOpen) setActivated(true);
  }, [isOpen]);

  // The button that changed the scope is gone, and without focus Escape and Tab would leave the panel.
  useEffect(() => {
    if (useAssistantStore.getState().open) inputRef.current?.focus();
  }, [asking]);

  // A modal dialog, such as the task, makes the rest of the page inert. The panel then has to be modal above it: its
  // node moves into a dialog of its own for that time, so that it is not mounted again.
  useLayoutEffect(() => {
    const anchor = anchorRef.current;
    if (!anchor) return undefined;
    if (!isOpen || !document.querySelector('dialog[open]') || !HTMLDialogElement.prototype.showModal) {
      anchor.append(host);
      return undefined;
    }
    const layer = document.createElement('dialog');
    layer.setAttribute('role', 'presentation');
    layer.className = LAYER_CLASS;
    layer.addEventListener('cancel', (event) => { event.preventDefault(); useAssistantStore.getState().close(); });
    layer.append(host);
    document.body.append(layer);
    layer.showModal();
    setLayered(true);
    return () => {
      // Closing first gives the focus back to where it was in the dialog underneath.
      layer.close();
      anchor.append(host);
      layer.remove();
      setLayered(false);
    };
  }, [host, isOpen]);

  useEffect(() => {
    if (!isOpen) return;
    const frame = requestAnimationFrame(() => {
      const input = inputRef.current;
      if (input && !input.disabled) input.focus();
      else closeButtonRef.current?.focus();
    });
    return () => cancelAnimationFrame(frame);
  }, [isOpen]);

  // Modal drawer: Escape closes it, Tab stays inside it.
  const handlePanelKeyDown = (event: ReactKeyboardEvent<HTMLElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      close();
      return;
    }
    if (event.key !== 'Tab' || !panelRef.current) return;
    const focusable = Array.from(panelRef.current.querySelectorAll<HTMLElement>(FOCUSABLE))
      .filter((element) => !element.closest('[hidden]'));
    if (focusable.length === 0) return;
    const first = focusable[0];
    const last = focusable[focusable.length - 1];
    if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    }
  };

  const badge = STATUS_BADGE[status];
  const current = context && ci?.taskId === context.taskId ? ci : null;
  const lastAction = [...messages].reverse().find((message) => message.card)?.card?.action;
  const actions = current
    ? actionsFor(current.state, !taskHelp && messages.length >= LONG_CONVERSATION).filter((action) => action !== lastAction
      // The panel has answered it already, without AI.
      && !(taskHelp && action === 'WHAT_BLOCKS'))
    : [];

  const intro = context && messages.length === 0 && (
    <>
      {/* Mounted only while open, so that every opening reads the facts of the task again. */}
      {taskHelp && isOpen && <TaskHelpPanel key={context.taskId} taskId={context.taskId} request={request} onNavigate={close} />}
      <p className="text-sm leading-6">{t('assistant.next')}</p>
    </>
  );
  // An answer to a typed question is about the task. The same question can be asked about the project.
  const lastQuestion = canWiden && messages.at(-1)?.status === 'done' && !messages.at(-1)?.target
    ? [...messages].reverse().find((message) => message.role === 'user')?.content : undefined;
  const widen = (scope: 'board' | 'all', question?: string) => {
    setChatting(false);
    setAskStart({ scope, question });
    setWidened(true);
    setBeyondTask(true);
  };
  const review = (tasks: ProposedTask[]) => {
    if (!workspaceId) return;
    openPlanner({ workspaceId, boardId: context?.projectId ?? boardHere, tasks: tasks.map((task) => ({
      title: task.title, description: task.description, checklist: task.checklist ?? [],
    })) });
  };
  const footer = context && current && !streaming && (
    <>
      {lastQuestion && (
        <p className="flex flex-wrap items-center gap-2 text-xs text-[var(--df-ink-muted)]">
          {t('taskHelp.scope.answered', { key: context.taskKey })}
          <button type="button" onClick={() => widen(onBoard ? 'board' : 'all', lastQuestion)} className="df-tool !min-h-8 !px-3 !text-xs font-semibold">
            {t('taskHelp.scope.askProject')}
          </button>
        </p>
      )}
      {current.missing && <p role="status" className="text-xs text-[var(--df-ink-muted)]">{t('assistant.noCiData')}</p>}
      <div role="group" aria-label={t('assistant.actions')} className="flex flex-wrap gap-2">
        {actions.map((action) => (
          <button
            key={action}
            type="button"
            onClick={() => runAction(action, context, messages)}
            className={clsx(
              'df-tool !min-h-9 !px-3.5 !text-sm font-semibold',
              current.state === 'FIXED' && action === 'DRAFT_FIX' && 'df-tool-primary',
            )}
          >
            {t(`assistant.action.${action}`)}
          </button>
        ))}
        {planning && (
          <button
            type="button"
            onClick={() => openPlanner({
              workspaceId: context.workspaceId, boardId: context.projectId,
              request: t('planning.fromTask', { key: context.taskKey, title: context.title }),
              taskId: context.taskId,
            })}
            className="df-tool !min-h-9 !px-3.5 !text-sm font-semibold"
          >
            {t('planning.split')}
          </button>
        )}
      </div>
    </>
  );

  const disabledReason = !workspaceId
    ? board.loading
      ? t('chat.loadingWorkspace')
      : board.failed
        ? t('chat.reopen')
        : t('chat.needWorkspace')
    : !connected
      ? t('chat.waiting')
      : undefined;

  return (
    <>
      <button
        ref={launcherRef}
        type="button"
        onClick={() => (isOpen ? close() : open())}
        aria-expanded={isOpen}
        aria-controls="devflow-ai-chat-panel"
        aria-label={projectAsk ? undefined : isOpen ? t('shell.closeAssistant') : t('shell.openAssistant')}
        className={clsx(
          'df-chat-trigger df-tool df-tool-primary shadow-md',
          isOpen && 'invisible',
        )}
      >
        {streaming && (
          <span className="absolute -right-1 -top-1 size-2 animate-pulse rounded-full bg-amber-400 ring-2 ring-slate-900" aria-hidden="true" />
        )}
        <span>{projectAsk ? t('ask.title') : t('shell.assistant')}</span>
      </button>

      <div ref={anchorRef} className="contents" />
      {createPortal(<>
      <div
        className={clsx(
          'fixed inset-0 z-40 bg-black/30 transition-opacity duration-200',
          layered && 'lg:bg-transparent',
          isOpen ? 'opacity-100' : 'pointer-events-none opacity-0',
        )}
        onClick={close}
        aria-hidden="true"
      />

      <section
        ref={panelRef}
        id="devflow-ai-chat-panel"
        role="dialog"
        aria-modal="true"
        aria-labelledby="devflow-chat-title"
        aria-describedby={showPlace ? 'devflow-chat-context' : undefined}
        inert={!isOpen}
        onKeyDown={handlePanelKeyDown}
        className={clsx(
          'fixed inset-y-0 right-0 z-50 flex w-full flex-col border-l border-[var(--df-border)] bg-[var(--df-surface)] shadow-slate-950/20 transition-transform duration-200 ease-out motion-reduce:transition-none sm:inset-y-4 sm:right-4 sm:w-[min(440px,90vw)] sm:overflow-hidden sm:rounded-2xl sm:border',
          isOpen ? 'translate-x-0 shadow-2xl' : 'invisible translate-x-[calc(100%+1rem)]',
        )}
      >
        <div className={clsx(
          'flex justify-between gap-2 border-b border-[var(--df-border)]',
          projectAsk ? 'items-center py-2.5 pl-[18px] pr-3' : 'items-start px-3 py-3 sm:px-5',
        )}>
          <div className="flex min-w-0 items-start gap-2.5">
            {!projectAsk && (
              <span className="hidden size-9 shrink-0 place-items-center rounded-xl bg-[var(--df-tint)] text-[var(--df-brand)] sm:grid">
                <SparklesIcon className="size-4" />
              </span>
            )}
            <div className="min-w-0">
              <h2 id="devflow-chat-title" className="text-base font-bold text-[var(--df-ink)]">
                {t(projectAsk ? 'ask.title' : 'chat.title')}
              </h2>
              {!asking && (!projectAsk || !connected) && <div className="mt-0.5 flex flex-wrap items-center gap-1.5">
                <Badge tone={badge.tone} className="px-2 py-0.5 text-[11px]">
                  <span className={clsx('size-1.5 rounded-full', badge.dot)} aria-hidden="true" />
                  <span role="status">{t(badge.label)}</span>
                </Badge>
                {(status === 'error' || status === 'offline') && (
                  <button
                    type="button"
                    onClick={reconnect}
                    className="inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-semibold text-indigo-700 hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                  >
                    <RefreshIcon className="size-3" />
                    <span>{t('chat.reconnect')}</span>
                  </button>
                )}
              </div>}
              {showPlace && <p id="devflow-chat-context" className="mt-1 text-xs leading-5 text-[var(--df-ink-muted)] [overflow-wrap:anywhere]">
                {board.workspaceName ? (
                  <>
                    <span>{board.workspaceName}</span>
                    {board.boardName && (
                      <>
                        {' / '}<span className="font-semibold text-[var(--df-ink-secondary)]">{board.boardName}</span>
                      </>
                    )}
                  </>
                ) : board.failed ? (
                  t('chat.workspaceFailed')
                ) : (
                  t('chat.intro')
                )}
              </p>}
            </div>
          </div>
          <div className="flex shrink-0 items-center gap-1">
            {projectAsk && (!context || taskHelp) && (
              <button
                type="button"
                onClick={goHome}
                aria-label={t('ask.home')}
                title={t('ask.home')}
                className="grid size-9 place-items-center rounded-xl text-[var(--df-ink-muted)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 pointer-coarse:size-11"
              >
                <HomeIcon className="size-4" />
              </button>
            )}
            {!asking && (!projectAsk || messages.length > 0) && <button
              type="button"
              onClick={resetConversation}
              disabled={messages.length === 0}
              aria-label={t('chat.startNew')}
              title={t('chat.new')}
              className="grid size-9 place-items-center rounded-xl text-[var(--df-ink-muted)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-40"
            >
              <RefreshIcon className="size-4" />
            </button>}
            <button
              ref={closeButtonRef}
              type="button"
              onClick={close}
              aria-label={t('chat.close')}
              className="grid size-9 place-items-center rounded-xl text-[var(--df-ink-muted)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        </div>

        {canWiden && context && !asking && (
          <div role="group" aria-label={t('ask.scopeLabel')} className="flex flex-wrap items-center gap-1 border-b border-[var(--df-border)] px-[18px] py-2 text-[13px] text-[var(--df-ink-muted)]">
            <span>{t('ask.scopeIn')}</span>
            <button type="button" aria-pressed className={clsx(SCOPE_CLASS, 'bg-[var(--df-tint)] font-bold text-[var(--df-on-tint)]')}>{context.taskKey}</button>
            {onBoard && board.boardName && (
              <button type="button" aria-pressed={false} onClick={() => widen('board')} className={clsx(SCOPE_CLASS, 'text-[var(--df-ink-secondary)]')}>{board.boardName}</button>
            )}
            <button type="button" aria-pressed={false} onClick={() => widen('all')} className={clsx(SCOPE_CLASS, 'text-[var(--df-ink-secondary)]')}>{t('ask.scopeAll')}</button>
          </div>
        )}
        {context && !asking && (
          <div className="flex items-center gap-2 px-3 pt-3 sm:px-5">
            <p className="min-w-0 flex-1 rounded-lg bg-[var(--df-surface-subtle)] px-3 py-2 text-sm text-[var(--df-ink-secondary)] wrap-anywhere">
              {t('assistant.about')}{' '}
              <strong className="text-[var(--df-ink)]">
                {current && current.state !== 'NONE'
                  ? t('assistant.aboutFailure', { key: context.taskKey })
                  : t('assistant.aboutTask', { key: context.taskKey, title: context.title })}
              </strong>
            </p>
            <button
              type="button"
              onClick={() => { useAssistantStore.getState().clearContext(); inputRef.current?.focus(); }}
              aria-label={t('assistant.removeContext')}
              title={t('assistant.removeContext')}
              className="grid size-8 shrink-0 place-items-center rounded-lg text-[var(--df-ink-muted)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:size-11"
            >
              <XIcon className="size-3.5" />
            </button>
          </div>
        )}

        {projectAsk && (!context || chatting || widened) && (workspaceId ? (
          // Stays behind the chat, so its answers are there on the way back.
          <div hidden={!asking} className={asking ? 'contents' : undefined}>
            <AskPanelBody
              key={workspaceId}
              ref={askRef}
              inputRef={asking ? inputRef : undefined}
              workspaceId={workspaceId}
              userId={user?.id ?? ''}
              board={onBoard && board.boardId && board.boardName ? { id: board.boardId, name: board.boardName } : null}
              request={request}
              task={canWiden && context ? { key: context.taskKey, onSelect: () => setBeyondTask(false) } : undefined}
              start={askStart}
              onStarted={() => setAskStart(undefined)}
              onPlan={planning ? (request) => openPlanner({ workspaceId, boardId: boardHere, ...(request ? { request } : {}) }) : undefined}
              onChat={(question) => { setChatting(true); setQueued(question); }}
              onNavigate={close}
            />
          </div>
        ) : asking && (
          <p role="status" className="flex-1 px-[18px] py-4 text-sm text-[var(--df-ink-muted)]">{disabledReason}</p>
        ))}
        {!asking && <><MessageList
          messages={messages}
          columns={board.columns}
          columnsLoading={board.loading}
          boardName={board.boardName}
          request={request}
          canSend={canSend}
          onPrompt={send}
          onRetry={send}
          intro={intro || undefined}
          footer={footer || undefined}
          onReview={planning ? review : undefined}
          onRetryAction={(action) => { if (context) runAction(action, context, messages); }}
          onUseTitle={(id) => {
            const target = messages.find((message) => message.id === id)?.target;
            if (!target) return;
            patchMessage(id, { needsDetail: false });
            runAction('CREATE_CHECKLIST', target, messages, undefined, true);
          }}
          onAddDescription={close}
          onDiscard={(id) => patchMessage(id, { card: undefined, content: t('assistant.discarded') })}
          onRevise={(id, instruction, draft) => {
            const target = messages.find((message) => message.id === id)?.target;
            if (target) runAction('CREATE_CHECKLIST', target, messages, { instruction, draft });
          }}
        />

        <ChatInput
          ref={inputRef}
          onSend={send}
          onCancel={cancel}
          streaming={streaming}
          disabled={!connected || !workspaceId}
          disabledReason={disabledReason}
          askPlaceholder={projectAsk ? t(context ? 'taskHelp.placeholder' : 'ask.placeholder') : undefined}
        /></>}
      </section>
      </>, host)}
      {planner && (
        <PlanTasksModal
          request={request}
          workspaceId={planner.workspaceId}
          boardId={planner.boardId}
          initialRequest={planner.request}
          initialTasks={planner.tasks}
          taskId={planner.taskId}
          onClose={closePlanner}
        />
      )}
    </>
  );
}
