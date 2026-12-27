package io.devflow.ai.internal;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.internal.breakdown.TaskBreakdownController;
import io.devflow.ai.internal.breakdown.TaskBreakdownService;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.draft.BoardDraftController;
import io.devflow.ai.internal.draft.BoardDraftService;
import io.devflow.ai.internal.exception.AiApiControllerAdvice;
import io.devflow.ai.internal.exception.AiExceptionHandler;
import io.devflow.ai.internal.llm.AiChatClientConfig;
import io.devflow.ai.internal.llm.AiChatGateway;
import io.devflow.ai.internal.llm.AiMetrics;
import io.devflow.ai.internal.security.AiActorProvider;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.ai.internal.util.LogSanitizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/**
 * Assembly for split REST: board drafts and task breakdown. The monolith continues to discover its own beans,
 * so this class carries no stereotype.
 */
@EnableConfigurationProperties
// The offline responders are package-private, so they are found by name.
@ComponentScan(basePackages = "io.devflow.ai.internal", useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                pattern = ".*\\.Deterministic(BoardDraft|TaskBreakdown)Responder"))
@Import({AiProperties.class, AiChatClientConfig.class, AiChatGateway.class, AiMetrics.class, AiRateLimiter.class,
        AiActorProvider.class, WorkspaceMembershipChecker.class, LogSanitizer.class,
        BoardDraftController.class, BoardDraftService.class,
        TaskBreakdownController.class, TaskBreakdownService.class,
        AiApiControllerAdvice.class, AiExceptionHandler.class})
public class AiRestConfiguration {

    /** Only the two proposals have a caller here, so the other parts of the service are absent. */
    @Bean
    AiServiceApi aiProposals(TaskBreakdownService breakdown, BoardDraftService boardDraft) {
        return new AiService(null, breakdown, null, null, null, null, null, null, null, boardDraft);
    }
}
