package io.devflow.ai.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.config.AiProperties.Embedding.EmbeddingProvider;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class CiEmbeddingClientTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void repeatedInvalidResponsesOpenCircuitAndSlowCallsAreBounded() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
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
            properties.setProvider(AiProperties.Provider.DETERMINISTIC);
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getEmbedding().setApiKey("fixture");
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofMillis(150), true);
            var input = new EmbeddingInput(UUID.randomUUID(), "error ValueError");
            org.junit.jupiter.api.Assertions.assertTimeout(Duration.ofMillis(950),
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
        server.createContext("/tenant-a/v1/embeddings", exchange -> {
            try (exchange) {
                int n = requests.incrementAndGet();
                var body = MAPPER.readTree(exchange.getRequestBody());
                if (!body.path("input").asText().equals("error java.lang.NullPointerException\nat java.util.List.get")
                        || !"Bearer fixture".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(400, -1);
                    return;
                }
                var values = new float[n == 3 ? 1 : 1536];
                if (n != 4) values[0] = 1;
                var response = MAPPER.writeValueAsBytes(Map.of("model", n == 5 ? "other" :
                        "text-embedding-3-small", "data", List.of(Map.of("embedding", values))));
                if (n == 6) response = new byte[140000];
                if (n == 7) response = new String(response, StandardCharsets.UTF_8)
                        .replace("[1.0,", "[1e100,").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(n == 1 ? 503 : 200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            var input = new EmbeddingInput(UUID.randomUUID(), "error java.lang.NullPointerException\nat java.util.List.get");
            // Even when chat provider is OPENAI with credentials, embedding reads exclusively from devflow.ai.embedding.
            properties.setProvider(AiProperties.Provider.OPENAI);
            properties.getOpenai().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/tenant-a");
            properties.getOpenai().setApiKey("chat-only-key");
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");

            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/tenant-a");
            assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            properties.getEmbedding().setApiKey("fixture");
            assertThat(new CiEmbeddingClient(properties, MAPPER).embed(input).status()).isEqualTo("UNAVAILABLE");
            assertThat(client.embed(new EmbeddingInput(input.workspaceId(), "error user@example.com")).status())
                    .isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isZero();

            var result = client.embed(input);
            assertThat(result.status()).isEqualTo("OK");
            assertThat(result.modelKey()).isEqualTo("openai:text-embedding-3-small:v2:1536");
            assertThat(result.values()).hasSize(1536);
            assertThat(requests.get()).isEqualTo(2);
            for (int i = 0; i < 5; i++) assertThat(client.embed(input).status()).isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isEqualTo(7);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = AiProperties.Provider.class, names = {"GEMINI", "DETERMINISTIC"})
    void runsIndependentlyWhenChatUsesGeminiOrDeterministic(AiProperties.Provider chatProvider) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                var values = new float[384];
                values[0] = 1f;
                var response = MAPPER.writeValueAsBytes(Map.of(
                        "model", "BAAI/bge-small-en-v1.5",
                        "data", List.of(Map.of("embedding", values))));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.setProvider(chatProvider);
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI_COMPATIBLE);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getEmbedding().setApiKey("fixture");
            properties.getEmbedding().setModel("BAAI/bge-small-en-v1.5");
            properties.getEmbedding().setDimensions(384);
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            var result = client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError: bad input"));
            assertThat(result.status()).isEqualTo("OK");
            assertThat(result.modelKey()).isEqualTo("openai_compatible:BAAI/bge-small-en-v1.5:v2:384");
            assertThat(result.values()).hasSize(384);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @EnumSource(value = EmbeddingProvider.class, names = {"OPENAI", "OPENAI_COMPATIBLE"})
    void failsClosedWhenApiKeyIsBlankForEitherProvider(EmbeddingProvider provider) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getEmbedding().setProvider(provider);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getEmbedding().setApiKey("   ");
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status())
                    .isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @CsvSource({
            "'', /v1/embeddings",
            "/, /v1/embeddings",
            "/tenant-a, /tenant-a/v1/embeddings",
            "/tenant-a/, /tenant-a/v1/embeddings",
            "/v1, /v1/embeddings",
            "/v1/, /v1/embeddings",
            "/v1beta/openai, /v1beta/openai/embeddings",
            "/v1beta/openai/, /v1beta/openai/embeddings",
            "/openai, /openai/embeddings",
            "/v1/embeddings, /v1/embeddings",
            "/v1/embeddings/, /v1/embeddings",
            "/tenant-a/v1, /tenant-a/v1/embeddings",
            "/v1.0/openai, /v1.0/openai/embeddings"
    })
    void joinsEmbeddingEndpointPathWithoutDuplicateVersionSegments(String basePath, String expectedPath) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var seenPath = new AtomicReference<String>();
        server.createContext("/", exchange -> {
            try (exchange) {
                seenPath.set(exchange.getRequestURI().getRawPath());
                exchange.getRequestBody().readAllBytes();
                var response = MAPPER.writeValueAsBytes(Map.of(
                        "model", "text-embedding-3-small",
                        "data", List.of(Map.of("embedding", new float[] {1f, 0f}))));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI_COMPATIBLE);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + basePath);
            properties.getEmbedding().setApiKey("fixture");
            properties.getEmbedding().setDimensions(2);
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status()).isEqualTo("OK");
            assertThat(seenPath.get()).isEqualTo(expectedPath);
        } finally {
            server.stop(0);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "http://example.com/v1",
            "http://localhost:8080/v1",
            "ftp://example.com/v1",
            "https://user:pass@example.com/v1",
            "https://example.com/v1?key=1",
            "https://example.com/v1#frag",
            "http://127.0.0.1:8080/v1?x=1",
            "http://127.0.0.1:8080/v1#x",
            "http://user@127.0.0.1:8080/v1",
            "https://example.com/v1/../v2",
            "https://example.com/..",
            "https://example.com/v1/.",
            "https://example.com/v1/./openai",
            "https://example.com/v1/%2e%2e/admin",
            "https://example.com/v1/%2E/admin",
            "https://example.com/v1%2fembeddings",
            "https://example.com/v1%2Fembeddings",
            "https://example.com/v1%5cadmin",
            "https://example.com/v1\\admin",
            "not a uri"
    })
    void rejectsUntrustedOrMalformedBaseUrlsWithoutSendingRequests(String baseUrl) {
        var properties = new AiProperties();
        properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI);
        properties.getEmbedding().setBaseUrl(baseUrl);
        properties.getEmbedding().setApiKey("fixture");
        var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
        assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status())
                .isEqualTo("UNAVAILABLE");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/../v1", "/v1/%2e%2e/v1", "/v1/%2Fembeddings", "/v1/./openai", "/v1%5c"})
    void rejectsTraversalPathsOnLoopbackWithZeroOutboundRequests(String badPath) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + badPath);
            properties.getEmbedding().setApiKey("fixture");
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status())
                    .isEqualTo("UNAVAILABLE");
            assertThat(requests.get()).isZero();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void togglesDimensionsFieldInRequestBodyBasedOnSendDimensions() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<JsonNode> payloads = Collections.synchronizedList(new ArrayList<>());
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                payloads.add(MAPPER.readTree(exchange.getRequestBody()));
                var response = MAPPER.writeValueAsBytes(Map.of(
                        "model", "text-embedding-3-small",
                        "data", List.of(Map.of("embedding", new float[] {1f, 0f, 0f, 0f}))));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI_COMPATIBLE);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getEmbedding().setApiKey("fixture");
            properties.getEmbedding().setDimensions(4);
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);

            properties.getEmbedding().setSendDimensions(true);
            assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status()).isEqualTo("OK");

            properties.getEmbedding().setSendDimensions(false);
            assertThat(client.embed(new EmbeddingInput(UUID.randomUUID(), "error ValueError")).status()).isEqualTo("OK");

            assertThat(payloads).hasSize(2);
            assertThat(payloads.get(0).has("dimensions")).isTrue();
            assertThat(payloads.get(0).get("dimensions").asInt()).isEqualTo(4);
            assertThat(payloads.get(1).has("dimensions")).isFalse();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void validatesMultiLanguageSignaturesUpToFifteenFramesAndRejectsUnsafePayloads() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new AtomicInteger();
        server.createContext("/v1/embeddings", exchange -> {
            try (exchange) {
                requests.incrementAndGet();
                exchange.getRequestBody().readAllBytes();
                var response = MAPPER.writeValueAsBytes(Map.of(
                        "model", "text-embedding-3-small",
                        "data", List.of(Map.of("embedding", new float[] {1f}))));
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try {
            var properties = new AiProperties();
            properties.getEmbedding().setProvider(EmbeddingProvider.OPENAI);
            properties.getEmbedding().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            properties.getEmbedding().setApiKey("fixture");
            properties.getEmbedding().setDimensions(1);
            var client = new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), true);
            UUID ws = UUID.randomUUID();

            String fifteenFrames = "error IllegalStateException: failed <EMAIL> <PATH> <UUID> <NUM>\n"
                    + "at com.app.Svc.<init>\n"
                    + "at main.py:<module>\n"
                    + "at handler.js:<anonymous>\n"
                    + "at github.com/org/repo.(*Client).Do\n"
                    + "at my_crate::core::run<T>\n"
                    + "at com.app.A.m\n".repeat(10).stripTrailing();
            assertThat(client.embed(new EmbeddingInput(ws, fifteenFrames)).status()).isEqualTo("OK");
            assertThat(client.embed(new EmbeddingInput(ws, "log INFO server at <HOST> failed on disk-full")).status())
                    .isEqualTo("OK");
            assertThat(client.embed(new EmbeddingInput(ws, "error " + "a".repeat(1018))).status()).isEqualTo("OK");
            assertThat(requests.get()).isEqualTo(3);

            String sixteenFrames = "error ValueError\n" + "at com.app.A.m\n".repeat(16).stripTrailing();
            List<String> rejected = List.of(
                    "",
                    "   ",
                    "error ",
                    "log   ",
                    "at com.app.A.m",
                    "error ValueError\nnot a frame",
                    "error ValueError\n",
                    "error ValueError\r\nat com.app.A.m",
                    "error ValueError\tboom",
                    "error \u001b[31mValueError",
                    "error " + "a".repeat(1019),
                    sixteenFrames,
                    "error user@example.com",
                    "error ValueError: contact alice.smith@corp.io",
                    "error ValueError: github_pat_1234567890abcdef",
                    "error ValueError: ghp_1234567890abcdef",
                    "error ValueError: sk-proj1234567890",
                    "error ValueError: xoxb-1234567890",
                    "error ValueError: glpat-1234567890abcdef",
                    "error ValueError: AKIAIOSFODNN7EXAMPLE",
                    "error ValueError: eyJhbGciOiJIUzI1NiJ9.payload",
                    "error ValueError: Bearer secret123",
                    "error ValueError: -----BEGIN RSA PRIVATE KEY-----"
            );
            for (String bad : rejected) {
                assertThat(client.embed(new EmbeddingInput(ws, bad)).status())
                        .as("expected UNAVAILABLE for [%s]", bad)
                        .isEqualTo("UNAVAILABLE");
            }
            assertThat(requests.get()).isEqualTo(3);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void registersCiEmbeddingCircuitBreakerInSharedRegistry() {
        var registry = CircuitBreakerRegistry.ofDefaults();
        var properties = new AiProperties();
        new CiEmbeddingClient(properties, MAPPER, Duration.ofSeconds(5), false, registry);
        assertThat(registry.find("ciEmbedding")).isPresent();
    }
}
