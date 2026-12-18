package io.devflow.auth.internal.workspace;

import io.devflow.auth.internal.support.UuidOrder;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Auth-owned per-workspace PostgreSQL transaction-scoped advisory lifecycle lock (T-064).
 *
 * <p>Lock class is {@code 0x7064}, distinct from {@code UserWriteLock} ({@code 0x7009}) and Board's
 * {@code WorkspaceAttachmentLock} ({@code 0x7067}). Shared locks fence Auth workspace mutations and all
 * module workspace writers (Pattern C); exclusive locks fence explicit workspace deletion and account
 * deletion. On H2 (no advisory locks) this is a no-op; PostgreSQL concurrency is verified separately.
 */
@Component
public class WorkspaceLifecycleLock {

    public static final int LOCK_CLASS = 0x7064;

    private static final Logger log = LoggerFactory.getLogger(WorkspaceLifecycleLock.class);

    private final JdbcTemplate jdbc;
    private volatile Boolean supported;

    public WorkspaceLifecycleLock(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void lockShared(UUID workspaceId) {
        lock("select pg_advisory_xact_lock_shared(?, ?)", workspaceId);
    }

    public void lockExclusive(UUID workspaceId) {
        lock("select pg_advisory_xact_lock(?, ?)", workspaceId);
    }

    /** Locks owned workspaces exclusively and other affected workspaces in shared mode, ordered by UUID. */
    public void lockForAccountDeletion(Collection<UUID> ownedWorkspaceIds, Collection<UUID> otherWorkspaceIds) {
        Set<UUID> ordered = new TreeSet<>(UuidOrder.COMPARATOR);
        ordered.addAll(ownedWorkspaceIds);
        ordered.addAll(otherWorkspaceIds);
        Set<Integer> exclusiveKeys = ownedWorkspaceIds.stream().map(UUID::hashCode).collect(Collectors.toSet());
        Set<Integer> acquiredKeys = new HashSet<>();
        for (UUID workspaceId : ordered) {
            int key = workspaceId.hashCode();
            if (acquiredKeys.add(key)) {
                // Take the strongest mode on the first occurrence of a key, including hash collisions.
                if (exclusiveKeys.contains(key)) {
                    lockExclusive(workspaceId);
                } else {
                    lockShared(workspaceId);
                }
            }
        }
    }

    /** Exclusive locks for multiple workspaces, acquired in ascending workspace-id order to prevent deadlocks. */
    public void lockExclusiveAll(Collection<UUID> workspaceIds) {
        if (workspaceIds == null) {
            return;
        }
        workspaceIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .sorted(UuidOrder.COMPARATOR)
                .forEach(this::lockExclusive);
    }

    public void lockSharedAll(Collection<UUID> workspaceIds) {
        if (workspaceIds == null) {
            return;
        }
        workspaceIds.stream()
                .filter(java.util.Objects::nonNull)
                .distinct()
                .sorted(UuidOrder.COMPARATOR)
                .forEach(this::lockShared);
    }

    private void lock(String sql, UUID workspaceId) {
        if (workspaceId != null && isSupported()) {
            jdbc.query(sql, resultSet -> null, LOCK_CLASS, workspaceId.hashCode());
        }
    }

    private boolean isSupported() {
        Boolean value = supported;
        if (value == null) {
            String product = jdbc.execute((ConnectionCallback<String>) connection ->
                    connection.getMetaData().getDatabaseProductName());
            value = product != null && product.toLowerCase(Locale.ROOT).contains("postgres");
            if (!value) {
                log.debug("Workspace lifecycle advisory lock disabled: {} has no advisory locks", product);
            }
            supported = value;
        }
        return value;
    }
}
