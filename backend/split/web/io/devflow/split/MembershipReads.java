package io.devflow.split;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Auth-owned membership facts behind the private decision routes. Implemented by service-auth. */
interface MembershipReads {
    /** OWNER, ADMIN or MEMBER; empty when the user is not a member. */
    Optional<String> role(UUID userId, UUID workspaceId);

    List<WorkspaceItem> workspaces(UUID userId);

    /** Those of the given users who are active members of the workspace. */
    Set<UUID> members(UUID workspaceId, List<UUID> userIds);

    /** Active member display names. Empty optional means the actor no longer belongs to the workspace. */
    default Optional<Map<UUID, String>> memberNames(UUID actorId, UUID workspaceId, List<UUID> userIds) {
        throw new UnsupportedOperationException("Member names lookup unavailable");
    }

    record WorkspaceItem(UUID id, String name, String role) {
    }
}
