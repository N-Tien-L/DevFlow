package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.devflow.split.board.BoardSplitJdbcStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class AiBoardTitlesReadTest {
    @Test
    void onlyAiReadsACappedListOfOneWorkspacesTaskTitles() throws Exception {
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
            UUID archived = store.createTask(workspace, board, column, "Archived task", List.of(), new ArrayList<>())
                    .resourceId();
            jdbc.update("UPDATE tasks SET is_archived=true, archived_at=now() WHERE id=?", archived);
            store.createTask(foreignWorkspace, foreignBoard, foreignColumn, "Foreign task", List.of(), new ArrayList<>());
            for (int i = 0; i < 52; i++) {
                store.createTask(workspace, board, column, "Task \"" + i + "\"\nsecond line", List.of(),
                        new ArrayList<>());
            }

            byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
            ScopedReads.registerHandler(server, "board", key, parts -> BoardApplication.scopedRead(jdbc, parts));
            server.start();
            try {
                String origin = "http://127.0.0.1:" + server.getAddress().getPort();
                var ai = new ScopedReads("ai", key, owner -> origin);

                var titles = new ObjectMapper().readValue(ai.get("board", "task-titles/" + workspace), String[].class);

                assertEquals(50, titles.length);
                assertEquals("Task \"0\"\nsecond line", titles[0]);
                assertEquals("Task \"49\"\nsecond line", titles[49]);
                assertEquals("[]", ai.get("board", "task-titles/" + UUID.randomUUID()));
                for (String caller : List.of("gateway", "auth", "gitci", "notification", "board")) {
                    var other = new ScopedReads(caller, key, owner -> origin);
                    assertThrows(IllegalStateException.class, () -> other.get("board", "task-titles/" + workspace));
                }
                assertThrows(IllegalStateException.class,
                        () -> ai.get("board", "task-titles/" + workspace + "/" + board));
                assertThrows(IllegalStateException.class, () -> ai.get("board", "task-titles/not-a-workspace"));
            } finally {
                server.stop(0);
            }
        }
    }
}
