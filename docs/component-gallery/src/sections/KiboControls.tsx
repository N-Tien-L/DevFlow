import { Check, Plus } from "lucide-react";
import { useRef, useState } from "react";
import { Tags, TagsContent, TagsEmpty, TagsInput, TagsItem, TagsList, TagsTrigger, TagsValue } from "@/components/kibo-ui/tags";
import { TreeExpander, TreeIcon, TreeLabel, TreeNode, TreeNodeContent, TreeNodeTrigger, TreeProvider, TreeView } from "@/components/kibo-ui/tree";
import { useGallery } from "@/gallery";

type FileNode = { name: string; children?: FileNode[] };

const files: FileNode[] = [{
  name: "src",
  children: [
    {
      name: "components",
      children: [{ name: "board", children: [{ name: "board-view.tsx" }, { name: "task-card.tsx" }] }],
    },
    { name: "ai-triage.tsx" },
  ],
}, { name: "package.json" }];

function FileBranch({ file, parent, level, isLast }: { file: FileNode; parent: string; level: number; isLast: boolean }) {
  const path = parent ? `${parent}/${file.name}` : file.name;
  const hasChildren = !!file.children?.length;
  return (
    <TreeNode nodeId={path} hasChildren={hasChildren} level={level} isLast={isLast}>
      <TreeNodeTrigger>
        <TreeExpander hasChildren={hasChildren} />
        <TreeIcon hasChildren={hasChildren} />
        <TreeLabel className="min-w-0 truncate">{file.name}</TreeLabel>
      </TreeNodeTrigger>
      <TreeNodeContent hasChildren={hasChildren}>
        {file.children?.map((child, index, siblings) => (
          <FileBranch key={child.name} file={child} parent={path} level={level + 1} isLast={index === siblings.length - 1} />
        ))}
      </TreeNodeContent>
    </TreeNode>
  );
}

export function KiboFileTree() {
  const { t } = useGallery();
  return (
    <TreeProvider defaultExpandedIds={["src", "src/components", "src/components/board"]} className="rounded-lg border bg-muted/20">
      <TreeView aria-label={t("Cây tệp trong kho mã", "Repository file tree")}>
        {files.map((file, index) => <FileBranch file={file} key={file.name} parent="" level={0} isLast={index === files.length - 1} />)}
      </TreeView>
    </TreeProvider>
  );
}

export function KiboTagPicker() {
  const { t, tasks } = useGallery();
  const [selected, setSelected] = useState<string[]>(["board", "ai"]);
  const [announcement, setAnnouncement] = useState<{ tag: string; added: boolean }>();
  const trigger = useRef<HTMLButtonElement>(null);
  const tags = [...new Set(tasks.map((task) => task.tag))];
  const labels: Record<string, string> = {
    board: t("Bảng", "Board"),
    ai: "AI",
    gitci: "Git/CI",
    notify: t("Thông báo", "Notifications"),
    auth: t("Xác thực", "Authentication"),
    ui: t("Giao diện", "Interface"),
  };
  const tagLabel = (tag: string) => labels[tag] ?? tag;

  function toggle(tag: string) {
    const added = !selected.includes(tag);
    setSelected((previous) => added ? [...previous, tag] : previous.filter((item) => item !== tag));
    setAnnouncement({ tag, added });
  }

  return (
    <Tags>
      <TagsTrigger ref={trigger}>
        <Plus aria-hidden="true" />
        {t("Chọn nhãn", "Choose tags")}
      </TagsTrigger>
      <div className="flex flex-wrap gap-1">
        {selected.map((tag) => (
          <TagsValue
            key={tag}
            removeLabel={t(`Xoá nhãn ${tagLabel(tag)}`, `Remove tag ${tagLabel(tag)}`)}
            onRemove={() => {
              trigger.current?.focus();
              toggle(tag);
            }}
          >
            {tagLabel(tag)}
          </TagsValue>
        ))}
      </div>
      <TagsContent aria-label={t("Nhãn công việc", "Task tags")}>
        <TagsInput aria-label={t("Tìm nhãn", "Search tags")} placeholder={t("Tìm nhãn…", "Search tags…")} />
        <TagsList aria-label={t("Kết quả nhãn", "Tag results")}>
          <TagsEmpty>{t("Không tìm thấy nhãn.", "No tags found.")}</TagsEmpty>
          {tags.map((tag) => (
            <TagsItem key={tag} value={tag} keywords={[tagLabel(tag)]} onSelect={() => toggle(tag)}>
              {tagLabel(tag)}
              {selected.includes(tag) && <>
                <Check aria-hidden="true" size={14} />
                <span className="sr-only">{t("Đã thêm", "Added")}</span>
              </>}
            </TagsItem>
          ))}
        </TagsList>
      </TagsContent>
      <span className="sr-only" role="status">
        {announcement && (announcement.added
          ? t(`Đã thêm ${tagLabel(announcement.tag)}`, `Added ${tagLabel(announcement.tag)}`)
          : t(`Đã xoá ${tagLabel(announcement.tag)}`, `Removed ${tagLabel(announcement.tag)}`))}
      </span>
    </Tags>
  );
}
