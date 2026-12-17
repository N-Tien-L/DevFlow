import { useId, useRef, useState, type FormEvent } from "react";
import { enGB, vi } from "react-day-picker/locale";
import { AlertTriangle, ArrowUpRight, Bell, CalendarDays, CheckCircle2, ChevronRight, CircleAlert, GitBranch, GitPullRequest, Info, Paperclip, Search, Settings, ShieldCheck, Trash2, X } from "lucide-react";
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Avatar, AvatarFallback, AvatarGroup } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import { Breadcrumb, BreadcrumbItem, BreadcrumbLink, BreadcrumbList, BreadcrumbPage, BreadcrumbSeparator } from "@/components/ui/breadcrumb";
import { Button } from "@/components/ui/button";
import { Calendar } from "@/components/ui/calendar";
import { Checkbox } from "@/components/ui/checkbox";
import { ContextMenu, ContextMenuContent, ContextMenuItem, ContextMenuLabel, ContextMenuSeparator, ContextMenuTrigger } from "@/components/ui/context-menu";
import { Empty, EmptyContent, EmptyDescription, EmptyHeader, EmptyMedia, EmptyTitle } from "@/components/ui/empty";
import { Field, FieldDescription, FieldError, FieldGroup, FieldLabel } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { InputGroup, InputGroupAddon, InputGroupButton, InputGroupInput } from "@/components/ui/input-group";
import { Item, ItemActions, ItemContent, ItemDescription, ItemGroup, ItemMedia, ItemTitle } from "@/components/ui/item";
import { Kbd, KbdGroup } from "@/components/ui/kbd";
import { Label } from "@/components/ui/label";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { Progress } from "@/components/ui/progress";
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select";
import { Separator } from "@/components/ui/separator";
import { Skeleton } from "@/components/ui/skeleton";
import { Spinner } from "@/components/ui/spinner";
import { Switch } from "@/components/ui/switch";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Textarea } from "@/components/ui/textarea";
import { ToggleGroup, ToggleGroupItem } from "@/components/ui/toggle-group";
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip";
import { today, type Priority, type Task } from "@/fixtures";
import { useGallery, type Language } from "@/gallery";
import { DemoCreateTask, DemoOverlays } from "./ShadcnOverlays";
import { DemoCard, SectionShell, teamMembers } from "./shared";

function ShadcnTaskForm({ task }: { task: Task }) {
  const { lang, t, title, update, settings, setSettings, notify } = useGallery();
  const scope = useId();
  const searchInput = useRef<HTMLInputElement>(null);
  const saveButton = useRef<HTMLButtonElement>(null);
  const [draftTitles, setDraftTitles] = useState<Partial<Record<Language, string>>>({});
  const [query, setQuery] = useState("");
  const [draftOwner, setDraftOwner] = useState<string>();
  const [draftPriority, setDraftPriority] = useState<Priority>();
  const [repo, setRepo] = useState(settings["repo-" + task.id] ?? "devflow");
  const [checkedRepo, setCheckedRepo] = useState(false);
  const invalidRepo = checkedRepo && repo.trim() !== "devflow";
  const matchingMembers = teamMembers.filter(({ name, initials }) => (name + " " + initials).toLowerCase().includes(query.trim().toLowerCase()));
  const attachmentKey = "attachment-" + task.id;
  const hasAttachment = settings[attachmentKey] !== "removed";

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setCheckedRepo(true);
    if (repo.trim() !== "devflow") return;
    const input = event.currentTarget.elements.namedItem("title");
    if (!(input instanceof HTMLInputElement)) return;
    const name = input.value.trim();
    if (!name || Object.values(draftTitles).some((value) => !value.trim())) {
      input.setCustomValidity(t("Nhập tiêu đề công việc.", "Enter a task title."));
      input.reportValidity();
      return;
    }
    const description = String(new FormData(event.currentTarget).get("description") ?? "").trim();
    update(task.id, {
      title: draftTitles.vi?.trim() ?? task.title,
      en: draftTitles.en?.trim() ?? task.en,
      ...(draftPriority !== undefined ? { priority: draftPriority } : {}),
      ...(draftOwner !== undefined ? { owner: draftOwner } : {}),
    });
    setDraftTitles({});
    setDraftPriority(undefined);
    setDraftOwner(undefined);
    setSettings((current) => ({ ...current, ["repo-" + task.id]: repo.trim(), ["task-notes-" + task.id]: description }));
    notify("Đã lưu " + task.id, "Saved " + task.id);
  }

  return (
    <form className="min-w-0 space-y-4" onSubmit={save}>
      <FieldGroup>
        <div className="grid gap-4 sm:grid-cols-2">
          <Field>
            <FieldLabel htmlFor={scope + "-title"}>{t("Tiêu đề công việc", "Task title")}</FieldLabel>
            <Input id={scope + "-title"} name="title" value={draftTitles[lang] ?? title(task)} required maxLength={160} onChange={(event) => {
              const value = event.currentTarget.value;
              event.currentTarget.setCustomValidity("");
              setDraftTitles((current) => ({ ...current, [lang]: value }));
            }} />
          </Field>
          <Field data-invalid={invalidRepo || undefined}>
            <FieldLabel htmlFor={scope + "-repo"}>{t("Kho mã", "Repository")}</FieldLabel>
            <Input id={scope + "-repo"} aria-invalid={invalidRepo} aria-describedby={scope + "-repo-description"} value={repo} placeholder="devflow"
              onChange={(event) => { setRepo(event.currentTarget.value); setCheckedRepo(false); }} />
            {invalidRepo
              ? <FieldError id={scope + "-repo-description"}>{t("Kho mã này chưa được kết nối. Dùng devflow.", "This repository is disconnected. Use devflow.")}</FieldError>
              : <FieldDescription id={scope + "-repo-description"}>{t("Kho mã demo: devflow", "Demo repository: devflow")}</FieldDescription>}
          </Field>
        </div>
        <div className="grid min-w-0 gap-4 sm:grid-cols-2">
          <Field>
            <FieldLabel htmlFor={scope + "-priority"}>{t("Mức ưu tiên", "Priority")}</FieldLabel>
            <Select value={draftPriority ?? task.priority} onValueChange={(value) => {
              if (value === "high" || value === "medium" || value === "low") setDraftPriority(value);
            }}>
              <SelectTrigger id={scope + "-priority"} className="w-full"><SelectValue /></SelectTrigger>
              <SelectContent>
                <SelectItem value="high">{t("Cao", "High")}</SelectItem>
                <SelectItem value="medium">{t("Trung bình", "Medium")}</SelectItem>
                <SelectItem value="low">{t("Thấp", "Low")}</SelectItem>
              </SelectContent>
            </Select>
          </Field>
          <Field>
            <FieldLabel htmlFor={scope + "-owner"}>{t("Người phụ trách", "Assignee")}</FieldLabel>
            <InputGroup>
              <InputGroupAddon><Search aria-hidden /></InputGroupAddon>
              <InputGroupInput ref={searchInput} id={scope + "-owner"} placeholder={t("Tìm thành viên…", "Find a member…")} value={query} onChange={(event) => setQuery(event.currentTarget.value)} />
              <InputGroupAddon align="inline-end">
                <InputGroupButton type="button" size="icon-xs" aria-label={t("Xoá tìm kiếm", "Clear search")} disabled={!query} onClick={() => { setQuery(""); searchInput.current?.focus(); }}>
                  <X />
                </InputGroupButton>
              </InputGroupAddon>
            </InputGroup>
            <div role="group" aria-label={t("Chọn người phụ trách", "Choose an assignee")} className="flex flex-wrap gap-1">
              {matchingMembers.map((member) => (
                <Button key={member.initials} type="button" size="xs" variant="outline" aria-pressed={(draftOwner ?? task.owner) === member.initials}
                  className="aria-pressed:bg-accent aria-pressed:text-accent-foreground" onClick={() => setDraftOwner(member.initials)}>{member.name}</Button>
              ))}
              {!matchingMembers.length && <p role="status" className="text-sm text-muted-foreground">{t("Không tìm thấy thành viên.", "No matching members.")}</p>}
            </div>
          </Field>
        </div>
        <Field>
          <FieldLabel htmlFor={scope + "-description"}>{t("Mô tả", "Description")}</FieldLabel>
          <Textarea id={scope + "-description"} name="description" rows={3} maxLength={1000}
            defaultValue={settings["task-notes-" + task.id]} placeholder={t("Thêm ngữ cảnh hoặc liên kết tới PR…", "Add context or a pull request link…")} />
        </Field>
      </FieldGroup>
      <Separator />
      <div className="flex flex-wrap items-center gap-x-4 gap-y-3">
        <Label className="flex items-center gap-2 font-normal"><Checkbox checked={settings.autoAssign !== "off"} onCheckedChange={(value) => setSettings((state) => ({ ...state, autoAssign: value === true ? "on" : "off" }))} />{t("Tự phân công", "Auto-assign")}</Label>
        <Label className="flex items-center gap-2 font-normal"><Checkbox checked={settings.assignReviewer === "on"} onCheckedChange={(value) => setSettings((state) => ({ ...state, assignReviewer: value === true ? "on" : "off" }))} />{t("Chỉ định người duyệt", "Assign reviewer")}</Label>
        <Label className="flex items-center gap-2 font-normal"><Switch size="sm" checked={settings.realtime !== "off"} onCheckedChange={(value) => setSettings((state) => ({ ...state, realtime: value ? "on" : "off" }))} />{t("Đồng bộ trực tiếp", "Realtime sync")}</Label>
        <Label className="flex items-center gap-2 font-normal"><Switch size="sm" checked={settings.emailDigest === "on"} onCheckedChange={(value) => setSettings((state) => ({ ...state, emailDigest: value ? "on" : "off" }))} />{t("Bản tin email", "Email digest")}</Label>
        <ToggleGroup aria-label={t("Khoảng thời gian", "Time interval")} type="single" value={settings.interval ?? "week"} size="sm"
          onValueChange={(value) => { if (value) setSettings((state) => ({ ...state, interval: value })); }}>
          <ToggleGroupItem value="day">{t("Ngày", "Day")}</ToggleGroupItem>
          <ToggleGroupItem value="week">{t("Tuần", "Week")}</ToggleGroupItem>
          <ToggleGroupItem value="month">{t("Tháng", "Month")}</ToggleGroupItem>
        </ToggleGroup>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2 text-sm">
          {hasAttachment ? <>
            <Paperclip className="size-4" aria-hidden /><span>demo-checks.txt</span>
            <Button type="button" size="icon-sm" variant="ghost" aria-label={t("Xoá tệp đính kèm demo-checks.txt", "Remove attachment demo-checks.txt")} onClick={() => {
              setSettings((state) => ({ ...state, [attachmentKey]: "removed" }));
              notify("Đã xoá tệp đính kèm.", "Attachment removed.");
              saveButton.current?.focus();
            }}><Trash2 className="text-destructive" /></Button>
          </> : <span className="text-muted-foreground">{t("Không có tệp đính kèm", "No attachments")}</span>}
        </div>
        <Button ref={saveButton} type="submit">{t("Lưu công việc", "Save task")}</Button>
      </div>
    </form>
  );
}

function DeadlinePopover() {
  const { lang, t, current, date, update } = useGallery();
  const [open, setOpen] = useState(false);
  const selected = current.due ? new Date(current.due + "T12:00:00") : undefined;

  function setDeadline(day: Date | undefined) {
    const due = day
      ? [day.getFullYear(), String(day.getMonth() + 1).padStart(2, "0"), String(day.getDate()).padStart(2, "0")].join("-")
      : null;
    update(current.id, { due });
    setOpen(false);
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button variant="outline" size="sm" className="h-auto whitespace-normal text-left">
          <CalendarDays data-icon="inline-start" />{t("Hạn hoàn thành: ", "Deadline: ")}{date(current.due)}
        </Button>
      </PopoverTrigger>
      <PopoverContent align="start" className="w-auto max-w-[calc(100vw-2rem)] p-0">
        <Calendar
          mode="single" locale={lang === "vi" ? vi : enGB}
          today={new Date(today + "T12:00:00")}
          defaultMonth={selected ?? new Date(today + "T12:00:00")}
          selected={selected} onSelect={setDeadline}
          disabled={{ before: new Date(current.start + "T12:00:00") }}
          autoFocus className="rounded-lg"
        />
        <div className="border-t border-border p-2">
          <Button type="button" size="sm" variant="ghost" disabled={!current.due} onClick={() => setDeadline(undefined)}>
            {t("Xoá hạn hoàn thành", "Clear deadline")}
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}

export function ShadcnSection() {
  const { t, tasks, current, title, status, go, openTask, settings, setSettings, notify } = useGallery();
  const completed = tasks.filter((task) => task.column === "done").length;
  const progress = tasks.length ? Math.round(completed * 100 / tasks.length) : 0;
  const archived = settings["archived-" + current.id] === "yes";

  return (
    <SectionShell id="shadcn" title={t("shadcn/ui · Thành phần cơ bản", "shadcn/ui · Interface primitives")} source="shadcn/ui · radix-nova"
      description={t("Thử điều khiển biểu mẫu, lịch, menu và hộp thoại bằng dữ liệu Sprint 14.", "Try forms, scheduling, menus, and dialogs with Sprint 14 data.")}>
      <div className="grid gap-4 lg:grid-cols-2">
        <DemoCard title={t("Nút, nhãn và tiến độ", "Buttons, badges, and progress")}>
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-2">
              <DemoCreateTask />
              <Button variant="secondary" onClick={() => go("backlog")}>{t("Danh sách", "Backlog")}</Button>
              <Button variant="outline" onClick={() => go("board")}>{t("Bảng công việc", "Board")}</Button>
              <Button variant="ghost" onClick={() => go("calendar")}>{t("Lịch", "Calendar")}</Button>
              <Button variant="destructive" onClick={() => {
                setSettings((state) => ({ ...state, ["archived-" + current.id]: archived ? "no" : "yes" }));
                notify((archived ? "Đã khôi phục " : "Đã lưu trữ demo ") + current.id, (archived ? "Restored " : "Archived in the demo: ") + current.id);
              }}><Trash2 data-icon="inline-start" />{archived ? t("Khôi phục", "Restore") : t("Lưu trữ demo", "Archive demo task")}</Button>
              <Button variant="link" onClick={() => openTask(current.id)}>{t("Xem chi tiết", "View details")}</Button>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Button size="xs" variant="outline" disabled>{t("Rất nhỏ", "Extra small")}</Button>
              <Button size="sm" variant="outline" disabled>{t("Nhỏ", "Small")}</Button>
              <Button size="lg" variant="outline" disabled>{t("Lớn", "Large")}</Button>
              <Tooltip>
                <TooltipTrigger asChild><Button size="icon-sm" variant="outline" aria-label={t("Cài đặt", "Settings")} onClick={() => go("settings")}><Settings /></Button></TooltipTrigger>
                <TooltipContent>{t("Cài đặt workspace", "Workspace settings")}</TooltipContent>
              </Tooltip>
              <Tooltip>
                <TooltipTrigger asChild><Button size="icon-sm" variant="secondary" aria-label={t("Thông báo", "Notifications")} onClick={() => go("notifications")}><Bell /></Button></TooltipTrigger>
                <TooltipContent>{t("Mở hộp thư", "Open inbox")}</TooltipContent>
              </Tooltip>
              <Button disabled><Spinner />{t("Đang lưu", "Saving")}</Button>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Badge>{status(current.column)}</Badge><Badge variant="secondary">Backend</Badge>
              <Badge variant="destructive"><CircleAlert data-icon="inline-start" />{t("CI thất bại", "CI failed")}</Badge>
              <Badge variant="outline">{settings.release ?? "v0.24.1"}</Badge>
              <Badge variant="ghost">{t("Bản nháp", "Draft")}</Badge>
              <Badge variant="secondary" className="gap-1.5"><span className="size-1.5 rounded-full bg-[var(--success,var(--foreground))]" aria-hidden />{t("Đã merge", "Merged")}</Badge>
            </div>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="space-y-1.5">
                <div className="flex justify-between text-xs"><span>{t("Tiến độ Sprint 14", "Sprint 14 progress")}</span><span>{progress}%</span></div>
                <Progress value={progress} aria-label={t("Tiến độ Sprint 14", "Sprint 14 progress")} aria-valuenow={progress} />
              </div>
              <div className="space-y-1.5">
                <div className="flex justify-between text-xs"><span>{t("Độ phủ kiểm thử mẫu", "Sample test coverage")}</span><span>84%</span></div>
                <Progress value={84} aria-label={t("Độ phủ kiểm thử mẫu", "Sample test coverage")} aria-valuenow={84} />
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-3 text-sm text-muted-foreground">
              <span className="inline-flex items-center gap-1.5"><KbdGroup><Kbd>Ctrl/⌘</Kbd><Kbd>K</Kbd></KbdGroup>{t("Bảng lệnh", "Command palette")}</span>
              <span className="inline-flex items-center gap-1.5"><Spinner className="size-3.5" />{t("Mẫu tải", "Loading sample")}</span>
              <Skeleton aria-hidden className="h-4 w-28" />
            </div>
          </div>
        </DemoCard>

        <DemoCard title={t("Trường nhập và điều khiển biểu mẫu", "Fields and form controls")} hint={current.id}>
          <ShadcnTaskForm key={current.id} task={current} />
        </DemoCard>
      </div>

      <div className="grid gap-4 lg:grid-cols-3">
        <DemoCard title={t("Hộp thoại, bảng trượt và menu", "Dialog, sheet, and menu")}><DemoOverlays /></DemoCard>
        <DemoCard title={t("Lịch, tooltip, menu ngữ cảnh và cảnh báo", "Calendar, tooltip, context menu, and alerts")}>
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-2">
              <DeadlinePopover />
              <Tooltip>
                <TooltipTrigger asChild><Button variant="ghost" size="icon-sm" aria-label={t("Trạng thái đồng bộ", "Sync status")} onClick={() => notify("Đã đồng bộ workspace demo.", "The demo workspace is synced.")}><Info /></Button></TooltipTrigger>
                <TooltipContent>{t("Trạng thái đồng bộ", "Sync status")}</TooltipContent>
              </Tooltip>
              <AvatarGroup role="group" className="ml-auto" aria-label={t("Thành viên workspace", "Workspace members")}>
                {teamMembers.map((member) => (
                  <Avatar key={member.initials} className="size-7" title={member.name}>
                    <AvatarFallback className="bg-accent text-[11px] text-accent-foreground">{member.initials}</AvatarFallback>
                  </Avatar>
                ))}
              </AvatarGroup>
            </div>
            <ContextMenu>
              <ContextMenuTrigger asChild>
                <button type="button" onClick={() => openTask(current.id)} className="w-full rounded-lg border border-dashed border-border bg-muted/30 p-3 text-left text-sm outline-none hover:bg-muted focus-visible:ring-2 focus-visible:ring-ring">
                  <span className="block wrap-anywhere font-medium">{current.id} · {title(current)}</span>
                  <span className="text-xs text-muted-foreground">{t("Chuột phải hoặc Shift+F10 để mở menu", "Right-click or press Shift+F10 for the menu")}</span>
                </button>
              </ContextMenuTrigger>
              <ContextMenuContent>
                <ContextMenuLabel>{t("Hành động công việc", "Task actions")}</ContextMenuLabel>
                <ContextMenuItem onSelect={() => openTask(current.id)}><ArrowUpRight data-icon="inline-start" />{t("Mở chi tiết", "View details")}</ContextMenuItem>
                <ContextMenuItem onSelect={() => notify("Đã mô phỏng tạo nhánh cho " + current.id, "Simulated creating a branch for " + current.id)}>
                  <GitBranch data-icon="inline-start" />{t("Mô phỏng tạo nhánh", "Simulate branch creation")}
                </ContextMenuItem>
                <ContextMenuItem onSelect={() => notify("Người phụ trách " + current.id + ": " + current.owner, "Assignee for " + current.id + ": " + current.owner)}>
                  <Bell data-icon="inline-start" />{t("Xem người phụ trách", "View assignee")}
                </ContextMenuItem>
                <ContextMenuSeparator />
                <ContextMenuItem variant="destructive" onSelect={() => {
                  setSettings((state) => ({ ...state, ["archived-" + current.id]: "yes" }));
                  notify("Đã lưu trữ demo " + current.id, "Archived in the demo: " + current.id);
                }}><Trash2 data-icon="inline-start" />{t("Lưu trữ demo", "Archive demo task")}</ContextMenuItem>
              </ContextMenuContent>
            </ContextMenu>
            <Alert>
              <ShieldCheck />
              <AlertTitle>{t("Log có mã truy vết", "Logs include a correlation ID")}</AlertTitle>
              <AlertDescription>{t("Mẫu log của webhook, bảng và CI dùng cùng mã truy vết.", "Sample webhook, board, and CI logs use the same correlation ID.")}</AlertDescription>
            </Alert>
            <Alert variant="destructive">
              <AlertTriangle />
              <AlertTitle>{t("Sắp chạm hạn mức", "Approaching usage limit")}</AlertTitle>
              <AlertDescription>{t("Workspace demo đã dùng 92% hạn mức AI.", "The demo workspace has used 92% of its AI limit.")}</AlertDescription>
            </Alert>
          </div>
        </DemoCard>

        <DemoCard title={t("Tab, trạng thái trống và điều hướng", "Tabs, empty state, and breadcrumbs")}>
          <div className="space-y-4">
            <Breadcrumb aria-label={t("Đường dẫn", "Breadcrumb")}>
              <BreadcrumbList>
                <BreadcrumbItem><BreadcrumbLink asChild><button type="button" onClick={() => go("dashboard")}>{t("Workspace", "Workspace")}</button></BreadcrumbLink></BreadcrumbItem>
                <BreadcrumbSeparator />
                <BreadcrumbItem><BreadcrumbLink asChild><button type="button" onClick={() => go("board")}>DevFlow</button></BreadcrumbLink></BreadcrumbItem>
                <BreadcrumbSeparator />
                <BreadcrumbItem><BreadcrumbPage>{t("Hộp thư", "Inbox")}</BreadcrumbPage></BreadcrumbItem>
              </BreadcrumbList>
            </Breadcrumb>
            <Tabs defaultValue="inbox">
              <TabsList variant="line" aria-label={t("Hộp thư demo", "Demo inbox")}>
                <TabsTrigger value="inbox">{t("Hộp thư", "Inbox")}</TabsTrigger>
                <TabsTrigger value="mentions">{t("Nhắc đến", "Mentions")}</TabsTrigger>
                <TabsTrigger value="ci">CI</TabsTrigger>
              </TabsList>
              <TabsContent value="inbox" className="pt-1">
                <ItemGroup>
                  <Item role="listitem" variant="outline" size="sm">
                    <ItemMedia variant="icon"><GitPullRequest /></ItemMedia>
                    <ItemContent><ItemTitle>{t("PR #142 cần duyệt", "PR #142 needs review")}</ItemTitle><ItemDescription>{t("CI #882 · nhánh develop", "CI #882 · develop branch")}</ItemDescription></ItemContent>
                    <ItemActions><Button variant="ghost" size="icon-sm" aria-label={t("Mở phân tích CI", "Open CI triage")} onClick={() => go("triage")}><ChevronRight /></Button></ItemActions>
                  </Item>
                  <Item role="listitem" variant="outline" size="sm">
                    <ItemMedia variant="icon"><CircleAlert /></ItemMedia>
                    <ItemContent><ItemTitle>{t("CI #882 thất bại", "CI #882 failed")}</ItemTitle><ItemDescription>backend-test · {t("mã thoát 1", "exit code 1")}</ItemDescription></ItemContent>
                    <ItemActions><Badge variant="secondary">{t("Mới", "New")}</Badge></ItemActions>
                  </Item>
                </ItemGroup>
              </TabsContent>
              <TabsContent value="mentions" className="pt-1"><p className="text-sm text-muted-foreground">{t("Không có lượt nhắc đến.", "No mentions.")}</p></TabsContent>
              <TabsContent value="ci" className="pt-1">
                <Empty className="border border-dashed p-5">
                  <EmptyHeader>
                    <EmptyMedia variant="icon"><CheckCircle2 /></EmptyMedia>
                    <EmptyTitle>{t("Không có lỗi CI mới", "No new CI failures")}</EmptyTitle>
                    <EmptyDescription>{t("Bộ lọc chỉ chứa lỗi chưa xem của hôm nay.", "This filter includes only today’s unread failures.")}</EmptyDescription>
                  </EmptyHeader>
                  <EmptyContent><Button size="sm" variant="outline" onClick={() => go("triage")}>{t("Xem lịch sử CI", "View CI history")}</Button></EmptyContent>
                </Empty>
              </TabsContent>
            </Tabs>
          </div>
        </DemoCard>
      </div>
    </SectionShell>
  );
}
