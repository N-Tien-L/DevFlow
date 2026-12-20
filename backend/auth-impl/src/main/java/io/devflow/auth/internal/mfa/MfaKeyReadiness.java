package io.devflow.auth.internal.mfa;

import io.devflow.auth.internal.support.AuthMetrics;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.availability.ApplicationAvailabilityBean;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.AvailabilityState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Adds the configured and stored MFA key coverage checks to Boot readiness. */
@Component
public class MfaKeyReadiness extends ApplicationAvailabilityBean {

    private static final Logger log = LoggerFactory.getLogger(MfaKeyReadiness.class);
    private static final String ACTIVE_KEYS = "SELECT DISTINCT key_id FROM auth_mfa_factors";

    private final MfaSeedProtection seeds;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final AuthMetrics metrics;
    private final boolean flywayEnabled;
    private volatile boolean storedKeysReady;

    MfaKeyReadiness(MfaSeedProtection seeds, JdbcTemplate jdbc, Clock clock, AuthMetrics metrics,
                    @Value("${spring.flyway.enabled:true}") boolean flywayEnabled) {
        this.seeds = seeds;
        this.jdbc = jdbc;
        this.clock = clock;
        this.metrics = metrics;
        this.flywayEnabled = flywayEnabled;
    }

    @Override
    public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
        // Boot publishes ACCEPTING_TRAFFIC after database initialization and application runners.
        if (event.getState() == ReadinessState.ACCEPTING_TRAFFIC) {
            refreshStoredKeys();
        }
        super.onApplicationEvent(event);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void refreshWhileRunning() {
        if (super.getState(ReadinessState.class) == ReadinessState.ACCEPTING_TRAFFIC) {
            refreshStoredKeys();
        }
    }

    private void refreshStoredKeys() {
        if (!seeds.isReady()) {
            return;
        }
        try {
            storedKeysReady = storedKeyIds().stream().allMatch(seeds::hasKey);
            if (!storedKeysReady) {
                reportFailure("stored_key_unavailable");
            }
        } catch (DataAccessException failure) {
            storedKeysReady = false;
            reportFailure("stored_key_check_failed");
        }
    }

    private List<String> storedKeyIds() {
        try {
            return jdbc.queryForList("""
                    SELECT key_id FROM auth_mfa_factors
                    UNION
                    SELECT key_id FROM auth_mfa_enrollments WHERE expires_at > ?
                    """, String.class, Timestamp.from(clock.instant()));
        } catch (BadSqlGrammarException failure) {
            // H2 slices with only Hibernate's entities have no enrollment table.
            var sql = failure.getSQLException();
            if (!flywayEnabled && sql != null && "42S02".equals(sql.getSQLState())) {
                return jdbc.queryForList(ACTIVE_KEYS, String.class);
            }
            throw failure;
        }
    }

    private void reportFailure(String outcome) {
        log.warn("MFA readiness check failed outcome={}", outcome);
        metrics.mfaSeedProtectionFailure(outcome);
    }

    public boolean isMfaReady() {
        return seeds.isReady() && storedKeysReady;
    }

    @Override
    public <S extends AvailabilityState> S getState(Class<S> stateType) {
        if (stateType == ReadinessState.class && !isMfaReady()) {
            return stateType.cast(ReadinessState.REFUSING_TRAFFIC);
        }
        return super.getState(stateType);
    }
}
