package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardProgressColumnMetric;
import io.devflow.board.api.BoardProgressResponse;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.BoardExportSnapshot.ExportCustomFieldDefinition;
import io.devflow.board.internal.BoardExportSnapshot.ExportTaskRow;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Unit tests for sanitized OpenPDF board report generation and Vietnamese Unicode text fidelity (T-076). */
class BoardPdfExporterTest {

    private final BoardPdfExporter exporter = new BoardPdfExporter();

    @Test
    void generatesValidPdfWithProgressSummaryVietnameseTextCustomFieldsAndControlCharSanitization()
            throws Exception {
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID colTodo = UUID.randomUUID();
        UUID colDone = UUID.randomUUID();
        UUID assigneeId = UUID.randomUUID();
        UUID envField = UUID.randomUUID();
        UUID budgetField = UUID.randomUUID();
        UUID sevField = UUID.randomUUID();
        UUID dateField = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-13T10:00:00Z");

        BoardProgressResponse progress = new BoardProgressResponse(
                boardId, workspaceId, now, 14,
                2, 1, 1, 1, 0, 0, 0, 0, 50,
                List.of(
                        new BoardProgressColumnMetric(colTodo, "Cần làm", ColumnStatusCategory.TODO, 1),
                        new BoardProgressColumnMetric(colDone, "Hoàn thành", ColumnStatusCategory.DONE, 1)),
                List.of(),
                List.of());

        List<ExportCustomFieldDefinition> fields = List.of(
                new ExportCustomFieldDefinition(envField, "Môi trường", CustomFieldType.TEXT, 0),
                new ExportCustomFieldDefinition(budgetField, "Ngân sách", CustomFieldType.NUMBER, 1),
                new ExportCustomFieldDefinition(sevField, "Mức độ", CustomFieldType.SELECT, 2),
                new ExportCustomFieldDefinition(dateField, "Ngày triển khai", CustomFieldType.DATE, 3));

        List<ExportTaskRow> tasks = List.of(
                new ExportTaskRow(
                        UUID.randomUUID(),
                        "T-076",
                        "Xuất báo cáo\0\u0007\u001B tiếng Việt 🚀",
                        "Cần làm",
                        ColumnStatusCategory.TODO,
                        TaskPriority.HIGH,
                        TaskIssueType.FEATURE,
                        5,
                        assigneeId,
                        Instant.parse("2026-12-20T00:00:00Z"),
                        false,
                        now,
                        now,
                        List.of("Backend", "Export"),
                        Map.of(
                                envField, "Production\u0000\u0007",
                                budgetField, "1250.5",
                                sevField, "P1",
                                dateField, "2026-12-31")),
                new ExportTaskRow(
                        UUID.randomUUID(),
                        "T-077",
                        "Kiểm thử xong",
                        "Hoàn thành",
                        ColumnStatusCategory.DONE,
                        TaskPriority.LOW,
                        TaskIssueType.TASK,
                        2,
                        null,
                        null,
                        false,
                        now,
                        now,
                        List.of(),
                        Map.of()));

        BoardExportSnapshot snapshot = new BoardExportSnapshot(
                boardId, workspaceId, "Kế hoạch Phát triển", false, now, 14, false, false, 5_000,
                progress, fields, tasks);
        Map<UUID, UserSummary> assignees = Map.of(
                assigneeId, new UserSummary(assigneeId, "xuan@devflow.vn", "Lê Viết Xuân"));

        byte[] pdf = exporter.render(snapshot, assignees);

        assertThat(pdf.length).isGreaterThan(500);
        String header = new String(pdf, 0, 5, StandardCharsets.US_ASCII);
        assertThat(header).isEqualTo("%PDF-");

        try (PdfReader reader = new PdfReader(pdf)) {
            assertThat(reader.getNumberOfPages()).isGreaterThanOrEqualTo(1);
            StringBuilder extracted = new StringBuilder();
            PdfTextExtractor extractor = new PdfTextExtractor(reader);
            for (int page = 1; page <= reader.getNumberOfPages(); page++) {
                extracted.append(extractor.getTextFromPage(page)).append('\n');
            }
            String text = extracted.toString();
            assertThat(text).contains("Kế hoạch Phát triển");
            assertThat(text).contains("Progress Summary");
            assertThat(text).contains("50%");
            assertThat(text).contains("Cần làm");
            assertThat(text).contains("T-076");
            assertThat(text).contains("Xuất báo cáo");
            assertThat(text).contains("Lê Viết Xuân");
            assertThat(text).contains("Môi trường");
            assertThat(text).contains("Production");
            assertThat(text).contains("1250.5");
            assertThat(text).contains("2026-12-31");
            assertThat(text).doesNotContain("\0");
            assertThat(text).doesNotContain("\u0007");
            assertThat(text).doesNotContain("\u001B");
        }
    }

    @Test
    void rendersCombinedCustomFieldColumnWhenMoreThanFourFieldsAndHandlesEmptyBoard() throws Exception {
        UUID boardId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-13T10:00:00Z");
        BoardProgressResponse progress = new BoardProgressResponse(
                boardId, workspaceId, now, 14, 1, 1, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of(), List.of());

        UUID f1 = UUID.randomUUID();
        UUID f2 = UUID.randomUUID();
        UUID f3 = UUID.randomUUID();
        UUID f4 = UUID.randomUUID();
        UUID f5 = UUID.randomUUID();
        List<ExportCustomFieldDefinition> fiveFields = List.of(
                new ExportCustomFieldDefinition(f1, "F1", CustomFieldType.TEXT, 0),
                new ExportCustomFieldDefinition(f2, "F2", CustomFieldType.NUMBER, 1),
                new ExportCustomFieldDefinition(f3, "F3", CustomFieldType.SELECT, 2),
                new ExportCustomFieldDefinition(f4, "F4", CustomFieldType.DATE, 3),
                new ExportCustomFieldDefinition(f5, "F5", CustomFieldType.TEXT, 4));

        List<ExportTaskRow> tasks = List.of(new ExportTaskRow(
                UUID.randomUUID(),
                "T-080",
                "Combined Fields Task",
                "Todo",
                ColumnStatusCategory.TODO,
                TaskPriority.MEDIUM,
                TaskIssueType.TASK,
                3,
                null,
                null,
                false,
                now,
                now,
                List.of(),
                Map.of(
                        f1, "Alpha",
                        f2, "99",
                        f3, "P1",
                        f4, "2026-12-31",
                        f5, "Extra")));

        BoardExportSnapshot combinedSnapshot = new BoardExportSnapshot(
                boardId, workspaceId, "Five Fields Board", false, now, 14, false, false, 5_000,
                progress, fiveFields, tasks);

        byte[] combinedPdf = exporter.render(combinedSnapshot, Map.of());
        try (PdfReader reader = new PdfReader(combinedPdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            // Narrow table cells may wrap long hyphenated dates across lines (e.g., "2026-12-\n 31").
            String normalized = text.replaceAll("-\\s+", "-").replaceAll("\\s+", " ");
            assertThat(normalized).contains("Custom Fields");
            assertThat(normalized).contains("F1: Alpha | F2: 99 | F3: P1 | F4: 2026-12-31 | F5: Extra");
        }

        BoardExportSnapshot emptySnapshot = new BoardExportSnapshot(
                boardId, workspaceId, "Empty Board", true, now, 14, false, false, 5_000,
                progress, fiveFields, List.of());

        byte[] pdf = exporter.render(emptySnapshot, Map.of());
        try (PdfReader reader = new PdfReader(pdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1);
            assertThat(text).contains("Empty Board [Archived]");
            assertThat(text).contains("No tasks available for this export.");
        }
    }

    @Test
    void sanitizesControlCharactersAndSupportsAsciiFallback() {
        assertThat(BoardPdfExporter.sanitizePdfText("Hello\0\u0007\nWorld\t!")).isEqualTo("Hello World !");
        assertThat(BoardPdfExporter.formatText("Kế hoạch Đợt 1", false)).isEqualTo("Ke hoach Dot 1");
    }
}
