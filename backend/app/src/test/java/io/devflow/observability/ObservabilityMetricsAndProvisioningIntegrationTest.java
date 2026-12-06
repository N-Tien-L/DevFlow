package io.devflow.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * T-042: verifies that /actuator/prometheus exports every JVM, CPU, HikariCP, and HTTP histogram
 * metric required by the provisioned Grafana dashboard, and that the infra provisioning files
 * stay syntactically valid and wired consistently.
 */
@SpringBootTest(properties = {
        "management.endpoints.web.exposure.include=health,info,prometheus",
        "management.endpoint.health.show-details=always"
})
@AutoConfigureMockMvc
@AutoConfigureObservability(tracing = false)
@DisplayName("T-042 Observability metrics export and Grafana provisioning")
class ObservabilityMetricsAndProvisioningIntegrationTest {

    @DynamicPropertySource
    static void loadProductionManagementMetricsConfig(DynamicPropertyRegistry registry) throws Exception {
        // Test classpath's application.yml shadows src/main/resources/application.yml; load the real
        // production management.metrics.* properties directly so this test validates the shipped YAML.
        Path mainAppYml = resolveRepoRoot().resolve("backend/app/src/main/resources/application.yml");
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("prod-application-yml", new FileSystemResource(mainAppYml));
        int loaded = 0;
        for (PropertySource<?> source : sources) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                for (String name : enumerable.getPropertyNames()) {
                    if (name.startsWith("management.metrics.")) {
                        Object value = enumerable.getProperty(name);
                        registry.add(name, () -> value);
                        loaded++;
                    }
                }
            }
        }
        assertThat(loaded)
                .as("Expected management.metrics.* properties in %s", mainAppYml)
                .isGreaterThan(0);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void prometheusEndpointExportsJvmCpuHikariAndHttpLatencyHistogramBuckets() throws Exception {
        // Trigger a DB round-trip and both a public + authenticated Board API request so HikariCP
        // and HTTP / Board histogram buckets are populated on /actuator/prometheus.
        assertThat(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());

        UUID userId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users(id, email, password_hash, full_name, status, token_version, created_at, updated_at) "
                        + "VALUES (?, ?, 'test-hash', 'Observability Tester', 'ACTIVE', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                userId, "obs-" + userId + "@devflow.test");
        try {
            String token = jwtTokenProvider.generateAccessToken(userId, "obs-" + userId + "@devflow.test", 0);
            mockMvc.perform(get("/api/v1/boards/" + UUID.randomUUID())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isNotFound());
        } finally {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }

        String scrape = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // JVM memory, threads & process/system CPU
        assertThat(scrape)
                .contains("jvm_memory_used_bytes")
                .contains("jvm_memory_committed_bytes")
                .contains("jvm_memory_max_bytes")
                .contains("jvm_threads_live_threads")
                .contains("jvm_threads_daemon_threads")
                .contains("jvm_threads_peak_threads")
                .contains("process_cpu_usage")
                .contains("system_cpu_usage")
                .contains("process_uptime_seconds");

        // HikariCP connection pool metrics
        assertThat(scrape)
                .contains("hikaricp_connections_active")
                .contains("hikaricp_connections_idle")
                .contains("hikaricp_connections_pending")
                .contains("hikaricp_connections_max")
                .contains("hikaricp_connections_acquire_seconds_count")
                .contains("hikaricp_connections_acquire_seconds_sum")
                .contains("hikaricp_connections_usage_seconds_count")
                .contains("hikaricp_connections_usage_seconds_sum")
                .contains("hikaricp_connections_timeout_total");

        // HTTP server latency histogram buckets (including exact 0.2s = 200ms CRUD P95 SLA boundary)
        assertThat(scrape)
                .contains("http_server_requests_seconds_bucket")
                .containsPattern("http_server_requests_seconds_bucket\\{[^\\n]*le=\"0\\.2\"[^\\n]*\\}")
                .contains("http_server_requests_seconds_count")
                .contains("http_server_requests_seconds_sum");

        // Board CRUD latency histogram buckets (devflow.board.api.duration)
        assertThat(scrape)
                .contains("devflow_board_api_duration_seconds_bucket")
                .containsPattern("devflow_board_api_duration_seconds_bucket\\{[^\\n]*le=\"0\\.2\"[^\\n]*\\}");
    }

    @Test
    void grafanaProvisioningAndDashboardJsonAreValidAndWiredConsistently() throws Exception {
        Path repoRoot = resolveRepoRoot();
        Path prometheusCfg = repoRoot.resolve("infra/prometheus/prometheus.yml");
        Path datasourceCfg = repoRoot.resolve("infra/grafana/provisioning/datasources/prometheus.yml");
        Path dashboardProviderCfg = repoRoot.resolve("infra/grafana/provisioning/dashboards/dashboards.yml");
        Path dashboardJsonFile = repoRoot.resolve("infra/grafana/dashboards/devflow-system-overview.json");
        Path composeFile = repoRoot.resolve("docker-compose.yml");

        assertThat(prometheusCfg).isRegularFile();
        assertThat(datasourceCfg).isRegularFile();
        assertThat(dashboardProviderCfg).isRegularFile();
        assertThat(dashboardJsonFile).isRegularFile();
        assertThat(composeFile).isRegularFile();

        String prometheusYaml = Files.readString(prometheusCfg, StandardCharsets.UTF_8);
        assertThat(prometheusYaml)
                .contains("job_name: devflow-backend")
                .contains("metrics_path: /actuator/prometheus")
                .contains("backend:8080");

        String datasourceYaml = Files.readString(datasourceCfg, StandardCharsets.UTF_8);
        assertThat(datasourceYaml)
                .contains("uid: prometheus")
                .contains("type: prometheus")
                .contains("url: http://prometheus:9090")
                .contains("isDefault: true");

        String providerYaml = Files.readString(dashboardProviderCfg, StandardCharsets.UTF_8);
        assertThat(providerYaml)
                .contains("type: file")
                .contains("path: /etc/grafana/dashboards");

        String composeYaml = Files.readString(composeFile, StandardCharsets.UTF_8);
        assertThat(composeYaml)
                .contains("./infra/grafana/provisioning:/etc/grafana/provisioning")
                .contains("./infra/grafana/dashboards:/etc/grafana/dashboards");

        JsonNode dashboard = objectMapper.readTree(Files.readString(dashboardJsonFile, StandardCharsets.UTF_8));
        assertThat(dashboard.path("uid").asText()).isEqualTo("devflow-system-overview");
        assertThat(dashboard.path("title").asText()).isNotBlank();
        assertThat(dashboard.path("schemaVersion").asInt()).isGreaterThanOrEqualTo(36);

        JsonNode panels = dashboard.path("panels");
        assertThat(panels.isArray()).isTrue();
        assertThat(panels.size()).isGreaterThanOrEqualTo(15);

        Set<Integer> seenIds = new HashSet<>();
        List<String> allExprs = new ArrayList<>();
        List<int[]> boxes = new ArrayList<>();

        for (JsonNode panel : panels) {
            int id = panel.path("id").asInt();
            assertThat(seenIds.add(id)).as("Duplicate panel id %s", id).isTrue();

            JsonNode grid = panel.path("gridPos");
            int x = grid.path("x").asInt();
            int y = grid.path("y").asInt();
            int w = grid.path("w").asInt();
            int h = grid.path("h").asInt();
            assertThat(x).isGreaterThanOrEqualTo(0);
            assertThat(w).isGreaterThan(0);
            assertThat(x + w).as("Panel %s exceeds 24-column Grafana grid", id).isLessThanOrEqualTo(24);
            assertThat(h).isGreaterThan(0);
            for (int[] other : boxes) {
                boolean overlaps = x < other[0] + other[2] && x + w > other[0]
                        && y < other[1] + other[3] && y + h > other[1];
                assertThat(overlaps)
                        .as("Panel %s overlaps panel %s", id, other[4])
                        .isFalse();
            }
            boxes.add(new int[]{x, y, w, h, id});

            if (!"row".equals(panel.path("type").asText())) {
                assertThat(panel.path("datasource").path("uid").asText())
                        .as("Panel %s datasource uid", id)
                        .isEqualTo("prometheus");
                JsonNode targets = panel.path("targets");
                assertThat(targets.isArray() && !targets.isEmpty())
                        .as("Panel %s must define at least one PromQL target", id)
                        .isTrue();
                for (JsonNode target : targets) {
                    assertThat(target.path("datasource").path("uid").asText()).isEqualTo("prometheus");
                    String expr = target.path("expr").asText();
                    assertThat(expr).isNotBlank();
                    allExprs.add(expr);
                }
            }
        }

        String joinedExprs = String.join("\n", allExprs);
        // Core T-042 coverage: JVM memory, CPU, HikariCP pool, HTTP P95 histogram, and Event Bus
        assertThat(joinedExprs)
                .contains("jvm_memory_used_bytes")
                .contains("process_cpu_usage")
                .contains("system_cpu_usage")
                .contains("hikaricp_connections_active")
                .contains("hikaricp_connections_idle")
                .contains("hikaricp_connections_pending")
                .contains("hikaricp_connections_max")
                .contains("histogram_quantile(0.95,")
                .contains("http_server_requests_seconds_bucket")
                .contains("devflow_board_api_duration_seconds_bucket")
                .contains("devflow_task_events_dispatch_total")
                .contains("devflow_task_events_consume_total");
    }

    private static Path resolveRepoRoot() {
        for (Path candidate : List.of(Path.of("../.."), Path.of(".."), Path.of("."))) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(normalized.resolve("docker-compose.yml"))
                    && Files.isDirectory(normalized.resolve("infra"))) {
                return normalized;
            }
        }
        throw new IllegalStateException("Could not locate DevFlow repository root from " + Path.of("").toAbsolutePath());
    }
}
