package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PlainTextTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "R&D: a < b", "Fix List<String> parsing", "<script>alert(1)</script>", "keep &amp; literal",
            "Kế hoạch 🚀 quý 4", "x <- y && z > 0"})
    void keepsTypedTextUnchanged(String typed) {
        assertThat(PlainText.singleLine(typed)).isEqualTo(typed);
        assertThat(PlainText.multiLine(typed)).isEqualTo(typed);
    }

    @Test
    void singleLineTrimsCollapsesWhitespaceAndDropsInvisibleCharacters() {
        assertThat(PlainText.singleLine("  To\t \r\n do\u00A0\u00A0now \u0000")).isEqualTo("To do now");
        assertThat(PlainText.singleLine("Re\u00ADlease\u200B\u0007")).isEqualTo("Release");
    }

    @Test
    void multiLineKeepsLineBreaksAndIndentationButDropsControlCharacters() {
        assertThat(PlainText.multiLine("  one\r\n\ttwo  three\rfour\u0000\u0007\n\n")).isEqualTo("one\n\ttwo  three\nfour");
    }

    @Test
    void detectsTextNobodyCanSee() {
        assertThat(PlainText.hasVisibleText(null)).isFalse();
        assertThat(PlainText.hasVisibleText(" \u00A0\u2003\u200B\u2060\n")).isFalse();
        assertThat(PlainText.hasVisibleText("<b></b>")).isTrue();
    }
}
