package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DraftPrPatchTest {
    private static final String INVALID = "Invalid patch";

    private static String lines(String... values) {
        return String.join("\n", values) + "\n";
    }

    private static void assertInvalidParse(String diff) {
        assertThatThrownBy(() -> DraftPrPatch.parse(diff))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(INVALID);
    }

    private static void assertInvalidApply(DraftPrPatch patch, Map<String, byte[]> files) {
        assertThatThrownBy(() -> patch.apply(files))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(INVALID);
    }

    @Test
    void appliesKnownGoodGitDiffToExactBytes() {
        String diff = lines(
                "diff --git a/file.txt b/file.txt",
                "index 1234567..89abcde 100644",
                "--- a/file.txt",
                "+++ b/file.txt",
                "@@ -1,3 +1,4 @@",
                " alpha",
                "-beta",
                "+BETA",
                "+extra",
                " gamma");
        DraftPrPatch patch = DraftPrPatch.parse(diff);
        Map<String, byte[]> base = Map.of(
                "file.txt", "alpha\nbeta\ngamma\n".getBytes(StandardCharsets.UTF_8));

        DraftPrPatch.Result result = patch.apply(base);

        assertThat(patch.paths()).containsExactly("file.txt");
        assertThat(result.files()).containsOnlyKeys("file.txt");
        assertThat(result.files().get("file.txt"))
                .isEqualTo("alpha\nBETA\nextra\ngamma\n".getBytes(StandardCharsets.UTF_8));
        assertThat(result.digest()).matches("[0-9a-f]{64}");
        assertThat(result.diff()).isEqualTo(diff);
    }

    @Test
    void supportsNoNewlineMarkerOnBothSides() {
        String diff = lines(
                "--- a/n.txt",
                "+++ b/n.txt",
                "@@ -1 +1 @@",
                "-old",
                "\\ No newline at end of file",
                "+new",
                "\\ No newline at end of file");
        DraftPrPatch patch = DraftPrPatch.parse(diff);

        DraftPrPatch.Result result = patch.apply(Map.of(
                "n.txt", "old".getBytes(StandardCharsets.UTF_8)));

        assertThat(result.files().get("n.txt"))
                .isEqualTo("new".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void producesStableDigestAndDefensiveImmutableOutputs() {
        String diff = lines(
                "--- a/z.txt",
                "+++ b/z.txt",
                "@@ -1 +1 @@",
                "-z",
                "+Z",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -1 +1 @@",
                "-a",
                "+A");
        DraftPrPatch patch = DraftPrPatch.parse(diff);
        Map<String, byte[]> base = new LinkedHashMap<>();
        base.put("z.txt", "z\n".getBytes(StandardCharsets.UTF_8));
        base.put("a.txt", "a\n".getBytes(StandardCharsets.UTF_8));

        DraftPrPatch.Result first = patch.apply(base);
        DraftPrPatch.Result second = patch.apply(base);

        assertThat(patch.paths()).containsExactly("a.txt", "z.txt");
        assertThat(first.files().keySet()).containsExactly("a.txt", "z.txt");
        assertThat(first.digest()).isEqualTo(second.digest());

        byte[] exposed = first.files().get("a.txt");
        exposed[0] = 'X';
        assertThat(first.files().get("a.txt"))
                .isEqualTo("A\n".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> first.files().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsContextMismatchAndInvalidBaseUtf8() {
        DraftPrPatch patch = DraftPrPatch.parse(lines(
                "--- a/f.txt",
                "+++ b/f.txt",
                "@@ -1,2 +1,2 @@",
                " one",
                "-two",
                "+TWO"));
        assertInvalidApply(patch, Map.of(
                "f.txt", "one\nwrong\n".getBytes(StandardCharsets.UTF_8)));

        DraftPrPatch simple = DraftPrPatch.parse(lines(
                "--- a/f.txt",
                "+++ b/f.txt",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidApply(simple, Map.of(
                "f.txt", new byte[] {(byte) 0xC3, 0x28}));
    }

    @Test
    void rejectsUnsafeAndCollidingPaths() {
        assertInvalidParse(lines(
                "--- a/../secret",
                "+++ b/../secret",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/.git/config",
                "+++ b/.git/config",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/.GitHub/workflows/x.yml",
                "+++ b/.GitHub/workflows/x.yml",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/.GITMODULES",
                "+++ b/.GITMODULES",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/A.txt",
                "+++ b/A.txt",
                "@@ -1 +1 @@",
                "-a",
                "+b",
                "--- a/a.txt",
                "+++ b/a.txt",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/dir",
                "+++ b/dir",
                "@@ -1 +1 @@",
                "-a",
                "+b",
                "--- a/dir/file",
                "+++ b/dir/file",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
    }

    @Test
    void rejectsModesRenamesBinaryAndWholeFileChanges() {
        String baseHeaders = lines(
                "--- a/f",
                "+++ b/f",
                "@@ -1 +1 @@",
                "-a",
                "+b");
        assertInvalidParse(lines(
                "--- /dev/null",
                "+++ b/f",
                "@@ -0,0 +1 @@",
                "+b"));
        assertInvalidParse(lines(
                "--- a/f",
                "+++ /dev/null",
                "@@ -1 +0,0 @@",
                "-a"));
        assertInvalidParse(lines(
                "diff --git a/f b/f",
                "index 1111111..2222222 120000",
                "--- a/f",
                "+++ b/f",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "diff --git a/f b/f",
                "new file mode 100644",
                "--- a/f",
                "+++ b/f",
                "@@ -0,0 +1 @@",
                "+b"));
        assertInvalidParse(lines(
                "diff --git a/f b/f",
                "rename from f",
                "rename to g",
                "--- a/f",
                "+++ b/g",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        assertThat(baseHeaders).isNotEmpty();
    }

    @Test
    void rejectsWrongRangesOverlapsAndNoOp() {
        assertInvalidParse(lines(
                "--- a/f",
                "+++ b/f",
                "@@ -2 +1 @@",
                "-a",
                "+b"));
        assertInvalidParse(lines(
                "--- a/f",
                "+++ b/f",
                "@@ -1 +1 @@",
                "-a",
                "+b",
                "@@ -1 +1 @@",
                "-c",
                "+d"));
        DraftPrPatch noOp = DraftPrPatch.parse(lines(
                "--- a/f",
                "+++ b/f",
                "@@ -1 +1 @@",
                "-same",
                "+same"));
        assertInvalidApply(noOp, Map.of(
                "f", "same\n".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void enforcesTenFileLimit() {
        DraftPrPatch.parse(multiFilePatch(10));
        assertInvalidParse(multiFilePatch(11));
    }

    private static String multiFilePatch(int count) {
        List<String> values = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            values.add("--- a/f" + i + ".txt");
            values.add("+++ b/f" + i + ".txt");
            values.add("@@ -1 +1 @@");
            values.add("-old");
            values.add("+new");
        }
        return lines(values.toArray(String[]::new));
    }

    @Test
    void enforcesCanonicalByteLimitWithMultibyteText() {
        DraftPrPatch.parse(largeDiff(100_000));
        assertInvalidParse(largeDiff(100_001));
    }

    private static String largeDiff(int targetBytes) {
        String prefix = "--- a/f.txt\n+++ b/f.txt\n@@ -0,0 +1 @@\n+";
        int payloadBytes = targetBytes - prefix.getBytes(StandardCharsets.UTF_8).length - 1;
        int pairs = payloadBytes / 2;
        StringBuilder payload = new StringBuilder(payloadBytes);
        payload.append("\u00e9".repeat(pairs));
        if ((payloadBytes & 1) != 0) {
            payload.append('a');
        }
        return prefix + payload + "\n";
    }

    @Test
    void enforcesOneMiBBaseBound() {
        DraftPrPatch patch = DraftPrPatch.parse(lines(
                "--- a/big.txt",
                "+++ b/big.txt",
                "@@ -1 +1 @@",
                "-a",
                "+b"));
        byte[] big = new byte[1_048_577];
        java.util.Arrays.fill(big, (byte) 'a');
        assertInvalidApply(patch, Map.of("big.txt", big));
    }

    @Test
    void enforcesInclusivePerFileBoundInSharedValidator() {
        DraftPrPatch.validateFileBounds(Map.of("exact.txt", new byte[524_288]));
        assertThatThrownBy(() -> DraftPrPatch.validateFileBounds(Map.of("over.txt", new byte[524_289])))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(INVALID);
    }
}
