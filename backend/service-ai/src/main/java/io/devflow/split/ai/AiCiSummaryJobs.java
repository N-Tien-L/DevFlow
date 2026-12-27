package io.devflow.split.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.devflow.split.transport.TransportBrokerAcl;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

public final class AiCiSummaryJobs {
    static final String FAILED = "ci.failure_detected";
    static final String SUMMARIZED = "ci.failure_summarized";
    static final int MAX_EXCERPT_BYTES = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_PROVIDER_OUTPUT = 8_000;
    private final JdbcSplitTransportStore transport;
    private final AiCiSummaryJobStore jobs;
    private final ExcerptReader reader;
    private final Provider provider;
    private final Clock clock;
    private final Duration providerTimeout;
    private final Semaphore providerSlot = new Semaphore(1);
    private final LogSanitizer sanitizer = new LogSanitizer(new AiProperties());

    public record Signal(UUID workspaceId, UUID pipelineId, UUID failureId, String providerRunId, int runAttempt,
                         String repo, String commitSha, UUID correlationId, UUID causeId) {
    }

    public record Excerpt(String content, Instant expiresAt) {
    }

    @FunctionalInterface
    public interface ExcerptReader {
        Optional<Excerpt> load(Signal signal) throws Exception;
    }

    public interface Provider {
        /** This identifier must stay stable across restarts and identify the same provider account. */
        String id();

        boolean billable();

        String summarize(UUID attemptKey, String excerpt) throws Exception;

        /** Read-only lookup for the original request. Empty means the result is still uncertain. */
        Optional<String> reconcile(UUID attemptKey) throws Exception;
    }

    public AiCiSummaryJobs(DataSource data, JdbcSplitTransportStore transport, ExcerptReader reader,
                           Provider provider, Clock clock, Duration providerTimeout) {
        if (providerTimeout.isNegative() || providerTimeout.isZero()
                || providerTimeout.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Invalid summary provider timeout");
        }
        this.transport = transport;
        this.jobs = new AiCiSummaryJobStore(data, transport, JSON);
        this.reader = reader;
        this.provider = provider;
        this.clock = clock;
        this.providerTimeout = providerTimeout;
    }

    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        if (!TransportBrokerAcl.isConsumeAuthorized("ai", envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            return transport.consumeInTransaction("ai", envelope, now, null);
        }
        if (!FAILED.equals(envelope.eventType())) {
            // Preserve deferred work for operator replay without letting it block the CI inbox path.
            transport.quarantine("ai", envelope, "AI_HANDLER_NOT_ENABLED", 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }
        try {
            signal(envelope);
        } catch (IllegalArgumentException invalid) {
            transport.quarantine("ai", envelope, "INVALID_CI_FAILURE_SIGNAL", 1, now);
            return ConsumerDeliveryOutcome.QUARANTINED;
        }
        return transport.consumeInTransaction("ai", envelope, now,
                (conn, current) -> jobs.enqueue(conn, signal(current), now));
    }

    public boolean runOne() throws SQLException {
        if (provider == null || providerSlot.availablePermits() == 0) return false;
        Instant now = clock.instant();
        jobs.recoverExpired(now);
        var submitted = jobs.claimReconciliation(provider.id(), now);
        if (submitted != null) {
            try {
                var known = callProvider(() -> provider.reconcile(submitted.attemptKey()));
                if (known.isPresent()) finish(submitted, known.orElseThrow(), true);
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch (SQLException failure) {
                throw failure;
            } catch (Exception unavailable) {
                // Keep the uncertain attempt pending for another read-only reconciliation.
            }
            return true;
        }
        var job = jobs.claimPending(now);
        if (job == null) return false;
        Optional<Excerpt> loaded;
        try {
            loaded = reader.load(job.signal());
        } catch (InterruptedException stop) {
            jobs.retryRead(job, clock.instant());
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception unavailable) {
            jobs.retryRead(job, clock.instant());
            return true;
        }
        var excerpt = loaded.orElse(null);
        if (excerpt == null || excerpt.content() == null || excerpt.content().isBlank()
                || excerpt.content().getBytes(StandardCharsets.UTF_8).length > MAX_EXCERPT_BYTES
                || excerpt.expiresAt() == null || !clock.instant().isBefore(excerpt.expiresAt())) {
            jobs.rejectExcerpt(job);
            return true;
        }
        String safeExcerpt = clean(excerpt.content());
        if (safeExcerpt.isBlank() || !clock.instant().isBefore(excerpt.expiresAt())) {
            jobs.rejectExcerpt(job);
            return true;
        }
        if (!jobs.startProvider(job, provider.id(), clock.instant())) return true;
        String answer;
        try {
            answer = callProvider(() -> clock.instant().isBefore(excerpt.expiresAt())
                    ? provider.summarize(job.attemptKey(), safeExcerpt) : null);
        } catch (InterruptedException stop) {
            jobs.markUncertain(job, clock.instant());
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception unknown) {
            jobs.markUncertain(job, clock.instant());
            return true;
        }
        finish(job, answer, false);
        return true;
    }

    private void finish(AiCiSummaryJobStore.Job job, String answer, boolean reconciled) throws SQLException {
        String summary = answer == null || answer.length() > MAX_PROVIDER_OUTPUT ? "" : clean(answer).strip();
        String valid = summary.isBlank() || summary.length() > 4000 ? null : summary;
        jobs.complete(job, provider.id(), provider.billable(), reconciled, valid, clock.instant());
    }

    private String clean(String text) {
        // Redact before and after removing markup so formatting cannot hide a credential.
        return sanitizer.sanitize(AiTextSanitizer.sanitize(sanitizer.sanitize(text)));
    }

    private <T> T callProvider(Callable<T> operation) throws Exception {
        var task = new FutureTask<>(() -> {
            providerSlot.acquire();
            try {
                return operation.call();
            } finally {
                providerSlot.release();
            }
        });
        Thread.startVirtualThread(task);
        try {
            return task.get(providerTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Error error) throw error;
            throw failure;
        } finally {
            task.cancel(true);
        }
    }

    private static Signal signal(SplitEventEnvelope env) {
        try {
            var payload = JSON.readTree(env.payloadJson());
            UUID pipeline = UUID.fromString(payload.path("pipelineId").asText());
            UUID failure = UUID.fromString(payload.path("failureId").asText());
            String run = payload.path("providerRunId").textValue();
            String repo = payload.path("repo").textValue();
            String commit = payload.path("commitSha").textValue();
            var attempt = payload.path("runAttempt");
            if (!pipeline.equals(env.aggregateId()) || !("ci-log:" + failure).equals(payload.path("rawLogReference").textValue())
                    || run == null || !run.matches("[1-9][0-9]{0,18}") || !attempt.isIntegralNumber()
                    || !attempt.canConvertToInt() || attempt.intValue() <= 0
                    || repo == null || !repo.matches("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}")
                    || commit == null || !commit.matches("[a-f0-9]{40}")) {
                throw new IllegalArgumentException("Invalid CI failure signal");
            }
            return new Signal(env.workspaceId(), pipeline, failure, run, attempt.intValue(),
                    repo, commit, env.correlationId(), env.eventId());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid CI failure payload");
        }
    }
}
