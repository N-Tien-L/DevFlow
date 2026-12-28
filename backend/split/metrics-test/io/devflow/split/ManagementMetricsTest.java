package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.split.contract.route.AppendixDRouteMatrix;
import io.devflow.split.contract.route.RouteDisposition;
import io.devflow.split.contract.route.RouteEntry;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Prometheus metrics on the management port only, with labels that a caller cannot grow. */
class ManagementMetricsTest {
    private static final Pattern UUID_TEXT = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Pattern VARIABLE = Pattern.compile("\\{[^}]+}");

    @TempDir
    static Path temp;
    private static MetricsStack stack;

    @BeforeAll
    static void start() throws Exception {
        stack = new MetricsStack(temp, beans -> Management.meters(beans)
                .counter("devflow.split.delivery", "outcome", "quarantined").increment());
    }

    @AfterAll
    static void stop() {
        stack.close();
    }

    /** A route with a variable that this deployable serves. AI has no such GET route. */
    private static RouteEntry ownRoute() {
        return AppendixDRouteMatrix.ENTRIES.stream()
                .filter(entry -> entry.disposition() == RouteDisposition.REQUIRED && entry.pathTemplate().contains("{")
                        && (MetricsStack.OWNER.isEmpty()
                                ? entry.method().equals("GET") && entry.pathTemplate().equals("/api/v1/tasks/{taskId}")
                                : entry.owner().wireName().equals(MetricsStack.OWNER)))
                .findFirst().orElseThrow();
    }

    private static String concrete(RouteEntry route) {
        return VARIABLE.matcher(route.pathTemplate()).replaceAll(match -> UUID.randomUUID().toString());
    }

    @Test
    void managementPortServesJvmHttpAndDevFlowMeters() throws Exception {
        stack.publicPort(ownRoute().method(), concrete(ownRoute()));

        assertThat(stack.scrape())
                .contains("jvm_memory_used_bytes{", "jvm_memory_max_bytes{", "jvm_threads_live_threads",
                        "jvm_classes_loaded_classes", "process_uptime_seconds", "system_cpu_count")
                .contains("http_server_requests_seconds_bucket{", "le=\"0.2\"")
                .contains("uri=\"" + ownRoute().pathTemplate() + "\"")
                .contains("devflow_split_delivery_total{outcome=\"quarantined\"} 1.0");
        assertThat(stack.managementPort("/actuator/health/readiness").statusCode()).isEqualTo(200);
        assertThat(stack.managementPort("/actuator/metrics/devflow.split.delivery").statusCode()).isEqualTo(200);
    }

    @Test
    void publicPortRefusesEveryActuatorPath() throws Exception {
        for (String path : List.of("/actuator", "/actuator/", "/actuator/prometheus", "/actuator/prometheus/",
                "/actuator/prometheus;x=1", "/actuator/metrics", "/actuator/metrics/jvm.memory.used",
                "/actuator/health", "/actuator/health/readiness", "/actuator/env", "/%61ctuator/prometheus",
                "//actuator/prometheus", "/api/../actuator/prometheus", "/actuator/PROMETHEUS")) {
            for (String method : List.of("GET", "HEAD", "POST", "OPTIONS")) {
                var response = stack.publicPort(method, path);
                assertThat(response.statusCode()).as(method + " " + path).isBetween(400, 499);
                assertThat(response.body()).as(method + " " + path)
                        .doesNotContain("jvm_", "http_server_requests", "\"status\":\"UP\"", "measurements");
            }
        }
    }

    @Test
    void manyDistinctRequestsAddNoSeriesAndNoCallerText() throws Exception {
        var route = ownRoute();
        warmUp(route);
        var before = series(stack.scrape());

        for (int i = 0; i < 60; i++) {
            stack.publicPort(route.method(), concrete(route) + "?token=secret-" + i);
            stack.publicPort("GET", "/nowhere-" + i + "/" + UUID.randomUUID());
            stack.publicPort("GET", "/api/v1/tasks/" + UUID.randomUUID() + "/nothing-" + i);
            stack.publicPort("GET", "/actuator/metrics/leak-" + i);
            stack.publicPort("BREW" + i, concrete(route));
        }

        var scrape = stack.scrape();
        var after = series(scrape);
        // One new series per new status of an unknown path or method, never one per request.
        assertThat(after.size() - before.size()).isLessThanOrEqualTo(4);
        assertThat(after).allSatisfy(line -> assertThat(line).containsPattern(
                "method=\"(GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|OTHER)\""));
        assertThat(after).extracting(line -> line.replaceAll(".*uri=\"([^\"]*)\".*", "$1"))
                .allSatisfy(uri -> assertThat(uri).isIn("UNKNOWN", route.pathTemplate(), "/api/v1/tasks/{taskId}"));
        assertThat(scrape).doesNotContain("nowhere-", "nothing-", "leak-", "BREW", "secret-");
        assertThat(UUID_TEXT.matcher(scrape).find()).as("no ID in any label").isFalse();
    }

    private static void warmUp(RouteEntry route) throws Exception {
        stack.publicPort(route.method(), concrete(route));
        stack.publicPort("GET", "/nowhere/" + UUID.randomUUID());
    }

    private static Set<String> series(String scrape) {
        return scrape.lines().filter(line -> line.startsWith("http_server_requests_seconds_count{"))
                .map(line -> line.substring(0, line.lastIndexOf(' '))).collect(Collectors.toSet());
    }
}
