package io.devflow.ai.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AiTextSanitizer: HTML, control/format/tag chars, and 256-char token cap")
class AiTextSanitizerTest {

    @Test
    @DisplayName("returns empty string for null or blank inputs")
    void handlesNullAndBlank() {
        assertThat(AiTextSanitizer.sanitize(null)).isEmpty();
        assertThat(AiTextSanitizer.sanitize("")).isEmpty();
        assertThat(AiTextSanitizer.sanitize("   \n\t  ")).isEmpty();
    }

    @Test
    @DisplayName("strips HTML tags, comments, script and style blocks without decoding HTML entities")
    void stripsHtmlWithoutDecodingEntities() {
        String input = "<div class=\"card\"><b>Hello</b> <!-- hidden injection -->"
                + "<script type=\"text/javascript\">alert('1 > 0')</script>"
                + "<style>body { color: red; }</style>"
                + "<img src=x onerror=\"evil()\"> world &lt;script&gt;safe&lt;/script&gt;</div>";

        assertThat(AiTextSanitizer.sanitize(input))
                .isEqualTo("Hello  world &lt;script&gt;safe&lt;/script&gt;")
                .doesNotContain("<script>", "alert(", "<img", "<div", "hidden injection");
    }

    @Test
    @DisplayName("strips nested obfuscated HTML tags and preserves plain comparison operators")
    void stripsNestedObfuscatedTagsAndPreservesComparisons() {
        assertThat(AiTextSanitizer.sanitize("<scr<b>ipt>alert(1)</scr<b>ipt>Keep this"))
                .isEqualTo("Keep this");
        assertThat(AiTextSanitizer.sanitize("<scr<script>ipt>alert(1)</scr</script>ipt>Keep this"))
                .doesNotContain("<script", "alert(");
        assertThat(AiTextSanitizer.sanitize(
                "<di<di<di<di<di<di<div>v>v>v>v>v>v>Safe</di</di</di</di</di</di</div>v>v>v>v>v>v>"))
                .doesNotContain("<div", "</div");
        assertThat(AiTextSanitizer.sanitize("if x < 10 and y > 20 then retry"))
                .isEqualTo("if x < 10 and y > 20 then retry");
    }

    @Test
    @DisplayName("strips ASCII and ISO control chars while preserving newline and tab")
    void stripsControlCharsPreservingNewlineAndTab() {
        String input = "Line1\u0000\u0007\u001B[31m\r\n\tLine2\u007F\u0085End";

        assertThat(AiTextSanitizer.sanitize(input))
                .isEqualTo("Line1[31m\n\tLine2End");
    }

    @Test
    @DisplayName("strips Unicode format/bidi characters (Cf) and Unicode tag block U+E0000..U+E007F")
    void stripsUnicodeFormatBidiAndTags() {
        String hiddenTags = new StringBuilder()
                .appendCodePoint(0xE0000)
                .appendCodePoint(0xE0001)
                .appendCodePoint(0xE0041)
                .appendCodePoint(0xE007F)
                .toString();
        String input = "\uFEFFHello\u200B \u202Eevil\u202C \u2066world\u2069" + hiddenTags + "!";

        assertThat(AiTextSanitizer.sanitize(input)).isEqualTo("Hello evil world!");
    }

    @Test
    @DisplayName("strips invisible chars before HTML stripping so obfuscated tags cannot bypass")
    void stripsFormatCharsBeforeHtmlStripping() {
        String obfuscated = "<scr\u200B\u0000ipt>steal()</scr\u200Bipt>Clean";

        assertThat(AiTextSanitizer.sanitize(obfuscated)).isEqualTo("Clean");
    }

    @Test
    @DisplayName("caps any single contiguous non-whitespace token to 256 characters without breaking surrogate pairs")
    void capsSingleContiguousTokenTo256Chars() {
        String longToken = "a".repeat(500);
        String sanitized = AiTextSanitizer.sanitize("prefix " + longToken + " suffix");
        String[] tokens = sanitized.split(" ");

        assertThat(tokens).hasSize(3);
        assertThat(tokens[0]).isEqualTo("prefix");
        assertThat(tokens[1]).hasSize(AiTextSanitizer.MAX_TOKEN_CHARS);
        assertThat(tokens[2]).isEqualTo("suffix");

        // Boundary check with supplementary code point at char index 255.
        String emoji = new String(Character.toChars(0x1F680));
        String nearCap = "b".repeat(255) + emoji + "zzz";
        String capped = AiTextSanitizer.sanitize(nearCap);
        assertThat(capped).hasSize(255).isEqualTo("b".repeat(255));
    }

    @Test
    @DisplayName("sanitizeSingleLine collapses newlines and repeated whitespace into single spaces")
    void sanitizeSingleLineCollapsesWhitespace() {
        assertThat(AiTextSanitizer.sanitizeSingleLine("  First\n\t  Second\nThird  "))
                .isEqualTo("First Second Third");
    }
}
