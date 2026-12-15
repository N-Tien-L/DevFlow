package io.devflow.ai.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.api.EmbeddingResult;
import io.devflow.ai.internal.config.AiProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Dedicated to GitCI's allow-listed exception classes, codes and library frames. */
@Component
final class CiEmbeddingClient {
    private static final String MODEL = "text-embedding-3-small";
    private static final int DIMENSIONS = 1536;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final Pattern SYMBOL = Pattern.compile("(?:error|at) [A-Za-z_$][A-Za-z0-9_.$]{0,159}");
    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Semaphore permits = new Semaphore(4);
    private final CircuitBreaker breaker = CircuitBreaker.of("ciEmbedding", CircuitBreakerConfig.custom()
            .slidingWindowSize(20).minimumNumberOfCalls(10).failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30)).build());
    private final Map<UUID, Integer> calls = new HashMap<>();
    private long window;

    private final Duration deadline;
    private final boolean allowLoopbackHttp;

    @org.springframework.beans.factory.annotation.Autowired
    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper) {
        this(properties, mapper, Duration.ofSeconds(5), false);
    }

    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper, Duration deadline, boolean allowLoopbackHttp) {
        this.deadline = deadline;
        this.allowLoopbackHttp = allowLoopbackHttp;
        this.properties = properties;
        this.mapper = mapper;
    }

    EmbeddingResult embed(EmbeddingInput input) {
        if (properties.getProvider() != AiProperties.Provider.OPENAI || input == null
                || input.workspaceId() == null || !valid(input.signature())) return EmbeddingResult.unavailable();
        var endpoint = properties.getOpenai();
        String key = endpoint.getApiKey();
        if (key == null || key.isBlank() || !permits.tryAcquire()) return EmbeddingResult.unavailable();
        try {
            URI base = URI.create(endpoint.getBaseUrl());
            if (!trusted(base)) return EmbeddingResult.unavailable();
            String prefix = base.toASCIIString();
            URI embeddings = URI.create(prefix + (prefix.endsWith("/") ? "" : "/") + "v1/embeddings");
            var request = HttpRequest.newBuilder(embeddings)
                    .timeout(deadline)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(
                            Map.of("model", MODEL, "input", input.signature(), "dimensions", DIMENSIONS))))
                    .build();
            if (!allow(input.workspaceId())) return EmbeddingResult.unavailable();
            return breaker.executeCallable(() -> fetch(request, input.workspaceId()));
        } catch (HttpTimeoutException timeout) {
            return new EmbeddingResult("TIMEOUT", null, null);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception unavailable) {
            // No exception text: provider diagnostics can include the body or credentials.
        } finally {
            permits.release();
        }
        return EmbeddingResult.unavailable();
    }

    private boolean trusted(URI base) {
        if (base.getHost() == null || base.getUserInfo() != null || base.getQuery() != null
                || base.getFragment() != null) return false;
        return "https".equalsIgnoreCase(base.getScheme())
                || (allowLoopbackHttp && "http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost()));
    }

    private static boolean valid(String input) {
        if (input == null || input.isBlank() || input.length() > 1024) return false;
        String[] lines = input.split("\n", -1);
        int frames = 0;
        for (int i = 0; i < lines.length; i++) {
            if (!SYMBOL.matcher(lines[i]).matches()) return false;
            if (lines[i].startsWith("at ")) frames++;
            else if (i != 0) return false;
        }
        return frames <= 5;
    }

    private synchronized boolean allow(UUID workspace) {
        long minute = System.currentTimeMillis() / 60_000;
        if (minute != window) {
            window = minute;
            calls.clear();
        }
        if (calls.size() >= 4096 && !calls.containsKey(workspace)) return false;
        return calls.merge(workspace, 1, Integer::sum) <= 60;
    }

    private HttpResponse<byte[]> exchange(HttpRequest request) throws IOException, InterruptedException {
        // Include body consumption in the deadline even when the server sends headers immediately.
        var future = client.sendAsync(request, ignored -> new BoundedBody());
        try {
            return future.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException failure) {
            throw new HttpTimeoutException("Embedding deadline reached");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof HttpTimeoutException timeout) throw timeout;
            if (failure.getCause() instanceof OversizedResponse oversized) throw oversized;
            throw new IOException("Embedding request failed");
        } finally {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> body = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private int remaining = MAX_RESPONSE_BYTES;

        @Override public CompletionStage<byte[]> getBody() { return body.getBody(); }
        @Override public void onSubscribe(Flow.Subscription value) {
            subscription = value;
            body.onSubscribe(value);
        }
        @Override public void onNext(List<ByteBuffer> chunks) {
            for (var chunk : chunks) {
                if (chunk.remaining() > remaining) {
                    subscription.cancel();
                    body.onError(new OversizedResponse());
                    return;
                }
                remaining -= chunk.remaining();
            }
            body.onNext(chunks);
        }
        @Override public void onError(Throwable failure) { body.onError(failure); }
        @Override public void onComplete() { body.onComplete(); }
    }

    private static final class OversizedResponse extends IOException {
        OversizedResponse() {
            super("Oversized embedding response");
        }
    }

    private EmbeddingResult fetch(HttpRequest request, UUID workspace) throws IOException, InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (attempt > 0) Thread.sleep(ThreadLocalRandom.current().nextLong(150, 350));
            HttpResponse<byte[]> response;
            try {
                response = exchange(request);
            } catch (OversizedResponse invalidResponse) {
                throw invalidResponse;
            } catch (IOException transientFailure) {
                if (attempt == 0 && allow(workspace)) continue;
                throw transientFailure;
            }
            int status = response.statusCode();
            if ((status == 408 || status == 429 || status >= 500) && attempt == 0 && allow(workspace)) continue;
            if (status == 408 || status == 504) {
                throw new HttpTimeoutException("Embedding upstream timeout");
            }
            if (status != 200) throw new IOException("Embedding unavailable");
            var body = mapper.readTree(response.body());
            var data = body.path("data");
            var vector = data.path(0).path("embedding");
            if (!MODEL.equals(body.path("model").asText()) || data.size() != 1 || !vector.isArray()
                    || vector.size() != DIMENSIONS) throw new IOException("Invalid embedding");
            float[] values = new float[DIMENSIONS];
            boolean nonzero = false;
            for (int i = 0; i < DIMENSIONS; i++) {
                var element = vector.get(i);
                values[i] = element.floatValue();
                if (!element.isNumber() || !Float.isFinite(values[i])) throw new IOException("Invalid component");
                nonzero |= values[i] != 0;
            }
            if (!nonzero) throw new IOException("Empty embedding");
            return new EmbeddingResult("OK", "openai:" + MODEL + ":v1:" + DIMENSIONS, values);
        }
        throw new IOException("Embedding unavailable");
    }
}
