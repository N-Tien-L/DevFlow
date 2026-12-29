package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.PropertyResolver;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;

/**
 * T-050: ensures the {@code loadtest} profile is opt-in only and declares the WireMock/OpenAI load-test defaults.
 */
@SpringBootTest
@DisplayName("Loadtest profile is opt-in and declares WireMock stub defaults")
class LoadtestProfileTest {

    @Autowired
    private Environment environment;

    @Test
    void defaultProfileDoesNotActivateLoadtest() throws Exception {
        assertThat(environment.acceptsProfiles(Profiles.of("loadtest"))).isFalse();
        assertThat(environment.getProperty("devflow.ai.provider")).isEqualTo("deterministic");
        // test application.yml shadows main application.yml without setting rate-limit.capacity,
        // so the running test context falls back to AiProperties' default (10) rather than loadtest's 10000.
        assertThat(environment.getProperty("devflow.ai.rate-limit.capacity", Integer.class, 10))
                .isEqualTo(10);

        PropertySource<?> main = new YamlPropertySourceLoader()
                .load("main-application.yml", new FileSystemResource("src/main/resources/application.yml"))
                .get(0);
        MutablePropertySources mainSources = new MutablePropertySources();
        mainSources.addFirst(main);
        PropertyResolver mainResolver = new PropertySourcesPropertyResolver(mainSources);
        assertThat(mainResolver.getProperty("devflow.ai.provider")).isEqualTo("deterministic");
        assertThat(mainResolver.getProperty("devflow.ai.rate-limit.capacity", Integer.class))
                .isEqualTo(10);
    }

    @Test
    void loadtestProfileYamlDeclaresExpectedOpenAiStubSettings() throws Exception {
        ClassPathResource resource = new ClassPathResource("application-loadtest.yml");
        assertThat(resource.exists()).isTrue();

        List<PropertySource<?>> loaded =
                new YamlPropertySourceLoader().load("application-loadtest.yml", resource);
        assertThat(loaded).hasSize(1);

        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(loaded.get(0));
        PropertyResolver resolver = new PropertySourcesPropertyResolver(sources);

        assertThat(resolver.getProperty("devflow.ai.provider")).isEqualTo("openai");
        assertThat(resolver.getProperty("devflow.ai.require-provider", Boolean.class)).isTrue();
        assertThat(resolver.getProperty("devflow.ai.openai.api-key")).isEqualTo("loadtest-stub-key");
        assertThat(resolver.getProperty("devflow.ai.openai.model")).isEqualTo("loadtest-stub-model");
        assertThat(resolver.getProperty("devflow.ai.rate-limit.capacity", Integer.class))
                .isEqualTo(10_000);
        assertThat(resolver.getProperty("devflow.ai.openai.base-url")).isNotBlank();
    }
}
