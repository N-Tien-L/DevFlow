import type { ReactNode } from "react";

/**
 * Scenario pickers, sample credentials and simulation buttons exist only for review.
 * Build with VITE_DEMO_CONTROLS=false to see the interface the real app should have.
 */
export const demoControls = import.meta.env.VITE_DEMO_CONTROLS !== "false";

/**
 * Screens and controls the owner wants to keep but the backend cannot serve yet: the overview
 * dashboard with its review queue, CI failure ownership and notification search.
 * They follow the demo switch unless VITE_FUTURE_FEATURES is set.
 */
export const futureFeatures = (import.meta.env.VITE_FUTURE_FEATURES ?? import.meta.env.VITE_DEMO_CONTROLS) !== "false";

export function FutureOnly({ children }: { children: ReactNode }) {
  return futureFeatures ? <>{children}</> : null;
}

export function DemoOnly({ children }: { children: ReactNode }) {
  return demoControls ? <>{children}</> : null;
}
