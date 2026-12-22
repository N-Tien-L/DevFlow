package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.PatchWorkspaceSettingsRequest;
import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.exception.InvalidFieldException;
import io.devflow.auth.internal.exception.WorkspacePermissionDeniedException;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.support.WorkspaceNameSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workspace administrative settings (T-064): live OWNER/ADMIN reads and atomic name/default-board updates.
 */
@Service
public class WorkspaceSettingsService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceSettingsService.class);
    private static final String INVALID_BOARD = "Select an active board that belongs to this workspace.";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceLifecycleLock workspaceLifecycleLock;
    private final RateLimiterService rateLimiterService;
    private final BoardApi boardApi;
    private final WorkspaceAuditWriter auditWriter;

    public WorkspaceSettingsService(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository,
            WorkspaceLifecycleLock workspaceLifecycleLock,
            RateLimiterService rateLimiterService,
            BoardApi boardApi,
            WorkspaceAuditWriter auditWriter) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.workspaceLifecycleLock = workspaceLifecycleLock;
        this.rateLimiterService = rateLimiterService;
        this.boardApi = boardApi;
        this.auditWriter = auditWriter;
    }

    @Transactional(readOnly = true)
    public WorkspaceSettingsResponse getSettings(UUID actorId, UUID workspaceId) {
        rateLimiterService.checkRateLimit(RateLimitProperties.WORKSPACE_SETTINGS_READ, actorId.toString());
        WorkspaceEntity workspace = workspaceRepository.findById(workspaceId)
                .orElseThrow(WorkspaceAccessService::denied);
        UUID ownerId = workspaceRepository.findOwnerIdById(workspaceId)
                .orElseThrow(WorkspaceAccessService::denied);
        WorkspaceMemberEntity membership = workspaceMemberRepository
                .findByWorkspaceIdAndUserId(workspaceId, actorId)
                .orElseThrow(WorkspaceAccessService::denied);
        if (!WorkspaceAccessService.isAdminOrOwner(actorId, ownerId, membership)) {
            throw WorkspaceAccessService.denied();
        }
        UUID effective = effectiveDefaultBoardId(workspaceId, workspace.getDefaultBoardId(), null);
        return new WorkspaceSettingsResponse(
                workspace.getId(), workspace.getName(), workspace.getSlug(), effective);
    }

    @Transactional
    public WorkspaceSettingsResponse patchSettings(
            UUID actorId, UUID workspaceId, PatchWorkspaceSettingsRequest request) {
        rateLimiterService.checkRateLimit(RateLimitProperties.WORKSPACE_SETTINGS_WRITE, actorId.toString());
        if (!request.hasName() && !request.hasDefaultBoardId()) {
            throw new InvalidFieldException("body", "At least one of name or defaultBoardId is required.");
        }

        // Lock order: shared lifecycle lock (level 2) -> workspaces row -> workspace_members row (level 3).
        workspaceLifecycleLock.lockShared(workspaceId);
        WorkspaceEntity workspace = workspaceRepository.findByIdForUpdate(workspaceId)
                .orElseThrow(WorkspaceAccessService::denied);
        WorkspaceMemberEntity membership = workspaceMemberRepository
                .findByWorkspaceIdAndUserIdForUpdate(workspaceId, actorId)
                .orElseThrow(WorkspaceAccessService::denied);
        if (!WorkspaceAccessService.isAdminOrOwner(actorId, workspace.getOwner().getId(), membership)) {
            throw WorkspaceAccessService.denied();
        }

        String normalizedName = null;
        boolean nameChanged = false;
        if (request.hasName()) {
            normalizedName = WorkspaceNameSanitizer.normalize(request.getName());
            if (normalizedName == null) {
                throw new InvalidFieldException("name", "Workspace name must contain 1-100 visible characters.");
            }
            nameChanged = !normalizedName.equals(workspace.getName());
        }

        UUID requestedDefault = workspace.getDefaultBoardId();
        boolean boardChanged = false;
        BoardSummary validatedBoard = null;
        if (request.hasDefaultBoardId()) {
            UUID candidate = request.getDefaultBoardId();
            if (candidate == null) {
                boardChanged = workspace.getDefaultBoardId() != null;
                requestedDefault = null;
            } else {
                validatedBoard = validateBoard(workspaceId, candidate);
                boardChanged = !candidate.equals(workspace.getDefaultBoardId());
                requestedDefault = candidate;
            }
        }

        List<String> changedFields = new ArrayList<>();
        if (nameChanged) {
            changedFields.add("name");
        }
        if (boardChanged) {
            changedFields.add("defaultBoardId");
        }
        if (!changedFields.isEmpty()) {
            if (nameChanged) {
                workspace.setName(normalizedName);
            }
            if (boardChanged) {
                workspace.setDefaultBoardId(requestedDefault);
            }
            Collections.sort(changedFields);
            auditWriter.record(workspaceId, WorkspaceAuditWriter.WORKSPACE_SETTINGS_UPDATED,
                    "WORKSPACE", workspaceId, actorId, null, changedFields);
        }

        UUID effective = effectiveDefaultBoardId(workspaceId, workspace.getDefaultBoardId(), validatedBoard);
        log.debug("Workspace settings read/updated for workspace {}", workspaceId);
        return new WorkspaceSettingsResponse(
                workspace.getId(), workspace.getName(), workspace.getSlug(), effective);
    }

    private BoardSummary validateBoard(UUID workspaceId, UUID candidate) {
        Optional<BoardSummary> found = boardApi.findBoard(candidate);
        BoardSummary board = found.orElse(null);
        if (board == null || !workspaceId.equals(board.workspaceId()) || board.archived()) {
            throw new InvalidFieldException("defaultBoardId", INVALID_BOARD);
        }
        return board;
    }

    private UUID effectiveDefaultBoardId(UUID workspaceId, UUID storedDefaultBoardId, BoardSummary prevalidated) {
        if (storedDefaultBoardId == null) {
            return null;
        }
        if (prevalidated != null && storedDefaultBoardId.equals(prevalidated.id())) {
            return prevalidated.id();
        }
        return boardApi.findBoard(storedDefaultBoardId)
                .filter(board -> workspaceId.equals(board.workspaceId()) && !board.archived())
                .map(BoardSummary::id)
                .orElse(null);
    }
}
