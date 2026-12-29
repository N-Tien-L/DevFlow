import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import {
  getBoard,
  getBurndownReport,
  getCfdReport,
  getCycleTimeReport,
  getLeadTimeReport,
  getWorkloadReport,
  listBoardSprints,
  listWorkspaceMembers,
} from '../api/boardApi';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useBoardShell } from '../components/layout/useBoardShell';
import { useAuth } from '../auth/AuthProvider';
import {
  BurndownChart,
  CfdChart,
  DurationHistogramChart,
  WorkloadChart,
} from '../components/board/ReportCharts';
import {
  AlertCircleIcon,
  RefreshIcon,
} from '../components/common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import {
  ApiError,
  type BoardResponse,
  type BurndownReportResponse,
  type CfdReportResponse,
  type DurationReportResponse,
  type SprintResponse,
  type WorkloadReportResponse,
  type WorkspaceMember,
} from '../types/board';
import { translate } from '../i18n/translate';
import { useI18n } from '../i18n/I18nProvider';

const WINDOW_OPTIONS = [7, 14, 30, 60, 90] as const;

function formatReportError(reason: unknown): string {
  if (reason instanceof ApiError) {
    const code = problemCode(reason);
    if (code === 'INVALID_WINDOW_DAYS') {
      return translate('reports.errRange');
    }
    if (code === 'INVALID_WORKLOAD_THRESHOLD') {
      return translate('reports.errThreshold');
    }
    if (code === 'RATE_LIMIT_EXCEEDED' || reason.status === 429) {
      const wait = retryAfterSeconds(reason);
      return wait ? translate('reports.errRateWait', { wait }) : translate('reports.errRate');
    }
    if (reason.status === 401) return translate('backlog.errSession');
    if (reason.status === 404) return translate('reports.errNotFound');
    if (reason.status === 503) return translate('reports.errBusy');
  }
  return translate('reports.errLoad');
}

export default function BoardReportsPage() {
  const { t } = useI18n();
  const { boardId } = useParams();

  if (!boardId) {
    return (
      <main className="mx-auto max-w-5xl px-4 py-10">
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title={t('backlog.noBoard')}
          description={t('reports.noBoard')}
          actions={(
            <Link
              to="/boards"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
            >
              <span>{t('backlog.toBoards')}</span>
            </Link>
          )}
        />
      </main>
    );
  }

  return <BoardReportsPageContent key={boardId} boardId={boardId} />;
}

function BoardReportsPageContent({ boardId }: { boardId: string }) {
  const { t } = useI18n();
  const { user, ready: authReady, request, sessionGeneration } = useAuth();

  const [board, setBoard] = useState<BoardResponse | null>(null);
  useBoardShell(request, board);
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [sprints, setSprints] = useState<SprintResponse[]>([]);

  const [windowDays, setWindowDays] = useState<number>(30);
  const [selectedSprintId, setSelectedSprintId] = useState<string>('');
  const [maxTasksInput, setMaxTasksInput] = useState<string>('5');
  const [maxPointsInput, setMaxPointsInput] = useState<string>('13');

  const [cycleTime, setCycleTime] = useState<DurationReportResponse | null>(null);
  const [leadTime, setLeadTime] = useState<DurationReportResponse | null>(null);
  const [cfd, setCfd] = useState<CfdReportResponse | null>(null);
  const [burndown, setBurndown] = useState<BurndownReportResponse | null>(null);
  const [workload, setWorkload] = useState<WorkloadReportResponse | null>(null);

  const [loading, setLoading] = useState(true);
  const [workloadLoading, setWorkloadLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [thresholdError, setThresholdError] = useState<string | null>(null);

  const metaControllerRef = useRef<AbortController | null>(null);
  const reportControllerRef = useRef<AbortController | null>(null);
  const workloadControllerRef = useRef<AbortController | null>(null);
  const generationRef = useRef(0);
  const workloadGenerationRef = useRef(0);
  const thresholdsRef = useRef({ maxTasks: 5, maxPoints: 13 });
  const mountedRef = useRef(true);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      metaControllerRef.current?.abort();
      reportControllerRef.current?.abort();
      workloadControllerRef.current?.abort();
    };
  }, []);

  const membersById = useMemo(
    () => new Map(members.map((member) => [member.userId, member])),
    [members],
  );

  // Load board metadata, sprints, and members once per boardId
  useEffect(() => {
    if (!authReady || !user) return undefined;
    metaControllerRef.current?.abort();
    const controller = new AbortController();
    metaControllerRef.current = controller;

    void Promise.all([
      getBoard(request, boardId, controller.signal),
      listBoardSprints(request, boardId, controller.signal),
    ])
      .then(async ([boardRes, sprintsRes]) => {
        if (!mountedRef.current || controller.signal.aborted) return;
        setBoard(boardRes);
        setSprints(Array.isArray(sprintsRes) ? sprintsRes : []);
        if (boardRes.workspaceId) {
          try {
            const page = await listWorkspaceMembers(request, boardRes.workspaceId, '', 0, controller.signal);
            if (mountedRef.current && !controller.signal.aborted) {
              setMembers(Array.isArray(page?.items) ? page.items : []);
            }
          } catch {
            // Optional directory enrichment
          }
        }
      })
      .catch(() => {
        // Error surfaced cleanly by primary report fetch
      });

    return () => controller.abort();
  }, [authReady, boardId, request, sessionGeneration, user]);

  const loadReports = useCallback(async () => {
    reportControllerRef.current?.abort();
    workloadControllerRef.current?.abort();
    const controller = new AbortController();
    reportControllerRef.current = controller;
    const generation = ++generationRef.current;
    workloadGenerationRef.current += 1;

    setLoading(true);
    setWorkloadLoading(false);
    setError(null);

    const sprintParam = selectedSprintId || undefined;
    const { maxTasks, maxPoints } = thresholdsRef.current;
    try {
      const [cycleRes, leadRes, cfdRes, burnRes, workRes] = await Promise.all([
        getCycleTimeReport(request, boardId, { days: windowDays, sprintId: sprintParam }, controller.signal),
        getLeadTimeReport(request, boardId, { days: windowDays, sprintId: sprintParam }, controller.signal),
        getCfdReport(request, boardId, { days: windowDays, sprintId: sprintParam }, controller.signal),
        getBurndownReport(request, boardId, sprintParam, controller.signal),
        getWorkloadReport(
          request,
          boardId,
          { sprintId: sprintParam, maxTasks, maxPoints },
          controller.signal,
        ),
      ]);
      if (!mountedRef.current || controller.signal.aborted || generation !== generationRef.current) return;
      setCycleTime(cycleRes);
      setLeadTime(leadRes);
      setCfd(cfdRes);
      setBurndown(burnRes);
      setWorkload(workRes);
      setLoading(false);
    } catch (reason: unknown) {
      if (!mountedRef.current || controller.signal.aborted || generation !== generationRef.current) return;
      setError(formatReportError(reason));
      setLoading(false);
    }
  }, [boardId, request, selectedSprintId, windowDays]);

  const loadWorkloadOnly = useCallback(async (nextMaxTasks: number, nextMaxPoints: number) => {
    if (!authReady || !user) return;
    workloadControllerRef.current?.abort();
    const controller = new AbortController();
    workloadControllerRef.current = controller;
    const generation = ++workloadGenerationRef.current;

    setWorkloadLoading(true);
    setThresholdError(null);

    const sprintParam = selectedSprintId || undefined;
    try {
      const workRes = await getWorkloadReport(
        request,
        boardId,
        { sprintId: sprintParam, maxTasks: nextMaxTasks, maxPoints: nextMaxPoints },
        controller.signal,
      );
      if (!mountedRef.current || controller.signal.aborted || generation !== workloadGenerationRef.current) return;
      setWorkload(workRes);
      setWorkloadLoading(false);
    } catch (reason: unknown) {
      if (!mountedRef.current || controller.signal.aborted || generation !== workloadGenerationRef.current) return;
      setThresholdError(formatReportError(reason));
      setWorkloadLoading(false);
    }
  }, [authReady, boardId, request, selectedSprintId, user]);

  useEffect(() => {
    if (!authReady || !user) return undefined;
    void loadReports();
    return () => {
      reportControllerRef.current?.abort();
    };
  }, [authReady, loadReports, sessionGeneration, user]);

  const applyThresholds = () => {
    const trimmedTasks = maxTasksInput.trim();
    const trimmedPoints = maxPointsInput.trim();
    if (!/^\d+$/.test(trimmedTasks) || !/^\d+$/.test(trimmedPoints)) {
      setThresholdError(t('reports.thresholdInteger'));
      return;
    }
    const parsedTasks = Number.parseInt(trimmedTasks, 10);
    const parsedPoints = Number.parseInt(trimmedPoints, 10);
    if (parsedTasks < 1 || parsedTasks > 500 || parsedPoints < 1 || parsedPoints > 1000) {
      setThresholdError(t('reports.thresholdRange'));
      return;
    }
    setThresholdError(null);
    thresholdsRef.current = { maxTasks: parsedTasks, maxPoints: parsedPoints };
    void loadWorkloadOnly(parsedTasks, parsedPoints);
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
            {t('reports.title')}
          </h1>
          <button
            type="button"
            onClick={() => void loadReports()}
            disabled={loading}
            aria-label={t('reports.refresh')}
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-100 bg-white px-3 text-xs font-semibold text-slate-600 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:opacity-50"
          >
            <RefreshIcon className="size-3.5" />
            <span>{t('backlog.refresh')}</span>
          </button>
        </div>
      </header>

      <div className="min-w-0 space-y-5">
        {/* Filter & Threshold Controls */}
        <section
          className="rounded-xl border border-slate-100 bg-white p-4"
          aria-label={t('reports.filters')}
        >
          <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              {t('reports.period')}
              <select
                aria-label={t('reports.periodLabel')}
                value={windowDays}
                onChange={(e) => setWindowDays(Number(e.target.value))}
                className="mt-1 min-h-9 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-xs font-semibold text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                {WINDOW_OPTIONS.map((days) => (
                  <option key={days} value={days}>
                    {t('reports.lastDays', { days })}
                  </option>
                ))}
              </select>
            </label>

            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              {t('reports.sprintScope')}
              <select
                aria-label={t('reports.sprintLabel')}
                value={selectedSprintId}
                onChange={(e) => setSelectedSprintId(e.target.value)}
                className="mt-1 min-h-9 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-xs font-semibold text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                <option value="">{t('reports.wholeBoard')}</option>
                {sprints.map((sprint) => (
                  <option key={sprint.id} value={sprint.id}>
                    {sprint.name} ({sprint.status === 'ACTIVE' ? t('backlog.stateActive') : sprint.status === 'COMPLETED' ? t('reports.completed') : t('backlog.statePlanned')})
                  </option>
                ))}
              </select>
            </label>

            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              {t('reports.maxTasks')}
              <input
                type="number"
                inputMode="numeric"
                min={1}
                max={500}
                step={1}
                aria-label={t('reports.maxTasks')}
                value={maxTasksInput}
                onChange={(e) => setMaxTasksInput(e.target.value)}
                className="mt-1 min-h-9 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-xs font-semibold text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              />
            </label>

            <div className="flex items-end gap-2">
              <label className="block min-w-0 flex-1 text-xs font-semibold text-slate-600">
                {t('reports.maxPoints')}
                <input
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={1000}
                  step={1}
                  aria-label={t('reports.maxPoints')}
                  value={maxPointsInput}
                  onChange={(e) => setMaxPointsInput(e.target.value)}
                  className="mt-1 min-h-9 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-xs font-semibold text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
              </label>
              <button
                type="button"
                disabled={loading || workloadLoading}
                onClick={applyThresholds}
                className="min-h-9 shrink-0 rounded-xl bg-indigo-600 px-3 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
              >
                {t('reports.apply')}
              </button>
            </div>
          </div>

          {thresholdError && (
            <p role="alert" className="mt-2 text-xs font-medium text-rose-700 dark:text-rose-200">
              {thresholdError}
            </p>
          )}
        </section>

        {loading && !cycleTime ? (
          <div className="flex items-center justify-center gap-2 rounded-2xl border border-slate-200 bg-white py-16 text-sm text-slate-600" role="status">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>{t('reports.loading')}</span>
          </div>
        ) : error ? (
          <EmptyStatePanel
            icon={<AlertCircleIcon className="size-6" />}
            title={t('reports.loadFailedTitle')}
            description={error}
            actions={(
              <button
                type="button"
                onClick={() => void loadReports()}
                className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
              >
                <RefreshIcon className="size-4" />
                <span>{t('common.retry')}</span>
              </button>
            )}
          />
        ) : (
          <>
            {/* Cycle Time & Lead Time */}
            <div className="grid gap-4 xl:grid-cols-2">
              {cycleTime && (
                <DurationHistogramChart
                  title="Cycle Time"
                  subtitle={t('reports.cycleHint')}
                  report={cycleTime}
                  accentColor="indigo"
                />
              )}
              {leadTime && (
                <DurationHistogramChart
                  title="Lead Time"
                  subtitle={t('reports.leadHint')}
                  report={leadTime}
                  accentColor="emerald"
                />
              )}
            </div>

            {/* CFD */}
            {cfd && (
              <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                <div className="mb-3">
                  <h2 className="text-base font-bold text-[var(--df-ink)]">
                    Cumulative Flow Diagram (CFD)
                  </h2>
                  <p className="mt-0.5 text-xs text-slate-500">
                    {t('reports.cfdHint')}
                  </p>
                </div>
                <CfdChart report={cfd} />
              </section>
            )}

            {/* Developer Workload */}
            {workload && (
              <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                <div className="mb-3 flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <h2 className="text-base font-bold text-[var(--df-ink)]">
                      {t('reports.workload')}
                    </h2>
                    <p className="mt-0.5 text-xs text-slate-500">
                      {t('reports.workloadHint')}
                    </p>
                  </div>
                  <Link
                    to={`/boards/${boardId}/backlog`}
                    className="inline-flex min-h-8 items-center rounded-lg px-2 text-xs font-semibold text-indigo-700 hover:bg-indigo-50 focus-visible:outline-2 focus-visible:outline-indigo-500"
                  >
                    {t('reports.openBacklog')}
                  </Link>
                </div>
                <WorkloadChart report={workload} membersById={membersById} />
              </section>
            )}

            {/* Burndown */}
            {burndown && (
              <section className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
                <div className="mb-3">
                  <h2 className="text-base font-bold text-[var(--df-ink)]">
                    Sprint Burndown
                  </h2>
                  <p className="mt-0.5 text-xs text-slate-500">
                    {t('reports.burndownHint')}
                  </p>
                </div>
                <BurndownChart report={burndown} />
              </section>
            )}
          </>
        )}
      </div>
    </main>
  );
}
