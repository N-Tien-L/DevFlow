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
import { useAuth } from '../auth/AuthProvider';
import { BoardSubNav } from '../components/board/BoardSubNav';
import {
  BurndownChart,
  CfdChart,
  DurationHistogramChart,
  WorkloadChart,
} from '../components/board/ReportCharts';
import {
  AlertCircleIcon,
  ArrowRightIcon,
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

const WINDOW_OPTIONS = [7, 14, 30, 60, 90] as const;

function formatReportError(reason: unknown): string {
  if (reason instanceof ApiError) {
    const code = problemCode(reason);
    if (code === 'INVALID_WINDOW_DAYS') {
      return 'Khoảng thời gian báo cáo phải nằm trong khoảng 7 đến 90 ngày.';
    }
    if (code === 'INVALID_WORKLOAD_THRESHOLD') {
      return 'Ngưỡng quá tải phải là số nguyên dương hợp lệ.';
    }
    if (code === 'RATE_LIMIT_EXCEEDED' || reason.status === 429) {
      const wait = retryAfterSeconds(reason);
      return wait ? `Bạn tải báo cáo quá nhanh. Vui lòng thử lại sau ${wait} giây.` : 'Bạn tải báo cáo quá nhanh. Thử lại sau ít giây.';
    }
    if (reason.status === 401) return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    if (reason.status === 404) return 'Không tìm thấy board hoặc sprint yêu cầu.';
    if (reason.status === 503) return 'Hệ thống báo cáo đang tạm thời bận. Vui lòng thử lại sau ít giây.';
  }
  return 'Không tải được dữ liệu báo cáo nâng cao. Kiểm tra kết nối và thử lại.';
}

export default function BoardReportsPage() {
  const { boardId } = useParams();

  if (!boardId) {
    return (
      <main className="mx-auto max-w-5xl px-4 py-10">
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title="Chưa chọn board"
          description="Hãy mở một board trước khi xem báo cáo nâng cao."
          actions={(
            <Link
              to="/boards"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
            >
              <span>Quay về danh sách Board</span>
            </Link>
          )}
        />
      </main>
    );
  }

  return <BoardReportsPageContent key={boardId} boardId={boardId} />;
}

function BoardReportsPageContent({ boardId }: { boardId: string }) {
  const { user, ready: authReady, request, sessionGeneration } = useAuth();

  const [board, setBoard] = useState<BoardResponse | null>(null);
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
      setThresholdError('Ngưỡng tối đa công việc phải là số nguyên từ 1–500 và story points từ 1–1000.');
      return;
    }
    const parsedTasks = Number.parseInt(trimmedTasks, 10);
    const parsedPoints = Number.parseInt(trimmedPoints, 10);
    if (parsedTasks < 1 || parsedTasks > 500 || parsedPoints < 1 || parsedPoints > 1000) {
      setThresholdError('Ngưỡng tối đa công việc phải từ 1–500 và story points từ 1–1000.');
      return;
    }
    setThresholdError(null);
    thresholdsRef.current = { maxTasks: parsedTasks, maxPoints: parsedPoints };
    void loadWorkloadOnly(parsedTasks, parsedPoints);
  };

  return (
    <main className="min-h-screen bg-[#f4f6fa] text-slate-900">
      <header className="sticky top-0 z-20 border-b border-slate-200/85 bg-white/92 backdrop-blur-xl">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-3 sm:px-6">
          <div className="flex min-w-0 flex-wrap items-center gap-2.5">
            <Link
              to={`/boards/${boardId}`}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-2 text-xs font-semibold text-slate-600 transition hover:bg-slate-100 hover:text-slate-900"
            >
              <ArrowRightIcon className="size-3.5 rotate-180" />
              <span>Bảng Kanban</span>
            </Link>
            <span className="text-slate-300" aria-hidden="true">/</span>
            <h1 className="truncate font-display text-base font-extrabold tracking-tight text-slate-950 sm:text-lg">
              {board ? `${board.name} · Báo cáo nâng cao` : 'Báo cáo nâng cao'}
            </h1>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <BoardSubNav boardId={boardId} activeTab="reports" />
            <button
              type="button"
              onClick={() => void loadReports()}
              disabled={loading}
              aria-label="Làm mới báo cáo"
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
            >
              <RefreshIcon className="size-3.5" />
              <span>Làm mới</span>
            </button>
          </div>
        </div>
      </header>

      <div className="mx-auto max-w-6xl space-y-5 px-4 py-5 sm:px-6">
        {/* Filter & Threshold Controls */}
        <section
          className="rounded-2xl border border-slate-200/90 bg-white p-4 shadow-2xs"
          aria-label="Bộ lọc báo cáo"
        >
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            <label className="block text-xs font-semibold text-slate-600">
              Khoảng thời gian (Cycle / Lead / CFD)
              <select
                aria-label="Khoảng thời gian báo cáo"
                value={windowDays}
                onChange={(e) => setWindowDays(Number(e.target.value))}
                className="mt-1 min-h-9 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-2.5 text-xs font-semibold text-slate-800 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                {WINDOW_OPTIONS.map((days) => (
                  <option key={days} value={days}>
                    {days} ngày gần nhất
                  </option>
                ))}
              </select>
            </label>

            <label className="block text-xs font-semibold text-slate-600">
              Phạm vi Sprint
              <select
                aria-label="Chọn sprint cho báo cáo"
                value={selectedSprintId}
                onChange={(e) => setSelectedSprintId(e.target.value)}
                className="mt-1 min-h-9 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-2.5 text-xs font-semibold text-slate-800 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                <option value="">Toàn board (Burndown tự chọn sprint hiện tại)</option>
                {sprints.map((sprint) => (
                  <option key={sprint.id} value={sprint.id}>
                    {sprint.name} ({sprint.status === 'ACTIVE' ? 'Đang chạy' : sprint.status === 'COMPLETED' ? 'Hoàn thành' : 'Kế hoạch'})
                  </option>
                ))}
              </select>
            </label>

            <label className="block text-xs font-semibold text-slate-600">
              Ngưỡng quá tải: số việc tối đa
              <input
                type="number"
                inputMode="numeric"
                min={1}
                max={500}
                step={1}
                aria-label="Ngưỡng quá tải: số việc tối đa"
                value={maxTasksInput}
                onChange={(e) => setMaxTasksInput(e.target.value)}
                className="mt-1 min-h-9 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-2.5 text-xs font-semibold text-slate-800 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              />
            </label>

            <div className="flex items-end gap-2">
              <label className="block flex-1 text-xs font-semibold text-slate-600">
                Story points tối đa
                <input
                  type="number"
                  inputMode="numeric"
                  min={1}
                  max={1000}
                  step={1}
                  aria-label="Story points tối đa"
                  value={maxPointsInput}
                  onChange={(e) => setMaxPointsInput(e.target.value)}
                  className="mt-1 min-h-9 w-full rounded-xl border border-slate-200 bg-slate-50/70 px-2.5 text-xs font-semibold text-slate-800 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
              </label>
              <button
                type="button"
                disabled={loading || workloadLoading}
                onClick={applyThresholds}
                className="min-h-9 shrink-0 rounded-xl bg-indigo-600 px-3 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
              >
                Áp dụng
              </button>
            </div>
          </div>

          {thresholdError && (
            <p role="alert" className="mt-2 text-xs font-medium text-rose-700">
              {thresholdError}
            </p>
          )}
        </section>

        {loading && !cycleTime ? (
          <div className="flex items-center justify-center gap-2 rounded-2xl border border-slate-200 bg-white py-16 text-sm text-slate-600" role="status">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>Đang tổng hợp báo cáo tiến độ và khối lượng công việc…</span>
          </div>
        ) : error ? (
          <EmptyStatePanel
            icon={<AlertCircleIcon className="size-6" />}
            title="Không tải được báo cáo"
            description={error}
            actions={(
              <button
                type="button"
                onClick={() => void loadReports()}
                className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
              >
                <RefreshIcon className="size-4" />
                <span>Thử lại</span>
              </button>
            )}
          />
        ) : (
          <>
            {/* Burndown */}
            {burndown && (
              <section className="rounded-2xl border border-slate-200/90 bg-white p-4 shadow-2xs sm:p-5">
                <div className="mb-3">
                  <h2 className="text-sm font-bold text-slate-950 sm:text-base">
                    Sprint Burndown
                  </h2>
                  <p className="mt-0.5 text-xs text-slate-500">
                    So sánh tiến độ tiêu thụ story points và công việc thực tế với đường cháy lý tưởng.
                  </p>
                </div>
                <BurndownChart report={burndown} />
              </section>
            )}

            {/* Cycle Time & Lead Time */}
            <div className="grid gap-4 lg:grid-cols-2">
              {cycleTime && (
                <DurationHistogramChart
                  title="Cycle Time"
                  subtitle="Thời gian từ khi bắt đầu Đang làm (IN_PROGRESS) đến Hoàn thành (DONE)."
                  report={cycleTime}
                  accentColor="indigo"
                />
              )}
              {leadTime && (
                <DurationHistogramChart
                  title="Lead Time"
                  subtitle="Tổng thời gian từ lúc tạo công việc đến khi Hoàn thành (DONE)."
                  report={leadTime}
                  accentColor="emerald"
                />
              )}
            </div>

            {/* CFD */}
            {cfd && (
              <section className="rounded-2xl border border-slate-200/90 bg-white p-4 shadow-2xs sm:p-5">
                <div className="mb-3">
                  <h2 className="text-sm font-bold text-slate-950 sm:text-base">
                    Cumulative Flow Diagram (CFD)
                  </h2>
                  <p className="mt-0.5 text-xs text-slate-500">
                    Biến động số lượng công việc theo từng nhóm trạng thái mỗi ngày giúp phát hiện nút thắt cổ chai.
                  </p>
                </div>
                <CfdChart report={cfd} />
              </section>
            )}

            {/* Developer Workload */}
            {workload && (
              <section className="rounded-2xl border border-slate-200/90 bg-white p-4 shadow-2xs sm:p-5">
                <div className="mb-3">
                  <h2 className="text-sm font-bold text-slate-950 sm:text-base">
                    Phân bổ khối lượng công việc (Workload)
                  </h2>
                  <p className="mt-0.5 text-xs text-slate-500">
                    Tổng hợp công việc đang mở (chưa Hoàn thành) và story points theo từng thành viên.
                  </p>
                </div>
                <WorkloadChart report={workload} membersById={membersById} />
              </section>
            )}
          </>
        )}
      </div>
    </main>
  );
}
