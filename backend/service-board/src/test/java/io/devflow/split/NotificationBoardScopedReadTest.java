package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
                assertThrows(IllegalStateException.class,
                        () -> gitCiReads.get("board", "task-context/" + workspace + "/" + task));

                var ids = new ArrayList<>(List.of(task, foreign, archived));
                while (ids.size() < 100) ids.add(UUID.randomUUID());
                String batch = "task-contexts/" + workspace + "/"
                        + ids.stream().map(UUID::toString).collect(Collectors.joining(","));
                assertEquals(task + ":" + board, reads.get("board", batch));
                assertThrows(IllegalStateException.class, () -> reads.get("board", batch + "," + UUID.randomUUID()));
            } finally {
                server.stop(0);
            }
        }
    }
}
