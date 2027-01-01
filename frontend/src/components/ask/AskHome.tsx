import { useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { fetchProjectHome } from '../../api/askApi';
import type { ApiRequest } from '../../api/boardApi';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import type { ProjectFilter, ProjectHome } from '../../types/ask';
import { RiskLabelBadge } from '../risk/RiskLabelBadge';
import { AskChanges } from './AskChanges';
import { BUTTON_CLASS, GitUnknown, HEADING_CLASS, useTaskHref } from './askShared';
import { readRecentQuestions } from './recentQuestions';

const LINE = '-mx-2.5 flex min-h-11 w-[calc(100%+20px)] items-center gap-2.5 rounded-[9px] px-2.5 py-[9px] text-left hover:bg-[var(--df-surface-subtle)]';

/** Each line sends its exact filter, so it never costs an AI turn. */
const LINES: { count: (home: ProjectHome) => number; label: 'overdue' | 'ci' | 'blocked' | 'unassigned'; filter: ProjectFilter }[] = [
  { count: (home) => home.overdue, label: 'overdue', filter: { due: 'OVERDUE' } },
  { count: (home) => home.ciFailing, label: 'ci', filter: { status: 'OPEN', code: 'CI_FAILED' } },
  { count: (home) => home.blocked, label: 'blocked', filter: { status: 'OPEN', blocked: 'YES' } },
  { count: (home) => home.unassigned, label: 'unassigned', filter: { assignee: 'none', status: 'OPEN' } },
];

interface Props {
  request: ApiRequest;
  workspaceId: string;
  userId: string;
  boardId?: string;
  timeZone?: string;
  onAsk: (question: string, filter?: ProjectFilter) => void;
  onNavigate?: () => void;
}

/** The first screen: what needs attention, what changed since yesterday and the last questions. */
export function AskHome({ request, workspaceId, userId, boardId, timeZone, onAsk, onNavigate }: Props) {
  const { t } = useI18n();
  const href = useTaskHref();
  const key = `${workspaceId}/${boardId ?? ''}`;
  const [loaded, setLoaded] = useState<{ key: string; home: ProjectHome | null } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const recent = readRecentQuestions(`${userId}.${workspaceId}`);

  useEffect(() => {
    const controller = new AbortController();
    setLoaded(null);
    fetchProjectHome(request, { workspaceId, boardId, timeZone }, controller.signal).then(
      (home) => { if (!controller.signal.aborted) setLoaded({ key, home }); },
      () => { if (!controller.signal.aborted) setLoaded({ key, home: null }); },
    );
    return () => controller.abort();
  }, [attempt, boardId, key, request, timeZone, workspaceId]);

  const current = loaded?.key === key ? loaded : null;
  const home = current?.home;
  const lines = home ? LINES.filter((line) => line.count(home) > 0) : [];

  return (
    <>
      {!current && <p className="text-[var(--df-ink-muted)]">{t('ask.home.loading')}</p>}
      {current && !home && (
        <div role="alert">
          <p className="mb-2">{t('ask.home.failed')}</p>
          <button type="button" className={BUTTON_CLASS} onClick={() => setAttempt((value) => value + 1)}>{t('ask.retry')}</button>
        </div>
      )}
      {home && (
        <>
          <h3 className={HEADING_CLASS}>{t('ask.home.attention')}</h3>
          <GitUnknown known={home.gitKnown} />
          {lines.length === 0 && <p>{t('ask.home.calm')}</p>}
          {lines.map((line) => {
            const count = line.count(home);
            return (
              <button
                key={line.label}
                type="button"
                className={LINE}
                onClick={() => onAsk(t(`ask.home.${line.label}Question` as MessageKey), line.filter)}
              >
                <b className="min-w-[22px] text-[17px] font-bold tabular-nums">{count}</b>
                <span className="flex-1">{t(`ask.home.${line.label}${count === 1 ? 'One' : ''}` as MessageKey)}</span>
                <span className="text-[13px] font-semibold text-[var(--df-brand)]">{t('ask.home.view')}</span>
              </button>
            );
          })}
          {home.atRisk > 0 && (
            <>
              <h3 className={HEADING_CLASS}>{t('ask.home.risk')}</h3>
              <p className="mb-1.5 text-sm">
                {t(home.atRisk === 1 ? 'ask.home.atRiskOne' : 'ask.home.atRisk', { count: home.atRisk })}
              </p>
              {home.atRiskTasks.length > 0 && (
                <ul className="mb-2.5 border-t border-[var(--df-border)]" aria-label={t('ask.home.risk')}>
                  {home.atRiskTasks.map((task) => (
                    <li key={task.id} className="border-b border-[var(--df-border)]">
                      <Link
                        to={href(task.boardId, task.id)}
                        onClick={onNavigate}
                        className="grid w-full grid-cols-[minmax(46px,auto)_1fr] gap-x-1.5 gap-y-1 rounded px-1.5 py-[9px] hover:bg-[var(--df-surface-subtle)]"
                      >
                        <span className="pt-0.5 font-mono text-xs leading-normal text-[var(--df-ink-muted)]">{task.key}</span>
                        <strong className="min-w-0 font-semibold leading-[1.4] [overflow-wrap:anywhere]">{task.title}</strong>
                        <span className="col-span-2 flex min-w-0">
                          <RiskLabelBadge
                            label={{ taskId: task.id, severity: task.severity, reasons: task.reasons }}
                            testId="ask-risk-label"
                          />
                        </span>
                      </Link>
                    </li>
                  ))}
                </ul>
              )}
            </>
          )}
          {home.changes.length > 0 && (
            <>
              <h3 className={HEADING_CLASS}>{t('ask.home.since')}</h3>
              <AskChanges items={home.changes} onNavigate={onNavigate} />
            </>
          )}
        </>
      )}
      {recent.length > 0 && (
        <>
          <h3 className={HEADING_CLASS}>{t('ask.home.recent')}</h3>
          {recent.map((question) => (
            <button key={question} type="button" className={LINE} onClick={() => onAsk(question)}>
              <span className="min-w-0 flex-1 [overflow-wrap:anywhere]">{question}</span>
            </button>
          ))}
        </>
      )}
    </>
  );
}
