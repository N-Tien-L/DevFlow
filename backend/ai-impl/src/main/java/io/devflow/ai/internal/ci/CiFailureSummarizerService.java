package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiCompletion;
import io.devflow.ai.internal.llm.AiFeature;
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
 * Core service for summarizing CI pipeline failure logs using the LLM (T-031).
 *
 * <p>Enforces:
 * <ul>
 *   <li>Secret redacting on raw logs before sending to the model</li>
 *   <li>Log truncation around failure/error zones to stay within token limits</li>
 *   <li>Validation of 3 bullet points under 100 words</li>
 *   <li>Graceful fallback to standard failure summary if the LLM provider fails</li>
 *   <li>Strict idempotency per pipeline id in {@link CiSummaryRepository}</li>
 *   <li>Observability via Micrometer metrics</li>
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
    private final AiChatGateway chatGateway;
    private final LogSanitizer sanitizer;
    private final CiLogFetcher logFetcher;
    private final CiSummaryValidator validator;
    private final AiProperties properties;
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
        this.chatGateway = chatGateway;
        this.sanitizer = sanitizer;
        this.logFetcher = logFetcher;
        this.validator = validator;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * Outcome of a summarization request, distinguishing newly persisted summaries from cached
     * duplicates so event listeners only publish {@code ci.failure_summarized} once per pipeline.
     */
    public record CiSummaryResult(String summaryMarkdown, boolean newlyCreated) {
    }

    /**
     * Summarizes a CI pipeline failure log. Guaranteed to be idempotent per {@code pipelineId}.
     *
     * @param pipelineId      unique identifier of the failed pipeline
     * @param rawLogReference reference (allowlisted HTTPS URL or inline text) to the raw CI log
     * @param repo            source repository name
     * @param commitSha       failing commit SHA
     * @return 3-bullet markdown summary
     */
    public String summarize(String pipelineId, String rawLogReference, String repo, String commitSha) {
        return summarizeForEvent(pipelineId, null, null, null, rawLogReference, repo, commitSha).summaryMarkdown();
    }

    /**
     * Summarizes a CI pipeline failure log and reports whether a new summary row was created.
     *
     * @param workspaceId   workspace the failure was detected in (from {@code CiFailureDetectedEvent}); stored so
     *                      MCP lookups can be scoped to it. {@code null} only for legacy events.
     * @param providerRunId the CI provider's run id (what agents know), or {@code null} for legacy events
     * @param runAttempt    attempt number of that run, or {@code null}
     */
    public CiSummaryResult summarizeForEvent(String pipelineId, UUID workspaceId, String providerRunId,
            Integer runAttempt, String rawLogReference, String repo, String commitSha) {
        return summarizeWith(pipelineId, workspaceId, providerRunId, runAttempt, repo, commitSha,
                () -> logFetcher.fetch(rawLogReference));
    }

    /**
     * Summarizes a detected CI failure, reading a stored log through the Git &amp; CI module with the
     * detection as provenance, and reports whether a new summary row was created.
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

        // 1. Idempotency check: return existing summary if already processed
        Optional<CiSummaryEntity> existing = repository.findByPipelineId(pipelineId);
        if (existing.isPresent()) {
            log.info("CI failure summary already exists for pipeline={}, returning cached result", pipelineId);
            metrics.ciSummary("skipped_duplicate");
            return new CiSummaryResult(existing.get().getSummaryMarkdown(), false);
        }

        // 2. Fetch raw log (only after the idempotency check, so replays never re-read it)
        String rawLog = rawLogSource.get();

        // 3. Redact secrets
        String sanitized = sanitizer.sanitize(rawLog);

        // 4. Truncate around error lines
        int maxLogSizeKb = properties.getCiSummary().getMaxLogSizeKb();
        String truncatedLog = sanitizer.truncateAroundError(sanitized, maxLogSizeKb);

        // 5. Invoke LLM with validation and fallback
        String summaryMarkdown;
        CiSummarySource source;
        String metricResult;

        try {
            String userPrompt = CiSummaryPrompts.user(pipelineId, repo, commitSha, truncatedLog);
            AiCompletion completion = chatGateway.completeText(
                    AiFeature.CI_SUMMARY,
                    CiSummaryPrompts.SYSTEM,
                    userPrompt,
                    properties.getCiSummary().getMaxOutputTokens(),
                    validator::validate
            );
            summaryMarkdown = completion.text();
            source = CiSummarySource.LLM;
            metricResult = "success";
        } catch (Exception e) {
            log.warn("LLM CI summary generation failed for pipeline={}: {}", pipelineId, e.getMessage());
            summaryMarkdown = FALLBACK_SUMMARY;
            source = CiSummarySource.FALLBACK;
            metricResult = "fallback";
        }

        // 6. Persist summary with concurrency protection
        CiSummaryEntity entity = new CiSummaryEntity(pipelineId, workspaceId, providerRunId, runAttempt, repo,
                commitSha, summaryMarkdown, source);
        return persistSummary(entity, metricResult);
    }

    private CiSummaryResult persistSummary(CiSummaryEntity entity, String metricResult) {
        String pipelineId = entity.getPipelineId();
        String summaryMarkdown = entity.getSummaryMarkdown();
        try {
            writer.save(entity);
            metrics.ciSummary(metricResult);
            return new CiSummaryResult(summaryMarkdown, true);
        } catch (DataIntegrityViolationException concurrent) {
            log.info("Concurrent insert detected for pipeline={}, returning existing entry", pipelineId);
            metrics.ciSummary("skipped_duplicate");
            String existingSummary = repository.findByPipelineId(pipelineId)
                    .map(CiSummaryEntity::getSummaryMarkdown)
                    .orElse(summaryMarkdown);
            return new CiSummaryResult(existingSummary, false);
        }
    }
}
