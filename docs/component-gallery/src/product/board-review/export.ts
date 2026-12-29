import type { State } from "./model.ts";
import type { CustomFieldsState } from "./customFields.ts";

export const MAX_EXPORT_TASKS = 5000;

function fail(code: string): never {
  throw new Error(code);
}

const FORMULA_TRIGGERS = new Set(["=", "+", "-", "@", "\t", "\r", "\n"]);

/** Matches backend CsvExportSanitizer: neutralize leading formula triggers even after whitespace/format chars. */
export function isFormulaInjectionRisk(raw: string): boolean {
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i];
    if (FORMULA_TRIGGERS.has(ch)) return true;
    const code = ch.charCodeAt(0);
    if (code <= 0x20 || ch === "\uFEFF" || ch === "\u00A0" || ch === "\u200B") continue;
    return false;
  }
  return false;
}

export function encodeCsvCell(raw: string | number | null | undefined): string {
  if (raw === null || raw === undefined) return "";
  const str = String(raw).replaceAll("\0", "");
  if (!str) return "";
  const dangerous = isFormulaInjectionRisk(str);
  const normalized = str.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
  const value = dangerous ? "'" + normalized : normalized;
  if (/[",\n\r]/.test(value)) {
    return `"${value.replaceAll('"', '""')}"`;
  }
  return value;
}

export function sanitizeFilenameSlug(raw: string): string {
  const normalized = raw
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .replaceAll("đ", "d")
    .replaceAll("Đ", "D")
    .toLowerCase()
    .replace(/[^a-z0-9_-]+/g, "-")
    .replace(/^-+|-+$/g, "");
  return (normalized || "board").slice(0, 60);
}

export function getExportScope(state: State, boardId: string, includeArchived: boolean) {
  const board = state.boards.find(b => b.id === boardId);
  const workspace = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  const tasks = state.tasks.filter(t => t.boardId === boardId && (includeArchived || !t.archived));
  if (tasks.length > MAX_EXPORT_TASKS) fail("EXPORT_LIMIT_EXCEEDED");
  return { board, tasks, count: tasks.length, includeArchived };
}

export function buildBoardCsv(
  state: State,
  cf: CustomFieldsState,
  boardId: string,
  includeArchived: boolean,
): { filename: string; mime: string; content: string; bytes: Uint8Array; count: number } {
  const { board, tasks } = getExportScope(state, boardId, includeArchived);
  const boardFields = cf.definitions.filter(d => d.boardId === boardId);
  const colName = new Map(board.columns.map(c => [c.id, c.name]));
  const headers = [
    "ID", "Title", "Column", "Priority", "Type", "Points", "Assignee", "Label", "Start", "Due", "Archived",
    ...boardFields.map(f => f.name),
  ];
  const lines = [headers.map(encodeCsvCell).join(",")];
  for (const task of tasks) {
    const taskCf = cf.values[task.id] ?? {};
    const cells = [
      task.id,
      task.title,
      colName.get(task.columnId) ?? task.columnId,
      task.priority,
      task.type,
      task.points ?? "",
      (task.assigneeIds && task.assigneeIds.length ? task.assigneeIds.join(", ") : task.owner) || "unassigned",
      task.tag,
      task.start,
      task.due ?? "",
      task.archived ? "yes" : "no",
      ...boardFields.map(f => taskCf[f.id] ?? ""),
    ];
    lines.push(cells.map(encodeCsvCell).join(","));
  }
  const content = "\uFEFF" + lines.join("\r\n") + "\r\n";
  const bytes = new TextEncoder().encode(content);
  const slug = sanitizeFilenameSlug(board.name);
  return {
    filename: `devflow-${slug}-${state.date}.csv`,
    mime: "text/csv;charset=utf-8",
    content,
    bytes,
    count: tasks.length,
  };
}

function pdfEscape(raw: string): string {
  const ascii = raw
    .normalize("NFD")
    .replace(/\p{M}+/gu, "")
    .replaceAll("đ", "d")
    .replaceAll("Đ", "D")
    .replace(/[^\x20-\x7E]/g, "?");
  return ascii.replaceAll("\\", "\\\\").replaceAll("(", "\\(").replaceAll(")", "\\)");
}

/** Generates a valid multi-page PDF 1.4 document with board summary and every task row in scope. */
export const PDF_ROWS_PER_PAGE = 45;

export function buildBoardPdf(
  state: State,
  boardId: string,
  includeArchived: boolean,
): { filename: string; mime: string; bytes: Uint8Array; count: number; pageCount: number; textPreview: string } {
  const { board, tasks } = getExportScope(state, boardId, includeArchived);
  const colName = new Map(board.columns.map(c => [c.id, c.name]));
  const taskLines = tasks.map(t => {
    const prefix = t.archived ? "[Archived] " : "";
    return `${t.id} | ${t.priority} | ${colName.get(t.columnId) ?? t.columnId} | ${t.due ?? "no-due"} | ${prefix}${t.title.slice(0, 52)}`;
  });

  const chunks: string[][] = [];
  if (taskLines.length === 0) {
    chunks.push([]);
  } else {
    for (let i = 0; i < taskLines.length; i += PDF_ROWS_PER_PAGE) {
      chunks.push(taskLines.slice(i, i + PDF_ROWS_PER_PAGE));
    }
  }
  const pageCount = chunks.length;
  const encoder = new TextEncoder();

  // Object layout:
  // 1: Catalog, 2: Pages, 3: Font (/Helvetica), then per page: (pageObj, contentObj)
  const pageObjIds = chunks.map((_, idx) => 4 + idx * 2);
  const objects: string[] = [
    "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n",
    `2 0 obj << /Type /Pages /Kids [${pageObjIds.map(id => `${id} 0 R`).join(" ")}] /Count ${pageCount} >> endobj\n`,
    "3 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
  ];

  const allPreviewLines: string[] = [];
  chunks.forEach((rows, pageIdx) => {
    const pageObjId = 4 + pageIdx * 2;
    const contentObjId = pageObjId + 1;
    const headerLines = [
      `DevFlow Board Export: ${board.name}`,
      `As of: ${state.date} | Include archived: ${includeArchived ? "yes" : "no"} | Tasks: ${tasks.length} | Page ${pageIdx + 1}/${pageCount}`,
      "------------------------------------------------------------------------",
    ];
    const pageLines = [...headerLines, ...rows];
    if (pageIdx === 0) allPreviewLines.push(...headerLines);
    allPreviewLines.push(...rows);

    const ops: string[] = pageLines.map((line, index) => {
      const y = 790 - index * 14;
      const size = index === 0 ? 12 : 9;
      return `BT /F1 ${size} Tf 40 ${y} Td (${pdfEscape(line)}) Tj ET`;
    });
    ops.push(`BT /F1 8 Tf 40 36 Td (${pdfEscape(`Page ${pageIdx + 1} of ${pageCount} | Total tasks: ${tasks.length}`)}) Tj ET`);
    const contentStream = ops.join("\n");
    const streamLen = encoder.encode(contentStream).length;

    objects.push(
      `${pageObjId} 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 612 842] /Resources << /Font << /F1 3 0 R >> >> /Contents ${contentObjId} 0 R >> endobj\n`,
    );
    objects.push(
      `${contentObjId} 0 obj << /Length ${streamLen} >> stream\n${contentStream}\nendstream endobj\n`,
    );
  });

  const header = "%PDF-1.4\n";
  const offsets: number[] = [0];
  let body = "";
  let pos = header.length;
  for (const obj of objects) {
    offsets.push(pos);
    body += obj;
    pos += encoder.encode(obj).length;
  }
  const xrefStart = pos;
  const xrefRows = offsets.map((off, idx) =>
    idx === 0 ? "0000000000 65535 f \n" : `${String(off).padStart(10, "0")} 00000 n \n`,
  ).join("");
  const pdf = `${header}${body}xref\n0 ${objects.length + 1}\n${xrefRows}trailer << /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${xrefStart}\n%%EOF\n`;
  const slug = sanitizeFilenameSlug(board.name);
  return {
    filename: `devflow-${slug}-${state.date}.pdf`,
    mime: "application/pdf",
    bytes: encoder.encode(pdf),
    count: tasks.length,
    pageCount,
    textPreview: allPreviewLines.join("\n"),
  };
}
