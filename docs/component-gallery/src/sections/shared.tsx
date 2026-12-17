import {Example} from "@/Example";
import type { ReactNode } from "react";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { cn } from "@/lib/utils";

export type TeamMember = {
  name: string;
  initials: string;
  color: string;
};

export const teamMembers: TeamMember[] = [
  { name: "Tien Lam", initials: "TL", color: "bg-[#ad370d] text-white" },
  { name: "Xuan Le", initials: "XL", color: "bg-[#0f766e] text-white" },
  { name: "Anh Ly", initials: "AL", color: "bg-[#6d28d9] text-white" },
  { name: "Minh Khoa", initials: "MK", color: "bg-[#b45309] text-white" },
];

export function SectionShell({
  id,
  title,
  source,
  description,
  children,
}: {
  id: string;
  title: string;
  source: string;
  description: string;
  children: ReactNode;
}) {
  return (
    <section id={id} className="section-anchor space-y-5">
      <div className="space-y-1.5 border-b border-border pb-4">
        <div className="flex flex-wrap items-center gap-2.5">
          <h2 className="text-2xl font-semibold tracking-tight">{title}</h2>
          <span className="shrink-0 rounded-full border border-border bg-background/80 px-2.5 py-1 text-[11px] font-medium text-muted-foreground">
            {source}
          </span>
        </div>
        <p className="max-w-3xl text-sm text-muted-foreground">{description}</p>
      </div>
      {children}
    </section>
  );
}

export function DemoCard({
  title,
  hint,
  className,
  bodyClassName,
  children,
}: {
  title: string;
  hint?: string;
  className?: string;
  bodyClassName?: string;
  children: ReactNode;
}) {
  return (
    <Card className={cn("gap-0 overflow-hidden py-0", className)}>
      <CardHeader className="border-b border-border/70 bg-muted/30 px-4 py-2.5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <CardTitle className="text-sm font-semibold">{title}</CardTitle>
          {hint ? <span className="text-xs text-muted-foreground">{hint}</span> : null}
        </div>
      </CardHeader>
      <CardContent className={cn("p-4", bodyClassName)}><Example>{children}</Example></CardContent>
    </Card>
  );
}
