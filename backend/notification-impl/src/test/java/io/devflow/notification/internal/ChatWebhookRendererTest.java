package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * T-063 Task 3.1: golden-JSON contract for the chat webhook renderer.
 *
 * <p>Every provider must emit its own native envelope (Slack Block Kit {@code blocks}, Discord
 * {@code embeds}, Teams {@code MessageCard}) that still parses as JSON after hostile input, and must
 * never leak the credential, an email address or a raw CI log (design D5, D11).
 */
class ChatWebhookRendererTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String BASE = "https://app.devflow.test";
    private static final UUID WORKSPACE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID BOARD = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID TASK = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String REPO_LINK = "https://git.devflow.test/acme/checkout/pull/42";
    private static final String DEEP_LINK = BASE + "/boards/" + BOARD + "?task=" + TASK;

    private final ChatWebhookRenderer renderer = new ChatWebhookRenderer(JSON, BASE);

    @ParameterizedTest
    @EnumSource(ChatWebhookEventFamily.class)
    void slackRendersEachFamilyAsBlockKit(ChatWebhookEventFamily family) throws Exception {
        String payload = renderer.render(ChatWebhookPlatform.SLACK, fixture(family));

        JsonNode root = JSON.readTree(payload);
        assertThat(root.path("blocks").size()).isPositive();
        assertThat(root.path("text").asText()).isNotBlank();
        assertCommonContext(payload, family);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookEventFamily.class)
    void discordRendersEachFamilyAsEmbeds(ChatWebhookEventFamily family) throws Exception {
        String payload = renderer.render(ChatWebhookPlatform.DISCORD, fixture(family));

        JsonNode root = JSON.readTree(payload);
        assertThat(root.path("embeds").size()).isPositive();
        assertThat(root.path("embeds").get(0).path("color").isIntegralNumber()).isTrue();
        assertThat(root.path("embeds").get(0).path("fields").isArray()).isTrue();
        assertCommonContext(payload, family);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookEventFamily.class)
    void teamsRendersEachFamilyAsMessageCard(ChatWebhookEventFamily family) throws Exception {
        String payload = renderer.render(ChatWebhookPlatform.TEAMS, fixture(family));

        JsonNode root = JSON.readTree(payload);
        assertThat(root.path("@type").asText()).isEqualTo("MessageCard");
        assertThat(root.path("@context").asText()).isEqualTo("https://schema.org/extensions");
        assertThat(root.path("sections").size()).isPositive();
        assertThat(payload).contains("\"OpenUri\"").contains("\"Open in DevFlow\"");
        assertCommonContext(payload, family);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void testMessageIsClearlyMarkedAndCarriesTheSampleTask(ChatWebhookPlatform platform) throws Exception {
        String payload = renderer.renderTest(platform, fixture(null));

        JsonNode root = JSON.readTree(payload);
        assertThat(root.isObject()).isTrue();
        assertThat(payload).contains("Test message");
        assertThat(payload).contains(TASK.toString()).contains(DEEP_LINK);
        assertThat(payload).doesNotContain("@channel");
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void hostileTaskTextIsNeutralisedAndEscaped(ChatWebhookPlatform platform) throws Exception {
        var hostile = new ChatWebhookMessage(ChatWebhookEventFamily.CI_FAILURE, "Acme <b>Platform</b>", BOARD,
                TASK, "@channel @here @everyone <!channel> <!here> <!everyone> <script>alert('x')</script>",
                "acme/checkout", REPO_LINK, "<img src=x onerror=alert(1)> build broke");

        String payload = renderer.render(platform, hostile);

        JSON.readTree(payload);
        String lowered = payload.toLowerCase(java.util.Locale.ROOT);
        assertThat(lowered).doesNotContain("@channel").doesNotContain("@here").doesNotContain("@everyone")
                .doesNotContain("<!channel>").doesNotContain("<!here>").doesNotContain("<!everyone>")
                .doesNotContain("<script").doesNotContain("<img").doesNotContain("onerror=");
        assertThat(lowered).contains("channel").contains("everyone");
        assertThat(payload).contains(DEEP_LINK);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void overLongValuesAreTruncatedAndThePayloadStaysBounded(ChatWebhookPlatform platform) throws Exception {
        var huge = new ChatWebhookMessage(ChatWebhookEventFamily.CI_FAILURE, "Acme Platform", BOARD, TASK,
                "X".repeat(5_000), "acme/" + "r".repeat(300), REPO_LINK, ("raw log line\n").repeat(4_000));

        String payload = renderer.render(platform, huge);

        JSON.readTree(payload);
        assertThat(payload.length()).isLessThanOrEqualTo(ChatWebhookRenderer.MAX_PAYLOAD_CHARS);
        assertThat(payload).doesNotContain("X".repeat(300));
        for (String leaf : textLeaves(JSON.readTree(payload))) {
            assertThat(leaf.length()).as("bounded leaf").isLessThanOrEqualTo(1_024);
        }
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void hostileInputStillProducesValidProviderJson(ChatWebhookPlatform platform) throws Exception {
        var hostile = new ChatWebhookMessage(ChatWebhookEventFamily.PR_MERGED, "Acme \"Platform\"", BOARD, TASK,
                "Quote \" and backslash \\ and tab \t and newline \n and null \u0000 and emoji \uD83D\uDE80",
                "acme/checkout", REPO_LINK + "?tab=files&diff=split", "[markdown](https://evil.test) **bold** `code`");

        String payload = renderer.render(platform, hostile);

        JsonNode root = JSON.readTree(payload);
        assertThat(root.isObject()).isTrue();
        assertThat(payload).doesNotContain("\u0000");
        // Quotes and backslashes survive as text: they are escaped by Jackson, not stripped.
        assertThat(textLeaves(root)).anyMatch(leaf -> leaf.contains("Acme \"Platform\""));
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void renderedPayloadCarriesNoSecretEmailOrRawLog(ChatWebhookPlatform platform) throws Exception {
        String payload = renderer.render(platform, fixture(ChatWebhookEventFamily.DEADLINE_RISK));

        assertThat(payload).doesNotContain("hooks.").doesNotContain("@acme-mail.test").doesNotContain("Bearer ")
                .doesNotContain("Authorization").doesNotContain("fixture-webhook-path-token")
                .doesNotContain("password").doesNotContain("ciphertext");
        assertThat(payload).contains(DEEP_LINK);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void nonHttpLinksAreDroppedInsteadOfRendered(ChatWebhookPlatform platform) throws Exception {
        var unsafe = new ChatWebhookMessage(ChatWebhookEventFamily.PR_OPENED, "Acme Platform", BOARD, TASK,
                "Tighten retries", "acme/checkout", "javascript:alert(1)", "opened pull request");

        String payload = renderer.render(platform, unsafe);

        JSON.readTree(payload);
        assertThat(payload.toLowerCase(java.util.Locale.ROOT)).doesNotContain("javascript:");
        assertThat(payload).contains(DEEP_LINK);
    }

    @ParameterizedTest
    @EnumSource(ChatWebhookPlatform.class)
    void taskTextCannotBecomeALinkOrOtherMarkup(ChatWebhookPlatform platform) throws Exception {
        String title = "[Reset your password](https://evil.example) ~~old~~ ||secret|| \\*bold\\* <https://evil.example|Open>";
        String payload = renderer.render(platform, new ChatWebhookMessage(ChatWebhookEventFamily.PR_OPENED, null,
                BOARD, TASK, title, "[acme](https://evil.example)", REPO_LINK, "Pull request opened"));

        assertThat(textLeaves(JSON.readTree(payload))).noneMatch(leaf -> leaf.contains("](")
                || leaf.contains("~~") || leaf.contains("||") || leaf.contains("\\") || leaf.contains("|Open>"));
        assertThat(payload).contains("Reset your password");
    }

    /** Discord decides by this field, whatever the text says. "@everyone" needs no word boundary there. */
    @Test
    void discordMayMentionNobody() throws Exception {
        for (String payload : List.of(
                renderer.render(ChatWebhookPlatform.DISCORD, fixture(ChatWebhookEventFamily.PR_OPENED)),
                renderer.renderTest(ChatWebhookPlatform.DISCORD, fixture(null)),
                renderer.render(ChatWebhookPlatform.DISCORD, new ChatWebhookMessage(ChatWebhookEventFamily.CI_FAILURE,
                        null, BOARD, TASK, "\"".repeat(9000), "\"".repeat(9000), REPO_LINK, "\"".repeat(9000))))) {
            JsonNode allowed = JSON.readTree(payload).path("allowed_mentions").path("parse");
            assertThat(allowed.isArray()).isTrue();
            assertThat(allowed).isEmpty();
        }
    }

    @Test
    void deepLinkIsBuiltFromTheConfiguredBaseUrlWithoutDoubleSlashes() {
        var trimmed = new ChatWebhookRenderer(JSON, BASE + "/");
        String payload = trimmed.render(ChatWebhookPlatform.SLACK, fixture(ChatWebhookEventFamily.CI_FAILURE));

        assertThat(payload).contains(DEEP_LINK).doesNotContain("//boards/");
    }

    @Test
    void aCiFailureLinksToTheAiTabAndNothingElseDoes() {
        for (var platform : ChatWebhookPlatform.values()) {
            assertThat(renderer.render(platform, fixture(ChatWebhookEventFamily.CI_FAILURE)))
                    .contains(DEEP_LINK + "&tab=ai");
            assertThat(renderer.render(platform, fixture(ChatWebhookEventFamily.PR_OPENED)))
                    .contains(DEEP_LINK).doesNotContain("tab=ai");
        }
    }

    @Test
    void nullPlatformIsRejected() {
        assertThatThrownBy(() -> renderer.render(null, fixture(ChatWebhookEventFamily.CI_FAILURE)))
                .isInstanceOf(RuntimeException.class);
    }

    private static ChatWebhookMessage fixture(ChatWebhookEventFamily family) {
        return new ChatWebhookMessage(family, "Acme Platform", BOARD, TASK, "Fix flaky payment retry",
                "acme/checkout", REPO_LINK, "pipeline #812 failed on integration-tests");
    }

    private void assertCommonContext(String payload, ChatWebhookEventFamily family) {
        assertThat(payload).contains("Acme Platform").contains(TASK.toString())
                .contains("Fix flaky payment retry").contains(REPO_LINK)
                .contains("pipeline #812 failed on integration-tests").contains(DEEP_LINK)
                .contains(family.label());
        assertThat(payload.length()).isLessThanOrEqualTo(ChatWebhookRenderer.MAX_PAYLOAD_CHARS);
    }

    private static List<String> textLeaves(JsonNode node) {
        List<String> leaves = new ArrayList<>();
        collect(node, leaves);
        return leaves;
    }

    private static void collect(JsonNode node, List<String> leaves) {
        if (node.isTextual()) {
            leaves.add(node.asText());
        } else if (node.isContainerNode()) {
            node.forEach(child -> collect(child, leaves));
        }
    }
}
