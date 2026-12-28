package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** What the gateway and AI may ask about an MCP token that Auth accepted before. {@code null} means "no". */
final class AuthMcpReads {
    private static final int MAX_WORKSPACES = 100;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String LIVE_TOKEN = """
            personal_access_tokens t JOIN users u ON u.id = t.user_id AND u.status = 'ACTIVE'
            """;
    private static final String IS_LIVE = """
            WHERE t.id = ? AND t.user_id = ? AND t.revoked_at IS NULL AND (t.expires_at IS NULL OR t.expires_at > now())
            """;

    private AuthMcpReads() {
    }

    static boolean live(JdbcTemplate jdbc, McpApproval approval, UUID token, UUID user) {
        return approval.test(user) && Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM " + LIVE_TOKEN + IS_LIVE + ")", Boolean.class, token, user));
    }

    /** The token and the list come from one statement, so a list never outlives its token. */
    static String workspaces(JdbcTemplate jdbc, McpApproval approval, UUID token, UUID user) {
        var rows = !approval.test(user) ? List.<Map<String, Object>>of() : jdbc.queryForList(
                "SELECT w.id, w.name FROM " + LIVE_TOKEN + """
                LEFT JOIN workspace_members m ON m.user_id = u.id LEFT JOIN workspaces w ON w.id = m.workspace_id
                """ + IS_LIVE + "ORDER BY w.created_at, w.id LIMIT " + (MAX_WORKSPACES + 1), token, user);
        if (rows.isEmpty()) {
            return "null";
        }
        if (rows.size() > MAX_WORKSPACES) {
            throw new IllegalStateException("Too many workspaces for one answer");
        }
        return json(rows.stream().filter(row -> row.get("id") != null).toList());
    }

    /** One entry for each requested user. The names go on to a model, so one like an address is left out. */
    static String names(JdbcTemplate jdbc, McpApproval approval, MembershipReads memberships, UUID token, UUID actor,
            UUID workspace, List<UUID> users) {
        if (!live(jdbc, approval, token, actor)) {
            return "null";
        }
        return memberships.memberNames(actor, workspace, users).map(found -> {
            var names = new LinkedHashMap<String, String>();
            for (UUID user : users) {
                String name = found.get(user);
                names.put(user.toString(), name == null || name.contains("@") ? null : name);
            }
            return json(names);
        }).orElse("null");
    }

    private static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
