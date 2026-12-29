package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

class NotificationWebhookPropertiesTest {
    private static final List<String> TEAMS_FAMILIES = List.of(
            "*.webhook.office.com", "*.logic.azure.com", "*.environment.api.powerplatform.com");

    private static final String SAMPLE_YAML = """
            devflow:
              notification:
                webhooks:
                  key: ""
                  current-key-version: 3
                  host-allow-list-enabled: true
                  worker-enabled: false
                  retention-days: 45
                  retention-cron: "0 45 3 * * *"
                  allowed-hosts:
                    slack:
                      - hooks.slack.com
                    discord:
                      - discord.com
                      - discordapp.com
                      - ptb.discord.com
                      - canary.discord.com
                    teams:
                      - "*.webhook.office.com"
                      - "*.logic.azure.com"
                      - "*.environment.api.powerplatform.com"
            """;

    @Test
    void defaultsAreSafeAndPlatformAgnostic() {
        var properties = new NotificationWebhookProperties();

        assertThat(properties.isHostAllowListEnabled()).isTrue();
        assertThat(properties.isWorkerEnabled()).isTrue();
        assertThat(properties.getRetentionDays()).isEqualTo(30);
        assertThat(properties.getAllowedHosts()).isNotNull();
        // C8: no platform host pattern may be hard-coded in Java; every pattern comes from configuration.
        assertThat(properties.getAllowedHosts().values())
                .allSatisfy(patterns -> assertThat(patterns).isEmpty());
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).isEmpty();
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).isEmpty();
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.TEAMS)).isEmpty();
    }

    @Test
    void bindsKeysTogglesAndAllowListFromYaml(@TempDir Path directory) throws IOException {
        var properties = bind(write(directory, "webhook-properties-test.yml", SAMPLE_YAML));

        assertThat(properties.isHostAllowListEnabled()).isTrue();
        assertThat(properties.isWorkerEnabled()).isFalse();
        assertThat(properties.getRetentionDays()).isEqualTo(45);
        assertThat(properties.getRetentionCron()).isEqualTo("0 45 3 * * *");
        assertThat(properties.getCurrentKeyVersion()).isEqualTo(3);
        assertThat(properties.available()).isFalse();
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).containsExactly("hooks.slack.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).containsExactly(
                "discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.TEAMS)).containsExactlyElementsOf(TEAMS_FAMILIES);
    }

    @Test
    void shipsSlackDiscordAndTeamsAllowListsInMainConfiguration() throws IOException {
        var properties = bind(Path.of("../app/src/main/resources/application.yml"));

        assertThat(properties.isHostAllowListEnabled()).isTrue();
        assertThat(properties.isWorkerEnabled()).isTrue();
        assertThat(properties.getRetentionDays()).isEqualTo(30);
        assertThat(properties.getRetentionCron()).isEqualTo("0 45 3 * * *");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).containsExactly("hooks.slack.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).containsExactly(
                "discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.TEAMS)).containsExactlyElementsOf(TEAMS_FAMILIES);
    }

    @Test
    void mirrorsTheAllowListAndDisablesTheWorkerInTestConfiguration() throws IOException {
        var properties = bind(Path.of("../app/src/test/resources/application.yml"));

        // The test application.yml shadows the main one, so it must repeat the allow-list itself.
        assertThat(properties.isHostAllowListEnabled()).isTrue();
        assertThat(properties.isWorkerEnabled()).isFalse();
        assertThat(properties.getRetentionCron()).isEqualTo("-");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.SLACK)).containsExactly("hooks.slack.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.DISCORD)).containsExactly(
                "discord.com", "discordapp.com", "ptb.discord.com", "canary.discord.com");
        assertThat(properties.allowedHostsFor(ChatWebhookPlatform.TEAMS)).containsExactlyElementsOf(TEAMS_FAMILIES);
    }

    @Test
    void readsTheKeyFromTheDedicatedDeploymentSecretOrNothing() {
        var properties = new NotificationWebhookProperties();
        assertThat(properties.available()).isFalse();
        properties.setKey("not-base64!!");
        assertThat(properties.available()).isFalse();
        properties.setKey(Base64.getEncoder().encodeToString(new byte[32]));
        assertThat(properties.available()).isTrue();
        properties.setKey("  " + Base64.getEncoder().encodeToString(new byte[32]) + "  ");
        assertThat(properties.available()).isTrue();
    }

    @Test
    void hidesKeyMaterialFromToString() {
        var properties = new NotificationWebhookProperties();
        properties.setKey("fixture-webhook-path-token-8KQ2ZP");
        assertThat(properties.toString()).doesNotContain("fixture-webhook-path-token-8KQ2ZP");
    }

    @Test
    void exposesTheClosedPlatformSetAndLowercaseNames() {
        assertThat(ChatWebhookPlatform.values()).containsExactly(
                ChatWebhookPlatform.SLACK, ChatWebhookPlatform.DISCORD, ChatWebhookPlatform.TEAMS);
        assertThat(ChatWebhookPlatform.of("slack")).contains(ChatWebhookPlatform.SLACK);
        assertThat(ChatWebhookPlatform.of("Teams")).contains(ChatWebhookPlatform.TEAMS);
        assertThat(ChatWebhookPlatform.of("fixture-webhook-path-token-8KQ2ZP")).isEmpty();
        assertThat(ChatWebhookPlatform.TEAMS.configKey()).isEqualTo("teams");
        assertThat(Map.of(ChatWebhookPlatform.SLACK.configKey(), "slack")).containsEntry("slack", "slack");
    }

    private static Path write(Path directory, String name, String content) throws IOException {
        return Files.writeString(directory.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static NotificationWebhookProperties bind(Path yaml) throws IOException {
        var environment = new StandardEnvironment();
        ConfigurationPropertySources.attach(environment);
        for (var source : new YamlPropertySourceLoader().load("webhook-config", new FileSystemResource(yaml))) {
            environment.getPropertySources().addLast(source);
        }
        return Binder.get(environment)
                .bind("devflow.notification.webhooks", NotificationWebhookProperties.class)
                .get();
    }
}
