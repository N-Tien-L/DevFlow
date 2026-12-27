package io.devflow.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import io.devflow.split.board.BoardSplitJdbcStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

/** Auth may ask only whether a workspace has an active board, and only Auth may ask it this way. */
class AuthDefaultBoardReadTest {

    @Test
    void onlyAuthLearnsWhetherTheWorkspaceHasTheActiveBoard() throws Exception {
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
            UUID active = UUID.randomUUID();
            UUID archived = UUID.randomUUID();
            UUID foreign = UUID.randomUUID();
            store.createBoard(active, workspace, "Active");
            store.createBoard(archived, workspace, "Archived");
            store.createBoard(foreign, UUID.randomUUID(), "Foreign");
            jdbc.update("UPDATE boards SET is_archived=true WHERE id=?", archived);

            byte[] key = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
            var answered = new AtomicInteger();
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
            ScopedReads.registerHandler(server, "board", key, parts -> {
                answered.incrementAndGet();
                return BoardApplication.scopedRead(jdbc, parts);
            });
            server.start();
            try {
                String origin = "http://127.0.0.1:" + server.getAddress().getPort();
                String target = "/" + workspace + "/";
                var auth = new ScopedReads("auth", key, owner -> origin);
                assertEquals("true", auth.get("board", "default-board" + target + active));
                assertEquals("false", auth.get("board", "default-board" + target + archived));
                assertEquals("false", auth.get("board", "default-board" + target + foreign));
                assertEquals("false", auth.get("board", "default-board" + target + UUID.randomUUID()));

                int allowed = answered.get();
                for (String caller : new String[] {"gitci", "notification", "ai", "gateway", "board"}) {
                    var other = new ScopedReads(caller, key, owner -> origin);
                    assertThrows(IllegalStateException.class,
                            () -> other.get("board", "default-board" + target + active), caller);
                }
                for (String read : new String[] {"board", "task", "task-visible", "task-context", "assignees"}) {
                    assertThrows(IllegalStateException.class, () -> auth.get("board", read + target + active), read);
                }
                assertEquals(allowed, answered.get(), "a refused read reached the database");
            } finally {
                server.stop(0);
            }
        }
    }
}
