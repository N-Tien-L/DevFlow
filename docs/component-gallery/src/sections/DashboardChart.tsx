import { Bar, BarChart, CartesianGrid, XAxis } from "recharts";
import { ChartContainer, ChartTooltip, ChartTooltipContent } from "@/components/ui/chart";
import { useGallery } from "@/gallery";

const pastSprints = [
  { sprint: "S10", completed: 14, planned: 18 },
  { sprint: "S11", completed: 17, planned: 19 },
  { sprint: "S12", completed: 16, planned: 20 },
  { sprint: "S13", completed: 21, planned: 22 },
];

export function DashboardChart() {
  const { tasks, t } = useGallery();
  const config = {
    completed: { label: t("Hoàn tất", "Completed"), color: "var(--chart-1)" },
    planned: { label: t("Kế hoạch", "Planned"), color: "var(--chart-2)" },
  };
  const data = [...pastSprints, { sprint: "S14", completed: tasks.filter(({ column }) => column === "done").length, planned: tasks.length }];

  return (
    <ChartContainer config={config} className="aspect-auto h-40 w-full min-w-0">
      <BarChart data={data} title={t("Tác vụ hoàn tất và kế hoạch theo sprint", "Completed and planned tasks by sprint")} margin={{ left: 4, right: 4, top: 6 }}>
        <CartesianGrid vertical={false} />
        <XAxis
          dataKey="sprint"
          tick={{ fill: "var(--muted-foreground)" }}
          tickLine={false}
          axisLine={false}
          tickMargin={6}
        />
        <ChartTooltip content={<ChartTooltipContent />} />
        <Bar dataKey="completed" name={config.completed.label} fill="var(--color-completed)" radius={[4, 4, 0, 0]} />
        <Bar dataKey="planned" name={config.planned.label} fill="var(--color-planned)" radius={[4, 4, 0, 0]} />
      </BarChart>
    </ChartContainer>
  );
}
