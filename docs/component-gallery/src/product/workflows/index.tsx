import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog";
import { useGallery } from "@/gallery";
import DashboardViews from "@/sections/DashboardViews";
import { Inbox } from "@/sections/Inbox";
import { TaskDetail } from "@/sections/TaskDetail";
import { Runs } from "./Runs";
import { workspaceFor } from "../contract";
import { path } from "../routes";
import { Audit, General, WorkspaceSettingsFrame } from "../workspace/ReviewSettings";
import { roleOf } from "../workspace/model";
import { useIdentity } from "../identity/contract";
import { WorkspaceSettings } from "@/sections/WorkspaceSettings";
import { LeaveDetail, useCloseGuard } from "../unsaved";
import type { DetailProps, WorkflowProps } from "../contract";

export function Workflow({ page, pr, scope, settingsView }: WorkflowProps) {
  const identity = useIdentity();
  const workspaceId = workspaceFor(scope);
  const workspace = identity.getWorkspace(workspaceId);
  switch (page) {
    case "dashboard":
      return <DashboardViews variant="c" />;
    case "triage":
      return <Runs pr={pr} />;
    case "notifications":
      return <Inbox />;
    case "settings":
      const href = path("settings", scope);
      if (settingsView && workspace) {
        return <WorkspaceSettingsFrame kind={settingsView} backHref={href} key={workspace.id + ":" + roleOf(workspace)}>
          {settingsView === "general"
            ? <General workspace={workspace} apply={action => identity.applyWorkspace(workspaceId, action)} leave={() => identity.go("workspaces")}/>
            : <Audit workspace={workspace}/>}
        </WorkspaceSettingsFrame>;
      }
      return <WorkspaceSettings href={href} workspace={workspace} apply={action => identity.applyWorkspace(workspaceId, action)}/>;
  }
}

export function Detail({ open, close, restoreFocus, readOnly }: DetailProps) {
  const { current, t } = useGallery();
  const { request, guard } = useCloseGuard(close);
  // Closing changes the route first, so the missing-link notice does not appear for a task removed here.
  function leave(then: () => void) {
    window.addEventListener("hashchange", then, { once: true });
    close();
  }
  return (
    <Dialog open={open && !!current} onOpenChange={nextOpen=>{ if (!nextOpen) request(); }}>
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
        {readOnly && <p role="status">{t("Board lưu trữ · Chỉ đọc", "Archived board · Read only")}</p>}
        {current && guard(<LeaveDetail.Provider value={leave}>
          <div inert={readOnly}><TaskDetail key={current.id} /></div>
        </LeaveDetail.Provider>)}
      </DialogContent>
    </Dialog>
  );
}
