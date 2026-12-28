import { useI18n, type Locale, type MessageKey } from '../i18n/I18nProvider';
import { useCallback, useEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from 'react';
import { useLocation } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { useChatBoardContext } from '../hooks/useChatBoardContext';
import { useChatWebSocket } from '../hooks/useChatWebSocket';
import type { ChatConnectionStatus, ChatFrame, ChatMessage } from '../types/chat';
import { translate } from '../i18n/translate';
import { dateLocale } from '../utils/translate';
import { ChatInput } from './chat/ChatInput';
import { applyFrame, chatErrorMessage, createPendingStream, isRetryable, type PendingStream } from './chat/chatStream';
import { MessageList } from './chat/MessageList';
import { RefreshIcon, SparklesIcon, XIcon } from './common/Icons';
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
  const [isOpen, setIsOpen] = useState(false);
  // Stay connected once opened, so closing the drawer does not drop an answer that is still streaming.
  const [activated, setActivated] = useState(false);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [streaming, setStreaming] = useState(false);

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
  const canSend = connected && !streaming && Boolean(board.workspaceId);

  const send = (text: string) => {
    const question = text.trim();
    if (!question || !board.workspaceId || streaming) return;
    // The suggestion and submit buttons unmount while streaming. Keep Escape and Tab inside the drawer.
    inputRef.current?.focus();
    const conversationId = newId();
    const answerId = newId();
    setMessages((previous) => [
      ...previous,
      { id: newId(), role: 'user', content: question, timestamp: timeLabel(locale) },
      { id: answerId, role: 'assistant', content: '', timestamp: timeLabel(locale), status: 'streaming' },
    ]);
    pendingRef.current = createPendingStream(conversationId, answerId, question);
    setStreaming(true);
    if (!sendMessage({ conversationId, workspaceId: board.workspaceId, message: question })) {
      fail(t('chat.notConnected'));
      return;
    }
    armTimeout();
  };

  const cancel = () => {
    const pending = pendingRef.current;
    if (!pending) return;
    cancelStream(pending.conversationId);
    finish({ status: 'cancelled' });
  };

  const resetConversation = () => {
    if (pendingRef.current) cancel();
    setMessages([]);
    inputRef.current?.focus();
  };

  const open = () => {
    setActivated(true);
    setIsOpen(true);
  };

  const close = () => {
    setIsOpen(false);
    requestAnimationFrame(() => launcherRef.current?.focus());
  };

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
    const focusable = Array.from(panelRef.current.querySelectorAll<HTMLElement>(FOCUSABLE));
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
  const disabledReason = !board.workspaceId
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
        aria-label={isOpen ? t('shell.closeAssistant') : t('shell.openAssistant')}
        className={clsx(
          'df-chat-trigger fixed bottom-4 right-4 z-40 inline-flex min-h-11 items-center justify-center gap-2 rounded-xl border shadow-md transition focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 sm:bottom-5 sm:right-5',
          'size-11 border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink)] hover:bg-[var(--df-tint)] sm:w-auto sm:px-4',
          isOpen && 'invisible',
        )}
      >
        <span className="relative inline-flex items-center justify-center">
          <SparklesIcon className="size-4 text-[var(--df-brand)]" />
          {streaming && (
            <span className="absolute -right-1 -top-1 size-2 animate-pulse rounded-full bg-amber-400 ring-2 ring-slate-900" aria-hidden="true" />
          )}
        </span>
        <span className="hidden text-xs font-semibold sm:inline">{t('shell.assistant')}</span>
      </button>

      <div
        className={clsx(
          'fixed inset-0 z-40 bg-black/30 transition-opacity duration-200',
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
        aria-describedby="devflow-chat-context"
        inert={!isOpen}
        onKeyDown={handlePanelKeyDown}
        className={clsx(
          'fixed inset-y-0 right-0 z-50 flex w-full flex-col border-l border-[var(--df-border)] bg-[var(--df-surface)] shadow-slate-950/20 transition-transform duration-200 ease-out motion-reduce:transition-none sm:inset-y-4 sm:right-4 sm:w-[min(440px,90vw)] sm:overflow-hidden sm:rounded-2xl sm:border',
          isOpen ? 'translate-x-0 shadow-2xl' : 'invisible translate-x-[calc(100%+1rem)]',
        )}
      >
        <div className="flex items-start justify-between gap-2 border-b border-[var(--df-border)] px-3 py-3 sm:px-5">
          <div className="flex min-w-0 items-start gap-2.5">
            <span className="hidden size-9 shrink-0 place-items-center rounded-xl bg-[var(--df-tint)] text-[var(--df-brand)] sm:grid">
              <SparklesIcon className="size-4" />
            </span>
            <div className="min-w-0">
              <h2 id="devflow-chat-title" className="text-base font-bold text-[var(--df-ink)]">
                {t('chat.title')}
              </h2>
              <div className="mt-0.5 flex flex-wrap items-center gap-1.5">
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
              </div>
              <p id="devflow-chat-context" className="mt-1 text-xs leading-5 text-[var(--df-ink-muted)] [overflow-wrap:anywhere]">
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
              </p>
            </div>
          </div>
          <div className="flex shrink-0 items-center gap-1">
            <button
              type="button"
              onClick={resetConversation}
              disabled={messages.length === 0}
              aria-label={t('chat.startNew')}
              title={t('chat.new')}
              className="grid size-9 place-items-center rounded-xl text-[var(--df-ink-muted)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-40"
            >
              <RefreshIcon className="size-4" />
            </button>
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

        <MessageList
          messages={messages}
          columns={board.columns}
          columnsLoading={board.loading}
          boardName={board.boardName}
          request={request}
          canSend={canSend}
          onPrompt={send}
          onRetry={send}
        />

        <ChatInput
          ref={inputRef}
          onSend={send}
          onCancel={cancel}
          streaming={streaming}
          disabled={!connected || !board.workspaceId}
          disabledReason={disabledReason}
        />
      </section>
    </>
  );
}
