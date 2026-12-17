import { useRef, useCallback, type RefObject } from "react";
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog";
import { useGallery } from "@/gallery";
import { BoardDemo } from "@/components/kibo-ui/kanban";
import { TaskDetail } from "./TaskDetail";
import { Triage } from "./Triage";
import { Inbox } from "./Delivery";

export default function TeamReview() {
  const { t, panel, openTask } = useGallery();
  const trigger = useRef<HTMLElement | null>(null);
  return (
    <section className="space-y-4" onClickCapture={e => {
      if (panel === "board") trigger.current = (e.target as HTMLElement).closest("button");
    }}>
      <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border bg-card p-4">
        <div>
          <h2 className="font-bold">{t("Sprint 14 · Duyệt trước khi phát hành", "Sprint 14 · Release review")}</h2>
          <p className="text-sm text-muted-foreground">{t("16/12 · Bạn phụ trách T-201. Mở thẻ ở cột Đang duyệt hoặc chọn cảnh báo CI.", "16 Dec · You own T-201. Open the In review card or select the CI alert.")}</p>
        </div>
        <button className="rounded-lg border p-3 text-sm font-semibold text-destructive hover:bg-muted" onClick={() => openTask("T-201")}>
          {t("T-201 · CI #882 thất bại", "T-201 · CI #882 failed")}
        </button>
      </div>
      <BoardDemo />
      <TaskPanel trigger={trigger} />
    </section>
  );
}


export function TaskPanel({trigger, dashboard = false}: {trigger: RefObject<HTMLElement | null>; dashboard?: boolean}) {
  const { t, panel, go, current } = useGallery();
  const scrollTop = useCallback((node: HTMLDivElement | null) => { if (node?.parentElement) node.parentElement.scrollTop = 0; }, []);
  return (
      <Dialog open={panel !== "board"} onOpenChange={open => { if (!open) go("board"); }}>
        <DialogContent aria-describedby={undefined} className="max-h-[94dvh] max-w-[calc(100%-1rem)] gap-0 overflow-y-auto overscroll-contain bg-background p-3 sm:max-w-[min(960px,calc(100vw-32px))] sm:p-5"
          onCloseAutoFocus={e => { if (trigger.current) { e.preventDefault(); trigger.current.focus(); } }}>
          <DialogTitle className="mb-4 pr-9 text-sm text-muted-foreground">
            Sprint 14 / {current.id} / {panel === "detail" ? t("Chi tiết","Details") : panel === "triage" ? t("Phân tích AI","AI triage") : t("Thông báo","Notifications")}
          </DialogTitle>
          <div className="min-w-0" key={panel} ref={scrollTop}>
            {panel === "triage" ? <Triage /> : panel === "notifications" ? <Inbox /> : <TaskDetail dashboard={dashboard} />}
          </div>
        </DialogContent>
      </Dialog>
  );
}
