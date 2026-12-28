import { useId, useRef, useState } from "react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import { ErrorText } from "../errors";
import { useUnsaved } from "../unsaved";
import {
  createCustomField, updateCustomField, customFieldTypes, deleteCustomField, setTaskCustomFields,
  type CustomFieldType,
} from "./customFields";
import { Choice, Field } from "./Review";
import type { BoardWork } from "./session";

const typeNames: Record<CustomFieldType, readonly [string, string]> = {
  TEXT: ["Chữ", "Text"], NUMBER: ["Số", "Number"], SELECT: ["Lựa chọn", "Select"], DATE: ["Ngày", "Date"],
};

export function BoardCustomFieldsManager({ work, boardId }: { work: BoardWork; boardId: string }) {
  const { t } = useGallery();
  const prefix = useId();
  const seq = useRef(0);
  const [name, setName] = useState("");
  const [fieldType, setFieldType] = useState<CustomFieldType>("TEXT");
  const [optionsText, setOptionsText] = useState("");
  const [required, setRequired] = useState(false);
  const [editing, setEditing] = useState<string>();
  const [removing, setRemoving] = useState<string>();
  const [error, setError] = useState("");

  const board = work.state.boards.find(b => b.id === boardId);
  const canManage = work.state.workspaces.some(w => w.id === board?.workspaceId && (w.role === "OWNER" || w.role === "ADMIN"));
  const defs = work.customFields.definitions.filter(d => d.boardId === boardId);
  if (!board) return null;

  function reset() {
    setEditing(undefined);
    setName(""); setFieldType("TEXT"); setOptionsText(""); setRequired(false); setError("");
  }

  return (
    <div className="space-y-4" data-custom-fields-manager>
      {error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>}
      <ul className="divide-y rounded-lg border">
        {defs.length === 0 && <li className="px-3 py-2 text-sm text-muted-foreground">{t("Chưa có trường tùy chỉnh.", "No custom fields yet.")}</li>}
        {defs.map(def => (
          <li key={def.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
            <div className="min-w-0">
              <strong className="mr-2">{def.name}</strong>
              <Badge variant="outline">{t(...typeNames[def.fieldType])}</Badge>
              {def.required && <Badge variant="secondary" className="ml-1">{t("Bắt buộc", "Required")}</Badge>}
              {def.fieldType === "SELECT" && <p className="text-xs text-muted-foreground">{def.options.join(", ")}</p>}
            </div>
            {canManage && !board.archived && (
              <div className="flex flex-wrap items-center gap-1.5">
                {removing === def.id ? <>
                  <span className="text-xs">{t("Xóa trường và mọi giá trị đã nhập?", "Delete this field and all its values?")}</span>
                  <Button size="sm" variant="destructive" onClick={() => {
                    try {
                      work.setCustomFields(deleteCustomField(work.state, work.customFields, boardId, def.id));
                      reset();
                    } catch (reason) { setError((reason as Error).message); }
                    setRemoving(undefined);
                  }}>{t("Xóa", "Delete")}</Button>
                  <Button size="sm" variant="ghost" onClick={() => setRemoving(undefined)}>{t("Giữ lại", "Keep")}</Button>
                </> : <>
                  <Button size="sm" variant="outline" aria-label={t(`Sửa trường ${def.name}`, `Edit field ${def.name}`)} onClick={() => {
                    setEditing(def.id);
                    setName(def.name); setFieldType(def.fieldType); setOptionsText(def.options.join(", ")); setRequired(def.required); setError("");
                  }}>{t("Sửa", "Edit")}</Button>
                  <Button size="sm" variant="ghost" aria-label={t(`Xóa trường ${def.name}`, `Delete field ${def.name}`)} onClick={() => setRemoving(def.id)}>{t("Xóa", "Delete")}</Button>
                </>}
              </div>
            )}
          </li>
        ))}
      </ul>
      {canManage && !board.archived ? (
        <form className="space-y-3 rounded-xl border bg-muted/25 p-3" onSubmit={e => {
          e.preventDefault();
          try {
            const options = fieldType === "SELECT" ? optionsText.split(",").map(s => s.trim()).filter(Boolean) : [];
            work.setCustomFields(editing
              ? updateCustomField(work.state, work.customFields, boardId, editing, { name, options, required })
              : createCustomField(work.state, work.customFields, boardId, { id: `${prefix}-cf-${++seq.current}`, name, fieldType, options, required }));
            reset();
          } catch (reason) { setError((reason as Error).message); }
        }}>
          <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,9rem),1fr))] gap-3">
            <Field label={t("Tên trường", "Field name")}><Input required maxLength={80} value={name} onChange={e => setName(e.target.value)} /></Field>
            {editing ? <p className="self-end py-2 text-sm text-muted-foreground">{t("Kiểu dữ liệu không đổi được:", "Type cannot change:")} {t(...typeNames[fieldType])}</p>
              : <Choice label={t("Kiểu dữ liệu", "Type")} value={fieldType}
                options={customFieldTypes.map(ft => [ft, t(...typeNames[ft])] as const)}
                change={val => setFieldType(val as CustomFieldType)} />}
          </div>
          {fieldType === "SELECT" && (
            <Field label={t("Các lựa chọn (phân cách bằng dấu phẩy)", "Options (comma-separated)")}>
              <Input required value={optionsText} onChange={e => setOptionsText(e.target.value)} placeholder="low, medium, high" />
            </Field>
          )}
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" className="size-4 accent-primary" checked={required} onChange={e => setRequired(e.target.checked)} />
            {t("Bắt buộc nhập", "Required")}
          </label>
          <div className="flex gap-2">
            <Button type="submit" size="sm">{editing ? t("Lưu thay đổi", "Save changes") : t("Thêm trường", "Add field")}</Button>
            {editing && <Button type="button" size="sm" variant="ghost" onClick={reset}>{t("Hủy", "Cancel")}</Button>}
          </div>
        </form>
      ) : (
        <p className="text-xs text-muted-foreground">
          {board.archived
            ? t("Board đã lưu trữ, không thể sửa định nghĩa trường.", "Board is archived; field definitions are read only.")
            : t("Chỉ OWNER/ADMIN được quản lý định nghĩa trường.", "Only OWNER/ADMIN can manage field definitions.")}
        </p>
      )}
    </div>
  );
}

export function TaskCustomFieldsSection({ work, boardId, taskId, readOnly }: {
  work: BoardWork;
  boardId: string;
  taskId: string;
  readOnly?: boolean;
}) {
  const { t } = useGallery();
  const defs = work.customFields.definitions.filter(d => d.boardId === boardId);
  const stored = work.customFields.values[taskId] ?? {};
  const [draft, setDraft] = useState<Record<string, string>>(() =>
    Object.fromEntries(defs.map(d => [d.id, stored[d.id] !== undefined && stored[d.id] !== null ? String(stored[d.id]) : ""])),
  );
  const [error, setError] = useState("");
  const board = work.state.boards.find(b => b.id === boardId);
  const disabled = readOnly || board?.archived;
  useUnsaved(defs.some(d => (draft[d.id] ?? "") !== String(stored[d.id] ?? "")));

  if (!defs.length) return null;

  return (
    <section className="space-y-3 border-t pt-3" data-task-custom-fields>
      <h3 className="text-sm font-semibold">{t("Trường tùy chỉnh", "Custom fields")}</h3>
      {error && <p role="alert" className="text-xs text-destructive"><ErrorText code={error}/></p>}
      <form className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] gap-3" onSubmit={e => {
        e.preventDefault();
        try {
          const payload: Record<string, unknown> = {};
          for (const def of defs) {
            const raw = draft[def.id] ?? "";
            payload[def.id] = raw === "" ? null : raw;
          }
          work.setCustomFields(setTaskCustomFields(work.state, work.customFields, boardId, taskId, payload));
          setError("");
          toast.success(t("Đã lưu trường tùy chỉnh.", "Custom fields saved."));
        } catch (reason) {
          setError((reason as Error).message);
        }
      }}>
        {defs.map(def => {
          const val = draft[def.id] ?? (stored[def.id] !== undefined && stored[def.id] !== null ? String(stored[def.id]) : "");
          if (def.fieldType === "SELECT") {
            return (
              <Choice key={def.id} label={def.name} value={val}
                options={[["", t("— Trống —", "— Empty —")], ...def.options.map(opt => [opt, opt] as const)]}
                change={next => setDraft(prev => ({ ...prev, [def.id]: next }))} />
            );
          }
          return (
            <Field key={def.id} label={def.name}>
              <Input
                disabled={disabled}
                type={def.fieldType === "DATE" ? "date" : def.fieldType === "NUMBER" ? "text" : "text"}
                inputMode={def.fieldType === "NUMBER" ? "decimal" : undefined}
                value={val}
                onChange={e => setDraft(prev => ({ ...prev, [def.id]: e.target.value }))}
              />
            </Field>
          );
        })}
        {!disabled && (
          <div className="col-span-full flex justify-end">
            <Button type="submit" size="sm" variant="outline">{t("Lưu trường", "Save fields")}</Button>
          </div>
        )}
      </form>
    </section>
  );
}
