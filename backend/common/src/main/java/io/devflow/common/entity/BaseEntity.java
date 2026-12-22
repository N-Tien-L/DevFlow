package io.devflow.common.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * Base class for all JPA entities in every module: UUID primary key plus audit timestamps.
 *
 * <p>Each module defines its own entities extending this class, in its own {@code -impl}
 * module only — entities are internal models and must never be imported across module
 * boundaries (ARCHITECTURE.md Sections 3, 6 and 10). Cross-module data exchange uses the
 * events in {@link io.devflow.common.event} or the owning module's {@code -api} interface.
 */
@MappedSuperclass
@EntityListeners(AuditingEntityListener.class)
public abstract class BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(nullable = false, updatable = false)
    private UUID id;

    @CreatedDate
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(nullable = false)
    private Instant updatedAt;

    public UUID getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    protected void touchUpdatedAt(Instant timestamp) {
        if (timestamp != null) {
            this.updatedAt = timestamp;
        }
    }
}
