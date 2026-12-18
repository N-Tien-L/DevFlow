package io.devflow.gitci.internal;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;

/** Records SQL issued by cleanup/writer unit tests without requiring a database. */
final class RecordingJdbcTemplate extends JdbcTemplate {
    record SqlCall(String sql, List<Object> args) { }

    final List<SqlCall> updates = new ArrayList<>();
    final List<SqlCall> queries = new ArrayList<>();
    final List<String> timeline = new ArrayList<>();
    private final Map<String, List<UUID>> uuidResults = new HashMap<>();
    private String failPrefix;

    void failOnSqlStartingWith(String prefix) {
        this.failPrefix = prefix;
    }

    void returnUuidsForSqlContaining(String fragment, List<UUID> ids) {
        uuidResults.put(fragment, List.copyOf(ids));
    }

    private void maybeFail(String sql) {
        if (failPrefix != null && sql.startsWith(failPrefix)) {
            throw new IllegalStateException("simulated cleanup failure");
        }
    }

    private static List<Object> args(Object[] args) {
        return args == null ? List.of() : Arrays.asList(args);
    }

    @SuppressWarnings("unchecked")
    private <T> List<T> matchingUuids(String sql) {
        for (Map.Entry<String, List<UUID>> entry : uuidResults.entrySet()) {
            if (sql.contains(entry.getKey())) {
                return (List<T>) entry.getValue();
            }
        }
        return List.of();
    }

    private String captureSql(PreparedStatementCreator creator) {
        AtomicReference<String> captured = new AtomicReference<>();
        try {
            Connection connection = mock(Connection.class);
            PreparedStatement statement = mock(PreparedStatement.class);
            when(connection.prepareStatement(anyString())).thenAnswer(invocation -> {
                captured.set(invocation.getArgument(0));
                return statement;
            });
            when(connection.prepareStatement(anyString(), anyInt())).thenAnswer(invocation -> {
                captured.set(invocation.getArgument(0));
                return statement;
            });
            when(connection.prepareStatement(anyString(), any(int[].class))).thenAnswer(invocation -> {
                captured.set(invocation.getArgument(0));
                return statement;
            });
            when(connection.prepareStatement(anyString(), any(String[].class))).thenAnswer(invocation -> {
                captured.set(invocation.getArgument(0));
                return statement;
            });
            creator.createPreparedStatement(connection);
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException(ex);
        }
        return captured.get();
    }

    @Override
    public void execute(String sql) {
        maybeFail(sql);
        timeline.add("execute:" + sql);
        queries.add(new SqlCall(sql, List.of()));
    }

    @Override
    public int update(String sql, Object... args) {
        maybeFail(sql);
        timeline.add("update:" + sql);
        updates.add(new SqlCall(sql, args(args)));
        return 1;
    }

    @Override
    public int update(PreparedStatementCreator creator) {
        String sql = captureSql(creator);
        maybeFail(sql);
        timeline.add("update:" + sql);
        updates.add(new SqlCall(sql, List.of()));
        return 1;
    }

    @Override
    public <T> List<T> query(String sql, RowMapper<T> rowMapper) {
        maybeFail(sql);
        timeline.add("query:" + sql);
        queries.add(new SqlCall(sql, List.of()));
        return matchingUuids(sql);
    }

    @Override
    public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
        maybeFail(sql);
        timeline.add("query:" + sql);
        queries.add(new SqlCall(sql, args(args)));
        return matchingUuids(sql);
    }

    @Override
    public <T> List<T> query(PreparedStatementCreator creator, RowMapper<T> rowMapper) {
        String sql = captureSql(creator);
        maybeFail(sql);
        timeline.add("query:" + sql);
        queries.add(new SqlCall(sql, List.of()));
        return matchingUuids(sql);
    }

    @Override
    public <T> List<T> queryForList(String sql, Class<T> elementType) {
        return queryForList(sql, elementType, (Object[]) null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> queryForList(String sql, Class<T> elementType, Object... args) {
        maybeFail(sql);
        timeline.add("query:" + sql);
        queries.add(new SqlCall(sql, args(args)));
        if (elementType == UUID.class) {
            return matchingUuids(sql);
        }
        return List.of();
    }
}
