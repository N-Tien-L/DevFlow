package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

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

class BoardCsvExporterTest {

    @Test
    void writesTheWholeDocumentOnceAsUtf8WithBom() {
        UUID field = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-28T00:00:00Z");
        var task = new ExportTaskRow(UUID.randomUUID(), "DF-1", "Tiếng Việt \"nháy\" 😀", "Việc", ColumnStatusCategory.TODO,
                TaskPriority.LOW, TaskIssueType.TASK, 3, null, null, false, now, now, List.of("nhãn"),
                Map.of(field, "=1+1"));
        var progress = new BoardProgressResponse(UUID.randomUUID(), UUID.randomUUID(), now, 14,
                1, 0, 1, 1, 0, 0, 0, 1, 0, List.of(), List.of(), List.of());
        var snapshot = new BoardExportSnapshot(UUID.randomUUID(), UUID.randomUUID(), "Bảng", false, now, 14, false,
                false, 5_000, progress, List.of(new ExportCustomFieldDefinition(field, "Ghi chú",
                CustomFieldType.TEXT, 0)), List.of(task));

        byte[] document = new BoardCsvExporter().render(snapshot, Map.of());

        assertThat(document).startsWith(0xEF, 0xBB, 0xBF);
        String text = new String(document, 3, document.length - 3, StandardCharsets.UTF_8);
        assertThat(text).startsWith("Board Progress Summary\r\nBoard,Bảng,")
                .containsOnlyOnce("Task Key,Title,")
                .endsWith("DF-1,\"Tiếng Việt \"\"nháy\"\" 😀\",Việc,TODO,LOW,TASK,3,Unassigned,,nhãn,No,"
                        + "2026-12-28T00:00:00Z,2026-12-28T00:00:00Z,'=1+1\r\n");
    }
}
