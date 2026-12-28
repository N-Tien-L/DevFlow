package io.devflow.notification.internal;

import static io.devflow.notification.internal.NotificationPreferenceStore.timestamp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Purges revoked mobile push device tokens past {@code devflow.notification.push.revoked-retention-days}. */
@Component
public class NotificationDeviceCleanup {
    private static final Logger log = LoggerFactory.getLogger(NotificationDeviceCleanup.class);

    private final JdbcTemplate jdbc;
    private final NotificationPushProperties pushProperties;
    private final NotificationProperties notificationProperties;
    private final TransactionTemplate transaction;
    private final Clock clock;

    NotificationDeviceCleanup(JdbcTemplate jdbc, NotificationPushProperties pushProperties,
            NotificationProperties notificationProperties, PlatformTransactionManager transactionManager,
            Clock clock) {
        this.jdbc = jdbc;
        this.pushProperties = pushProperties;
        this.notificationProperties = notificationProperties;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @Scheduled(cron = "${devflow.notification.push.cleanup-cron:0 50 3 * * *}", zone = "UTC")
    public void purgeRevoked() {
        Instant cutoff = clock.instant().minus(Duration.ofDays(pushProperties.getRevokedRetentionDays()));
        int batchSize = notificationProperties.getCleanupBatchSize();
        try {
            for (int batch = 0; batch < notificationProperties.getCleanupMaxBatches(); batch++) {
                Integer deleted = transaction.execute(status -> jdbc.update("""
                        DELETE FROM notification_device_tokens WHERE id IN (
                            SELECT id FROM notification_device_tokens
                            WHERE revoked_at IS NOT NULL AND revoked_at < ?
                            ORDER BY revoked_at, id LIMIT ?)
                        """, timestamp(cutoff), batchSize));
                if (deleted == null || deleted < batchSize) {
                    break;
                }
            }
        } catch (RuntimeException exception) {
            log.error("Notification device token cleanup failed exceptionType={}",
                    exception.getClass().getSimpleName());
        }
    }
}
