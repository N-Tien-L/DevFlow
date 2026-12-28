package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.PatchWorkspaceSettingsRequest;
import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.exception.InvalidFieldException;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import io.devflow.auth.internal.support.WorkspaceNameSanitizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Workspace administrative settings (T-064): atomic name and default-board updates. Board is asked before the write
 * transaction starts, so a slow or missing Board never holds a row lock.
 */
@Service
public class WorkspaceSettingsService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceSettingsService.class);
    private static final String INVALID_BOARD = "Select an active board that belongs to this workspace.";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final WorkspaceAccessService workspaceAccess;
    private final WorkspaceLifecycleLock workspaceLifecycleLock;
    private final RateLimiterService rateLimiterService;
    private final DefaultBoardCheck defaultBoard;
    private final WorkspaceAuditWriter auditWriter;
    private final TransactionOperations transactions;

    public WorkspaceSettingsService(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository,
            WorkspaceAccessService workspaceAccess,
            WorkspaceLifecycleLock workspaceLifecycleLock,
            RateLimiterService rateLimiterService,
            DefaultBoardCheck defaultBoard,
            WorkspaceAuditWriter auditWriter,
            TransactionOperations transactions) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.workspaceAccess = workspaceAccess;
        this.workspaceLifecycleLock = workspaceLifecycleLock;
        this.rateLimiterService = rateLimiterService;
        this.defaultBoard = defaultBoard;
        this.auditWriter = auditWriter;
        this.transactions = transactions;
    }

    /**
     * Updates the name, the default board or both.
     *
     * @throws DefaultBoardCheck.BoardUnavailableException a default board was sent and Board cannot confirm it;
     *                                                     nothing is saved
     */
    public WorkspaceSettingsResponse patchSettings(
            UUID actorId, UUID workspaceId, PatchWorkspaceSettingsRequest request) {
        rateLimiterService.checkRateLimit(RateLimitProperties.WORKSPACE_SETTINGS_WRITE, actorId.toString());
        if (!request.hasName() && !request.hasDefaultBoardId()) {
            throw new InvalidFieldException("body", "At least one of name or defaultBoardId is required.");
        }
        UUID newDefault = request.hasDefaultBoardId() ? request.getDefaultBoardId() : null;
        if (newDefault != null) {
            // Someone who may not change this workspace learns nothing about its boards. Checked again under lock.
            workspaceAccess.requireAdminAccess(actorId, workspaceId);
            normalizedName(request);
            if (!defaultBoard.isActiveBoard(workspaceId, newDefault)) {
                throw new InvalidFieldException("defaultBoardId", INVALID_BOARD);
            }
        }

        WorkspaceEntity workspace = transactions.execute(status -> update(actorId, workspaceId, request));
        UUID effective = newDefault != null
                ? newDefault
                : defaultBoard.visibleDefault(workspaceId, workspace.getDefaultBoardId());
        log.debug("Workspace settings read/updated for workspace {}", workspaceId);
        return new WorkspaceSettingsResponse(
                workspace.getId(), workspace.getName(), workspace.getSlug(), effective);
    }

    private WorkspaceEntity update(UUID actorId, UUID workspaceId, PatchWorkspaceSettingsRequest request) {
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

        String name = normalizedName(request);
        // In alphabetical order, as the audit row stores them.
        List<String> changedFields = new ArrayList<>();
        if (request.hasDefaultBoardId()
                && !Objects.equals(request.getDefaultBoardId(), workspace.getDefaultBoardId())) {
            workspace.setDefaultBoardId(request.getDefaultBoardId());
            changedFields.add("defaultBoardId");
        }
        if (name != null && !name.equals(workspace.getName())) {
            workspace.setName(name);
            changedFields.add("name");
        }
        if (!changedFields.isEmpty()) {
            auditWriter.record(workspaceId, WorkspaceAuditWriter.WORKSPACE_SETTINGS_UPDATED,
                    "WORKSPACE", workspaceId, actorId, null, changedFields);
        }
        return workspace;
    }

    /** The name to save, or {@code null} when the request has none. */
    private static String normalizedName(PatchWorkspaceSettingsRequest request) {
        if (!request.hasName()) {
            return null;
        }
        String name = WorkspaceNameSanitizer.normalize(request.getName());
        if (name == null) {
            throw new InvalidFieldException("name", "Workspace name must contain 1-100 visible characters.");
        }
        return name;
    }
}
