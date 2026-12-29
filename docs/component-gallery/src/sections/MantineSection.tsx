import { ResponsiveContainer } from "recharts";
import { useState, type FormEvent } from "react";
import {
  Button as MButton,
  Group,
  Paper,
  SegmentedControl,
  Select as MSelect,
  Stack as MStack,
  Switch as MSwitch,
  Text as MText,
  Textarea as MTextarea,
  TextInput as MTextInput,
} from "@mantine/core";
import { DatePickerInput } from "@mantine/dates";
import { DonutChart, LineChart } from "@mantine/charts";
import { showNotification } from "@mantine/notifications";
import { spotlight } from "@mantine/spotlight";
import { Bell, CheckCircle2, CircleAlert, Command as CommandIcon } from "lucide-react";
import { today, type Priority, type Task } from "@/fixtures";
import { useGallery, type Language } from "@/gallery";
import { DemoCard, SectionShell } from "./shared";

const velocityData = [
  { month: 7, merged: 18, opened: 24 },
  { month: 8, merged: 22, opened: 21 },
  { month: 9, merged: 17, opened: 26 },
  { month: 10, merged: 25, opened: 23 },
  { month: 11, merged: 29, opened: 27 },
  { month: 12, merged: 21, opened: 19 },
];

const chartColors = [
  "var(--chart-1)",
  "var(--chart-2)",
  "var(--chart-3)",
  "var(--chart-4)",
  "var(--chart-5)",
  "var(--muted-foreground)",
];

function MantineTaskForm({ task }: { task: Task }) {
  const { lang, t, title, update, settings, setSettings, notify } = useGallery();
  const notesKey = "task-notes-" + task.id;
  const [draftTitles, setDraftTitles] = useState<Partial<Record<Language, string>>>({});
  const [draftPriority, setDraftPriority] = useState<Priority>();
  const [draftDue, setDraftDue] = useState<string | null>();
  const [draftNotes, setDraftNotes] = useState<string>();
  const [draftAutoTriage, setDraftAutoTriage] = useState<boolean>();
  const [draftDigest, setDraftDigest] = useState<string>();
  const [invalidTitle, setInvalidTitle] = useState(false);
  const due = draftDue === undefined ? task.due : draftDue;
  const workingTitle = draftTitles[lang] ?? title(task);

  function resetDraft() {
    setDraftTitles({});
    setDraftPriority(undefined);
    setDraftDue(undefined);
    setDraftNotes(undefined);
    setDraftAutoTriage(undefined);
    setDraftDigest(undefined);
    setInvalidTitle(false);
  }

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!workingTitle.trim() || Object.values(draftTitles).some((name) => !name.trim())) {
      setInvalidTitle(true);
      return;
    }
    const patch: Partial<Task> = {};
    if (draftTitles.vi !== undefined) patch.title = draftTitles.vi.trim();
    if (draftTitles.en !== undefined) patch.en = draftTitles.en.trim();
    if (draftPriority !== undefined) patch.priority = draftPriority;
    if (draftDue !== undefined) patch.due = draftDue;
    update(task.id, patch);
    setSettings((current) => ({
      ...current,
      ...(draftNotes !== undefined ? { [notesKey]: draftNotes.trim() } : {}),
      ...(draftAutoTriage !== undefined ? { autoTriage: draftAutoTriage ? "on" : "off" } : {}),
      ...(draftDigest !== undefined ? { digest: draftDigest } : {}),
    }));
    resetDraft();
    notify("Đã lưu " + task.id, "Saved " + task.id);
  }

  return (
    <form onSubmit={save} className="min-w-0">
      <MStack gap="md">
        <MTextInput
          label={t("Tiêu đề công việc", "Task title")}
          value={workingTitle}
          maxLength={160}
          required
          error={invalidTitle ? t("Nhập tiêu đề công việc", "Enter a task title") : undefined}
          onChange={(event) => {
            const value = event.currentTarget.value;
            setDraftTitles((current) => ({ ...current, [lang]: value }));
            setInvalidTitle(false);
          }}
        />
        <div className="grid gap-3 sm:grid-cols-2">
          <MSelect<Priority>
            label={t("Mức ưu tiên", "Priority")}
            data={[
              { value: "high", label: t("Cao", "High") },
              { value: "medium", label: t("Trung bình", "Medium") },
              { value: "low", label: t("Thấp", "Low") },
            ]}
            value={draftPriority ?? task.priority}
            onChange={(value) => {
              if (value) setDraftPriority(value);
            }}
            allowDeselect={false}
          />
          <DatePickerInput
            label={t("Hạn hoàn thành", "Deadline")}
            placeholder={t("Chọn ngày", "Choose date")}
            valueFormat={t("DD/MM/YYYY", "D MMM YYYY")}
            defaultDate={due ?? today}
            minDate={task.start}
            value={due}
            onChange={setDraftDue}
            clearable
            clearButtonProps={{ "aria-label": t("Xoá hạn hoàn thành", "Clear deadline") }}
            getDayAriaLabel={(day) =>
              new Intl.DateTimeFormat(lang === "vi" ? "vi-VN" : "en-GB", {
                dateStyle: "full",
                timeZone: "Asia/Ho_Chi_Minh",
              }).format(new Date(day + "T00:00:00+07:00"))
            }
            ariaLabels={{
              monthLevelControl: t("Chọn tháng", "Choose month"),
              yearLevelControl: t("Chọn năm", "Choose year"),
              previousMonth: t("Tháng trước", "Previous month"),
              nextMonth: t("Tháng sau", "Next month"),
              previousYear: t("Năm trước", "Previous year"),
              nextYear: t("Năm sau", "Next year"),
              previousDecade: t("Thập kỷ trước", "Previous decade"),
              nextDecade: t("Thập kỷ sau", "Next decade"),
            }}
          />
        </div>
        <MTextarea
          label={t("Ghi chú", "Notes")}
          placeholder={t("Mô tả ngắn…", "Add a brief description…")}
          value={draftNotes ?? settings[notesKey] ?? ""}
          onChange={(event) => setDraftNotes(event.currentTarget.value)}
          autosize
          minRows={2}
          maxRows={4}
        />
        <Group justify="space-between" gap="md">
          <MSwitch
            label={t("Tự động gắn nhãn bằng AI", "Auto-label with AI")}
            checked={draftAutoTriage ?? settings.autoTriage !== "off"}
            onChange={(event) => setDraftAutoTriage(event.currentTarget.checked)}
          />
          <SegmentedControl
            aria-label={t("Tần suất bản tin", "Digest frequency")}
            value={draftDigest ?? settings.digest ?? "weekly"}
            onChange={setDraftDigest}
            data={[
              { value: "daily", label: t("Mỗi ngày", "Daily") },
              { value: "weekly", label: t("Hàng tuần", "Weekly") },
              { value: "off", label: t("Tắt", "Off") },
            ]}
          />
        </Group>
        <Group justify="flex-end">
          <MButton type="button" variant="default" onClick={resetDraft}>
            {t("Huỷ", "Cancel")}
          </MButton>
          <MButton type="submit" style={{ color: "var(--primary-foreground)" }}>
            {t("Lưu công việc", "Save task")}
          </MButton>
        </Group>
      </MStack>
    </form>
  );
}

export function MantineSection() {
  const { lang, t, tasks, current, notices } = useGallery();
  const unread = notices.filter((notice) => !notice.read).length;
  const notifications = [
    {
      key: "success",
      action: t("Thông báo thành công", "Success notification"),
      title: t("Đã đồng bộ thành viên", "Members synced"),
      message: t(
        "Đã cập nhật quyền truy cập trong workspace demo.",
        "Access was updated in the demo workspace.",
      ),
      color: "var(--success, var(--foreground))",
      icon: CheckCircle2,
    },
    {
      key: "error",
      action: t("Thông báo lỗi", "Error notification"),
      title: t("Không thể kết nối GitHub", "GitHub connection failed"),
      message: t(
        "Kết nối demo đã hết hạn. Hãy thử kết nối lại.",
        "The demo connection has expired. Try reconnecting.",
      ),
      color: "var(--destructive)",
      icon: CircleAlert,
    },
    {
      key: "info",
      action: t("Thông báo thông tin", "Info notification"),
      title: t("Thông báo chưa đọc", "Unread notifications"),
      message: t("Số thông báo chưa đọc: ", "Unread count: ") + unread,
      color: "var(--primary)",
      icon: Bell,
    },
  ];
  const modules = Array.from(new Set(tasks.map((task) => task.tag)));
  const moduleLabels: Record<string, string> = {
    board: t("Bảng công việc", "Board"),
    ai: "AI",
    gitci: "Git/CI",
    ui: t("Giao diện", "Interface"),
    notify: t("Thông báo", "Notifications"),
    auth: t("Xác thực", "Authentication"),
  };
  const taskMix = modules.map((module, index) => ({
    name: moduleLabels[module] ?? module,
    value: tasks.filter((task) => task.tag === module).length,
    color: chartColors[index % chartColors.length],
  }));
  const month = new Intl.DateTimeFormat(lang === "vi" ? "vi-VN" : "en-GB", {
    month: "short",
    timeZone: "UTC",
  });
  const velocity = velocityData.map((row) => ({
    ...row,
    month: month.format(Date.UTC(2026, row.month - 1, 1)),
  }));

  return (
    <SectionShell
      id="mantine"
      title={t(
        "Mantine · Tìm kiếm, thông báo, form và biểu đồ",
        "Mantine · Search, notifications, forms, and charts",
      )}
      source="Mantine 9.9 · @mantine/*"
      description={t(
        "Tìm công việc, sửa thông tin và xem phân bố công việc Sprint 14.",
        "Find and edit tasks and see how Sprint 14 work is distributed.",
      )}
    >
      <div className="grid min-w-0 gap-4 xl:grid-cols-[minmax(0,1.1fr)_minmax(0,1fr)]">
        <DemoCard title={t("Spotlight và thông báo", "Spotlight and notifications")}>
          <div className="flex flex-wrap items-center gap-2">
            <MButton
              leftSection={<CommandIcon size={16} />}
              onClick={spotlight.open}
              style={{ color: "var(--primary-foreground)" }}
            >
              {t("Mở Spotlight", "Open Spotlight")}
            </MButton>
            {notifications.map(({ key, action, icon: Icon, ...notification }) => (
              <MButton
                key={key}
                variant="light"
                onClick={() =>
                  showNotification({
                    ...notification,
                    icon: <Icon size={18} />,
                    styles: {
                      root: { background: "var(--popover)", borderColor: "var(--border)" },
                      icon: { background: "var(--popover)", color: notification.color },
                      title: { color: "var(--popover-foreground)" },
                      description: { color: "var(--muted-foreground)" },
                    },
                    closeButtonProps: { "aria-label": t("Đóng thông báo", "Dismiss notification") },
                  })
                }
              >
                {action}
              </MButton>
            ))}
          </div>
          <p className="mt-3 text-sm text-muted-foreground">
            {t("Mở tìm kiếm bằng", "Open search with")}{" "}
            <kbd className="rounded border border-border bg-muted px-1.5 py-0.5 font-mono text-xs">
              Ctrl/⌘ K
            </kbd>
            .
          </p>
        </DemoCard>

        <DemoCard title={t("Sửa công việc", "Edit task")} hint={current.id}>
          <MantineTaskForm key={current.id} task={current} />
        </DemoCard>
      </div>

      <div className="grid min-w-0 gap-4 lg:grid-cols-[minmax(0,1.4fr)_minmax(0,1fr)]">
        <DemoCard
          title={t("PR mở và merge theo tháng", "Opened and merged PRs by month")}
          hint={t("Dữ liệu mẫu", "Sample data")}
        >
          {/* Size context keeps Mantine’s nested responsive charts measurable on first render. */}
          <ResponsiveContainer width="100%" height={260} initialDimension={{ width: 300, height: 260 }}>
            <LineChart
              h={260}
              data={velocity}
              dataKey="month"
              series={[
                { name: "opened", label: t("PR mở", "Opened PRs"), color: "var(--chart-3)" },
                { name: "merged", label: t("PR merge", "Merged PRs"), color: "var(--chart-1)" },
              ]}
              curveType="monotone"
              withLegend
              withDots={false}
              gridAxis="xy"
              yAxisProps={{ width: 28 }}
            />
          </ResponsiveContainer>
        </DemoCard>
        <DemoCard title={t("Công việc theo module", "Tasks by module")}>
          <Paper
            withBorder
            radius="md"
            p="md"
            className="flex min-w-0 flex-wrap items-center justify-center gap-x-5 gap-y-4"
          >
            <ResponsiveContainer width={176} height={176}>
              <DonutChart
                w={176}
                h={176}
                size={160}
                thickness={26}
                paddingAngle={2}
                className="shrink-0"
                data={taskMix}
                chartLabel={tasks.length || "0"}
                withTooltip={false}
                accessibilityLayer={false}
                inert
                strokeColor="var(--card)"
              />
            </ResponsiveContainer>
            <ul
              aria-label={t("Số công việc theo module", "Task count by module")}
              className="m-0 min-w-28 list-none space-y-1.5 p-0 text-sm"
            >
              {taskMix.map(({ name, value, color }) => (
                <li key={name} className="flex items-center gap-2">
                  <span
                    aria-hidden
                    className="size-2.5 shrink-0 rounded-full"
                    style={{ backgroundColor: color }}
                  />
                  <span className="grow">{name}</span>
                  <span className="tabular-nums">{value}</span>
                </li>
              ))}
            </ul>
          </Paper>
        </DemoCard>
      </div>

      <DemoCard title={t("Đồng bộ giao diện", "Shared theme")}>
        <MText size="sm" c="dimmed">
          {t(
            "Mantine dùng chung màu chữ, nền, viền và font Manrope với gallery.",
            "Mantine uses the gallery’s text, surface, and border colors and Manrope font.",
          )}
        </MText>
      </DemoCard>
    </SectionShell>
  );
}
