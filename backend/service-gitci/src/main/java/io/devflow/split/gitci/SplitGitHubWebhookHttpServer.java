package io.devflow.split.gitci;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.Executors;

/**
 * T-085 D5 Task 7.1/7.2: Real HTTP endpoint serving {@code POST /api/v1/gitci/webhook/github}
 * with exact raw-bytes body preservation and RFC 7807 ProblemDetail error responses.
 */
public final class SplitGitHubWebhookHttpServer implements AutoCloseable {
    private static final int MAX_BODY_BYTES = 65_536;

    private final HttpServer server;
    private final SplitGitHubWebhookService service;
    private final Clock clock;

    public SplitGitHubWebhookHttpServer(SplitGitHubWebhookService service, Clock clock) throws IOException {
        this(service, clock, 0);
    }

    public SplitGitHubWebhookHttpServer(SplitGitHubWebhookService service, Clock clock, int port) throws IOException {
        this.service = service;
        this.clock = clock;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        this.server.createContext("/api/v1/gitci/webhook/github", this::handle);
        this.server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String webhookUrl(UUID repositoryId) {
        return "http://127.0.0.1:" + port() + "/api/v1/gitci/webhook/github"
                + (repositoryId == null ? "" : "?repositoryId=" + repositoryId);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                writeProblem(exchange, 405, "METHOD_NOT_ALLOWED", "Only POST is allowed");
                return;
            }
            UUID repositoryId = parseRepositoryId(exchange.getRequestURI().getRawQuery());
            String eventName = exchange.getRequestHeaders().getFirst("X-GitHub-Event");
            String deliveryId = exchange.getRequestHeaders().getFirst("X-GitHub-Delivery");
            String signature256 = exchange.getRequestHeaders().getFirst("X-Hub-Signature-256");
            String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
            int maxBodyBytes = MAX_BODY_BYTES;
            var requestBody = exchange.getRequestBody();
            byte[] rawBody = requestBody.readNBytes(maxBodyBytes);
            // Read the sentinel directly so an oversized chunk needs no following chunk header.
            if (rawBody.length == maxBodyBytes && requestBody.read() != -1) {
                exchange.getResponseHeaders().set("Connection", "close");
                writeProblem(exchange, 413, "WEBHOOK_TOO_LARGE", "Webhook payload exceeds maximum size");
                return;
            }

            var outcome = service.handleWebhook(
                    repositoryId, eventName, deliveryId, signature256, contentType, rawBody, clock.instant());
            if (outcome.problemCode() == null) {
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            } else {
                writeProblem(exchange, outcome.httpStatus(), outcome.problemCode(), outcome.detail());
            }
        } catch (Exception ex) {
            writeProblem(exchange, 500, "INTERNAL_ERROR", "Internal webhook processing error");
        }
    }

    private static UUID parseRepositoryId(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return null;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
            if ("repositoryId".equals(key)) {
                String value = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                try {
                    return UUID.fromString(value.trim());
                } catch (IllegalArgumentException ex) {
                    return null;
                }
            }
        }
        return null;
    }

    private static void writeProblem(HttpExchange exchange, int status, String code, String detail) throws IOException {
        String safeCode = code == null ? "WEBHOOK_ERROR" : code.replace("\"", "");
        String safeDetail = detail == null ? "Webhook rejected" : detail.replace("\"", "");
        String json = "{\"type\":\"about:blank\",\"title\":\"" + safeCode
                + "\",\"status\":" + status + ",\"code\":\"" + safeCode
                + "\",\"detail\":\"" + safeDetail + "\"}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/problem+json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
