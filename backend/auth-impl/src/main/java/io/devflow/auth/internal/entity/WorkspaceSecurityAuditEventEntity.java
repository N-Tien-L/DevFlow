package io.devflow.auth.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Auth-owned, privacy-safe workspace security audit row (T-064). Stores only enum names, opaque UUIDs and
 * changed field names: never emails, names, tokens, IPs or before/after values.
 */
@Entity
@Table(name = "workspace_security_audit_events")
public class WorkspaceSecurityAuditEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "action", nullable = false, length = 64, updatable = false)
    private String action;

    @Column(name = "resource_type", nullable = false, length = 32, updatable = false)
    private String resourceType;

    @Column(name = "resource_id", updatable = false)
    private UUID resourceId;

    @Column(name = "actor_kind", nullable = false, length = 32)
    private String actorKind;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "subject_id")
    private UUID subjectId;

    @Column(name = "changed_fields", columnDefinition = "text")
    private String changedFields;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WorkspaceSecurityAuditEventEntity() {
        // Required by JPA
    }

    public WorkspaceSecurityAuditEventEntity(
            UUID workspaceId,
            String action,
            String resourceType,
            UUID resourceId,
            String actorKind,
            UUID actorId,
            UUID subjectId,
            String changedFields,
            Instant createdAt) {
        this.workspaceId = workspaceId;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.actorKind = actorKind;
        this.actorId = actorId;
        this.subjectId = subjectId;
        this.changedFields = changedFields;
        this.createdAt = createdAt;
    }

    @PrePersist
    void ensureCreatedAt() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getAction() {
        return action;
    }

    public String getResourceType() {
        return resourceType;
    }

    public UUID getResourceId() {
        return resourceId;
    }

    public String getActorKind() {
        return actorKind;
    }

    public UUID getActorId() {
        return actorId;
    }

    public void setActorId(UUID actorId) {
        this.actorId = actorId;
    }

    public UUID getSubjectId() {
        return subjectId;
    }

    public void setSubjectId(UUID subjectId) {
        this.subjectId = subjectId;
    }

    public String getChangedFields() {
        return changedFields;
    }

    public void setActorKind(String actorKind) {
        this.actorKind = actorKind;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
