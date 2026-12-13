package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/** Board-owned Butler-lite automation rule (T-075); {@code createdBy} is a soft reference to Auth. */
@Entity
@Table(name = "board_automation_rules")
@EntityListeners(AuditingEntityListener.class)
public class BoardAutomationRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "name", nullable = false, length = 120)
    private String name;

    @Column(name = "enabled", nullable = false)
    @ColumnDefault("true")
    private boolean enabled = true;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 40)
    private AutomationTriggerType triggerType;

    @Column(name = "trigger_config_json", nullable = false, columnDefinition = "text")
    @ColumnDefault("'{}'")
    private String triggerConfigJson = "{}";

    @Enumerated(EnumType.STRING)
    @Column(name = "action_type", nullable = false, length = 40)
    private AutomationActionType actionType;

    @Column(name = "action_config_json", nullable = false, columnDefinition = "text")
    @ColumnDefault("'{}'")
    private String actionConfigJson = "{}";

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

    protected BoardAutomationRuleEntity() {
        // Required by JPA.
    }

    public BoardAutomationRuleEntity(
            UUID boardId,
            String name,
            boolean enabled,
            AutomationTriggerType triggerType,
            String triggerConfigJson,
            AutomationActionType actionType,
            String actionConfigJson,
            UUID createdBy) {
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.enabled = enabled;
        this.triggerType = Objects.requireNonNull(triggerType, "triggerType must not be null");
        this.triggerConfigJson = triggerConfigJson == null ? "{}" : triggerConfigJson;
        this.actionType = Objects.requireNonNull(actionType, "actionType must not be null");
        this.actionConfigJson = actionConfigJson == null ? "{}" : actionConfigJson;
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
    }

    @PrePersist
    void ensureTimestampsOnInsert() {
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

    public UUID getId() {
        return id;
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

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public AutomationTriggerType getTriggerType() {
        return triggerType;
    }

    public void setTriggerType(AutomationTriggerType triggerType) {
        this.triggerType = Objects.requireNonNull(triggerType, "triggerType must not be null");
    }

    public String getTriggerConfigJson() {
        return triggerConfigJson;
    }

    public void setTriggerConfigJson(String triggerConfigJson) {
        this.triggerConfigJson = triggerConfigJson == null ? "{}" : triggerConfigJson;
    }

    public AutomationActionType getActionType() {
        return actionType;
    }

    public void setActionType(AutomationActionType actionType) {
        this.actionType = Objects.requireNonNull(actionType, "actionType must not be null");
    }

    public String getActionConfigJson() {
        return actionConfigJson;
    }

    public void setActionConfigJson(String actionConfigJson) {
        this.actionConfigJson = actionConfigJson == null ? "{}" : actionConfigJson;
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
