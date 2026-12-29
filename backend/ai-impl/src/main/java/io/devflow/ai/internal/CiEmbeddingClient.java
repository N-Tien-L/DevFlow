package io.devflow.ai.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.api.EmbeddingResult;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.config.AiProperties.Embedding.EmbeddingProvider;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Dedicated client for GitCI's sanitized, bounded failure clustering signatures.
 * Configured exclusively via {@code devflow.ai.embedding.*} so embeddings operate independently of
 * {@code devflow.ai.provider}.
 */
@Component
final class CiEmbeddingClient {
    static final String RESILIENCE_NAME = "ciEmbedding";
    private static final int MAX_DIMENSIONS = 1536;
    private static final int MAX_SIGNATURE_CHARS = 1024;
    private static final int MAX_FRAMES = 15;
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final double MIN_NORM = 1e-12;
    private static final Duration DEFAULT_DEADLINE = Duration.ofSeconds(5);
    private static final Pattern MODEL_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_./:@+-]{0,254}");
    private static final Pattern AT_FRAME = Pattern.compile("at [A-Za-z0-9_.$:<>/~*()+@,\\\\\\[\\]-]{1,300}");
    private static final Pattern RAW_EMAIL = Pattern.compile(
            "(?i)\\b[a-z0-9._%+-]{1,64}@[a-z0-9.-]{1,253}\\.[a-z]{2,24}\\b");
    private static final Pattern SECRET_TOKEN = Pattern.compile(
            "(?i)(?:github_pat_|(?<![A-Za-z0-9])gh[pousr]_|(?<![A-Za-z0-9])sk-[A-Za-z0-9_-]"
                    + "|(?<![A-Za-z0-9])xox[bpars]-|(?<![A-Za-z0-9])glpat-|(?<![A-Za-z0-9])AKIA"
                    + "|\\bBearer\\s|PRIVATE\\s+KEY)|(?<![A-Za-z0-9])eyJ[A-Za-z0-9_-]");

    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final Semaphore permits = new Semaphore(4);
    private final CircuitBreaker breaker;
    private final Map<UUID, Integer> calls = new HashMap<>();
    private long window;

    private final Duration deadline;
    private final boolean allowLoopbackHttp;

    @Autowired
    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper,
            ObjectProvider<CircuitBreakerRegistry> circuitBreakerRegistry) {
        this(properties, mapper, resolveDeadline(properties), false,
                circuitBreakerRegistry.getIfAvailable(CircuitBreakerRegistry::ofDefaults));
    }

    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper) {
        this(properties, mapper, resolveDeadline(properties), false, CircuitBreakerRegistry.ofDefaults());
    }

    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper, Duration deadline, boolean allowLoopbackHttp) {
        this(properties, mapper, deadline, allowLoopbackHttp, CircuitBreakerRegistry.ofDefaults());
    }

    CiEmbeddingClient(AiProperties properties, ObjectMapper mapper, Duration deadline, boolean allowLoopbackHttp,
            CircuitBreakerRegistry registry) {
        this.properties = properties;
        this.mapper = mapper;
        this.deadline = deadline == null || deadline.isZero() || deadline.isNegative() ? DEFAULT_DEADLINE : deadline;
        this.allowLoopbackHttp = allowLoopbackHttp;
        CircuitBreakerRegistry target = registry != null ? registry : CircuitBreakerRegistry.ofDefaults();
        // Register in the shared registry so resilience4j_circuitbreaker_* metrics are exported on startup.
        this.breaker = target.circuitBreaker(RESILIENCE_NAME, circuitBreakerConfig());
    }

    private static Duration resolveDeadline(AiProperties properties) {
        if (properties == null || properties.getEmbedding() == null) return DEFAULT_DEADLINE;
        Duration configured = properties.getEmbedding().getTimeout();
        return configured == null || configured.isZero() || configured.isNegative() ? DEFAULT_DEADLINE : configured;
    }

    private static CircuitBreakerConfig circuitBreakerConfig() {
        return CircuitBreakerConfig.custom()
                .slidingWindowSize(20)
                .minimumNumberOfCalls(10)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build();
    }

    EmbeddingResult embed(EmbeddingInput input) {
        var embedding = properties.getEmbedding();
        if (embedding == null || embedding.getProvider() == null
                || embedding.getProvider() == EmbeddingProvider.NONE
                || input == null || input.workspaceId() == null || !valid(input.signature())) {
            return EmbeddingResult.unavailable();
        }
        String rawKey = embedding.getApiKey();
        String rawModel = embedding.getModel();
        String rawBaseUrl = embedding.getBaseUrl();
        int dimensions = embedding.getDimensions();
        boolean sendDimensions = embedding.isSendDimensions();
        if (rawKey == null || rawKey.isBlank() || rawModel == null || rawModel.isBlank()
                || rawBaseUrl == null || rawBaseUrl.isBlank()
                || dimensions < 1 || dimensions > MAX_DIMENSIONS) {
            return EmbeddingResult.unavailable();
        }
        String key = rawKey.trim();
        String model = rawModel.trim();
        String modelKey = embedding.getProvider().name().toLowerCase(Locale.ROOT) + ":" + model + ":v2:" + dimensions;
        if (!MODEL_KEY.matcher(modelKey).matches()) return EmbeddingResult.unavailable();
        URI embeddings = resolveEndpoint(rawBaseUrl);
        if (embeddings == null || !permits.tryAcquire()) return EmbeddingResult.unavailable();
        try {
            Map<String, Object> payload = new LinkedHashMap<>(3);
            payload.put("model", model);
            payload.put("input", input.signature());
            if (sendDimensions) {
                payload.put("dimensions", dimensions);
            }
            var request = HttpRequest.newBuilder(embeddings)
                    .timeout(deadline)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(payload)))
                    .build();
            if (!allow(input.workspaceId())) return EmbeddingResult.unavailable();
            return breaker.executeCallable(() -> fetch(request, input.workspaceId(), model, dimensions, modelKey));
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

    private URI resolveEndpoint(String rawBaseUrl) {
        String trimmed = stripTrailingSlashes(rawBaseUrl.trim());
        if (trimmed.isEmpty()) return null;
        final URI base;
        try {
            base = URI.create(trimmed);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        if (!trusted(base)) return null;
        String ascii = stripTrailingSlashes(base.toASCIIString());
        String rawPath = base.getRawPath() == null ? "" : base.getRawPath();
        if (hasUnsafePath(rawPath)) return null;
        String path = stripTrailingSlashes(rawPath);
        String target;
        if (path.endsWith("/embeddings")) {
            target = ascii;
        } else if (path.endsWith("/v1") || path.endsWith("/v1beta/openai") || path.endsWith("/openai")) {
            target = ascii + "/embeddings";
        } else {
            target = ascii + "/v1/embeddings";
        }
        try {
            return URI.create(target);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static boolean hasUnsafePath(String rawPath) {
        if (rawPath.isEmpty()) return false;
        String lower = rawPath.toLowerCase(Locale.ROOT);
        if (lower.contains("..") || lower.contains("%2e") || lower.contains("%2f")
                || lower.contains("%5c") || lower.indexOf('\\') >= 0) {
            return true;
        }
        for (String segment : rawPath.split("/", -1)) {
            if (".".equals(segment)) return true;
        }
        return false;
    }

    private static String stripTrailingSlashes(String value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '/') {
            end--;
        }
        return value.substring(0, end);
    }

    private boolean trusted(URI base) {
        if (base.getHost() == null || base.getUserInfo() != null || base.getRawUserInfo() != null
                || base.getQuery() != null || base.getRawQuery() != null
                || base.getFragment() != null || base.getRawFragment() != null) return false;
        return "https".equalsIgnoreCase(base.getScheme())
                || (allowLoopbackHttp && "http".equals(base.getScheme()) && "127.0.0.1".equals(base.getHost()));
    }

    static boolean valid(String input) {
        if (input == null || input.isBlank() || input.length() > MAX_SIGNATURE_CHARS) return false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c != '\n' && (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
                return false;
            }
        }
        if (RAW_EMAIL.matcher(input).find() || SECRET_TOKEN.matcher(input).find()) return false;
        String[] lines = input.split("\n", -1);
        String header = lines[0];
        if (header.startsWith("error ")) {
            if (header.substring(6).isBlank()) return false;
        } else if (header.startsWith("log ")) {
            if (header.substring(4).isBlank()) return false;
        } else {
            return false;
        }
        int frames = lines.length - 1;
        if (frames > MAX_FRAMES) return false;
        for (int i = 1; i < lines.length; i++) {
            if (!AT_FRAME.matcher(lines[i]).matches()) return false;
        }
        return true;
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
            return future.get(Math.max(1L, deadline.toMillis()), TimeUnit.MILLISECONDS);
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

    private EmbeddingResult fetch(HttpRequest request, UUID workspace, String model, int dimensions, String modelKey)
            throws IOException, InterruptedException {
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
            if (!body.path("model").isTextual() || !model.equals(body.path("model").asText())
                    || !data.isArray() || data.size() != 1 || !vector.isArray()
                    || vector.size() != dimensions) {
                throw new IOException("Invalid embedding");
            }
            float[] values = new float[dimensions];
            double normSq = 0.0;
            for (int i = 0; i < dimensions; i++) {
                var element = vector.get(i);
                values[i] = element.floatValue();
                if (!element.isNumber() || !Float.isFinite(values[i])) throw new IOException("Invalid component");
                normSq += (double) values[i] * values[i];
            }
            if (!Double.isFinite(normSq) || Math.sqrt(normSq) < MIN_NORM) throw new IOException("Empty embedding");
            return new EmbeddingResult("OK", modelKey, values);
        }
        throw new IOException("Embedding unavailable");
    }
}
