import { BellOff, BellRing } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import { resolveEffectiveMute, type MuteMap, type MuteScope } from "./model";

export function muteMapFromSettings(settings: Record<string, string>): MuteMap {
  const out: MuteMap = {};
  for (const [k, v] of Object.entries(settings)) {
    if (k.startsWith("mute:") && v === "yes") {
      const rest = k.slice(5);
      // Support legacy "mute:T-204" keys and scoped "ws:BOARD:id" keys
      if (rest.includes(":")) {
        out[rest] = true;
      } else {
        out[`devflow:TASK:${rest}`] = true;
      }
    }
  }
  return out;
}

export function NotificationMuteMenu({
  workspaceId,
  boardId,
  taskId,
  scope,
  compact = false,
}: {
  workspaceId: string;
  boardId: string;
  taskId?: string;
  scope: MuteScope;
  compact?: boolean;
}) {
  const { settings, setSettings, t } = useGallery();
  const mutes = muteMapFromSettings(settings);
  const state = resolveEffectiveMute(mutes, workspaceId, boardId, taskId);
  const targetId = scope === "BOARD" ? boardId : taskId!;
  const scopedKey = `mute:${workspaceId}:${scope}:${targetId}`;
  const isMuted = scope === "BOARD" ? state.boardMuted : state.taskMuted;
  const legacyKey = scope === "TASK" ? `mute:${targetId}` : undefined;

  function toggle() {
    setSettings((prev) => {
      const next = { ...prev };
      if (isMuted) {
        delete next[scopedKey];
        if (legacyKey) delete next[legacyKey];
      } else {
        next[scopedKey] = "yes";
        if (legacyKey) next[legacyKey] = "yes";
      }
      return next;
    });
  }

  const label =
    scope === "BOARD"
      ? isMuted
        ? t("Bật thông báo board", "Unmute board")
        : t("Tắt thông báo board", "Mute board")
      : state.source === "BOARD"
        ? t("Đang tắt theo board", "Muted by board")
        : isMuted
          ? t(`Bật lại ${targetId}`, `Unmute ${targetId}`)
          : t(`Tắt thông báo ${targetId}`, `Mute ${targetId}`);

  return (
    <Button
      type="button"
      variant={isMuted || state.source === "BOARD" ? "secondary" : "outline"}
      size="sm"
      data-mute-scope={scope}
      data-mute-target={targetId}
      data-mute-source={state.source}
      aria-pressed={isMuted || state.effectiveMuted}
      onClick={toggle}
      className={compact ? "h-8 px-2 text-xs" : undefined}
      title={
        scope === "TASK" && state.source === "BOARD"
          ? t(
              "Board đang tắt thông báo nên task cũng bị tắt.",
              "Parent board is muted, so this task is effectively muted.",
            )
          : undefined
      }
    >
      {isMuted || state.effectiveMuted ? (
        <BellRing className="size-3.5" />
      ) : (
        <BellOff className="size-3.5" />
      )}
      {label}
    </Button>
  );
}
