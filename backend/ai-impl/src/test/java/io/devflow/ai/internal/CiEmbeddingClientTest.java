package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.internal.config.AiProperties;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CiEmbeddingClientTest {
    @Test
    void repeatedInvalidResponsesOpenCircuitAndSlowCallsAreBounded() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (requests.incrementAndGet() <= 2) {
                    exchange.sendResponseHeaders(200, 20);
                    exchange.getResponseBody().write(1);
                    exchange.getResponseBody().flush();
                    try { Thread.sleep(1100); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                } else {
                    exchange.sendResponseHeaders(400, -1);
                }
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.setProvider(AiProperties.Provider.OPENAI);
            properties.getOpenai().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getOpenai().setApiKey("fixture");
            var client = new CiEmbeddingClient(properties, new ObjectMapper(), Duration.ofMillis(150), true);
            var input = new EmbeddingInput(UUID.randomUUID(), "error ValueError");
            org.junit.jupiter.api.Assertions.assertTimeout(java.time.Duration.ofMillis(950),
                    () -> assertThat(client.embed(input).status()).isEqualTo("TIMEOUT"));
            Thread.sleep(1200);
            for (int n = 0; n < 9; n++) assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            int count = requests.get();
            assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isEqualTo(count);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void requiresSafeSymbolsAndKeyRetriesOnceAndRejectsMalformedResponses() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        var mapper = new ObjectMapper();
        server.createContext("/tenant-a/v1/embeddings", exchange -> {
            try (exchange) {
                int n = requests.incrementAndGet();
                var body = mapper.readTree(exchange.getRequestBody());
                if (!body.path("input").asText().equals("error java.lang.NullPointerException\nat java.util.List.get")
                        || !"Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var values = new float[n == 3 ? 1 : 1536];
                if (n != 4) values[0] = 1;
                var response = mapper.writeValueAsBytes(java.util.Map.of("model", n == 5 ? "other" :
                        "text-embedding-3-small", "data", java.util.List.of(java.util.Map.of("embedding", values))));
                if (n == 6) response = new byte[140000];
                if (n == 7) response = new String(response, java.nio.charset.StandardCharsets.UTF_8)
                        .replace("[1.0,", "[1e100,").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(n == 1 ? 503 : 200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            var input = new EmbeddingInput(UUID.randomUUID(), "error java.lang.NullPointerException\nat java.util.List.get");
            properties.setProvider(AiProperties.Provider.OPENAI);
            properties.getOpenai().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getOpenai().setBaseUrl(properties.getOpenai().getBaseUrl() + "/tenant-a");
            var client = new CiEmbeddingClient(properties, mapper, Duration.ofSeconds(5), true);
            assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            properties.getOpenai().setApiKey("fixture");
            assertThat(new CiEmbeddingClient(properties, mapper).embed(input).status()).isEqualTo("UNAVAILABLE");
            assertThat(client.embed(new EmbeddingInput(input.workspaceId(), "error user@example.com")).status())
                    .isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isZero();
            var result = client.embed(input);
            assertThat(result.status()).isEqualTo("OK");
            assertThat(result.values()).hasSize(1536);
            assertThat(requests.get()).isEqualTo(2);
            for (int i = 0; i < 5; i++) assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isEqualTo(7);
        } finally {
            server.stop(0);
        }
    }
}
