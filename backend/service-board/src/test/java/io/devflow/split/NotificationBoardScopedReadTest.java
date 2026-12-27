package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import io.devflow.split.board.BoardSplitJdbcStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class NotificationBoardScopedReadTest {
    @Test
    void signedNotificationReadsStayWithinWorkspaceAndCapTaskBatches() throws Exception {
        try (var postgres = new PostgreSQLContainer<>("postgres:17-alpine")) {
            postgres.start();
            var data = new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            var jdbc = new JdbcTemplate(data);
            jdbc.execute("CREATE SCHEMA history");
            jdbc.execute("CREATE EXTENSION pgcrypto");
            jdbc.execute("CREATE EXTENSION pg_trgm");
            Database.configureFlyway(data, "classpath:db/migration").migrate();

            var store = new BoardSplitJdbcStore(data);
            UUID workspace = UUID.randomUUID();
            UUID foreignWorkspace = UUID.randomUUID();
            UUID board = UUID.randomUUID();
            UUID foreignBoard = UUID.randomUUID();
            UUID column = UUID.randomUUID();
            UUID foreignColumn = UUID.randomUUID();
            store.createBoard(board, workspace, "Current board");
            store.createBoard(foreignBoard, foreignWorkspace, "Foreign board");
            store.createColumn(column, board, "Todo", 0, "TODO");
            store.createColumn(foreignColumn, foreignBoard, "Todo", 0, "TODO");
            UUID task = store.createTask(workspace, board, column, "Visible task", List.of(), new ArrayList<>()).resourceId();
            UUID archived = store.createTask(workspace, board, column, "Archived task", List.of(), new ArrayList<>()).resourceId();
            UUID foreign = store.createTask(foreignWorkspace, foreignBoard, foreignColumn, "Foreign task", List.of(),
                    new ArrayList<>()).resourceId();
            jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", archived);

            byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
            ScopedReads.registerHandler(server, "board", key, parts -> BoardApplication.scopedRead(jdbc, parts));
            server.start();
            try {
                String origin = "http://127.0.0.1:" + server.getAddress().getPort();
                var reads = new ScopedReads("notification", key, owner -> origin);
                var gitCiReads = new ScopedReads("gitci", key, owner -> origin);

                assertEquals("true", reads.get("board", "board/" + workspace + "/" + board));
                assertEquals("false", reads.get("board", "board/" + workspace + "/" + foreignBoard));
                assertEquals(board.toString(), reads.get("board", "task-context/" + workspace + "/" + task));
                assertEquals("", reads.get("board", "task-context/" + workspace + "/" + foreign));
                assertEquals("", reads.get("board", "task-context/" + workspace + "/" + archived));
                assertEquals(403, status(origin, key, "gitci", "task-context/" + workspace + "/" + task));
                assertEquals("Visible task", reads.get("board", "task-title/" + workspace + "/" + task));
                for (UUID hidden : List.of(foreign, archived, UUID.randomUUID())) {
                    assertEquals("", reads.get("board", "task-title/" + workspace + "/" + hidden));
                }
                assertEquals(403, status(origin, key, "gitci", "task-title/" + workspace + "/" + task));
                assertEquals("true", gitCiReads.get("board", "task/" + workspace + "/" + task));
                assertEquals("false", gitCiReads.get("board", "task/" + workspace + "/" + archived));
                String visibility = "task-visible/" + workspace + "/";
                assertEquals("true", gitCiReads.get("board", visibility + task));
                assertEquals("true", gitCiReads.get("board", visibility + archived));
                assertEquals("false", gitCiReads.get("board", visibility + foreign));
                assertEquals("false", gitCiReads.get("board", visibility + UUID.randomUUID()));
                assertEquals(403, status(origin, key, "notification", visibility + task));
                assertEquals(java.util.Set.of(task + ":" + board + ":" + column, archived + ":" + board + ":" + column),
                        java.util.Set.copyOf(gitCiReads.get("board", "task-columns/" + workspace + "/" + task + ","
                                + archived + "," + foreign + "," + UUID.randomUUID()).lines().toList()));
                assertEquals(403, status(origin, key, "notification", "task-columns/" + workspace + "/" + task));

                var ids = new ArrayList<>(List.of(task, foreign, archived));
                while (ids.size() < 100) ids.add(UUID.randomUUID());
                String batch = "task-contexts/" + workspace + "/"
                        + ids.stream().map(UUID::toString).collect(Collectors.joining(","));
                // An archived task still belongs to its board. Foreign and unknown tasks are reported as missing.
                var expected = ids.stream().map(id -> id + ":" + (id.equals(task) || id.equals(archived) ? board : "-"))
                        .collect(Collectors.toSet());
                var lines = reads.get("board", batch).lines().toList();
                assertEquals(100, lines.size());
                assertEquals(expected, java.util.Set.copyOf(lines));
                for (int extra : new int[] {1, 6, 40}) {
                    assertEquals(400, status(origin, key, "notification", batch + ("," + UUID.randomUUID()).repeat(extra)));
                }

                // The email check asks the same way, but only an active task may still be mentioned in an email.
                var active = ids.stream().map(id -> id + ":" + (id.equals(task) ? board : "-")).collect(Collectors.toSet());
                lines = reads.get("board", "active-" + batch).lines().toList();
                assertEquals(100, lines.size());
                assertEquals(active, java.util.Set.copyOf(lines));
                assertEquals(403, status(origin, key, "gitci", "active-task-contexts/" + workspace + "/" + task));

                // Cleanup asks what still exists. An archived board can come back, so it does.
                UUID archivedBoard = UUID.randomUUID();
                store.createBoard(archivedBoard, workspace, "Archived board");
                jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", archivedBoard);
                UUID unknownBoard = UUID.randomUUID();
                assertEquals(java.util.Set.of(board + ":true", archivedBoard + ":true", foreignBoard + ":false",
                        unknownBoard + ":false"), java.util.Set.copyOf(reads.get("board", "known-boards/" + workspace + "/"
                                + board + "," + archivedBoard + "," + foreignBoard + "," + unknownBoard).lines().toList()));
                assertEquals(403, status(origin, key, "gitci", "known-boards/" + workspace + "/" + board));

                UUID first = UUID.randomUUID();
                UUID second = UUID.randomUUID();
                for (UUID watched : List.of(task, archived, foreign)) {
                    jdbc.update("INSERT INTO task_watchers(task_id, user_id, created_at) VALUES (?, ?, now()),"
                            + " (?, ?, now() - interval '1 hour')", watched, second, watched, first);
                }
                assertEquals(first + "\n" + second, reads.get("board", "watchers/" + workspace + "/" + task));
                assertEquals("", reads.get("board", "watchers/" + workspace + "/" + archived));
                assertEquals("", reads.get("board", "watchers/" + workspace + "/" + foreign));
                assertEquals("", reads.get("board", "watchers/" + foreignWorkspace + "/" + task));
                assertEquals(403, status(origin, key, "gitci", "watchers/" + workspace + "/" + task));
                assertEquals(403, status(origin, key, "auth", "watchers/" + workspace + "/" + task));

                String excerpt = "comment-excerpt/" + workspace + "/" + task + "/";
                String markup = "<script>alert('x')</script> R&D";
                UUID hostile = comment(jdbc, task, " \u202E" + markup + "\u0007\u2066\u001B[31m\r\n\tnext\u009F ");
                assertEquals(markup + "[31m\n\tnext", reads.get("board", excerpt + hostile));
                assertEquals("🚀".repeat(160), reads.get("board", excerpt + comment(jdbc, task, "🚀".repeat(400))));
                assertEquals("a".repeat(159), reads.get("board", excerpt + comment(jdbc, task, "a".repeat(159) + "  b")));
                assertEquals("", reads.get("board", excerpt + UUID.randomUUID()));
                assertEquals("", reads.get("board", excerpt + comment(jdbc, archived, "Archived task")));
                UUID elsewhere = comment(jdbc, foreign, "Foreign secret");
                assertEquals("", reads.get("board", excerpt + elsewhere));
                assertEquals("", reads.get("board", "comment-excerpt/" + workspace + "/" + foreign + "/" + elsewhere));
                assertEquals("", reads.get("board", "comment-excerpt/" + foreignWorkspace + "/" + task + "/" + hostile));
                for (String caller : List.of("gitci", "auth", "ai", "gateway")) {
                    assertEquals(403, status(origin, key, caller, excerpt + hostile));
                }
                assertEquals(400, status(origin, key, "notification", "comment-excerpt/" + workspace + "/" + task));
                assertEquals(400, status(origin, key, "notification", excerpt + hostile + "/" + hostile));
                assertEquals(400, status(origin, key, "notification", excerpt + "all"));
                assertEquals(403, status(origin, new byte[32], "notification", excerpt + hostile));
            } finally {
                server.stop(0);
            }
        }
    }

    private static UUID comment(JdbcTemplate jdbc, UUID task, String content) {
        return jdbc.queryForObject("INSERT INTO task_comments(task_id, author_id, content) VALUES (?, ?, ?) RETURNING id",
                UUID.class, task, UUID.randomUUID(), content);
    }

    private static int status(String origin, byte[] key, String caller, String resource) throws Exception {
        String path = "/reads/" + caller + "/" + java.time.Instant.now().getEpochSecond() + "/" + resource;
        try (var client = java.net.http.HttpClient.newHttpClient()) {
            return client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(origin + path))
                    .header("X-Read", SplitRuntimeEndpoints.hmac(key, "board" + path)).build(),
                    java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }
}
