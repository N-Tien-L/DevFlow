package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.BoardMutationMessage;
import io.devflow.board.internal.BoardAutomationEngine;
import io.devflow.split.board.BoardGitEventConsumer;
import io.devflow.split.board.BoardOfflineFixtureCommand;
import io.devflow.split.board.BoardOutboxRelayCli;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import io.devflow.split.transport.JdbcSplitTransportStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.springframework.beans.factory.config.SingletonBeanRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

public final class BoardApplication {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "fixture".equals(args[0])) {
            runFixture(args);
            return;
        }
        if (args.length > 0 && "relay".equals(args[0])) {
            try (var ds = Database.openRuntimeDataSource("board", 2)) {
                BoardOutboxRelayCli.run(ds);
            }
            return;
        }
        Database.launch("board", 6, args, (data, beans) -> {
            var jdbc = new JdbcTemplate(data);
            jdbc.setQueryTimeout(2);
            var realtime = realtime(jdbc, Management.meters(beans));
            beans.registerSingleton("realtimeRelay", realtime);
            var audit = registerRest(data, beans);
            var erasure = new BoardErasure(data);
            beans.registerSingleton("boardErasure", erasure);

            String internalSecretFile = System.getenv("SPLIT_INTERNAL_SECRET_FILE");
            String brokerPassFile = System.getenv("SPLIT_BROKER_PASSWORD_FILE");
            boolean brokerConfigured = brokerPassFile != null && !brokerPassFile.isBlank()
                    && Files.isReadable(Path.of(brokerPassFile));
            // With a broker the private reads are mandatory: without the internal key this stops the startup.
            if (brokerConfigured || (internalSecretFile != null && !internalSecretFile.isBlank())) {
                beans.registerSingleton("boardReads", ScopedReads.serve("board", p -> privateRead(audit, jdbc, p),
                        server -> {
                            realtime.register(server);
                            ErasureCalls.register(server, "board", SplitRuntimeEndpoints.loadInternalHmacKey(),
                                    new ScopedReads("board"), erasers(erasure));
                        }));
            }

            // Start background RabbitMQ outbox relay when broker password secret is provisioned
            if (brokerConfigured) {
                var transportStore = new JdbcSplitTransportStore(data, null);
                var meters = Management.meters(beans);
                beans.registerSingleton("gitEvents", new BoardGitEvents(context -> {
                    var consumer = gitConsumer(data, context, realtime::publish);
                    return BrokerLoop.consume("board", meters, transportStore, consumer::consume);
                }));
                Thread relayThread = Thread.ofPlatform().daemon(true).name("board-outbox-relay").start(() -> {
                    while (!Thread.currentThread().isInterrupted()) {
                        try {
                            BoardOutboxRelayCli.run(data);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (Exception ex) {
                            try {
                                Thread.sleep(1000);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                });
                beans.registerSingleton("boardRelayShutdown", BrokerLoop.stopping(relayThread));
            }
        });
    }

    static Map<ErasureCalls.Subject, ErasureCalls.Eraser> erasers(BoardErasure erasure) {
        return Map.of(ErasureCalls.Subject.WORKSPACE, erasure::workspace, ErasureCalls.Subject.USER, erasure::user);
    }

    static BoardGitEventConsumer gitConsumer(DataSource data, ApplicationContext context,
            Consumer<BoardMutationMessage> hints) {
        var rules = new BoardGitRules(context.getBean(PlatformTransactionManager.class),
                context.getBean(BoardAutomationEngine.class), context.getBean(BoardJobAccess.class));
        return new BoardGitEventConsumer(data, new JdbcSplitTransportStore(new JoinedDataSource(data), null), hints,
                rules, context.getEnvironment().getProperty("devflow.board.tasks.max-per-column", Integer.class, 1000));
    }

    private static BoardRealtimeRelay realtime(JdbcTemplate jdbc, MeterRegistry meters) {
        return new BoardRealtimeRelay(new RealtimeRelay("board", meters), SplitRuntimeEndpoints.loadInternalHmacKey(),
                (workspace, board) -> boardInWorkspace(jdbc, workspace, board), meters, Clock.systemUTC());
    }

    static boolean boardInWorkspace(JdbcTemplate jdbc, UUID workspace, UUID board) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM boards WHERE id=? AND workspace_id=?)", Boolean.class, board, workspace));
    }

    static AuditSliceReads registerRest(DataSource data, SingletonBeanRegistry beans) {
        beans.registerSingleton("boardDataSource", data);
        new AnnotatedBeanDefinitionReader((BeanDefinitionRegistry) beans).register(BoardOwnerConfiguration.class);
        var audit = new AuditSliceReads();
        beans.registerSingleton("auditSliceReads", audit);
        return audit;
    }

    static String privateRead(AuditSliceReads audit, JdbcTemplate jdbc, String[] p) {
        return "audit-slice".equals(p[4]) ? audit.answer(p) : scopedRead(jdbc, p);
    }

    private static List<String> ids(String joined) {
        return joined.isEmpty() ? List.of() : List.of(joined.split(","));
    }

    static String scopedRead(JdbcTemplate jdbc, String[] p) {
        if ("due-tasks".equals(p[4])) {
            return AiTaskReads.due(jdbc, Instant.ofEpochMilli(Long.parseLong(p[5])),
                    Instant.ofEpochMilli(Long.parseLong(p[6])), Integer.parseInt(p[7]));
        }
        UUID workspace = UUID.fromString(p[5]);
        String active = """
                FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE b.workspace_id=? AND NOT b.is_archived AND NOT t.is_archived
                """;
        return switch (p[4]) {
            // The AI task reads, see AiTaskReads.
            case "task-home" -> AiTaskReads.home(jdbc, UUID.fromString(p[5]));
            case "ai-task" -> AiTaskReads.task(jdbc, workspace, UUID.fromString(p[6]));
            case "ai-thread" -> AiTaskReads.thread(jdbc, workspace, UUID.fromString(p[6]));
            case "ai-checklist" -> AiTaskReads.checklist(jdbc, workspace, UUID.fromString(p[6]));
            case "ai-checklist-items" -> AiTaskReads.checklistItems(jdbc, workspace, UUID.fromString(p[6]));
            case "ai-tasks" -> AiTaskReads.tasks(jdbc, workspace);
            case "ai-facts" -> AiTaskReads.facts(jdbc, workspace);
            // Titles only, in the board's display order, as context for a task breakdown.
            case "task-titles" -> json(jdbc.queryForList("SELECT t.title " + active
                    + " ORDER BY b.created_at, b.id, c.position, c.id, t.position, t.id LIMIT 50",
                    String.class, workspace));
            case "task-title" -> jdbc.queryForList("SELECT t.title " + active + " AND t.id=?",
                    String.class, workspace, UUID.fromString(p[6])).stream().findFirst().orElse("");
            // Who owes an open task and when. Empty once it is finished, archived, unassigned or without a date.
            case "task-deadline" -> jdbc.query("SELECT t.assignee_id, t.due_date " + active + """
                     AND t.id=? AND t.assignee_id IS NOT NULL AND t.due_date IS NOT NULL AND c.status_category <> 'DONE'
                    """, (row, number) -> row.getString(1) + "/" + row.getTimestamp(2).toInstant(), workspace,
                    UUID.fromString(p[6])).stream().findFirst().orElse("");
            // The tasks of a collected deadline alert that are still open, with what the alert shows and who may get it.
            case "task-deadlines" -> json(jdbc.query("""
                    SELECT t.id, b.id AS board_id, t.due_date, t.task_number, t.title,
                        coalesce((SELECT string_agg(a.user_id::text, ',') FROM task_assignees a WHERE a.task_id=t.id),
                            t.assignee_id::text, '') AS assignees,
                        coalesce((SELECT string_agg(w.user_id::text, ',') FROM task_watchers w WHERE w.task_id=t.id),
                            '') AS watchers
                    """ + active + """
                     AND c.status_category <> 'DONE' AND t.id=ANY(string_to_array(?, ',')::uuid[]) ORDER BY t.id
                    """, (row, number) -> {
                        var task = new java.util.LinkedHashMap<String, Object>();
                        var due = row.getTimestamp("due_date");
                        task.put("taskId", row.getString("id"));
                        task.put("boardId", row.getString("board_id"));
                        task.put("dueAt", due == null ? null : due.toInstant().toString());
                        task.put("taskKey", String.format(java.util.Locale.ROOT, "T-%03d", row.getInt("task_number")));
                        task.put("title", row.getString("title"));
                        task.put("assigneeIds", ids(row.getString("assignees")));
                        task.put("watcherIds", ids(row.getString("watchers")));
                        return task;
                    }, workspace, p[6]));
            case "board", "default-board" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM boards WHERE workspace_id=? AND id=? AND NOT is_archived)",
                    Boolean.class, workspace, UUID.fromString(p[6])).toString();
            case "task" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 " + active + " AND t.id=?)",
                    Boolean.class, workspace, UUID.fromString(p[6])).toString();
            case "task-visible" -> jdbc.queryForObject("""
                    SELECT EXISTS(SELECT 1 FROM tasks t JOIN columns c ON c.id=t.column_id
                        JOIN boards b ON b.id=c.board_id WHERE b.workspace_id=? AND t.id=?)
                    """, Boolean.class, workspace, UUID.fromString(p[6])).toString();
            case "task-context" -> jdbc.queryForList("SELECT b.id::text " + active + " AND t.id=?",
                    String.class, workspace, UUID.fromString(p[6])).stream().findFirst().orElse("");
            case "task-contexts", "active-task-contexts" -> String.join("\n", jdbc.queryForList(
                    // Every requested ID gets an answer, so the caller can tell a missing task from an incomplete
                    // reply. "task-contexts" is attribution only: an archived task still belongs to its board.
                    """
                    SELECT requested.id::text || ':' || coalesce(found.board_id::text, '-')
                    FROM (SELECT DISTINCT unnest(string_to_array(?, ',')::uuid[]) AS id) requested
                    LEFT JOIN (SELECT t.id, b.id AS board_id FROM tasks t JOIN columns c ON c.id=t.column_id
                        JOIN boards b ON b.id=c.board_id WHERE b.workspace_id=? %s) found ON found.id=requested.id
                    ORDER BY requested.id
                    """.formatted("task-contexts".equals(p[4]) ? "" : "AND NOT b.is_archived AND NOT t.is_archived"),
                    String.class, p[6], workspace));
            // For cleanup, which may remove only what is really gone. An archived board still exists.
            case "known-boards" -> String.join("\n", jdbc.queryForList("""
                    SELECT requested.id::text || ':' || EXISTS(
                        SELECT 1 FROM boards WHERE id=requested.id AND workspace_id=?)::text
                    FROM (SELECT DISTINCT unnest(string_to_array(?, ',')::uuid[]) AS id) requested
                    """, String.class, workspace, p[6]));
            // Where each task is now, archived or not, for a hint that names its column. Missing tasks are left out.
            case "task-columns" -> String.join("\n", jdbc.queryForList("""
                    SELECT t.id::text || ':' || b.id::text || ':' || c.id::text
                    FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                    WHERE b.workspace_id=? AND t.id=ANY(string_to_array(?, ',')::uuid[]) ORDER BY t.id
                    """, String.class, workspace, p[6]));
            case "refs" -> {
                yield String.join("\n", jdbc.queryForList("SELECT t.task_number::text || ':' || t.id::text " + active
                        + " AND b.id=? AND t.task_number=ANY(string_to_array(?, ',')::int[])",
                        String.class, workspace, UUID.fromString(p[6]), p[7].replace("T-", "")));
            }
            case "assignees" -> String.join("\n", jdbc.queryForList("""
                    SELECT user_id::text FROM task_assignees WHERE task_id IN (SELECT t.id
                    """ + active + " AND t.id=?) ORDER BY position",
                    String.class, workspace, UUID.fromString(p[6])));
            case "watchers" -> String.join("\n", jdbc.queryForList("""
                    SELECT user_id::text FROM task_watchers WHERE task_id IN (SELECT t.id
                    """ + active + " AND t.id=?) ORDER BY created_at, user_id",
                    String.class, workspace, UUID.fromString(p[6])));
            // Empty when the comment is gone. The full text never leaves this service.
            case "comment-excerpt" -> jdbc.queryForList("""
                    SELECT COALESCE(NULLIF(content, ''), 'Attached files') FROM task_comments WHERE id=? AND task_id IN (SELECT t.id
                    """ + active + " AND t.id=?)",
                    String.class, UUID.fromString(p[7]), workspace, UUID.fromString(p[6])).stream().findFirst()
                    .map(io.devflow.split.transport.TaskAlertPayloads::excerptOf).orElse("");
            default -> throw new IllegalArgumentException();
        };
    }

    private static String json(List<?> values) {
        try {
            return JSON.writeValueAsString(values);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void runFixture(String[] args) throws Exception {
        String env = argValue(args, "--env", "UNKNOWN");
        String target = argValue(args, "--target", "");
        String version = argValue(args, "--version", "");
        String operator = argValue(args, "--operator", "");
        UUID workspaceId = UUID.fromString(argValue(args, "--workspace-id", ""));
        UUID assigneeId = UUID.fromString(argValue(args, "--assignee-id", ""));
        String allowlistRaw = System.getenv().getOrDefault("FIXTURE_TARGET_ALLOWLIST", "");
        Set<String> allowlist = allowlistRaw.isBlank() ? Set.of() : Set.of(allowlistRaw.split(","));
        var req = new FixtureRunRequest(
                FixtureEnvironment.valueOf(env), target, allowlist, version,
                FixtureInvocationMode.OFFLINE_OPERATOR_CLI, false, operator, null);
        try (var ds = Database.openRuntimeDataSource("board", 2)) {
            var res = new BoardOfflineFixtureCommand(ds).execute(req, workspaceId, assigneeId);
            System.out.println("BOARD_FIXTURE_OK boardId=" + res.boardId()
                    + " taskId=" + res.taskId() + " taskKey=" + res.taskKey());
        }
    }

    private static String argValue(String[] args, String flag, String fallback) {
        for (int i = 0; i < args.length - 1; i++) {
            if (flag.equals(args[i])) {
                return args[i + 1];
            }
        }
        return fallback;
    }
}
