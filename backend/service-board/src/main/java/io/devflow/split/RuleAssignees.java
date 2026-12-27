package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The people whom automation rules name. The engine checks them inside its transaction, where Auth cannot be
 * called, so every write that can start a rule asks about them first.
 */
final class RuleAssignees {
    private static final ObjectMapper JSON = new ObjectMapper();

    private RuleAssignees() {}

    /** Whom the enabled rules of a board may assign. {@code board} is an SQL expression with one parameter. */
    static List<UUID> ofBoard(JdbcTemplate jdbc, String board, UUID id) {
        return named(jdbc.queryForList("""
                SELECT action_config_json FROM board_automation_rules
                WHERE enabled AND action_type='ASSIGN_USER' AND board_id=
                """ + board, String.class, id).stream());
    }

    /** Whom one stored rule names, enabled or not: an edit checks both of its configurations again. */
    static List<UUID> ofRule(JdbcTemplate jdbc, UUID board, UUID rule) {
        return named(jdbc.query("""
                SELECT trigger_config_json, action_config_json FROM board_automation_rules WHERE board_id=? AND id=?
                """, (row, number) -> new String[] {row.getString(1), row.getString(2)}, board, rule).stream()
                .flatMap(Arrays::stream));
    }

    private static List<UUID> named(Stream<String> configurations) {
        return configurations.map(RuleAssignees::assignee).filter(Objects::nonNull).distinct().toList();
    }

    /** The engine reads an unusable configuration as an empty one, so it names nobody. */
    private static UUID assignee(String configuration) {
        try {
            String id = JSON.readTree(configuration).path("assigneeId").asText(null);
            return id == null || id.equals("null") ? null : UUID.fromString(id);
        } catch (JsonProcessingException | IllegalArgumentException unusable) {
            return null;
        }
    }
}
