package io.devflow.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.notification.api.NotificationResponse;
import io.devflow.notification.internal.ExpoPushClient.PushResult;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ExpoPushClientTest {
    private static final String TOKEN_ONE = "ExponentPushToken[clientTestOne12345]";
    private static final String TOKEN_TWO = "ExponentPushToken[clientTestTwo67890]";

    private HttpServer server;
    private AtomicInteger status;
    private AtomicReference<String> responseBody;
    private AtomicReference<String> lastAuth;
    private AtomicReference<String> lastBody;
    private ExpoPushClient client;

    @BeforeEach
    void setUp() throws IOException {
        status = new AtomicInteger(200);
        responseBody = new AtomicReference<>("{\"data\":[]}");
        lastAuth = new AtomicReference<>();
        lastBody = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/push", exchange -> {
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = responseBody.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        NotificationPushProperties properties = new NotificationPushProperties();
        properties.setApiUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/push");
        properties.setAccessToken("expo-secret-token");
        client = new ExpoPushClient(properties, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static NotificationResponse sample() {
        return new NotificationResponse(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "ci.task_failed", "CI failure", "Pipeline failed", UUID.randomUUID(), false, Instant.now(), null);
    }

    @Test
    void sendsBearerHeaderAndParsesOkAndDeviceNotRegisteredTickets() {
        responseBody.set("""
                {"data":[
                  {"status":"ok","id":"ticket-1"},
                  {"status":"error","message":"\\"%s\\" is not registered","details":{"error":"DeviceNotRegistered"}}
                ]}
                """.formatted(TOKEN_TWO));

        PushResult result = client.sendBatch(List.of(TOKEN_ONE, TOKEN_TWO), sample());

        assertThat(lastAuth.get()).isEqualTo("Bearer expo-secret-token");
        assertThat(lastBody.get()).contains(TOKEN_ONE).contains(TOKEN_TWO);
        assertThat(result.transientFailure()).isFalse();
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.tickets()).hasSize(2);
        assertThat(result.tickets().get(0).ok()).isTrue();
        assertThat(result.tickets().get(1).deviceNotRegistered()).isTrue();
        assertThat(result.toString()).doesNotContain(TOKEN_ONE).doesNotContain(TOKEN_TWO);
    }

    @Test
    void classifies5xxAsTransientAnd4xxAsPermanent() {
        status.set(503);
        responseBody.set("upstream down");
        PushResult transientResult = client.sendBatch(List.of(TOKEN_ONE), sample());
        assertThat(transientResult.transientFailure()).isTrue();
        assertThat(transientResult.errorKind()).isEqualTo("http_503");

        status.set(400);
        responseBody.set("bad request");
        PushResult permanentResult = client.sendBatch(List.of(TOKEN_ONE), sample());
        assertThat(permanentResult.transientFailure()).isFalse();
        assertThat(permanentResult.errorKind()).isEqualTo("http_400");
    }

    @Test
    void malformedJsonReturnsPermanentInvalidJsonWithoutLeakingBody() {
        responseBody.set("not-json-" + TOKEN_ONE);
        PushResult result = client.sendBatch(List.of(TOKEN_ONE), sample());
        assertThat(result.transientFailure()).isFalse();
        assertThat(result.errorKind()).isEqualTo("invalid_json");
        assertThat(result.toString()).doesNotContain(TOKEN_ONE);
    }
}
