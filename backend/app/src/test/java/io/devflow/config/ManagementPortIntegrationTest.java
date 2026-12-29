package io.devflow.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * T-050: actuator runs on a separate internal management port, as in production ({@code management.server.port}).
 * The public server port serves no actuator endpoint, so metrics and health details (which name the failing component
 * during a database outage) never reach clients; Prometheus and the container healthcheck use the management port.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "management.server.port=0")
// Boot disables metrics export in tests unless asked; the management-port scrape is part of what is tested here.
@AutoConfigureObservability(tracing = false)
@DisplayName("Actuator is served only on the internal management port")
class ManagementPortIntegrationTest {

    @LocalServerPort
    private int serverPort;

    @LocalManagementPort
    private int managementPort;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @Test
    void thePublicPortServesNoActuatorEndpoint() throws Exception {
        assertThat(managementPort).isNotEqualTo(serverPort);
        for (String path : List.of("/actuator/health", "/actuator/prometheus", "/actuator/info", "/actuator/env")) {
            HttpResponse<String> response = get(serverPort, path);
            assertThat(response.statusCode()).as(path).isNotEqualTo(200);
            assertThat(response.body()).as(path).doesNotContain("jvm_threads", "\"components\"");
        }
    }

    @Test
    void theManagementPortServesHealthAndMetricsOnly() throws Exception {
        HttpResponse<String> health = get(managementPort, "/actuator/health");
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).contains("\"status\":\"UP\"");

        HttpResponse<String> metrics = get(managementPort, "/actuator/prometheus");
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("jvm_threads_live_threads", "hikaricp_connections_pending");

        for (String hidden : List.of("/actuator/env", "/actuator/threaddump", "/actuator/heapdump")) {
            assertThat(get(managementPort, hidden).statusCode()).as(hidden).isNotEqualTo(200);
        }
    }

    private HttpResponse<String> get(int port, String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
