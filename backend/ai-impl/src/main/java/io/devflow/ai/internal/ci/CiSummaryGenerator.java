package io.devflow.ai.internal.ci;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.entity.CiSummarySource;
import io.devflow.ai.internal.exception.AiPromptRejectedException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiCompletion;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.util.LogSanitizer;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.http.converter.HttpMessageConversionException;
import org.springframework.util.StringUtils;

/**
 * Turns one failure log into a checked summary: redaction, reduction within the prompt budget, the provider call and
 * the repair of an unusable answer. It stores nothing, so call it outside any transaction.
 */
public final class CiSummaryGenerator {

    private static final int BUDGET_SAFETY_MARGIN_CHARS = 32;
    private static final Logger log = LoggerFactory.getLogger(CiSummaryGenerator.class);

    private final AiChatGateway chatGateway;
    private final LogSanitizer sanitizer;
    private final CiSummaryValidator validator;
    private final AiProperties properties;

    public CiSummaryGenerator(AiChatGateway chatGateway, LogSanitizer sanitizer, CiSummaryValidator validator,
            AiProperties properties) {
        this.chatGateway = chatGateway;
        this.sanitizer = sanitizer;
        this.validator = validator;
        this.properties = properties;
    }

    /** {@code failure} is why the provider gave no answer; it is {@code null} when it answered or was not asked. */
    public record Generated(String summaryMarkdown, CiSummarySource source, String metricResult,
            RuntimeException failure) {

        /**
         * Whether the last request may have been carried out, and paid for, without its answer arriving. An HTTP
         * error, an unreadable answer, an open circuit and a connection that was never made are all known results.
         */
        public boolean resultUnknown() {
            Throwable cause = failure;
            while (cause != null) {
                if (cause instanceof TransientAiException || cause instanceof NonTransientAiException
                        || cause instanceof CallNotPermittedException || cause instanceof ConnectException
                        || cause instanceof HttpConnectTimeoutException
                        || cause instanceof HttpMessageConversionException
                        || cause instanceof JsonProcessingException) {
                    return false;
                }
                cause = cause.getCause() == cause ? null : cause.getCause();
            }
            return failure != null;
        }
    }

    public Generated generate(String pipelineId, String repo, String commitSha, String rawLog) {
        // 1. Redact secrets and reduce within dynamic prompt budget.
        AiProperties.CiSummary ciProps = properties.getCiSummary();
        int maxPromptChars = properties.getChat().getMaxPromptChars();
        int configuredLogCap = Math.min(ciProps.getLogBudgetChars(), safeKbToChars(ciProps.getMaxLogSizeKb()));
        int baseFraming = CiSummaryPrompts.framingLength(pipelineId, repo, commitSha, "");
        int availableForSignalsAndLog = Math.max(
                0, maxPromptChars - CiSummaryPrompts.SYSTEM.length() - baseFraming - BUDGET_SAFETY_MARGIN_CHARS);
        int initialLogBudget = Math.min(configuredLogCap, availableForSignalsAndLog);
        if (initialLogBudget <= 0) {
            log.info("CI failure prompt ceiling leaves no log budget for pipeline={}, skipping LLM call", pipelineId);
            return fallback(null);
        }
        int effectiveSignalsBudget = Math.min(
                ciProps.getMaxSignalsChars(),
                Math.max(0, availableForSignalsAndLog / 4 - CiSummaryPrompts.SIGNALS_FENCE_CHARS));

        LogSanitizer.ReducedLog reduced = sanitizer.reduce(rawLog, repo, initialLogBudget, effectiveSignalsBudget);
        if (!StringUtils.hasText(reduced.reducedLog())) {
            log.info("CI failure log is empty after reduction for pipeline={}, skipping LLM call", pipelineId);
            return fallback(null);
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
            return fallback(null);
        }
        if (reducedLog.length() > effectiveLogBudget) {
            reducedLog = sanitizer.reduce(reducedLog, repo, effectiveLogBudget, 0).reducedLog();
            if (reducedLog.length() > effectiveLogBudget) {
                reducedLog = CiSummaryPrompts.truncateLog(reducedLog, effectiveLogBudget);
            }
        }
        if (!StringUtils.hasText(reducedLog) && !StringUtils.hasText(signalsBlock)) {
            log.info("CI failure log empty after final shrink for pipeline={}, skipping LLM call", pipelineId);
            return fallback(null);
        }

        // 2. Invoke LLM (outside any transaction) with exact-error repair retry on validation failure only.
        int maxAttempts = Math.max(1, ciProps.getMaxOutputAttempts());
        RuntimeException failure = null;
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
                return new Generated(completion.text(), CiSummarySource.LLM, "success", null);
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
                failure = unavailable;
                break;
            } catch (RuntimeException e) {
                log.warn("LLM CI summary generation failed pipeline={} attempt={}/{} exceptionType={}",
                        pipelineId, attempt, maxAttempts, e.getClass().getSimpleName());
                failure = e;
                break;
            }
        }
        return fallback(failure);
    }

    private static Generated fallback(RuntimeException failure) {
        return new Generated(CiFailureSummarizerService.FALLBACK_SUMMARY, CiSummarySource.FALLBACK, "fallback", failure);
    }

    private static int safeKbToChars(int maxLogSizeKb) {
        if (maxLogSizeKb <= 0) {
            return 0;
        }
        return (int) Math.min(Integer.MAX_VALUE, maxLogSizeKb * 1024L);
    }
}
