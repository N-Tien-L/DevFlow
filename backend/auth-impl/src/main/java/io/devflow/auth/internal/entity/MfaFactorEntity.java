package io.devflow.auth.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "auth_mfa_factors")
public class MfaFactorEntity {

    @Id
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "encrypted_seed", nullable = false)
    private byte[] encryptedSeed;

    @Column(name = "key_id", nullable = false, length = 128)
    private String keyId;

    @Column(name = "activated_at", nullable = false)
    private Instant activatedAt;

    @Column(name = "last_accepted_step", nullable = false)
    private long lastAcceptedStep;

    protected MfaFactorEntity() {}
}
