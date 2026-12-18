package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.entity.WorkspaceSecurityAuditEventEntity;
import io.devflow.auth.internal.repository.WorkspaceSecurityAuditEventRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Transactional Auth audit writer (T-064). Records only enum names, opaque UUIDs and sorted changed field names
 * in the owning transaction; a persistence failure propagates and rolls the mutation back.
 */
@Component
public class WorkspaceAuditWriter {

    public static final String WORKSPACE_SETTINGS_UPDATED = "WORKSPACE_SETTINGS_UPDATED";
    public static final String WORKSPACE_MEMBER_ROLE_CHANGED = "WORKSPACE_MEMBER_ROLE_CHANGED";
    public static final String WORKSPACE_MEMBER_REMOVED = "WORKSPACE_MEMBER_REMOVED";
    public static final String WORKSPACE_OWNERSHIP_TRANSFERRED = "WORKSPACE_OWNERSHIP_TRANSFERRED";
    public static final String WORKSPACE_INVITATION_CREATED = "WORKSPACE_INVITATION_CREATED";
    public static final String WORKSPACE_INVITATION_REVOKED = "WORKSPACE_INVITATION_REVOKED";
    public static final String WORKSPACE_INVITATION_ACCEPTED = "WORKSPACE_INVITATION_ACCEPTED";

    public static final String ACTOR_USER = "USER";
    public static final String ACTOR_DELETED_USER = "DELETED_USER";

    private final WorkspaceSecurityAuditEventRepository repository;
    private final Clock clock;

    public WorkspaceAuditWriter(WorkspaceSecurityAuditEventRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    public void record(
            UUID workspaceId,
            String action,
            String resourceType,
            UUID resourceId,
            UUID actorId,
            UUID subjectId,
            List<String> changedFields) {
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(resourceType, "resourceType must not be null");
        String fields = changedFields == null || changedFields.isEmpty()
                ? null
                : String.join(",", changedFields.stream()
                        .filter(Objects::nonNull)
                        .map(String::trim)
                        .filter(value -> !value.isEmpty())
                        .distinct()
                        .sorted()
                        .toList());
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.saveAndFlush(new WorkspaceSecurityAuditEventEntity(
                workspaceId,
                action,
                resourceType,
                resourceId,
                ACTOR_USER,
                actorId,
                subjectId,
                fields,
                now));
    }
}
