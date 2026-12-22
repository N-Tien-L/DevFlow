package io.devflow.auth.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Minimal 90-day workspace erasure receipt (T-064): no actor, workspace id, name or IP.
 */
@Entity
@Table(name = "workspace_erasure_receipts")
public class WorkspaceErasureReceiptEntity {

    public static final String ACTION_WORKSPACE_DELETED = "WORKSPACE_DELETED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(nullable = false, updatable = false)
    private UUID id;

    @Column(name = "erased_on_utc", nullable = false, updatable = false)
    private LocalDate erasedOnUtc;

    @Column(name = "action", nullable = false, length = 64, updatable = false)
    private String action;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected WorkspaceErasureReceiptEntity() {
        // Required by JPA
    }

    public WorkspaceErasureReceiptEntity(LocalDate erasedOnUtc, String action, Instant expiresAt, Instant createdAt) {
        this.erasedOnUtc = erasedOnUtc;
        this.action = action;
        this.expiresAt = expiresAt;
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

    public LocalDate getErasedOnUtc() {
        return erasedOnUtc;
    }

    public String getAction() {
        return action;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
