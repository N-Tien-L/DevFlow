import { toast } from "sonner";
import { BellRing, CheckCircle2, CircleAlert, Info, Loader2, Rocket, ShieldAlert, Sparkles } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import { DemoCard, SectionShell } from "./shared";

export function FeedbackSection() {
  const { t, current, notices, select, go } = useGallery();
  const unread = notices.filter((item) => !item.read).length;
  const examples = [
    {
      id: "success", kind: toast.success, Icon: CheckCircle2, color: "var(--success)",
      label: t("Thành công", "Success"), title: t("Đã lưu thay đổi", "Changes saved"), description: current.id,
    },
    {
      id: "error", kind: toast.error, Icon: CircleAlert, color: "var(--destructive)",
      label: t("Lỗi", "Error"), title: t("CI #882 thất bại", "CI #882 failed"),
      description: t("PR #142 · backend-test trả mã 1.", "PR #142 · backend-test exited with code 1."),
    },
    {
      id: "info", kind: toast.info, Icon: Info, color: "var(--primary)",
      label: t("Thông tin", "Info"), title: t("Đã kết nối lại realtime", "Realtime reconnected"),
      description: t("Bảng công việc đã đồng bộ.", "The board has been resynced."),
    },
    {
      id: "warning", kind: toast.warning, Icon: ShieldAlert, color: "var(--warning)",
      label: t("Cảnh báo", "Warning"), title: t("Sắp chạm hạn mức AI", "AI usage is near the limit"),
      description: t("Workspace demo đã dùng 92% hạn mức.", "The demo workspace has used 92% of its limit."),
    },
  ];

  return (
    <SectionShell
      id="feedback"
      title={t("Sonner · Phản hồi thao tác", "Sonner · Action feedback")}
      source="Sonner · shadcn sonner"
      description={t("Thử các thông báo giả lập trong workspace.", "Try the workspace’s simulated notifications.")}
    >
      <div className="grid min-w-0 gap-4 md:grid-cols-2">
        <DemoCard title={t("Các loại thông báo", "Notification types")}>
          <div className="flex flex-wrap items-center gap-2">
            {examples.map(({ id, kind, Icon, color, label, title, description }) => (
              <Button key={id} type="button" variant="outline" size="sm" onClick={() => kind(title, {
                description,
                icon: <Icon className="size-4" style={{ color }} aria-hidden />,
              })}>
                <Icon data-icon="inline-start" />{label}
              </Button>
            ))}
            <Button type="button" variant="outline" size="sm" onClick={() => {
              const id = toast.loading(t("Đang phân tích PR #142…", "Analyzing PR #142…"));
              window.setTimeout(() => {
                toast.success(t("Phân tích hoàn tất", "Analysis complete"), {
                  id,
                  description: t("Rủi ro cao · 2 đề xuất.", "High risk · 2 suggestions."),
                });
              }, 1400);
            }}>
              <Loader2 data-icon="inline-start" />
              {t("Đang tải → Thành công", "Loading → Success")}
            </Button>
          </div>
        </DemoCard>

        <DemoCard title={t("Thông báo có hành động", "Actionable notifications")}>
          <div className="flex flex-wrap items-center gap-2">
            <Button type="button" size="sm" onClick={() => toast(t("CI #882 cần xử lý", "CI #882 needs attention"), {
              description: t("Mở PR #142 trong phần phân tích CI.", "Open PR #142 in CI triage."),
              action: {
                label: t("Mở phân tích", "Open triage"),
                onClick: () => { select("T-201"); go("triage"); },
              },
              cancel: { label: t("Để sau", "Later"), onClick: () => undefined },
            })}>
              <Rocket data-icon="inline-start" />{t("Thông báo có nút mở", "Toast with action")}
            </Button>
            <Button type="button" variant="secondary" size="sm" onClick={() => toast.promise(
              new Promise<void>((resolve) => window.setTimeout(resolve, 1600)),
              {
                loading: t("Đang mô phỏng phân tích CI #882…", "Simulating analysis of CI #882…"),
                success: t("Đã nhận kết quả phân tích CI #882", "Received the analysis for CI #882"),
                error: t("Không thể phân tích CI #882", "Could not analyze CI #882"),
              },
            )}>
              <Sparkles data-icon="inline-start" />{t("Thông báo bất đồng bộ", "Promise toast")}
            </Button>
            <Button type="button" variant="outline" size="sm" onClick={() => toast(t("Thông báo chưa đọc", "Unread notifications"), {
              description: String(unread),
              action: { label: t("Mở hộp thư", "Open inbox"), onClick: () => go("notifications") },
            })}>
              <BellRing data-icon="inline-start" />{t("Thông báo thường", "Basic toast")}
            </Button>
          </div>
        </DemoCard>
      </div>
    </SectionShell>
  );
}
