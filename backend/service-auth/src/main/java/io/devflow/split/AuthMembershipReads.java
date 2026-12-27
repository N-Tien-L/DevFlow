package io.devflow.split;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

final class AuthMembershipReads implements MembershipReads {
    private final JdbcTemplate jdbc;

    AuthMembershipReads(DataSource data) {
        jdbc = new JdbcTemplate(data);
        jdbc.setQueryTimeout(2);
    }

    @Override
    public Optional<String> role(UUID userId, UUID workspaceId) {
        return jdbc.queryForList("SELECT role FROM workspace_members WHERE user_id = ? AND workspace_id = ?",
                String.class, userId, workspaceId).stream().findFirst();
    }

    @Override
    public List<WorkspaceItem> workspaces(UUID userId) {
        return jdbc.query("""
                SELECT w.id, w.name FROM workspaces w JOIN workspace_members m ON m.workspace_id = w.id
                WHERE m.user_id = ? ORDER BY w.created_at, w.id
                """, (row, index) -> new WorkspaceItem(row.getObject("id", UUID.class), row.getString("name")), userId);
    }

    @Override
    public Set<UUID> members(UUID workspaceId, List<UUID> userIds) {
        var arguments = new java.util.ArrayList<Object>(userIds);
        arguments.addFirst(workspaceId);
        return new HashSet<>(jdbc.queryForList("""
                SELECT m.user_id FROM workspace_members m JOIN users u ON u.id = m.user_id
                WHERE m.workspace_id = ? AND u.status = 'ACTIVE' AND m.user_id IN (%s)
                """.formatted(String.join(",", Collections.nCopies(userIds.size(), "?"))),
                UUID.class, arguments.toArray()));
    }
}
