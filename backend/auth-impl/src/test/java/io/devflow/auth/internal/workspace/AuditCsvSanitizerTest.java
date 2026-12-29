package io.devflow.auth.internal.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.auth.internal.support.UuidOrder;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditCsvSanitizerTest {

    @Test
    void neutralizesAllFormulaLeadingCharactersAtIndexZeroAndAfterIgnorablePrefix() {
        for (String value : List.of("=1+1", "+1", "-1", "@SUM", "\t=1", "\r=1", "\n=1",
                "\u000B=1", "\u000C=1", " \u200B=1", "\uFEFF@cmd", "\u0001+cmd")) {
            assertThat(AuditCsvSanitizer.isFormulaInjectionRisk(value)).as(value).isTrue();
            String encoded = AuditCsvSanitizer.encodeCell(value);
            assertThat(encoded).as(value).startsWith("\"'");
            assertThat(encoded).endsWith("\"");
        }
        assertThat(AuditCsvSanitizer.isFormulaInjectionRisk("normal text")).isFalse();
        assertThat(AuditCsvSanitizer.encodeCell("normal text")).isEqualTo("\"normal text\"");
    }

    @Test
    void stripsNulNormalizesLineBreaksAndDoublesQuotes() {
        String encoded = AuditCsvSanitizer.encodeCell("a\0b\r\nc\rd\"e");
        assertThat(encoded).isEqualTo("\"ab\nc\nd\"\"e\"");
    }

    @Test
    void quotesEveryCellIncludingEmpty() {
        String row = AuditCsvSanitizer.encodeRow(List.of("id", "", "x,y"));
        assertThat(row).isEqualTo("\"id\",\"\",\"x,y\"\r\n");
    }

    @Test
    void ordersUuidsAsUnsigned128BitValues() {
        UUID high = UUID.fromString("80000000-0000-0000-0000-000000000000");
        UUID low = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
        assertThat(UuidOrder.compareUnsigned(low, high)).isLessThan(0);
        assertThat(UuidOrder.compareUnsigned(high, low)).isGreaterThan(0);
        assertThat(UuidOrder.compareUnsigned(high, high)).isZero();
    }
}
