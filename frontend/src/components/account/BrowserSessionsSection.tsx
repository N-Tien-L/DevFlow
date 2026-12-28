import { useCallback, useEffect, useRef, useState } from 'react';
import { listBrowserSessions, revokeBrowserSession, type BrowserSessionsPage } from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAccountSecurity, useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { useCountdown } from '../../hooks/useCountdown';
import { usePageLifecycle } from '../../hooks/usePageLifecycle';
import { ApiError } from '../../types/board';
import { SessionList } from './SessionList';
import { translate } from '../../i18n/translate';
import { useI18n } from '../../i18n/I18nProvider';

const EMPTY_PAGE: BrowserSessionsPage = { sessions: [], nextCursor: null };
type BrowserSession = BrowserSessionsPage['sessions'][number];

function isDatabaseBusy(reason: unknown) {
  return reason instanceof ApiError && reason.status === 503 && problemCode(reason) === AuthErrorCode.DatabaseBusy;
}

export function BrowserSessionsSection() {
  const { t } = useI18n();
  const { request, signOut } = useAuth();
  const { isCurrentBrowserSession } = useAccountSecurity();
  const [page, setPage] = useState(EMPTY_PAGE);
  const [loading, setLoading] = useState(true);
  const [revoking, setRevoking] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const active = useRef<AbortController | null>(null);
  const pendingRevocation = useRef<BrowserSession | null>(null);
  const retryCursor = useRef<string | null>(null);
  const { active: coolingDown, start: startWait } = useCountdown();

  const applyFailure = useCallback((reason: unknown, fallback: string) => {
    const code = problemCode(reason);
    if (isDatabaseBusy(reason) || code === AuthErrorCode.RateLimitExceeded) {
      startWait(retryAfterSeconds(reason) ?? 30);
    }
    setError(authErrorMessage(reason, fallback));
  }, [startWait]);

  const fetchPage = useCallback(async (cursor: string | null, abort: AbortController) => {
    active.current = abort;
    try {
      const next = await listBrowserSessions(request, cursor, abort.signal);
      if (abort.signal.aborted) return;
      setPage((previous) => {
        if (cursor === null) return next;
        const rows = new Map(previous.sessions.map((row) => [row.sessionId, row]));
        next.sessions.forEach((row) => rows.set(row.sessionId, row));
        return { sessions: [...rows.values()], nextCursor: next.nextCursor };
      });
    } catch (reason) {
      if (abort.signal.aborted) return;
      retryCursor.current = cursor;
      applyFailure(reason, translate('sessions.loadFailed'));
    } finally {
      if (!abort.signal.aborted) {
        active.current = null;
        setLoading(false);
      }
    }
  }, [applyFailure, request]);

  useEffect(() => {
    void fetchPage(null, new AbortController());
    return () => active.current?.abort();
  }, [fetchPage]);

  usePageLifecycle(() => active.current?.abort(), () => {
    if (!active.current?.signal.aborted) return;
    if (pendingRevocation.current) {
      void updateRevocation(pendingRevocation.current, false);
    } else {
      void fetchPage(null, new AbortController());
    }
  });

  function load(cursor: string | null) {
    if (active.current || coolingDown) return;
    setLoading(true);
    setError(null);
    void fetchPage(cursor, new AbortController());
  }

  function revoke(sessionId: string) {
    const row = page.sessions.find((session) => session.sessionId === sessionId);
    if (!row || active.current || coolingDown) return;
    void updateRevocation(row, true);
  }

  async function updateRevocation(row: BrowserSession, submit: boolean) {
    const { sessionId } = row;
    const abort = new AbortController();
    active.current = abort;
    pendingRevocation.current = row;
    const isSelf = () => row.current === true || isCurrentBrowserSession(sessionId);
    setRevoking(true);
    setError(null);
    retryCursor.current = null;

    try {
      let resultUncertain = !submit;
      if (submit) {
        try {
          await revokeBrowserSession(request, sessionId, abort.signal);
        } catch (reason) {
          if (abort.signal.aborted) return;
          if (problemCode(reason) === AuthErrorCode.SessionNotFound
            || (reason instanceof ApiError && reason.uncertain && !isDatabaseBusy(reason))) {
            resultUncertain = true;
          } else {
            applyFailure(reason, t('sessions.revokeFailed'));
            return;
          }
        }
      }
      if (abort.signal.aborted) return;
      if (!resultUncertain && isSelf()) {
        signOut();
        return;
      }

      if (!resultUncertain) {
        setPage((previous) => ({ ...previous, sessions: previous.sessions.filter((session) => session.sessionId !== sessionId) }));
      }
      const first = await listBrowserSessions(request, null, abort.signal);
      if (abort.signal.aborted) return;
      setPage(first);
      if (resultUncertain && isSelf()) {
        let check = first;
        const cursors = new Set<string>();
        while (!check.sessions.some((session) => session.sessionId === sessionId)) {
          if (abort.signal.aborted) return;
          if (!check.nextCursor) {
            signOut();
            return;
          }
          if (cursors.has(check.nextCursor)) break;
          cursors.add(check.nextCursor);
          check = await listBrowserSessions(request, check.nextCursor, abort.signal);
        }
      }
      if (resultUncertain && !abort.signal.aborted) {
        setError(t('sessions.revokeUnconfirmed'));
      }
    } catch (reason) {
      if (!abort.signal.aborted) applyFailure(reason, t('sessions.reloadAfterRevokeFailed'));
    } finally {
      if (!abort.signal.aborted) {
        active.current = null;
        pendingRevocation.current = null;
        setRevoking(false);
      }
    }
  }

  return (
    <SessionList
      sessions={page.sessions}
      loading={loading}
      error={error}
      hasMore={Boolean(page.nextCursor)}
      revoking={revoking || coolingDown}
      onMore={() => { if (page.nextCursor) load(page.nextCursor); }}
      onRetry={() => load(retryCursor.current)}
      onRevoke={revoke}
    />
  );
}
