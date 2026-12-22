package io.devflow.board.internal;

import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.ColumnText;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfWriter;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardProgressColumnMetric;
import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.internal.BoardExportSnapshot.ExportCustomFieldDefinition;
import io.devflow.board.internal.BoardExportSnapshot.ExportTaskRow;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Pure-Java OpenPDF report generator rendering a detached {@link BoardExportSnapshot} outside any
 * database transaction (T-076).
 *
 * <p>Uses bundled Liberation Sans TrueType fonts ({@code BaseFont.IDENTITY_H}) so Vietnamese
 * diacritics render and extract faithfully, with a clean ASCII-transliterated Helvetica fallback if
 * the font asset is unavailable.
 */
@Component
class BoardPdfExporter {

    private static final Logger log = LoggerFactory.getLogger(BoardPdfExporter.class);

    private static final String REGULAR_FONT_RESOURCE = "liberation/LiberationSans-Regular.ttf";
    private static final String BOLD_FONT_RESOURCE = "liberation/LiberationSans-Bold.ttf";
    private static final DateTimeFormatter UTC_DISPLAY =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final int MAX_CELL_CHARS = 400;
    private static final int MAX_DEDICATED_CUSTOM_COLUMNS = 4;

    private static final Color HEADER_BG = new Color(30, 41, 59);
    private static final Color SUBHEADER_BG = new Color(241, 245, 249);
    private static final Color ZEBRA_BG = new Color(248, 250, 252);
    private static final Color BORDER_COLOR = new Color(203, 213, 225);
    private static final Color TEXT_PRIMARY = new Color(15, 23, 42);
    private static final Color TEXT_MUTED = new Color(71, 85, 105);

    private final byte[] regularFontBytes;
    private final byte[] boldFontBytes;

    BoardPdfExporter() {
        this.regularFontBytes = loadClasspathResource(REGULAR_FONT_RESOURCE);
        this.boldFontBytes = loadClasspathResource(BOLD_FONT_RESOURCE);
    }

    byte[] render(BoardExportSnapshot snapshot, Map<UUID, UserSummary> assignees) {
        FontBundle fonts = createFontBundle();
        ByteArrayOutputStream output = new ByteArrayOutputStream(16_384);
        Document document = new Document(PageSize.A4.rotate(), 28f, 28f, 28f, 36f);
        try {
            PdfWriter writer = PdfWriter.getInstance(document, output);
            writer.setPageEvent(new PageNumberFooter(fonts.footer));
            document.addTitle(formatText(snapshot.boardName(), fonts.unicodeCapable));
            document.addCreator("DevFlow");
            document.open();

            addBoardHeader(document, snapshot, fonts);
            addProgressSummary(document, snapshot.progress(), fonts);
            addColumnBreakdown(document, snapshot.progress().columns(), fonts);
            addTasksTable(document, snapshot, assignees, fonts);
        } catch (DocumentException exception) {
            throw new IllegalStateException("Failed to generate board PDF report", exception);
        } finally {
            if (document.isOpen()) {
                document.close();
            }
        }
        return output.toByteArray();
    }

    private void addBoardHeader(Document document, BoardExportSnapshot snapshot, FontBundle fonts)
            throws DocumentException {
        String title = formatText(snapshot.boardName(), fonts.unicodeCapable);
        if (snapshot.boardArchived()) {
            title = title + " [Archived]";
        }
        Paragraph heading = new Paragraph(title, fonts.title);
        heading.setSpacingAfter(4f);
        document.add(heading);

        String subtitle = "Board Progress & Task Report  |  Exported: "
                + UTC_DISPLAY.format(snapshot.exportedAt())
                + "  |  Window: " + snapshot.windowDays() + " days"
                + (snapshot.includeArchived() ? "  |  Includes archived tasks" : "");
        Paragraph meta = new Paragraph(formatText(subtitle, fonts.unicodeCapable), fonts.subtitle);
        meta.setSpacingAfter(12f);
        document.add(meta);
    }

    private void addProgressSummary(Document document, BoardProgressResponse progress, FontBundle fonts)
            throws DocumentException {
        Paragraph section = new Paragraph("Progress Summary", fonts.sectionHeading);
        section.setSpacingAfter(6f);
        document.add(section);

        PdfPTable table = new PdfPTable(7);
        table.setWidthPercentage(100f);
        table.setSpacingAfter(12f);

        String[][] metrics = {
                {"Total Active", Long.toString(progress.totalTasks())},
                {"Done", Long.toString(progress.doneTasks())},
                {"To Do", Long.toString(progress.todoTasks())},
                {"In Progress", Long.toString(progress.inProgressTasks())},
                {"In Review", Long.toString(progress.inReviewTasks())},
                {"Overdue", Long.toString(progress.overdueTasks())},
                {"Completion", progress.completionRatePercent() + "%"}
        };
        for (String[] pair : metrics) {
            PdfPCell cell = new PdfPCell();
            cell.setBackgroundColor(SUBHEADER_BG);
            cell.setBorderColor(BORDER_COLOR);
            cell.setPadding(6f);
            Paragraph label = new Paragraph(pair[0], fonts.kpiLabel);
            label.setAlignment(Element.ALIGN_CENTER);
            Paragraph value = new Paragraph(pair[1], fonts.kpiValue);
            value.setAlignment(Element.ALIGN_CENTER);
            cell.addElement(label);
            cell.addElement(value);
            table.addCell(cell);
        }
        document.add(table);
    }

    private void addColumnBreakdown(
            Document document,
            List<BoardProgressColumnMetric> columns,
            FontBundle fonts) throws DocumentException {
        if (columns.isEmpty()) {
            return;
        }
        Paragraph section = new Paragraph("Column Breakdown", fonts.sectionHeading);
        section.setSpacingAfter(6f);
        document.add(section);

        PdfPTable table = new PdfPTable(new float[] {3.5f, 2f, 1.2f});
        table.setWidthPercentage(60f);
        table.setHorizontalAlignment(Element.ALIGN_LEFT);
        table.setSpacingAfter(14f);

        addHeaderCell(table, "Column", fonts);
        addHeaderCell(table, "Status Category", fonts);
        addHeaderCell(table, "Active Tasks", fonts);

        for (int index = 0; index < columns.size(); index++) {
            BoardProgressColumnMetric metric = columns.get(index);
            Color rowBg = index % 2 == 1 ? ZEBRA_BG : Color.WHITE;
            addBodyCell(table, formatText(metric.name(), fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, metric.statusCategory().name(), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, Long.toString(metric.taskCount()), fonts.body, rowBg, Element.ALIGN_RIGHT);
        }
        document.add(table);
    }

    private void addTasksTable(
            Document document,
            BoardExportSnapshot snapshot,
            Map<UUID, UserSummary> assignees,
            FontBundle fonts) throws DocumentException {
        String title = "Tasks (" + snapshot.tasks().size() + ")";
        if (snapshot.truncated()) {
            title = title + " - capped at " + snapshot.maxTasksCap() + " tasks";
        }
        Paragraph section = new Paragraph(title, fonts.sectionHeading);
        section.setSpacingAfter(6f);
        document.add(section);

        if (snapshot.tasks().isEmpty()) {
            Paragraph empty = new Paragraph("No tasks available for this export.", fonts.subtitle);
            document.add(empty);
            return;
        }

        List<ExportCustomFieldDefinition> customFields = snapshot.customFields();
        boolean dedicatedCustomColumns =
                !customFields.isEmpty() && customFields.size() <= MAX_DEDICATED_CUSTOM_COLUMNS;
        boolean combinedCustomColumn =
                !customFields.isEmpty() && customFields.size() > MAX_DEDICATED_CUSTOM_COLUMNS;

        List<Float> widths = new ArrayList<>();
        widths.add(1.0f); // Key
        widths.add(2.8f); // Title
        widths.add(1.4f); // Column
        widths.add(1.0f); // Priority
        widths.add(1.5f); // Assignee
        widths.add(1.1f); // Due
        widths.add(1.4f); // Labels
        if (dedicatedCustomColumns) {
            for (int i = 0; i < customFields.size(); i++) {
                widths.add(1.3f);
            }
        } else if (combinedCustomColumn) {
            widths.add(2.6f);
        }

        float[] columnWidths = new float[widths.size()];
        for (int i = 0; i < widths.size(); i++) {
            columnWidths[i] = widths.get(i);
        }

        PdfPTable table = new PdfPTable(columnWidths);
        table.setWidthPercentage(100f);
        table.setHeaderRows(1);

        addHeaderCell(table, "Key", fonts);
        addHeaderCell(table, "Title", fonts);
        addHeaderCell(table, "Column", fonts);
        addHeaderCell(table, "Priority", fonts);
        addHeaderCell(table, "Assignee", fonts);
        addHeaderCell(table, "Due", fonts);
        addHeaderCell(table, "Labels", fonts);
        if (dedicatedCustomColumns) {
            for (ExportCustomFieldDefinition field : customFields) {
                addHeaderCell(table, formatText(field.name(), fonts.unicodeCapable), fonts);
            }
        } else if (combinedCustomColumn) {
            addHeaderCell(table, "Custom Fields", fonts);
        }

        List<ExportTaskRow> tasks = snapshot.tasks();
        for (int rowIndex = 0; rowIndex < tasks.size(); rowIndex++) {
            ExportTaskRow task = tasks.get(rowIndex);
            Color rowBg = rowIndex % 2 == 1 ? ZEBRA_BG : Color.WHITE;
            String key = task.taskKey() == null ? "-" : task.taskKey();
            String taskTitle = task.archived() ? "[Archived] " + task.title() : task.title();
            String assigneeName = BoardCsvExporter.resolveAssigneeLabels(task.assigneeIds(), assignees);
            String due = task.dueDate() == null ? "-" : UTC_DATE.format(task.dueDate());
            String labels = task.labelNames().isEmpty() ? "-" : String.join(", ", task.labelNames());

            addBodyCell(table, formatText(key, fonts.unicodeCapable), fonts.bodyBold, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, formatText(taskTitle, fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, formatText(task.columnName(), fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, task.priority().name(), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, formatText(assigneeName, fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, due, fonts.body, rowBg, Element.ALIGN_LEFT);
            addBodyCell(table, formatText(labels, fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);

            if (dedicatedCustomColumns) {
                for (ExportCustomFieldDefinition field : customFields) {
                    String val = task.customFieldDisplayValues().getOrDefault(field.id(), "-");
                    addBodyCell(table, formatText(val.isEmpty() ? "-" : val, fonts.unicodeCapable),
                            fonts.body, rowBg, Element.ALIGN_LEFT);
                }
            } else if (combinedCustomColumn) {
                String summary = formatCombinedCustomFields(customFields, task.customFieldDisplayValues());
                addBodyCell(table, formatText(summary, fonts.unicodeCapable), fonts.body, rowBg, Element.ALIGN_LEFT);
            }
        }
        document.add(table);
    }

    private static String formatCombinedCustomFields(
            List<ExportCustomFieldDefinition> definitions,
            Map<UUID, String> values) {
        List<String> parts = new ArrayList<>();
        for (ExportCustomFieldDefinition definition : definitions) {
            String value = values.get(definition.id());
            if (value != null && !value.isEmpty()) {
                parts.add(definition.name() + ": " + value);
            }
        }
        return parts.isEmpty() ? "-" : String.join(" | ", parts);
    }

    private static void addHeaderCell(PdfPTable table, String text, FontBundle fonts) {
        PdfPCell cell = new PdfPCell(new Phrase(text, fonts.tableHeader));
        cell.setBackgroundColor(HEADER_BG);
        cell.setBorderColor(BORDER_COLOR);
        cell.setPadding(5f);
        cell.setHorizontalAlignment(Element.ALIGN_LEFT);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        table.addCell(cell);
    }

    private static void addBodyCell(PdfPTable table, String text, Font font, Color bgColor, int alignment) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setBackgroundColor(bgColor);
        cell.setBorderColor(BORDER_COLOR);
        cell.setPadding(4.5f);
        cell.setHorizontalAlignment(alignment);
        cell.setVerticalAlignment(Element.ALIGN_TOP);
        table.addCell(cell);
    }

    static String sanitizePdfText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder cleaned = new StringBuilder(Math.min(raw.length(), MAX_CELL_CHARS + 3));
        int length = raw.length();
        int emittedCodePoints = 0;
        boolean truncated = false;
        int index = 0;
        while (index < length) {
            int cp = raw.codePointAt(index);
            index += Character.charCount(cp);
            if (cp == 0) {
                continue;
            }
            if (cp == '\r' || cp == '\n' || cp == '\t') {
                cp = ' ';
            } else if (Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT) {
                continue;
            } else if (!Character.isBmpCodePoint(cp)) {
                // Replace non-BMP glyphs (e.g. color emojis unsupported by standard PDF TTFs) with space.
                cp = ' ';
            }
            if (emittedCodePoints >= MAX_CELL_CHARS) {
                truncated = true;
                break;
            }
            cleaned.appendCodePoint(cp);
            emittedCodePoints++;
        }
        String result = cleaned.toString().strip();
        return truncated ? result + "..." : result;
    }

    static String formatText(String raw, boolean unicodeCapable) {
        String sanitized = sanitizePdfText(raw);
        if (unicodeCapable || sanitized.isEmpty()) {
            return sanitized;
        }
        String folded = sanitized.replace('\u0111', 'd').replace('\u0110', 'D');
        folded = COMBINING_MARKS.matcher(Normalizer.normalize(folded, Normalizer.Form.NFD)).replaceAll("");
        StringBuilder ascii = new StringBuilder(folded.length());
        for (int i = 0; i < folded.length(); i++) {
            char ch = folded.charAt(i);
            ascii.append(ch >= 0x20 && ch <= 0x7E ? ch : '?');
        }
        return ascii.toString();
    }

    private FontBundle createFontBundle() {
        if (regularFontBytes != null && boldFontBytes != null) {
            try {
                BaseFont regular = BaseFont.createFont(
                        "LiberationSans-Regular.ttf",
                        BaseFont.IDENTITY_H,
                        BaseFont.EMBEDDED,
                        false,
                        regularFontBytes,
                        null);
                BaseFont bold = BaseFont.createFont(
                        "LiberationSans-Bold.ttf",
                        BaseFont.IDENTITY_H,
                        BaseFont.EMBEDDED,
                        false,
                        boldFontBytes,
                        null);
                return new FontBundle(regular, bold, true);
            } catch (DocumentException | IOException exception) {
                log.warn("Could not initialize embedded Unicode PDF font, falling back to Helvetica: {}",
                        exception.getClass().getSimpleName());
            }
        }
        try {
            BaseFont regular = BaseFont.createFont(BaseFont.HELVETICA, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            BaseFont bold = BaseFont.createFont(BaseFont.HELVETICA_BOLD, BaseFont.WINANSI, BaseFont.NOT_EMBEDDED);
            return new FontBundle(regular, bold, false);
        } catch (DocumentException | IOException exception) {
            throw new IllegalStateException("Could not initialize fallback PDF fonts", exception);
        }
    }

    private static byte[] loadClasspathResource(String resourcePath) {
        try (InputStream input = BoardPdfExporter.class.getClassLoader().getResourceAsStream(resourcePath)) {
            return input == null ? null : input.readAllBytes();
        } catch (IOException exception) {
            log.warn("Could not read PDF font resource {}: {}", resourcePath, exception.getClass().getSimpleName());
            return null;
        }
    }

    private static final class FontBundle {
        final boolean unicodeCapable;
        final Font title;
        final Font subtitle;
        final Font sectionHeading;
        final Font kpiLabel;
        final Font kpiValue;
        final Font tableHeader;
        final Font body;
        final Font bodyBold;
        final Font footer;

        FontBundle(BaseFont regular, BaseFont bold, boolean unicodeCapable) {
            this.unicodeCapable = unicodeCapable;
            this.title = new Font(bold, 15f, Font.NORMAL, TEXT_PRIMARY);
            this.subtitle = new Font(regular, 9f, Font.NORMAL, TEXT_MUTED);
            this.sectionHeading = new Font(bold, 11f, Font.NORMAL, TEXT_PRIMARY);
            this.kpiLabel = new Font(regular, 8f, Font.NORMAL, TEXT_MUTED);
            this.kpiValue = new Font(bold, 12f, Font.NORMAL, TEXT_PRIMARY);
            this.tableHeader = new Font(bold, 8.5f, Font.NORMAL, Color.WHITE);
            this.body = new Font(regular, 8f, Font.NORMAL, TEXT_PRIMARY);
            this.bodyBold = new Font(bold, 8f, Font.NORMAL, TEXT_PRIMARY);
            this.footer = new Font(regular, 8f, Font.NORMAL, TEXT_MUTED);
        }
    }

    private static final class PageNumberFooter extends PdfPageEventHelper {
        private final Font footerFont;

        PageNumberFooter(Font footerFont) {
            this.footerFont = footerFont;
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            Rectangle page = document.getPageSize();
            ColumnText.showTextAligned(
                    writer.getDirectContent(),
                    Element.ALIGN_RIGHT,
                    new Phrase("DevFlow Board Export  |  Page " + writer.getPageNumber(), footerFont),
                    page.getRight() - document.rightMargin(),
                    document.bottomMargin() - 16f,
                    0f);
        }
    }
}
