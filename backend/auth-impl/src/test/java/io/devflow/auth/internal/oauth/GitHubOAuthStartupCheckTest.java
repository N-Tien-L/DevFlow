package io.devflow.auth.internal.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** The application refuses to start with GitHub sign-in enabled but no credentials (T-049). */
class GitHubOAuthStartupCheckTest {

    @Configuration
    @EnableConfigurationProperties
    @Import({GitHubOAuthProperties.class, GitHubOAuthStartupCheck.class})
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Config.class);

    @Test
    void disabledByDefaultStartsWithoutCredentials() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(GitHubOAuthProperties.class).isEnabled()).isFalse();
        });
    }

    @Test
    void enabledWithoutSecretFailsStartup() {
        runner.withPropertyValues("devflow.oauth.github.enabled=true", "devflow.oauth.github.client-id=abc")
                .run(context -> assertThat(context).hasFailed()
                        .getFailure().hasRootCauseInstanceOf(IllegalStateException.class));
    }

    @Test
    void enabledWithoutClientIdFailsStartup() {
        runner.withPropertyValues("devflow.oauth.github.enabled=true", "devflow.oauth.github.client-secret=s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void enabledWithCredentialsStarts() {
        runner.withPropertyValues("devflow.oauth.github.enabled=true", "devflow.oauth.github.client-id=abc",
                        "devflow.oauth.github.client-secret=s")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
