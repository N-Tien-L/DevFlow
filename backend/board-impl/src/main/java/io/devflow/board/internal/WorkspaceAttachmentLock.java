package io.devflow.board.internal;

import java.util.Locale;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Per-workspace PostgreSQL transaction-scoped advisory lock serializing attachment quota reservations
 * and workspace GDPR cleanup across multiple boards in the same workspace (T-067).
 *
 * <p>Lock order across Board writes: {@link UserWriteLock} -> {@code WorkspaceAttachmentLock} -> Board row lock.
 * Uses a distinct advisory lock class ({@code 0x7067}) so it never collides with {@link UserWriteLock} ({@code 0x7009}).
 * On H2 (no advisory locks), this is a no-op; multi-board concurrency atomicity is verified on PostgreSQL 17.
 */
@Component
class WorkspaceAttachmentLock {

    static final int LOCK_CLASS = 0x7067;

    private static final Logger log = LoggerFactory.getLogger(WorkspaceAttachmentLock.class);

    private final JdbcTemplate jdbc;
    private volatile Boolean supported;

    WorkspaceAttachmentLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lock(UUID workspaceId) {
        if (workspaceId != null && isSupported()) {
            jdbc.query("select pg_advisory_xact_lock(?, ?)", resultSet -> null, LOCK_CLASS, workspaceId.hashCode());
        }
    }

    private boolean isSupported() {
        Boolean value = supported;
        if (value == null) {
            String product = jdbc.execute((ConnectionCallback<String>) connection ->
                    connection.getMetaData().getDatabaseProductName());
            value = product != null && product.toLowerCase(Locale.ROOT).contains("postgres");
            if (!value) {
                log.warn("Per-workspace attachment advisory lock disabled: {} has no advisory locks", product);
            }
            supported = value;
        }
        return value;
    }
}
