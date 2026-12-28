import { useEffect, useRef, useState } from "react";
import { CheckCircle2, MessageSquare, RefreshCw, Send, Square, SquarePen, X } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import { useGallery } from "@/gallery";
import { DemoOnly } from "../demo-mode";
import {
  buildGroundedReply,
  parseSafeMarkdown,
  type ChatMessageItem,
  type ProposedTaskItem,
} from "./model";

const MAX_MESSAGE = 2000;
const chatErrors: Record<string, readonly [string, string]> = {
  CONNECTION_LOST: ["Mất kết nối khi đang trả lời. Kết nối lại rồi thử lại.", "The connection dropped during the answer. Reconnect and try again."],
  WORKSPACE_ACCESS_DENIED: ["Bạn không có quyền truy cập workspace này.", "You do not have access to this workspace."],
  AUTHENTICATION_REQUIRED: ["Phiên đăng nhập đã hết hạn. Hãy đăng nhập lại.", "Your session expired. Sign in again."],
  AI_RATE_LIMITED: ["Bạn đã gửi quá nhiều yêu cầu. Đợi một lúc rồi thử lại.", "You sent too many requests. Wait a moment and try again."],
  AI_CHAT_STREAMS_LIMIT: ["Có quá nhiều câu trả lời đang chạy. Dừng bớt rồi thử lại.", "Too many answers are running. Stop one and try again."],
  AI_CHAT_BUSY: ["Trợ lý đang bận. Hãy thử lại sau giây lát.", "The assistant is busy. Try again shortly."],
  AI_CHAT_FAILED: ["Không xử lý được tin nhắn. Hãy thử lại.", "The message could not be processed. Try again."],
  AI_OUTPUT_INVALID: ["Câu trả lời không dùng được. Thử lại hoặc hỏi theo cách khác.", "The answer was not usable. Try again or rephrase."],
  AI_QUESTION_TOO_LONG: ["Câu hỏi về dự án tối đa 1.000 ký tự.", "Project questions can be up to 1,000 characters."],
};
const notRetryable = new Set(["WORKSPACE_ACCESS_DENIED", "AUTHENTICATION_REQUIRED", "AI_QUESTION_TOO_LONG"]);

export interface AiChatPanelProps {
  workspaceId: string;
  boardId: string;
  open: boolean;
  onClose: () => void;
  columns: { id: string; name: string }[];
  scopeLabel: string;
  readOnly?: boolean;
  onCreateTask?: (title: string, description: string, columnId: string) => string;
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
  columns,
  scopeLabel,
  readOnly = false,
  onCreateTask,
}: AiChatPanelProps) {
  const { t } = useGallery();
  const [messages, setMessages] = useState<ChatMessageItem[]>([]);
  const [input, setInput] = useState("");
  const [connection, setConnection] = useState<"connected" | "reconnecting" | "error">("connected");
  const [nextError, setNextError] = useState("");
  const [columnId, setColumnId] = useState("");
  const target = columns.some(column => column.id === columnId) ? columnId : columns[0]?.id ?? "";
  const overLimit = input.length > MAX_MESSAGE;
  const [streamingId, setStreamingId] = useState<string | null>(null);
  const inputRef = useRef<HTMLTextAreaElement>(null);
  const timerRef = useRef<number | null>(null);
  const streamTokenRef = useRef<number>(0);
  const reconnectRef = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(reconnectRef.current), []);

  function reconnect() {
    setConnection("reconnecting");
    reconnectRef.current = window.setTimeout(() => setConnection("connected"), 600);
  }

  // The server does not replay an answer to a new connection, so it fails and can be asked again.
  function disconnect() {
    failAnswer("CONNECTION_LOST");
    setConnection("error");
  }

  function stopTimer() {
    streamTokenRef.current += 1;
    if (timerRef.current !== null) window.clearInterval(timerRef.current);
    timerRef.current = null;
  }

  function failAnswer(code: string) {
    stopTimer();
    setMessages(previous => previous.map(message => message.status === "streaming" ? { ...message, status: "error", errorCode: code } : message));
    setStreamingId(null);
  }

  function newConversation() {
    stopTimer();
    setStreamingId(null);
    setMessages([]);
    inputRef.current?.focus();
  }

  function cancelStream() {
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
              }
            : m,
        ),
      );
      setStreamingId(null);
    }
  }

  // Another workspace starts a new conversation; late chunks of the old one are dropped.
  useEffect(() => {
    cancelStream();
    setMessages([]);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [workspaceId]);

  useEffect(() => () => cancelStream(), []); // eslint-disable-line react-hooks/exhaustive-deps

  function sendPrompt(text: string) {
    const trimmed = text.trim();
    if (!trimmed || trimmed.length > MAX_MESSAGE || connection !== "connected" || streamingId) return;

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
      question: trimmed,
      createdAt: new Date().toISOString(),
    };

    setMessages((prev) => [...prev, userMsg, assistantMsg]);
    setStreamingId(replyId);
    setInput("");
    if (nextError) {
      const code = nextError;
      setNextError("");
      timerRef.current = window.setTimeout(() => failAnswer(code), 200);
      return;
    }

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
    const title = prop.title.trim();
    if (prop.status !== "idle" || !title || !target || readOnly) return;
    const steps = (prop.checklist ?? []).map(step => `- [ ] ${step}`).join("\n");
    onCreateTask?.(title, [prop.description, steps].filter(Boolean).join("\n\n"), target);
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
          <span className="text-sm font-semibold">{t("AI Chat", "AI Chat")}</span>
          <span role="status" data-chat-connection={connection} className="flex items-center gap-1.5 text-xs text-muted-foreground">
            <span aria-hidden className={"size-2 rounded-full " + (connection === "connected" ? "bg-(--success)" : connection === "error" ? "bg-destructive" : "bg-(--warning)")}/>
            {connection === "connected" ? t("Sẵn sàng", "Ready") : connection === "error" ? t("Mất kết nối", "Disconnected") : t("Đang kết nối lại…", "Reconnecting…")}
          </span>
          {connection === "error" && <Button size="sm" variant="outline" onClick={reconnect}>{t("Kết nối lại", "Reconnect")}</Button>}
        </div>
        <Button variant="ghost" size="icon-sm" className="ml-auto" disabled={!messages.length} onClick={newConversation}
          aria-label={t("Cuộc trò chuyện mới", "New conversation")} title={t("Cuộc trò chuyện mới", "New conversation")}><SquarePen size={15}/></Button>
        <Button variant="ghost" size="icon-sm" onClick={onClose} aria-label={t("Đóng chat", "Close chat")}>
          <X size={15} />
        </Button>
      </div>

      <p className="border-b px-4 py-2 text-xs text-muted-foreground wrap-anywhere">{scopeLabel}</p>
      <div className="flex-1 space-y-3 overflow-y-auto p-3" data-testid="b7-chat-messages">
        {messages.length === 0 && <div className="space-y-2 text-sm">
          <p className="text-muted-foreground">{t("Hỏi về tiến độ và công việc của dự án. Công việc AI đề xuất chỉ được tạo khi bạn xác nhận.", "Ask about progress and tasks. Suggested tasks are created only after you confirm.")}</p>
          {[
            t("Dự án còn bao nhiêu công việc chưa hoàn thành?", "How many tasks are still open?"),
            t("Những công việc nào đang quá hạn?", "Which tasks are overdue?"),
            t("Chia task kiểm tra lại lỗi CI PR #142", "Break down a task to recheck the CI failure on PR #142"),
          ].map(prompt => <Button key={prompt} size="sm" variant="outline" className="h-auto min-h-9 w-full justify-start py-2 text-left whitespace-normal"
            disabled={connection !== "connected"} onClick={() => sendPrompt(prompt)}>{prompt}</Button>)}
        </div>}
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
                {(msg.content || msg.status === "streaming") && <SafeMarkdown content={msg.content || "…"} />}
                {msg.status === "cancelled" && (
                  <div className="flex items-center gap-2 pt-1 text-[11px] text-amber-700 dark:text-amber-400">
                    <span>{t("Đã dừng trả lời", "Answer stopped")}</span>
                    <Button
                      size="sm"
                      variant="ghost"
                      className="h-6 px-2 text-[11px]"
                      disabled={connection !== "connected" || !!streamingId}
                      onClick={() => sendPrompt(msg.question ?? "")}
                    >
                      <RefreshCw size={11} className="mr-1" />
                      {t("Thử lại", "Retry")}
                    </Button>
                  </div>
                )}
                {msg.status === "error" && <div role="alert" data-chat-error={msg.errorCode} className="space-y-1.5 text-xs text-destructive">
                  <p>{t(...(chatErrors[msg.errorCode ?? ""] ?? chatErrors.AI_CHAT_FAILED))}</p>
                  {!notRetryable.has(msg.errorCode ?? "") && <Button size="sm" variant="outline" data-chat-retry disabled={connection !== "connected" || !!streamingId}
                    onClick={() => sendPrompt(msg.question ?? "")}><RefreshCw size={12}/>{t("Thử lại", "Retry")}</Button>}
                </div>}
                {msg.proposals && msg.proposals.length > 0 && (
                  <div className="space-y-2 border-t pt-2">
                    {columns.length ? <label className="grid gap-1 text-xs font-medium">{t("Tạo vào cột", "Create in column")}
                      <select data-testid="b7-proposal-column" className="min-h-9 rounded-md border bg-background px-2" value={target} onChange={event => setColumnId(event.target.value)}>
                        {columns.map(column => <option key={column.id} value={column.id}>{column.name}</option>)}
                      </select>
                    </label> : <p className="text-xs">{t("Mở một board có ít nhất một cột để tạo công việc.", "Open a board with at least one column to create tasks.")}</p>}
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
                          maxLength={255}
                          aria-label={t("Tiêu đề công việc đề xuất", "Suggested task title")}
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
                                disabled={!prop.title.trim() || !target || readOnly}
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

      <DemoOnly><div data-chat-demo className="flex flex-wrap gap-2 border-t px-3 pt-2 text-xs">
        <Button size="sm" variant="ghost" onClick={disconnect}>{t("Mô phỏng mất kết nối", "Simulate disconnect")}</Button>
        <select aria-label={t("Lỗi mô phỏng cho câu hỏi tới", "Simulated error for the next question")} className="min-h-8 rounded-md border bg-background px-2" value={nextError} onChange={event => setNextError(event.target.value)}>
          <option value="">{t("Không mô phỏng lỗi", "No simulated error")}</option>
          {Object.keys(chatErrors).filter(code => code !== "CONNECTION_LOST").map(code => <option key={code}>{code}</option>)}
        </select>
      </div></DemoOnly>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          sendPrompt(input);
        }}
        className="flex items-end gap-2 border-t p-3"
      >
        <div className="min-w-0 flex-1">
          <Textarea ref={inputRef} rows={2} value={input} data-testid="b7-chat-input" className="max-h-32 min-h-11 text-sm"
            aria-label={t("Tin nhắn", "Message")} aria-invalid={overLimit}
            placeholder={connection === "connected" ? t("Hỏi về board hoặc yêu cầu chia việc…", "Ask about the board or break down a task…") : t("Đang chờ kết nối tới trợ lý…", "Waiting to connect to the assistant…")}
            onChange={event => setInput(event.target.value)}
            onKeyDown={event => {
              if (event.key !== "Enter" || event.shiftKey || event.nativeEvent.isComposing || event.keyCode === 229) return;
              event.preventDefault();
              sendPrompt(input);
            }}/>
          <span data-chat-count className={"text-xs tabular-nums " + (overLimit ? "text-destructive" : "text-muted-foreground")}>{input.length}/{MAX_MESSAGE}</span>
        </div>
        {streamingId ? (
          <Button
            type="button"
            size="sm"
            variant="outline"
            data-testid="b7-chat-cancel"
            aria-label={t("Dừng trả lời", "Stop answering")}
            onClick={() => cancelStream()}
          >
            <Square size={13} />
          </Button>
        ) : (
          <Button type="submit" size="sm" data-testid="b7-chat-send" aria-label={t("Gửi", "Send")} disabled={!input.trim() || overLimit || connection !== "connected"}>
            <Send size={13} />
          </Button>
        )}
      </form>
    </aside>
  );
}
