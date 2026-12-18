package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.AttachmentDeletionWorker;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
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
 * T-064 PostgreSQL 17 + MinIO integration test proving that explicit {@code DELETE /api/v1/workspaces/{id}}
 * durably enqueues dual keys ({@code staging/<key>} and {@code <key>}) for {@code PENDING} attachments and
 * immediate deletion for {@code READY} attachments, and that both MinIO objects are removed once the outbox
 * worker runs after restart / grace expiry.
 */
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "devflow.storage.enabled=true",
        "devflow.storage.mode=s3",
        "devflow.storage.bucket=devflow-erasure-test",
        "devflow.storage.region=us-east-1",
        "devflow.storage.access-key=devflowminio",
        "devflow.storage.secret-key=devflowminiosecret",
        "devflow.storage.path-style-access=true",
        "devflow.storage.presign-ttl-seconds=60",
        "devflow.storage.max-file-bytes=2048",
        "devflow.storage.workspace-quota-bytes=8192",
        "devflow.storage.cleanup.worker-enabled=false",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
@AutoConfigureMockMvc
@Testcontainers
class WorkspaceErasureAttachmentMinioIntegrationTest {

    private static final String BUCKET = "devflow-erasure-test";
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

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private UUID owner;
    private UUID workspace;
    private UUID board;
    private UUID column;
    private UUID task;

    @BeforeEach
    void fixture() {
        owner = UUID.randomUUID();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name)
                VALUES (?, ?, 'test-hash', 'Erasure MinIO Owner')
                """, owner, owner + "@devflow.test");
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id)
                VALUES (?, 'MinIO Erasure WS', ?, ?)
                """, workspace, "erasure-" + workspace, owner);
        jdbc.update("""
                INSERT INTO workspace_members(workspace_id, user_id, role)
                VALUES (?, ?, 'OWNER')
                """, workspace, owner);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived)
                VALUES (?, ?, 'MinIO Erasure Board', false)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category)
                VALUES (?, ?, 'Todo', 0, 'TODO')
                """, column, board);
        task = jdbc.queryForObject("""
                INSERT INTO tasks(column_id, title, position, priority)
                VALUES (?, 'Attachment Task', 0, 'MEDIUM') RETURNING id
                """, UUID.class, column);
    }

    @Test
    void workspaceDeleteEnqueuesDualKeysForPendingAndDeletesBothPendingAndReadyObjectsFromMinio() throws Exception {
        String auth = "Bearer " + tokens.generateAccessToken(owner, owner + "@devflow.test", 0);
        byte[] png = buildPng(256);

        // 1. Upload and confirm a READY attachment.
        JsonNode readyPresign = presign(auth, task, "ready.png", "image/png", png.length);
        UUID readyId = UUID.fromString(readyPresign.get("attachmentId").asText());
        String readyKey = "workspaces/" + workspace + "/tasks/" + task + "/" + readyId;
        putToPresignedUrl(readyPresign.get("uploadUrl").asText(), png);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header(HttpHeaders.AUTHORIZATION, auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("attachmentId", readyId))))
                .andExpect(status().isCreated());
        assertThat(objectExistsInMinio(readyKey)).isTrue();

        // 2. Presign and upload a PENDING attachment (never confirmed) — lives under staging/<key> in MinIO.
        JsonNode pendingPresign = presign(auth, task, "pending.png", "image/png", png.length);
        UUID pendingId = UUID.fromString(pendingPresign.get("attachmentId").asText());
        String pendingKey = "workspaces/" + workspace + "/tasks/" + task + "/" + pendingId;
        String pendingStagingKey = "staging/" + pendingKey;
        putToPresignedUrl(pendingPresign.get("uploadUrl").asText(), png);
        assertThat(objectExistsInMinio(pendingStagingKey)).isTrue();

        // 3. Delete the workspace via REST API.
        mvc.perform(delete("/api/v1/workspaces/{id}", workspace)
                        .header(HttpHeaders.AUTHORIZATION, auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("confirmationName", "MinIO Erasure WS"))))
                .andExpect(status().isNoContent());

        // Metadata is gone immediately; durable outbox persists dual keys for PENDING and key for READY.
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM task_attachments WHERE workspace_id = ?", Integer.class, workspace))
                .isZero();
        List<String> enqueuedKeys = jdbc.queryForList(
                "SELECT object_key FROM attachment_deletion_outbox WHERE workspace_id = ?",
                String.class, workspace);
        assertThat(enqueuedKeys).contains(pendingKey, pendingStagingKey);

        // 4. Simulate worker restart after staging grace period has elapsed: make all outbox rows due and drain.
        jdbc.update("""
                UPDATE attachment_deletion_outbox
                SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
                WHERE workspace_id = ?
                """, workspace);
        deletionWorker.processDue();

        assertThat(objectExistsInMinio(readyKey)).isFalse();
        assertThat(objectExistsInMinio(pendingStagingKey)).isFalse();
        assertThat(objectExistsInMinio(pendingKey)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachment_deletion_outbox WHERE workspace_id = ?",
                Integer.class, workspace))
                .isZero();
    }

    private JsonNode presign(String auth, UUID targetTask, String filename, String contentType, long byteSize)
            throws Exception {
        String body = mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", targetTask)
                        .header(HttpHeaders.AUTHORIZATION, auth)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "filename", filename,
                                "contentType", contentType,
                                "byteSize", byteSize))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private void putToPresignedUrl(String url, byte[] bytes) throws Exception {
        HttpResponse<Void> putResponse = httpClient.send(
                HttpRequest.newBuilder(URI.create(url))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(putResponse.statusCode()).isEqualTo(200);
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
