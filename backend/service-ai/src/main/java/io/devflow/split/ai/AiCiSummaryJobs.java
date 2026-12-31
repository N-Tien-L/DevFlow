package io.devflow.split.ai;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class AiCiSummaryJobs {
    static final String FAILED = "ci.failure_detected";
    static final String SUMMARIZED = "ci.failure_summarized";
    static final int MAX_EXCERPT_BYTES = 16 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final int MAX_PROVIDER_OUTPUT = 8_000;
    private static final int SCOPE_CHECKS = 3;
    private static final Logger log = LoggerFactory.getLogger(AiCiSummaryJobs.class);
    private final JdbcSplitTransportStore transport;
    private final AiCiSummaryJobStore jobs;
    private final ExcerptReader reader;
    private final Provider provider;
    private final Clock clock;
    private final Duration providerTimeout;
    private final Semaphore providerSlot = new Semaphore(1);
    private final LogSanitizer sanitizer;

    public record Signal(UUID workspaceId, UUID pipelineId, UUID failureId, String providerRunId, int runAttempt,
                         String repo, String commitSha, UUID correlationId, UUID causeId) {
    }

    public record Excerpt(String content, Instant expiresAt) {
    }

    @FunctionalInterface
    public interface ExcerptReader {
        Optional<Excerpt> load(Signal signal) throws Exception;
    }

    /** The provider's final word is that there is no summary. The job ends with the monolith's fallback text. */
    static final class NoSummary extends Exception {
        NoSummary() {
            super("no summary", null, false, false);
        }
    }

    public interface Provider {
        /** This identifier must stay stable across restarts and identify the same provider account. */
        String id();

        boolean billable();

        /** Any failure but {@link NoSummary} means that the result is unknown and may have been paid for. */
        String summarize(UUID attemptKey, Signal signal, String excerpt) throws Exception;

        /** Read-only lookup for the original request. Empty means the result is still uncertain. */
        Optional<String> reconcile(UUID attemptKey) throws Exception;
    }

    public AiCiSummaryJobs(DataSource data, JdbcSplitTransportStore transport, ExcerptReader reader,
                           Provider provider, Clock clock, Duration providerTimeout) {
        this(data, transport, reader, provider, clock, providerTimeout, new LogSanitizer(new AiProperties()));
    }

    public AiCiSummaryJobs(DataSource data, JdbcSplitTransportStore transport, ExcerptReader reader,
                           Provider provider, Clock clock, Duration providerTimeout, LogSanitizer sanitizer) {
        if (providerTimeout.isNegative() || providerTimeout.isZero()
                || providerTimeout.compareTo(Duration.ofSeconds(60)) > 0) {
            throw new IllegalArgumentException("Invalid summary provider timeout");
        }
        this.transport = transport;
        this.jobs = new AiCiSummaryJobStore(data, transport, JSON);
        this.reader = reader;
        this.provider = provider;
        this.clock = clock;
        this.providerTimeout = providerTimeout;
        this.sanitizer = sanitizer;
    }

    public ConsumerDeliveryOutcome consume(SplitEventEnvelope envelope, Instant now) throws SQLException {
        if (!TransportBrokerAcl.isConsumeAuthorized("ai", envelope)
                || envelope.schemaVersion() != SplitEventEnvelope.CURRENT_SCHEMA_VERSION
                || envelope.containsForbiddenPayloadContent()) {
            return transport.consumeInTransaction("ai", envelope, now, null);
        }
        if (AiTaskEvents.handles(envelope.eventType())) {
            try {
                AiTaskEvents.check(envelope);
            } catch (IllegalArgumentException invalid) {
                transport.quarantine("ai", envelope, "INVALID_TASK_EVENT", 1, now);
                return ConsumerDeliveryOutcome.QUARANTINED;
            }
            return transport.consumeInTransaction("ai", envelope, now, AiTaskEvents::apply);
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

    /** Jobs that wait for an operator, because nobody knows whether the provider was paid. */
    public int uncertain() {
        return jobs.countUncertain();
    }

    public boolean runOne() throws SQLException {
        if (provider == null || providerSlot.availablePermits() == 0) return false;
        Instant now = clock.instant();
        jobs.recoverExpired(now);
        var submitted = jobs.claimReconciliation(provider.id(), now);
        if (submitted != null) {
            try {
                var known = callProvider(() -> provider.reconcile(submitted.attemptKey()));
                if (known.isPresent()) finish(submitted, known.orElseThrow(), provider.billable(), true);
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
        String safeExcerpt = readable(excerpt);
        if (safeExcerpt == null) {
            jobs.rejectExcerpt(job);
            return true;
        }
        // The lease outlives the call and the scope check after it, so no other container takes the job over.
        if (!jobs.startProvider(job, provider.id(), clock.instant(), providerTimeout.plusSeconds(30))) return true;
        String answer;
        boolean billable = provider.billable();
        try {
            answer = callProvider(() -> clock.instant().isBefore(excerpt.expiresAt())
                    ? provider.summarize(job.attemptKey(), job.signal(), safeExcerpt) : null);
        } catch (InterruptedException stop) {
            uncertain(job);
            Thread.currentThread().interrupt();
            return true;
        } catch (Exception failure) {
            if (!(failure.getCause() instanceof NoSummary)) {
                uncertain(job);
                return true;
            }
            answer = CiFailureSummarizerService.FALLBACK_SUMMARY;
            billable = false;
        }
        finish(job, answer, billable, false);
        return true;
    }

    private void uncertain(AiCiSummaryJobStore.Job job) {
        log.warn("The result of a CI summary is unknown and is not requested again pipeline={} attempt={}",
                job.signal().pipelineId(), job.attemptKey());
        jobs.markUncertain(job, clock.instant());
    }

    private void finish(AiCiSummaryJobStore.Job job, String answer, boolean billable, boolean reconciled)
            throws SQLException {
        boolean released;
        try {
            released = stillReleased(job.signal());
        } catch (InterruptedException stop) {
            uncertain(job);
            Thread.currentThread().interrupt();
            return;
        } catch (Exception unavailable) {
            uncertain(job);
            return;
        }
        if (!released) {
            jobs.withdraw(job, reconciled);
            return;
        }
        jobs.complete(job, provider.id(), billable, reconciled, valid(answer), clock.instant());
    }

    /**
     * Asks the provider once more about a run that ended with the fallback text. Every check of the first call holds
     * again. Leaves the text as it is when the excerpt is gone or there is still no answer.
     */
    public void refresh(UUID workspace, UUID pipeline) throws Exception {
        if (provider == null || !provider.billable()) return;
        var signal = jobs.withFallback(workspace, pipeline);
        if (signal == null) return;
        var excerpt = reader.load(signal).orElse(null);
        String safeExcerpt = readable(excerpt);
        if (safeExcerpt == null) return;
        String summary = valid(callProvider(() -> clock.instant().isBefore(excerpt.expiresAt())
                ? provider.summarize(UUID.randomUUID(), signal, safeExcerpt) : null));
        if (summary != null && stillReleased(signal)) jobs.replaceFallback(signal, summary, clock.instant());
    }

    /** The cleaned text, or null when it may not be used. */
    private String readable(Excerpt excerpt) {
        if (excerpt == null || excerpt.content() == null || excerpt.content().isBlank()
                || excerpt.content().getBytes(StandardCharsets.UTF_8).length > MAX_EXCERPT_BYTES
                || excerpt.expiresAt() == null || !clock.instant().isBefore(excerpt.expiresAt())) {
            return null;
        }
        String safe = cleanExcerpt(excerpt.content());
        return safe.isBlank() || !clock.instant().isBefore(excerpt.expiresAt()) ? null : safe;
    }

    private String valid(String answer) {
        String summary = answer == null || answer.length() > MAX_PROVIDER_OUTPUT ? "" : clean(answer).strip();
        return summary.isBlank() || summary.length() > 4000 ? null : summary;
    }

    /** GitCI stops releasing the excerpt when the repository is disconnected, also during the provider call. */
    private boolean stillReleased(Signal signal) throws Exception {
        for (int check = 1; ; check++) {
            try {
                return reader.load(signal).isPresent();
            } catch (InterruptedException stop) {
                throw stop;
            } catch (Exception unavailable) {
                if (check == SCOPE_CHECKS) throw unavailable;
                Thread.sleep(500);
            }
        }
    }

    /** Keeps text such as {@code List<String>}, unless the markup or invisible characters hide a credential. */
    private String cleanExcerpt(String text) {
        String redacted = sanitizer.sanitize(text);
        String bare = AiTextSanitizer.sanitize(redacted);
        return sanitizer.sanitize(bare).equals(bare) ? redacted : sanitizer.sanitize(bare);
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
