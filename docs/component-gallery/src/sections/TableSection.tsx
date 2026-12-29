import { useMemo, useState } from "react";
import {
  columnVisibilityFeature,
  createColumnHelper,
  createPaginatedRowModel,
  createSortedRowModel,
  rowPaginationFeature,
  rowSelectionFeature,
  rowSortingFeature,
  sortFn_alphanumeric,
  tableFeatures,
  useTable,
} from "@tanstack/react-table";
import { ArrowUpDown, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Columns3, Search } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Checkbox } from "@/components/ui/checkbox";
import {
  DropdownMenu, DropdownMenuCheckboxItem, DropdownMenuContent, DropdownMenuItem,
  DropdownMenuSeparator, DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Input } from "@/components/ui/input";
import { TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { columns as workflow, type Priority, type Task } from "@/fixtures";
import { useGallery, type Language } from "@/gallery";
import { cn } from "@/lib/utils";
import { SectionShell, teamMembers } from "./shared";

const features = tableFeatures({
  rowSortingFeature,
  rowPaginationFeature,
  rowSelectionFeature,
  columnVisibilityFeature,
  sortedRowModel: createSortedRowModel(),
  paginatedRowModel: createPaginatedRowModel(),
  sortFns: { alphanumeric: sortFn_alphanumeric },
});

const columnHelper = createColumnHelper<typeof features, Task>();
const priorityOrder: Record<Priority, number> = { urgent: -1, high: 0, medium: 1, low: 2 };

function columnLabels(lang: Language) {
  return lang === "vi"
    ? { id: "Mã", title: "Tác vụ", column: "Trạng thái", priority: "Ưu tiên", owner: "Phụ trách", due: "Hạn chót", tag: "Nhãn" }
    : { id: "ID", title: "Task", column: "Status", priority: "Priority", owner: "Assignee", due: "Due date", tag: "Label" };
}

function TaskTitle({ task }: { task: Task }) {
  const { title, openTask, comparing } = useGallery();
  return comparing ? <span className="font-medium">{title(task)}</span> : (
    <button
      type="button"
      className="rounded-sm text-left font-medium underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-ring"
      onClick={() => openTask(task.id)}
    >
      {title(task)}
    </button>
  );
}

function TaskStatus({ task }: { task: Task }) {
  const { status } = useGallery();
  return <span className="rounded-md bg-secondary px-2 py-1 text-xs font-medium text-secondary-foreground">{status(task.column)}</span>;
}

function TaskPriority({ priority }: { priority: Priority }) {
  const { t } = useGallery();
  return (
    <span className="inline-flex items-center gap-1.5 text-xs font-medium text-card-foreground">
      <span aria-hidden="true" className={cn("h-2.5 w-0.5 rounded-full bg-muted-foreground", {
        "bg-primary": priority === "high",
        "bg-(--warning)": priority === "medium",
      })} />
      {{ urgent: t("Khẩn cấp", "Urgent"), high: t("Cao", "High"), medium: t("Trung bình", "Medium"), low: t("Thấp", "Low") }[priority]}
    </span>
  );
}

function DueDate({ value }: { value: string | null }) {
  const { date } = useGallery();
  if (!value) return <span className="text-xs text-muted-foreground">{date(null)}</span>;
  return <time dateTime={value} className="text-xs text-muted-foreground">{date(value)}</time>;
}

function SelectPage({ checked, disabled, change }: {
  checked: boolean | "indeterminate";
  disabled: boolean;
  change: (selected: boolean) => void;
}) {
  const { t } = useGallery();
  return (
    <Checkbox
      className="size-5 after:pointer-events-none"
      aria-label={t("Chọn tất cả trên trang", "Select all on this page")}
      checked={checked}
      disabled={disabled}
      onCheckedChange={(value) => change(value === true)}
    />
  );
}

function SelectTask({ id, checked, change }: {
  id: string;
  checked: boolean;
  change: (selected: boolean) => void;
}) {
  const { t } = useGallery();
  return (
    <Checkbox className="size-5 after:pointer-events-none" aria-label={t(`Chọn ${id}`, `Select ${id}`)} checked={checked} onCheckedChange={(value) => change(value === true)} />
  );
}

type BoardColumn = { id: string; name: string };
const taskColumnId = (task: Task) => (task as Task & { columnId?: string }).columnId ?? task.column;

function taskColumns(lang: Language, boardColumns?: BoardColumn[]) {
  const labels = columnLabels(lang);
  return columnHelper.columns([
    columnHelper.display({
      id: "select",
      enableHiding: false,
      header: ({ table }) => (
        <SelectPage
          checked={table.getIsAllPageRowsSelected() || (table.getIsSomePageRowsSelected() && "indeterminate")}
          disabled={table.getRowModel().rows.length === 0}
          change={(selected) => table.toggleAllPageRowsSelected(selected)}
        />
      ),
      cell: ({ row }) => <SelectTask id={row.id} checked={row.getIsSelected()} change={(selected) => row.toggleSelected(selected)} />,
    }),
    columnHelper.accessor("id", {
      header: labels.id,
      enableHiding: false,
      sortFn: "alphanumeric",
      cell: ({ getValue }) => <span className="font-mono text-xs text-card-foreground">{getValue()}</span>,
    }),
    columnHelper.accessor((task) => lang === "vi" ? task.title : task.en, {
      id: "title",
      header: labels.title,
      enableHiding: false,
      sortFn: (a, b) => (lang === "vi" ? a.original.title : a.original.en)
        .localeCompare(lang === "vi" ? b.original.title : b.original.en, lang),
      cell: ({ row }) => <TaskTitle task={row.original} />,
    }),
    columnHelper.accessor("column", {
      header: labels.column,
      sortDescFirst: false,
      sortFn: (a, b) => boardColumns ?
        boardColumns.findIndex(column => column.id === taskColumnId(a.original)) -
        boardColumns.findIndex(column => column.id === taskColumnId(b.original)) :
        workflow.indexOf(a.original.column) - workflow.indexOf(b.original.column),
      cell: ({ row }) => {
        const column = boardColumns?.find(item => item.id === taskColumnId(row.original));
        return column ? <span className="rounded-md bg-secondary px-2 py-1 text-xs">{column.name}</span> : <TaskStatus task={row.original}/>;
      },
    }),
    columnHelper.accessor("priority", {
      header: labels.priority,
      sortDescFirst: false,
      sortFn: (a, b) => priorityOrder[a.original.priority] - priorityOrder[b.original.priority],
      cell: ({ getValue }) => <TaskPriority priority={getValue()} />,
    }),
    columnHelper.accessor("owner", {
      header: labels.owner,
      sortFn: "alphanumeric",
      cell: ({ getValue }) => (
        <span className="text-xs text-card-foreground">
          {teamMembers.find(({ initials }) => initials === getValue())?.name ?? getValue()}
        </span>
      ),
    }),
    columnHelper.accessor((task) => task.due ?? undefined, {
      id: "due",
      header: labels.due,
      sortFn: "alphanumeric",
      sortUndefined: "last",
      cell: ({ row }) => <DueDate value={row.original.due} />,
    }),
    ...(boardColumns ? [
      columnHelper.accessor(task => (task as Task & { type?: string }).type, {
        id: "type", header: lang === "vi" ? "Loại" : "Type", sortFn: "alphanumeric",
      }),
      columnHelper.accessor(task => (task as Task & { points?: number }).points ?? undefined, {
        id: "points", header: lang === "vi" ? "Điểm" : "Points", sortFn: "alphanumeric", sortUndefined: "last",
      }),
    ] : []),
    columnHelper.accessor("tag", {
      header: labels.tag,
      sortFn: "alphanumeric",
      cell: ({ getValue }) => <span className="font-mono text-xs text-muted-foreground">{getValue()}</span>,
    }),
  ]);
}

function SortIcon({ state }: { state: "asc" | "desc" | false }) {
  if (state === "asc") return <ChevronUp aria-hidden="true" className="size-3.5" />;
  if (state === "desc") return <ChevronDown aria-hidden="true" className="size-3.5" />;
  return <ArrowUpDown aria-hidden="true" className="size-3.5 opacity-60" />;
}

function searchable(value: string, lang: Language) {
  return value.toLocaleLowerCase(lang).normalize("NFD").replace(/\p{Diacritic}/gu, "").replaceAll("đ", "d");
}

function pinned(id: string) {
  if (id === "select") return "sticky left-0 z-10 w-11 min-w-11 pl-3 pr-0";
  if (id === "id") return "sticky left-11 z-10 w-16 min-w-16 px-2";
  return id === "title" ? "min-w-36 px-2 whitespace-normal wrap-anywhere sm:min-w-48 sm:px-3" : "px-3";
}

export function TableDemo({ alternate = false, query, bulk, readOnly, boardColumns }: {
  alternate?: boolean;
  query?: { text: string; change: (text: string) => void };
  bulk?: (ids: string[], complete: (ids: string[]) => void) => React.ReactNode;
  readOnly?: boolean;
  boardColumns?: BoardColumn[];
} = {}) {
  const { tasks, lang, t, product } = useGallery();
  const [localFilter, setFilter] = useState("");
  const filter = query?.text ?? localFilter;
  const data = useMemo(() => {
    if (query) return tasks;
    const term = searchable(filter.trim(), lang);
    if (!term) return tasks;
    return tasks.filter((task) => searchable(`${task.id} ${lang === "vi" ? task.title : task.en} ${task.tag}`, lang).includes(term));
  }, [filter, tasks, lang, query]);
  const columns = useMemo(() => taskColumns(lang, boardColumns), [lang, boardColumns]);
  const table = useTable({
    features,
    columns,
    data,
    getRowId: (row) => row.id,
    enableMultiSort: false,
    initialState: {
      sorting: alternate ? [{ id: "priority", desc: false }] : [],
      pagination: { pageIndex: 0, pageSize: 5 },
      columnVisibility: { tag: product, owner: !alternate, select: !readOnly, ...(boardColumns ? { type: false, points: false } : {}) },
    },
  });

  const { pageIndex, pageSize } = table.state.pagination;
  const rows = table.getRowModel().rows;
  const selectedOnPage = rows.filter((row) => row.getIsSelected()).length;
  const selectedOverall = table.getSelectedRowIds().length;
  const pageCount = Math.max(table.getPageCount(), 1);
  const label = alternate ? t("Bảng theo mức ưu tiên", "Priority task table") : t("Bảng tác vụ", "Task table");
  const filterLabel = t("Lọc theo mã, tiêu đề hoặc nhãn", "Filter by ID, title, or label");

  function changeFilter(value: string) {
    if (query) query.change(value);
    else setFilter(value);
    table.setPageIndex(0);
  }

  return (
    <section aria-label={label} className="min-w-0 overflow-hidden rounded-xl border border-border bg-card">
      <div className="space-y-2 border-b p-3 sm:p-4">
        <div className="flex flex-wrap items-center gap-2">
          <div className="relative w-full sm:mr-auto sm:max-w-xs">
            <Search aria-hidden="true" className="pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2 text-muted-foreground" />
            <Input
              type="search"
              aria-label={filterLabel}
              placeholder={filterLabel}
              value={filter}
              onChange={(event) => changeFilter(event.target.value)}
              className="pl-8"
            />
          </div>
          {filter && <Button variant="ghost" size="sm" onClick={() => changeFilter("")}>{t("Xóa lọc", "Clear filter")}</Button>}
          {selectedOverall > 0 && (
            <Button variant="ghost" size="sm" onClick={() => table.resetRowSelection()}>
              {t("Bỏ chọn tất cả", "Clear selection")}
            </Button>
          )}
          <DropdownMenu>
            <DropdownMenuTrigger asChild>
              <Button variant="outline" size="sm">
                <Columns3 data-icon="inline-start" />
                {t("Cột hiển thị", "Visible columns")}
              </Button>
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end">
              {table.getAllLeafColumns().filter((column) => column.getCanHide()).map((column) => (
                <DropdownMenuCheckboxItem
                  key={column.id}
                  checked={column.getIsVisible()}
                  onCheckedChange={(value) => column.toggleVisibility(value === true)}
                  onSelect={(event) => event.preventDefault()}
                >
                  {typeof column.columnDef.header === "string" ? column.columnDef.header : null}
                </DropdownMenuCheckboxItem>
              ))}
              <DropdownMenuSeparator />
              <DropdownMenuItem onSelect={() => table.resetColumnVisibility()}>
                {t("Khôi phục cột mặc định", "Restore default columns")}
              </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        </div>
        {!readOnly && bulk?.(table.getSelectedRowIds(), ids => {
          table.setRowSelection(previous => Object.fromEntries(Object.entries(previous).filter(([id]) => !ids.includes(id))));
        })}
        <p role="status" className="text-xs text-muted-foreground">
          {t(
            `${data.length}/${tasks.length} tác vụ · Chọn ${selectedOnPage} trên trang · ${selectedOverall} toàn bảng`,
            `${data.length}/${tasks.length} tasks · ${selectedOnPage} selected on page · ${selectedOverall} across the table`,
          )}
        </p>
      </div>

      <p className="px-3 py-2 text-xs text-muted-foreground sm:hidden">{t("Vuốt ngang để xem các cột còn lại →", "Swipe for more columns →")}</p>
      <div role="region" aria-label={t("Bảng có thể cuộn ngang", "Horizontally scrollable table")} tabIndex={0} className="overflow-x-auto focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring">
        <table className="w-full border-separate border-spacing-0 text-sm">
          <caption className="sr-only">{label}</caption>
          <TableHeader>
            {table.getHeaderGroups().map((group) => (
              <TableRow key={group.id}>
                {group.headers.map((header) => {
                  const column = header.column;
                  const order = column.getIsSorted();
                  return (
                    <TableHead
                      key={header.id}
                      scope="col"
                      aria-sort={order === "asc" ? "ascending" : order === "desc" ? "descending" : undefined}
                      className={cn("border-b bg-muted text-xs text-muted-foreground", pinned(column.id))}
                    >
                      {column.getCanSort() ? (
                        <button
                          type="button"
                          className="inline-flex min-h-8 items-center gap-1 rounded-sm text-left hover:text-foreground focus-visible:outline-2 focus-visible:outline-ring"
                          onClick={column.getToggleSortingHandler()}
                        >
                          <table.FlexRender header={header} />
                          <SortIcon state={order} />
                        </button>
                      ) : <table.FlexRender header={header} />}
                    </TableHead>
                  );
                })}
              </TableRow>
            ))}
          </TableHeader>
          <TableBody>
            {rows.length === 0 ? (
              <TableRow>
                <TableCell colSpan={table.getVisibleLeafColumns().length} className="h-24 px-3 text-sm text-muted-foreground">
                  {t("Không có tác vụ khớp bộ lọc.", "No tasks match the filter.")}
                </TableCell>
              </TableRow>
            ) : rows.map((row) => (
              <TableRow key={row.id} data-state={row.getIsSelected() ? "selected" : undefined} className="group/row">
                {row.getVisibleCells().map((cell) => (
                  <TableCell
                    key={cell.id}
                    className={cn(
                      "border-b bg-card group-hover/row:bg-muted group-data-[state=selected]/row:bg-accent",
                      alternate ? "py-2" : "py-3",
                      pinned(cell.column.id),
                    )}
                  >
                    <table.FlexRender cell={cell} />
                  </TableCell>
                ))}
              </TableRow>
            ))}
          </TableBody>
        </table>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2 p-3 text-xs text-muted-foreground sm:px-4">
        <label className="flex items-center gap-2">
          {t("Dòng mỗi trang", "Rows per page")}
          <select
            value={pageSize}
            className="h-8 rounded-md border border-input bg-background px-2 text-foreground focus-visible:outline-2 focus-visible:outline-ring"
            onChange={(event) => {
              table.setPageSize(Number(event.target.value));
              table.setPageIndex(0);
            }}
          >
            {[5, 10, 20].map((size) => <option key={size} value={size}>{size}</option>)}
          </select>
        </label>
        <nav aria-label={t("Phân trang bảng", "Task table pagination")} className="flex items-center gap-2">
          <Button variant="outline" size="icon-sm" aria-label={t("Trang trước", "Previous page")} disabled={!table.getCanPreviousPage()} onClick={() => table.previousPage()}>
            <ChevronLeft />
          </Button>
          <span aria-live="polite">{t(`Trang ${pageIndex + 1}/${pageCount}`, `Page ${pageIndex + 1}/${pageCount}`)}</span>
          <Button variant="outline" size="icon-sm" aria-label={t("Trang sau", "Next page")} disabled={!table.getCanNextPage()} onClick={() => table.nextPage()}>
            <ChevronRight />
          </Button>
        </nav>
      </div>
    </section>
  );
}

export function TableSection() {
  const { t } = useGallery();
  return (
    <SectionShell
      id="table"
      title={t("Bảng tác vụ", "Task table")}
      source="TanStack Table"
      description={t(
        "Lọc tác vụ, sắp xếp theo quy trình và chọn dòng qua nhiều trang.",
        "Filter tasks, sort by workflow, and select rows across pages.",
      )}
    >
      <TableDemo />
    </SectionShell>
  );
}
