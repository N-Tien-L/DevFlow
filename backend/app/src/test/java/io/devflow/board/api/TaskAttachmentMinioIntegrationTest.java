package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.AttachmentDeletionWorker;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.devflow.common.event.WorkspaceDeletedEvent;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * End-to-end Testcontainers PostgreSQL 17 + MinIO integration test proving real presigned PUT/GET,
 * TTL expiry enforcement by MinIO, magic-byte rejection cleanup, and GDPR object deletion on task,
 * board, and workspace deletion (T-067).
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "devflow.storage.enabled=true",
        "devflow.storage.mode=s3",
        "devflow.storage.bucket=devflow-attachments-test",
        "devflow.storage.region=us-east-1",
        "devflow.storage.access-key=devflowminio",
        "devflow.storage.secret-key=devflowminiosecret",
        "devflow.storage.path-style-access=true",
        "devflow.storage.presign-ttl-seconds=3",
        "devflow.storage.max-file-bytes=2048",
        "devflow.storage.workspace-quota-bytes=3072",
        "devflow.storage.cleanup.worker-enabled=false"
})
@AutoConfigureMockMvc
@Testcontainers
class TaskAttachmentMinioIntegrationTest {

    private static final String BUCKET = "devflow-attachments-test";
    private static final String ACCESS_KEY = "devflowminio";
    private static final String SECRET_KEY = "devflowminiosecret";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("devflow")
            .withUsername("devflow")
            .withPassword("devflow")
            .withStartupTimeout(Duration.ofMinutes(2));

    @Container
    private static final GenericContainer<?> MINIO =
            new GenericContainer<>(new ImageFromDockerfile()
                    .withFileFromClasspath("Dockerfile", "minio/Dockerfile"))
                    .withEnv("MINIO_ROOT_USER", ACCESS_KEY)
                    .withEnv("MINIO_ROOT_PASSWORD", SECRET_KEY)
                    .withCommand("server /data")
                    .withExposedPorts(9000)
                    .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000)
                            .withStartupTimeout(Duration.ofMinutes(2)));

    private static S3Client verificationClient;

    @DynamicPropertySource
    static void registerEndpoints(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        String endpoint = minioEndpoint();
        registry.add("devflow.storage.endpoint", () -> endpoint);
        registry.add("devflow.storage.public-endpoint", () -> endpoint);
    }

    @BeforeAll
    static void createBucket() {
        verificationClient = S3Client.builder()
                .endpointOverride(URI.create(minioEndpoint()))
                .region(Region.US_EAST_1)
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(ACCESS_KEY, SECRET_KEY)))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(true)
                        .chunkedEncodingEnabled(false)
                        .build())
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(3))
                        .socketTimeout(Duration.ofSeconds(5)))
                .build();
        verificationClient.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
    }

    @AfterAll
    static void closeVerificationClient() {
        if (verificationClient != null) {
            verificationClient.close();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired ObjectMapper json;
    @Autowired AttachmentDeletionWorker deletionWorker;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private UUID workspace;
    private UUID owner;
    private UUID board;
    private UUID column;
    private UUID task;
    private UUID secondTask;

    @BeforeEach
    void fixture() {
        owner = UUID.randomUUID();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name)
                VALUES (?, ?, 'test-hash', 'MinIO Owner')
                """, owner, owner + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id)
                VALUES (?, 'MinIO WS', ?, ?)
                """, workspace, "minio-" + workspace, owner);
        jdbc.update("""
                INSERT INTO workspace_members(workspace_id, user_id, role)
                VALUES (?, ?, 'OWNER')
                """, workspace, owner);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name)
                VALUES (?, ?, 'MinIO Board')
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category)
                VALUES (?, ?, 'Todo', 0, 'TODO')
                """, column, board);
        task = insertTask(column, 0);
        secondTask = insertTask(column, 1);
    }

    @Test
    void uploadsAndDownloadsViaRealMinioPresignedUrlsEnforcesTtlAndDeletesObjectsOnCascade() throws Exception {
        String auth = "Bearer " + tokens.generateAccessToken(owner, owner + "@devflow.test");
        byte[] pngBytes = buildPng(1024);

        // 1. Presign PUT (staging key only) and upload directly to real MinIO.
        JsonNode presigned = presign(auth, task, "architecture.png", "image/png", pngBytes.length);
        UUID attachmentId = UUID.fromString(presigned.get("attachmentId").asText());
        String uploadUrl = presigned.get("uploadUrl").asText();
        String objectKey = "workspaces/" + workspace + "/tasks/" + task + "/" + attachmentId;
        String stagingKey = "staging/" + objectKey;

        HttpResponse<Void> putResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(uploadUrl))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(pngBytes))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(putResponse.statusCode()).isEqualTo(200);
        assertThat(objectExistsInMinio(stagingKey)).isTrue();
        assertThat(objectExistsInMinio(objectKey)).isFalse();

        // 2. Confirm attachment (reads staging header with If-Match ETag and copies to immutable permanent key).
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", auth)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", attachmentId))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.image").value(true))
                .andExpect(jsonPath("$.filename").value("architecture.png"));
        assertThat(objectExistsInMinio(objectKey)).isTrue();

        // B1 regression against real MinIO: a second PUT of malicious bytes to the still-valid uploadUrl
        // after confirm CANNOT alter the permanent object served by GET /attachments/{id}/download!
        byte[] maliciousSameSize = new byte[pngBytes.length];
        maliciousSameSize[0] = 0x7F;
        maliciousSameSize[1] = 0x45;
        maliciousSameSize[2] = 0x4C;
        maliciousSameSize[3] = 0x46;
        HttpResponse<Void> overwriteAttempt = httpClient.send(
                HttpRequest.newBuilder(URI.create(uploadUrl))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(maliciousSameSize))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(overwriteAttempt.statusCode()).isEqualTo(200);

        // 3. Download via presigned GET before TTL expires -> still serves exact original PNG bytes.
        JsonNode download = json.readTree(mvc.perform(get("/api/v1/attachments/{id}/download", attachmentId)
                        .header("Authorization", auth))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String downloadUrl = download.get("downloadUrl").asText();

        HttpResponse<byte[]> getResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(downloadUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(getResponse.statusCode()).isEqualTo(200);
        assertThat(getResponse.body()).containsExactly(pngBytes);
        assertThat(getResponse.headers().firstValue("Content-Disposition").orElse(""))
                .startsWith("attachment; filename=\"architecture.png\"");

        // 4. Wait past configured 3s TTL -> MinIO rejects expired presigned GET URL with 403!
        Thread.sleep(4_200L);
        HttpResponse<String> expiredResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(downloadUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(expiredResponse.statusCode()).isEqualTo(403);

        // 5. Executable ELF payload disguised as PNG is rejected on confirm AND removed from MinIO staging.
        byte[] elfBytes = {0x7F, 0x45, 0x4C, 0x46, 0x02, 0x01, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00};
        JsonNode badPresign = presign(auth, task, "disguised.png", "image/png", elfBytes.length);
        UUID badId = UUID.fromString(badPresign.get("attachmentId").asText());
        String badKey = "workspaces/" + workspace + "/tasks/" + task + "/" + badId;
        String badStagingKey = "staging/" + badKey;
        HttpResponse<Void> badPut = httpClient.send(
                HttpRequest.newBuilder(URI.create(badPresign.get("uploadUrl").asText()))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(elfBytes))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(badPut.statusCode()).isEqualTo(200);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", auth)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", badId))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXECUTABLE_FILE_REJECTED"));
        assertThat(objectExistsInMinio(badKey)).isFalse();
        awaitDeletedFromMinio(badStagingKey);

        // 6. Deleting task via REST endpoint removes the PNG object from MinIO.
        mvc.perform(delete("/api/v1/tasks/{taskId}", task).header("Authorization", auth))
                .andExpect(status().isNoContent());
        awaitDeletedFromMinio(objectKey);

        // 7. Deleting board via REST endpoint removes objects across its tasks from MinIO.
        UUID board2 = UUID.randomUUID();
        UUID col2 = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'MinIO Board 2')", board2, workspace);
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, 'Todo', 0, 'TODO')",
                col2, board2);
        UUID board2Task = insertTask(col2, 0);
        String board2Key = uploadAndConfirmInMinio(auth, board2Task, "board-file.png", pngBytes);
        assertThat(objectExistsInMinio(board2Key)).isTrue();
        mvc.perform(delete("/api/v1/boards/{boardId}", board2).header("Authorization", auth))
                .andExpect(status().isNoContent());
        awaitDeletedFromMinio(board2Key);

        // 8. User deletion anonymizes uploader_id on surviving attachments while preserving files in MinIO.
        UUID member = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name) VALUES (?, ?, 'test-hash', 'MinIO Member')",
                member, member + "@devflow.test");
        jdbc.update("INSERT INTO workspace_members(workspace_id, user_id, role) VALUES (?, ?, 'MEMBER')",
                workspace, member);
        String memberAuth = "Bearer " + tokens.generateAccessToken(member, member + "@devflow.test");
        String wsObjectKey = uploadAndConfirmInMinio(memberAuth, secondTask, "workspace-file.png", pngBytes);
        assertThat(objectExistsInMinio(wsObjectKey)).isTrue();

        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> eventPublisher.publishEvent(new UserAccountDeletedEvent(member)));
        long anonymizeDeadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < anonymizeDeadline
                && !DeletedUser.ID.equals(jdbc.queryForObject(
                        "SELECT uploader_id FROM task_attachments WHERE object_key = ?", UUID.class, wsObjectKey))) {
            Thread.sleep(25);
        }
        assertThat(jdbc.queryForObject(
                "SELECT uploader_id FROM task_attachments WHERE object_key = ?", UUID.class, wsObjectKey))
                .isEqualTo(DeletedUser.ID);
        assertThat(objectExistsInMinio(wsObjectKey)).isTrue();

        // 9. Deleting workspace (GDPR cascade via WorkspaceDeletedEvent) removes remaining workspace objects from MinIO.
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> eventPublisher.publishEvent(new WorkspaceDeletedEvent(workspace, owner)));
        awaitDeletedFromMinio(wsObjectKey);
    }

    @Test
    void enforcesWorkspaceStorageQuotaAtomicallyAcrossTwoDifferentBoardsUnderConcurrency() throws Exception {
        String auth = "Bearer " + tokens.generateAccessToken(owner, owner + "@devflow.test");
        UUID boardB = UUID.randomUUID();
        UUID colB = UUID.randomUUID();
        jdbc.update("INSERT INTO boards(id, workspace_id, name) VALUES (?, ?, 'Concurrent Board B')",
                boardB, workspace);
        jdbc.update("INSERT INTO columns(id, board_id, name, position, status_category) VALUES (?, ?, 'Todo B', 0, 'TODO')",
                colB, boardB);
        UUID taskBoardA = task;
        UUID taskBoardB = insertTask(colB, 0);

        // Quota is 3072 bytes; 6 concurrent presigns of 1500 bytes across Board A and Board B -> at most 2 succeed!
        int concurrency = 6;
        CountDownLatch ready = new CountDownLatch(concurrency);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < concurrency; i++) {
                UUID targetTask = (i % 2 == 0) ? taskBoardA : taskBoardB;
                String filename = "concurrent-" + i + ".png";
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", targetTask)
                                    .header("Authorization", auth)
                                    .contentType("application/json")
                                    .content(json.writeValueAsString(Map.of(
                                            "filename", filename,
                                            "contentType", "image/png",
                                            "byteSize", 1500))))
                            .andReturn().getResponse().getStatus();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int succeeded = 0;
            int quotaRejected = 0;
            for (Future<Integer> f : futures) {
                int status = f.get(15, TimeUnit.SECONDS);
                if (status == 200) {
                    succeeded++;
                } else if (status == 409) {
                    quotaRejected++;
                } else {
                    throw new AssertionError("Unexpected HTTP status during concurrent presign: " + status);
                }
            }
            assertThat(succeeded).isEqualTo(2);
            assertThat(quotaRejected).isEqualTo(4);
            Long reservedTotal = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(byte_size), 0) FROM task_attachments WHERE workspace_id = ?",
                    Long.class, workspace);
            assertThat(reservedTotal).isEqualTo(3000L);
        } finally {
            pool.shutdownNow();
        }
    }

    private String uploadAndConfirmInMinio(String auth, UUID targetTask, String filename, byte[] pngBytes)
            throws Exception {
        JsonNode presigned = presign(auth, targetTask, filename, "image/png", pngBytes.length);
        UUID attachmentId = UUID.fromString(presigned.get("attachmentId").asText());
        String key = "workspaces/" + workspace + "/tasks/" + targetTask + "/" + attachmentId;
        HttpResponse<Void> putResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(presigned.get("uploadUrl").asText()))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(pngBytes))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(putResponse.statusCode()).isEqualTo(200);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", targetTask)
                        .header("Authorization", auth)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", attachmentId))))
                .andExpect(status().isCreated());
        return key;
    }

    private JsonNode presign(String auth, UUID targetTask, String filename, String contentType, long byteSize)
            throws Exception {
        String body = mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", targetTask)
                        .header("Authorization", auth)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", filename,
                                "contentType", contentType,
                                "byteSize", byteSize))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private void awaitDeletedFromMinio(String objectKey) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8_000L;
        while (System.currentTimeMillis() < deadline) {
            if (!objectExistsInMinio(objectKey)) {
                return;
            }
            deletionWorker.processDue();
            Thread.sleep(50);
        }
        assertThat(objectExistsInMinio(objectKey)).isFalse();
    }

    private static boolean objectExistsInMinio(String objectKey) {
        try {
            verificationClient.headObject(HeadObjectRequest.builder()
                    .bucket(BUCKET)
                    .key(objectKey)
                    .build());
            return true;
        } catch (NoSuchKeyException e) {
            return false;
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return false;
            }
            throw e;
        }
    }

    private UUID insertTask(UUID targetColumn, int position) {
        return jdbc.queryForObject("""
                INSERT INTO tasks(column_id, title, position, priority)
                VALUES (?, 'MinIO Card', ?, 'MEDIUM') RETURNING id
                """, UUID.class, targetColumn, position);
    }

    private static String minioEndpoint() {
        return "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
    }

    private static byte[] buildPng(int size) {
        byte[] data = new byte[Math.max(16, size)];
        byte[] header = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(header, 0, data, 0, header.length);
        return data;
    }
}
