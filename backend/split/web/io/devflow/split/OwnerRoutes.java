package io.devflow.split;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Routes that only one owner serves. {@link Management} registers each on that owner. */
final class OwnerRoutes {
    private OwnerRoutes() {
    }

    /** Private Auth decisions for signed callers. */
    @RestController
    static final class AuthDecisions {
        private final SplitRuntimeEndpoints endpoints;

        AuthDecisions(SplitRuntimeEndpoints endpoints) {
            this.endpoints = endpoints;
        }

        @GetMapping(SplitRuntimeEndpoints.AUTH_SESSION_PATH)
        ResponseEntity<?> session(HttpServletRequest request) {
            return endpoints.decide(request, null);
        }

        @GetMapping("/internal/auth/workspaces/{workspaceId}/access")
        ResponseEntity<?> workspaceAccess(@PathVariable UUID workspaceId, HttpServletRequest request) {
            return endpoints.decide(request, workspaceId);
        }

        @GetMapping(SplitRuntimeEndpoints.AUTH_WORKSPACES_PATH)
        ResponseEntity<?> workspaces(HttpServletRequest request) {
            return endpoints.listActorWorkspaces(request);
        }

        @GetMapping("/internal/auth/workspaces/{workspaceId}/members/{userIds}")
        ResponseEntity<?> members(@PathVariable UUID workspaceId, @PathVariable List<UUID> userIds,
                HttpServletRequest request) {
            return endpoints.checkMembership(request, workspaceId, userIds);
        }
    }

    /** Stand-in until service-auth serves the real Auth controllers (T-085 8.5). */
    @RestController
    static final class InterimAuth {
        private final SplitRuntimeEndpoints endpoints;

        InterimAuth(SplitRuntimeEndpoints endpoints) {
            this.endpoints = endpoints;
        }

        @GetMapping("/api/v1/auth/providers")
        ResponseEntity<?> providers() {
            return endpoints.authProviders();
        }

        @GetMapping("/api/v1/auth/me")
        ResponseEntity<?> me(HttpServletRequest request) {
            return endpoints.authMe(request);
        }
    }

    /** Stand-in until service-board serves the real Board controllers (T-085 8.6). */
    @RestController
    static final class InterimBoard {
        private final SplitRuntimeEndpoints endpoints;

        InterimBoard(SplitRuntimeEndpoints endpoints) {
            this.endpoints = endpoints;
        }

        @GetMapping("/api/v1/workspaces/{workspaceId}/boards")
        ResponseEntity<?> boards(@PathVariable UUID workspaceId, HttpServletRequest request) {
            return endpoints.workspaceBoards(workspaceId, request);
        }

        @PostMapping("/api/v1/columns/{columnId}/tasks")
        ResponseEntity<?> createTask(@PathVariable UUID columnId,
                @RequestBody SplitRuntimeEndpoints.CreateTaskPayload body, HttpServletRequest request) {
            return endpoints.createTask(columnId, body, request);
        }

        @PatchMapping("/api/v1/tasks/{taskId}/move")
        ResponseEntity<?> moveTask(@PathVariable UUID taskId,
                @RequestBody SplitRuntimeEndpoints.MoveTaskPayload body, HttpServletRequest request) {
            return endpoints.moveTask(taskId, body, request);
        }
    }
}
