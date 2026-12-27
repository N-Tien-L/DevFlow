package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.security.UserPrincipal;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/workspaces")
public class WorkspaceSettingsReadController {

    private final WorkspaceSettingsReader settings;

    public WorkspaceSettingsReadController(WorkspaceSettingsReader settings) {
        this.settings = settings;
    }

    @GetMapping("/{workspaceId}/settings")
    public ResponseEntity<WorkspaceSettingsResponse> getSettings(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId) {
        return ResponseEntity.ok(settings.getSettings(principal.getId(), workspaceId));
    }
}
