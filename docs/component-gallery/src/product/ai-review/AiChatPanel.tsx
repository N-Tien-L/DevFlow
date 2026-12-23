import { useEffect, useRef, useState } from "react";
import { CheckCircle2, MessageSquare, RefreshCw, Send, Square, X } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import {
  buildGroundedReply,
  parseSafeMarkdown,
  type ChatMessageItem,
  type ProposedTaskItem,
} from "./model";

export interface AiChatPanelProps {
  workspaceId: string;
  boardId: string;
  open: boolean;
  onClose: () => void;
  onCreateTask?: (title: string, description: string) => string;
}

function SafeMarkdown({ content }: { content: string }) {
  const blocks = parseSafeMarkdown(content);
  return (
    <div className="space-y-1 text-xs leading-relaxed">
      {blocks.map((block, i) => {
        if (block.type === "heading") {
          return (
            <p key={i} className="font-semibold">
              {block.text}
            </p>
          );
        }
        if (block.type === "list-item") {
          return (
            <p key={i} className="pl-3">
              • {block.text}
            </p>
          );
        }
        if (block.type === "code") {
          return (
            <pre key={i} className="overflow-x-auto rounded border bg-background p-2 font-mono text-[11px]">
              {block.text}
            </pre>
          );
        }
        return <p key={i}>{block.text}</p>;
      })}
    </div>
  );
}

export function AiChatPanel({
  workspaceId,
  boardId,
  open,
  onClose,
  onCreateTask,
}: AiChatPanelProps) {
  const { t } = useGallery();
  const [messages, setMessages] = useState<ChatMessageItem[]>([]);
  const [input, setInput] = useState("Chia task kiểm tra lại lỗi CI PR #142");
  const [streamingId, setStreamingId] = useState<string | null>(null);
  const timerRef = useRef<number | null>(null);
  const streamTokenRef = useRef<number>(0);

  function cancelStream(reason?: string) {
    streamTokenRef.current += 1;
    if (timerRef.current !== null) {
      window.clearInterval(timerRef.current);
      timerRef.current = null;
    }
    if (streamingId) {
      setMessages((prev) =>
        prev.map((m) =>
          m.id === streamingId
            ? {
                ...m,
                status: "cancelled",
                content: reason ? `${m.content}\n\n[${reason}]` : m.content,
              }
            : m,
        ),
      );
      setStreamingId(null);
    }
  }

  // Workspace switch cancels active stream and drops any late chunks.
  useEffect(() => {
    cancelStream("Stream cancelled on workspace switch");
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [workspaceId]);

  useEffect(() => () => cancelStream(), []); // eslint-disable-line react-hooks/exhaustive-deps

  function sendPrompt(text: string) {
    const trimmed = text.trim();
    if (!trimmed) return;
    cancelStream();

    const userMsg: ChatMessageItem = {
      id: `u-${Date.now()}`,
      role: "user",
      content: trimmed,
      workspaceId,
      boardId,
      status: "done",
      createdAt: new Date().toISOString(),
    };
    const replyId = `a-${Date.now() + 1}`;
    const built = buildGroundedReply(trimmed, workspaceId, boardId);
    const token = streamTokenRef.current + 1;
    streamTokenRef.current = token;

    const assistantMsg: ChatMessageItem = {
      id: replyId,
      role: "assistant",
      content: "",
      workspaceId,
      boardId,
      status: "streaming",
      grounding: built.grounding,
      proposals: [],
      createdAt: new Date().toISOString(),
    };

    setMessages((prev) => [...prev, userMsg, assistantMsg]);
    setStreamingId(replyId);
    setInput("");

    let idx = 0;
    timerRef.current = window.setInterval(() => {
      // Ignore late chunks if cancelled or switched workspace.
      if (streamTokenRef.current !== token) {
        if (timerRef.current !== null) window.clearInterval(timerRef.current);
        return;
      }
      if (idx < built.chunks.length) {
        const chunk = built.chunks[idx];
        idx += 1;
        setMessages((prev) =>
          prev.map((m) => (m.id === replyId ? { ...m, content: m.content + chunk } : m)),
        );
      } else {
        if (timerRef.current !== null) {
          window.clearInterval(timerRef.current);
          timerRef.current = null;
        }
        setMessages((prev) =>
          prev.map((m) =>
            m.id === replyId
              ? { ...m, status: "done", proposals: built.proposals }
              : m,
          ),
        );
        setStreamingId(null);
      }
    }, 180);
  }

  function updateProposal(msgId: string, propId: string, patch: Partial<ProposedTaskItem>) {
    setMessages((prev) =>
      prev.map((m) =>
        m.id === msgId
          ? {
              ...m,
              proposals: m.proposals?.map((p) => (p.id === propId ? { ...p, ...patch } : p)),
            }
          : m,
      ),
    );
  }

  function confirmProposal(msgId: string, prop: ProposedTaskItem) {
    if (prop.status !== "idle") return;
    if (onCreateTask) {
      onCreateTask(prop.title.trim(), prop.description);
    }
    updateProposal(msgId, prop.id, { status: "created" });
  }

  if (!open) return null;

  return (
    <aside
      data-testid="b7-chat-panel"
      aria-label={t("Trợ lý AI dự án", "Project AI Assistant")}
      className="fixed right-3 bottom-3 z-40 flex max-h-[82vh] w-[min(420px,calc(100vw-24px))] flex-col rounded-xl border bg-card shadow-2xl"
    >
      <div className="flex items-center justify-between gap-2 border-b px-4 py-3">
        <div className="flex items-center gap-2">
          <MessageSquare size={16} className="text-primary" />
          <span className="text-sm font-semibold">{t("AI Chat (GAP-046)", "AI Chat (GAP-046)")}</span>
          <Badge variant="outline" className="text-[10px] font-mono">
            {workspaceId}/{boardId}
          </Badge>
        </div>
        <Button variant="ghost" size="icon-sm" onClick={onClose} aria-label={t("Đóng chat", "Close chat")}>
          <X size={15} />
        </Button>
      </div>

      <div className="flex-1 space-y-3 overflow-y-auto p-3" data-testid="b7-chat-messages">
        {messages.length === 0 && (
          <p className="text-xs text-muted-foreground">
            {t(
              "Hỏi đáp theo phạm vi workspace/board hiện tại. Đề xuất task chỉ lưu sau khi bạn xác nhận.",
              "Scoped Q&A for the current workspace/board. Proposed tasks are only saved after confirmation.",
            )}
          </p>
        )}
        {messages.map((msg) => (
          <div
            key={msg.id}
            data-testid={`b7-chat-msg-${msg.role}`}
            className={
              msg.role === "user"
                ? "ml-8 rounded-lg bg-primary px-3 py-2 text-xs text-primary-foreground"
                : "mr-4 space-y-2 rounded-lg border bg-muted/40 px-3 py-2"
            }
          >
            {msg.role === "user" ? (
              <p>{msg.content}</p>
            ) : (
              <>
                <SafeMarkdown content={msg.content || "…"} />
                {msg.grounding && (
                  <div className="flex flex-wrap gap-1 pt-1">
                    {msg.grounding.map((g) => (
                      <Badge key={g} variant="secondary" className="text-[10px] font-mono">
                        {g}
                      </Badge>
                    ))}
                  </div>
                )}
                {msg.status === "cancelled" && (
                  <div className="flex items-center gap-2 pt-1 text-[11px] text-amber-700 dark:text-amber-400">
                    <span>{t("Đã hủy stream", "Stream cancelled")}</span>
                    <Button
                      size="sm"
                      variant="ghost"
                      className="h-6 px-2 text-[11px]"
                      onClick={() => sendPrompt("Chia task kiểm tra lại lỗi CI PR #142")}
                    >
                      <RefreshCw size={11} className="mr-1" />
                      {t("Thử lại", "Retry")}
                    </Button>
                  </div>
                )}
                {msg.proposals && msg.proposals.length > 0 && (
                  <div className="space-y-2 border-t pt-2">
                    {msg.proposals.map((prop, idx) => (
                      <div
                        key={prop.id}
                        data-testid={`b7-proposal-${idx}`}
                        className="space-y-1.5 rounded border bg-background p-2 text-xs"
                      >
                        <Input
                          value={prop.title}
                          disabled={prop.status !== "idle"}
                          onChange={(e) => updateProposal(msg.id, prop.id, { title: e.target.value })}
                          data-testid={`b7-proposal-title-${idx}`}
                          className="h-7 text-xs"
                        />
                        <div className="flex items-center justify-end gap-1.5">
                          {prop.status === "idle" && (
                            <>
                              <Button
                                size="sm"
                                variant="ghost"
                                className="h-7 px-2 text-xs"
                                data-testid={`b7-proposal-reject-${idx}`}
                                onClick={() => updateProposal(msg.id, prop.id, { status: "rejected" })}
                              >
                                {t("Từ chối", "Reject")}
                              </Button>
                              <Button
                                size="sm"
                                className="h-7 px-2 text-xs"
                                data-testid={`b7-proposal-confirm-${idx}`}
                                onClick={() => confirmProposal(msg.id, prop)}
                              >
                                {t("Xác nhận tạo", "Confirm create")}
                              </Button>
                            </>
                          )}
                          {prop.status === "created" && (
                            <Badge variant="outline" data-testid={`b7-proposal-status-${idx}`} className="text-(--success)">
                              <CheckCircle2 size={11} className="mr-1" />
                              {t("Đã tạo", "Created")}
                            </Badge>
                          )}
                          {prop.status === "rejected" && (
                            <Badge variant="secondary" data-testid={`b7-proposal-status-${idx}`}>
                              {t("Đã từ chối", "Rejected")}
                            </Badge>
                          )}
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </>
            )}
          </div>
        ))}
      </div>

      <form
        onSubmit={(e) => {
          e.preventDefault();
          sendPrompt(input);
        }}
        className="flex items-center gap-2 border-t p-3"
      >
        <Input
          value={input}
          onChange={(e) => setInput(e.target.value)}
          placeholder={t("Hỏi về board hoặc yêu cầu chia task…", "Ask about the board or break down tasks…")}
          data-testid="b7-chat-input"
          className="h-9 text-xs"
        />
        {streamingId ? (
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-testid="b7-chat-cancel"
            onClick={() => cancelStream("Cancelled by user")}
          >
            <Square size={13} />
          </Button>
        ) : (
          <Button type="submit" size="sm" data-testid="b7-chat-send">
            <Send size={13} />
          </Button>
        )}
      </form>
    </aside>
  );
}
