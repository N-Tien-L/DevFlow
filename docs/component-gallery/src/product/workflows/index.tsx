import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog";
import { useGallery } from "@/gallery";
import DashboardViews from "@/sections/DashboardViews";
import { Inbox } from "@/sections/Inbox";
import { TaskDetail } from "@/sections/TaskDetail";
import { Runs } from "./Runs";
import { WorkspaceSettings } from "@/sections/WorkspaceSettings";
import type { DetailProps, WorkflowProps } from "../contract";

export function Workflow({ page, pr }: WorkflowProps) {
  switch (page) {
    case "dashboard":
      return <DashboardViews variant="c" />;
    case "triage":
      return <Runs pr={pr} />;
    case "notifications":
      return <Inbox />;
    case "settings":
      return <WorkspaceSettings />;
  }
}

export function Detail({ open, close, restoreFocus }: DetailProps) {
  const { current, t } = useGallery();
  return (
    <Dialog open={open && !!current} onOpenChange={nextOpen=>{ if (!nextOpen) close(); }}>
      <DialogContent
        aria-describedby={undefined}
        className="max-h-[94dvh] max-w-[calc(100%-1rem)] gap-0 overflow-y-auto overscroll-contain bg-background p-3 sm:max-w-[min(960px,calc(100vw-32px))] sm:p-5"
        onCloseAutoFocus={event=>{
          event.preventDefault();
          restoreFocus();
        }}
      >
        <DialogTitle className="mb-4 pr-9 text-sm text-muted-foreground">
          {current?.id} · {t("Chi tiết công việc", "Task details")}
        </DialogTitle>
        {current && <TaskDetail key={current.id} />}
      </DialogContent>
    </Dialog>
  );
}
