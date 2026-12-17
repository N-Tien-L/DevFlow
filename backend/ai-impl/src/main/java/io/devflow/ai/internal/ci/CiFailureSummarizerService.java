package io.devflow.ai.internal.ci;

import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummaryEntity;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiCompletion;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.repository.CiSummaryRepository;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.common.event.CiFailureDetectedEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;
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

    private static final int BUDGET_SAFETY_MARGIN_CHARS = 32;
    private static final int PERSIST_TIMEOUT_SECONDS = 5;
    private static final Logger log = LoggerFactory.getLogger(CiFailureSummarizerService.class);

    private final CiSummaryRepository repository;
    private final AiChatGateway chatGateway;
    private final LogSanitizer sanitizer;
    private final CiLogFetcher logFetcher;
    private final CiSummaryValidator validator;
    private final AiProperties properties;
    private final AiMetrics metrics;
    private final TransactionOperations persistTransaction;

    @Autowired
    public CiFailureSummarizerService(
            CiSummaryRepository repository,
            AiChatGateway chatGateway,
            LogSanitizer sanitizer,
            CiLogFetcher logFetcher,
            CiSummaryValidator validator,
            AiProperties properties,
            AiMetrics metrics,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this(repository, chatGateway, sanitizer, logFetcher, validator, properties, metrics,
                buildTransactionOperations(transactionManagerProvider));
    }

    public CiFailureSummarizerService(
            CiSummaryRepository repository,
            AiChatGateway chatGateway,
            LogSanitizer sanitizer,
            CiLogFetcher logFetcher,
            CiSummaryValidator validator,
            AiProperties properties,
            AiMetrics metrics) {
        this(repository, chatGateway, sanitizer, logFetcher, validator, properties, metrics,
                TransactionOperations.withoutTransaction());
    }

    private CiFailureSummarizerService(
            CiSummaryRepository repository,
            AiChatGateway chatGateway,
            LogSanitizer sanitizer,
            CiLogFetcher logFetcher,
            CiSummaryValidator validator,
            AiProperties properties,
            AiMetrics metrics,
            TransactionOperations persistTransaction) {
        this.repository = repository;
        this.chatGateway = chatGateway;
        this.sanitizer = sanitizer;
        this.logFetcher = logFetcher;
        this.validator = validator;
        this.properties = properties;
        this.metrics = metrics;
        this.persistTransaction = persistTransaction;
    }

    private static TransactionOperations buildTransactionOperations(
            ObjectProvider<PlatformTransactionManager> provider) {
        PlatformTransactionManager manager = provider == null ? null : provider.getIfAvailable();
        if (manager == null) {
            return TransactionOperations.withoutTransaction();
        }
        TransactionTemplate template = new TransactionTemplate(manager);
        template.setTimeout(PERSIST_TIMEOUT_SECONDS);
        return template;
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

        // 3. Redact secrets and reduce within dynamic prompt budget.
        AiProperties.CiSummary ciProps = properties.getCiSummary();
        int maxPromptChars = properties.getChat().getMaxPromptChars();
        int configuredLogCap = Math.min(ciProps.getLogBudgetChars(), safeKbToChars(ciProps.getMaxLogSizeKb()));
        int baseFraming = CiSummaryPrompts.framingLength(pipelineId, repo, commitSha, "");
        int availableForSignalsAndLog = Math.max(
                0, maxPromptChars - CiSummaryPrompts.SYSTEM.length() - baseFraming - BUDGET_SAFETY_MARGIN_CHARS);
        int initialLogBudget = Math.min(configuredLogCap, availableForSignalsAndLog);
        if (initialLogBudget <= 0) {
            log.info("CI failure prompt ceiling leaves no log budget for pipeline={}, skipping LLM call", pipelineId);
            return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                    repo, commitSha, FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback");
        }
        int effectiveSignalsBudget = Math.min(
                ciProps.getMaxSignalsChars(),
                Math.max(0, availableForSignalsAndLog / 4 - CiSummaryPrompts.SIGNALS_FENCE_CHARS));

        LogSanitizer.ReducedLog reduced = sanitizer.reduce(rawLog, repo, initialLogBudget, effectiveSignalsBudget);
        if (!StringUtils.hasText(reduced.reducedLog())) {
            log.info("CI failure log is empty after reduction for pipeline={}, skipping LLM call", pipelineId);
            return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                    repo, commitSha, FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback");
        }

        String signalsBlock = reduced.signalsBlock();
        String reducedLog = reduced.reducedLog();
        int framingOverhead = CiSummaryPrompts.framingLength(pipelineId, repo, commitSha, signalsBlock);
        int maxAllowedLog = Math.max(
                0, maxPromptChars - CiSummaryPrompts.SYSTEM.length() - framingOverhead - BUDGET_SAFETY_MARGIN_CHARS);
        int effectiveLogBudget = Math.min(configuredLogCap, maxAllowedLog);
        if (effectiveLogBudget <= 0) {
            log.info("CI failure prompt ceiling leaves no log budget after signals for pipeline={}, skipping LLM call",
                    pipelineId);
            return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                    repo, commitSha, FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback");
        }
        if (reducedLog.length() > effectiveLogBudget) {
            reducedLog = sanitizer.reduce(reducedLog, repo, effectiveLogBudget, 0).reducedLog();
            if (reducedLog.length() > effectiveLogBudget) {
                reducedLog = CiSummaryPrompts.truncateLog(reducedLog, effectiveLogBudget);
            }
        }
        if (!StringUtils.hasText(reducedLog) && !StringUtils.hasText(signalsBlock)) {
            log.info("CI failure log empty after final shrink for pipeline={}, skipping LLM call", pipelineId);
            return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                    repo, commitSha, FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback");
        }

        // 4. Invoke LLM (outside any transaction) with exact-error repair retry on validation failure only.
        int maxAttempts = Math.max(1, ciProps.getMaxOutputAttempts());
        String summaryMarkdown = FALLBACK_SUMMARY;
        CiSummarySource source = CiSummarySource.FALLBACK;
        String metricResult = "fallback";
        String lastRawReply = null;
        List<String> lastErrors = List.of();

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String sanitizedPrevReply = lastRawReply == null ? null : sanitizer.sanitize(lastRawReply);
            String userPrompt = attempt == 1
                    ? CiSummaryPrompts.user(pipelineId, repo, commitSha, signalsBlock, reducedLog)
                    : CiSummaryPrompts.repairUser(pipelineId, repo, commitSha, signalsBlock, reducedLog,
                            sanitizedPrevReply, lastErrors, maxPromptChars);
            AtomicReference<String> attemptRaw = new AtomicReference<>();
            AtomicReference<List<String>> attemptErrors = new AtomicReference<>(List.of());
            try {
                AiCompletion completion = chatGateway.completeText(
                        AiFeature.CI_SUMMARY,
                        CiSummaryPrompts.SYSTEM,
                        userPrompt,
                        ciProps.getMaxOutputTokens(),
                        raw -> {
                            attemptRaw.set(raw);
                            CiSummaryValidator.ValidationResult check = validator.validateWithDetails(raw);
                            if (!check.valid()) {
                                attemptErrors.set(check.errors());
                                throw new AiMalformedOutputException(String.join("; ", check.errors()));
                            }
                            return check.normalized();
                        });
                summaryMarkdown = completion.text();
                source = CiSummarySource.LLM;
                metricResult = "success";
                break;
            } catch (AiMalformedOutputException malformed) {
                log.warn("LLM CI summary rejected by validator pipeline={} attempt={}/{} reason={}",
                        pipelineId, attempt, maxAttempts, malformed.getMessage());
                lastRawReply = attemptRaw.get();
                List<String> captured = attemptErrors.get();
                if (!captured.isEmpty()) {
                    lastErrors = captured;
                } else if ("answer empty".equals(malformed.getMessage())) {
                    lastErrors = List.of("empty_output: CI summary answer is blank");
                } else if (StringUtils.hasText(malformed.getMessage())) {
                    lastErrors = List.of(malformed.getMessage());
                } else {
                    lastErrors = List.of("validation_failed: CI summary did not match the required 3-bullet format");
                }
            } catch (AiPromptRejectedException rejected) {
                log.warn("LLM CI summary prompt rejected pipeline={} attempt={}/{} code={}",
                        pipelineId, attempt, maxAttempts, rejected.getCode());
                break;
            } catch (AiProviderUnavailableException unavailable) {
                log.warn("LLM CI summary provider unavailable pipeline={} attempt={}/{}",
                        pipelineId, attempt, maxAttempts);
                break;
            } catch (RuntimeException e) {
                log.warn("LLM CI summary generation failed pipeline={} attempt={}/{} exceptionType={}",
                        pipelineId, attempt, maxAttempts, e.getClass().getSimpleName());
                break;
            }
        }

        // 5. Persist new summary or upgrade existing FALLBACK row in place.
        return persistOutcome(existingFallback, pipelineId, workspaceId, providerRunId, runAttempt,
                repo, commitSha, summaryMarkdown, source, metricResult);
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
                return upgradeFallback(pipelineId, workspaceId, providerRunId, runAttempt,
                        repo, commitSha, summaryMarkdown);
            }
            metrics.ciSummary(metricResult);
            return new CiSummaryResult(existingFallback.getSummaryMarkdown(), false);
        }

        CiSummaryEntity entity = new CiSummaryEntity(pipelineId, workspaceId, providerRunId, runAttempt,
                repo, commitSha, summaryMarkdown, source);
        try {
            repository.saveAndFlush(entity);
            metrics.ciSummary(metricResult);
            return new CiSummaryResult(summaryMarkdown, true);
        } catch (DataIntegrityViolationException concurrent) {
            log.info("Concurrent insert detected for pipeline={}, reconciling with existing entry", pipelineId);
            Optional<CiSummaryEntity> raced = repository.findByPipelineId(pipelineId);
            if (source == CiSummarySource.LLM
                    && raced.isPresent()
                    && raced.get().getSource() == CiSummarySource.FALLBACK) {
                return upgradeFallback(pipelineId, workspaceId, providerRunId, runAttempt,
                        repo, commitSha, summaryMarkdown);
            }
            metrics.ciSummary("skipped_duplicate");
            String existingSummary = raced.map(CiSummaryEntity::getSummaryMarkdown).orElse(summaryMarkdown);
            return new CiSummaryResult(existingSummary, false);
        }
    }

    private CiSummaryResult upgradeFallback(
            String pipelineId,
            UUID workspaceId,
            String providerRunId,
            Integer runAttempt,
            String repo,
            String commitSha,
            String summaryMarkdown) {
        CiSummaryResult result = persistTransaction.execute(status -> {
            Optional<CiSummaryEntity> locked = repository.findByPipelineIdForUpdate(pipelineId);
            if (locked.isEmpty()) {
                log.info("Fallback CI summary disappeared before upgrade for pipeline={}, skipping", pipelineId);
                return new CiSummaryResult(summaryMarkdown, false);
            }
            CiSummaryEntity entity = locked.get();
            if (entity.getSource() == CiSummarySource.LLM) {
                log.info("CI summary already upgraded to LLM for pipeline={}, returning existing entry", pipelineId);
                return new CiSummaryResult(entity.getSummaryMarkdown(), false);
            }
            entity.upgradeToLlm(workspaceId, providerRunId, runAttempt, repo, commitSha, summaryMarkdown);
            repository.save(entity);
            return new CiSummaryResult(summaryMarkdown, true);
        });
        boolean upgraded = result != null && result.newlyCreated();
        metrics.ciSummary(upgraded ? "success" : "skipped_duplicate");
        return result != null ? result : new CiSummaryResult(summaryMarkdown, false);
    }

    private static int safeKbToChars(int maxLogSizeKb) {
        if (maxLogSizeKb <= 0) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, maxLogSizeKb * 1024L);
    }
}
