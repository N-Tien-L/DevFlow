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

/**
 * Board-owned typed custom field definition (T-076).
 *
 * <p>{@code createdBy} is a soft reference to Auth's user table. When an account is deleted,
 * {@code createdBy} is anonymized to {@code DeletedUser.ID}.
 */
@Entity
@Table(name = "board_custom_fields")
@EntityListeners(AuditingEntityListener.class)
public class BoardCustomFieldEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "name", nullable = false, length = 80)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "field_type", nullable = false, length = 16)
    private CustomFieldType fieldType = CustomFieldType.TEXT;

    @Column(name = "options_json", columnDefinition = "text")
    private String optionsJson;

    @ColumnDefault("false")
    @Column(name = "required", nullable = false)
    private boolean required = false;

    @ColumnDefault("0")
    @Column(name = "position", nullable = false)
    private int position = 0;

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

    protected BoardCustomFieldEntity() {
        // Required by JPA.
    }

    public BoardCustomFieldEntity(
            UUID boardId,
            String name,
            CustomFieldType fieldType,
            String optionsJson,
            boolean required,
            int position,
            UUID createdBy) {
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.fieldType = Objects.requireNonNull(fieldType, "fieldType must not be null");
        this.optionsJson = optionsJson;
        this.required = required;
        this.position = position;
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

    public CustomFieldType getFieldType() {
        return fieldType;
    }

    public String getOptionsJson() {
        return optionsJson;
    }

    public void setOptionsJson(String optionsJson) {
        this.optionsJson = optionsJson;
    }

    public boolean isRequired() {
        return required;
    }

    public void setRequired(boolean required) {
        this.required = required;
    }

    public int getPosition() {
        return position;
    }

    public void setPosition(int position) {
        this.position = position;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
