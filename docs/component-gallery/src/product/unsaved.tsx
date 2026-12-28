import { createContext, useContext, useEffect, useId, useRef, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
import { useGallery } from "@/gallery";

const Scope = createContext<Set<string> | null>(null);

/** Marks one form as edited. The dialog that owns the scope asks before it closes. */
export function useUnsaved(dirty: boolean) {
  const id = useId();
  const forms = useContext(Scope);
  useEffect(() => {
    if (!forms || !dirty) return;
    forms.add(id);
    return () => { forms.delete(id); };
  }, [forms, dirty, id]);
}

/** Wraps a dialog body. Call `request` instead of closing directly. */
export function useCloseGuard(close: () => void) {
  const { t } = useGallery();
  const forms = useRef(new Set<string>()).current;
  const [asking, setAsking] = useState(false);
  const field = useRef<HTMLElement | null>(null);
  const discard = useRef(false);

  useEffect(() => {
    const warn = (event: BeforeUnloadEvent) => { if (forms.size) event.preventDefault(); };
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [forms]);

  function request() {
    if (!forms.size) return close();
    field.current = document.activeElement as HTMLElement | null;
    discard.current = false;
    setAsking(true);
  }

  const guard = (children: ReactNode) => <Scope.Provider value={forms}>
    {children}
    <Dialog open={asking} onOpenChange={setAsking}>
      <DialogContent role="alertdialog" showCloseButton={false} data-unsaved-prompt
        onCloseAutoFocus={event => {
          event.preventDefault();
          if (!discard.current) field.current?.focus({ preventScroll: true });
        }}>
        <DialogTitle>{t("Bỏ thay đổi chưa lưu?", "Discard unsaved changes?")}</DialogTitle>
        <DialogDescription>
          {t("Nội dung bạn vừa nhập sẽ mất nếu đóng lúc này.", "What you entered will be lost if you close now.")}
        </DialogDescription>
        <div className="flex flex-wrap justify-end gap-2">
          <Button autoFocus variant="outline" onClick={() => setAsking(false)}>{t("Tiếp tục chỉnh sửa", "Keep editing")}</Button>
          <Button variant="destructive" onClick={() => {
            discard.current = true;
            setAsking(false);
            close();
          }}>{t("Bỏ thay đổi", "Discard changes")}</Button>
        </div>
      </DialogContent>
    </Dialog>
  </Scope.Provider>;
  return { request, guard };
}

/** Lets an action inside the detail dialog leave it, then change the task it was showing. */
export const LeaveDetail = createContext<(then: () => void) => void>(then => then());
export const useLeaveDetail = () => useContext(LeaveDetail);
