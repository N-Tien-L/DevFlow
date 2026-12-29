package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.domain.Persistable;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * Board-owned task template entity (T-075). Supports both custom admin-managed templates and
 * lazily materialized built-in templates with deterministic UUIDs so recurring tasks can hold a
 * real foreign key to {@code board_task_templates(id)}.
 */
@Entity
@Table(name = "board_task_templates")
@EntityListeners(AuditingEntityListener.class)
public class BoardTaskTemplateEntity implements Persistable<UUID> {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "description_template", columnDefinition = "text")
    private String descriptionTemplate;

    @Enumerated(EnumType.STRING)
    @Column(name = "default_issue_type", nullable = false, length = 20)
    @ColumnDefault("'TASK'")
    private TaskIssueType defaultIssueType = TaskIssueType.TASK;

    @Enumerated(EnumType.STRING)
    @Column(name = "default_priority", nullable = false, length = 20)
    @ColumnDefault("'MEDIUM'")
    private TaskPriority defaultPriority = TaskPriority.MEDIUM;

    @Column(name = "default_story_points")
    private Integer defaultStoryPoints;

    @Column(name = "checklist_items_json", nullable = false, columnDefinition = "text")
    @ColumnDefault("'[]'")
    private String checklistItemsJson = "[]";

    @Column(name = "built_in_key", length = 32)
    private String builtInKey;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @CreatedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Transient
    private boolean newEntity = true;

    protected BoardTaskTemplateEntity() {
        // Required by JPA.
    }

    public BoardTaskTemplateEntity(
            UUID id,
            UUID boardId,
            String name,
            String descriptionTemplate,
            TaskIssueType defaultIssueType,
            TaskPriority defaultPriority,
            Integer defaultStoryPoints,
            String checklistItemsJson,
            String builtInKey,
            UUID createdBy) {
        this.id = id == null ? UUID.randomUUID() : id;
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.descriptionTemplate = descriptionTemplate;
        this.defaultIssueType = defaultIssueType == null ? TaskIssueType.TASK : defaultIssueType;
        this.defaultPriority = defaultPriority == null ? TaskPriority.MEDIUM : defaultPriority;
        this.defaultStoryPoints = defaultStoryPoints;
        this.checklistItemsJson = checklistItemsJson == null ? "[]" : checklistItemsJson;
        this.builtInKey = builtInKey;
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
        this.newEntity = true;
    }

    @PrePersist
    void ensureTimestampsOnInsert() {
        if (id == null) {
            id = UUID.randomUUID();
        }
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
    }

    @PreUpdate
    void touchUpdatedAt() {
        updatedAt = Instant.now();
    }

    @PostLoad
    @PostPersist
    void markPersisted() {
        this.newEntity = false;
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = Objects.requireNonNull(name, "name must not be null");
    }

    public String getDescriptionTemplate() {
        return descriptionTemplate;
    }

    public void setDescriptionTemplate(String descriptionTemplate) {
        this.descriptionTemplate = descriptionTemplate;
    }

    public TaskIssueType getDefaultIssueType() {
        return defaultIssueType;
    }

    public void setDefaultIssueType(TaskIssueType defaultIssueType) {
        this.defaultIssueType = Objects.requireNonNull(defaultIssueType, "defaultIssueType must not be null");
    }

    public TaskPriority getDefaultPriority() {
        return defaultPriority;
    }

    public void setDefaultPriority(TaskPriority defaultPriority) {
        this.defaultPriority = Objects.requireNonNull(defaultPriority, "defaultPriority must not be null");
    }

    public Integer getDefaultStoryPoints() {
        return defaultStoryPoints;
    }

    public void setDefaultStoryPoints(Integer defaultStoryPoints) {
        this.defaultStoryPoints = defaultStoryPoints;
    }

    public String getChecklistItemsJson() {
        return checklistItemsJson;
    }

    public void setChecklistItemsJson(String checklistItemsJson) {
        this.checklistItemsJson = checklistItemsJson == null ? "[]" : checklistItemsJson;
    }

    public String getBuiltInKey() {
        return builtInKey;
    }

    public boolean isBuiltIn() {
        return builtInKey != null;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(UUID createdBy) {
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
