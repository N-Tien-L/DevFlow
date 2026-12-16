package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatWebhookCipherTest {
    private static final String KEY = Base64.getEncoder().encodeToString(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
    private static final UUID WORKSPACE = UUID.fromString("c0630000-0000-4000-8000-000000000001");
    private static final UUID WEBHOOK = UUID.fromString("c0630000-0000-4000-8000-000000000002");
    private static final UUID OTHER_WORKSPACE = UUID.fromString("c0630000-0000-4000-8000-000000000003");
    private static final UUID OTHER_WEBHOOK = UUID.fromString("c0630000-0000-4000-8000-000000000004");
    /** Synthetic stand-in for a provider path token. No real credential appears in this suite. */
    private static final String PATH_TOKEN = "fixture-webhook-path-token-8KQ2ZP";
    private static final String URL = "https://hooks.slack.com/services/T000/B000/" + PATH_TOKEN;

    private static ChatWebhookCipher cipher(String key, int version) {
        NotificationWebhookProperties properties = new NotificationWebhookProperties();
        properties.setKey(key);
        properties.setCurrentKeyVersion(version);
        return new ChatWebhookCipher(properties);
    }

    @Test
    void roundTripsAndNeverStoresTheUrlInPlaintext() {
        ChatWebhookCipher cipher = cipher(KEY, 1);

        String envelope = cipher.encrypt(WORKSPACE, WEBHOOK, URL);

        assertThat(envelope).startsWith("v1:1:").doesNotContain(URL).doesNotContain(PATH_TOKEN);
        assertThat(cipher.decrypt(WORKSPACE, WEBHOOK, envelope)).isEqualTo(URL);
        assertThat(cipher.available()).isTrue();
    }

    @Test
    void usesAFresh96BitNonceForEveryWrite() {
        ChatWebhookCipher cipher = cipher(KEY, 1);
        Set<String> envelopes = new HashSet<>();
        for (int i = 0; i < 25; i++) {
            String envelope = cipher.encrypt(WORKSPACE, WEBHOOK, URL);
            envelopes.add(envelope);
            assertThat(Base64.getUrlDecoder().decode(envelope.split(":", 3)[2])).hasSizeGreaterThan(12 + 16);
        }
        assertThat(envelopes).hasSize(25);
    }

    @Test
    void rejectsAnEnvelopeMovedToAnotherWorkspaceOrWebhook() {
        ChatWebhookCipher cipher = cipher(KEY, 1);
        String envelope = cipher.encrypt(WORKSPACE, WEBHOOK, URL);

        assertThatThrownBy(() -> cipher.decrypt(OTHER_WORKSPACE, WEBHOOK, envelope))
                .isInstanceOf(ChatWebhookException.class)
                .hasMessageNotContaining(PATH_TOKEN);
        assertThatThrownBy(() -> cipher.decrypt(WORKSPACE, OTHER_WEBHOOK, envelope))
                .isInstanceOf(ChatWebhookException.class)
                .hasMessageNotContaining(PATH_TOKEN);
        assertThatThrownBy(() -> cipher.decrypt(OTHER_WORKSPACE, OTHER_WEBHOOK, envelope))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void rejectsTruncatedForeignVersionAndTamperedEnvelopes() {
        ChatWebhookCipher cipher = cipher(KEY, 1);
        String payload = cipher.encrypt(WORKSPACE, WEBHOOK, URL).split(":", 3)[2];

        for (String broken : new String[] {
                "v1:1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[12]),
                "v1:1:",
                "v2:1:" + payload,
                "v1:2:" + payload,
                "v1:x:" + payload,
                "v1:1:not-base64!!",
                "not-an-envelope",
                ""}) {
            assertThatThrownBy(() -> cipher.decrypt(WORKSPACE, WEBHOOK, broken))
                    .as("envelope %s", broken)
                    .isInstanceOf(ChatWebhookException.class);
        }

        // Flip a byte in the middle of the sealed body so the GCM tag check must fail.
        byte[] raw = Base64.getUrlDecoder().decode(payload);
        raw[raw.length / 2] ^= 0x5a;
        String tampered = "v1:1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        assertThatThrownBy(() -> cipher.decrypt(WORKSPACE, WEBHOOK, tampered))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void failsClosedWithoutAValid256BitKey() {
        for (String key : new String[] {null, "", "   ", "not-base64!!",
                Base64.getEncoder().encodeToString(new byte[16]),
                Base64.getEncoder().encodeToString(new byte[31])}) {
            ChatWebhookCipher cipher = cipher(key, 1);
            assertThat(cipher.available()).as("key %s", key).isFalse();
            assertThatThrownBy(() -> cipher.encrypt(WORKSPACE, WEBHOOK, URL))
                    .isInstanceOf(ChatWebhookException.class)
                    .hasMessageNotContaining(PATH_TOKEN);
        }
        assertThat(cipher(KEY, 0).available()).isFalse();
        assertThatThrownBy(() -> cipher(KEY, 0).encrypt(WORKSPACE, WEBHOOK, URL))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void rejectsMissingInputsAndNeverEchoesTheUrl() {
        ChatWebhookCipher cipher = cipher(KEY, 1);
        assertThatThrownBy(() -> cipher.encrypt(WORKSPACE, WEBHOOK, null))
                .isInstanceOf(ChatWebhookException.class);
        assertThatThrownBy(() -> cipher.encrypt(WORKSPACE, WEBHOOK, "  "))
                .isInstanceOf(ChatWebhookException.class);
        assertThatThrownBy(() -> cipher.encrypt(null, WEBHOOK, URL))
                .isInstanceOf(ChatWebhookException.class)
                .hasMessageNotContaining(PATH_TOKEN);
        assertThatThrownBy(() -> cipher.decrypt(WORKSPACE, WEBHOOK, null))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void stampsTheConfiguredKeyVersion() {
        ChatWebhookCipher cipher = cipher(KEY, 7);
        String envelope = cipher.encrypt(WORKSPACE, WEBHOOK, URL);
        assertThat(envelope).startsWith("v1:7:");
        assertThat(cipher.decrypt(WORKSPACE, WEBHOOK, envelope)).isEqualTo(URL);
    }
}
