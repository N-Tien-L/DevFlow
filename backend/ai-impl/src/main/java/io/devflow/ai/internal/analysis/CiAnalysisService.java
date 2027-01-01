package io.devflow.ai.internal.analysis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.api.CiAnalysisResponse;
import io.devflow.ai.api.CiAnalysisStates;
import io.devflow.ai.internal.analysis.CiAnalysisStore.Row;
import io.devflow.ai.internal.analysis.CiAnalysisStore.Summary;
import io.devflow.ai.internal.ci.CiFailureSummarizerService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.security.AiRateLimiter;
import io.devflow.ai.internal.security.WorkspaceMembershipChecker;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskContext;
import io.devflow.gitci.api.CiFailureContext;
import io.devflow.gitci.api.GitCiApi;
import io.devflow.gitci.api.TaskFailedCiAttempt;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Reads and requests of the stored analyses. Every check runs before anything of the analysis is read: caller, task or
 * workspace, membership. Reading never calls the model and never counts.
 */
@Service
public class CiAnalysisService {

    static final int MAX_STATES = 50;

    private static final Logger log = LoggerFactory.getLogger(CiAnalysisService.class);
    /** Fields of a later version do not make a stored analysis unreadable. */
    private static final ObjectMapper JSON = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private final CiAnalysisStore store;
    private final CiAnalysisFence fence;
    private final AiRateLimiter rateLimiter;
    private final WorkspaceMembershipChecker membership;
    private final BoardApi boardApi;
    private final GitCiApi gitCi;
    private final TaskCiSummaryResolver resolver;
    private final Clock clock;

    @Autowired
    public CiAnalysisService(CiAnalysisStore store, CiAnalysisFence fence, AiRateLimiter rateLimiter,
            WorkspaceMembershipChecker membership, BoardApi boardApi, GitCiApi gitCi,
            TaskCiSummaryResolver resolver) {
        this.store = store;
        this.fence = fence;
        this.rateLimiter = rateLimiter;
        this.membership = membership;
        this.boardApi = boardApi;
        this.gitCi = gitCi;
        this.resolver = resolver;
        this.clock = Clock.systemUTC();
    }

    public CiAnalysisResponse read(UUID userId, UUID taskId) {
        UUID workspaceId = authorize(userId, taskId);
        return view(workspaceId, resolver.findLatestAttempt(workspaceId, taskId).orElse(null));
    }

    /** A request of a person: it replaces the text for everybody and counts against the caller's own limit only. */
    public CiAnalysisResponse request(UUID userId, UUID taskId) {
        rateLimiter.check(userId, "ci_analysis");
        UUID workspaceId = authorize(userId, taskId);
        TaskFailedCiAttempt attempt = resolver.resolveForAuthorizedWorkspace(workspaceId, taskId, null).attempt();
        CiFailureContext context = context(workspaceId, attempt.pipelineId());
        UUID failureId = context == null ? attempt.failureId() : context.failureId();
        UUID groupId = context == null ? null : context.groupId();
        store.inTransaction(() -> {
            if (!fence.writable(workspaceId)) {
                throw AiApiException.forbidden();
            }
            Optional<Row> row = store.find(workspaceId, attempt.pipelineId());
            UUID target = row.map(found -> store.effective(found).pipelineId()).orElse(attempt.pipelineId());
            boolean own = target.equals(attempt.pipelineId());
            boolean queued = store.request(workspaceId, target, own ? failureId : null, own ? groupId : null,
                    clock.instant());
            log.info("CI analysis requested userId={} workspaceId={} pipelineId={} queued={}", userId, workspaceId,
                    target, queued);
            return null;
        });
        return view(workspaceId, attempt);
    }

    public CiAnalysisStates states(UUID userId, UUID workspaceId, List<UUID> pipelineIds) {
        membership.requireMember(userId, workspaceId);
        if (pipelineIds == null || pipelineIds.size() > MAX_STATES) {
            throw AiApiException.badRequest("AI_TOO_MANY_PIPELINES",
                    "Between 0 and " + MAX_STATES + " pipeline ids are allowed.");
        }
        List<UUID> wanted = pipelineIds.stream().distinct().toList();
        Map<UUID, Row> rows = store.findAll(workspaceId, wanted).stream()
                .collect(Collectors.toMap(Row::pipelineId, row -> row));
        Map<UUID, Summary> summaries = new LinkedHashMap<>();
        store.summaries(workspaceId, wanted).forEach(summary -> summaries.put(summary.pipelineId(), summary));
        List<CiAnalysisStates.Item> items = new ArrayList<>();
        for (UUID id : wanted) {
            Row row = rows.get(id);
            Summary summary = summaries.get(id);
            if (row == null && summary == null) {
                continue;
            }
            // A summary without a row is a failure from before analyses existed.
            Row effective = row == null ? null : store.effective(row);
            String state = effective == null ? "SKIPPED" : effective.state();
            items.add(new CiAnalysisStates.Item(id, state, reason(effective),
                    summary == null ? null : shown(summary.markdown())));
        }
        return new CiAnalysisStates(items);
    }

    private UUID authorize(UUID userId, UUID taskId) {
        Optional<TaskContext> context;
        try {
            context = boardApi.findTaskContext(taskId);
        } catch (RuntimeException failure) {
            log.error("Task context could not be read taskId={} exceptionType={}", taskId,
                    failure.getClass().getSimpleName());
            throw AiApiException.projectDataUnavailable();
        }
        UUID workspaceId = context.orElseThrow(() -> AiApiException.notFound("TASK_NOT_FOUND",
                "No task with this id exists.")).workspaceId();
        membership.requireMember(userId, workspaceId);
        return workspaceId;
    }

    private CiAnalysisResponse view(UUID workspaceId, TaskFailedCiAttempt attempt) {
        if (attempt == null) {
            return new CiAnalysisResponse("NONE", null, null, null, null, false, null, false, null);
        }
        UUID pipelineId = attempt.pipelineId();
        String summary = store.summary(workspaceId, pipelineId).map(Summary::markdown).orElse(null);
        Row row = store.find(workspaceId, pipelineId).orElse(null);
        if (row == null) {
            // Without a summary the row is still to come, unless the log will never be there.
            String logStatus = attempt.logStatus();
            boolean coming = summary == null && logStatus != null
                    && !TaskCiSummaryResolver.TERMINAL_LOG_STATUSES.contains(logStatus);
            String state = coming ? "WAITING" : "SKIPPED";
            String reason = summary == null && !coming ? "NO_SUMMARY" : null;
            return new CiAnalysisResponse(state, reason, pipelineId, attempt.failureId(), shown(summary), false, null,
                    false, null);
        }
        Row text = store.effective(row);
        UUID failureId = row.failureId() != null ? row.failureId() : attempt.failureId();
        return new CiAnalysisResponse(text.state(), reason(text), pipelineId, failureId, shown(summary),
                row.sourcePipelineId() != null, text.updatedAt(), text.lastAttemptFailed(),
                analysis(text.content()));
    }

    /** The fallback text names no failure, so the screens show their own words instead. */
    private static String shown(String summary) {
        return CiFailureSummarizerService.FALLBACK_SUMMARY.equals(summary) ? null : summary;
    }

    /** Only a skip has a reason; the column also carries the mark of a requested run. */
    private static String reason(Row row) {
        return row != null && "SKIPPED".equals(row.state()) ? row.reason() : null;
    }

    private CiFailureContext context(UUID workspaceId, UUID pipelineId) {
        try {
            return gitCi.findFailureContext(workspaceId, pipelineId).orElse(null);
        } catch (RuntimeException unavailable) {
            // The group only serves sharing, so a request does not fail without it.
            log.warn("CI failure context could not be read workspaceId={} pipelineId={} exceptionType={}",
                    workspaceId, pipelineId, unavailable.getClass().getSimpleName());
            return null;
        }
    }

    static CiAnalysisResponse.Analysis analysis(String content) {
        if (content == null) {
            return null;
        }
        try {
            return JSON.readValue(content, CiAnalysisResponse.Analysis.class);
        } catch (JsonProcessingException unreadable) {
            log.error("A stored CI analysis cannot be read exceptionType={}", unreadable.getClass().getSimpleName());
            return null;
        }
    }

    /** The stored analysis of a run for a prompt, for a caller that was already authorized. */
    public Optional<CiAnalysisResponse.Analysis> stored(UUID workspaceId, UUID pipelineId) {
        return store.find(workspaceId, pipelineId).map(row -> analysis(store.effective(row).content()));
    }

    /** The stored summary of a run, for a caller that was already authorized. */
    public Optional<String> summaryMarkdown(UUID workspaceId, UUID pipelineId) {
        return store.summary(workspaceId, pipelineId).map(Summary::markdown);
    }

    /** The language of the workspace's analyses, also the default of the assistant. */
    public String language(UUID workspaceId) {
        return store.settings(workspaceId).language();
    }
}
