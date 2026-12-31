package io.devflow.notification.internal;

import java.sql.Connection;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Whether the monolith holds alerts about failed runs. It cannot without the tables, as in tests on H2. */
@Component
class CiAlertPolicy {
    private final JdbcTemplate jdbc;
    private final Duration delay;
    private volatile Boolean tables;

    CiAlertPolicy(JdbcTemplate jdbc, @Value("${devflow.notification.ci-alert.delay:PT5M}") Duration delay) {
        this.jdbc = jdbc;
        this.delay = delay;
    }

    Duration delay() {
        return delay;
    }

    /** Zero or less turns holding off. */
    boolean holding() {
        return delay.isPositive() && hasTables();
    }

    boolean hasTables() {
        Boolean known = tables;
        if (known == null) {
            known = jdbc.execute((ConnectionCallback<Boolean>) this::detect);
            tables = known;
        }
        return Boolean.TRUE.equals(known);
    }

    private Boolean detect(Connection connection) throws java.sql.SQLException {
        if (!"PostgreSQL".equals(connection.getMetaData().getDatabaseProductName())) {
            return false;
        }
        try (var statement = connection.createStatement();
                var rows = statement.executeQuery("SELECT to_regclass('ci_held_alerts') IS NOT NULL")) {
            return rows.next() && rows.getBoolean(1);
        }
    }
}
