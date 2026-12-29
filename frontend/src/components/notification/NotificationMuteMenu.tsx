import { useEffect, useId, useRef, useState } from 'react';
import clsx from 'clsx';
import { getNotificationMute, setNotificationMute } from '../../api/notificationApi';
import { AuthErrorCode, hasProblemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import type { NotificationMuteState, NotificationMuteTarget } from '../../types/notification';
import { BellOffIcon, ChevronDownIcon } from '../common/Icons';

interface NotificationMuteMenuProps extends NotificationMuteTarget {
  align?: 'start' | 'end';
  /** Opens the panel below the button in the page flow, for places that would clip an overlay. */
  inFlow?: boolean;
  /** Drawn as one of the board tools. */
  tool?: boolean;
}

export function NotificationMuteMenu(props: NotificationMuteMenuProps) {
  const { user, sessionGeneration } = useAuth();
  if (!user) return null;
  const key = JSON.stringify([user.id, sessionGeneration, props.workspaceId, props.scope, props.targetId]);
  return <MuteMenu key={key} {...props} />;
}

function MuteMenu({ workspaceId, scope, targetId, align = 'start', inFlow = false, tool = false }: NotificationMuteMenuProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const triggerId = useId();
  const panelId = `${triggerId}-panel`;
  const containerRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const activeRequest = useRef<{ controller: AbortController; mutating: boolean } | null>(null);
  const [open, setOpen] = useState(false);
  const [state, setState] = useState<NotificationMuteState | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<MessageKey | null>(null);
  const wait = useCountdown();
  const noun = t(scope === 'BOARD' ? 'mute.board' : 'mute.task');
  const title = t(scope === 'BOARD' ? 'mute.boardTitle' : 'mute.taskTitle');
  const inherited = state?.effectiveMuted && !state.muted && scope === 'TASK';

  useEffect(() => () => {
    activeRequest.current?.controller.abort();
    activeRequest.current = null;
  }, []);

  function close() {
    if (activeRequest.current && !activeRequest.current.mutating) {
      activeRequest.current.controller.abort();
      activeRequest.current = null;
      setBusy(false);
    }
    setOpen(false);
  }

  useEffect(() => {
    if (!open) return;
    function handlePointerDown(event: PointerEvent) {
      if (event.target instanceof Node && !containerRef.current?.contains(event.target)) close();
    }
    document.addEventListener('pointerdown', handlePointerDown);
    return () => document.removeEventListener('pointerdown', handlePointerDown);
  }, [open]);

  async function syncMute(muted?: boolean) {
    if (activeRequest.current || wait.active) return;
    const controller = new AbortController();
    const target = { workspaceId, scope, targetId };
    activeRequest.current = { controller, mutating: muted !== undefined };
    setBusy(true);
    setError(null);
    let updated = false;
    try {
      if (muted !== undefined) {
        await setNotificationMute(request, target, muted, controller.signal);
        if (controller.signal.aborted) return;
        updated = true;
      }
      const result = await getNotificationMute(request, target, controller.signal);
      if (!controller.signal.aborted) setState(result);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (updated || (reason instanceof ApiError && reason.uncertain)) {
        setState(null);
        setError('mute.uncertain');
      } else if (reason instanceof ApiError && [403, 404].includes(reason.status)) {
        setState(null);
        setError('mute.unavailable');
      } else {
        setError(muted === undefined ? 'mute.loadError' : 'mute.saveError');
      }
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        wait.start(retryAfterSeconds(reason) ?? 0);
        if (!updated) setError('mute.throttle');
      }
    } finally {
      if (activeRequest.current?.controller === controller) {
        activeRequest.current = null;
        setBusy(false);
      }
    }
  }

  return (
    <div
      ref={containerRef}
      className={inFlow ? 'flex basis-full flex-col items-start' : 'relative inline-flex'}
      onKeyDown={(event) => {
        if (!open || event.key !== 'Escape') return;
        event.preventDefault();
        event.stopPropagation();
        close();
        triggerRef.current?.focus();
      }}
    >
      <button
        ref={triggerRef}
        id={triggerId}
        type="button"
        aria-expanded={open}
        aria-controls={open ? panelId : undefined}
        onClick={() => {
          if (open) {
            close();
          } else {
            setOpen(true);
            if (!activeRequest.current) {
              setState(null);
              if (!wait.active) void syncMute();
            }
          }
        }}
        className={tool ? 'df-tool' : clsx(
          'inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1.5 text-xs font-semibold text-[var(--df-ink-secondary)] shadow-2xs transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]',
          open && 'border-[var(--df-brand)] bg-[var(--df-tint)] text-[var(--df-brand)]',
        )}
      >
        {tool && <BellOffIcon className="size-3.5" />}
        {title}
        {!tool && <ChevronDownIcon className="size-3 text-[var(--df-ink-muted)]" aria-hidden="true" />}
      </button>
      {open && (
        <div
          id={panelId}
          role="region"
          aria-labelledby={triggerId}
          className={clsx(
            'mt-1.5 space-y-3 leading-5 rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-3 text-left text-xs text-[var(--df-ink-secondary)]',
            inFlow ? 'w-full' : 'absolute top-full z-40 w-72 max-w-[calc(100vw-2rem)] shadow-xl shadow-slate-900/15',
            !inFlow && (align === 'end' ? 'right-0' : 'left-0'),
          )}
        >
          {busy && <p role="status">{t(state ? 'mute.updating' : 'mute.loading')}</p>}
          {error && <p role="alert" className="font-medium text-[var(--destructive)]">{t(error)}</p>}
          {wait.active && <p>{t('mute.wait', { count: wait.remaining })}</p>}
          {state && (
            <>
              {!busy && <p role="status">
                {inherited ? t('mute.inherited') : t(state.effectiveMuted ? 'mute.isOff' : 'mute.isOn', { noun })}
              </p>}
              {!busy && state.muted && scope === 'TASK' && <p>{t('mute.boardWins')}</p>}
              <p>{t('mute.scope')}</p>
            </>
          )}
          {(state || !busy) && (
            <button
              type="button"
              disabled={busy || wait.active}
              onClick={() => void syncMute(state ? !state.muted : undefined)}
              className="min-h-9 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 py-1.5 font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-60"
            >
              {state ? (state.muted ? t('mute.turnOn', { noun }) : inherited ? t('mute.turnOffTask') : t('mute.turnOff', { noun })) : t('mute.reload')}
            </button>
          )}
        </div>
      )}
    </div>
  );
}
