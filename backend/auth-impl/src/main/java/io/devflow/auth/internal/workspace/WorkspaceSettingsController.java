package io.devflow.auth.internal.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.DeleteWorkspaceRequest;
import io.devflow.auth.api.PatchWorkspaceSettingsRequest;
import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.exception.InvalidFieldException;
import io.devflow.auth.internal.security.UserPrincipal;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.Iterator;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST API for workspace settings and confirmed workspace deletion (T-064). The existing
 * {@code /api/v1/auth} workspace controller is untouched.
 */
@RestController
@RequestMapping("/api/v1/workspaces")
public class WorkspaceSettingsController {

    private static final Set<String> ALLOWED_PATCH_FIELDS = Set.of("name", "defaultBoardId");
    private static final String INVALID_BOARD = "Select an active board that belongs to this workspace.";

    private final WorkspaceSettingsService settingsService;
    private final WorkspaceDeletionService deletionService;
    private final ObjectMapper objectMapper;

    public WorkspaceSettingsController(
            WorkspaceSettingsService settingsService,
            WorkspaceDeletionService deletionService,
            ObjectMapper objectMapper) {
        this.settingsService = settingsService;
        this.deletionService = deletionService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/{workspaceId}/settings")
    public ResponseEntity<WorkspaceSettingsResponse> getSettings(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId) {
        return ResponseEntity.ok(settingsService.getSettings(principal.getId(), workspaceId));
    }

    @PatchMapping("/{workspaceId}")
    public ResponseEntity<WorkspaceSettingsResponse> patchSettings(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId,
            @RequestBody(required = false) String rawBody) {
        PatchWorkspaceSettingsRequest request = parsePatch(rawBody);
        return ResponseEntity.ok(settingsService.patchSettings(principal.getId(), workspaceId, request));
    }

    @DeleteMapping("/{workspaceId}")
    public ResponseEntity<Void> deleteWorkspace(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable("workspaceId") UUID workspaceId,
            @Valid @RequestBody(required = false) DeleteWorkspaceRequest request) {
        deletionService.deleteWorkspace(principal.getId(), workspaceId, request == null ? null : request.confirmationName());
        return ResponseEntity.noContent().build();
    }

    private PatchWorkspaceSettingsRequest parsePatch(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new InvalidFieldException("body", "Request body is required.");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (IOException ex) {
            throw new InvalidFieldException("body", "Request body is malformed.");
        }
        if (root == null || !root.isObject()) {
            throw new InvalidFieldException("body", "Request body must be a JSON object.");
        }
        PatchWorkspaceSettingsRequest request = new PatchWorkspaceSettingsRequest();
        Iterator<String> names = root.fieldNames();
        while (names.hasNext()) {
            String field = names.next();
            if (!ALLOWED_PATCH_FIELDS.contains(field)) {
                throw new InvalidFieldException("body", "Unknown field: " + field);
            }
            JsonNode value = root.get(field);
            if ("name".equals(field)) {
                if (value == null || value.isNull()) {
                    request.setName(null);
                } else if (!value.isTextual()) {
                    throw new InvalidFieldException("name", "Workspace name must be a string.");
                } else {
                    request.setName(value.textValue());
                }
            } else {
                if (value == null || value.isNull()) {
                    request.setDefaultBoardId(null);
                } else if (!value.isTextual()) {
                    throw new InvalidFieldException("defaultBoardId", INVALID_BOARD);
                } else {
                    try {
                        request.setDefaultBoardId(UUID.fromString(value.textValue()));
                    } catch (IllegalArgumentException ex) {
                        throw new InvalidFieldException("defaultBoardId", INVALID_BOARD);
                    }
                }
            }
        }
        if (!request.hasName() && !request.hasDefaultBoardId()) {
            throw new InvalidFieldException("body", "At least one of name or defaultBoardId is required.");
        }
        return request;
    }
}
