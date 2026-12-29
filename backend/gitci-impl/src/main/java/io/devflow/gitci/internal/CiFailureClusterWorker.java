package io.devflow.gitci.internal;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.EmbeddingInput;
import io.devflow.ai.api.EmbeddingResult;
import io.devflow.common.event.CiFailureRecordedEvent;
import io.devflow.gitci.api.CiFailureMatchMethod;
import io.devflow.gitci.internal.CiFailureClusterStore.Claim;
import io.devflow.gitci.internal.CiFailureClusterStore.Evidence;
import io.devflow.gitci.internal.CiFailureClusterStore.Vector;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
final class CiFailureClusterWorker implements CiClusterQueue {
    private static final Logger log = LoggerFactory.getLogger(CiFailureClusterWorker.class);
    private static final String METRIC = "devflow.gitci.ci.cluster.";
    private static final int SLOTS = 2;
    static final int MAX_DIMENSIONS = 1536;
    static final double MIN_NORM = 1e-12;
    private static final Pattern MODEL_KEY = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_./:@+-]{0,254}");

    private final CiFailureClusterStore store;
    private final CiClusterDatabase database;
    private final AiServiceApi ai;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final boolean retentionEnabled;
    private final Semaphore slots = new Semaphore(SLOTS);
    private final ExecutorService workers = Executors.newFixedThreadPool(SLOTS,
            Thread.ofPlatform().daemon().name("ci-failure-cluster-", 0).factory());

    CiFailureClusterWorker(CiFailureClusterStore store, CiClusterDatabase database, AiServiceApi ai,
                           MeterRegistry metrics, @Value("${devflow.gitci.clustering.enabled:true}") boolean enabled,
                           @Value("${devflow.gitci.clustering.retention-enabled:true}") boolean retentionEnabled) {
        this.store = store;
        this.database = database;
        this.ai = ai;
        this.metrics = metrics;
        this.enabled = enabled;
        this.retentionEnabled = retentionEnabled;
    }

    @Override
    public boolean enabled() {
        return enabled && database.postgres();
    }

    @EventListener
    void recorded(CiFailureRecordedEvent event) {
        wake();
    }

    @Override
    public void wake() {
        poll();
    }

    @Scheduled(initialDelayString = "${devflow.gitci.clustering.poll-ms:1000}",
               fixedDelayString = "${devflow.gitci.clustering.poll-ms:1000}")
    void poll() {
        if (!enabled()) return;
        for (int slot = 0; slot < SLOTS && slots.tryAcquire(); slot++) {
            try {
                workers.execute(() -> {
                    try {
                        runOne();
                    } catch (RuntimeException ex) {
                        metrics.counter(METRIC + "worker.errors").increment();
                        log.warn("CI clustering worker pass failed");
                    } finally {
                        slots.release();
                    }
                });
            } catch (RejectedExecutionException ex) {
                slots.release();
                return;
            }
        }
    }

    void runOne() {
        if (!enabled()) return;
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("CI clustering requires a thread without a transaction");
        }
        int exhausted = store.exhaustExpiredClaims();
        if (exhausted > 0) {
            metrics.counter(METRIC + "failed", "code", "lease_exhausted").increment(exhausted);
            log.warn("CI clustering leases exhausted count={}", exhausted);
        }
        Claim claim = store.claim();
        if (claim == null) return;
        long start = System.nanoTime();
        String previous = MDC.get("correlationId");
        MDC.put("correlationId", claim.correlationId().toString());
        try {
            metrics.timer(METRIC + "queue.age").record(Duration.between(claim.queuedAt(), Instant.now()).abs());
            process(claim);
        } catch (RuntimeException ex) {
            if (store.retry(claim)) {
                metrics.counter(METRIC + "failed", "code", "processing_exhausted").increment();
                log.warn("CI clustering retries exhausted failureId={}", claim.failureId());
            } else {
                metrics.counter(METRIC + "processing.errors").increment();
            }
        } finally {
            if (previous == null) MDC.remove("correlationId");
            else MDC.put("correlationId", previous);
            metrics.timer(METRIC + "duration").record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }

    private void process(Claim claim) {
        Evidence evidence = store.evidence(claim);
        if (evidence == null) return;
        String fallback = null;
        Vector vector = null;
        if (evidence.hash() != null) {
            if (!database.vector()) fallback = "vector_unavailable";
            else if (!evidence.readable()) fallback = "excerpt_expired";
            else {
                var signature = CiClusterSignature.extract(evidence.excerpt());
                if (signature == null || !evidence.hash().equals(signature.hash())
                        || !Integer.valueOf(signature.version()).equals(evidence.version())
                        || signature.exportSignature() == null) fallback = "signature_local_only";
                else {
                    var result = embed(claim.workspaceId(), signature.exportSignature());
                    vector = validatedVector(result);
                    if (vector == null) {
                        fallback = result != null && "TIMEOUT".equals(result.status())
                                ? "embedding_timeout" : "embedding_unavailable";
                    }
                }
            }
        }
        CiFailureClusterStore.Assignment result;
        long start = System.nanoTime();
        try {
            result = store.assign(claim, vector);
        } catch (CiFailureClusterStore.VectorUnavailable ex) {
            fallback = "vector_query_unavailable";
            result = store.assign(claim, null);
        } finally {
            metrics.timer(METRIC + "search.duration").record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
        if (result == null || result.method() == null) return;
        if (result.created()) metrics.counter(METRIC + "created").increment();
        if (fallback == null && result.method() == CiFailureMatchMethod.STACK_HASH) {
            fallback = "no_comparable_vector";
        }
        if (fallback != null) {
            metrics.counter(METRIC + "fallback", "code", fallback).increment();
            log.info("CI clustering fallback code={} failureId={}", fallback, claim.failureId());
        }
    }

    private EmbeddingResult embed(UUID workspace, String signature) {
        try {
            return ai.embed(new EmbeddingInput(workspace, signature));
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    static Vector validatedVector(EmbeddingResult result) {
        if (result == null || !"OK".equals(result.status()) || result.modelKey() == null
                || !MODEL_KEY.matcher(result.modelKey()).matches()) return null;
        float[] values = result.values();
        int dimensions = values.length;
        if (dimensions < 1 || dimensions > MAX_DIMENSIONS) return null;
        double[] raw = new double[dimensions];
        for (int i = 0; i < dimensions; i++) {
            float value = values[i];
            if (!Float.isFinite(value)) return null;
            raw[i] = value;
        }
        double[] unit = l2Normalize(raw);
        if (unit == null) return null;
        return new Vector(result.modelKey(), dimensions, unit, formatPaddedVector(unit));
    }

    static double[] l2Normalize(double[] values) {
        double normSq = 0.0;
        for (double value : values) {
            if (!Double.isFinite(value)) return null;
            normSq += value * value;
        }
        if (!Double.isFinite(normSq)) return null;
        double norm = Math.sqrt(normSq);
        if (!Double.isFinite(norm) || norm < MIN_NORM) return null;
        double[] unit = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            unit[i] = values[i] / norm;
        }
        return unit;
    }

    static String formatPaddedVector(double[] values) {
        var serialized = new StringBuilder(values.length * 14 + (MAX_DIMENSIONS - values.length) * 2 + 2).append('[');
        for (int index = 0; index < MAX_DIMENSIONS; index++) {
            if (index > 0) serialized.append(',');
            if (index < values.length) {
                float component = (float) values[index];
                if (component == 0.0f) component = 0.0f; // normalize -0.0
                serialized.append(component);
            } else {
                serialized.append('0');
            }
        }
        return serialized.append(']').toString();
    }

    static double[] parseVectorPrefix(String literal, int dimensions) {
        if (literal == null || dimensions < 1 || dimensions > MAX_DIMENSIONS
                || literal.length() < 3 || literal.charAt(0) != '[' || literal.charAt(literal.length() - 1) != ']') {
            return null;
        }
        String[] parts = literal.substring(1, literal.length() - 1).split(",", -1);
        if (parts.length != MAX_DIMENSIONS) return null;
        double[] prefix = new double[dimensions];
        try {
            for (int i = 0; i < dimensions; i++) {
                double parsed = Double.parseDouble(parts[i].trim());
                if (!Double.isFinite(parsed)) return null;
                prefix[i] = parsed;
            }
        } catch (NumberFormatException invalid) {
            return null;
        }
        return prefix;
    }

    @Scheduled(initialDelayString = "${devflow.gitci.clustering.retention-ms:60000}",
               fixedDelayString = "${devflow.gitci.clustering.retention-ms:60000}")
    void purge() {
        if (!retentionEnabled || !enabled()) return;
        try {
            store.purge();
        } catch (RuntimeException ex) {
            metrics.counter(METRIC + "retention.errors").increment();
            log.warn("CI clustering retention pass failed");
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
