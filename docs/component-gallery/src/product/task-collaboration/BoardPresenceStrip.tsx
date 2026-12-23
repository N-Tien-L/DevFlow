import { useEffect, useState } from "react";
import { Radio, RefreshCw, WifiOff } from "lucide-react";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import {
  createInitialPresenceState,
  MAX_VISIBLE_PRESENCE_AVATARS,
  reduceBoardPresence,
  type BoardPresenceState,
} from "./model";

export interface BoardPresenceStripProps {
  boardId: string;
  hasAccess?: boolean;
  showControls?: boolean;
}

export function BoardPresenceStrip({
  boardId,
  hasAccess = true,
  showControls = true,
}: BoardPresenceStripProps) {
  const { t } = useGallery();
  const [state, setState] = useState<BoardPresenceState>(() => createInitialPresenceState(boardId));

  // On board change or access loss, clear previous users immediately and reload snapshot only if allowed.
  useEffect(() => {
    setState((prev) => reduceBoardPresence(prev, { type: "CLEAR", boardId }));
    if (!hasAccess) return;
    const next = createInitialPresenceState(boardId);
    setState(next);
  }, [boardId, hasAccess]);

  const visible = state.users.slice(0, MAX_VISIBLE_PRESENCE_AVATARS);
  const overflow = Math.max(0, state.users.length - MAX_VISIBLE_PRESENCE_AVATARS);

  return (
    <div
      data-testid="b6-presence-bar"
      className="flex flex-wrap items-center gap-2 rounded-lg border bg-card px-3 py-1.5 text-xs"
    >
      <div className="flex items-center -space-x-1.5">
        {hasAccess && visible.map((u) => (
          <Avatar key={u.userId} className="size-6 border-2 border-card" title={u.name}>
            <AvatarFallback className={`text-[10px] font-bold text-white ${u.color}`}>
              {u.initials}
            </AvatarFallback>
          </Avatar>
        ))}
        {hasAccess && overflow > 0 && (
          <span className="inline-flex size-6 items-center justify-center rounded-full border-2 border-card bg-muted text-[10px] font-semibold">
            +{overflow}
          </span>
        )}
      </div>

      <span className="text-muted-foreground" data-testid="b6-presence-count">
        {!hasAccess
          ? t("Không có quyền xem board", "No board access")
          : t(`${state.users.length} đang xem`, `${state.users.length} viewing`)}
      </span>

      <Badge
        variant={state.stale || !hasAccess ? "outline" : "secondary"}
        data-testid="b6-presence-status"
        className="gap-1 text-[10px]"
      >
        {state.status === "DISCONNECTED" ? <WifiOff size={11} /> : <Radio size={11} />}
        {state.status === "DISCONNECTED"
          ? t("Mất kết nối · Dữ liệu cũ", "Disconnected · Stale")
          : state.status === "RECONNECTING"
            ? t("Đang kết nối lại", "Reconnecting")
            : t("Trực tuyến (mẫu)", "Live (mock)")}
      </Badge>

      {showControls && hasAccess && (
        <div className="ml-auto flex flex-wrap gap-1">
          <Button
            type="button"
            variant="ghost"
            size="sm"
            className="h-6 px-2 text-[10px]"
            data-testid="b6-presence-disconnect"
            onClick={() => setState((prev) => reduceBoardPresence(prev, { type: "DISCONNECT", boardId }))}
          >
            {t("Mất mạng", "Disconnect")}
          </Button>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            className="h-6 px-2 text-[10px]"
            data-testid="b6-presence-reconnect"
            onClick={() => {
              const snap = createInitialPresenceState(boardId);
              setState((prev) =>
                reduceBoardPresence(prev, {
                  type: "SNAPSHOT",
                  boardId,
                  requestSeq: prev.requestSeq + 1,
                  users: snap.users,
                }),
              );
            }}
          >
            <RefreshCw size={11} className="mr-1" />
            {t("Nạp lại", "Reconnect")}
          </Button>
        </div>
      )}
    </div>
  );
}
