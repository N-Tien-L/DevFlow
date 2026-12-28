package io.devflow.split;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.context.ConfigurableApplicationContext;

/** The real management wiring of this deployable on two free ports, without its domain beans. */
final class MetricsStack implements AutoCloseable {
    /** Empty for the gateway. The Gradle test task sets it. */
    static final String OWNER = System.getProperty("devflow.test.owner", "");

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ConfigurableApplicationContext app;
    private final int port;
    private final int managementPort;

    MetricsStack(Path temp, Consumer<SingletonBeanRegistry> configure) throws IOException {
        try (var first = new ServerSocket(0); var second = new ServerSocket(0)) {
            port = first.getLocalPort();
            managementPort = second.getLocalPort();
        }
        var key = Files.write(temp.resolve("key"), "k".repeat(64).getBytes(StandardCharsets.UTF_8));
        var arguments = new ArrayList<>(List.of(Management.arguments(port, managementPort)));
        arguments.add("--devflow.split.internal-secret-file=" + key);
        arguments.add("--devflow.split.relay-port=0");
        app = Management.application(OWNER, () -> true, () -> {}, configure).run(arguments.toArray(String[]::new));
    }

    ConfigurableApplicationContext app() {
        return app;
    }

    HttpResponse<String> publicPort(String method, String path) throws Exception {
        return send(port, method, path);
    }

    HttpResponse<String> managementPort(String path) throws Exception {
        return send(managementPort, "GET", path);
    }

    String scrape() throws Exception {
        var response = managementPort("/actuator/prometheus");
        if (response.statusCode() != 200) {
            throw new AssertionError("The scrape answered " + response.statusCode() + " for '" + OWNER + "'");
        }
        return response.body();
    }

    private HttpResponse<String> send(int target, String method, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + target + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody()).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Override
    public void close() {
        http.close();
        app.close();
    }
}
