package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * T-050: the concurrency settings are explicit, and the production {@code application.yml} declares them. The test
 * {@code application.yml} shadows the main one, so the running context alone would not notice a setting dropped from
 * the main file; this compares the two files key by key.
 */
@SpringBootTest
@DisplayName("Concurrency settings are explicit and declared in production config")
class ConcurrencySettingsTest {

    /** Keys the test yml mirrors from the main yml; the raw values (placeholders and defaults) must match. */
    private static final List<String> MIRRORED = List.of(
            "spring.threads.virtual.enabled",
            "spring.datasource.hikari.maximum-pool-size",
            "spring.datasource.hikari.connection-timeout",
            "management.endpoints.web.exposure.include");

    @Autowired
    private DataSource dataSource;

    @Autowired
    @Qualifier("taskScheduler")
    private ThreadPoolTaskScheduler taskScheduler;

    @Test
    void runningPoolUsesTheDefaults() {
        HikariDataSource hikari = (HikariDataSource) dataSource;
        assertThat(hikari.getMaximumPoolSize()).isEqualTo(20);
        assertThat(hikari.getConnectionTimeout()).isEqualTo(5_000L);
    }

    @Test
    void jobsRunOneAtATimeByDefault() {
        assertThat(taskScheduler.getPoolSize()).isEqualTo(1);
        assertThat(taskScheduler.getThreadNamePrefix()).isEqualTo("devflow-scheduling-");
    }

    @Test
    void mainConfigurationDeclaresTheConcurrencySettings() throws Exception {
        PropertySource<?> main = load(new FileSystemResource("src/main/resources/application.yml"));
        PropertySource<?> test = load(new ClassPathResource("application.yml"));

        assertThat(raw(main, "spring.threads.virtual.enabled")).isEqualTo("${SPRING_THREADS_VIRTUAL_ENABLED:true}");
        assertThat(raw(main, "spring.datasource.hikari.maximum-pool-size")).isEqualTo("${DB_POOL_SIZE:20}");
        assertThat(raw(main, "spring.datasource.hikari.connection-timeout"))
                .isEqualTo("${DB_CONNECTION_TIMEOUT_MS:5000}");
        assertThat(raw(main, "management.endpoints.web.exposure.include")).isEqualTo("health,info,prometheus");
        // Not mirrored on purpose: app tests keep actuator on the server port; ManagementPortIntegrationTest
        // covers the split.
        assertThat(raw(main, "management.server.port")).isEqualTo("${MANAGEMENT_PORT:8081}");
        assertThat(raw(main, "devflow.scheduling.pool-size")).isEqualTo("${SCHEDULING_POOL_SIZE:1}");
        assertThat(raw(main, "devflow.scheduling.await-termination-seconds"))
                .isEqualTo("${SCHEDULING_AWAIT_TERMINATION_SECONDS:30}");
        for (String key : MIRRORED) {
            assertThat(raw(test, key)).as("test application.yml mirror of " + key).isEqualTo(raw(main, key));
        }
    }

    private static String raw(PropertySource<?> source, String key) {
        return String.valueOf(source.getProperty(key));
    }

    private static PropertySource<?> load(Resource resource) throws Exception {
        assertThat(resource.exists()).as(resource.getDescription()).isTrue();
        return new YamlPropertySourceLoader().load(resource.getDescription(), resource).get(0);
    }
}
