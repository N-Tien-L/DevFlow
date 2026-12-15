import { useEffect, useId, useRef, useState } from 'react';
import clsx from 'clsx';
import { getNotificationMute, setNotificationMute } from '../../api/notificationApi';
import { AuthErrorCode, hasProblemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import type { NotificationMuteState, NotificationMuteTarget } from '../../types/notification';
import { ChevronDownIcon } from '../common/Icons';

interface NotificationMuteMenuProps extends NotificationMuteTarget {
  align?: 'start' | 'end';
}

export function NotificationMuteMenu(props: NotificationMuteMenuProps) {
  const { user, sessionGeneration } = useAuth();
  if (!user) return null;
  const key = JSON.stringify([user.id, sessionGeneration, props.workspaceId, props.scope, props.targetId]);
  return <MuteMenu key={key} {...props} />;
}

function MuteMenu({ workspaceId, scope, targetId, align = 'start' }: NotificationMuteMenuProps) {
  const { request } = useAuth();
  const triggerId = useId();
  const panelId = `${triggerId}-panel`;
  const containerRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const activeRequest = useRef<{ controller: AbortController; mutating: boolean } | null>(null);
  const [open, setOpen] = useState(false);
  const [state, setState] = useState<NotificationMuteState | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const wait = useCountdown();
  const noun = scope === 'BOARD' ? 'board' : 'task';
  const title = scope === 'BOARD' ? 'Board notifications' : 'Task notifications';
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
    setError('');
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
        setError('Could not confirm the current mute status. Reload it before making another change.');
      } else if (reason instanceof ApiError && [403, 404].includes(reason.status)) {
        setState(null);
        setError('This item is unavailable.');
      } else {
        setError(muted === undefined ? 'Could not load mute status.' : 'Could not update mute status.');
      }
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        wait.start(retryAfterSeconds(reason) ?? 0);
        if (!updated) setError('Too many notification requests.');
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
      className="relative inline-flex"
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
        className={clsx(
          'inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-slate-200/90 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 shadow-2xs transition hover:border-slate-300 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-indigo-500',
          open && 'border-indigo-300 bg-indigo-50/70 text-indigo-700',
        )}
      >
        {title}
        <ChevronDownIcon className="size-3 text-slate-500" aria-hidden="true" />
      </button>
      {open && (
        <div
          id={panelId}
          role="region"
          aria-labelledby={triggerId}
          className={clsx(
            'absolute top-full z-40 mt-1.5 w-60 max-w-[calc(100vw-2rem)] space-y-2 rounded-2xl border border-slate-200/90 bg-white p-3 text-left text-xs text-slate-700 shadow-xl shadow-slate-900/10',
            align === 'end' ? 'right-0' : 'left-0',
          )}
        >
          {busy && <p role="status">{state ? 'Updating mute status…' : 'Loading mute status…'}</p>}
          {error && <p role="alert" className="font-medium text-rose-800">{error}</p>}
          {wait.active && <p aria-hidden="true">Try again in {wait.remaining}s.</p>}
          {state && (
            <>
              {!busy && <p role="status">
                {inherited ? 'Muted by this board.' : `${scope === 'BOARD' ? 'Board' : 'Task'} notifications are ${state.effectiveMuted ? 'muted' : 'on'}.`}
              </p>}
              {!busy && state.muted && scope === 'TASK' && <p>Unmuting a task leaves any board mute in effect.</p>}
              <p>Muting pauses assignment, comment, mention, CI failure and deadline risk alerts in-app and by email.</p>
            </>
          )}
          {(state || !busy) && (
            <button
              type="button"
              disabled={busy || wait.active}
              onClick={() => void syncMute(state ? !state.muted : undefined)}
              className="min-h-9 w-full rounded-lg border border-slate-200 px-2.5 py-1.5 font-semibold text-slate-800 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-indigo-500 disabled:opacity-60"
            >
              {state ? (state.muted ? `Unmute ${noun}` : inherited ? 'Mute this task too' : `Mute ${noun}`) : 'Reload mute status'}
            </button>
          )}
        </div>
      )}
    </div>
  );
}
