package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import org.junit.jupiter.api.Test;

class ChatWebhookUrlMaskerTest {
    /** Synthetic stand-in for a provider path token. No real credential appears in this suite. */
    private static final String PATH_TOKEN = "fixture-webhook-path-token-8KQ2ZP";

    @Test
    void masksEverythingButTheHostFirstSegmentAndLastFourCharacters() {
        String masked = ChatWebhookUrlMasker.mask(URI.create(
                "https://hooks.slack.com/services/T000/B000/" + PATH_TOKEN));

        assertThat(masked).isEqualTo("https://hooks.slack.com/services/\u2026/****Q2ZP");
        assertThat(masked).doesNotContain(PATH_TOKEN).doesNotContain("T000").doesNotContain("B000");
    }

    @Test
    void keepsTheDesignD5ShapeForDiscordAndTeams() {
        assertThat(ChatWebhookUrlMasker.mask(URI.create(
                "https://discord.com/api/webhooks/1234567890/" + PATH_TOKEN)))
                .isEqualTo("https://discord.com/api/\u2026/****Q2ZP");
        assertThat(ChatWebhookUrlMasker.mask(URI.create(
                "https://acme.webhook.office.com/webhookb2/" + PATH_TOKEN)))
                .isEqualTo("https://acme.webhook.office.com/webhookb2/\u2026/****Q2ZP");
    }

    @Test
    void hidesSingleSegmentPathsAndShortPathsEntirelyAndToleratesMissingPaths() {
        assertThat(ChatWebhookUrlMasker.mask(URI.create("https://hooks.slack.com/a")))
                .isEqualTo("https://hooks.slack.com/\u2026/****");
        String singleSegmentMasked = ChatWebhookUrlMasker.mask(
                URI.create("https://hooks.slack.com/" + PATH_TOKEN));
        assertThat(singleSegmentMasked).isEqualTo("https://hooks.slack.com/\u2026/****Q2ZP");
        assertThat(singleSegmentMasked).doesNotContain(PATH_TOKEN);
        assertThat(ChatWebhookUrlMasker.mask(URI.create("https://hooks.slack.com")))
                .isEqualTo("https://hooks.slack.com/\u2026/****");
        assertThat(ChatWebhookUrlMasker.mask(URI.create("https://hooks.slack.com/")))
                .isEqualTo("https://hooks.slack.com/\u2026/****");
    }

    @Test
    void neverLeaksQueryOrFragmentAndStaysWithinTheColumnLimit() {
        String masked = ChatWebhookUrlMasker.mask(URI.create(
                "https://hooks.slack.com/services/" + PATH_TOKEN + "?token=" + PATH_TOKEN + "#frag"));
        assertThat(masked).doesNotContain("token=").doesNotContain("#").doesNotContain(PATH_TOKEN);

        String longUrl = "https://hooks.slack.com/" + "a".repeat(60) + "/" + "b".repeat(1900);
        assertThat(ChatWebhookUrlMasker.mask(URI.create(longUrl))).hasSizeLessThanOrEqualTo(255);
    }

    @Test
    void rejectsAnUnparseableTargetWithoutEchoingIt() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ChatWebhookUrlMasker.mask(null))
                .isInstanceOf(ChatWebhookException.class);
    }
}
