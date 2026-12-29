package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.DeleteWorkspaceRequest;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Confirmed workspace deletion (T-064) for the monolith. Split Auth does not load it: erasure across services is
 * deferred (T-085).
 */
@RestController
@RequestMapping("/api/v1/workspaces")
public class WorkspaceDeletionController {

    private final WorkspaceDeletionService deletionService;

    public WorkspaceDeletionController(WorkspaceDeletionService deletionService) {
        this.deletionService = deletionService;
    }

    @DeleteMapping("/{workspaceId}")
    public ResponseEntity<Void> deleteWorkspace(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId,
            @Valid @RequestBody(required = false) DeleteWorkspaceRequest request) {
        boolean erased = deletionService.deleteWorkspace(principal.getId(), workspaceId,
                request == null ? null : request.confirmationName());
        return erased ? ResponseEntity.noContent().build() : ResponseEntity.accepted().build();
    }
}
