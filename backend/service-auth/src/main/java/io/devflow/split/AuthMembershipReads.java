package io.devflow.split;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
                SELECT w.id, w.name, m.role FROM workspaces w JOIN workspace_members m ON m.workspace_id = w.id
                WHERE m.user_id = ? ORDER BY w.created_at, w.id
                """, (row, index) -> new WorkspaceItem(
                        row.getObject("id", UUID.class), row.getString("name"), row.getString("role")), userId);
    }

    @Override
    public Set<UUID> members(UUID workspaceId, List<UUID> userIds) {
        var arguments = new ArrayList<Object>(userIds);
        arguments.addFirst(workspaceId);
        return new HashSet<>(jdbc.queryForList("""
                SELECT m.user_id FROM workspace_members m JOIN users u ON u.id = m.user_id
                WHERE m.workspace_id = ? AND u.status = 'ACTIVE' AND m.user_id IN (%s)
                """.formatted(String.join(",", Collections.nCopies(userIds.size(), "?"))),
                UUID.class, arguments.toArray()));
    }

    @Override
    public Optional<Map<UUID, String>> memberNames(UUID actorId, UUID workspaceId, List<UUID> userIds) {
        var arguments = new ArrayList<Object>(userIds);
        arguments.add(workspaceId);
        arguments.add(actorId);
        // Check the actor and read the names in the same database snapshot.
        return jdbc.query("""
                SELECT u.id, u.full_name FROM workspace_members actor
                LEFT JOIN workspace_members member ON member.workspace_id = actor.workspace_id
                    AND member.user_id IN (%s)
                LEFT JOIN users u ON u.id = member.user_id AND u.status = 'ACTIVE'
                WHERE actor.workspace_id = ? AND actor.user_id = ?
                """.formatted(String.join(",", Collections.nCopies(userIds.size(), "?"))), rows -> {
                    if (!rows.next()) return Optional.empty();
                    var names = new HashMap<UUID, String>();
                    do {
                        var user = rows.getObject("id", UUID.class);
                        if (user != null) names.put(user, rows.getString("full_name"));
                    } while (rows.next());
                    return Optional.of(Map.copyOf(names));
                }, arguments.toArray());
    }
}
