package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.event.WorkspaceMembershipCheckRequestedEvent;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * The Auth decisions and the one Board read of an AI request. All of them run before or after the provider
 * call. Of Board, only the titles behind a task breakdown exist here.
 */
final class AiOwnerReads implements BoardApi {
    static final String SESSION = AiOwnerReads.class.getName() + ".session";
    private static final String WORKSPACE = AiOwnerReads.class.getName() + ".workspace";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final SplitRuntimeEndpoints endpoints;
    private final ScopedReads reads;

    AiOwnerReads(SplitRuntimeEndpoints endpoints, ScopedReads reads) {
        this.endpoints = endpoints;
        this.reads = reads;
    }

    /** Anything but a current yes or no stays undecided, which the caller treats as unavailable. */
    @EventListener
    public void onMembership(WorkspaceMembershipCheckRequestedEvent event) {
        var request = request();
        var session = session(request);
        if (!event.userId().equals(session.actorUserId())) return;
        var decision = endpoints.checkWorkspaceAccess(request, event.workspaceId(), session.expiresAt());
        if (decision.status() == 403) {
            event.recordDecision(false);
        } else if (current(decision, session)) {
            request.setAttribute(WORKSPACE, event.workspaceId());
            event.recordDecision(true);
        }
    }

    /** Runs after the model has answered and before anything is sent. */
    void release() {
        var request = request();
        var session = session(request);
        if (!(request.getAttribute(WORKSPACE) instanceof UUID workspace)) {
            throw AiApiException.membershipCheckUnavailable();
        }
        var live = endpoints.verifySession(request, Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        requireCurrent(live, session);
        var decision = endpoints.checkWorkspaceAccess(request, workspace, live.expiresAt());
        if (decision.status() == 403) throw AiApiException.forbidden();
        requireCurrent(decision, session);
    }

    @Override
    public List<TaskSummary> findTasksByProject(UUID workspaceId) {
        try {
            String[] titles = JSON.readValue(reads.get("board", "task-titles/" + workspaceId), String[].class);
            return Arrays.stream(titles)
                    .map(title -> new TaskSummary(null, workspaceId, title, null, null, null))
                    .toList();
        } catch (JsonProcessingException malformed) {
            throw new IllegalStateException("Owner read unavailable");
        }
    }

    @Override public Optional<TaskSummary> findTask(UUID taskId) { throw new UnsupportedOperationException(); }

    @Override public Optional<BoardSummary> findBoard(UUID boardId) { throw new UnsupportedOperationException(); }

    @Override
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        throw new UnsupportedOperationException();
    }

    @Override public List<UUID> findTaskWatcherIds(UUID taskId) { throw new UnsupportedOperationException(); }

    static SplitRuntimeEndpoints.OwnerDecision session(HttpServletRequest request) {
        if (request.getAttribute(SESSION) instanceof SplitRuntimeEndpoints.OwnerDecision session) {
            return session;
        }
        throw AiApiException.membershipCheckUnavailable();
    }

    static HttpServletRequest request() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
    }

    private static boolean current(SplitRuntimeEndpoints.OwnerDecision decision,
            SplitRuntimeEndpoints.OwnerDecision session) {
        return decision.status() == 200 && session.actorUserId().equals(decision.actorUserId())
                && Instant.now().isBefore(decision.expiresAt());
    }

    private static void requireCurrent(SplitRuntimeEndpoints.OwnerDecision decision,
            SplitRuntimeEndpoints.OwnerDecision session) {
        if (decision.status() == 401) throw AiApiException.authenticationRequired();
        if (!current(decision, session)) throw AiApiException.membershipCheckUnavailable();
    }
}
