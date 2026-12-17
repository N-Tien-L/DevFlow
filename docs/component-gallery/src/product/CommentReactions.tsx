import { useRef, useState } from "react";
import { SmilePlus } from "lucide-react";
import { useGallery } from "@/gallery";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";

const options = [
  ["like", "👍", "Thích", "Like"], ["heart", "❤️", "Yêu thích", "Love"],
  ["laugh", "😂", "Cười", "Laugh"], ["hooray", "🎉", "Chúc mừng", "Celebrate"],
  ["rocket", "🚀", "Tên lửa", "Rocket"], ["eyes", "👀", "Đang xem", "Eyes"],
] as const;

export function CommentReactions({ comment }: { comment: string }) {
  const { t, settings, setSettings } = useGallery();
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const label = t("Thêm cảm xúc", "Add reaction");
  function buttons(picker: boolean) {
    return options.map(([id, glyph, vi, en]) => {
      const key = "comment-reaction." + comment + "." + id;
      const mine = settings[key] === "on";
      const people = comment === "T-201.XL" && id === "eyes" ? ["Anh Ly"] : [];
      if (mine) people.push("Tien Lam");
      if (!picker && !people.length) return null;
      return <button key={id} type="button" aria-pressed={mine}
        title={picker ? t(vi, en) : people.join(", ")}
        aria-label={t(vi, en) + (picker ? "" : " " + people.length + " · " + people.join(", "))}
        className="inline-flex min-h-9 min-w-9 items-center justify-center gap-1 rounded-full border border-transparent px-2 hover:bg-muted aria-pressed:border-primary aria-pressed:bg-accent aria-pressed:text-accent-foreground"
        onClick={() => {
          setSettings(s => ({ ...s, [key]: mine ? "off" : "on" }));
          setOpen(false);
          if (!picker) trigger.current?.focus();
        }}>{glyph}{!picker && <span className="text-xs">{people.length}</span>}</button>;
    });
  }
  return <div className="flex flex-wrap items-center gap-1" data-reactions>
    {buttons(false)}
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <button ref={trigger} type="button" aria-label={label} title={label} className="grid size-9 place-items-center rounded-full text-muted-foreground hover:bg-muted hover:text-foreground"><SmilePlus size={17}/></button>
      </PopoverTrigger>
      <PopoverContent aria-label={label} align="start" side="top" className="flex w-fit max-w-[90vw] flex-wrap gap-1 p-1 text-lg">
        {buttons(true)}
      </PopoverContent>
    </Popover>
  </div>;
}
