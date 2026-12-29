package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
public class WorkspaceSettingsReader {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final RateLimiterService rateLimiterService;
    private final DefaultBoardCheck defaultBoard;
    private final TransactionOperations transactions;

    public WorkspaceSettingsReader(WorkspaceRepository workspaceRepository,
                                   WorkspaceMemberRepository workspaceMemberRepository,
                                   RateLimiterService rateLimiterService,
                                   DefaultBoardCheck defaultBoard,
                                   TransactionOperations transactions) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.rateLimiterService = rateLimiterService;
        this.defaultBoard = defaultBoard;
        this.transactions = transactions;
    }

    public WorkspaceSettingsResponse getSettings(UUID actorId, UUID workspaceId) {
        rateLimiterService.checkRateLimit(RateLimitProperties.WORKSPACE_SETTINGS_READ, actorId.toString());
        WorkspaceEntity workspace = transactions.execute(status -> readAsAdmin(actorId, workspaceId));
        return new WorkspaceSettingsResponse(workspace.getId(), workspace.getName(), workspace.getSlug(),
                defaultBoard.visibleDefault(workspaceId, workspace.getDefaultBoardId()));
    }

    private WorkspaceEntity readAsAdmin(UUID actorId, UUID workspaceId) {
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
        return workspace;
    }
}
