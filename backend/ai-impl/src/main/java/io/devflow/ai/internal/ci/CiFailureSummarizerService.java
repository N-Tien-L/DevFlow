package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.common.event.CiFailureDetectedEvent;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * Core service for summarizing CI pipeline failure logs using the LLM (T-031, T-080).
 *
 * <p>Enforces:
 * <ul>
 *   <li>Secret redaction and diversity-aware multi-failure reduction dynamically budgeted against
 *       {@code devflow.ai.chat.max-prompt-chars}</li>
 *   <li>Short-circuiting null/blank logs to {@link #FALLBACK_SUMMARY} with zero model calls</li>
 *   <li>Validation of 3 non-empty bullet points excluding markers, with up to
 *       {@code devflow.ai.ci-summary.max-output-attempts} total attempts (passing exact validator
 *       feedback on repair retries; never retrying prompt-rejected or provider errors)</li>
 *   <li>Idempotency for persisted {@link CiSummarySource#LLM} rows while allowing
 *       {@link CiSummarySource#FALLBACK} rows to be retried and upgraded in place to {@code LLM}</li>
 *   <li>All outbound log-fetch and LLM calls strictly outside any database transaction</li>
 * </ul>
 */
@Service
public class CiFailureSummarizerService {

    public static final String FALLBACK_SUMMARY = """
            - CI pipeline failed. Automated summary unavailable.
            - Please review the raw log for details.
            - Contact the DevOps team if the issue persists.
            """.strip();

    private static final Logger log = LoggerFactory.getLogger(CiFailureSummarizerService.class);

    private final CiSummaryRepository repository;
    private final CiSummaryWriter writer;
    private final CiSummaryGenerator generator;
    private final CiLogFetcher logFetcher;
    private final AiMetrics metrics;

    public CiFailureSummarizerService(
            CiSummaryRepository repository,
            CiSummaryWriter writer,
            AiChatGateway chatGateway,
            LogSanitizer sanitizer,
            CiLogFetcher logFetcher,
            CiSummaryValidator validator,
            AiProperties properties,
            AiMetrics metrics) {
        this.repository = repository;
        this.writer = writer;
        this.generator = new CiSummaryGenerator(chatGateway, sanitizer, validator, properties);
        this.logFetcher = logFetcher;
        this.metrics = metrics;
    }

    /**
     * Outcome of a summarization request, distinguishing newly persisted summaries (or in-place
     * {@code FALLBACK -> LLM} upgrades) from cached duplicates so event listeners publish
     * {@code ci.failure_summarized} only when a new or upgraded summary is stored.
     */
    public record CiSummaryResult(String summaryMarkdown, boolean newlyCreated) {
    }

    /**
     * Summarizes a CI pipeline failure log. Idempotent once an {@link CiSummarySource#LLM} summary
     * exists for {@code pipelineId}.
     */
    public String summarize(String pipelineId, String rawLogReference, String repo, String commitSha) {
        return summarizeForEvent(pipelineId, null, null, null, rawLogReference, repo, commitSha).summaryMarkdown();
    }

    /**
     * Summarizes a CI pipeline failure log and reports whether a summary row was newly created or
     * upgraded from {@code FALLBACK} to {@code LLM}.
     */
    public CiSummaryResult summarizeForEvent(String pipelineId, UUID workspaceId, String providerRunId,
            Integer runAttempt, String rawLogReference, String repo, String commitSha) {
        return summarizeWith(pipelineId, workspaceId, providerRunId, runAttempt, repo, commitSha,
                () -> logFetcher.fetch(rawLogReference));
    }

    /**
     * Summarizes a detected CI failure, reading a stored log through the Git &amp; CI module with the
     * detection as provenance.
     */
    public CiSummaryResult summarizeForEvent(CiFailureDetectedEvent detection) {
        String providerRunId = detection.providerRunId();
        return summarizeWith(detection.pipelineId(), detection.workspaceId(), providerRunId,
                providerRunId == null ? null : detection.runAttempt(), detection.repo(), detection.commitSha(),
                () -> logFetcher.fetch(detection));
    }

    private CiSummaryResult summarizeWith(String pipelineId, UUID workspaceId, String providerRunId,
            Integer runAttempt, String repo, String commitSha, Supplier<String> rawLogSource) {
        if (!StringUtils.hasText(pipelineId)) {
            throw new IllegalArgumentException("pipelineId must not be blank");
        }

        // 1. Idempotency check: LLM rows are immutable hits; FALLBACK rows remain eligible for retry.
        Optional<CiSummaryEntity> existing = repository.findByPipelineId(pipelineId);
        if (existing.isPresent() && existing.get().getSource() == CiSummarySource.LLM) {
            log.info("CI failure summary already exists for pipeline={}, returning cached result", pipelineId);
            metrics.ciSummary("skipped_duplicate");
            return new CiSummaryResult(existing.get().getSummaryMarkdown(), false);
        }
        CiSummaryEntity existingFallback = existing.orElse(null);

        // 2. Fetch raw log strictly outside any transaction.
        String rawLog = rawLogSource.get();
        if (!StringUtils.hasText(rawLog)) {
            log.info("CI failure log is empty for pipeline={}, skipping LLM call", pipelineId);
            return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                    repo, commitSha, FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback");
        }

        // 3. Redact, reduce and ask the model (outside any transaction).
        CiSummaryGenerator.Generated generated = generator.generate(pipelineId, repo, commitSha, rawLog);

        // 4. Persist new summary or upgrade existing FALLBACK row in place.
        return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                repo, commitSha, generated.summaryMarkdown(), generated.source(), generated.metricResult());
    }

    private CiSummaryResult persistOutcome(
            CiSummaryEntity existingFallback,
            String pipelineId,
            UUID workspaceId,
            String providerRunId,
            Integer runAttempt,
            String repo,
            String commitSha,
            String summaryMarkdown,
            CiSummarySource source,
            String metricResult) {
        if (existingFallback != null) {
            if (source == CiSummarySource.LLM) {
                return upgradeFallback(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                        repo, commitSha, summaryMarkdown);
            }
            metrics.ciSummary(metricResult);
            return new CiSummaryResult(existingFallback.getSummaryMarkdown(), false);
        }

        CiSummaryEntity entity = new CiSummaryEntity(pipelineId, workspaceId, providerRunId, runAttempt,
                repo, commitSha, summaryMarkdown, source);
        try {
            writer.save(entity);
            metrics.ciSummary(metricResult);
            return new CiSummaryResult(summaryMarkdown, true);
        } catch (DataIntegrityViolationException concurrent) {
            log.info("Concurrent insert detected for pipeline={}, reconciling with existing entry", pipelineId);
            Optional<CiSummaryEntity> raced = repository.findByPipelineId(pipelineId);
            if (source == CiSummarySource.LLM
                    && raced.isPresent()
                    && raced.get().getSource() == CiSummarySource.FALLBACK) {
                return upgradeFallback(raced.get(), pipelineId, workspaceId, providerRunId, runAttempt,
                        repo, commitSha, summaryMarkdown);
            }
            metrics.ciSummary("skipped_duplicate");
            String existingSummary = raced.map(CiSummaryEntity::getSummaryMarkdown).orElse(summaryMarkdown);
            return new CiSummaryResult(existingSummary, false);
        }
    }

    private CiSummaryResult upgradeFallback(
            CiSummaryEntity existingFallback,
            String pipelineId,
            UUID workspaceId,
            String providerRunId,
            Integer runAttempt,
            String repo,
            String commitSha,
            String summaryMarkdown) {
        CiSummaryResult result = writer.upgradeFallback(
                pipelineId, existingFallback.getWorkspaceId(), workspaceId,
                providerRunId, runAttempt, repo, commitSha, summaryMarkdown);
        boolean upgraded = result != null && result.newlyCreated();
        metrics.ciSummary(upgraded ? "success" : "skipped_duplicate");
        return result != null ? result : new CiSummaryResult(summaryMarkdown, false);
    }
}
