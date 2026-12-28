package io.devflow.split;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.internal.AttachmentDeletionWorker;
import io.devflow.board.internal.storage.ObjectNotFoundException;
import io.devflow.board.internal.storage.ObjectStorageClient;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

/**
 * Task attachments and their two jobs in the split Board (W2B.4), against the MinIO image of the split stack.
 * Ports the monolith's H2 and MinIO attachment tests. Task deletion stays closed in the split until W6.
 */
class BoardAttachmentSplitIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow_board");
    private static final GenericContainer<?> MINIO = new GenericContainer<>(new ImageFromDockerfile()
            .withFileFromPath("Dockerfile", Path.of("../../deploy/split/minio/Dockerfile")))
            .withEnv("MINIO_ROOT_USER", "test-access-key")
            .withEnv("MINIO_ROOT_PASSWORD", "test-secret-key")
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/ready").forPort(9000));
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_WORKSPACE = UUID.randomUUID();
    private static final UUID FOREIGN_USER = UUID.randomUUID();
    private static final byte[] KEY = UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8);
    private static final Map<UUID, String> ROLES = new ConcurrentHashMap<>();
    private static final AtomicBoolean ACCESS_AVAILABLE = new AtomicBoolean(true);
    private static final AtomicBoolean SESSION_REVOKED = new AtomicBoolean(false);
    private static final List<io.devflow.board.api.BoardMutationMessage> HINTS = new CopyOnWriteArrayList<>();

    @TempDir static Path temp;
    private static JdbcTemplate jdbc;
    private static DriverManagerDataSource runtime;
    private static HttpServer auth;
    private static HttpServer reads;
    /** The network between Board and storage, and between the browser and storage. */
    private static Relay internal;
    private static Relay published;
    private static List<String> baseArguments;
    private static List<String> gatewayArguments;
    private static ServletWebServerApplicationContext owner;
    private static ServletWebServerApplicationContext gateway;

    @BeforeAll
    static void startStack() throws IOException {
        POSTGRES.start();
        MINIO.start();
        internal = new Relay(MINIO.getHost(), MINIO.getMappedPort(9000));
        published = new Relay(MINIO.getHost(), MINIO.getMappedPort(9000));
        var migration = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(migration);
        jdbc.execute("CREATE SCHEMA history");
        jdbc.execute("CREATE EXTENSION pgcrypto");
        jdbc.execute("CREATE EXTENSION pg_trgm");
        Database.configureFlyway(migration, "classpath:db/migration").migrate();
        jdbc.execute("CREATE ROLE board_runtime LOGIN PASSWORD 'local-test-only'");
        jdbc.execute("GRANT USAGE ON SCHEMA public TO board_runtime");
        jdbc.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO board_runtime");
        runtime = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "board_runtime", "local-test-only");

        Path keyFile = Files.write(temp.resolve("split.key"), KEY);
        // The keys arrive as files, one per property, as compose.split.web.yml mounts them.
        Path secrets = Files.createDirectory(temp.resolve("board-config"));
        Files.writeString(secrets.resolve("devflow.storage.access-key"), "test-access-key\n");
        Files.writeString(secrets.resolve("devflow.storage.secret-key"), "test-secret-key\n");
        auth = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        auth.createContext("/", BoardAttachmentSplitIntegrationTest::authDecision);
        auth.start();
        reads = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 16);
        ScopedReads.registerHandler(reads, "auth", KEY, parts -> "true");
        reads.start();
        String authUrl = "--devflow.split.auth-url=http://127.0.0.1:" + auth.getAddress().getPort();
        String key = "--devflow.split.internal-secret-file=" + keyFile;
        baseArguments = List.of(authUrl, key,
                "--devflow.split.auth-reads-url=http://127.0.0.1:" + reads.getAddress().getPort(),
                "--spring.config.import=configtree:" + secrets + "/",
                "--devflow.storage.enabled=true",
                "--devflow.storage.endpoint=http://127.0.0.1:" + internal.port(),
                "--devflow.storage.public-endpoint=http://localhost:" + published.port(),
                "--devflow.storage.max-file-bytes=2048",
                "--devflow.storage.max-attachments-per-task=2",
                "--devflow.storage.workspace-quota-bytes=3072",
                "--devflow.storage.rate-limit.capacity=10",
                "--devflow.storage.rate-limit.refill-seconds=60");
        owner = board("--devflow.board.recurring.enabled=false", "--devflow.storage.cleanup.worker-enabled=false");
        gatewayArguments = List.of(authUrl, key);
        gateway = gatewayFor(owner);
    }

    @AfterAll
    static void closeStack() {
        if (gateway != null) gateway.close();
        if (owner != null) owner.close();
        if (auth != null) auth.stop(0);
        if (reads != null) reads.stop(0);
        if (internal != null) internal.close();
        if (published != null) published.close();
        HTTP.close();
        MINIO.close();
        POSTGRES.close();
    }

    @BeforeEach
    void reset() {
        ACCESS_AVAILABLE.set(true);
        SESSION_REVOKED.set(false);
        internal.restore();
        // All tests share the workspace quota.
        jdbc.update("DELETE FROM task_attachments");
        jdbc.update("DELETE FROM attachment_deletion_outbox");
        jdbc.update("UPDATE board_recurring_tasks SET enabled = false");
    }

    @Test
    void aFileGoesThroughSignedUrlsIsConfirmedOnceAndDeleted() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        byte[] png = png(512);

        var presigned = presign(member, card, "../../etc/screen shot.png", "image/png", png.length, 200);
        UUID attachment = UUID.fromString(presigned.path("attachmentId").asText());
        String uploadUrl = presigned.path("uploadUrl").asText();
        assertThat(presigned.path("sanitizedFilename").asText()).isEqualTo("screen shot.png");
        assertThat(presigned.path("requiredHeaders").path("Content-Type").asText()).isEqualTo("image/png");
        assertThat(presigned.has("objectKey")).isFalse();
        // Signed for the public address, which only the browser uses.
        assertThat(uploadUrl).startsWith("http://localhost:" + published.port() + "/devflow-attachments/staging/");
        assertThat(cardCount(member, card)).isZero();

        assertThat(put(uploadUrl, "image/png", png)).isEqualTo(200);
        var confirmed = json(call("POST", card.attachments(), member, Map.of("attachmentId", attachment), 201));
        assertThat(confirmed.path("id").asText()).isEqualTo(attachment.toString());
        assertThat(confirmed.path("image").asBoolean()).isTrue();
        assertThat(cardCount(member, card)).isEqualTo(1);
        await(() -> HINTS.stream().anyMatch(hint -> hint.boardId().equals(card.board())
                && hint.type() == BoardMutationType.CARD_ATTACHMENTS_CHANGED));

        long audits = count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", card.task());
        reject("POST", card.attachments(), member, Map.of("attachmentId", attachment),
                409, "ATTACHMENT_ALREADY_CONFIRMED");
        assertThat(count("SELECT count(*) FROM board_audit_events WHERE resource_id=?", card.task())).isEqualTo(audits);
        var listed = json(call("GET", card.attachments(), member, null, 200));
        assertThat(listed.path("items")).hasSize(1);
        assertThat(listed.path("workspaceUsedBytes").asLong()).isEqualTo(png.length);
        assertThat(cardCount(member, card)).isEqualTo(1);

        String downloadUrl = json(call("GET", "/api/v1/attachments/" + attachment + "/download", member, null, 200))
                .path("downloadUrl").asText();
        assertThat(downloadUrl).startsWith("http://localhost:" + published.port() + "/");
        var downloaded = get(downloadUrl);
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(png);
        assertThat(downloaded.headers().firstValue("Content-Disposition"))
                .hasValueSatisfying(value -> assertThat(value).startsWith("attachment"));

        call("DELETE", "/api/v1/attachments/" + attachment, member, null, 204);
        assertThat(cardCount(member, card)).isZero();
        reject("GET", "/api/v1/attachments/" + attachment + "/download", member, null, 404, "RESOURCE_NOT_FOUND");
        await(() -> status(downloadUrl) == 404);
    }

    @Test
    void wrongTypesSizesAndContentAreRefused() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        for (var refused : List.of(List.of("page.html", "text/html"), List.of("image.svg", "image/svg+xml"),
                List.of("tool.exe", "application/octet-stream"))) {
            call("POST", card.attachments() + "/presign", member,
                    Map.of("filename", refused.get(0), "contentType", refused.get(1), "byteSize", 100), 400);
        }
        reject("POST", card.attachments() + "/presign", member,
                Map.of("filename", "big.png", "contentType", "image/png", "byteSize", 2049), 413, "FILE_TOO_LARGE");
        assertThat(rows()).isZero();

        byte[] binary = {0x4D, 0x5A, (byte) 0x90, 0x00, 0x03, 0x00, 0x00, 0x00};
        refuseContent(member, card, "fake.png", binary, "EXECUTABLE_FILE_REJECTED");
        refuseContent(member, card, "spoof.png", "%PDF-1.7\nbody".getBytes(StandardCharsets.US_ASCII),
                "MIME_TYPE_MISMATCH");

        // The signature covers the declared size, so storage refuses a different one.
        var presigned = presign(member, card, "small.png", "image/png", 100, 200);
        assertThat(put(presigned.path("uploadUrl").asText(), "image/png", png(200))).isEqualTo(403);
        reject("POST", card.attachments(), member, Map.of("attachmentId", presigned.path("attachmentId").asText()),
                400, "UPLOAD_NOT_FOUND");
    }

    @Test
    void limitsAndExpiredReservationsBehaveAsInTheMonolith() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        var other = card(member);
        UUID ready = upload(member, card, png(1500));
        var pending = presign(member, card, "abandoned.png", "image/png", 500, 200);
        reject("POST", card.attachments() + "/presign", member,
                Map.of("filename", "third.png", "contentType", "image/png", "byteSize", 100),
                409, "TASK_ATTACHMENT_LIMIT_REACHED");
        reject("POST", other.attachments() + "/presign", member,
                Map.of("filename", "too-much.png", "contentType", "image/png", "byteSize", 1500),
                409, "WORKSPACE_STORAGE_QUOTA_EXCEEDED");

        String uploaded = pending.path("uploadUrl").asText();
        assertThat(put(uploaded, "image/png", png(500))).isEqualTo(200);
        jdbc.update("UPDATE task_attachments SET expires_at = now() - interval '1 hour'");
        assertThat(owner.getBean(AttachmentDeletionWorker.class).sweepExpiredPending()).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT id FROM task_attachments", UUID.class)).containsExactly(ready);
        // What is left is the delayed sweep of the confirmed file's staging key.
        await(() -> count("SELECT count(*) FROM attachment_deletion_outbox WHERE workspace_id=? "
                + "AND next_attempt_at <= now()", WORKSPACE) == 0);
        presign(member, other, "now-fits.png", "image/png", 1500, 200);
    }

    @Test
    void oneUserCannotReserveWithoutLimit() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        Object refused = Map.of("filename", "page.html", "contentType", "text/html", "byteSize", 1);
        for (int index = 0; index < 10; index++) call("POST", card.attachments() + "/presign", member, refused, 400);
        reject("POST", card.attachments() + "/presign", member, refused, 429, "RATE_LIMIT_EXCEEDED");
    }

    @Test
    void foreignAndAnonymousCallersAreRefusedBeforeAnyStorageCall() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        UUID attachment = upload(member, card, png(64));
        UUID unfinished = UUID.fromString(presign(member, card, "later.png", "image/png", 64, 200)
                .path("attachmentId").asText());
        int before = internal.requests();

        for (var route : routes(card, attachment, unfinished)) {
            reject(route.method(), route.path(), FOREIGN_USER, route.body(), 404, "RESOURCE_NOT_FOUND");
            send(route.method(), route.path(), null, route.body(), 401);
            try {
                SESSION_REVOKED.set(true);
                call(route.method(), route.path(), member, route.body(), 401);
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(false);
                call(route.method(), route.path(), member, route.body(), 503);
            } finally {
                SESSION_REVOKED.set(false);
                ACCESS_AVAILABLE.set(true);
            }
        }
        for (String unknown : List.of("/api/v1/attachments/" + UUID.randomUUID() + "/download",
                "/api/v1/tasks/" + UUID.randomUUID() + "/attachments")) {
            reject("GET", unknown, member, null, 404, "RESOURCE_NOT_FOUND");
        }
        assertThat(internal.requests()).isEqualTo(before);
        assertThat(rows()).isEqualTo(2);

        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", card.board());
        reject("POST", card.attachments() + "/presign", member,
                Map.of("filename", "late.png", "contentType", "image/png", "byteSize", 10), 409, "BOARD_ARCHIVED");
        reject("DELETE", "/api/v1/attachments/" + attachment, member, null, 409, "BOARD_ARCHIVED");
        call("GET", card.attachments(), member, null, 200);
    }

    @Test
    void storageThatIsDownAnswers503AndLeavesNoRow() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        UUID attachment = upload(member, card, png(64));
        var pending = presign(member, card, "later.png", "image/png", 64, 200);
        UUID unfinished = UUID.fromString(pending.path("attachmentId").asText());
        var other = card(member);
        // A process of its own, so that the failures here open no circuit for the other tests.
        try (var process = new Process()) {
            internal.cut();
            for (var route : routes(other, attachment, unfinished)) {
                String path = route.path().equals(other.attachments()) && "POST".equals(route.method())
                        ? card.attachments() : route.path();
                var response = process.send(route.method(), path, member, route.body(), 503);
                assertThat(json(response).path("code").asText()).isEqualTo("STORAGE_UNAVAILABLE");
            }
            assertThat(rows()).isEqualTo(2);
            process.send("GET", "/api/v1/boards/" + card.board(), member, null, 200);
            process.send("GET", "/api/v1/columns/" + card.column() + "/tasks", member, null, 200);
            process.send("GET", "/api/v1/attachments/" + attachment + "/download", FOREIGN_USER, null, 404);

            internal.restore();
            process.send("GET", card.attachments(), member, null, 200);
        }
    }

    @Test
    void storageThatHangsAnswers503AndLeavesNoRow() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        try (var process = new Process()) {
            internal.delay("HEAD ", Duration.ofSeconds(30));
            long started = System.nanoTime();
            process.send("POST", card.attachments() + "/presign", member,
                    Map.of("filename", "a.png", "contentType", "image/png", "byteSize", 10), 503);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(8));
            process.send("GET", "/api/v1/boards/" + card.board(), member, null, 200);
        }
        // This time Board gives up first, so its work is over when the answer arrives.
        try (var process = new Process("--devflow.storage.read-timeout=200ms")) {
            assertThat(json(process.send("POST", card.attachments() + "/presign", member,
                    Map.of("filename", "a.png", "contentType", "image/png", "byteSize", 10), 503)).path("code").asText())
                    .isEqualTo("STORAGE_UNAVAILABLE");
            assertThat(rows()).isZero();
        } finally {
            internal.restore();
        }
    }

    @Test
    void aCopyThatOutlivesTheRequestLeavesNothingBehind() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        byte[] png = png(64);
        var presigned = presign(member, card, "slow.png", "image/png", png.length, 200);
        assertThat(put(presigned.path("uploadUrl").asText(), "image/png", png)).isEqualTo(200);
        var storage = owner.getBean(ObjectStorageClient.class);
        var confirm = Map.of("attachmentId", presigned.path("attachmentId").asText());
        internal.delay("PUT ", Duration.ofSeconds(3));

        call("POST", card.attachments(), member, confirm, 503);
        // The copy finishes after the deadline, so nothing may be committed. Its deletion was stored before it began.
        String late = reservedCopies().getFirst();
        await(() -> exists(storage, late));
        assertThat(jdbc.queryForObject("SELECT status FROM task_attachments", String.class)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT next_attempt_at > now() + interval '60 seconds'"
                + " FROM attachment_deletion_outbox WHERE object_key=?", Boolean.class, late))
                .as("deleting it at once would miss a copy that is still running").isTrue();
        internal.restore();

        // The upload is still valid. The confirm that wins keeps its own copy, and only that one.
        call("POST", card.attachments(), member, confirm, 201);
        assertThat(reservedCopies()).containsExactly(late);
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = now()");
        owner.getBean(AttachmentDeletionWorker.class).processDue();
        await(() -> !exists(storage, late));
        assertThat(download(member, presigned.path("attachmentId").asText())).isEqualTo(png);
    }

    /** The first confirm copies file A. Before it commits, file B replaces the upload and a second confirm copies B. */
    @Test
    void aRefusedConfirmCannotChangeTheConfirmedFile() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        byte[] a = png(512);
        byte[] b = a.clone();
        b[511] = 42;
        var presigned = presign(member, card, "a.png", "image/png", a.length, 200);
        String id = presigned.path("attachmentId").asText();
        String url = presigned.path("uploadUrl").asText();
        var confirm = Map.of("attachmentId", id);
        var storage = owner.getBean(ObjectStorageClient.class);
        assertThat(put(url, "image/png", a)).isEqualTo(200);

        var copies = internal.holdCopies();
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = threads.submit(() -> call("POST", card.attachments(), member, confirm, 201));
            copies.awaitAnswer(); // A is copied, but the first confirm does not know it yet.
            assertThat(put(url, "image/png", b)).isEqualTo(200);
            var second = threads.submit(() -> call("POST", card.attachments(), member, confirm, 409));
            copies.awaitSecondRequest(); // The second confirm has checked B and wants to copy it.
            copies.releaseAnswer();
            first.get(5, TimeUnit.SECONDS);
            copies.releaseSecondRequest();
            assertThat(json(second.get(5, TimeUnit.SECONDS)).path("code").asText())
                    .isEqualTo("ATTACHMENT_ALREADY_CONFIRMED");
        } finally {
            internal.restore();
        }
        assertThat(download(member, id)).isEqualTo(a);

        String loser = reservedCopies().getFirst();
        assertThat(exists(storage, loser)).isTrue();
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = now()");
        owner.getBean(AttachmentDeletionWorker.class).processDue();
        await(() -> !exists(storage, loser));
        assertThat(download(member, id)).isEqualTo(a);
    }

    /** A confirm that is so slow that the cleanup took its copy must not commit a file that may be gone. */
    @Test
    void aConfirmWhoseCopyIsBeingDeletedCanBeRepeated() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        byte[] png = png(64);
        var presigned = presign(member, card, "a.png", "image/png", png.length, 200);
        assertThat(put(presigned.path("uploadUrl").asText(), "image/png", png)).isEqualTo(200);
        var confirm = Map.of("attachmentId", presigned.path("attachmentId").asText());
        var copies = internal.holdCopies();
        try (var threads = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var slow = threads.submit(() -> call("POST", card.attachments(), member, confirm, 503));
            copies.awaitAnswer();
            // What a cleanup does when it claims the copy.
            jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = next_attempt_at + interval '1 minute'");
            copies.releaseAnswer();
            assertThat(json(slow.get(5, TimeUnit.SECONDS)).path("code").asText()).isEqualTo("STORAGE_UNAVAILABLE");
        } finally {
            internal.restore();
        }
        assertThat(jdbc.queryForObject("SELECT status FROM task_attachments", String.class)).isEqualTo("PENDING");
        call("POST", card.attachments(), member, confirm, 201);
        assertThat(download(member, presigned.path("attachmentId").asText())).isEqualTo(png);
    }

    private static List<String> reservedCopies() {
        return jdbc.queryForList("SELECT object_key FROM attachment_deletion_outbox"
                + " WHERE object_key ~ '^workspaces/[^/]+/tasks/[^/]+/[^/]+/' ORDER BY created_at", String.class);
    }

    private byte[] download(UUID member, String attachment) throws Exception {
        return get(json(call("GET", "/api/v1/attachments/" + attachment + "/download", member, null, 200))
                .path("downloadUrl").asText()).body();
    }

    @Test
    void storageThatIsOffAnswers503AndTheOtherRoutesWork() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        try (var process = new Process("--devflow.storage.enabled=false")) {
            var refused = process.send("POST", card.attachments() + "/presign", member,
                    Map.of("filename", "a.png", "contentType", "image/png", "byteSize", 10), 503);
            assertThat(json(refused).path("code").asText()).isEqualTo("STORAGE_UNAVAILABLE");
            process.send("GET", card.attachments(), member, null, 503);
            process.send("GET", "/api/v1/boards/" + card.board(), member, null, 200);
        }
        assertThat(rows()).isZero();
    }

    @Test
    void aDeletionThatFailedIsFinishedByTheJobAfterARestart() throws Exception {
        UUID member = UUID.randomUUID();
        var card = card(member);
        UUID attachment = upload(member, card, png(64));
        String downloadUrl = json(call("GET", "/api/v1/attachments/" + attachment + "/download", member, null, 200))
                .path("downloadUrl").asText();
        try (var process = new Process()) {
            internal.refuseDeletes();
            process.send("DELETE", "/api/v1/attachments/" + attachment, member, null, 204);
            await(() -> jdbc.queryForObject("SELECT coalesce(max(attempts), 0) FROM attachment_deletion_outbox "
                    + "WHERE next_attempt_at <= now() + interval '2 minutes'", Integer.class) > 0);
        }
        assertThat(status(downloadUrl)).isEqualTo(200);
        internal.restore();
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = now()");

        try (var restarted = board("--devflow.board.recurring.enabled=false",
                "--devflow.storage.cleanup.retry-delay=PT0.2S")) {
            await(() -> status(downloadUrl) == 404);
        }
    }

    @Test
    void theJobsRunByThemselvesAndASlowStorageDoesNotStopRecurringTasks() throws Exception {
        UUID admin = UUID.randomUUID();
        ROLES.put(admin, "ADMIN");
        var card = card(admin);
        upload(admin, card, png(64));
        presign(admin, card, "expired.png", "image/png", 64, 200);
        jdbc.update("UPDATE task_attachments SET expires_at = now() - interval '1 hour' WHERE status = 'PENDING'");
        jdbc.update("""
                INSERT INTO attachment_deletion_outbox
                    (id, object_key, workspace_id, attempts, next_attempt_at, created_at)
                VALUES (gen_random_uuid(), 'workspaces/slow', ?, 0, now(), now())
                """, WORKSPACE);
        var release = internal.holdDeletes();
        long before = count("SELECT count(*) FROM tasks WHERE column_id=?", card.column());

        try (var jobs = board("--devflow.board.recurring.poll-interval=PT0.2S",
                "--devflow.storage.read-timeout=60s",
                "--devflow.storage.cleanup.retry-delay=PT0.2S",
                "--devflow.storage.cleanup.pending-sweep-delay=PT0.5S")) {
            await(() -> internal.held() > 0);
            call("POST", "/api/v1/boards/" + card.board() + "/recurring-tasks", admin, Map.of(
                    "columnId", card.column(), "cadence", "DAILY", "intervalValue", 1, "title", "Beside a slow delete",
                    "nextRunAt", Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS).toString()),
                    201);
            await(() -> count("SELECT count(*) FROM tasks WHERE column_id=?", card.column()) == before + 1);
            await(() -> count("SELECT count(*) FROM task_attachments WHERE status='PENDING' AND workspace_id=?",
                    WORKSPACE) == 0);
            // The delete is still waiting for storage.
            assertThat(count("SELECT count(*) FROM attachment_deletion_outbox WHERE object_key='workspaces/slow' "
                    + "AND workspace_id=?", WORKSPACE)).isEqualTo(1);
            release.countDown();
            await(() -> count("SELECT count(*) FROM attachment_deletion_outbox WHERE object_key='workspaces/slow' "
                    + "AND workspace_id=?", WORKSPACE) == 0);
        } finally {
            release.countDown();
        }
    }

    private record Card(UUID board, UUID column, UUID task) {
        String attachments() {
            return "/api/v1/tasks/" + task + "/attachments";
        }
    }

    private record Route(String method, String path, Object body) {}

    private static List<Route> routes(Card card, UUID attachment, UUID unfinished) {
        return List.of(
                new Route("POST", card.attachments() + "/presign",
                        Map.of("filename", "a.png", "contentType", "image/png", "byteSize", 10)),
                new Route("POST", card.attachments(), Map.of("attachmentId", unfinished)),
                new Route("GET", card.attachments(), null),
                new Route("GET", "/api/v1/attachments/" + attachment + "/download", null),
                new Route("DELETE", "/api/v1/attachments/" + attachment, null));
    }

    /** A second Board process with its own gateway. */
    private static final class Process implements AutoCloseable {
        private final ServletWebServerApplicationContext process;
        private final ServletWebServerApplicationContext front;

        Process(String... extra) {
            var arguments = new ArrayList<>(List.of("--devflow.board.recurring.enabled=false",
                    "--devflow.storage.cleanup.worker-enabled=false"));
            arguments.addAll(Arrays.asList(extra));
            process = board(arguments.toArray(String[]::new));
            front = gatewayFor(process);
        }

        HttpResponse<String> send(String method, String path, UUID actor, Object body, int status) throws Exception {
            return exchange(front, method, path, actor, body, status);
        }

        @Override
        public void close() {
            front.close();
            process.close();
        }
    }

    private static Card card(UUID actor) throws Exception {
        UUID board = id(json(call("POST", "/api/v1/boards", actor,
                Map.of("workspaceId", WORKSPACE, "name", "Files " + UUID.randomUUID()), 201)));
        UUID column = id(json(call("POST", "/api/v1/boards/" + board + "/columns", actor,
                Map.of("name", "To do", "statusCategory", "TODO"), 201)));
        UUID task = id(json(call("POST", "/api/v1/columns/" + column + "/tasks", actor,
                Map.of("title", "With files"), 201)));
        return new Card(board, column, task);
    }

    private static JsonNode presign(UUID actor, Card card, String name, String type, long size, int status)
            throws Exception {
        return json(call("POST", card.attachments() + "/presign", actor,
                Map.of("filename", name, "contentType", type, "byteSize", size), status));
    }

    private static UUID upload(UUID actor, Card card, byte[] bytes) throws Exception {
        var presigned = presign(actor, card, "file.png", "image/png", bytes.length, 200);
        assertThat(put(presigned.path("uploadUrl").asText(), "image/png", bytes)).isEqualTo(200);
        UUID attachment = UUID.fromString(presigned.path("attachmentId").asText());
        call("POST", card.attachments(), actor, Map.of("attachmentId", attachment), 201);
        return attachment;
    }

    private static void refuseContent(UUID actor, Card card, String name, byte[] bytes, String code) throws Exception {
        var presigned = presign(actor, card, name, "image/png", bytes.length, 200);
        assertThat(put(presigned.path("uploadUrl").asText(), "image/png", bytes)).isEqualTo(200);
        reject("POST", card.attachments(), actor, Map.of("attachmentId", presigned.path("attachmentId").asText()),
                400, code);
        assertThat(rows()).isZero();
    }

    private static int cardCount(UUID actor, Card card) throws Exception {
        return json(call("GET", "/api/v1/columns/" + card.column() + "/tasks", actor, null, 200))
                .path("items").get(0).path("attachmentCount").asInt();
    }

    private static boolean exists(ObjectStorageClient storage, String key) {
        try {
            storage.headAndReadHeader(key, 8);
            return true;
        } catch (ObjectNotFoundException missing) {
            return false;
        }
    }

    private static int put(String url, String type, byte[] bytes) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).header("Content-Type", type)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpResponse<byte[]> get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private static int status(String url) {
        try {
            return get(url).statusCode();
        } catch (Exception failed) {
            return 0;
        }
    }

    private static byte[] png(int size) {
        byte[] data = new byte[size];
        System.arraycopy(new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}, 0, data, 0, 8);
        return data;
    }

    private static long rows() {
        return jdbc.queryForObject("SELECT count(*) FROM task_attachments", Long.class);
    }

    private static long count(String sql, UUID id) {
        return jdbc.queryForObject(sql, Long.class, id);
    }

    private static UUID id(JsonNode body) {
        return UUID.fromString(body.path("id").asText());
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(50);
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static HttpResponse<String> exchange(ServletWebServerApplicationContext server, String method,
            String path, UUID actor, Object body, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base(server) + path)).method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        if (actor != null) request.header("Authorization", "Bearer " + actor);
        if (body != null) request.header("Content-Type", "application/json");
        var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s %s", method, path, response.body()).isEqualTo(status);
        return response;
    }

    private static HttpResponse<String> send(String method, String path, UUID actor, Object body, int status)
            throws Exception {
        return exchange(gateway, method, path, actor, body, status);
    }

    private static HttpResponse<String> call(String method, String path, UUID actor, Object body, int status)
            throws Exception {
        return exchange(gateway, method, path, actor, body, status);
    }

    private static void reject(String method, String path, UUID actor, Object body, int status, String code)
            throws Exception {
        assertThat(json(call(method, path, actor, body, status)).path("code").asText()).isEqualTo(code);
    }

    private static JsonNode json(HttpResponse<String> response) throws IOException {
        return JSON.readTree(response.body());
    }

    private static String base(ServletWebServerApplicationContext server) {
        return "http://127.0.0.1:" + server.getWebServer().getPort();
    }

    private static ServletWebServerApplicationContext board(String... extra) {
        var arguments = new ArrayList<>(baseArguments);
        // A later value of the same option is added, not replaced, so drop the base one first.
        for (String option : extra) {
            String name = option.substring(0, option.indexOf('=') + 1);
            arguments.removeIf(argument -> argument.startsWith(name));
        }
        arguments.addAll(Arrays.asList(extra));
        return start("board", arguments.toArray(String[]::new));
    }

    private static ServletWebServerApplicationContext gatewayFor(ServletWebServerApplicationContext board) {
        var arguments = new ArrayList<>(gatewayArguments);
        arguments.add("--devflow.split.board-url=" + base(board));
        return start("", arguments.toArray(String[]::new));
    }

    private static ServletWebServerApplicationContext start(String service, String... args) {
        var app = new SpringApplication(Management.class);
        app.setDefaultProperties(Map.of("devflow.split.owner", service, "server.port", 0,
                "management.server.port", 0, "spring.main.banner-mode", "off"));
        app.addInitializers(context -> {
            var beans = context.getBeanFactory();
            beans.registerSingleton("ready", (BooleanSupplier) () -> true);
            beans.registerSingleton("onShutdown", (Runnable) () -> {});
            beans.registerSingleton("splitMeters", new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
            if (service.equals("board")) {
                BoardApplication.registerRest(runtime, beans);
                beans.registerSingleton("testHintSink", (BoardMutationHintSink) HINTS::add);
            }
        });
        return (ServletWebServerApplicationContext) app.run(args);
    }

    private static void authDecision(HttpExchange exchange) throws IOException {
        try (exchange) {
            var headers = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getRawPath();
            String caller = headers.getFirst(RequestSignature.CALLER);
            var received = new MockHttpServletRequest("GET", path);
            headers.forEach((name, values) -> values.forEach(value -> received.addHeader(name, value)));
            if (!RequestSignature.verify(KEY, caller, received)) {
                respond(exchange, 403, Map.of("code", "FORGED_INTERNAL_CALLER"));
                return;
            }
            if (SESSION_REVOKED.get() && !"gateway".equals(caller)) {
                respond(exchange, 401, Map.of("code", "SESSION_REVOKED"));
                return;
            }
            UUID actor = UUID.fromString(headers.getFirst("Authorization").substring("Bearer ".length()));
            UUID membership = actor.equals(FOREIGN_USER) ? FOREIGN_WORKSPACE : WORKSPACE;
            String role = actor.equals(FOREIGN_USER) ? "OWNER" : ROLES.getOrDefault(actor, "MEMBER");
            String expires = Instant.now().plusSeconds(3).toString();
            var fields = path.split("/");
            if (fields.length > 5 && path.startsWith("/internal/auth/workspaces/")) {
                if (!ACCESS_AVAILABLE.get()) {
                    respond(exchange, 503, Map.of("code", "AUTH_DEPENDENCY_UNAVAILABLE"));
                    return;
                }
                if (!membership.toString().equals(fields[4])) {
                    respond(exchange, 403, Map.of("code", "FORBIDDEN"));
                    return;
                }
                Object decision = "members".equals(fields[5])
                        ? Map.of("actorUserId", actor, "expiresAt", expires, "members",
                                Arrays.stream(fields[6].split(",")).collect(Collectors.toMap(id -> id, id -> true)))
                        : Map.of("actorUserId", actor, "expiresAt", expires, "role", role);
                respond(exchange, 200, decision);
            } else if ("/internal/auth/me/workspaces".equals(path)) {
                respond(exchange, 200, Map.of("actorUserId", actor, "expiresAt", expires,
                        "workspaces", List.of(Map.of("id", membership, "name", "Development", "role", role))));
            } else {
                respond(exchange, 200, Map.of("id", actor, "actorUserId", actor, "expiresAt", expires));
            }
        }
    }

    private static void respond(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    /** A TCP relay in front of storage that can be cut, or can refuse or hold deletes. */
    /** Orders two copies that overlap, which a delay alone cannot do reliably. */
    private static final class Copies {
        private final AtomicInteger requests = new AtomicInteger();
        private final CountDownLatch answered = new CountDownLatch(1);
        private final CountDownLatch answer = new CountDownLatch(1);
        private final CountDownLatch requested = new CountDownLatch(1);
        private final CountDownLatch request = new CountDownLatch(1);

        private void pass(boolean outbound, String start, String text) throws InterruptedException {
            if (outbound && start.startsWith("PUT ") && requests.incrementAndGet() == 2) {
                requested.countDown();
                request.await(10, TimeUnit.SECONDS);
            } else if (!outbound && requests.get() == 1 && text.contains("CopyObjectResult")) {
                answered.countDown();
                answer.await(10, TimeUnit.SECONDS);
            }
        }

        void awaitAnswer() throws InterruptedException {
            assertThat(answered.await(5, TimeUnit.SECONDS)).isTrue();
        }

        void awaitSecondRequest() throws InterruptedException {
            assertThat(requested.await(5, TimeUnit.SECONDS)).isTrue();
        }

        void releaseAnswer() {
            answer.countDown();
        }

        void releaseSecondRequest() {
            request.countDown();
        }

        void releaseAll() {
            releaseAnswer();
            releaseSecondRequest();
        }
    }

    private static final class Relay implements AutoCloseable {
        private final ServerSocket server;
        private final String host;
        private final int target;
        private final Set<Socket> open = ConcurrentHashMap.newKeySet();
        private final AtomicInteger requests = new AtomicInteger();
        private final AtomicInteger held = new AtomicInteger();
        private volatile boolean down;
        private volatile boolean refuseDeletes;
        private volatile CountDownLatch hold;
        private volatile String delayed;
        private volatile Duration delay;
        private volatile Copies copies;

        Relay(String host, int target) throws IOException {
            this.host = host;
            this.target = target;
            this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread.ofVirtual().start(this::accept);
        }

        int port() {
            return server.getLocalPort();
        }

        int requests() {
            return requests.get();
        }

        int held() {
            return held.get();
        }

        void cut() {
            down = true;
            open.forEach(Relay::shut);
        }

        void refuseDeletes() {
            refuseDeletes = true;
        }

        CountDownLatch holdDeletes() {
            held.set(0);
            return hold = new CountDownLatch(1);
        }

        /** Holds every request of one method for a while before storage sees it. */
        void delay(String method, Duration time) {
            delay = time;
            delayed = method;
        }

        /** Stops the answer to the first copy and the request of the second. */
        Copies holdCopies() {
            return copies = new Copies();
        }

        void restore() {
            Copies held = copies;
            copies = null;
            if (held != null) held.releaseAll();
            down = false;
            refuseDeletes = false;
            hold = null;
            delayed = null;
        }

        private void accept() {
            while (!server.isClosed()) {
                try {
                    Socket client = server.accept();
                    if (down) {
                        shut(client);
                        continue;
                    }
                    Socket upstream = new Socket(host, target);
                    open.add(client);
                    open.add(upstream);
                    Thread.ofVirtual().start(() -> pipe(client, upstream, true));
                    Thread.ofVirtual().start(() -> pipe(upstream, client, false));
                } catch (IOException closed) {
                    // The test is over or storage is gone.
                }
            }
        }

        private void pipe(Socket from, Socket to, boolean outbound) {
            byte[] buffer = new byte[16_384];
            try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
                for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                    String start = new String(buffer, 0, Math.min(read, 7), StandardCharsets.US_ASCII);
                    if (outbound && start.matches("(?s)(GET |PUT |HEAD |DELETE |POST ).*")) requests.incrementAndGet();
                    if (outbound && start.equals("DELETE ")) {
                        if (refuseDeletes) break;
                        CountDownLatch wait = hold;
                        if (wait != null) {
                            held.incrementAndGet();
                            wait.await(30, TimeUnit.SECONDS);
                        }
                    }
                    String method = delayed;
                    if (outbound && method != null && start.startsWith(method)) Thread.sleep(delay.toMillis());
                    Copies pair = copies;
                    if (pair != null) pair.pass(outbound, start, new String(buffer, 0, read, StandardCharsets.US_ASCII));
                    out.write(buffer, 0, read);
                    out.flush();
                }
            } catch (IOException closed) {
                // One side hung up.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                shut(from);
                shut(to);
            }
        }

        private static void shut(Socket socket) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }

        @Override
        public void close() {
            try {
                server.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            open.forEach(Relay::shut);
        }
    }
}
