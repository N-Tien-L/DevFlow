package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The worker that asks Board where the changed tasks are and tells the gateway. */
class GitCiActivityHintsTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);

    private final UUID workspace = UUID.randomUUID();
    private final List<JsonNode> relayed = new CopyOnWriteArrayList<>();
    private final List<String[]> reads = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private volatile Function<String[], String> board = path -> "";
    private HttpServer server;
    private GitCiActivityHints hints;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 32);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        ScopedReads.registerHandler(server, "board", KEY, path -> {
            reads.add(path);
            return board.apply(path);
        });
        server.createContext("/relay", exchange -> {
            try (exchange) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                boolean signed = RequestSignature.verify(KEY, "gitci", "POST", "/relay",
                        name -> exchange.getRequestHeaders().getOrDefault(name, List.of()), body);
                if (signed) relayed.add(JSON.readTree(body));
                exchange.sendResponseHeaders(signed ? 204 : 403, -1);
            }
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        hints = new GitCiActivityHints(new ScopedReads("gitci", KEY, owner -> origin),
                new RealtimeRelay("gitci", URI.create(origin + "/relay"), KEY, meters), meters);
    }

    @AfterEach
    void stop() {
        hints.close();
        server.stop(0);
    }

    @Test
    void sendsTheMonolithHintPerBoard() throws Exception {
        UUID alone = UUID.randomUUID();
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        UUID deleted = UUID.randomUUID();
        UUID boardA = UUID.randomUUID();
        UUID boardB = UUID.randomUUID();
        UUID columnA = UUID.randomUUID();
        UUID columnB = UUID.randomUUID();
        UUID columnC = UUID.randomUUID();
        board = path -> alone + ":" + boardA + ":" + columnA + "\n" + one + ":" + boardB + ":" + columnB + "\n"
                + two + ":" + boardB + ":" + columnC;
        hints.changed(workspace, new LinkedHashSet<>(List.of(alone, one, two, deleted)));
        await(() -> relayed.size() == 2);
        assertThat(reads).hasSize(1);
        assertThat(reads.getFirst()[4]).isEqualTo("task-columns");
        assertThat(reads.getFirst()[5]).isEqualTo(workspace.toString());

        var first = relayed.getFirst();
        assertThat(first.path("destination").asText()).isEqualTo("/topic/boards/" + boardA);
        var message = first.path("messages").get(0);
        assertThat(message.path("type").asText()).isEqualTo("CARD_UPDATED");
        assertThat(message.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(message.path("actorId").isNull()).isTrue();
        assertThat(message.path("data").path("taskId").asText()).isEqualTo(alone.toString());
        assertThat(message.path("data").path("columnId").asText()).isEqualTo(columnA.toString());
        assertThat(message.path("data").path("changedFields").toString()).isEqualTo("[\"gitActivity\"]");
        assertThat(message.path("data").path("refresh").toString()).isEqualTo("[\"TASK_LISTS\",\"TASK_DETAIL\"]");
        var several = relayed.getLast().path("messages").get(0).path("data");
        assertThat(several.path("taskId").isNull()).isTrue();
        assertThat(several.path("columnId").isNull()).isTrue();
        assertThat(several.path("affectedColumnIds").toString())
                .isEqualTo("[\"" + columnB + "\",\"" + columnC + "\"]");
    }

    @Test
    void anUnavailableBoardNeverDelaysTheCallerAndTheQueueIsBounded() throws Exception {
        board = path -> {
            try {
                Thread.sleep(5000);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            return "";
        };
        long start = System.nanoTime();
        for (int i = 0; i < 1000; i++) hints.changed(workspace, Set.of(UUID.randomUUID()));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        assertThat(meters.counter("devflow.split.gitci.activity.dropped").count()).isBetween(740.0, 744.0);
        assertThat(relayed).isEmpty();
    }

    @Test
    void aFailedReadLosesOnlyItsOwnHint() throws Exception {
        board = path -> {
            throw new IllegalStateException("Board database unavailable");
        };
        hints.changed(workspace, Set.of(UUID.randomUUID()));
        await(() -> meters.counter("devflow.split.gitci.activity.dropped").count() == 1);
        UUID task = UUID.randomUUID();
        board = path -> task + ":" + UUID.randomUUID() + ":" + UUID.randomUUID();
        hints.changed(workspace, Set.of(task));
        await(() -> relayed.size() == 1);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(10);
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
