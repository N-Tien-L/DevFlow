package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.entity.WorkspaceMemberEntity;
import io.devflow.auth.internal.entity.WorkspaceRole;
import io.devflow.auth.internal.exception.WorkspacePermissionDeniedException;
import io.devflow.auth.internal.repository.WorkspaceMemberRepository;
import io.devflow.auth.internal.repository.WorkspaceRepository;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Live workspace authority checks (T-064). Never trusts caller-supplied or cached roles.
 */
@Component
public class WorkspaceAccessService {

    public static final String DENIED_MESSAGE = "You do not have permission to access this workspace.";

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository workspaceMemberRepository;

    public WorkspaceAccessService(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository workspaceMemberRepository) {
        this.workspaceRepository = workspaceRepository;
        this.workspaceMemberRepository = workspaceMemberRepository;
    }

    /** OWNER with matching {@code workspaces.owner_id}, or ADMIN membership. */
    public void requireAdminAccess(UUID actorId, UUID workspaceId) {
        UUID ownerId = workspaceRepository.findOwnerIdById(workspaceId).orElse(null);
        if (ownerId == null) {
            throw denied();
        }
        WorkspaceMemberEntity membership = workspaceMemberRepository
                .findByWorkspaceIdAndUserId(workspaceId, actorId)
                .orElse(null);
        if (!isAdminOrOwner(actorId, ownerId, membership)) {
            throw denied();
        }
    }

    /** Live OWNER membership with matching {@code workspaces.owner_id}. */
    public void requireOwnerAccess(UUID actorId, UUID workspaceId) {
        UUID ownerId = workspaceRepository.findOwnerIdById(workspaceId).orElse(null);
        if (ownerId == null) {
            throw denied();
        }
        WorkspaceMemberEntity membership = workspaceMemberRepository
                .findByWorkspaceIdAndUserId(workspaceId, actorId)
                .orElse(null);
        if (!isOwner(actorId, ownerId, membership)) {
            throw denied();
        }
    }

    public static boolean isAdminOrOwner(UUID actorId, UUID ownerId, WorkspaceMemberEntity membership) {
        if (membership == null) {
            return false;
        }
        WorkspaceRole role = membership.getRole();
        if (role == WorkspaceRole.ADMIN) {
            return true;
        }
        return role == WorkspaceRole.OWNER && actorId != null && actorId.equals(ownerId);
    }

    public static boolean isOwner(UUID actorId, UUID ownerId, WorkspaceMemberEntity membership) {
        return membership != null
                && membership.getRole() == WorkspaceRole.OWNER
                && actorId != null
                && actorId.equals(ownerId);
    }

    public static WorkspacePermissionDeniedException denied() {
        return new WorkspacePermissionDeniedException(DENIED_MESSAGE);
    }
}
