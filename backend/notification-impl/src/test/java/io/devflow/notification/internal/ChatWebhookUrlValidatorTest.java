package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ChatWebhookUrlValidatorTest {
    /** Synthetic stand-in for a provider path token. No real credential appears in this suite. */
    private static final String PATH_TOKEN = "fixture-webhook-path-token-8KQ2ZP";
    private static final InetAddress PUBLIC = address("93.184.216.34");

    private static NotificationWebhookProperties properties(boolean allowList, Map<String, List<String>> hosts) {
        var properties = new NotificationWebhookProperties();
        properties.setHostAllowListEnabled(allowList);
        properties.setAllowedHosts(new LinkedHashMap<>(hosts));
        return properties;
    }

    private static NotificationWebhookProperties shippedAllowList() {
        return properties(true, Map.of(
                "slack", List.of("hooks.slack.com"),
                "discord", List.of("discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com"),
                "teams", List.of("*.webhook.office.com", "*.logic.azure.com",
                        "*.environment.api.powerplatform.com")));
    }

    private static ChatWebhookUrlValidator validator(NotificationWebhookProperties properties) {
        return new ChatWebhookUrlValidator(properties, host -> new InetAddress[] {PUBLIC});
    }

    private static ChatWebhookUrlValidator validator(NotificationWebhookProperties properties,
            ChatWebhookUrlValidator.HostResolver resolver) {
        return new ChatWebhookUrlValidator(properties, resolver);
    }

    private static InetAddress address(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void assertBlocked(String url, ChatWebhookPlatform platform,
            ChatWebhookUrlValidator validator) {
        assertThatThrownBy(() -> validator.validate(platform, url))
                .isInstanceOfSatisfying(ChatWebhookException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
                    assertThat(failure.getMessage()).doesNotContain(PATH_TOKEN).doesNotContain("hooks.slack.com");
                });
    }

    @Test
    void acceptsConfiguredProviderUrlsAndReturnsHostAndMask() {
        var validator = validator(shippedAllowList());

        var slack = validator.validate(ChatWebhookPlatform.SLACK,
                "https://hooks.slack.com/services/T000/B000/" + PATH_TOKEN);
        assertThat(slack.host()).isEqualTo("hooks.slack.com");
        assertThat(slack.uri().getScheme()).isEqualTo("https");
        assertThat(slack.maskedUrl()).isEqualTo("https://hooks.slack.com/services/\u2026/****Q2ZP");

        assertThat(validator.validate(ChatWebhookPlatform.DISCORD,
                "https://ptb.discord.com/api/webhooks/1/" + PATH_TOKEN).host()).isEqualTo("ptb.discord.com");
        assertThat(validator.validate(ChatWebhookPlatform.TEAMS,
                "https://acme.webhook.office.com/webhookb2/" + PATH_TOKEN).host())
                .isEqualTo("acme.webhook.office.com");
        assertThat(validator.validate(ChatWebhookPlatform.TEAMS,
                "https://prod-01.westeurope.logic.azure.com/workflows/" + PATH_TOKEN).host())
                .isEqualTo("prod-01.westeurope.logic.azure.com");
        assertThat(validator.validate(ChatWebhookPlatform.TEAMS,
                "https://default123.environment.api.powerplatform.com/powerautomate/" + PATH_TOKEN).host())
                .isEqualTo("default123.environment.api.powerplatform.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://hooks.slack.com/services/x",
            "ftp://hooks.slack.com/services/x",
            "https://user:pass@hooks.slack.com/services/x",
            "https://user@hooks.slack.com/services/x",
            "https://hooks.slack.com/services/x#fragment",
            "https://hooks.slack.com:8443/services/x",
            "https://hooks.slack.com:80/services/x",
            "https:///services/x",
            "https:opaque",
            "not a url",
            "https://hooks.slack.com/services/x y",
            "https://hooks.slack.com/services/%zz"})
    void rejectsUrlsThatAreNotPlainHttpsOnTheDefaultPort(String url) {
        assertBlocked(url, ChatWebhookPlatform.SLACK, validator(shippedAllowList()));
    }

    @Test
    void acceptsAnExplicit443Port() {
        var target = validator(shippedAllowList())
                .validate(ChatWebhookPlatform.SLACK, "https://hooks.slack.com:443/services/" + PATH_TOKEN);
        assertThat(target.host()).isEqualTo("hooks.slack.com");
    }

    @Test
    void enforcesTheLengthCap() {
        var validator = validator(shippedAllowList());
        String prefix = "https://hooks.slack.com/services/";
        String atLimit = prefix + "a".repeat(2048 - prefix.length());
        assertThat(validator.validate(ChatWebhookPlatform.SLACK, atLimit).host()).isEqualTo("hooks.slack.com");

        String tooLong = atLimit + "a";
        assertBlocked(tooLong, ChatWebhookPlatform.SLACK, validator);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "https://hooks.slack.com/services/%0d%0aInjected",
            "https://hooks.slack.com/services/%0D%0AInjected",
            "https://hooks.slack.com/services/%0a",
            "https://hooks.slack.com/services/%00",
            "https://hooks.slack.com/services/a\rb",
            "https://hooks.slack.com/services/a\nb",
            "https://hooks.slack.com/services/a\tb",
            "https://hooks.slack.com/services/../../etc/passwd",
            "https://hooks.slack.com/services/%2e%2e/%2e%2e/etc",
            "https://hooks.slack.com/services/..",
            "https://hooks.slack.com/services/a/../b",
            "https://hooks.slack.com/services/a\\b"})
    void rejectsControlCharactersAndPathTraversal(String url) {
        assertBlocked(url, ChatWebhookPlatform.SLACK, validator(shippedAllowList()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "0.0.0.0", "0.1.2.3", "127.0.0.1", "127.255.255.254", "10.0.0.5", "10.255.255.255",
            "172.16.0.1", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1",
            "100.127.255.254", "192.0.0.170", "192.0.0.171", "198.18.0.1", "198.19.255.255",
            "198.51.100.7", "203.0.113.7", "224.0.0.1", "239.255.255.255"})
    void rejectsEveryNonPublicIpv4Literal(String literal) {
        assertThat(ChatWebhookAddressPolicy.isPublic(address(literal))).as(literal).isFalse();
        assertBlocked("https://" + literal + "/services/" + PATH_TOKEN,
                ChatWebhookPlatform.SLACK, validator(properties(false, Map.of())));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "::", "::1", "fc00::1", "fd12:3456:789a::1", "fe80::1", "fec0::1", "ff02::1",
            "2001:db8::1", "2002::1", "::ffff:127.0.0.1", "::ffff:10.0.0.5",
            "::ffff:169.254.169.254", "::ffff:192.168.1.1"})
    void rejectsEveryNonPublicIpv6Literal(String literal) {
        assertThat(ChatWebhookAddressPolicy.isPublic(address(literal))).as(literal).isFalse();
        assertBlocked("https://[" + literal + "]/services/" + PATH_TOKEN,
                ChatWebhookPlatform.SLACK, validator(properties(false, Map.of())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"93.184.216.34", "1.1.1.1", "140.82.121.6", "2606:4700:4700::1111"})
    void acceptsPublicLiteralsWhenTheAllowListIsOff(String literal) {
        assertThat(ChatWebhookAddressPolicy.isPublic(address(literal))).as(literal).isTrue();
        String url = literal.contains(":") ? "https://[" + literal + "]/services/" + PATH_TOKEN
                : "https://" + literal + "/services/" + PATH_TOKEN;
        assertThat(validator(properties(false, Map.of())).validate(ChatWebhookPlatform.SLACK, url).host())
                .isEqualTo(literal);
    }

    @Test
    void allowListOnRejectsAMismatchedHostNamingOnlyThePlatform() {
        var validator = validator(shippedAllowList());

        assertThatThrownBy(() -> validator.validate(ChatWebhookPlatform.TEAMS,
                "https://hooks.slack.com/services/" + PATH_TOKEN))
                .isInstanceOfSatisfying(ChatWebhookException.class, failure -> {
                    assertThat(failure.status()).isEqualTo(400);
                    assertThat(failure.code()).isEqualTo("WEBHOOK_TARGET_BLOCKED");
                    assertThat(failure.getMessage()).isEqualTo("Webhook URL host is not allowed for TEAMS.");
                    assertThat(failure.getMessage())
                            .doesNotContain("webhook.office.com")
                            .doesNotContain("logic.azure.com")
                            .doesNotContain("powerplatform")
                            .doesNotContain("hooks.slack.com")
                            .doesNotContain(PATH_TOKEN);
                });
    }

    @Test
    void allowListRejectsUnknownHostsAndWildcardsDoNotMatchTheApexOrLookalikes() {
        var validator = validator(shippedAllowList());
        for (String host : List.of("evil.example.com", "webhook.office.com",
                "acme.webhook.office.com.evil.example", "notwebhook.office.com")) {
            assertThatThrownBy(() -> validator.validate(ChatWebhookPlatform.TEAMS,
                    "https://" + host + "/services/" + PATH_TOKEN))
                    .as(host)
                    .isInstanceOf(ChatWebhookException.class)
                    .hasMessage("Webhook URL host is not allowed for TEAMS.");
        }
    }

    @Test
    void operatorConfiguredExtraTeamsPatternIsAcceptedWithoutCodeChanges() {
        var properties = properties(true, Map.of(
                "slack", List.of("hooks.slack.com"),
                "teams", List.of("*.webhook.office.com", "webhooks.acme-tenant.example")));
        var validator = validator(properties);

        assertThat(validator.validate(ChatWebhookPlatform.TEAMS,
                "https://webhooks.acme-tenant.example/v1/" + PATH_TOKEN).host())
                .isEqualTo("webhooks.acme-tenant.example");
        assertThat(validator.validate(ChatWebhookPlatform.TEAMS,
                "https://acme.webhook.office.com/webhookb2/" + PATH_TOKEN).host())
                .isEqualTo("acme.webhook.office.com");
    }

    @Test
    void allowListOffFallsBackToTheIpAndDnsMatrix() {
        var validator = validator(properties(false, Map.of()));

        assertThat(validator.validate(ChatWebhookPlatform.SLACK,
                "https://hooks.slack.com/services/" + PATH_TOKEN).host()).isEqualTo("hooks.slack.com");

        assertBlocked("https://127.0.0.1/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, validator);
        assertBlocked("https://169.254.169.254/latest/meta-data/" + PATH_TOKEN,
                ChatWebhookPlatform.SLACK, validator);
        assertBlocked("https://[::1]/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, validator);
    }

    @Test
    void allowListOffStillRejectsAHostThatResolvesToAnyNonPublicAddress() {
        var mixed = validator(properties(false, Map.of()), host -> new InetAddress[] {
                PUBLIC, address("10.0.0.5")});
        assertBlocked("https://webhook.example.com/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, mixed);

        var empty = validator(properties(false, Map.of()), host -> new InetAddress[0]);
        assertBlocked("https://webhook.example.com/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, empty);

        var unresolvable = validator(properties(false, Map.of()), host -> {
            throw new UnknownHostException();
        });
        assertBlocked("https://webhook.example.com/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, unresolvable);
    }

    @Test
    void allowListOnStillRejectsAHostThatResolvesToANonPublicAddress() {
        var validator = validator(shippedAllowList(), host -> new InetAddress[] {address("192.168.1.10")});
        assertBlocked("https://hooks.slack.com/services/" + PATH_TOKEN, ChatWebhookPlatform.SLACK, validator);
    }

    @Test
    void malformedUriMessagesNeverEchoTheUrl() {
        var validator = validator(shippedAllowList());
        for (String url : List.of(
                "https://hooks.slack.com/" + PATH_TOKEN + " with space",
                "https://hooks.slack.com/" + PATH_TOKEN + "%",
                "https://hooks.slack.com/" + PATH_TOKEN + "\u0000")) {
            assertThatThrownBy(() -> validator.validate(ChatWebhookPlatform.SLACK, url))
                    .isInstanceOf(ChatWebhookException.class)
                    .hasMessageNotContaining(PATH_TOKEN)
                    .hasMessageNotContaining("hooks.slack.com");
        }
    }

    @Test
    void connectTimeRevalidationAppliesTheSameRulesWithoutResolvingAgain() {
        var validator = validator(shippedAllowList(), host -> {
            throw new AssertionError("connect-time shape validation must not resolve");
        });
        URI target = URI.create("https://hooks.slack.com/services/" + PATH_TOKEN);
        assertThat(validator.validateShape(ChatWebhookPlatform.SLACK, target).host()).isEqualTo("hooks.slack.com");

        assertThatThrownBy(() -> validator.validateShape(ChatWebhookPlatform.TEAMS, target))
                .isInstanceOf(ChatWebhookException.class)
                .hasMessage("Webhook URL host is not allowed for TEAMS.");
        assertThatThrownBy(() -> validator.validateShape(ChatWebhookPlatform.SLACK,
                URI.create("http://hooks.slack.com/services/x")))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void rejectsMissingPlatformOrUrl() {
        var validator = validator(shippedAllowList());
        assertThatThrownBy(() -> validator.validate(null, "https://hooks.slack.com/services/x"))
                .isInstanceOf(ChatWebhookException.class);
        assertThatThrownBy(() -> validator.validate(ChatWebhookPlatform.SLACK, null))
                .isInstanceOf(ChatWebhookException.class);
        assertThatThrownBy(() -> validator.validate(ChatWebhookPlatform.SLACK, "   "))
                .isInstanceOf(ChatWebhookException.class);
    }

    @Test
    void normalizesCaseAndTrailingDotsBeforeMatching() {
        var validator = validator(shippedAllowList());
        assertThat(validator.validate(ChatWebhookPlatform.SLACK,
                "HTTPS://Hooks.Slack.Com/services/" + PATH_TOKEN).host()).isEqualTo("hooks.slack.com");
        assertThat(validator.validate(ChatWebhookPlatform.SLACK,
                "https://hooks.slack.com./services/" + PATH_TOKEN).host()).isEqualTo("hooks.slack.com");
    }
}
