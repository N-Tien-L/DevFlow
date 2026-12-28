package io.devflow.split;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Fills every table of a service with one row for a workspace and a user. It reads the tables, columns and keys from
 * the database and no table is named here, so a table that a later migration adds is covered at once. If it cannot fill
 * the new table, the test fails and asks for a value.
 */
final class SchemaRows {
    private static final Pattern ALLOWED_VALUE = Pattern.compile("\\(?\\(?\"?(\\w+)\"?\\)?(?:::\\w+)?\\)? = ANY \\(\\(?ARRAY\\[\\(?'([^']*)'");
    private static final Pattern ONLY_VALUE = Pattern.compile("\\(?\"?(\\w+)\"?\\)?(?:::\\w+)? = '([^']*)'");

    private record Column(String name, String type, boolean required, boolean hasDefault, Integer length) {}

    private final JdbcTemplate jdbc;
    private final Map<String, String> values;
    private final Set<String> notPeople;
    private final Map<String, List<Column>> tables = new TreeMap<>();
    /** table, then its column, then the referenced table and column */
    private final Map<String, Map<String, String[]>> references = new HashMap<>();
    private final Map<String, Set<String>> keys = new HashMap<>();
    private final Map<String, Map<String, String>> allowed = new HashMap<>();

    /**
     * @param values    SQL expressions for {@code table.column}, where a check needs one. {@code :user} and
     *                  {@code :workspace} stand for the IDs, {@code null} leaves the column empty.
     * @param notPeople names of the UUID columns that hold no user. Every other UUID column without a key gets the user.
     */
    SchemaRows(JdbcTemplate jdbc, Map<String, String> values, Set<String> notPeople) {
        this.jdbc = jdbc;
        this.values = values;
        this.notPeople = notPeople;
        jdbc.query("""
                SELECT c.table_name, c.column_name, c.udt_name, c.is_nullable = 'NO' AS required,
                       c.column_default IS NOT NULL OR c.is_identity = 'YES' AS has_default, c.character_maximum_length
                FROM information_schema.columns c JOIN information_schema.tables t USING (table_schema, table_name)
                WHERE c.table_schema = 'public' AND t.table_type = 'BASE TABLE' AND c.is_generated = 'NEVER'
                ORDER BY c.table_name, c.ordinal_position
                """, row -> {
            tables.computeIfAbsent(row.getString(1), name -> new ArrayList<>()).add(new Column(row.getString(2),
                    row.getString(3), row.getBoolean(4), row.getBoolean(5), row.getObject(6, Integer.class)));
        });
        jdbc.query("""
                SELECT con.conrelid::regclass::text, a.attname, con.confrelid::regclass::text, f.attname
                FROM pg_constraint con CROSS JOIN LATERAL unnest(con.conkey, con.confkey) AS k(col, ref)
                JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = k.col
                JOIN pg_attribute f ON f.attrelid = con.confrelid AND f.attnum = k.ref
                WHERE con.contype = 'f' AND con.connamespace = 'public'::regnamespace
                """, row -> {
            references.computeIfAbsent(row.getString(1), name -> new LinkedHashMap<>())
                    .put(row.getString(2), new String[] {row.getString(3), row.getString(4)});
        });
        jdbc.query("""
                SELECT con.conrelid::regclass::text, a.attname FROM pg_constraint con
                JOIN pg_attribute a ON a.attrelid = con.conrelid AND a.attnum = ANY (con.conkey)
                WHERE con.contype = 'p' AND cardinality(con.conkey) = 1 AND con.connamespace = 'public'::regnamespace
                """, row -> {
            keys.computeIfAbsent(row.getString(1), name -> new HashSet<>()).add(row.getString(2));
        });
        jdbc.query("""
                SELECT conrelid::regclass::text, pg_get_constraintdef(oid) FROM pg_constraint
                WHERE contype = 'c' AND connamespace = 'public'::regnamespace
                """, row -> {
            for (var pattern : List.of(ALLOWED_VALUE, ONLY_VALUE)) {
                var match = pattern.matcher(row.getString(2));
                if (match.find()) {
                    allowed.computeIfAbsent(row.getString(1), name -> new HashMap<>())
                            .putIfAbsent(match.group(1), match.group(2));
                }
            }
        });
    }

    Set<String> tables() {
        return new TreeSet<>(tables.keySet());
    }

    /** Tables whose rows belong to a workspace: they name one, or they need a row that does. */
    Set<String> ofWorkspace() {
        var found = new TreeSet<String>();
        tables.forEach((table, columns) -> {
            if (columns.stream().anyMatch(column -> column.name().endsWith("workspace_id"))) found.add(table);
        });
        for (boolean grown = true; grown; ) {
            grown = false;
            for (var entry : references.entrySet()) {
                if (entry.getValue().values().stream().anyMatch(target -> found.contains(target[0]))) {
                    grown |= found.add(entry.getKey());
                }
            }
        }
        return found;
    }

    /** One more row in every table. */
    void fill(UUID workspace, UUID user) {
        var open = new TreeSet<>(tables.keySet());
        var rows = new HashMap<String, Map<String, Object>>();
        while (!open.isEmpty()) {
            var ready = open.stream().filter(table -> references.getOrDefault(table, Map.of()).values().stream()
                    .allMatch(target -> rows.containsKey(target[0]) || target[0].equals(table))).toList();
            if (ready.isEmpty()) throw new AssertionError("Circular keys: " + open);
            for (String table : ready) {
                rows.put(table, insert(table, workspace, user, rows));
                open.remove(table);
            }
        }
    }

    private Map<String, Object> insert(String table, UUID workspace, UUID user, Map<String, Map<String, Object>> rows) {
        var names = new ArrayList<String>();
        var expressions = new ArrayList<String>();
        var arguments = new ArrayList<Object>();
        for (Column column : tables.get(table)) {
            String fixed = values.get(table + "." + column.name());
            var target = references.getOrDefault(table, Map.of()).get(column.name());
            String expression;
            if (fixed != null) {
                if ("null".equals(fixed)) continue;
                expression = fixed.replace(":user", "'" + user + "'").replace(":workspace", "'" + workspace + "'")
                        .replace(":random", "'" + UUID.randomUUID() + "'");
            } else if (target != null && !target[0].equals(table)) {
                expression = "?";
                arguments.add(rows.get(target[0]).get(target[1]));
            } else if (target != null) {
                continue;
            } else {
                expression = value(table, column, workspace, user);
                if (expression == null) continue;
            }
            names.add('"' + column.name() + '"');
            expressions.add(expression);
        }
        String sql = "INSERT INTO " + table + " (" + String.join(", ", names) + ") VALUES ("
                + String.join(", ", expressions) + ") RETURNING *";
        try {
            return jdbc.queryForMap(sql, arguments.toArray());
        } catch (RuntimeException refused) {
            throw new AssertionError("Give a value for " + table + ": " + sql, refused);
        }
    }

    private String value(String table, Column column, UUID workspace, UUID user) {
        if ("uuid".equals(column.type())) {
            if (column.name().endsWith("workspace_id")) return "'" + workspace + "'";
            boolean person = !keys.getOrDefault(table, Set.of()).contains(column.name())
                    && !notPeople.contains(column.name());
            return "'" + (person ? user : UUID.randomUUID()) + "'";
        }
        if (!column.required() || column.hasDefault()) return null;
        String only = allowed.getOrDefault(table, Map.of()).get(column.name());
        if (only != null) return "'" + only + "'";
        return switch (column.type()) {
            case "text", "varchar", "bpchar" -> "left('" + UUID.randomUUID().toString().replace("-", "") + "', "
                    + (column.length() == null ? 32 : column.length()) + ")";
            case "int2", "int4", "int8", "numeric", "float8" -> "1";
            case "bool" -> "false";
            case "timestamptz", "timestamp", "date", "time" -> "now()";
            case "json", "jsonb" -> "'{}'";
            case "bytea" -> "'\\x00'";
            default -> throw new AssertionError("Give a value for " + table + "." + column.name());
        };
    }

    /** All rows of the tables as text. */
    Map<String, List<String>> dump(Set<String> tables) {
        return tables.stream().collect(Collectors.toMap(table -> table, table -> jdbc.queryForList(
                "SELECT t::text FROM " + table + " t ORDER BY 1", String.class), (a, b) -> a, TreeMap::new));
    }

    /** The tables that hold the ID anywhere, in a column, a text or a JSON document. */
    Set<String> naming(UUID id) {
        return tables.keySet().stream().filter(table -> jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " t WHERE t::text LIKE '%" + id + "%'", Long.class) > 0)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
