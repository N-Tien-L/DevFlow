package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class RepositoryOnboardingPropertiesTest {
    private static RepositoryOnboardingProperties properties(String baseUrl) {
        RepositoryOnboardingProperties properties = new RepositoryOnboardingProperties();
        properties.setPublicBaseUrl(baseUrl);
        return properties;
    }

    @Test
    void acceptsOnlyAnExternallyReachableBaseUrl() {
        assertThat(properties("https://devflow.example.com/").validatedBaseUrl())
                .isEqualTo("https://devflow.example.com");
        assertThat(properties("https://devflow.example.com/app").validatedBaseUrl())
                .isEqualTo("https://devflow.example.com/app");
        assertThat(properties("http://localhost:8080").validatedBaseUrl())
                .isEqualTo("http://localhost:8080");
        assertThat(properties("http://127.0.0.1:5173").validatedBaseUrl())
                .isEqualTo("http://127.0.0.1:5173");
    }

    @Test
    void rejectsMissingUnsafeOrHostGuessingValues() {
        assertThat(properties(null).validatedBaseUrl()).isNull();
        assertThat(properties("  ").validatedBaseUrl()).isNull();
        assertThat(properties("http://devflow.example.com").validatedBaseUrl()).isNull();
        assertThat(properties("ftp://devflow.example.com").validatedBaseUrl()).isNull();
        assertThat(properties("https://user:pass@devflow.example.com").validatedBaseUrl()).isNull();
        assertThat(properties("https://devflow.example.com?next=evil").validatedBaseUrl()).isNull();
        assertThat(properties("https://devflow.example.com/path#fragment").validatedBaseUrl()).isNull();
        assertThat(properties("not a url").validatedBaseUrl()).isNull();
    }

    @Test
    void fixesTheRotationOverlapAtExactly24Hours() {
        RepositoryOnboardingProperties defaults = properties("https://devflow.example.com");
        defaults.validate();
        assertThat(defaults.getPreviousSecretOverlapHours()).isEqualTo(24);

        RepositoryOnboardingProperties tooLong = properties("https://devflow.example.com");
        tooLong.setPreviousSecretOverlapHours(48);
        assertThatThrownBy(tooLong::validate).isInstanceOf(IllegalStateException.class);

        RepositoryOnboardingProperties zero = properties("https://devflow.example.com");
        zero.setPreviousSecretOverlapHours(0);
        assertThatThrownBy(zero::validate).isInstanceOf(IllegalStateException.class);
    }
}