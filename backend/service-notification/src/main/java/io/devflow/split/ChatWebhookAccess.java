package io.devflow.split;

import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.common.event.WorkspaceWriteAccessRequestedEvent;
import io.devflow.notification.internal.NotificationException;
import io.devflow.notification.internal.NotificationRestConfiguration.TestMessageBudget;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.context.event.EventListener;

/** Lets the chat webhook routes ask Auth for the caller's roles, always live and before a local transaction. */
final class ChatWebhookAccess implements TestMessageBudget {
    private static final String WORKSPACES = ChatWebhookAccess.class.getName() + ".workspaces";
    /** Left for Notification to store nothing more and answer before the gateway gives up. */
    private static final Duration ANSWER_MARGIN = Duration.ofMillis(500);
    private static final Duration TEST_LIMIT = Duration.ofSeconds(7);

    private final SplitRuntimeEndpoints endpoints;

    ChatWebhookAccess(SplitRuntimeEndpoints endpoints) {
        this.endpoints = endpoints;
    }

    List<WorkspaceSummary> workspaces(UUID user) {
        var request = NotificationOwnerConfiguration.requestOutsideTransaction();
        var gateway = endpoints.verifyGateway(request, Instant.now().plusMillis(SplitAuthHeaders.INTERNAL_BUDGET_MS));
        if (gateway.status() != 200) {
            throw unavailable();
        }
        var answer = endpoints.listWorkspaces(request, gateway.expiresAt());
        if (answer.decision().status() == 401) {
            throw new NotificationException(401, answer.decision().code(), "Authentication required.");
        }
        if (answer.decision().status() != 200 || !user.equals(answer.decision().actorUserId())) {
            throw unavailable();
        }
        // A slow name lookup or test message may outlive the first decision. This one is as fresh.
        NotificationOwnerConfiguration.extendDeadline(request, answer.decision().expiresAt());
        var workspaces = answer.items().stream()
                .map(item -> new WorkspaceSummary(item.id(), item.name(), null, item.role(), null)).toList();
        request.setAttribute(WORKSPACES, workspaces);
        return workspaces;
    }

    /** Uses the answer above. The commit itself still has to happen before that answer expires. */
    @EventListener
    void onWorkspaceWrite(WorkspaceWriteAccessRequestedEvent event) {
        HttpServletRequest request = NotificationOwnerConfiguration.currentRequest();
        event.recordDecision(request.getAttribute(WORKSPACES) instanceof List<?> workspaces && workspaces.stream()
                .anyMatch(item -> item instanceof WorkspaceSummary workspace && workspace.id().equals(event.workspaceId())
                        && ("OWNER".equals(workspace.role()) || "ADMIN".equals(workspace.role()))));
    }

    @Override
    public Duration remaining() {
        var gateway = endpoints.verifyGateway(NotificationOwnerConfiguration.requestOutsideTransaction(),
                Instant.now().plus(TEST_LIMIT).plus(ANSWER_MARGIN));
        if (gateway.status() != 200) {
            throw unavailable();
        }
        return Duration.between(Instant.now(), gateway.expiresAt()).minus(ANSWER_MARGIN);
    }

    private static NotificationException unavailable() {
        return new NotificationException(503, null, "Notification dependencies are unavailable.", 5L);
    }
}
