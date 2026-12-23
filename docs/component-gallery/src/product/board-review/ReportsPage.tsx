import { useState } from "react";
import { RefreshCw } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import { computeBoardReport, DEFAULT_MAX_POINTS, DEFAULT_MAX_TASKS } from "./reports";
import { Choice, Field } from "./Review";
import type { BoardWork } from "./session";

export function ReportsPage({ work, boardId }: { work: BoardWork; boardId: string }) {
  const { t } = useGallery();
  const [sprintId, setSprintId] = useState<string>("");
  const [days, setDays] = useState<string>("14");
  const [maxTasks, setMaxTasks] = useState<string>(String(DEFAULT_MAX_TASKS));
  const [maxPoints, setMaxPoints] = useState<string>(String(DEFAULT_MAX_POINTS));
  const [simulateError, setSimulateError] = useState(false);

  const board = work.state.boards.find(b => b.id === boardId);
  if (!board) return null;
  const sprints = work.planning.sprints.filter(s => s.boardId === boardId);

  let report: ReturnType<typeof computeBoardReport> | null = null;
  let error = "";
  if (simulateError) {
    error = "TEMPORARILY_UNAVAILABLE";
  } else {
    try {
      report = computeBoardReport(work.state, work.planning, boardId, {
        days: Number(days),
        sprintId: sprintId || null,
        maxTasks: Number(maxTasks),
        maxPoints: Number(maxPoints),
      });
    } catch (reason) {
      error = (reason as Error).message;
    }
  }

  return (
    <section className="min-w-0 space-y-5" data-reports-page>
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-2xl font-bold">{t("Báo cáo board", "Board reports")}</h2>
          <p className="text-sm text-muted-foreground">{board.name} · {t("Dữ liệu snapshot cục bộ", "Local snapshot data")}</p>
        </div>
        <label className="flex min-h-9 items-center gap-2 text-xs text-muted-foreground">
          <input type="checkbox" className="size-4 accent-primary" checked={simulateError} onChange={e => setSimulateError(e.target.checked)} />
          {t("Mô phỏng lỗi tải", "Simulate load error")}
        </label>
      </header>

      <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] gap-3 rounded-xl border bg-card p-4">
        <Choice label={t("Phạm vi sprint", "Sprint scope")} value={sprintId}
          options={[["", t("Toàn board", "Whole board")], ...sprints.map(s => [s.id, `${s.name} (${s.status})`] as const)]}
          change={setSprintId} />
        <Choice label={t("Cửa sổ ngày", "Window")} value={days}
          options={[["7", "7 ngày / days"], ["14", "14 ngày / days"], ["30", "30 ngày / days"], ["90", "90 ngày / days"]]}
          change={setDays} />
        <Field label={t("Ngưỡng task/người", "Max tasks/person")}>
          <Input type="number" min={1} max={500} value={maxTasks} onChange={e => setMaxTasks(e.target.value)} />
        </Field>
        <Field label={t("Ngưỡng điểm/người", "Max points/person")}>
          <Input type="number" min={1} max={1000} value={maxPoints} onChange={e => setMaxPoints(e.target.value)} />
        </Field>
      </div>

      {error ? (
        <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-destructive/40 bg-destructive/10 p-4 text-sm text-destructive">
          <span>{error} · {t("Đã giữ nguyên bộ lọc đang chọn.", "Selected filters preserved.")}</span>
          <Button size="sm" variant="outline" onClick={() => setSimulateError(false)}>
            <RefreshCw className="size-4" />{t("Thử lại", "Retry")}
          </Button>
        </div>
      ) : report && !report.available ? (
        <p role="status" className="rounded-xl border bg-muted/40 p-4 text-sm text-muted-foreground">
          {t("Chưa đủ nguồn dữ liệu cho board này (khác với giá trị 0).", "Data source unavailable for this board (distinct from 0).")}
        </p>
      ) : report && (
        <div className="space-y-4">
          <p className="text-xs text-muted-foreground">{report.note}</p>

          <div className="grid gap-3 sm:grid-cols-3">
            <article className="rounded-xl border bg-card p-4">
              <p className="text-xs text-muted-foreground">{t("Task trong phạm vi", "Tasks in scope")}</p>
              <strong className="text-2xl font-bold tabular-nums">{report.scopeCount}</strong>
              <p className="text-xs text-muted-foreground tabular-nums">{report.totalPoints} pts</p>
            </article>
            <article className="rounded-xl border bg-card p-4">
              <p className="text-xs text-muted-foreground">{t("Cycle time (trung bình / trung vị)", "Cycle time (avg / median)")}</p>
              <strong className="text-2xl font-bold tabular-nums">
                {report.cycleTime.averageDays ?? "—"} / {report.cycleTime.medianDays ?? "—"} {t("ngày", "d")}
              </strong>
              <p className="text-xs text-muted-foreground">n = {report.cycleTime.sampleSize}</p>
            </article>
            <article className="rounded-xl border bg-card p-4">
              <p className="text-xs text-muted-foreground">{t("Lead time (trung bình / trung vị)", "Lead time (avg / median)")}</p>
              <strong className="text-2xl font-bold tabular-nums">
                {report.leadTime.averageDays ?? "—"} / {report.leadTime.medianDays ?? "—"} {t("ngày", "d")}
              </strong>
              <p className="text-xs text-muted-foreground">n = {report.leadTime.sampleSize}</p>
            </article>
          </div>

          <section className="space-y-3 rounded-xl border bg-card p-4">
            <h3 className="text-lg font-semibold">{t("CFD (snapshot hiện tại)", "CFD (current snapshot)")}</h3>
            {report.cfd.map(point => (
              <div key={point.date} className="grid grid-cols-2 gap-2 text-sm sm:grid-cols-4">
                {(["TODO", "IN_PROGRESS", "IN_REVIEW", "DONE"] as const).map(st => (
                  <div key={st} className="rounded-lg border bg-muted/30 p-3">
                    <span className="block text-xs text-muted-foreground">{st}</span>
                    <strong className="text-xl tabular-nums">{point[st]}</strong>
                  </div>
                ))}
              </div>
            ))}
          </section>

          <section className="space-y-3 rounded-xl border bg-card p-4">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <h3 className="text-lg font-semibold">{t("Tải công việc (Workload)", "Workload")}</h3>
              <p className="text-xs text-muted-foreground tabular-nums" data-workload-summary>
                {t("Đang hoạt động (trừ DONE):", "Active (excl. DONE):")} {report.totalActiveTasks} tasks / {report.totalActiveStoryPoints} pts
                {report.unassignedTaskCount > 0 && (
                  <> · {t("Chưa giao:", "Unassigned:")} {report.unassignedTaskCount} tasks / {report.unassignedStoryPoints} pts
                    {report.unassignedOverdueCount > 0 && ` (${report.unassignedOverdueCount} ${t("quá hạn", "overdue")})`}
                  </>
                )}
              </p>
            </div>
            {report.workload.length === 0 ? (
              <p className="text-sm text-muted-foreground">{t("Không có task đang hoạt động đã giao trong phạm vi.", "No assigned active tasks in scope.")}</p>
            ) : (
              <ul className="divide-y rounded-lg border">
                {report.workload.map(row => (
                  <li key={row.owner} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                    <div>
                      <strong className="mr-2">{row.owner}</strong>
                      {row.overloaded && <Badge variant="destructive">{t("Vượt ngưỡng", "Over threshold")}</Badge>}
                    </div>
                    <div className="flex items-center gap-3 tabular-nums">
                      <span>{row.taskCount}/{report.maxTasks} tasks</span>
                      <span>{row.points}/{report.maxPoints} pts</span>
                      {row.overdueCount > 0 && (
                        <span className="text-xs text-destructive">{row.overdueCount} {t("quá hạn", "overdue")}</span>
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="space-y-3 rounded-xl border bg-card p-4">
            <h3 className="text-lg font-semibold">{t("Burndown theo sprint", "Sprint burndown")}</h3>
            {report.burndown.length === 0 ? (
              <p className="text-sm text-muted-foreground">{t("Chọn một sprint có ngày bắt đầu/kết thúc để xem burndown.", "Select a sprint with start/end dates to view burndown.")}</p>
            ) : (
              <div className="overflow-x-auto">
                <table className="w-full text-sm">
                  <thead>
                    <tr className="border-b text-left text-xs text-muted-foreground">
                      <th className="py-1.5 pr-3">{t("Ngày", "Date")}</th>
                      <th className="py-1.5 pr-3">{t("Lý tưởng còn lại", "Ideal remaining")}</th>
                      <th className="py-1.5">{t("Thực tế (asOf)", "Actual (asOf)")}</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y">
                    {report.burndown.map(point => (
                      <tr key={point.date}>
                        <td className="py-1 pr-3 font-mono text-xs">{point.date}</td>
                        <td className="py-1 pr-3 tabular-nums">{point.idealRemaining}</td>
                        <td className="py-1 tabular-nums">{point.actualRemaining ?? "—"}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          </section>
        </div>
      )}
    </section>
  );
}
