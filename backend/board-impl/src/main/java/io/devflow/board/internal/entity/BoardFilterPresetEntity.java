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
 * Board-owned saved filter preset (T-068).
 *
 * <p>{@code ownerUserId} is a soft reference to Auth's user table. When an account is deleted,
 * personal ({@link FilterPresetScope#USER}) presets are removed and shared
 * ({@link FilterPresetScope#BOARD}) presets have their creator anonymized to {@code DeletedUser.ID}.
 */
@Entity
@Table(name = "board_filter_presets")
@EntityListeners(AuditingEntityListener.class)
public class BoardFilterPresetEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "owner_user_id", nullable = false)
    private UUID ownerUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope", nullable = false, length = 16)
    private FilterPresetScope scope = FilterPresetScope.USER;

    @Column(name = "name", nullable = false, length = 80)
    private String name;

    @Column(name = "criteria_json", nullable = false, columnDefinition = "text")
    private String criteriaJson;

    @CreatedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected BoardFilterPresetEntity() {
        // Required by JPA.
    }

    public BoardFilterPresetEntity(
            UUID boardId,
            UUID ownerUserId,
            FilterPresetScope scope,
            String name,
            String criteriaJson) {
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.ownerUserId = Objects.requireNonNull(ownerUserId, "ownerUserId must not be null");
        this.scope = Objects.requireNonNull(scope, "scope must not be null");
        this.name = Objects.requireNonNull(name, "name must not be null");
        this.criteriaJson = Objects.requireNonNull(criteriaJson, "criteriaJson must not be null");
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

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public FilterPresetScope getScope() {
        return scope;
    }

    public String getName() {
        return name;
    }

    public String getCriteriaJson() {
        return criteriaJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
