package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.board.api.CustomFieldType;
import io.devflow.board.internal.BoardExportSnapshot.ExportCustomFieldDefinition;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Unit tests for OWASP CSV formula-injection neutralization and RFC 4180 encoding (T-076). */
class CsvExportSanitizerTest {

    @Test
    void neutralizesFormulaInjectionPrefixesRawAndWithLeadingWhitespaceOrControlChars() {
        assertThat(CsvExportSanitizer.encodeCell("=HYPERLINK(\"https://evil.com\",\"Click\")"))
                .isEqualTo("\"'=HYPERLINK(\"\"https://evil.com\"\",\"\"Click\"\")\"");
        assertThat(CsvExportSanitizer.encodeCell("+1+1")).isEqualTo("'+1+1");
        assertThat(CsvExportSanitizer.encodeCell("-2")).isEqualTo("'-2");
        assertThat(CsvExportSanitizer.encodeCell("@SUM(A1:A5)")).isEqualTo("'@SUM(A1:A5)");
        assertThat(CsvExportSanitizer.encodeCell("\t=1+1")).isEqualTo("\"'\t=1+1\"");
        assertThat(CsvExportSanitizer.encodeCell("\r=cmd|' /C calc'!A0")).isEqualTo("\"'\n=cmd|' /C calc'!A0\"");
        assertThat(CsvExportSanitizer.encodeCell("   =1+1")).isEqualTo("\"'   =1+1\"");
        assertThat(CsvExportSanitizer.encodeCell("\u200B=1+1")).isEqualTo("'\u200B=1+1");
        assertThat(CsvExportSanitizer.encodeCell("\0=1+1")).isEqualTo("'=1+1");
    }

    @Test
    void encodesRfc4180QuotesCommasNewlinesAndVietnameseTextCleanly() {
        assertThat(CsvExportSanitizer.encodeCell(null)).isEqualTo("");
        assertThat(CsvExportSanitizer.encodeCell("")).isEqualTo("");
        assertThat(CsvExportSanitizer.encodeCell("Plain text")).isEqualTo("Plain text");
        assertThat(CsvExportSanitizer.encodeCell("Tiếng Việt có dấu")).isEqualTo("Tiếng Việt có dấu");
        assertThat(CsvExportSanitizer.encodeCell("Hello, \"World\"")).isEqualTo("\"Hello, \"\"World\"\"\"");
        assertThat(CsvExportSanitizer.encodeCell("Line 1\r\nLine 2")).isEqualTo("\"Line 1\nLine 2\"");
        assertThat(CsvExportSanitizer.encodeCell("a\0b")).isEqualTo("ab");

        String row = CsvExportSanitizer.encodeRow(List.of("T-001", "Fix, \"quote\"", "=1+1"));
        assertThat(row).isEqualTo("T-001,\"Fix, \"\"quote\"\"\",'=1+1\r\n");
    }

    @Test
    void prependsUtf8Bom() {
        byte[] bytes = CsvExportSanitizer.toUtf8WithBom("Header\r\nTiếng Việt\r\n");
        assertThat(bytes.length).isGreaterThan(3);
        assertThat(bytes[0]).isEqualTo((byte) 0xEF);
        assertThat(bytes[1]).isEqualTo((byte) 0xBB);
        assertThat(bytes[2]).isEqualTo((byte) 0xBF);
        assertThat(new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8))
                .isEqualTo("Header\r\nTiếng Việt\r\n");
    }

    @Test
    void sanitizesFilenameSlugsSafely() {
        assertThat(CsvExportSanitizer.sanitizeFilenameSlug("Kế hoạch Đợt #1 / Prod!"))
                .isEqualTo("ke-hoach-dot-1-prod");
        assertThat(CsvExportSanitizer.sanitizeFilenameSlug("../../etc/passwd"))
                .isEqualTo("etc-passwd");
        assertThat(CsvExportSanitizer.sanitizeFilenameSlug("   !!!   "))
                .isEqualTo("board");
        assertThat(CsvExportSanitizer.sanitizeFilenameSlug(null))
                .isEqualTo("board");
        assertThat(CsvExportSanitizer.sanitizeFilenameSlug("a".repeat(120)).length())
                .isLessThanOrEqualTo(60);
    }

    @Test
    void disambiguatesCollidingCustomFieldCsvHeadersIteratively() {
        List<ExportCustomFieldDefinition> fields = List.of(
                new ExportCustomFieldDefinition(UUID.randomUUID(), "Priority (Custom)", CustomFieldType.TEXT, 0),
                new ExportCustomFieldDefinition(UUID.randomUUID(), "Priority", CustomFieldType.TEXT, 1),
                new ExportCustomFieldDefinition(UUID.randomUUID(), "Priority (Custom 2)", CustomFieldType.TEXT, 2));

        List<String> headers = BoardCsvExporter.buildTaskHeaders(fields);

        assertThat(headers).contains("Priority", "Priority (Custom)", "Priority (Custom 2)", "Priority (Custom 2) (Custom)");
        assertThat(headers.stream().map(h -> h.toLowerCase(java.util.Locale.ROOT)).distinct().count())
                .isEqualTo(headers.size());
    }
}
