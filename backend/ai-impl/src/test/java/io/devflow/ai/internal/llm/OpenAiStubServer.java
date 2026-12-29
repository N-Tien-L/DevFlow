package io.devflow.ai.internal.llm;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Local stand-in for the OpenAI chat completions API: scripted status, body and delay; records every
 * request. Tests never reach the real provider.
 */
public final class OpenAiStubServer {

    static final String COMPLETION_TEXT = "Stubbed answer from the fake provider.";
    static final String SUCCESS_BODY = """
            {"id":"chatcmpl-test","object":"chat.completion","created":1700000000,"model":"gpt-test-model",
             "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":42,"completion_tokens":7,"total_tokens":49}}
            """.formatted(COMPLETION_TEXT);

    public record RecordedRequest(String method, String path, String authorization, String body) {
    }

    public record ScriptedResponse(int status, String body) {
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<RecordedRequest> requests = new CopyOnWriteArrayList<>();
    private final Deque<ScriptedResponse> queuedResponses = new ConcurrentLinkedDeque<>();
    private volatile String upgradeHeader;
    private volatile int status = 200;
    private volatile String body = SUCCESS_BODY;
    private volatile long delayMs;
    private volatile int bytesBeforeDelay = -1;

    public OpenAiStubServer() {
        try {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void respond(int status, String body, long delayMs) {
        this.status = status;
        this.body = body;
        this.delayMs = delayMs;
        this.bytesBeforeDelay = -1;
    }

    /** Sends headers and the first {@code bytesBeforeHang} body bytes, then stalls for {@code hangMs}. */
    void respondThenHang(String body, int bytesBeforeHang, long hangMs) {
        respond(200, body, hangMs);
        this.bytesBeforeDelay = bytesBeforeHang;
    }

    /** Answers 200 with these bodies in order, then with the regular scripted response. */
    public void respondInSequence(List<String> bodies) {
        queuedResponses.clear();
        for (String queuedBody : bodies) {
            queuedResponses.add(new ScriptedResponse(200, queuedBody));
        }
    }

    /** Answers with these (status, body) responses in order, then with the regular scripted response. */
    public void respondStatusesInSequence(List<ScriptedResponse> responses) {
        queuedResponses.clear();
        queuedResponses.addAll(responses);
    }

    /** OpenAI chat completion envelope whose assistant message content is {@code content}. */
    public static String completionWithContent(String content) {
        try {
            return SUCCESS_BODY.replace("\"" + COMPLETION_TEXT + "\"",
                    new ObjectMapper().writeValueAsString(content));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** OpenAI chat completion envelope with no {@code model} field in the response body. */
    public static String completionWithoutModel(String content) {
        return completionWithContent(content).replace("\"model\":\"gpt-test-model\",", "");
    }

    public void reset() {
        queuedResponses.clear();
        requests.clear();
        respond(200, SUCCESS_BODY, 0);
    }

    /** The {@code Upgrade} header of the last request, or {@code null}. */
    String upgradeHeader() {
        return upgradeHeader;
    }

    public List<RecordedRequest> requests() {
        return requests;
    }

    public void stop() {
        server.stop(0);
        // Interrupt handlers still sleeping on a scripted delay.
        executor.shutdownNow();
    }

    private void handle(HttpExchange exchange) throws IOException {
        upgradeHeader = exchange.getRequestHeaders().getFirst("Upgrade");
        String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestHeaders().getFirst("Authorization"), requestBody));
        try {
            ScriptedResponse queued = queuedResponses.poll();
            int responseStatus = queued != null ? queued.status() : status;
            byte[] payload = (queued != null ? queued.body() : body).getBytes(StandardCharsets.UTF_8);
            int head = queued != null ? -1 : bytesBeforeDelay;
            if (queued == null && head < 0 && delayMs > 0) {
                Thread.sleep(delayMs);
            }
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(responseStatus, payload.length);
            try (OutputStream out = exchange.getResponseBody()) {
                if (head >= 0) {
                    out.write(payload, 0, head);
                    out.flush();
                    Thread.sleep(delayMs);
                    out.write(payload, head, payload.length - head);
                } else {
                    out.write(payload);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException ignored) {
            // Client gave up (read timeout) before the delayed response was written.
        } finally {
            exchange.close();
        }
    }
}
