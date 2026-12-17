import { lazy, Suspense, useEffect, useRef, useState } from "react";
import { ArrowDown, ArrowRight, Bot, Check, CheckCircle2, CircleAlert, FileCode2, FileText, ListChecks, Trash2 } from "lucide-react";
import {
  Attachment, AttachmentAction, AttachmentActions, AttachmentContent, AttachmentDescription, AttachmentMedia, AttachmentTitle,
} from "@/components/ui/attachment";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Bubble, BubbleContent } from "@/components/ui/bubble";
import { Button } from "@/components/ui/button";
import {
  CodeBlock, CodeBlockActions, CodeBlockContent, CodeBlockCopyButton, CodeBlockHeader, CodeBlockLine, CodeBlockTitle,
} from "@/components/ui/code-block";
import { Message, MessageAvatar, MessageContent, MessageFooter, MessageHeader } from "@/components/ui/message";
import {
  MessageScroller, MessageScrollerButton, MessageScrollerContent, MessageScrollerItem, MessageScrollerProvider, MessageScrollerViewport,
} from "@/components/ui/message-scroller";
import {
  Trace, TraceCollapsible, TraceCollapsibleContent, TraceCollapsibleTrigger, TraceDescription, TraceIcon, TraceLine, TraceTitle,
} from "@/components/ui/trace";
import { useGallery } from "@/gallery";
import { DemoCard, SectionShell } from "./shared";

const Highlight = lazy(() => import("./AiCodeHighlight")
  .then(({ AiCodeHighlight }) => ({ default: AiCodeHighlight }))
  .catch(() => ({ default: PlainCode })));

const patch = [
  "@@ reconnectBoard @@",
  "-  connect();",
  "+  await connect();",
  "   refreshBoard();",
];

const snippet = [
  "export async function reconnectBoard() {",
  "  await connect();",
  "  refreshBoard();",
  "}",
].join("\n");

const messages = [
  {
    id: "report",
    author: "Xuan Le",
    time: "09:18",
    vi: "CI #882 của PR #142 thất bại trên T-201. Sau khi STOMP kết nối lại, thẻ vừa kéo sang Đang làm quay về Chờ làm.",
    en: "CI #882 failed on PR #142 for T-201. After STOMP reconnects, the card moved to In progress returns to Backlog.",
  },
  {
    id: "diagnosis",
    author: "DevFlow AI",
    time: "09:18",
    vi: "Bài test chờ trạng thái Đang làm nhưng nhận Chờ làm. Board tải dữ liệu trước khi kết nối lại hoàn tất.",
    en: "The test expected In progress but received Backlog. The board refreshes before reconnection is complete.",
  },
  {
    id: "next-step",
    author: "Xuan Le",
    time: "09:19",
    vi: "Cần sửa và xác minh bước nào trước khi duyệt PR?",
    en: "What should we fix and verify before approving the PR?",
  },
  {
    id: "recommendation",
    author: "DevFlow AI",
    time: "09:19",
    vi: "Chờ kết nối STOMP hoàn tất rồi tải lại board. Chạy lại bài test và xác nhận T-201 vẫn nằm trong cột Đang làm.",
    en: "Wait for STOMP to reconnect before refreshing the board. Rerun the test and verify that T-201 stays in In progress.",
  },
];

const attachments = [
  { name: "board-sync.test.ts", icon: FileCode2, vi: "Bài test kết nối lại", en: "Reconnect regression test" },
  { name: "ci-882.log", icon: FileText, vi: "Nhật ký CI #882", en: "CI #882 log" },
  { name: "pr-142.diff", icon: FileText, vi: "Thay đổi của PR #142", en: "PR #142 changes" },
];

function ChatScroller() {
  const { t } = useGallery();
  const viewport = useRef<HTMLDivElement>(null);
  const region = t("Hội thoại về CI #882", "Conversation about CI #882");
  const jump = t("Cuộn đến cuối hội thoại", "Scroll to end of conversation");

  return (
    <div className="h-80 min-w-0 overflow-hidden rounded-xl border border-border bg-background">
      <MessageScrollerProvider defaultScrollPosition="end">
        <MessageScroller>
          <MessageScrollerViewport
            ref={viewport}
            role="region"
            aria-label={region}
            tabIndex={0}
            className="focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring"
          >
            <MessageScrollerContent className="gap-4 p-3 sm:p-4">
              {messages.map(({ id, author, time, vi, en }) => {
                const assistant = author === "DevFlow AI";
                return (
                  <MessageScrollerItem key={id} messageId={id}>
                    <Message align={assistant ? "start" : "end"} className="min-w-0">
                      <MessageAvatar className="size-8 items-center justify-center" aria-hidden="true">
                        {assistant ? (
                          <span className="grid size-8 place-items-center rounded-full bg-primary/15 text-primary"><Bot className="size-4" /></span>
                        ) : (
                          <Avatar className="size-8"><AvatarFallback className="bg-secondary text-xs text-secondary-foreground">XL</AvatarFallback></Avatar>
                        )}
                      </MessageAvatar>
                      <MessageContent className="min-w-0">
                        <MessageHeader>{author}<span className="ml-1.5 font-normal text-muted-foreground">· {time}</span></MessageHeader>
                        <Bubble align={assistant ? "start" : "end"} variant={assistant ? "muted" : "default"} className="min-w-0">
                          <BubbleContent className="wrap-break-word">{t(vi, en)}</BubbleContent>
                        </Bubble>
                        {!assistant && (
                          <MessageFooter><Check aria-hidden="true" className="size-3" /> {t("Đã gửi", "Sent")}</MessageFooter>
                        )}
                      </MessageContent>
                    </Message>
                  </MessageScrollerItem>
                );
              })}
            </MessageScrollerContent>
          </MessageScrollerViewport>
          <MessageScrollerButton
            direction="end"
            aria-label={jump}
            onClick={() => requestAnimationFrame(() => viewport.current?.focus({ preventScroll: true }))}
          >
            <ArrowDown aria-hidden="true" />
          </MessageScrollerButton>
        </MessageScroller>
      </MessageScrollerProvider>
    </div>
  );
}

function IncidentAttachments() {
  const { t, settings, setSettings } = useGallery();
  const [lastRemoved, setLastRemoved] = useState("");
  const buttons = useRef(new Map<string, HTMLButtonElement>());
  const fallback = useRef<HTMLParagraphElement>(null);
  const files = attachments.filter(({ name }) => settings["ai.attachment." + name] !== "removed");

  function remove(index: number) {
    const { name } = files[index];
    const next = files[index + 1] ?? files[index - 1];
    if (next) buttons.current.get(next.name)?.focus();
    else requestAnimationFrame(() => fallback.current?.focus());
    setSettings((previous) => ({ ...previous, ["ai.attachment." + name]: "removed" }));
    setLastRemoved(name);
  }

  return (
    <>
      {files.length ? (
        <ul className="grid min-w-0 gap-2">
          {files.map(({ name, icon: Icon, vi, en }, index) => (
            <li key={name} className="min-w-0">
              <Attachment className="w-full flex-nowrap">
                <AttachmentMedia variant="icon"><Icon aria-hidden="true" /></AttachmentMedia>
                <AttachmentContent className="min-w-0 flex-1">
                  <AttachmentTitle className="whitespace-normal wrap-break-word">{name}</AttachmentTitle>
                  <AttachmentDescription className="whitespace-normal">{t(vi, en)}</AttachmentDescription>
                </AttachmentContent>
                <AttachmentActions className="mr-2">
                  <AttachmentAction
                    ref={(button) => { if (button) buttons.current.set(name, button); else buttons.current.delete(name); }}
                    aria-label={t("Xóa tệp " + name, "Remove " + name)}
                    size="icon-sm"
                    onClick={() => remove(index)}
                  >
                    <Trash2 aria-hidden="true" />
                  </AttachmentAction>
                </AttachmentActions>
              </Attachment>
            </li>
          ))}
        </ul>
      ) : (
        <p ref={fallback} tabIndex={-1} className="rounded-sm text-sm text-muted-foreground focus-visible:outline-2 focus-visible:outline-ring">
          {t("Không còn tệp đính kèm.", "No attachments left.")}
        </p>
      )}
      <p role="status" className="sr-only">{lastRemoved ? t("Đã xóa " + lastRemoved, "Removed " + lastRemoved) : ""}</p>
    </>
  );
}

function PlainCode({ value, diff = false }: { value: string; diff?: boolean }) {
  return value.split("\n").map((line, index) => (
    <CodeBlockLine key={index} variant={diff && line.startsWith("+") ? "added" : diff && line.startsWith("-") ? "removed" : "default"}>
      {line}
    </CodeBlockLine>
  ));
}

function CodeSample({ diff = false }: { diff?: boolean }) {
  const { t } = useGallery();
  const container = useRef<HTMLDivElement>(null);
  const [visible, setVisible] = useState(false);
  const filename = diff ? "board-sync.diff" : "board-sync.ts";
  const value = diff ? patch.join("\n") : snippet;
  const plain = <PlainCode value={value} diff={diff} />;

  useEffect(() => {
    if (diff || !container.current) return;
    const observer = new IntersectionObserver(([entry]) => {
      if (!entry.isIntersecting) return;
      setVisible(true);
      observer.disconnect();
    });
    observer.observe(container.current);
    return () => observer.disconnect();
  }, [diff]);

  return (
    <CodeBlock ref={container} className="min-w-0">
      <CodeBlockHeader>
        <CodeBlockTitle><FileCode2 aria-hidden="true" />{filename}</CodeBlockTitle>
        <CodeBlockActions>
          <CodeBlockCopyButton
            value={value}
            copyLabel={t("Sao chép " + filename, "Copy " + filename)}
            copiedLabel={t("Đã sao chép", "Copied")}
            copyFailedLabel={t("Không thể sao chép.", "Could not copy.")}
          />
        </CodeBlockActions>
      </CodeBlockHeader>
      <CodeBlockContent
        role="region"
        lineNumbers
        aria-label={t("Nội dung " + filename, "Contents of " + filename)}
        className="focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring"
      >
        {visible ? <Suspense fallback={plain}><Highlight value={value} /></Suspense> : plain}
      </CodeBlockContent>
    </CodeBlock>
  );
}

export function AiSection() {
  const { t, select, go, comparing } = useGallery();
  return (
    <SectionShell
      id="ai"
      title={t("AI Elements · Phân tích lỗi CI", "AI Elements · CI failure review")}
      source="shadcn AI Elements"
      description={t("T-201 · PR #142 · CI #882 thất bại khi STOMP kết nối lại.", "T-201 · PR #142 · CI #882 failed during STOMP reconnect.")}
    >
      <div className="grid min-w-0 gap-4 lg:grid-cols-[minmax(0,1.25fr)_minmax(0,1fr)]">
        <DemoCard title={t("Hội thoại", "Conversation")} className="min-w-0">
          <ChatScroller />
        </DemoCard>
        <div className="grid min-w-0 gap-4">
          <DemoCard title={t("Các bước phân tích", "Analysis steps")} className="min-w-0">
            <Trace>
              <TraceLine>
                <TraceIcon><CheckCircle2 /></TraceIcon>
                <TraceTitle>{t("Đã đọc nhật ký CI #882", "Read the CI #882 log")}</TraceTitle>
              </TraceLine>
              <TraceLine status="error">
                <TraceIcon><CircleAlert /></TraceIcon>
                <TraceTitle>{t("Trạng thái T-201 bị khôi phục sai", "T-201 restored to the wrong status")}</TraceTitle>
              </TraceLine>
              <TraceCollapsible>
                <TraceCollapsibleTrigger>
                  <TraceLine>
                    <TraceIcon><ListChecks /></TraceIcon>
                    <TraceTitle>{t("Xem chẩn đoán", "Show diagnosis")}</TraceTitle>
                  </TraceLine>
                </TraceCollapsibleTrigger>
                <TraceCollapsibleContent>
                  <TraceDescription>{t("Board tải lại trước khi kết nối STOMP hoàn tất.", "The board refreshes before STOMP reconnects.")}</TraceDescription>
                </TraceCollapsibleContent>
              </TraceCollapsible>
            </Trace>
            <Button
              className="mt-3"
              size="sm"
              disabled={comparing}
              onClick={() => { select("T-201"); go("triage"); }}
            >
              {t("Mở phân tích CI #882", "Open CI #882 triage")}
              <ArrowRight data-icon="inline-end" />
            </Button>
          </DemoCard>
          <DemoCard title={t("Tệp đính kèm", "Attachments")} className="min-w-0">
            <IncidentAttachments />
          </DemoCard>
        </div>
      </div>
      <div className="grid min-w-0 gap-4 md:grid-cols-2">
        <DemoCard title={t("Mã đề xuất", "Suggested code")} className="min-w-0"><CodeSample /></DemoCard>
        <DemoCard title={t("So sánh thay đổi", "Patch diff")} className="min-w-0"><CodeSample diff /></DemoCard>
      </div>
    </SectionShell>
  );
}
