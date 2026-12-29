package io.devflow.ai.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal MCP client over the real SSE transport, for integration tests: opens {@code GET /sse} with a bearer
 * token, reads the announced message endpoint, and posts raw JSON-RPC to it. Responses arrive as SSE
 * {@code message} events on the stream.
 */
public final class McpSseClient implements AutoCloseable {

    /** One server-sent event. */
    public record SseEvent(String id, String event, String data) {}

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final BlockingQueue<SseEvent> events = new LinkedBlockingQueue<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private final String baseUrl;
    private final String token;
    private final int streamStatus;
    private final InputStream stream;
    private final String messagePath;

    private McpSseClient(String baseUrl, String token) throws Exception {
        this.baseUrl = baseUrl;
        this.token = token;
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + "/sse"))
                .header("Accept", "text/event-stream")
                .GET();
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        HttpResponse<InputStream> response = http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofInputStream())
                .get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        this.streamStatus = response.statusCode();
        this.stream = response.body();
        if (streamStatus != 200) {
            stream.close();
            this.messagePath = null;
            return;
        }
        Thread reader = new Thread(this::readEvents, "mcp-sse-test-reader");
        reader.setDaemon(true);
        reader.start();
        SseEvent endpoint = nextEvent();
        if (endpoint == null || !"endpoint".equals(endpoint.event())) {
            throw new IllegalStateException("No endpoint event within " + TIMEOUT + ": " + endpoint);
        }
        this.messagePath = endpoint.data();
    }

    /** Opens the event stream; check {@link #streamStatus()} before using the session. */
    public static McpSseClient open(String baseUrl, String token) throws Exception {
        return new McpSseClient(baseUrl, token);
    }

    /** Opens the stream and completes the MCP initialize handshake. */
    public static McpSseClient connect(String baseUrl, String token) throws Exception {
        McpSseClient client = open(baseUrl, token);
        if (client.streamStatus() != 200) {
            throw new IllegalStateException("SSE stream refused with HTTP " + client.streamStatus());
        }
        client.initialize();
        return client;
    }

    public int streamStatus() {
        return streamStatus;
    }

    /** The announced message endpoint, e.g. {@code /mcp/message?sessionId=...}. */
    public String messagePath() {
        return messagePath;
    }

    public String sessionId() {
        return messagePath.substring(messagePath.indexOf("sessionId=") + "sessionId=".length());
    }

    public void initialize() throws Exception {
        JsonNode result = request("initialize", Map.of(
                "protocolVersion", "2024-11-05",
                "capabilities", Map.of(),
                "clientInfo", Map.of("name", "devflow-test", "version", "1")));
        if (result.has("error")) {
            throw new IllegalStateException("initialize failed: " + result);
        }
        int status = post(token, messagePath, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        if (status != 200) {
            throw new IllegalStateException("initialized notification failed with HTTP " + status);
        }
    }

    /** Calls a tool and returns the JSON-RPC response ({@code result.content[0].text}, {@code result.isError}). */
    public JsonNode callTool(String name, Map<String, ?> arguments) throws Exception {
        return request("tools/call", Map.of("name", name, "arguments", arguments));
    }

    /** First text content of a tools/call response. */
    public static String text(JsonNode response) {
        return response.path("result").path("content").path(0).path("text").asText();
    }

    public static boolean isError(JsonNode response) {
        return response.path("result").path("isError").asBoolean(false);
    }

    public JsonNode request(String method, Map<String, ?> params) throws Exception {
        int id = nextId.getAndIncrement();
        int status = post(token, messagePath, Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params));
        if (status != 200) {
            throw new IllegalStateException(method + " was refused with HTTP " + status);
        }
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            SseEvent event = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (event == null) {
                break;
            }
            JsonNode message = objectMapper.readTree(event.data());
            if (message.path("id").asInt(-1) == id) {
                return message;
            }
        }
        throw new IllegalStateException("No response to " + method + " within " + TIMEOUT);
    }

    /** Posts a raw JSON-RPC message with any token to any message path; returns the HTTP status. */
    public int post(String bearer, String path, Object body) throws Exception {
        return postForResponse(bearer, path, body).statusCode();
    }

    public HttpResponse<String> postForResponse(String bearer, String path, Object body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Next event on the stream, or {@code null} if none arrives in time. */
    public SseEvent nextEvent() throws InterruptedException {
        return events.poll(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }

    /** Next event within {@code wait}, or {@code null}. */
    public SseEvent nextEvent(Duration wait) throws InterruptedException {
        return events.poll(wait.toMillis(), TimeUnit.MILLISECONDS);
    }

    private void readEvents() {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String id = null;
            String event = null;
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    if (event != null || !data.isEmpty()) {
                        events.add(new SseEvent(id, event, data.toString()));
                    }
                    id = null;
                    event = null;
                    data.setLength(0);
                } else if (line.startsWith("id:")) {
                    id = field(line, 3);
                } else if (line.startsWith("event:")) {
                    event = field(line, 6);
                } else if (line.startsWith("data:")) {
                    if (!data.isEmpty()) {
                        data.append('\n');
                    }
                    data.append(field(line, 5));
                }
            }
        } catch (IOException closed) {
            // Stream closed by the test or the server.
        }
    }

    private static String field(String line, int prefixLength) {
        String value = line.substring(prefixLength);
        return value.startsWith(" ") ? value.substring(1) : value;
    }

    @Override
    public void close() throws IOException {
        stream.close();
    }
}
