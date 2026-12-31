package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DraftPrPreviewPayloadTest {
    @Test
    void roundTripsCanonicalDiffAndExactFileBytes() {
        String diff = "diff --git a/src/a.txt b/src/a.txt\n@@ -1 +1 @@\n-a\n+b\n";
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("z/b.bin", new byte[]{0, 1, (byte) 255, 127});
        files.put("src/a.txt", "naïve\n".getBytes(StandardCharsets.UTF_8));

        DraftPrPreviewPayload.Decoded decoded = DraftPrPreviewPayload.decode(
                DraftPrPreviewPayload.encode(diff, files));

        assertThat(decoded.diff()).isEqualTo(diff);
        assertThat(decoded.files()).containsOnlyKeys("src/a.txt", "z/b.bin");
        assertThat(decoded.files().get("src/a.txt"))
                .isEqualTo("naïve\n".getBytes(StandardCharsets.UTF_8));
        assertThat(decoded.files().get("z/b.bin")).isEqualTo(new byte[]{0, 1, (byte) 255, 127});
    }

    @Test
    void rejectsMalformedPayload() {
        assertThatThrownBy(() -> DraftPrPreviewPayload.decode("not-base64!"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> DraftPrPreviewPayload.decode(""))
                .isInstanceOf(IllegalStateException.class);
    }
}
