package io.devflow.split;

import java.util.List;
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

    record WorkspaceItem(UUID id, String name) {
    }
}
