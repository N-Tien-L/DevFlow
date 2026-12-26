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

            // Start background RabbitMQ outbox relay when broker password secret is provisioned
            String brokerPassFile = System.getenv("SPLIT_BROKER_PASSWORD_FILE");
            if (brokerPassFile != null && !brokerPassFile.isBlank() && Files.isReadable(Path.of(brokerPassFile))) {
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
