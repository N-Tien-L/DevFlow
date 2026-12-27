package io.devflow.split;

import io.devflow.split.board.BoardOfflineFixtureCommand;
import io.devflow.split.board.BoardOutboxRelayCli;
import io.devflow.split.board.BoardSplitJdbcStore;
import io.devflow.split.contract.board.BoardActionOutcome;
import io.devflow.split.contract.fixture.FixtureEnvironment;
import io.devflow.split.contract.fixture.FixtureInvocationMode;
import io.devflow.split.contract.fixture.FixtureRunRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

public final class BoardApplication {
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
            var store = new BoardSplitJdbcStore(data);
            SplitRuntimeEndpoints.BoardReader boards = workspaceId -> {
                try {
                    return Optional.of(jdbc.query("""
                            SELECT id, workspace_id, name, description, is_archived, created_at, updated_at
                            FROM public.boards WHERE workspace_id = ? AND NOT is_archived ORDER BY created_at, id
                            """, (row, index) -> new SplitRuntimeEndpoints.BoardItem(
                                    row.getObject("id", UUID.class), row.getObject("workspace_id", UUID.class),
                                    row.getString("name"), row.getString("description"), row.getBoolean("is_archived"),
                                    row.getTimestamp("created_at").toInstant(), row.getTimestamp("updated_at").toInstant()),
                            workspaceId));
                } catch (DataAccessException unavailable) {
                    return Optional.empty();
                }
            };
            SplitRuntimeEndpoints.BoardWriter writer = new SplitRuntimeEndpoints.BoardWriter() {
                @Override
                public BoardActionOutcome createTask(
                        UUID workspaceId, UUID boardId, UUID columnId, String title,
                        List<UUID> assigneeIds, UUID verifiedActorId) {
                    var scopedStore = new BoardSplitJdbcStore(data, new io.devflow.auth.api.AuthApi() {
                        @Override
                        public Optional<io.devflow.auth.api.UserSummary> findUser(UUID userId) {
                            return Optional.empty();
                        }

                        @Override
                        public Map<UUID, io.devflow.auth.api.UserSummary> findUsers(java.util.Collection<UUID> userIds) {
                            return Map.of();
                        }

                        @Override
                        public boolean isWorkspaceMember(UUID userId, UUID wsId) {
                            return workspaceId.equals(wsId) && verifiedActorId != null && verifiedActorId.equals(userId);
                        }

                        @Override
                        public List<io.devflow.auth.api.WorkspaceSummary> findWorkspacesForUser(UUID userId) {
                            return List.of();
                        }

                        @Override
                        public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
                            return Optional.empty();
                        }

                        @Override
                        public Optional<String> findVerifiedEmail(UUID userId) {
                            return Optional.empty();
                        }
                    });
                    return scopedStore.createTask(workspaceId, boardId, columnId, title, assigneeIds, new ArrayList<>());
                }

                @Override
                public BoardActionOutcome moveTask(
                        UUID workspaceId, UUID taskId, UUID targetColumnId, long expectedVersion) {
                    return store.moveTask(workspaceId, taskId, targetColumnId, expectedVersion, new ArrayList<>());
                }
            };
            beans.registerSingleton("workspaceBoards", boards);
            beans.registerSingleton("boardWriter", writer);

            String internalSecretFile = System.getenv("SPLIT_INTERNAL_SECRET_FILE");
            String brokerPassFile = System.getenv("SPLIT_BROKER_PASSWORD_FILE");
            boolean brokerConfigured = brokerPassFile != null && !brokerPassFile.isBlank()
                    && Files.isReadable(Path.of(brokerPassFile));
            // With a broker the private reads are mandatory: without the internal key this stops the startup.
            if (brokerConfigured || (internalSecretFile != null && !internalSecretFile.isBlank())) {
                beans.registerSingleton("boardReads", ScopedReads.serve("board", p -> scopedRead(jdbc, p)));
            }

            // Start background RabbitMQ outbox relay when broker password secret is provisioned
            if (brokerConfigured) {
                var transportStore = new io.devflow.split.transport.JdbcSplitTransportStore(data, null);
                var consumer = new io.devflow.split.board.BoardGitEventConsumer(data, transportStore);
                beans.registerSingleton("gitEvents",
                        BrokerLoop.consume("board", Management.meters(beans), transportStore, consumer::consume));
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
                beans.registerSingleton("boardRelayShutdown", (AutoCloseable) relayThread::interrupt);
            }
        });
    }

    static String scopedRead(JdbcTemplate jdbc, String[] p) {
        UUID workspace = UUID.fromString(p[5]);
        String active = """
                FROM tasks t JOIN columns c ON c.id=t.column_id JOIN boards b ON b.id=c.board_id
                WHERE b.workspace_id=? AND NOT b.is_archived AND NOT t.is_archived
                """;
        return switch (p[4]) {
            case "board" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM boards WHERE workspace_id=? AND id=? AND NOT is_archived)",
                    Boolean.class, workspace, UUID.fromString(p[6])).toString();
            case "task" -> jdbc.queryForObject("SELECT EXISTS(SELECT 1 " + active + " AND t.id=?)",
                    Boolean.class, workspace, UUID.fromString(p[6])).toString();
            case "task-context" -> jdbc.queryForList("SELECT b.id::text " + active + " AND t.id=?",
                    String.class, workspace, UUID.fromString(p[6])).stream().findFirst().orElse("");
            case "task-contexts" -> String.join("\n", jdbc.queryForList(
                    // Attribution only: an archived task still belongs to its board. Every requested ID gets
                    // an answer, so the caller can tell a missing task from an incomplete reply.
                    """
                    SELECT requested.id::text || ':' || coalesce(found.board_id::text, '-')
                    FROM (SELECT DISTINCT unnest(string_to_array(?, ',')::uuid[]) AS id) requested
                    LEFT JOIN (SELECT t.id, b.id AS board_id FROM tasks t JOIN columns c ON c.id=t.column_id
                        JOIN boards b ON b.id=c.board_id WHERE b.workspace_id=?) found ON found.id=requested.id
                    ORDER BY requested.id
                    """,
                    String.class, p[6], workspace));
            case "refs" -> {
                yield String.join("\n", jdbc.queryForList("SELECT t.task_number::text || ':' || t.id::text " + active
                        + " AND b.id=? AND t.task_number=ANY(string_to_array(?, ',')::int[])",
                        String.class, workspace, UUID.fromString(p[6]), p[7].replace("T-", "")));
            }
            case "assignees" -> String.join("\n", jdbc.queryForList("""
                    SELECT user_id::text FROM task_assignees WHERE task_id IN (SELECT t.id
                    """ + active + " AND t.id=?) ORDER BY position",
                    String.class, workspace, UUID.fromString(p[6])));
            default -> throw new IllegalArgumentException();
        };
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
