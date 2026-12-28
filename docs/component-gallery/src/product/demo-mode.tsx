import type { ReactNode } from "react";

/**
 * Scenario pickers, sample credentials and simulation buttons exist only for review.
 * Build with VITE_DEMO_CONTROLS=false to see the interface the real app should have.
 */
export const demoControls = import.meta.env.VITE_DEMO_CONTROLS !== "false";

export function DemoOnly({ children }: { children: ReactNode }) {
  return demoControls ? <>{children}</> : null;
}
