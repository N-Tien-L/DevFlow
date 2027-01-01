package io.devflow.ai.internal.draft;

import io.devflow.ai.api.BoardDraftProposal;
import io.devflow.ai.api.BoardDraftRequest;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.exception.AiProviderUnavailableException;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiFeature;
import io.devflow.ai.internal.llm.AiMalformedOutputException;
import io.devflow.ai.internal.llm.AiStructuredCompletion;
import io.devflow.ai.internal.qa.ReaderTime;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.AiTextSanitizer;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Generates a reviewable Kanban board draft from a project description (T-073). Strictly read-only: holds no Board
 * write collaborators and never creates boards, columns, tasks, or domain events.
 *
 * <p>Order of checks (design D1/D5/D9): caller ({@code 401}), required workspace &amp; bounded description
 * ({@code 400 VALIDATION_ERROR}), live workspace membership ({@code 403 WORKSPACE_ACCESS_DENIED}), shared per-user
 * {@link AiRateLimiter} ({@code 429}), then the LLM. If the model reports {@code plannable == false}, the service
 * throws {@code 400 AI_DESCRIPTION_UNPLANNABLE} immediately without retrying. Schema or cap violations are retried
 * up to {@code devflow.ai.board-draft.max-output-attempts} times before failing with {@code 502 AI_INVALID_RESPONSE}.
 *
 * <p>Logs never include user identifiers, project descriptions, prompt text, or model answers.
 */
@Service
public class BoardDraftService {

    private static final Logger log = LoggerFactory.getLogger(BoardDraftService.class);

    private static final String RESULT_SUCCESS = "success";
    private static final String RESULT_FORBIDDEN = "forbidden";
    private static final String RESULT_RATE_LIMITED = "rate_limited";
    private static final String RESULT_UNPLANNABLE = "unplannable";
    private static final String RESULT_INVALID_OUTPUT = "invalid_output";
    private static final String RESULT_PROVIDER_UNAVAILABLE = "provider_unavailable";
    private static final String RESULT_ERROR = "error";

    private final AiChatGateway gateway;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final AiProperties properties;
    private final MeterRegistry registry;
    private final LogSanitizer secrets;
    private final Clock clock;

    @Autowired
    public BoardDraftService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            AiProperties properties,
            ObjectProvider<MeterRegistry> registryProvider,
            ObjectProvider<Clock> clockProvider,
            LogSanitizer secrets) {
        this(gateway, rateLimiter, membership, properties,
                registryProvider.getIfAvailable(SimpleMeterRegistry::new),
                clockProvider.getIfAvailable(Clock::systemUTC), secrets);
    }

    /** Package-private test seam accepting an explicit {@link MeterRegistry}. */
    BoardDraftService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            AiProperties properties,
            MeterRegistry registry) {
        this(gateway, rateLimiter, membership, properties, registry, Clock.systemUTC(),
                new LogSanitizer(properties));
    }

    BoardDraftService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            AiProperties properties,
            MeterRegistry registry,
            Clock clock) {
        this(gateway, rateLimiter, membership, properties, registry, clock, new LogSanitizer(properties));
    }

    BoardDraftService(
            AiChatGateway gateway,
            AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership,
            AiProperties properties,
            MeterRegistry registry,
            Clock clock,
            LogSanitizer secrets) {
        this.gateway = gateway;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.properties = properties;
        this.registry = registry;
        this.secrets = secrets;
        this.clock = clock;
    }

    public BoardDraftProposal propose(UUID userId, BoardDraftRequest request) {
        UUID workspaceId = request.workspaceId();
        String description = request.description();
        if (userId == null) {
            throw AiApiException.authenticationRequired();
        }
        if (workspaceId == null) {
            throw AiApiException.badRequest("VALIDATION_ERROR", "workspaceId is required.");
        }
        if (description == null || description.isBlank()) {
            throw AiApiException.badRequest("VALIDATION_ERROR", "description is required.");
        }
        if (description.length() > BoardDraftRequest.MAX_DESCRIPTION_LENGTH) {
            throw AiApiException.badRequest("VALIDATION_ERROR",
                    "description must not exceed " + BoardDraftRequest.MAX_DESCRIPTION_LENGTH + " characters.");
        }
        String sanitized = AiTextSanitizer.sanitize(description);
        if (sanitized.isEmpty()) {
            throw AiApiException.badRequest("VALIDATION_ERROR", "description is required.");
        }
        if (sanitized.length() > BoardDraftRequest.MAX_DESCRIPTION_LENGTH) {
            throw AiApiException.badRequest("VALIDATION_ERROR",
                    "description must not exceed " + BoardDraftRequest.MAX_DESCRIPTION_LENGTH + " characters.");
        }

        // "Today" is a day in the member's zone, with the installation default when none is given.
        ZoneId zone = ReaderTime.zone(request.timeZone(), properties.getDefaultTimeZone());
        LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
        if (request.deadline() != null && request.deadline().isBefore(today)) {
            throw AiApiException.badRequest("VALIDATION_ERROR", "deadline must not be in the past.");
        }

        int attemptUsed = 0;
        String result = RESULT_ERROR;
        try {
            // D1: Check live workspace membership strictly before rate limit or LLM invocation.
            membership.requireMember(userId, workspaceId);
            rateLimiter.check(userId, AiFeature.BOARD_DRAFT.tag());

            String systemPrompt = BoardDraftPrompts.system(request, today);
            String userPrompt = BoardDraftPrompts.user(secrets.sanitize(sanitized));
            int attempts = properties.getBoardDraft().getMaxOutputAttempts();
            int maxTokens = properties.getBoardDraft().getMaxOutputTokens();
            String retry = "";

            for (int attempt = 1; attempt <= attempts; attempt++) {
                attemptUsed = attempt;
                try {
                    AiStructuredCompletion<BoardDraftLlmOutput> completion = gateway.completeEntityWithSystemSchema(
                            AiFeature.BOARD_DRAFT,
                            systemPrompt,
                            userPrompt + retry,
                            BoardDraftLlmOutput.class,
                            maxTokens,
                            BoardDraftValidator::normalize);
                    BoardDraftLlmOutput draft = completion.entity();
                    if (Boolean.FALSE.equals(draft.plannable())) {
                        log.info("Board draft description unplannable workspaceId={} attempt={} model={}",
                                workspaceId, attempt, completion.model());
                        throw AiApiException.badRequest("AI_DESCRIPTION_UNPLANNABLE", draft.unplannableReason());
                    }
                    BoardDraftProposal proposal = BoardDraftValidator.toProposal(workspaceId, draft);
                    log.info("Board draft generated workspaceId={} columns={} tasks={} attempt={} model={}",
                            workspaceId, proposal.columns().size(), proposal.tasks().size(), attempt,
                            completion.model());
                    result = RESULT_SUCCESS;
                    return proposal;
                } catch (AiMalformedOutputException malformed) {
                    log.warn("Board draft answer unusable workspaceId={} attempt={}/{} reason={}",
                            workspaceId, attempt, attempts, malformed.getMessage());
                    retry = "\n\nYour previous answer was refused: " + malformed.getMessage() + ". Answer again.";
                }
            }
            throw AiApiException.invalidResponse();
        } catch (AiApiException failure) {
            result = switch (failure.code()) {
                case "WORKSPACE_ACCESS_DENIED" -> RESULT_FORBIDDEN;
                case "AI_RATE_LIMITED" -> RESULT_RATE_LIMITED;
                case "AI_DESCRIPTION_UNPLANNABLE" -> RESULT_UNPLANNABLE;
                case "AI_INVALID_RESPONSE" -> RESULT_INVALID_OUTPUT;
                default -> RESULT_ERROR;
            };
            throw failure;
        } catch (AiProviderUnavailableException unavailable) {
            result = RESULT_PROVIDER_UNAVAILABLE;
            throw unavailable;
        } finally {
            registry.counter("devflow.ai.board_draft", "result", result, "attempt", Integer.toString(attemptUsed))
                    .increment();
        }
    }
}
