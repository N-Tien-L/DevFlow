package io.devflow.notification.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;

/**
 * Registered mobile Expo Push API device token mapped to {@code notification_device_tokens}.
 *
 * <p>Does not extend {@code BaseEntity} because the table tracks {@code last_seen_at} and {@code revoked_at}
 * instead of {@code updated_at}. Every {@code NOT NULL} column carries both a SQL default and a Java field
 * default for H2 compatibility. {@link #toString()} masks {@link #token} so raw push tokens are never logged.
 */
@Entity
@Table(name = "notification_device_tokens",
        uniqueConstraints = @UniqueConstraint(name = "uq_notification_device_tokens_user_token",
                columnNames = {"user_id", "token"}))
public class NotificationDeviceTokenEntity {
    public static final String DEFAULT_DEVICE_NAME = "Mobile device";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "token", nullable = false, length = 255)
    private String token;

    @Enumerated(EnumType.STRING)
    @Column(name = "platform", nullable = false, length = 16)
    private DevicePlatform platform;

    @ColumnDefault("'Mobile device'")
    @Column(name = "device_name", nullable = false, length = 120)
    private String deviceName = DEFAULT_DEVICE_NAME;

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt = Instant.now();

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected NotificationDeviceTokenEntity() {
        // Required by JPA.
    }

    NotificationDeviceTokenEntity(UUID id, UUID userId, String token, DevicePlatform platform,
            String deviceName, Instant now) {
        this.id = id;
        this.userId = userId;
        this.token = token;
        this.platform = platform;
        this.deviceName = deviceName;
        this.createdAt = now;
        this.lastSeenAt = now;
        this.revokedAt = null;
    }

    void reactivate(DevicePlatform platform, String deviceName, Instant now) {
        this.platform = platform;
        this.deviceName = deviceName;
        this.lastSeenAt = now;
        this.revokedAt = null;
    }

    void revoke(Instant now) {
        if (this.revokedAt == null) {
            this.revokedAt = now;
        }
    }

    boolean isActive() {
        return revokedAt == null;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getToken() {
        return token;
    }

    public DevicePlatform getPlatform() {
        return platform;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    @Override
    public String toString() {
        return "NotificationDeviceTokenEntity[id=" + id
                + ", userId=" + userId
                + ", platform=" + platform
                + ", token=" + NotificationDeviceService.maskToken(token)
                + ", active=" + isActive()
                + "]";
    }
}
