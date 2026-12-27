package io.devflow.auth.internal.workspace;

import io.devflow.auth.api.WorkspaceSettingsResponse;
import io.devflow.auth.internal.entity.WorkspaceEntity;
import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import io.devflow.auth.internal.security.RateLimitProperties;
import io.devflow.auth.internal.security.RateLimiterService;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspaceSettingsReader {

    /** Available in the monolith. The split owner has no local board lookup. */
    public interface DefaultBoardResolver {
        UUID resolve(UUID workspaceId, UUID boardId);
    }

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;
    private final RateLimiterService rateLimiterService;
    private final ObjectProvider<DefaultBoardResolver> defaultBoard;

    public WorkspaceSettingsReader(WorkspaceRepository workspaceRepository,
                                   WorkspaceMemberRepository workspaceMemberRepository,
                                   RateLimiterService rateLimiterService,
                                   ObjectProvider<DefaultBoardResolver> defaultBoard) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
        this.rateLimiterService = rateLimiterService;
        this.defaultBoard = defaultBoard;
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
        DefaultBoardResolver resolver = defaultBoard.getIfAvailable();
        UUID effective = resolver == null ? null : resolver.resolve(workspaceId, workspace.getDefaultBoardId());
        return new WorkspaceSettingsResponse(
                workspace.getId(), workspace.getName(), workspace.getSlug(), effective);
    }
}
