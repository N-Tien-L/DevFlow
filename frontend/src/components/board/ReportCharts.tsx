import { useState } from 'react';
import clsx from 'clsx';
import type {
  BurndownReportResponse,
  CfdReportResponse,
  DurationReportResponse,
  WorkloadReportResponse,
  WorkspaceMember,
} from '../../types/board';
import { AlertTriangleIcon, ClockIcon, UserIcon } from '../common/Icons';
import { Avatar, Badge } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

function shortDate(isoDate: string): string {
  const parts = isoDate.split('-');
  return parts.length === 3 ? `${parts[2]}/${parts[1]}` : isoDate;
}

function formatHours(hours: number): string {
  if (!Number.isFinite(hours) || hours <= 0) return '0h';
  if (hours < 24) return `${Number(hours.toFixed(1))}h`;
  const days = hours / 24;
  return `${Number(days.toFixed(1))}d (${Number(hours.toFixed(1))}h)`;
}

function buildIntegerYTicks(maxVal: number, ratios: readonly number[] = [0, 0.25, 0.5, 0.75, 1]): { ratio: number; label: number }[] {
  const safeMax = Math.max(1, Math.ceil(maxVal));
  if (safeMax <= 4) {
    const ticks: { ratio: number; label: number }[] = [];
    for (let v = 0; v <= safeMax; v += 1) {
      ticks.push({ ratio: v / safeMax, label: v });
    }
    return ticks;
  }
  const seen = new Set<number>();
  const ticks: { ratio: number; label: number }[] = [];
  for (const ratio of ratios) {
    const label = Math.round(maxVal * ratio);
    if (!seen.has(label)) {
      seen.add(label);
      ticks.push({ ratio: Math.min(1, label / maxVal), label });
    }
  }
  return ticks;
}

/* ===========================
 * 1. Sprint Burndown Chart
 * =========================== */

export function BurndownChart({ report }: { report: BurndownReportResponse }) {
  const { t } = useI18n();
  const [unit, setUnit] = useState<'points' | 'tasks'>('points');

  if (!report.sprintId || report.series.length === 0) {
    return (
      <div className="rounded-2xl border border-dashed border-slate-300 bg-slate-50/70 px-6 py-10 text-center">
        <p className="text-sm font-semibold text-slate-700">{t('charts.noSprint')}</p>
        <p className="mt-1 text-xs text-slate-500">
          {t('charts.noSprintHint')}
        </p>
      </div>
    );
  }

  const series = report.series;
  const maxVal = Math.max(
    1,
    ...series.map((p) => {
      const ideal = unit === 'points' ? p.idealRemainingPoints : p.idealRemainingTasks;
      const actual = unit === 'points' ? (p.actualRemainingPoints ?? 0) : (p.actualRemainingTasks ?? 0);
      return Math.max(ideal, actual);
    }),
  );

  const width = 640;
  const height = 240;
  const padLeft = 42;
  const padRight = 20;
  const padTop = 18;
  const padBottom = 34;
  const plotW = width - padLeft - padRight;
  const plotH = height - padTop - padBottom;

  const xFor = (idx: number) =>
    series.length === 1 ? padLeft + plotW / 2 : padLeft + (idx / (series.length - 1)) * plotW;
  const yFor = (val: number) => padTop + plotH - (Math.max(0, val) / maxVal) * plotH;

  const idealPath = series
    .map((point, idx) => {
      const val = unit === 'points' ? point.idealRemainingPoints : point.idealRemainingTasks;
      return `${idx === 0 ? 'M' : 'L'} ${xFor(idx).toFixed(1)} ${yFor(val).toFixed(1)}`;
    })
    .join(' ');

  const actualPoints = series
    .map((point, idx) => {
      const val = unit === 'points' ? point.actualRemainingPoints : point.actualRemainingTasks;
      return val === null ? null : { idx, val, date: point.date };
    })
    .filter((entry): entry is { idx: number; val: number; date: string } => entry !== null);

  const actualPath = actualPoints
    .map((entry, i) => `${i === 0 ? 'M' : 'L'} ${xFor(entry.idx).toFixed(1)} ${yFor(entry.val).toFixed(1)}`)
    .join(' ');

  const yTicks = buildIntegerYTicks(maxVal);
  const labelEvery = Math.max(1, Math.ceil(series.length / 8));
  const singleIdealVal = series.length === 1
    ? (unit === 'points' ? series[0].idealRemainingPoints : series[0].idealRemainingTasks)
    : null;

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-sm font-bold text-slate-900">{report.sprintName}</span>
          {report.sprintStatus && (
            <Badge tone={report.sprintStatus === 'ACTIVE' ? 'success' : report.sprintStatus === 'COMPLETED' ? 'neutral' : 'brand'}>
              {report.sprintStatus === 'ACTIVE' ? t('automation.running') : report.sprintStatus === 'COMPLETED' ? t('charts.done') : t('charts.planned')}
            </Badge>
          )}
          <span className="tabular-nums text-xs text-slate-500">
            {t('charts.progress', { completedStoryPoints: report.completedStoryPoints, totalStoryPoints: report.totalStoryPoints, completedTasks: report.completedTasks, totalTasks: report.totalTasks })}
          </span>
        </div>

        <div className="inline-flex rounded-lg border border-slate-200 bg-slate-50 p-0.5 text-xs font-semibold">
          <button
            type="button"
            aria-pressed={unit === 'points'}
            onClick={() => setUnit('points')}
            className={clsx(
              'rounded-md px-2.5 py-1 transition',
              unit === 'points' ? 'bg-white text-indigo-700 shadow-2xs' : 'text-slate-600 hover:text-slate-900',
            )}
          >
            Story Points
          </button>
          <button
            type="button"
            aria-pressed={unit === 'tasks'}
            onClick={() => setUnit('tasks')}
            className={clsx(
              'rounded-md px-2.5 py-1 transition',
              unit === 'tasks' ? 'bg-white text-indigo-700 shadow-2xs' : 'text-slate-600 hover:text-slate-900',
            )}
          >
            {t('charts.taskCount')}
          </button>
        </div>
      </div>

      <div
        className="overflow-x-auto rounded-xl border border-slate-200 bg-slate-50 p-3 focus-visible:outline-2 focus-visible:outline-indigo-500"
        role="region"
        aria-label={t('charts.burndown')}
        tabIndex={0}
      >
        <svg
          role="img"
          aria-label={t('charts.burndownFor', { name: report.sprintName, unit: unit === 'points' ? 'story points' : t('charts.unitTasks') })}
          viewBox={`0 0 ${width} ${height}`}
          className="h-56 w-full min-w-[440px]"
        >
          {yTicks.map(({ ratio, label }) => {
            const y = padTop + plotH * (1 - ratio);
            return (
              <g key={label}>
                <line
                  x1={padLeft}
                  y1={y}
                  x2={width - padRight}
                  y2={y}
                  stroke="var(--df-border)"
                  strokeDasharray={label === 0 ? undefined : '3 3'}
                />
                <text x={padLeft - 8} y={y + 3.5} textAnchor="end" fontSize="10" fill="var(--df-ink-muted)">
                  {label}
                </text>
              </g>
            );
          })}

          {/* Ideal burn line */}
          {series.length === 1 && singleIdealVal !== null ? (
            <g>
              <title>
                {t('charts.idealPoint', { date: series[0].date, value: singleIdealVal, unit: unit === 'points' ? 'pts' : t('charts.unitTask') })}
              </title>
              <circle
                cx={xFor(0)}
                cy={yFor(singleIdealVal)}
                r="4.5"
                fill="var(--df-surface, white)"
                stroke="var(--df-ink-muted)"
                strokeWidth="2"
                data-testid="burndown-single-ideal-dot"
              />
            </g>
          ) : (
            <path d={idealPath} fill="none" stroke="var(--df-ink-muted)" strokeWidth="2" strokeDasharray="5 4" />
          )}

          {/* Actual remaining line */}
          {actualPath && (
            <path d={actualPath} fill="none" stroke="var(--chart-1)" strokeWidth="2.5" strokeLinejoin="round" strokeLinecap="round" />
          )}

          {actualPoints.map((entry) => (
            <g key={entry.date}>
              <title>
                {t('charts.actualPoint', { date: entry.date, value: entry.val ?? '', unit: unit === 'points' ? 'pts' : t('charts.unitTask') })}
              </title>
              <circle
                cx={xFor(entry.idx)}
                cy={yFor(entry.val)}
                r="4"
                fill="var(--chart-1)"
                stroke="var(--df-surface, white)"
                strokeWidth="1.5"
              />
            </g>
          ))}

          {series.map((point, idx) => {
            const show = idx % labelEvery === 0 || idx === series.length - 1;
            if (!show) return null;
            return (
              <text
                key={point.date}
                x={xFor(idx)}
                y={height - 10}
                textAnchor="middle"
                fontSize="10"
                fill="var(--df-ink-muted)"
              >
                {shortDate(point.date)}
              </text>
            );
          })}
        </svg>

        <div className="mt-2 flex flex-wrap items-center gap-4 text-[11px] font-medium text-[var(--df-ink-muted)]">
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-0.5 w-4 border-t-2 border-dashed border-[var(--df-ink-muted)]" aria-hidden="true" />
            <span>{t('charts.ideal')}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="inline-block h-0.5 w-4" style={{ backgroundColor: 'var(--chart-1)' }} aria-hidden="true" />
            <span>{t('charts.actual')}</span>
          </span>
        </div>
      </div>
    </div>
  );
}

/* ===========================
 * 2. Cumulative Flow Diagram (CFD)
 * =========================== */

export function CfdChart({ report }: { report: CfdReportResponse }) {
  const { t } = useI18n();
  const series = report.series;
  if (series.length === 0) {
    return (
      <div className="rounded-2xl border border-dashed border-slate-300 bg-slate-50/70 px-6 py-10 text-center text-sm text-slate-500">
        {t('charts.noCfd')}
      </div>
    );
  }

  const maxTotal = Math.max(
    1,
    ...series.map((p) => p.doneCount + p.inReviewCount + p.inProgressCount + p.todoCount),
  );

  const width = 640;
  const height = 230;
  const padLeft = 38;
  const padRight = 18;
  const padTop = 16;
  const padBottom = 32;
  const plotW = width - padLeft - padRight;
  const plotH = height - padTop - padBottom;
  const baseY = padTop + plotH;

  const xFor = (idx: number) =>
    series.length === 1 ? padLeft + plotW / 2 : padLeft + (idx / (series.length - 1)) * plotW;
  const yFor = (val: number) => baseY - (Math.max(0, val) / maxTotal) * plotH;

  // Stack bottom -> top: DONE (chart-5), IN_REVIEW (chart-4), IN_PROGRESS (chart-2), TODO (chart-3)
  const layers = [
    {
      key: 'DONE',
      label: t('charts.statusDone'),
      fill: 'var(--chart-5)',
      fillOpacity: 0.78,
      upper: (p: (typeof series)[number]) => p.doneCount,
      lower: () => 0,
    },
    {
      key: 'IN_REVIEW',
      label: t('charts.statusReview'),
      fill: 'var(--chart-4)',
      fillOpacity: 0.72,
      upper: (p: (typeof series)[number]) => p.doneCount + p.inReviewCount,
      lower: (p: (typeof series)[number]) => p.doneCount,
    },
    {
      key: 'IN_PROGRESS',
      label: t('charts.statusDoing'),
      fill: 'var(--chart-2)',
      fillOpacity: 0.72,
      upper: (p: (typeof series)[number]) => p.doneCount + p.inReviewCount + p.inProgressCount,
      lower: (p: (typeof series)[number]) => p.doneCount + p.inReviewCount,
    },
    {
      key: 'TODO',
      label: t('charts.statusTodo'),
      fill: 'var(--chart-3)',
      fillOpacity: 0.65,
      upper: (p: (typeof series)[number]) => p.doneCount + p.inReviewCount + p.inProgressCount + p.todoCount,
      lower: (p: (typeof series)[number]) => p.doneCount + p.inReviewCount + p.inProgressCount,
    },
  ];

  const areaPath = (
    upperFn: (p: (typeof series)[number]) => number,
    lowerFn: (p: (typeof series)[number]) => number,
  ) => {
    const topEdge = series.map((p, i) => `${i === 0 ? 'M' : 'L'} ${xFor(i).toFixed(1)} ${yFor(upperFn(p)).toFixed(1)}`);
    const bottomEdge = [...series]
      .reverse()
      .map((p, revIdx) => {
        const i = series.length - 1 - revIdx;
        return `L ${xFor(i).toFixed(1)} ${yFor(lowerFn(p)).toFixed(1)}`;
      });
    return `${topEdge.join(' ')} ${bottomEdge.join(' ')} Z`;
  };

  const latest = series[series.length - 1];
  const labelEvery = Math.max(1, Math.ceil(series.length / 8));
  const cfdYTicks = buildIntegerYTicks(maxTotal, [0, 0.5, 1]);

  return (
    <div className="space-y-3">
      <div
        className="overflow-x-auto rounded-xl border border-slate-200 bg-slate-50 p-3 focus-visible:outline-2 focus-visible:outline-indigo-500"
        role="region"
        aria-label={t('charts.cfd')}
        tabIndex={0}
      >
        <svg
          role="img"
          aria-label={t('charts.cfdWindow', { windowDays: report.windowDays })}
          viewBox={`0 0 ${width} ${height}`}
          className="h-52 w-full min-w-[440px]"
        >
          {cfdYTicks.map(({ ratio, label }) => {
            const y = baseY - plotH * ratio;
            return (
              <g key={label}>
                <line
                  x1={padLeft}
                  y1={y}
                  x2={width - padRight}
                  y2={y}
                  stroke="var(--df-border)"
                  strokeDasharray={label === 0 ? undefined : '3 3'}
                />
                <text x={padLeft - 6} y={y + 3.5} textAnchor="end" fontSize="10" fill="var(--df-ink-muted)">
                  {label}
                </text>
              </g>
            );
          })}

          {layers.map((layer) => (
            <path
              key={layer.key}
              d={areaPath(layer.upper, layer.lower)}
              fill={layer.fill}
              fillOpacity={layer.fillOpacity}
            />
          ))}

          {series.map((point, idx) => {
            const show = idx % labelEvery === 0 || idx === series.length - 1;
            const total = point.todoCount + point.inProgressCount + point.inReviewCount + point.doneCount;
            return (
              <g key={point.date}>
                <rect
                  x={xFor(idx) - 8}
                  y={padTop}
                  width="16"
                  height={plotH}
                  fill="transparent"
                >
                  <title>
                    {t('charts.cfdPoint', { date: point.date, todoCount: point.todoCount, inProgressCount: point.inProgressCount, inReviewCount: point.inReviewCount, doneCount: point.doneCount, total })}
                  </title>
                </rect>
                {show && (
                  <text x={xFor(idx)} y={height - 8} textAnchor="middle" fontSize="10" fill="var(--df-ink-muted)">
                    {shortDate(point.date)}
                  </text>
                )}
              </g>
            );
          })}
        </svg>

        <div className="mt-2 flex flex-wrap items-center gap-4 text-[11px] font-medium text-[var(--df-ink-muted)]">
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs" style={{ backgroundColor: 'var(--chart-3)' }} aria-hidden="true" />
            <span>{t('charts.todoN', { todoCount: latest.todoCount })}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs" style={{ backgroundColor: 'var(--chart-2)' }} aria-hidden="true" />
            <span>{t('charts.doingN', { inProgressCount: latest.inProgressCount })}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs" style={{ backgroundColor: 'var(--chart-4)' }} aria-hidden="true" />
            <span>{t('charts.reviewN', { inReviewCount: latest.inReviewCount })}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs" style={{ backgroundColor: 'var(--chart-5)' }} aria-hidden="true" />
            <span>{t('charts.doneN', { doneCount: latest.doneCount })}</span>
          </span>
        </div>
      </div>
    </div>
  );
}

/* ===========================
 * 3. Cycle Time & Lead Time Histogram
 * =========================== */

export function DurationHistogramChart({
  title,
  subtitle,
  report,
  accentColor,
}: {
  title: string;
  subtitle: string;
  report: DurationReportResponse;
  accentColor: 'indigo' | 'emerald';
}) {
  const { t } = useI18n();
  const buckets = report.histogram;
  const maxCount = Math.max(1, ...buckets.map((b) => b.count));
  const width = 420;
  const height = 164;
  const padLeft = 28;
  const padRight = 14;
  const padTop = 18;
  const padBottom = 30;
  const plotW = width - padLeft - padRight;
  const plotH = height - padTop - padBottom;
  const slotW = buckets.length > 0 ? plotW / buckets.length : plotW;
  const barW = Math.min(44, slotW * 0.58);
  const barFill = accentColor === 'emerald' ? 'var(--chart-2)' : 'var(--chart-1)';

  return (
    <section className="min-w-0 rounded-xl border border-slate-100 bg-white p-4 sm:p-5">
      <div className="mb-3 flex flex-wrap items-start justify-between gap-2">
        <div>
          <h2 className="font-display text-base font-extrabold tracking-tight text-slate-950">{title}</h2>
          <p className="mt-0.5 text-xs text-slate-500">{subtitle}</p>
        </div>
        <Badge tone={accentColor === 'emerald' ? 'success' : 'brand'}>
          <ClockIcon className="size-3" />
          <span className="tabular-nums">{t('charts.completedCards', { completedCount: report.completedCount })}</span>
        </Badge>
      </div>

      {/* KPI summary cards */}
      <div className="mb-4 grid grid-cols-3 gap-2">
        <div className="rounded-xl border border-slate-100 bg-slate-50 px-2 py-2 sm:px-3">
          <p className="text-[11px] font-medium text-slate-500">{t('charts.average')}</p>
          <p className="tabular-nums mt-0.5 text-sm font-extrabold text-slate-950" data-testid={`${title}-avg`}>
            {formatHours(report.averageHours)}
          </p>
        </div>
        <div className="rounded-xl border border-slate-100 bg-slate-50 px-2 py-2 sm:px-3">
          <p className="text-[11px] font-medium text-slate-500">{t('charts.median')}</p>
          <p className="tabular-nums mt-0.5 text-sm font-extrabold text-slate-950" data-testid={`${title}-median`}>
            {formatHours(report.medianHours)}
          </p>
        </div>
        <div className="rounded-xl border border-slate-100 bg-slate-50 px-2 py-2 sm:px-3">
          <p className="text-[11px] font-medium text-slate-500">P85</p>
          <p className="tabular-nums mt-0.5 text-sm font-extrabold text-slate-950" data-testid={`${title}-p85`}>
            {formatHours(report.p85Hours)}
          </p>
        </div>
      </div>

      {report.completedCount === 0 ? (
        <div className="rounded-xl border border-dashed border-slate-200 bg-slate-50/60 px-4 py-8 text-center text-xs text-slate-500">
          {t('charts.noCompleted', { windowDays: report.windowDays })}
        </div>
      ) : (
        <div
          className="overflow-x-auto rounded-xl border border-slate-200 bg-slate-50 p-2.5 focus-visible:outline-2 focus-visible:outline-indigo-500"
          role="region"
          aria-label={t('charts.named', { title })}
          tabIndex={0}
        >
          <svg
            role="img"
            aria-label={t('charts.distribution', { title })}
            viewBox={`0 0 ${width} ${height}`}
            className="h-40 w-full min-w-[300px]"
          >
            <line x1={padLeft} y1={padTop + plotH} x2={width - padRight} y2={padTop + plotH} stroke="var(--df-border)" />
            <line x1={padLeft} y1={padTop + plotH / 2} x2={width - padRight} y2={padTop + plotH / 2} stroke="var(--df-border)" strokeDasharray="3 3" />

            {buckets.map((bucket, idx) => {
              const cx = padLeft + slotW * idx + slotW / 2;
              const barH = bucket.count > 0 ? Math.max(5, (bucket.count / maxCount) * plotH) : 0;
              const y = padTop + plotH - barH;
              return (
                <g key={bucket.label}>
                  <title>{t('charts.bucket', { label: bucket.label, count: bucket.count })}</title>
                  <rect
                    x={cx - barW / 2}
                    y={y}
                    width={barW}
                    height={barH}
                    rx="4"
                    fill={barFill}
                    opacity={bucket.count > 0 ? 0.9 : 0}
                  />
                  {bucket.count > 0 && (
                    <text x={cx} y={y - 5} textAnchor="middle" fontSize="10.5" fontWeight="700" fill="var(--df-ink)">
                      {bucket.count}
                    </text>
                  )}
                  <text x={cx} y={padTop + plotH + 17} textAnchor="middle" fontSize="10" fill="var(--df-ink-muted)">
                    {bucket.label}
                  </text>
                </g>
              );
            })}
          </svg>
        </div>
      )}
    </section>
  );
}

/* ===========================
 * 4. Developer Workload Chart
 * =========================== */

export function WorkloadChart({
  report,
  membersById,
}: {
  report: WorkloadReportResponse;
  membersById: Map<string, WorkspaceMember>;
}) {
  const { t } = useI18n();
  const maxTaskScale = Math.max(report.maxTasksThreshold, ...report.members.map((m) => m.taskCount), 1);
  const maxPointScale = Math.max(report.maxPointsThreshold, ...report.members.map((m) => m.storyPoints), 1);

  return (
    <div className="space-y-4">
      {report.overloadedMemberCount > 0 && (
        <div
          role="alert"
          className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-4 py-3 text-xs text-rose-800 dark:text-rose-200"
        >
          <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
          <div>
            <p className="font-bold">
              {t('charts.overloaded', { overloadedMemberCount: report.overloadedMemberCount })}
            </p>
            <p className="mt-0.5 text-rose-700 dark:text-rose-200">
              {t('charts.threshold', { maxTasksThreshold: report.maxTasksThreshold, maxPointsThreshold: report.maxPointsThreshold })}
            </p>
          </div>
        </div>
      )}

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
        <div className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3.5 py-2.5">
          <p className="text-[11px] font-medium text-[var(--df-ink-muted)]">{t('charts.openTotal')}</p>
          <p className="tabular-nums mt-0.5 text-lg font-extrabold text-[var(--df-ink)]">
            {report.totalActiveTasks} <span className="text-xs font-semibold text-[var(--df-ink-muted)]">{t('charts.cardsPts', { totalActiveStoryPoints: report.totalActiveStoryPoints })}</span>
          </p>
        </div>
        <div className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3.5 py-2.5">
          <p className="text-[11px] font-medium text-[var(--df-ink-muted)]">{t('charts.unassigned')}</p>
          <p className="tabular-nums mt-0.5 text-lg font-extrabold text-[var(--df-ink)]">
            {report.unassignedTaskCount} <span className="text-xs font-semibold text-[var(--df-ink-muted)]">{t('charts.unassignedPts', { unassignedStoryPoints: report.unassignedStoryPoints })}</span>
          </p>
        </div>
        <div className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3.5 py-2.5">
          <p className="text-[11px] font-medium text-[var(--df-ink-muted)]">{t('charts.overloadedMembers')}</p>
          <p
            className="tabular-nums mt-0.5 text-lg font-extrabold"
            style={{ color: report.overloadedMemberCount > 0 ? 'var(--destructive)' : 'var(--success)' }}
          >
            {report.overloadedMemberCount}
          </p>
        </div>
      </div>

      {report.members.length === 0 ? (
        <div className="rounded-xl border border-dashed border-slate-200 bg-slate-50/60 px-6 py-8 text-center text-xs text-slate-500">
          {t('charts.noOpen')}
        </div>
      ) : (
        <div className="space-y-2.5">
          {report.members.map((member) => {
            const directoryEntry = membersById.get(member.assigneeId);
            const displayName = member.assigneeName || directoryEntry?.fullName || t('charts.member');
            const tasksPct = Math.min(100, Math.round((member.taskCount / maxTaskScale) * 100));
            const pointsPct = Math.min(100, Math.round((member.storyPoints / maxPointScale) * 100));
            const taskOver = member.taskCount > report.maxTasksThreshold;
            const pointsOver = member.storyPoints > report.maxPointsThreshold;

            return (
              <div
                key={member.assigneeId}
                data-testid={`workload-member-${member.assigneeId}`}
                className={clsx(
                  'rounded-xl border p-3.5 transition',
                  member.overloaded
                    ? 'border-rose-300/90 bg-rose-50/45 dark:bg-rose-950/30'
                    : 'border-slate-200/90 bg-white',
                )}
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex min-w-0 flex-wrap items-center gap-2.5">
                    <Avatar
                      seed={member.assigneeId}
                      name={displayName}
                      avatarUrl={directoryEntry?.avatarUrl}
                      size="sm"
                    />
                    <span className="min-w-0 text-sm font-bold break-words text-slate-950">{displayName}</span>
                    {member.overloaded && (
                      <Badge tone="danger" className="py-0.5">
                        <AlertTriangleIcon className="size-3" />
                        <span>{t('charts.overload')}</span>
                      </Badge>
                    )}
                    {member.overdueCount > 0 && (
                      <Badge tone="warning" className="py-0.5">
                        <span className="tabular-nums">{t('charts.overdue', { overdueCount: member.overdueCount })}</span>
                      </Badge>
                    )}
                  </div>
                  <div className="flex flex-wrap items-center gap-2 text-xs font-semibold text-slate-600">
                    <span className={clsx('tabular-nums', taskOver && 'text-rose-700 dark:text-rose-200')}>
                      {t('charts.tasksOfMax', { taskCount: member.taskCount, maxTasksThreshold: report.maxTasksThreshold })}
                    </span>
                    <span className="text-slate-300">·</span>
                    <span className={clsx('tabular-nums', pointsOver && 'text-rose-700 dark:text-rose-200')}>
                      {member.storyPoints}/{report.maxPointsThreshold} pts
                    </span>
                  </div>
                </div>

                <div className="mt-2.5 grid gap-2 sm:grid-cols-2">
                  <div>
                    <div className="mb-1 flex items-center justify-between text-[11px] text-slate-500">
                      <span className="inline-flex items-center gap-1">
                        <UserIcon className="size-3" />
                        <span>{t('charts.taskCount')}</span>
                      </span>
                      <span className="tabular-nums font-semibold text-slate-700">{member.taskCount}</span>
                    </div>
                    <div className="h-2 overflow-hidden rounded-full bg-[var(--df-surface-subtle)]">
                      <div
                        className="h-full rounded-full transition-all"
                        style={{
                          width: `${tasksPct}%`,
                          backgroundColor: taskOver ? 'var(--destructive)' : 'var(--chart-1)',
                        }}
                      />
                    </div>
                  </div>
                  <div>
                    <div className="mb-1 flex items-center justify-between text-[11px] text-[var(--df-ink-muted)]">
                      <span>Story points</span>
                      <span className="tabular-nums font-semibold text-[var(--df-ink-secondary)]">{member.storyPoints} pts</span>
                    </div>
                    <div className="h-2 overflow-hidden rounded-full bg-[var(--df-surface-subtle)]">
                      <div
                        className="h-full rounded-full transition-all"
                        style={{
                          width: `${pointsPct}%`,
                          backgroundColor: pointsOver ? 'var(--destructive)' : 'var(--chart-4)',
                        }}
                      />
                    </div>
                  </div>
                </div>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
