package io.devflow.split;

import static io.devflow.split.SplitRuntimeEndpoints.hmac;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.devflow.split.ErasureCalls.Answer;
import io.devflow.split.ErasureCalls.Eraser;
import io.devflow.split.ErasureCalls.Subject;
import io.devflow.split.contract.transport.ConsumerDeliveryOutcome;
import io.devflow.split.contract.transport.SplitEventEnvelope;
import io.devflow.split.transport.JdbcSplitTransportStore;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What every service owes Auth when a workspace or an account is deleted. The tables come from the schema, so a table
 * that a later migration adds and the cleanup forgets makes these tests fail.
 */
@ExtendWith(OutputCaptureExtension.class)
abstract class ErasureContract {
    static final String MARKER = "split_erased_workspaces";
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    final UUID workspace = UUID.randomUUID();
    final UUID user = UUID.randomUUID();
    final UUID otherWorkspace = UUID.randomUUID();
    final UUID otherUser = UUID.randomUUID();
    /** What Auth still has. */
    final Set<UUID> existing = ConcurrentHashMap.newKeySet();
    SchemaRows rows;
    ErasureCalls calls;
    private HttpServer server;
    private HttpServer auth;

    abstract String owner();

    abstract JdbcTemplate jdbc();

    abstract Map<Subject, Eraser> erasers();

    /** See {@link SchemaRows}. */
    abstract Map<String, String> values();

    abstract Set<String> notPeople();

    /** An event type that the service consumes. */
    abstract String lateEvent();

    /** Tables that belong to a workspace although neither a column nor a key says so. */
    Set<String> alsoOfWorkspace() {
        return Set.of();
    }

    /** Finishes what a cleanup leaves to a background worker, such as files. */
    void finishBackgroundWork(UUID erased) {
    }

    @BeforeEach
    void startServers() throws Exception {
        rows = new SchemaRows(jdbc(), values(), notPeople());
        var tables = rows.tables();
        tables.remove("flyway_schema_history");
        jdbc().execute("TRUNCATE " + String.join(", ", tables) + " CASCADE");
        existing.addAll(Set.of(otherWorkspace, otherUser));
        auth = server();
        ScopedReads.registerHandler(auth, "auth", KEY, path ->
                Boolean.toString(existing.contains(UUID.fromString(path[5]))));
        server = server();
        ErasureCalls.register(server, owner(), KEY, new ScopedReads(owner(), KEY, name -> origin(auth)), erasers());
        calls = new ErasureCalls(KEY, name -> origin(server));
    }

    @AfterEach
    void stopServers() {
        server.stop(0);
        auth.stop(0);
    }

    private static HttpServer server() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    private static String origin(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** One row in every table. The marker belongs to a deleted workspace only. */
    void fill(UUID workspace, UUID user) {
        jdbc().update("DELETE FROM " + MARKER);
        rows.fill(workspace, user);
        jdbc().update("DELETE FROM " + MARKER);
    }

    Answer erase(Subject subject, UUID id) {
        return calls.erase(owner(), subject, id, TIMEOUT);
    }

    void eraseCompletely(Subject subject, UUID id) {
        if (erase(subject, id) == Answer.PENDING) finishBackgroundWork(id);
        assertThat(erase(subject, id)).isEqualTo(Answer.ERASED);
    }

    @Test
    void everyRowOfTheWorkspaceGoesAndEveryOtherRowStays() {
        fill(otherWorkspace, otherUser);
        var before = dump();
        fill(workspace, user);
        var full = dump();
        before.forEach((table, old) -> {
            if (!MARKER.equals(table)) assertThat(full.get(table)).as(table).hasSizeGreaterThan(old.size());
        });

        eraseCompletely(Subject.WORKSPACE, workspace);

        var bound = rows.ofWorkspace();
        bound.addAll(alsoOfWorkspace());
        assertThat(bound).as("a cleanup of nothing proves nothing").hasSizeGreaterThan(5);
        var after = dump();
        after.forEach((table, now) -> {
            if (!MARKER.equals(table)) {
                assertThat(now).as(table).isEqualTo((bound.contains(table) ? before : full).get(table));
            }
        });
        assertThat(rows.naming(workspace)).containsExactly(MARKER);

        // Again, as the second pass does.
        assertThat(erase(Subject.WORKSPACE, workspace)).isEqualTo(Answer.ERASED);
        assertThat(dump()).isEqualTo(after);
    }

    @Test
    void noRowNamesTheDeletedUserAndNoOtherRowChanges() {
        if (!erasers().containsKey(Subject.USER)) return;
        fill(otherWorkspace, otherUser);
        var others = dump();
        fill(workspace, user);
        assertThat(rows.naming(user)).isNotEmpty();

        eraseCompletely(Subject.USER, user);

        assertThat(rows.naming(user)).isEmpty();
        var after = dump();
        others.forEach((table, kept) -> assertThat(after.get(table)).as(table).containsAll(kept));
        assertThat(erase(Subject.USER, user)).isEqualTo(Answer.ERASED);
        assertThat(dump()).isEqualTo(after);
    }

    /** A request that was allowed before the deletion can commit after the first pass. */
    @Test
    void whatIsWrittenAfterTheFirstPassGoesWithTheSecond() {
        for (Subject subject : erasers().keySet()) {
            UUID space = UUID.randomUUID();
            UUID person = UUID.randomUUID();
            UUID id = subject == Subject.USER ? person : space;
            fill(space, person);
            eraseCompletely(subject, id);
            // Only the erased side is the same again: rows of the other one are still there.
            fill(subject == Subject.USER ? UUID.randomUUID() : space,
                    subject == Subject.USER ? person : UUID.randomUUID());
            assertThat(rows.naming(id)).as("written late").isNotEmpty();
            eraseCompletely(subject, id);
            assertThat(rows.naming(id)).isSubsetOf(MARKER);
        }
    }

    @Test
    void onlyASignedCallOfAuthErasesAndOnlyWhatAuthNoLongerHas() throws Exception {
        fill(workspace, user);
        var before = dump();
        long now = Instant.now().getEpochSecond();
        String good = path("auth", now, "workspace", workspace.toString());

        assertThat(post(good, null)).as("no signature").isEqualTo(403);
        assertThat(post(good, sign(good, new byte[32], owner()))).as("another key").isEqualTo(403);
        assertThat(post(good, hmac(KEY, owner() + good))).as("the signature of a read").isEqualTo(403);
        assertThat(post(good, sign(good, KEY, "somebody"))).as("signed for another service").isEqualTo(403);
        assertThat(post(good, sign(path("auth", now, "workspace", otherWorkspace.toString()), KEY, owner())))
                .as("signed for another workspace").isEqualTo(403);
        for (String caller : List.of("gateway", "board", "gitci", "ai", "notification", "AUTH", "")) {
            assertThat(signed(path(caller, now, "workspace", workspace.toString()))).as(caller).isEqualTo(403);
        }
        for (long time : new long[] {now - 60, now + 60}) {
            assertThat(signed(path("auth", time, "workspace", workspace.toString()))).as("replayed").isEqualTo(403);
        }
        assertThat(send("GET", good, sign(good, KEY, owner()))).isEqualTo(403);
        for (String bad : List.of("no-uuid", workspace.toString().toUpperCase(), workspace + "%27", "")) {
            assertThat(signed(path("auth", now, "workspace", bad))).as(bad).isEqualTo(400);
        }
        assertThat(signed(path("auth", now, "board", workspace.toString()))).isEqualTo(400);
        if (!erasers().containsKey(Subject.USER)) {
            assertThat(signed(path("auth", now, "user", user.toString()))).isEqualTo(400);
        }

        existing.addAll(Set.of(workspace, user));
        for (Subject subject : erasers().keySet()) {
            UUID id = subject == Subject.USER ? user : workspace;
            assertThat(signed(path("auth", now, subject.path(), id.toString()))).as("Auth still has it").isEqualTo(409);
            assertThatThrownBy(() -> erase(subject, id)).isInstanceOf(IllegalStateException.class);
        }
        auth.stop(0);
        existing.clear();
        assertThat(signed(good)).as("Auth does not answer").isEqualTo(503);
        assertThat(dump()).isEqualTo(before);
    }

    /** PostgreSQL quotes the bad value in its message, so the log may only name the kind of the failure. */
    @Test
    void aFailedErasureLogsTheSqlStateAndNoValue(CapturedOutput output) throws Exception {
        var failing = server();
        try {
            ErasureCalls.register(failing, owner(), KEY, new ScopedReads(owner(), KEY, name -> origin(auth)),
                    Map.of(Subject.WORKSPACE, id -> {
                        jdbc().queryForObject("SELECT CAST(? AS integer)", Integer.class, id.toString());
                        return Answer.ERASED;
                    }));
            var broken = new ErasureCalls(KEY, name -> origin(failing));

            assertThatThrownBy(() -> broken.erase(owner(), Subject.WORKSPACE, workspace, TIMEOUT))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            failing.stop(0);
        }
        assertThat(output).contains("Erasure of a workspace failed: DataIntegrityViolationException (SQLState 22P02)")
                .doesNotContain(workspace.toString());
    }

    @Test
    void aLateEventOfTheWorkspaceIsAcknowledgedWithoutEffect() throws Exception {
        fill(otherWorkspace, otherUser);
        fill(workspace, user);
        eraseCompletely(Subject.WORKSPACE, workspace);
        var after = dump();
        var store = new JdbcSplitTransportStore(jdbc().getDataSource(), null);
        var handled = new ArrayList<UUID>();

        for (long sequence : new long[] {1, 1, 7}) {
            assertThat(store.consumeInTransaction(owner(), event(workspace, sequence), Instant.now(),
                    (conn, event) -> handled.add(event.eventId())))
                    .as("sequence " + sequence).isEqualTo(ConsumerDeliveryOutcome.STALE_SUPPRESSED);
        }
        assertThat(handled).isEmpty();
        assertThat(dump()).isEqualTo(after);

        assertThat(store.consumeInTransaction(owner(), event(otherWorkspace, 1), Instant.now(),
                (conn, event) -> handled.add(event.eventId())))
                .isEqualTo(ConsumerDeliveryOutcome.COMMITTED_AND_ACKED);
        assertThat(handled).hasSize(1);
    }

    private SplitEventEnvelope event(UUID workspace, long sequence) {
        return new SplitEventEnvelope(UUID.randomUUID(), lateEvent(), 1, Instant.now(), UUID.randomUUID(),
                UUID.randomUUID(), workspace, new UUID(0, workspace.getLeastSignificantBits()),
                "board".equals(owner()) ? "gitci" : "board", owner(), sequence, "{}");
    }

    Map<String, List<String>> dump() {
        var tables = new TreeSet<>(rows.tables());
        tables.remove("flyway_schema_history");
        return new TreeMap<>(rows.dump(tables));
    }

    private static String path(String caller, long time, String subject, String id) {
        return "/erase/" + caller + "/" + time + "/" + subject + "/" + id;
    }

    private static String sign(String path, byte[] key, String owner) {
        return hmac(key, "erase:" + owner + path);
    }

    private int signed(String path) throws Exception {
        return post(path, sign(path, KEY, owner()));
    }

    private int post(String path, String signature) throws Exception {
        return send("POST", path, signature);
    }

    private int send(String method, String path, String signature) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin(server) + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (signature != null) request.header("X-Erase", signature);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }
}
