package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.support.AuthMetrics;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class MfaCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(MfaCleanupJob.class);
    private static final Duration ATTEMPT_WINDOW = Duration.ofMinutes(15);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final AuthMetrics metrics;
    private final Clock clock;

    public MfaCleanupJob(JdbcTemplate jdbc, PlatformTransactionManager transactionManager, AuthMetrics metrics,
                         Clock clock) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.metrics = metrics;
        this.clock = clock;
    }

    @Scheduled(cron = "${devflow.auth.mfa-purge-cron:0 45 3 * * *}", zone = "UTC")
    public void purge() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        PurgeCounts counts;
        try {
            counts = transaction.execute(status -> deleteExpired(now));
        } catch (DataAccessException | TransactionException failure) {
            metrics.cleanupFailed("mfa");
            log.warn("MFA cleanup failed");
            return;
        }

        metrics.purged("mfa_enrollment", counts.enrollments());
        metrics.purged("mfa_challenge", counts.challenges());
        metrics.purged("mfa_verification_attempt", counts.attempts());
        metrics.purged("session_family", counts.families());
        if (counts.enrollments() + counts.challenges() + counts.attempts() + counts.families() > 0) {
            log.info("MFA cleanup removed {} enrollments, {} challenges, {} attempts and {} empty session families",
                    counts.enrollments(), counts.challenges(), counts.attempts(), counts.families());
        }
    }

    private PurgeCounts deleteExpired(Instant now) {
        Timestamp expiryCutoff = Timestamp.from(now);
        int enrollments = jdbc.update("DELETE FROM auth_mfa_enrollments WHERE expires_at <= ?", expiryCutoff);
        int challenges = jdbc.update("DELETE FROM auth_mfa_challenges WHERE expires_at <= ?", expiryCutoff);
        int attempts = jdbc.update("DELETE FROM auth_mfa_verification_attempts WHERE attempted_at <= ?",
                Timestamp.from(now.minus(ATTEMPT_WINDOW)));

        // Keep the ownership key as long as any refresh row or step-up state references it.
        // The foreign keys protect references created by concurrent writers.
        int families = jdbc.update("""
                DELETE FROM auth_session_families AS family
                WHERE NOT EXISTS (SELECT 1 FROM refresh_tokens WHERE family_id = family.id)
                  AND NOT EXISTS (SELECT 1 FROM auth_mfa_enrollments WHERE family_id = family.id)
                  AND NOT EXISTS (SELECT 1 FROM oauth_flows WHERE family_id = family.id)
                  AND NOT EXISTS (SELECT 1 FROM verification_tokens WHERE family_id = family.id)
                """);
        return new PurgeCounts(enrollments, challenges, attempts, families);
    }

    private record PurgeCounts(int enrollments, int challenges, int attempts, int families) {}
}
