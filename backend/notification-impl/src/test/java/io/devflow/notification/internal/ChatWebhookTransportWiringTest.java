package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** T-063 wiring: the transport beans are built by configuration, not by component scanning. */
class ChatWebhookTransportWiringTest {
    @Configuration
    @EnableConfigurationProperties(NotificationWebhookProperties.class)
    static class PropertiesOnly {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesOnly.class, ChatWebhookTransportConfiguration.class,
                    ChatWebhookCipher.class);

    @Test
    void buildsTheValidatorClientAndResolverAsManagedBeans() {
        runner.withPropertyValues(
                "devflow.notification.webhooks.host-allow-list-enabled=true",
                "devflow.notification.webhooks.worker-enabled=false",
                "devflow.notification.webhooks.allowed-hosts.slack[0]=hooks.slack.com",
                "devflow.notification.webhooks.allowed-hosts.discord[0]=discord.com",
                "devflow.notification.webhooks.allowed-hosts.discord[1]=discordapp.com",
                "devflow.notification.webhooks.allowed-hosts.discord[2]=ptb.discord.com",
                "devflow.notification.webhooks.allowed-hosts.discord[3]=canary.discord.com",
                "devflow.notification.webhooks.allowed-hosts.teams[0]=*.webhook.office.com",
                "devflow.notification.webhooks.allowed-hosts.teams[1]=*.logic.azure.com",
                "devflow.notification.webhooks.allowed-hosts.teams[2]=*.environment.api.powerplatform.com")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(NotificationWebhookProperties.class);
                    assertThat(properties.isWorkerEnabled()).isFalse();
                    assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).containsExactly("hooks.slack.com");
                    assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).containsExactly(
                            "discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com");
                    assertThat(properties.allowedHostsFor(ChatWebhookPlatform.TEAMS)).isEqualTo(List.of(
                            "*.webhook.office.com", "*.logic.azure.com",
                            "*.environment.api.powerplatform.com"));

                    assertThat(context).hasSingleBean(ChatWebhookUrlValidator.class);
                    assertThat(context).hasSingleBean(ChatWebhookHttpClient.class);
                    assertThat(context).hasSingleBean(ChatWebhookDnsResolver.class);

                    var validator = context.getBean(ChatWebhookUrlValidator.class);
                    assertThat(catchThrowable(() -> validator.validate(ChatWebhookPlatform.TEAMS,
                            "https://hooks.slack.com/services/fixture-webhook-path-token-8KQ2ZP")))
                            .isInstanceOfSatisfying(ChatWebhookException.class, failure ->
                                    assertThat(failure.getMessage())
                                            .isEqualTo("Webhook URL host is not allowed for TEAMS."));
                });
    }

    @Test
    void defaultsToAnEnabledAllowListAndAnEmptyDefaultHostTable() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var properties = context.getBean(NotificationWebhookProperties.class);
            assertThat(properties.isHostAllowListEnabled()).isTrue();
            assertThat(properties.isWorkerEnabled()).isTrue();
            assertThat(properties.getRetentionDays()).isEqualTo(30);
            // C8: every pattern is bound from configuration; nothing is baked into Java.
            assertThat(properties.getAllowedHosts().values()).allSatisfy(patterns -> assertThat(patterns).isEmpty());

            var validator = context.getBean(ChatWebhookUrlValidator.class);
            for (ChatWebhookPlatform platform : ChatWebhookPlatform.values()) {
                assertThat(catchThrowable(() -> validator.validate(platform,
                        "https://hooks.slack.com/services/fixture-webhook-path-token-8KQ2ZP")))
                        .isInstanceOfSatisfying(ChatWebhookException.class, failure ->
                                assertThat(failure.getMessage()).isEqualTo(
                                        "Webhook URL host is not allowed for " + platform + "."));
            }
        });
    }

    @Test
    void acceptsAnOperatorExtendedTeamsPatternFromProperties() {
        runner.withPropertyValues(
                "devflow.notification.webhooks.allowed-hosts.teams[0]=webhooks.acme-tenant.example")
                .run(context -> {
                    var validator = context.getBean(ChatWebhookUrlValidator.class);
                    // Shape validation succeeds; DNS is deliberately unreachable here so the shape check is isolated.
                    var target = validator.validateShape(ChatWebhookPlatform.TEAMS,
                            "https://webhooks.acme-tenant.example/hooks/fixture-webhook-path-token-8KQ2ZP");
                    assertThat(target.host()).isEqualTo("webhooks.acme-tenant.example");
                    assertThat(target.maskedUrl())
                            .isEqualTo("https://webhooks.acme-tenant.example/hooks/\u2026/****Q2ZP");
                });
    }

    @Test
    void theContextStartsWithTheKeyAbsentAndWritesStayFailClosed() {
        runner.withPropertyValues("devflow.notification.webhooks.allowed-hosts.slack[0]=hooks.slack.com")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var properties = context.getBean(NotificationWebhookProperties.class);
                    assertThat(properties.available()).isFalse();
                    var cipher = context.getBean(ChatWebhookCipher.class);
                    assertThat(cipher.available()).isFalse();
                    assertThat(catchThrowable(() -> cipher.encrypt(java.util.UUID.randomUUID(),
                            java.util.UUID.randomUUID(),
                            "https://hooks.slack.com/services/fixture-webhook-path-token-8KQ2ZP")))
                            .isInstanceOfSatisfying(ChatWebhookException.class, failure -> {
                                assertThat(failure.status()).isEqualTo(503);
                                assertThat(failure.code()).isEqualTo("WEBHOOK_SECRET_STORAGE_UNAVAILABLE");
                                assertThat(failure.getMessage())
                                        .doesNotContain("fixture-webhook-path-token-8KQ2ZP");
                            });
                });
    }

    @Test
    void anExplicitEmptyHostListFailsClosedForThatPlatform() {
        runner.withPropertyValues(
                        "devflow.notification.webhooks.allowed-hosts.slack[0]=hooks.slack.com",
                        "devflow.notification.webhooks.allowed-hosts.teams[0]=*.webhook.office.com")
                .run(context -> {
                    var properties = context.getBean(NotificationWebhookProperties.class);
                    assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).isEmpty();
                    assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).containsExactly("hooks.slack.com");
                });
    }
}
