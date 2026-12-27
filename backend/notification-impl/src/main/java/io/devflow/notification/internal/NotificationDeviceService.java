package io.devflow.notification.internal;

import io.devflow.notification.api.NotificationDeviceResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Manages mobile push device tokens with shared-device ownership transfer, per-user cap eviction,
 * masked previews, and isolated auto-revocation on {@code DeviceNotRegistered}.
 */
@Service
public class NotificationDeviceService {
    static final String DEVICE_NOT_FOUND = "DEVICE_NOT_FOUND";
    static final String EXPO_TOKEN_REGEX = "^(ExponentPushToken|ExpoPushToken)\\[[A-Za-z0-9\\-_]{8,128}\\]$";
    private static final Pattern EXPO_TOKEN_PATTERN = Pattern.compile(EXPO_TOKEN_REGEX);
    private static final int MAX_DEVICE_NAME_LENGTH = 120;

    private final NotificationDeviceTokenRepository repository;
    private final NotificationPushProperties properties;
    private final TransactionTemplate revokeTransaction;
    private final Clock clock;
    private final Consumer<String> registrationLock;

    @org.springframework.beans.factory.annotation.Autowired
    public NotificationDeviceService(NotificationDeviceTokenRepository repository,
            NotificationPushProperties properties, PlatformTransactionManager transactionManager, Clock clock) {
        this(repository, properties, transactionManager, clock, token -> { });
    }

    /**
     * The split owner serializes registrations of one token, so two users cannot both stay active, and of
     * one user, so that the device cap holds. The token always comes first, which rules out a deadlock.
     */
    NotificationDeviceService(NotificationDeviceTokenRepository repository, NotificationPushProperties properties,
            PlatformTransactionManager transactionManager, Clock clock, Consumer<String> registrationLock) {
        this.registrationLock = registrationLock;
        this.repository = repository;
        this.properties = properties;
        this.clock = clock;
        this.revokeTransaction = new TransactionTemplate(transactionManager);
        this.revokeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public NotificationDeviceResponse register(UUID userId, String token, DevicePlatform platform, String deviceName) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(platform, "platform");
        if (token == null || token.length() > 255 || !EXPO_TOKEN_PATTERN.matcher(token).matches()) {
            throw new NotificationException(400, "Provide a valid Expo push token.");
        }
        String sanitizedName = sanitizeDeviceName(deviceName);
        Instant now = clock.instant();

        registrationLock.accept(token);
        registrationLock.accept("user:" + userId);
        // Prevent cross-account push leaks when a physical device switches signed-in users.
        repository.revokeOtherUsersByToken(token, userId, now);

        NotificationDeviceTokenEntity entity = repository.findByUserIdAndToken(userId, token)
                .map(existing -> {
                    existing.reactivate(platform, sanitizedName, now);
                    return existing;
                })
                .orElseGet(() -> new NotificationDeviceTokenEntity(
                        UUID.randomUUID(), userId, token, platform, sanitizedName, now));
        NotificationDeviceTokenEntity saved = repository.saveAndFlush(entity);

        evictOverflow(userId, saved.getId(), now);
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<NotificationDeviceResponse> list(UUID userId) {
        return repository.findAllByUserIdAndRevokedAtIsNullOrderByLastSeenAtDescIdDesc(userId).stream()
                .map(NotificationDeviceService::toResponse)
                .toList();
    }

    @Transactional
    public void delete(UUID userId, UUID deviceId) {
        if (repository.revokeOwned(deviceId, userId, clock.instant()) == 0) {
            throw new NotificationException(404, DEVICE_NOT_FOUND, "Push device not found.");
        }
    }

    @Transactional(readOnly = true)
    public List<String> findActiveTokens(UUID userId) {
        return repository.findActiveTokensByUserId(userId);
    }

    /** Revokes an unregistered Expo push token in its own short transaction outside any HTTP call. */
    public int revokeByToken(String token) {
        if (token == null || token.isBlank()) {
            return 0;
        }
        Integer updated = revokeTransaction.execute(status -> repository.revokeActiveByToken(token, clock.instant()));
        return updated == null ? 0 : updated;
    }

    private void evictOverflow(UUID userId, UUID keepId, Instant now) {
        int maxDevices = Math.max(1, properties.getMaxDevicesPerUser());
        List<NotificationDeviceTokenEntity> active =
                repository.findAllByUserIdAndRevokedAtIsNullOrderByLastSeenAtAscCreatedAtAscIdAsc(userId);
        int toEvict = active.size() - maxDevices;
        if (toEvict <= 0) {
            return;
        }
        for (NotificationDeviceTokenEntity candidate : active) {
            if (toEvict == 0) {
                break;
            }
            if (candidate.getId().equals(keepId)) {
                continue;
            }
            candidate.revoke(now);
            repository.save(candidate);
            toEvict--;
        }
    }

    static NotificationDeviceResponse toResponse(NotificationDeviceTokenEntity entity) {
        return new NotificationDeviceResponse(
                entity.getId(),
                entity.getPlatform().name(),
                entity.getDeviceName(),
                maskToken(entity.getToken()),
                entity.getCreatedAt(),
                entity.getLastSeenAt());
    }

    static String maskToken(String token) {
        if (token == null || token.isBlank()) {
            return "****";
        }
        int open = token.indexOf('[');
        int close = token.lastIndexOf(']');
        if (open >= 0 && close > open + 1) {
            String prefix = token.substring(0, open + 1);
            String body = token.substring(open + 1, close);
            String suffix = body.length() <= 4 ? body : body.substring(body.length() - 4);
            return prefix + "..." + suffix + "]";
        }
        int keep = Math.min(4, token.length());
        return "..." + token.substring(token.length() - keep);
    }

    static String sanitizeDeviceName(String raw) {
        if (raw == null) {
            return NotificationDeviceTokenEntity.DEFAULT_DEVICE_NAME;
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}<>]", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (cleaned.isEmpty()) {
            return NotificationDeviceTokenEntity.DEFAULT_DEVICE_NAME;
        }
        return cleaned.length() > MAX_DEVICE_NAME_LENGTH
                ? cleaned.substring(0, MAX_DEVICE_NAME_LENGTH).trim()
                : cleaned;
    }
}
