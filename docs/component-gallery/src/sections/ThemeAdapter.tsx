import { useEffect, type ReactNode } from "react";
import { MantineProvider, type CSSVariablesResolver, type MantineThemeOverride } from "@mantine/core";
import { DatesProvider } from "@mantine/dates";
import { Notifications } from "@mantine/notifications";
import { spotlight, Spotlight, type SpotlightActionData } from "@mantine/spotlight";
import { CalendarDays, GitPullRequest, LayoutGrid, ListChecks, Settings, Wand2 } from "lucide-react";
import "dayjs/locale/vi";

import { useGallery } from "@/gallery";
import { useGalleryTheme } from "@/theme";

const mantineTheme: MantineThemeOverride = {
  primaryColor: "devflow",
  primaryShade: 6,
  fontFamily: '"Manrope", system-ui, sans-serif',
  headings: { fontFamily: '"Manrope", system-ui, sans-serif' },
  defaultRadius: "md",
  colors: {
    devflow: [
      "var(--accent)",
      "var(--accent)",
      "var(--accent)",
      "var(--accent)",
      "var(--accent)",
      "var(--primary)",
      "var(--primary)",
      "var(--primary)",
      "var(--primary)",
      "var(--primary)",
    ],
  },
};

const resolveMantineTokens: CSSVariablesResolver = () => {
  const tokens = {
    "--mantine-color-body": "var(--background)",
    "--mantine-color-text": "var(--foreground)",
    "--mantine-color-dimmed": "var(--muted-foreground)",
    "--mantine-color-default": "var(--card)",
    "--mantine-color-default-color": "var(--foreground)",
    "--mantine-color-default-hover": "var(--muted)",
    "--mantine-color-default-border": "var(--border)",
    "--mantine-color-anchor": "var(--primary)",
    "--mantine-color-placeholder": "var(--muted-foreground)",
    "--mantine-color-devflow-filled": "var(--primary)",
    "--mantine-color-devflow-filled-hover": "color-mix(in srgb, var(--primary) 92%, var(--foreground))",
    "--mantine-color-devflow-light": "var(--accent)",
    "--mantine-color-devflow-light-hover": "var(--muted)",
    "--mantine-color-devflow-light-color": "var(--accent-foreground)",
    "--mantine-color-devflow-text": "var(--primary)",
    "--mantine-primary-color-contrast": "var(--primary-foreground)",
    "--mantine-primary-color-filled": "var(--mantine-color-devflow-filled)",
    "--mantine-primary-color-filled-hover": "var(--mantine-color-devflow-filled-hover)",
    "--mantine-primary-color-light": "var(--mantine-color-devflow-light)",
    "--mantine-primary-color-light-hover": "var(--mantine-color-devflow-light-hover)",
    "--mantine-primary-color-light-color": "var(--mantine-color-devflow-light-color)",
  };
  return { variables: {}, light: tokens, dark: tokens };
};

export function ThemeAdapter({ children, commands }: { children: ReactNode; commands: number }) {
  useEffect(() => {
    if (commands) spotlight.open();
  }, [commands]);
  const { theme } = useGalleryTheme();
  const { lang, t, tasks, title, go, openTask, comparing } = useGallery();
  const actions: SpotlightActionData[] = [
    {
      id: "board",
      label: t("Mở bảng công việc", "Open board"),
      leftSection: <LayoutGrid size={18} />,
      onClick: () => go("board"),
    },
    {
      id: "backlog",
      label: t("Mở danh sách công việc", "Open backlog"),
      leftSection: <ListChecks size={18} />,
      onClick: () => go("backlog"),
    },
    {
      id: "calendar",
      label: t("Mở lịch Sprint 14", "Open Sprint 14 calendar"),
      leftSection: <CalendarDays size={18} />,
      onClick: () => go("calendar"),
    },
    {
      id: "triage",
      label: t("Mở phân tích AI", "Open AI triage"),
      leftSection: <Wand2 size={18} />,
      onClick: () => go("triage"),
    },
    {
      id: "pr",
      label: t("PR #142 · CI #882 thất bại", "PR #142 · CI #882 failed"),
      leftSection: <GitPullRequest size={18} />,
      onClick: () => go("triage"),
    },
    {
      id: "settings",
      label: t("Mở cài đặt workspace", "Open workspace settings"),
      leftSection: <Settings size={18} />,
      onClick: () => go("settings"),
    },
  ];
  const taskActions = tasks.map((task) => ({
    id: task.id,
    label: `${task.id} · ${title(task)}`,
    keywords: [task.id, task.title, task.en, task.tag],
    onClick: () => openTask(task.id),
  }));
  const searchLabel = t("Tìm hành động, công việc hoặc PR", "Search actions, tasks, or PRs");

  return (
    <MantineProvider
      theme={mantineTheme}
      cssVariablesResolver={resolveMantineTokens}
      forceColorScheme={theme}
    >
      <DatesProvider settings={{ locale: lang, firstDayOfWeek: 1 }}>
        <Spotlight
          actions={[
            ...(comparing ? [] : [{ group: t("Điều hướng", "Navigation"), actions }]),
            { group: t("Công việc", "Tasks"), actions: taskActions },
          ]}
          highlightQuery
          scrollable
          maxHeight="min(400px, 55dvh)"
          nothingFound={t("Không tìm thấy kết quả", "No matching results")}
          shortcut={null}
          attributes={{ content: { "aria-label": searchLabel } }}
          searchProps={{ "aria-label": searchLabel, placeholder: `${searchLabel}…` }}
          overlayProps={{ color: "var(--background)", backgroundOpacity: 0.65 }}
          styles={{
            content: {
              background: "var(--popover)",
              color: "var(--popover-foreground)",
              borderColor: "var(--border)",
            },
          }}
        />
        <Notifications position="top-right" limit={4} />
        {children}
      </DatesProvider>
    </MantineProvider>
  );
}
