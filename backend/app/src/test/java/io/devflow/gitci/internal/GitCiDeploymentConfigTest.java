package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.devflow.auth.api.AuthApi;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class GitCiDeploymentConfigTest {
    @Test
    void shippedFlagsDefaultOff() throws Exception {
        application(new MockEnvironment()).run(context -> {
            assertThat(context.getBean(DraftPrSettingsService.class).enabled()).isFalse();
            var health = context.getBean(GitHubAppHealthIndicator.class).health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("mode", "disabled")
                    .containsEntry("draftPublicationEnabled", false);
        });
    }

    @Test
    void enablingPublicationStillRequiresApp() throws Exception {
        application(new MockEnvironment().withProperty("GITCI_DRAFT_PR_ENABLED", "true")).run(context -> {
            assertThat(context.getBean(DraftPrSettingsService.class).enabled()).isFalse();
            assertThat(context.getBean(GitHubAppHealthIndicator.class).health().getStatus()).isEqualTo(Status.DOWN);
        });
    }

    @Test
    void appCanBeConfiguredBeforePublicationIsEnabled() throws Exception {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("GITCI_GITHUB_APP_ENABLED", "true")
                .withProperty("GITCI_GITHUB_APP_ID", "101")
                .withProperty("GITCI_PUBLIC_BASE_URL", "https://devflow.example.org")
                .withProperty("GITCI_GITHUB_APP_SLUG", "devflow-test")
                .withProperty("GITCI_GITHUB_APP_CLIENT_ID", "Iv1.test")
                .withProperty("GITCI_GITHUB_APP_CLIENT_SECRET", "synthetic-oauth-secret")
                .withProperty("GITCI_GITHUB_APP_KEY", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=");
        var application = application(environment);
        application.run(context -> {
            assertThat(context.getBean(DraftPrSettingsService.class).enabled()).isFalse();
            var health = context.getBean(GitHubAppHealthIndicator.class).health();
            assertThat(health.getStatus()).isEqualTo(Status.UP);
            assertThat(health.getDetails()).containsEntry("mode", "configured")
                    .containsEntry("draftPublicationEnabled", false);
        });
        environment.setProperty("GITCI_DRAFT_PR_ENABLED", "true");
        application.run(context -> {
            assertThat(context.getBean(DraftPrSettingsService.class).enabled()).isTrue();
            assertThat(context.getBean(GitHubAppHealthIndicator.class).health().getDetails())
                    .containsEntry("draftPublicationEnabled", true);
        });
    }

    private ApplicationContextRunner application(MockEnvironment environment) throws Exception {
        new YamlPropertySourceLoader().load("production", new FileSystemResource("src/main/resources/application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        return new ApplicationContextRunner()
                .withInitializer(context -> context.setEnvironment(environment))
                .withUserConfiguration(GitHubAppOAuthConfig.class, DraftPrSettingsService.class,
                        GitHubAppHealthIndicator.class)
                .withBean(GitHubPullRequestAppProperties.class, () -> {
                    var signing = new GitHubPullRequestAppProperties();
                    signing.setEnabled(true);
                    signing.setAppId("101");
                    signing.setPrivateKeyFile("/unused/test-only-signer.pem");
                    return signing;
                })
                .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
                .withBean(AuthApi.class, () -> mock(AuthApi.class))
                .withBean(WorkspaceWriteFence.class, () -> mock(WorkspaceWriteFence.class))
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new);
    }
}
