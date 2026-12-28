import { useEffect, useRef, useState } from "react";
import { Download } from "lucide-react";
import { toast } from "sonner";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import { ErrorText } from "../errors";
import { buildBoardCsv, buildBoardPdf, getExportScope } from "./export";
import type { BoardWork } from "./session";

function triggerDownload(filename: string, bytes: Uint8Array, mime: string) {
  const blob = new Blob([bytes as BlobPart], { type: mime });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = filename;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function BoardExportPanel({ work, boardId }: { work: BoardWork; boardId: string }) {
  const { t } = useGallery();
  const [includeArchived, setIncludeArchived] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const activeBoardRef = useRef(boardId);
  activeBoardRef.current = boardId;

  useEffect(() => {
    setBusy(false);
    setError("");
  }, [boardId]);

  let scope: ReturnType<typeof getExportScope> | null = null;
  try {
    scope = getExportScope(work.state, boardId, includeArchived);
  } catch (reason) {
    if (!error) setError((reason as Error).message);
  }

  function runExport(format: "csv" | "pdf") {
    if (busy) return;
    const requestedBoard = boardId;
    setBusy(true);
    setError("");
    setTimeout(() => {
      if (activeBoardRef.current !== requestedBoard) {
        setBusy(false);
        return;
      }
      try {
        if (format === "csv") {
          const out = buildBoardCsv(work.state, work.customFields, requestedBoard, includeArchived);
          triggerDownload(out.filename, out.bytes, out.mime);
          toast.success(t(`Đã xuất CSV (${out.count} task).`, `Exported CSV (${out.count} tasks).`));
        } else {
          const out = buildBoardPdf(work.state, requestedBoard, includeArchived);
          triggerDownload(out.filename, out.bytes, out.mime);
          toast.success(t(`Đã xuất PDF (${out.count} task).`, `Exported PDF (${out.count} tasks).`));
        }
      } catch (reason) {
        setError((reason as Error).message);
      } finally {
        setBusy(false);
      }
    }, 50);
  }

  return (
    <div className="space-y-3" data-board-export>
      {scope && (
        <p className="rounded-lg bg-muted/40 p-3 text-sm">
          {t("Phạm vi xuất: toàn bộ board", "Export scope: entire board")} <strong>{scope.board.name}</strong> ·{" "}
          <strong className="tabular-nums">{scope.count}</strong> {t("task", "tasks")}{" "}
          ({includeArchived ? t("gồm task lưu trữ", "including archived") : t("không gồm task lưu trữ", "excluding archived")}).{" "}
          {t("Không bị giới hạn bởi bộ lọc UI, trang hay lựa chọn dòng.", "Not limited by UI filters, pagination, or row selection.")}
        </p>
      )}
      <label className="flex min-h-9 items-center gap-2 text-sm">
        <input type="checkbox" className="size-4 accent-primary" checked={includeArchived} onChange={e => setIncludeArchived(e.target.checked)} />
        {t("Bao gồm task đã lưu trữ (includeArchived)", "Include archived tasks (includeArchived)")}
      </label>
      {error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>}
      <div className="flex flex-wrap gap-2">
        <Button size="sm" disabled={busy || !scope} onClick={() => runExport("csv")}>
          <Download className="size-4" />{busy ? t("Đang xuất…", "Exporting…") : t("Tải CSV", "Download CSV")}
        </Button>
        <Button size="sm" variant="outline" disabled={busy || !scope} onClick={() => runExport("pdf")}>
          <Download className="size-4" />{busy ? t("Đang xuất…", "Exporting…") : t("Tải PDF", "Download PDF")}
        </Button>
      </div>
    </div>
  );
}
