import { Component, lazy, Suspense, useEffect, useId, useRef, useState, type ReactNode } from "react";
import { X } from "lucide-react";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Button } from "@/components/ui/button";
import { AvatarStack } from "@/components/kibo-ui/avatar-stack";
import { BoardDemo } from "@/components/kibo-ui/kanban";
import { Pill, PillAvatar, PillButton, PillIndicator, PillStatus } from "@/components/kibo-ui/pill";
import { RelativeTime, RelativeTimeZone, RelativeTimeZoneDate, RelativeTimeZoneDisplay, RelativeTimeZoneLabel } from "@/components/kibo-ui/relative-time";
import { Status, StatusIndicator, StatusLabel } from "@/components/kibo-ui/status";
import { today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { CalendarDemo } from "./KiboCalendar";
import { KiboFileTree, KiboTagPicker } from "./KiboControls";
import { DemoCard, SectionShell, teamMembers } from "./shared";

export { CalendarDemo };

const LazyRoadmap = lazy(() => import("./KiboRoadmap").then(({ KiboRoadmap }) => ({ default: KiboRoadmap })));
const demoTime = new Date(`${today}T09:30:00+07:00`);

class RoadmapBoundary extends Component<{ fallback: ReactNode; children: ReactNode }, { failed: boolean }> {
  state = { failed: false };

  static getDerivedStateFromError() {
    return { failed: true };
  }

  render() {
    return this.state.failed ? this.props.fallback : this.props.children;
  }
}

export function RoadmapDemo({ alternate = false }: { alternate?: boolean }) {
  const { t } = useGallery();
  const container = useRef<HTMLDivElement>(null);
  const [visible, setVisible] = useState(false);
  const reloadWarningId = useId();

  useEffect(() => {
    const element = container.current;
    if (!element) return;
    if (typeof IntersectionObserver === "undefined") {
      setVisible(true);
      return;
    }
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      setVisible(true);
      observer.disconnect();
    }, { rootMargin: "160px" });
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const loading = (
    <p role="status" className="p-3 text-sm text-muted-foreground">
      {t("Đang tải lộ trình…", "Loading roadmap…")}
    </p>
  );
  const error = (
    <div className="grid justify-items-start gap-3 p-3 text-sm">
      <p role="alert" className="text-destructive">{t("Không tải được lộ trình.", "Could not load the roadmap.")}</p>
      <p id={reloadWarningId} className="text-muted-foreground">
        {t("Tải lại trang sẽ làm mất các thay đổi dữ liệu mẫu.", "Reloading the page will discard your changes to the sample data.")}
      </p>
      <Button type="button" variant="outline" aria-describedby={reloadWarningId} onClick={() => location.reload()}>
        {t("Tải lại trang", "Reload page")}
      </Button>
    </div>
  );
  return (
    <div ref={container} className="h-[29rem] min-w-0 rounded-lg border bg-card">
      {visible ? (
        <RoadmapBoundary fallback={error}>
          <Suspense fallback={loading}>
            <LazyRoadmap alternate={alternate} />
          </Suspense>
        </RoadmapBoundary>
      ) : null}
    </div>
  );
}

function StatusExamples() {
  const { t, lang, tasks } = useGallery();
  const [showOwner, setShowOwner] = useState(true);
  const percentComplete = tasks.length ? Math.round(tasks.filter((task) => task.column === "done").length * 100 / tasks.length) : 0;
  const services = [
    { name: t("Phân tích AI", "AI triage"), state: "online", label: t("Hoạt động", "Online") },
    { name: "GitHub webhook", state: "degraded", label: t("Suy giảm", "Degraded") },
    { name: t("Pipeline triển khai", "Deploy pipeline"), state: "maintenance", label: t("Bảo trì", "Maintenance") },
  ] as const;

  return (
    <div className="grid min-w-0 gap-3">
      <ul className="grid gap-2 text-sm">
        {services.map(({ name, state, label }) => (
          <li key={state} className="flex flex-wrap items-center justify-between gap-2">
            {name}
            <Status status={state}><StatusIndicator /><StatusLabel>{label}</StatusLabel></Status>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap gap-2">
        <Pill>
          <PillStatus><PillIndicator />Sprint 14</PillStatus>
          <span className="tabular-nums">{percentComplete}%</span>
        </Pill>
        {showOwner && (
          <Pill>
            <PillAvatar fallback="TL" />
            <span>Tien Lam</span>
            <PillButton type="button" aria-label={t("Bỏ chip Tien Lam", "Dismiss Tien Lam chip")} onClick={() => setShowOwner(false)}>
              <X aria-hidden="true" />
            </PillButton>
          </Pill>
        )}
      </div>
      <RelativeTime time={demoTime} locale={lang === "vi" ? "vi-VN" : "en-GB"} className="rounded-md border bg-muted/20 p-2">
        <RelativeTimeZone zone="Asia/Ho_Chi_Minh" className="flex-wrap">
          <RelativeTimeZoneLabel>ICT</RelativeTimeZoneLabel>
          <RelativeTimeZoneDate />
          <RelativeTimeZoneDisplay className="pl-0" />
        </RelativeTimeZone>
        <RelativeTimeZone zone="UTC" className="flex-wrap">
          <RelativeTimeZoneLabel>UTC</RelativeTimeZoneLabel>
          <RelativeTimeZoneDate />
          <RelativeTimeZoneDisplay className="pl-0" />
        </RelativeTimeZone>
      </RelativeTime>
    </div>
  );
}

export function KiboSection() {
  const { t } = useGallery();
  return (
    <SectionShell
      id="kibo"
      title={t("Kibo UI", "Kibo UI")}
      source="Kibo UI · shadcn registry"
      description={t("Bảng công việc, lịch hạn việc, lộ trình và điều khiển cho kho mã.", "Task board, deadline calendar, roadmap and repository controls.")}
    >
      <DemoCard title="Kanban" className="w-full min-w-0" bodyClassName="min-w-0 p-2">
        <BoardDemo />
      </DemoCard>
      <div className="grid min-w-0 items-start gap-4 lg:grid-cols-2">
        <DemoCard title={t("Lịch tháng", "Month calendar")} className="min-w-0" bodyClassName="min-w-0 p-2">
          <CalendarDemo />
        </DemoCard>
        <DemoCard title={t("Hạn việc theo ngày", "Daily agenda")} className="min-w-0" bodyClassName="min-w-0 p-2">
          <CalendarDemo alternate />
        </DemoCard>
      </div>
      <DemoCard title={t("Lộ trình sprint", "Sprint roadmap")} className="min-w-0" bodyClassName="min-w-0 p-2">
        <RoadmapDemo />
      </DemoCard>
      <div className="grid min-w-0 items-start gap-4 md:grid-cols-2">
        <DemoCard title={t("Cây tệp", "File tree")} className="min-w-0"><KiboFileTree /></DemoCard>
        <DemoCard title={t("Nhãn công việc", "Task tags")} className="min-w-0"><KiboTagPicker /></DemoCard>
        <DemoCard title={t("Trạng thái và thời gian", "Status and time")} className="min-w-0"><StatusExamples /></DemoCard>
        <DemoCard title={t("Thành viên", "Team members")} className="min-w-0">
          <AvatarStack animate size={36}>
            {teamMembers.map((member) => (
              <Avatar key={member.name} aria-label={member.name} role="img">
                <AvatarFallback className={`${member.color} text-xs`}>{member.initials}</AvatarFallback>
              </Avatar>
            ))}
          </AvatarStack>
        </DemoCard>
      </div>
    </SectionShell>
  );
}
