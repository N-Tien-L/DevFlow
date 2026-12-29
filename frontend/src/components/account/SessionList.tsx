import { useEffect, useId, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from 'react';
import clsx from 'clsx';
import { useI18n, type I18nContextValue, type Locale } from '../../i18n/I18nProvider';
import { secondaryButtonClass } from '../auth/FormControls';
import { MonitorIcon } from '../common/Icons';
import { Panel } from '../common/Panel';
import { Badge, LoadingSpinner } from '../common/UiPrimitives';

export type SessionRow = {
  sessionId: string;
  startedAt: string;
  lastIssuedAt: string;
  deviceLabel: string | null;
  current: boolean | null;
};

export type SessionListProps = {
  sessions: readonly SessionRow[];
  loading: boolean;
  error: string | null;
  hasMore: boolean;
  revoking: boolean;
  onMore: () => void;
  onRetry: () => void;
  onRevoke: (id: string) => void;
};

const TIMESTAMP_OPTIONS: Intl.DateTimeFormatOptions = {
  day: '2-digit',
  month: '2-digit',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
};

const FOCUSABLE_SELECTOR =
  'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

function formatTimestamp(value: string, locale: Locale, t: I18nContextValue['t']): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return t('sessions.unknownTime');
  }
  return new Intl.DateTimeFormat(locale, TIMESTAMP_OPTIONS).format(date);
}

function getDeviceLabel(deviceLabel: string | null, t: I18nContextValue['t']): string {
  const normalized = deviceLabel?.trim();
  return normalized ? normalized : t('sessions.unknownDevice');
}

export function SessionList({
  sessions,
  loading,
  error,
  hasMore,
  revoking,
  onMore,
  onRetry,
  onRevoke,
}: SessionListProps) {
  const { t, locale } = useI18n();
  const [selectedSessionId, setSelectedSessionId] = useState<string | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const cancelButtonRef = useRef<HTMLButtonElement | null>(null);
  const dialogDescriptionId = useId();

  const selectedSession =
    selectedSessionId === null
      ? null
      : (sessions.find((session) => session.sessionId === selectedSessionId) ?? null);

  const openSessionId = selectedSession?.sessionId ?? null;

  useEffect(() => {
    if (openSessionId !== null) {
      cancelButtonRef.current?.focus();
    }
  }, [openSessionId]);

  // A removed session must not reopen its dialog if it reappears after a refresh.
  if (selectedSessionId !== null && selectedSession === null) {
    setSelectedSessionId(null);
  }

  const restoreTriggerFocus = () => {
    triggerRef.current?.focus();
  };

  const closeDialog = () => {
    setSelectedSessionId(null);
    restoreTriggerFocus();
  };

  const handleOpenDialog = (sessionId: string, trigger: HTMLButtonElement) => {
    triggerRef.current = trigger;
    setSelectedSessionId(sessionId);
  };

  const handleConfirmRevoke = () => {
    if (!selectedSession || revoking) {
      return;
    }

    onRevoke(selectedSession.sessionId);
    setSelectedSessionId(null);
    restoreTriggerFocus();
  };

  const handleDialogKeyDown = (event: ReactKeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closeDialog();
      return;
    }

    if (event.key !== 'Tab') {
      return;
    }

    const dialog = dialogRef.current;
    if (!dialog) {
      return;
    }

    const focusableElements = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));

    if (focusableElements.length === 0) {
      event.preventDefault();
      return;
    }

    const currentIndex = focusableElements.findIndex((element) => element === document.activeElement);

    const nextIndex = event.shiftKey
      ? currentIndex <= 0
        ? focusableElements.length - 1
        : currentIndex - 1
      : currentIndex === -1 || currentIndex === focusableElements.length - 1
        ? 0
        : currentIndex + 1;

    event.preventDefault();
    focusableElements[nextIndex]?.focus();
  };

  return (
    <Panel
      id="account-sessions-heading"
      icon={<MonitorIcon />}
      title={t('sessions.title')}
      description={t('sessions.subtitle')}
      aside={loading ? (
        <div role="status" aria-live="polite" className="inline-flex shrink-0 items-center gap-2 text-xs font-medium text-[var(--df-ink-muted)]">
          <LoadingSpinner className="size-3.5" />
          <span>{sessions.length > 0 ? t('sessions.loadingMore') : t('sessions.loading')}</span>
        </div>
      ) : null}
    >
      {error !== null ? (
        <div
          role="alert"
          className="mb-3 flex flex-col gap-3 rounded-lg border border-red-200 bg-red-50 p-3 text-red-900 sm:flex-row sm:items-center sm:justify-between dark:border-red-900/60 dark:bg-red-950/40 dark:text-red-100"
        >
          <div className="min-w-0">
            <p className="text-sm font-semibold">{t('sessions.updateFailed')}</p>
            <p className="mt-0.5 break-words text-sm">{error}</p>
          </div>
          <button
            type="button"
            onClick={onRetry}
            disabled={loading || revoking}
            className={clsx(secondaryButtonClass, 'shrink-0 self-start')}
          >
            {t('common.retry')}
          </button>
        </div>
      ) : null}

      {!loading && sessions.length === 0 && error === null ? (
        <div className="rounded-lg border border-dashed border-[var(--df-border)] p-6 text-center text-sm text-slate-600 dark:text-slate-300">
          {t('sessions.empty')}
        </div>
      ) : null}

      {sessions.length > 0 ? (
        <ul className="divide-y divide-[var(--df-border)] border-y border-[var(--df-border)]">
          {sessions.map((session) => {
            const deviceName = getDeviceLabel(session.deviceLabel, t);

            return (
              <li key={session.sessionId} className="flex flex-wrap items-center gap-3 py-3 sm:flex-nowrap">
                <span aria-hidden="true" className="grid size-8 shrink-0 place-items-center rounded-md bg-[var(--df-surface-subtle)] text-[var(--df-ink-muted)]">
                  <MonitorIcon />
                </span>
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-x-2 gap-y-1">
                    <h3 className="min-w-0 break-words text-sm font-semibold text-[var(--df-ink)]">{deviceName}</h3>
                    {session.current === true ? <Badge tone="success">{t('sessions.current')}</Badge>
                      : session.current === false ? <Badge tone="neutral">{t('sessions.other')}</Badge>
                        : <Badge tone="warning">{t('sessions.unknownCurrent')}</Badge>}
                  </div>
                  <dl className="mt-1 flex flex-wrap gap-x-4 gap-y-0.5 text-xs leading-5 text-[var(--df-ink-muted)]">
                    <div className="flex flex-wrap gap-x-1.5">
                      <dt>{t('sessions.started')}</dt>
                      <dd className="font-medium text-[var(--df-ink-secondary)]">
                        <time dateTime={session.startedAt} lang={locale}>{formatTimestamp(session.startedAt, locale, t)}</time>
                      </dd>
                    </div>
                    <div className="flex flex-wrap gap-x-1.5">
                      <dt>{t('sessions.lastIssued')}</dt>
                      <dd className="font-medium text-[var(--df-ink-secondary)]">
                        <time dateTime={session.lastIssuedAt} lang={locale}>{formatTimestamp(session.lastIssuedAt, locale, t)}</time>
                      </dd>
                    </div>
                  </dl>
                </div>
                <button
                  type="button"
                  onClick={(event) => handleOpenDialog(session.sessionId, event.currentTarget)}
                  disabled={revoking}
                  aria-label={t('sessions.revokeOn', { deviceName })}
                  className="min-h-10 shrink-0 rounded-lg px-3 text-sm font-semibold text-[var(--df-ink)] hover:not-disabled:bg-[var(--df-surface-subtle)] hover:not-disabled:text-[var(--destructive)] disabled:cursor-not-allowed disabled:opacity-60"
                >
                  {t('pat.revoke')}
                </button>
              </li>
            );
          })}
        </ul>
      ) : null}

      {hasMore ? (
        <div className="mt-3">
          <button
            type="button"
            onClick={() => {
              if (!loading) {
                onMore();
              }
            }}
            disabled={loading || revoking}
            className={secondaryButtonClass}
          >
            {t('sessions.loadMore')}
          </button>
        </div>
      ) : null}

      {selectedSession !== null ? (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/60 p-4 backdrop-blur-sm dark:bg-black/70">
          <div
            ref={dialogRef}
            role="dialog"
            aria-modal="true"
            aria-label={t('sessions.dialogLabel')}
            aria-describedby={dialogDescriptionId}
            onKeyDown={handleDialogKeyDown}
            className="max-h-[calc(100vh-2rem)] w-full max-w-md overflow-y-auto rounded-xl border p-4 border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xl dark:border-[var(--df-border)] dark:bg-[var(--df-surface)] dark:text-[var(--df-ink)]"
          >
            <h3 className="text-lg font-semibold text-[var(--df-ink)]">{t('sessions.dialogTitle')}</h3>

            <p id={dialogDescriptionId} className="mt-3 text-sm leading-6 text-slate-600 dark:text-slate-300">
              {selectedSession.current === true ? (
                <>
                  {t('sessions.dialogCurrent')}
                </>
              ) : selectedSession.current === null ? (
                <>
                  {t('sessions.dialogUnknown')}
                </>
              ) : (
                <>
                  {t('sessions.dialogDevice')}{' '}
                  <strong className="font-semibold text-[var(--df-ink)]">
                    {getDeviceLabel(selectedSession.deviceLabel, t)}
                  </strong>{' '}{t('sessions.dialogOther')}
                </>
              )}
            </p>

            <div className="mt-5 flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
              <button
                ref={cancelButtonRef}
                type="button"
                onClick={() => closeDialog()}
                className="rounded-lg border border-[var(--df-border)] bg-transparent px-4 py-2 text-sm font-medium text-[var(--df-ink)] transition-colors hover:bg-black/5 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] dark:hover:bg-white/10 dark:focus-visible:ring-blue-400"
              >
                {t('common.cancel')}
              </button>

              <button
                type="button"
                onClick={() => handleConfirmRevoke()}
                disabled={revoking}
                className="rounded-lg bg-red-600 px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-red-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-red-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] disabled:cursor-not-allowed disabled:opacity-50 dark:bg-red-500 dark:hover:bg-red-400 dark:focus-visible:ring-red-400"
              >
                {t('sessions.confirmRevoke')}
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </Panel>
  );
}
