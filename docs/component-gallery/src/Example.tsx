import { Component, Suspense, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { useGallery, type Translate } from "@/gallery";
class ExampleBoundary extends Component<{ children: ReactNode; t: Translate }> {
  state = { failed: false };
  static getDerivedStateFromError() {
    return { failed: true };
  }
  render() {
    const { children, t } = this.props;
    return this.state.failed ? (
      <div role="alert" className="grid justify-items-start gap-3 rounded-xl border p-6">
        {t("Không thể mở ví dụ này.", "Could not load this example.")}
        <Button onClick={() => location.reload()}>{t("Tải lại trang", "Reload page")}</Button>
      </div>
    ) : (
      children
    );
  }
}
export function Example({ children }: { children: ReactNode }) {
  const { t } = useGallery();
  return (
    <ExampleBoundary t={t}>
      <Suspense
        fallback={
          <div role="status" className="min-h-96 animate-pulse rounded-xl bg-muted p-6">
            {t("Đang tải…", "Loading…")}
          </div>
        }
      >
        {children}
      </Suspense>
    </ExampleBoundary>
  );
}
