package io.devflow.split;

import static io.devflow.split.SplitRuntimeEndpoints.hmac;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.slf4j.LoggerFactory;

/**
 * The private call with which Auth lets another service erase what it holds of a deleted workspace or account. It
 * shares the port of {@link ScopedReads} and signs the owner, the caller, the time and the subject, under its own
 * prefix, so that the signature of a read can never erase anything. A call may be repeated any number of times.
 */
final class ErasureCalls {
    private static final String PATH = "/erase/";
    private static final String CALLER = "auth";
    private static final String UUID_ARGUMENT = "[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}";

    enum Subject {
        WORKSPACE, USER;

        String path() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    enum Answer {
        /** The service holds nothing of the subject any more. */
        ERASED,
        /** All rows are gone, but something outside the database, such as a file, still has to follow. */
        PENDING
    }

    @FunctionalInterface
    interface Eraser {
        Answer erase(UUID subject) throws Exception;
    }

    private final byte[] key;
    private final Function<String, String> origin;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();

    ErasureCalls(byte[] key, Function<String, String> origin) {
        this.key = Objects.requireNonNull(key);
        this.origin = origin;
    }

    /** Throws {@link IllegalStateException} unless the service answers with its own signature. */
    Answer erase(String owner, Subject subject, UUID id, Duration timeout) {
        String path = PATH + CALLER + "/" + Instant.now().getEpochSecond() + "/" + subject.path() + "/" + id;
        String signature = sign(key, owner, path);
        var request = HttpRequest.newBuilder(URI.create(origin.apply(owner) + path)).timeout(timeout)
                .header("X-Erase", signature).POST(HttpRequest.BodyPublishers.noBody()).build();
        var exchange = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        int status = 0;
        try {
            var response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            status = response.statusCode();
            if (status == 200 && ScopedReads.matches(hmac(key, signature + response.body()),
                    response.headers().firstValue("X-Result").orElse(""))) {
                return Answer.valueOf(response.body());
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException unreachable) {
            // The caller tries again. The service may have erased everything by then.
        } finally {
            exchange.cancel(true);
        }
        throw new IllegalStateException("Erasure not confirmed, status " + status);
    }

    private static String sign(byte[] key, String owner, String path) {
        return hmac(key, "erase:" + owner + path);
    }

    /** For a service that has no private reads of its own. */
    static AutoCloseable serve(String owner, ScopedReads reads, Map<Subject, Eraser> erasers) {
        return ScopedReads.serve(owner, path -> {
            throw new IllegalArgumentException();
        }, server -> register(server, owner, SplitRuntimeEndpoints.loadInternalHmacKey(), reads, erasers));
    }

    /**
     * @param reads asks Auth whether the subject still exists. A subject that Auth still has is never erased, whatever
     *              the signature says, and neither is one that Auth cannot tell about.
     */
    static void register(HttpServer server, String owner, byte[] key, ScopedReads reads, Map<Subject, Eraser> erasers) {
        server.createContext(PATH, exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getRawPath();
                String[] p = path.split("/", -1);
                String signature = sign(key, owner, path);
                if (!"POST".equals(exchange.getRequestMethod()) || p.length != 6 || !CALLER.equals(p[2])
                        || !ScopedReads.matches(signature, exchange.getRequestHeaders().getFirst("X-Erase"))
                        || !p[3].matches("[0-9]{10}")
                        || Math.abs(Instant.now().getEpochSecond() - Long.parseLong(p[3])) > 10) {
                    ScopedReads.writeProblem(exchange, 403, "Forbidden");
                    return;
                }
                var subject = erasers.keySet().stream().filter(known -> known.path().equals(p[4])).findFirst();
                if (subject.isEmpty() || !p[5].matches(UUID_ARGUMENT) || exchange.getRequestURI().getRawQuery() != null) {
                    ScopedReads.writeProblem(exchange, 400, "Bad Request");
                    return;
                }
                try {
                    UUID id = UUID.fromString(p[5]);
                    if (!"false".equals(reads.get("auth", subject.get().path() + "/" + id))) {
                        LoggerFactory.getLogger(ErasureCalls.class).error("Refused to erase a {} that Auth still has",
                                subject.get().path());
                        ScopedReads.writeProblem(exchange, 409, "Conflict");
                        return;
                    }
                    String result = erasers.get(subject.get()).erase(id).name();
                    byte[] body = result.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("X-Result", hmac(key, signature + result));
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } catch (Exception failed) {
                    if (failed instanceof InterruptedException) Thread.currentThread().interrupt();
                    LoggerFactory.getLogger(ErasureCalls.class).warn("Erasure of a {} failed: {}", subject.get().path(),
                            reason(failed));
                    ScopedReads.writeProblem(exchange, 503, "Service Unavailable");
                }
            }
        });
    }

    /** The kind of a failure and the SQLState below it. Never the message: that of PostgreSQL quotes values. */
    static String reason(Throwable failure) {
        String kind = failure.getClass().getSimpleName();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) return kind + " (SQLState " + sql.getSQLState() + ")";
        }
        return kind;
    }
}
