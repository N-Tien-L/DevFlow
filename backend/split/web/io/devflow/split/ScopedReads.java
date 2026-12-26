package io.devflow.split;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.function.Function;
import static io.devflow.split.SplitRuntimeEndpoints.hmac;

/** Private owner reads. Sign the complete path, caller, target and response. */
final class ScopedReads {
    private final byte[] key = java.util.Objects.requireNonNull(SplitRuntimeEndpoints.loadInternalHmacKey());
    private final String caller;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    ScopedReads(String caller) { this.caller = caller; }

    String get(String owner, String resource) {
        String path = "/reads/" + caller + "/" + Instant.now().getEpochSecond() + "/" + resource;
        String signature = hmac(key, owner + path);
        var request = HttpRequest.newBuilder(URI.create("http://" + owner + ":8083" + path))
                .timeout(Duration.ofSeconds(2)).header("X-Read", signature).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200 && matches(hmac(key, signature + response.body()),
                    response.headers().firstValue("X-Result").orElse(""))) return response.body();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException ignored) {
            // A failed lookup must never become an empty decision.
        }
        throw new IllegalStateException("Owner read unavailable");
    }

    boolean member(UUID workspace, UUID user) {
        return "true".equals(get("auth", "member/" + workspace + "/" + user));
    }

    List<UUID> assignees(UUID workspace, UUID task) {
        return get("board", "assignees/" + workspace + "/" + task).lines().map(UUID::fromString).toList();
    }

    private static boolean matches(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    static AutoCloseable serve(String owner, Function<String[], String> reader) {
        byte[] key = java.util.Objects.requireNonNull(SplitRuntimeEndpoints.loadInternalHmacKey());
        try {
            var server = HttpServer.create(new InetSocketAddress(8083), 32);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/reads/", exchange -> {
                try (exchange) {
                    String path = exchange.getRequestURI().getRawPath();
                    String[] p = path.split("/");
                    String signature = hmac(key, owner + path);
                    try {
                        if (!"GET".equals(exchange.getRequestMethod()) || p.length < 6 || path.length() > 1500
                                || !matches(signature, exchange.getRequestHeaders().getFirst("X-Read"))
                                || !p[3].matches("[0-9]{10}")
                                || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(p[3])) > 10
                                || !("gitci".equals(p[2]) || ("notification".equals(p[2])
                                    && ("member".equals(p[4]) || "assignees".equals(p[4]))))) {
                            exchange.sendResponseHeaders(403, -1);
                            return;
                        }
                        String result = reader.apply(p);
                        byte[] body = result.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().set("X-Result", hmac(key, signature + result));
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                    } catch (RuntimeException ex) {
                        exchange.sendResponseHeaders(503, -1);
                    }
                }
            });
            server.start();
            return () -> server.stop(0);
        } catch (java.io.IOException ex) {
            throw new java.io.UncheckedIOException(ex);
        }
    }
}
