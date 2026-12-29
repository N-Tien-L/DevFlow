package io.devflow.gitci.internal;

import io.devflow.common.event.UserAccountDeletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Takes a deleted account out of the texts about solved CI failures. In the split, Auth calls GitCI for this. */
@Component
class CiResolutionAccountCleanup {
    private final JdbcTemplate jdbc;
    private final CiClusterDatabase database;

    CiResolutionAccountCleanup(JdbcTemplate jdbc, CiClusterDatabase database) {
        this.jdbc = jdbc;
        this.database = database;
    }

    /** Joins the transaction of the deletion. The texts belong to their workspaces and stay. */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void forget(UserAccountDeletedEvent event) {
        // The tests on H2 run without Flyway, so the table is missing there.
        if (!database.postgres()) return;
        jdbc.update("UPDATE ci_failure_resolutions SET confirmed_by=NULL WHERE confirmed_by=?", event.userId());
        jdbc.update("UPDATE ci_failure_resolutions SET approved_by=NULL WHERE approved_by=?", event.userId());
    }
}
