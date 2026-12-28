import { useId, useState, type FormEvent } from "react";
import { ArrowUpRight, Command as CommandIcon, Copy, GitPullRequest, MoreHorizontal, Plus, Rocket, Trash2, Users, Wand2 } from "lucide-react";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Command, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList, CommandSeparator } from "@/components/ui/command";
import { Dialog, DialogClose, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle, DialogTrigger } from "@/components/ui/dialog";
import { DropdownMenu, DropdownMenuCheckboxItem, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu";
import { Field, FieldLabel } from "@/components/ui/field";
import { Input } from "@/components/ui/input";
import { Item, ItemActions, ItemContent, ItemDescription, ItemGroup, ItemMedia, ItemTitle } from "@/components/ui/item";
import { Sheet, SheetClose, SheetContent, SheetDescription, SheetFooter, SheetHeader, SheetTitle, SheetTrigger } from "@/components/ui/sheet";
import { Textarea } from "@/components/ui/textarea";
import { today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { teamMembers } from "./shared";

export function DemoCreateTask() {
  const { t, setTasks, notify } = useGallery();
  const [open, setOpen] = useState(false);
  const titleId = useId();

  function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const input = event.currentTarget.elements.namedItem("title");
    if (!(input instanceof HTMLInputElement)) return;
    const title = input.value.trim();
    if (!title) {
      input.setCustomValidity(t("Nhập tiêu đề công việc.", "Enter a task title."));
      input.reportValidity();
      return;
    }
    setTasks((tasks) => {
      const largestId = Math.max(209, ...tasks.map(({ id }) => Number(id.slice(2)) || 0));
      return [...tasks, { id: "T-" + (largestId + 1), title, en: title, column: "backlog", tag: "board", owner: "TL", priority: "medium", start: today, due: null }];
    });
    setOpen(false);
    notify("Đã tạo công việc trong hàng chờ.", "Created a task in the backlog.");
  }

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild><Button><Plus data-icon="inline-start" />{t("Tạo công việc", "Create task")}</Button></DialogTrigger>
      <DialogContent className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>{t("Tạo công việc", "Create task")}</DialogTitle>
          <DialogDescription>{t("Công việc mới sẽ xuất hiện trong hàng chờ.", "The new task will appear in the backlog.")}</DialogDescription>
        </DialogHeader>
        <form className="space-y-4" onSubmit={create}>
          <Field>
            <FieldLabel htmlFor={titleId}>{t("Tiêu đề", "Title")}</FieldLabel>
            <Input id={titleId} name="title" required maxLength={160} onInput={(event) => event.currentTarget.setCustomValidity("")} />
          </Field>
          <DialogFooter>
            <DialogClose asChild><Button type="button" variant="outline">{t("Huỷ", "Cancel")}</Button></DialogClose>
            <Button type="submit">{t("Tạo công việc", "Create task")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

function ReleaseDialog() {
  const { t, settings, setSettings, notify } = useGallery();
  const [open, setOpen] = useState(false);
  const scope = useId();

  function saveRelease(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const input = event.currentTarget.elements.namedItem("release");
    if (!(input instanceof HTMLInputElement)) return;
    const release = input.value.trim();
    if (!release) {
      input.setCustomValidity(t("Nhập tên bản phát hành.", "Enter a release name."));
      input.reportValidity();
      return;
    }
    const notes = String(new FormData(event.currentTarget).get("notes") ?? "").trim();
    setSettings((current) => ({ ...current, release, releaseNotes: notes }));
    setOpen(false);
    notify("Đã tạo bản phát hành demo " + release, "Created demo release " + release);
  }

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogTrigger asChild>
        <Button variant="outline"><Rocket data-icon="inline-start" />{t("Tạo bản phát hành", "Create release")}</Button>
      </DialogTrigger>
      <DialogContent className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <DialogHeader>
          <DialogTitle>{t("Tạo bản phát hành", "Create release")}</DialogTitle>
          <DialogDescription>{t("Lưu tên và ghi chú bản phát hành trong workspace demo.", "Save the release name and notes in the demo workspace.")}</DialogDescription>
        </DialogHeader>
        <form onSubmit={saveRelease} className="space-y-4">
          <Field>
            <FieldLabel htmlFor={scope + "-release"}>{t("Tên bản phát hành", "Release name")}</FieldLabel>
            <Input id={scope + "-release"} name="release" defaultValue={settings.release ?? "v0.24.0"} required maxLength={80} onInput={(event) => event.currentTarget.setCustomValidity("")} />
          </Field>
          <Field>
            <FieldLabel htmlFor={scope + "-notes"}>{t("Ghi chú", "Notes")}</FieldLabel>
            <Textarea id={scope + "-notes"} name="notes" rows={3} maxLength={1000} defaultValue={settings.releaseNotes} />
          </Field>
          <DialogFooter>
            <DialogClose asChild><Button type="button" variant="outline">{t("Huỷ", "Cancel")}</Button></DialogClose>
            <Button type="submit">{t("Tạo bản phát hành", "Create release")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}

function MembersSheet() {
  const { t, settings, setSettings, notify } = useGallery();
  const [open, setOpen] = useState(false);
  const [invites, setInvites] = useState<string[]>([]);
  const emailId = useId();

  function onOpenChange(next: boolean) {
    if (next) setInvites([]);
    setOpen(next);
  }

  function addInvite(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const input = event.currentTarget.elements.namedItem("email");
    if (!(input instanceof HTMLInputElement)) return;
    const email = input.value.trim().toLowerCase();
    if (!email || invites.includes(email) || settings.invites?.split(",").includes(email)) {
      input.setCustomValidity(t("Địa chỉ này đã có trong danh sách mời.", "That address is already on the invite list."));
      input.reportValidity();
      return;
    }
    setInvites((current) => [...current, email]);
    input.value = "";
    input.focus();
    notify("Đã thêm lời mời demo. Lưu để áp dụng.", "Demo invitation added. Save to apply it.");
  }

  function save() {
    setSettings((current) => ({ ...current, invites: [current.invites, ...invites].filter(Boolean).join(",") }));
    setOpen(false);
    notify("Đã lưu lời mời trong workspace demo.", "Saved invitations in the demo workspace.");
  }

  return (
    <Sheet open={open} onOpenChange={onOpenChange}>
      <SheetTrigger asChild>
        <Button variant="secondary"><Users data-icon="inline-start" />{t("Thành viên", "Members")}</Button>
      </SheetTrigger>
      <SheetContent side="left" className="data-[side=left]:w-[min(100vw,360px)] data-[side=left]:sm:max-w-[360px]">
        <SheetHeader>
          <SheetTitle>{t("Thành viên workspace", "Workspace members")}</SheetTitle>
          <SheetDescription>{t("Xem thành viên và mô phỏng lời mời.", "View members and simulate an invitation.")}</SheetDescription>
        </SheetHeader>
        <div className="min-h-0 space-y-4 overflow-y-auto px-4">
          <ItemGroup>
            {teamMembers.map((member) => (
              <Item key={member.initials} variant="outline" size="sm">
                <ItemMedia><Avatar className="size-8"><AvatarFallback className="bg-accent text-accent-foreground">{member.initials}</AvatarFallback></Avatar></ItemMedia>
                <ItemContent>
                  <ItemTitle>{member.name}</ItemTitle>
                  <ItemDescription>{member.initials.toLowerCase()}@example.test</ItemDescription>
                </ItemContent>
                <ItemActions><Badge variant="secondary">{t("Thành viên", "Member")}</Badge></ItemActions>
              </Item>
            ))}
          </ItemGroup>
          <form onSubmit={addInvite} className="space-y-2">
            <Field>
              <FieldLabel htmlFor={emailId}>{t("Email người được mời", "Invitee email")}</FieldLabel>
              <Input id={emailId} name="email" type="email" required maxLength={120} placeholder="demo@example.test" onInput={(event) => event.currentTarget.setCustomValidity("")} />
            </Field>
            <Button type="submit" variant="outline">{t("Mời thành viên", "Invite member")}</Button>
          </form>
          {[...(settings.invites?.split(",").filter(Boolean) ?? []), ...invites].map((email) => (
            <p className="wrap-anywhere text-sm" key={email}>{email} · {t("Lời mời demo", "Demo invitation")}</p>
          ))}
        </div>
        <SheetFooter className="flex-row flex-wrap justify-end">
          <SheetClose asChild><Button type="button" variant="outline">{t("Huỷ", "Cancel")}</Button></SheetClose>
          <Button type="button" disabled={!invites.length} onClick={save}>{t("Lưu thay đổi", "Save changes")}</Button>
        </SheetFooter>
      </SheetContent>
    </Sheet>
  );
}

export function DemoOverlays() {
  const { t, current, tasks, title, openTask, go, select, notify, settings, setSettings } = useGallery();
  const [commandOpen, setCommandOpen] = useState(false);
  const showClosed = settings.showClosed !== "no";
  const shownTasks = tasks.filter((task) => showClosed || task.column !== "done");
  const commandName = t("Bảng lệnh", "Command palette");
  const search = t("Tìm công việc hoặc PR", "Search tasks or PRs");

  return (
    <div className="flex flex-wrap items-center gap-2">
      <ReleaseDialog />
      <MembersSheet />
      <DropdownMenu>
        <DropdownMenuTrigger asChild>
          <Button variant="outline" size="icon-sm" aria-label={t("Thêm hành động", "More actions")}><MoreHorizontal /></Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="start">
          <DropdownMenuLabel>{t("Hành động công việc", "Task actions")}</DropdownMenuLabel>
          <DropdownMenuItem onSelect={() => { select("T-201"); go("triage"); }}>
            <ArrowUpRight data-icon="inline-start" /> {t("Xem PR #142", "View PR #142")}
          </DropdownMenuItem>
          <DropdownMenuItem onSelect={async () => {
            const link = new URL(window.location.href);
            link.hash = "detail";
            try {
              await navigator.clipboard.writeText(link.href);
              notify("Đã sao chép liên kết chi tiết.", "Copied the task detail link.");
            } catch {
              notify("Trình duyệt không cho phép sao chép liên kết.", "The browser blocked clipboard access.");
            }
          }}>
            <Copy data-icon="inline-start" /> {t("Sao chép liên kết chi tiết", "Copy detail link")}
          </DropdownMenuItem>
          <DropdownMenuSeparator />
          <DropdownMenuCheckboxItem checked={showClosed} onCheckedChange={(enabled) => setSettings((current) => ({ ...current, showClosed: enabled ? "yes" : "no" }))}>
            {t("Tìm cả công việc đã đóng", "Search closed tasks")}
          </DropdownMenuCheckboxItem>
          <DropdownMenuItem variant="destructive" onSelect={() => {
            setSettings((state) => ({ ...state, ["archived-" + current.id]: "yes" }));
            notify("Đã đánh dấu lưu trữ " + current.id, "Marked " + current.id + " as archived");
          }}>
            <Trash2 data-icon="inline-start" />{t("Lưu trữ công việc demo", "Archive demo task")}
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>

      <Dialog open={commandOpen} onOpenChange={setCommandOpen}>
        <DialogTrigger asChild><Button variant="outline"><CommandIcon data-icon="inline-start" />{commandName}</Button></DialogTrigger>
        <DialogContent className="max-h-[calc(100dvh-2rem)] grid-rows-[auto_minmax(0,1fr)_auto] overflow-hidden p-0" showCloseButton={false}>
          <DialogHeader className="px-4 pt-4">
            <DialogTitle>{commandName}</DialogTitle>
            <DialogDescription>{search}</DialogDescription>
          </DialogHeader>
          <Command className="min-h-0">
            <CommandInput aria-label={search} placeholder={search + "…"} />
            <CommandList>
              <CommandEmpty>{t("Không tìm thấy kết quả.", "No matching results.")}</CommandEmpty>
              <CommandGroup heading={t("Hành động", "Actions")}>
                <CommandItem onSelect={() => { setCommandOpen(false); go("triage"); }}>
                  <Wand2 /> {t("Mở phân tích AI", "Open AI triage")}
                </CommandItem>
                <CommandItem onSelect={() => { setCommandOpen(false); select("T-201"); go("triage"); }}>
                  <GitPullRequest /> PR #142 · CI #882
                </CommandItem>
              </CommandGroup>
              <CommandSeparator />
              <CommandGroup heading={t("Công việc", "Tasks")}>
                {shownTasks.map((task) => (
                  <CommandItem key={task.id} value={task.id + " " + title(task)} keywords={[task.title, task.en]} onSelect={() => {
                    setCommandOpen(false);
                    openTask(task.id);
                  }}>{task.id} · {title(task)}</CommandItem>
                ))}
              </CommandGroup>
            </CommandList>
          </Command>
          <DialogFooter className="mx-0 px-4">
            <DialogClose asChild><Button type="button" variant="outline">{t("Đóng", "Close")}</Button></DialogClose>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}
