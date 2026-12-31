package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodySubscriber;
import java.net.http.HttpResponse.BodySubscribers;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

final class GitHubAppTransport implements AutoCloseable {
    private static final int MAX_BODY = 1024 * 1024;
    private static final Pattern NEXT = Pattern.compile(";\\s*rel\\s*=\\s*\"?next(?:\"|[,;\\s]|$)");
    private final HttpClient client;
    private final ObjectMapper json;

    GitHubAppTransport(ObjectMapper json) {
        this(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build(), json);
    }

    GitHubAppTransport(HttpClient client, ObjectMapper json) {
        this.client = client;
        this.json = json;
    }

    Reply exchange(String path, String credential, String body, Duration timeout) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("https://api.github.com" + path))
                .timeout(timeout)
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Authorization", "Bearer " + credential);
        if (body != null) {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        var exchange = client.sendAsync(request.build(), info -> new LimitedBody());
        try {
            var response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            int status = response.statusCode();
            if (status / 100 != 2) {
                Failure failure = switch (status) {
                    case 401 -> Failure.UNAUTHORIZED;
                    case 429 -> Failure.QUOTA;
                    case 403 -> response.headers().firstValue("Retry-After").isPresent()
                            || response.headers().firstValue("X-RateLimit-Remaining").filter("0"::equals).isPresent()
                            || isSecondaryRateLimit(response.body())
                            ? Failure.QUOTA : Failure.REJECTED;
                    case 408, 500, 502, 503, 504 -> Failure.TRANSIENT;
                    default -> Failure.REJECTED;
                };
                if (failure == Failure.QUOTA) {
                    throw new ProviderFailure(failure, quotaRetryAt(response.headers(), Instant.now()));
                }
                throw new ProviderFailure(failure);
            }
            JsonNode payload = json.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(response.body());
            if (payload == null || payload.isMissingNode()) {
                throw new ProviderFailure(Failure.INVALID);
            }
            boolean hasNext = response.headers().allValues("Link").stream()
                    .anyMatch(link -> NEXT.matcher(link).find());
            return new Reply(payload, hasNext);
        } catch (TimeoutException ex) {
            exchange.cancel(true);
            throw new ProviderFailure(Failure.TRANSIENT);
        } catch (InterruptedException ex) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderFailure(Failure.INTERRUPTED);
        } catch (ExecutionException ex) {
            for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof ProviderFailure failure) {
                    throw failure;
                }
            }
            throw new ProviderFailure(Failure.TRANSIENT);
        } catch (IOException ex) {
            throw new ProviderFailure(Failure.INVALID);
        }
    }

    private boolean isSecondaryRateLimit(byte[] body) {
        try {
            JsonNode payload = json.readTree(body);
            return payload != null && payload.path("message").asText("")
                    .toLowerCase(Locale.ROOT).contains("secondary rate limit");
        } catch (IOException ex) {
            return false;
        }
    }

    private static Instant quotaRetryAt(HttpHeaders headers, Instant now) {
        Instant retry = headers.firstValue("Retry-After")
                .map(value -> parseRetryAfter(value, now)).orElse(null);
        if (headers.firstValue("X-RateLimit-Remaining").filter("0"::equals).isPresent()) {
            Instant reset = headers.firstValue("X-RateLimit-Reset").map(value -> {
                try {
                    return Instant.ofEpochSecond(Long.parseLong(value));
                } catch (DateTimeException | NumberFormatException ex) {
                    return null;
                }
            }).filter(value -> value.isAfter(now)).orElse(null);
            if (reset != null && (retry == null || reset.isAfter(retry))) {
                retry = reset;
            }
        }
        return retry != null ? retry : now.plusSeconds(60);
    }

    private static Instant parseRetryAfter(String value, Instant now) {
        try {
            return now.plusSeconds(Math.max(1, Long.parseLong(value)));
        } catch (NumberFormatException ex) {
            try {
                Instant date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                return date.isAfter(now) ? date : null;
            } catch (DateTimeException invalidDate) {
                return null;
            }
        } catch (DateTimeException | ArithmeticException ex) {
            return null;
        }
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    record Reply(JsonNode payload, boolean hasNext) {}

    @FunctionalInterface
    interface Exchange {
        Reply exchange(String path, String credential, String body, Duration timeout) throws IOException;
    }

    enum Failure { TRANSIENT, UNAUTHORIZED, REJECTED, QUOTA, COOLDOWN, INVALID, CIRCUIT_OPEN, BUDGET, INTERRUPTED, BUSY, BINDING_CHANGED }

    static final class ProviderFailure extends RuntimeException {
        private final Failure category;
        private final Instant retryAt;

        ProviderFailure(Failure category) {
            this(category, null);
        }

        ProviderFailure(Failure category, Instant retryAt) {
            super(category.name());
            this.category = category;
            this.retryAt = retryAt;
        }

        Failure category() { return category; }
        Instant retryAt() { return retryAt; }
    }

    static final class LimitedBody implements BodySubscriber<byte[]> {
        private final BodySubscriber<byte[]> delegate = BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;

        @Override
        public CompletionStage<byte[]> getBody() { return delegate.getBody(); }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                bytes += buffer.remaining();
                if (bytes > MAX_BODY) {
                    subscription.cancel();
                    delegate.onError(new ProviderFailure(Failure.INVALID));
                    return;
                }
            }
            delegate.onNext(buffers);
        }

        @Override
        public void onError(Throwable throwable) { delegate.onError(throwable); }

        @Override
        public void onComplete() { delegate.onComplete(); }
    }
}
