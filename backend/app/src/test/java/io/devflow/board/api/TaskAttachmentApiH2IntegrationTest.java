package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.internal.security.JwtTokenProvider;
import io.devflow.board.internal.AttachmentDeletionWorker;
import io.devflow.board.internal.BoardRealtimeBroadcaster;
import io.devflow.board.internal.storage.InMemoryObjectStorageClient;
import io.devflow.board.internal.storage.ObjectStorageClient;
import io.devflow.common.event.DeletedUser;
import io.devflow.common.event.UserAccountDeletedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
        "devflow.storage.mode=memory",
        "devflow.storage.presign-ttl-seconds=300",
        "devflow.storage.max-file-bytes=2048",
        "devflow.storage.max-attachments-per-task=2",
        "devflow.storage.workspace-quota-bytes=3072",
        "devflow.storage.rate-limit.capacity=10",
        "devflow.storage.rate-limit.refill-seconds=60",
        "devflow.storage.cleanup.worker-enabled=false"
})
@AutoConfigureMockMvc
class TaskAttachmentApiH2IntegrationTest {

    private static final byte[] VALID_PNG = buildPng(512);
    private static final byte[] VALID_PDF = ("%PDF-1.7\n" + "a".repeat(256)).getBytes(StandardCharsets.US_ASCII);
    private static final byte[] PE_BINARY = {0x4D, 0x5A, (byte) 0x90, 0x00, 0x03, 0x00, 0x00, 0x00};

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtTokenProvider tokens;
    @Autowired ObjectMapper json;
    @Autowired ObjectStorageClient storageClient;
    @Autowired AttachmentDeletionWorker deletionWorker;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired MeterRegistry meters;
    @MockitoSpyBean BoardRealtimeBroadcaster realtimeBroadcaster;

    private InMemoryObjectStorageClient memoryStorage;
    private UUID workspace;
    private UUID owner;
    private UUID member;
    private UUID outsider;
    private UUID board;
    private UUID column;
    private UUID task;
    private UUID secondTask;

    @BeforeEach
    void fixture() {
        memoryStorage = (InMemoryObjectStorageClient) storageClient;
        memoryStorage.clear();
        owner = insertUser();
        member = insertUser();
        outsider = insertUser();
        workspace = UUID.randomUUID();
        board = UUID.randomUUID();
        column = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO workspaces(id, name, slug, owner_id, created_at, updated_at)
                VALUES (?, 'Attachment WS', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, workspace, "att-ws-" + workspace, owner);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'OWNER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, owner);
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, member);
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Board', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, board, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Todo', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, column, board);
        task = insertTask(0);
        secondTask = insertTask(1);
    }

    @Test
    void supportsFullPresignConfirmListDownloadDeleteLifecycleWithBatchedCardCountsAndStomp() throws Exception {
        String actor = bearer(member);

        // Path traversal filename is sanitized and server generates object_key without client path segments.
        JsonNode presigned = presign(actor, task, "../../etc/screenshot.png", "image/png", VALID_PNG.length);
        UUID attachmentId = UUID.fromString(presigned.get("attachmentId").asText());
        String uploadUrl = presigned.get("uploadUrl").asText();
        assertThat(presigned.get("sanitizedFilename").asText()).isEqualTo("screenshot.png");
        assertThat(presigned.get("requiredHeaders").get("Content-Type").asText()).isEqualTo("image/png");
        assertThat(presigned.has("objectKey")).isFalse();

        String expectedKey = "workspaces/" + workspace + "/tasks/" + task + "/" + attachmentId;
        assertThat(jdbc.queryForObject("SELECT object_key FROM task_attachments WHERE id = ?",
                String.class, attachmentId)).isEqualTo(expectedKey);

        // Pending reservations do not inflate card attachmentCount.
        mvc.perform(get("/api/v1/columns/{col}/tasks", column).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].attachmentCount").value(0))
                .andExpect(jsonPath("$.items[1].attachmentCount").value(0));

        // Upload valid PNG bytes and confirm.
        memoryStorage.uploadViaPresignedUrl(uploadUrl, "image/png", VALID_PNG);
        String confirmBody = mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", attachmentId))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/attachments/" + attachmentId))
                .andExpect(jsonPath("$.id").value(attachmentId.toString()))
                .andExpect(jsonPath("$.filename").value("screenshot.png"))
                .andExpect(jsonPath("$.contentType").value("image/png"))
                .andExpect(jsonPath("$.byteSize").value(VALID_PNG.length))
                .andExpect(jsonPath("$.image").value(true))
                .andExpect(jsonPath("$.objectKey").doesNotExist())
                .andReturn().getResponse().getContentAsString();
        assertThat(confirmBody).doesNotContain(expectedKey);
        String confirmedKey = jdbc.queryForObject("SELECT object_key FROM task_attachments WHERE id = ?",
                String.class, attachmentId);
        assertThat(confirmedKey).startsWith(expectedKey + "/");

        // List attachments reports item and workspace usage.
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(attachmentId.toString()))
                .andExpect(jsonPath("$.workspaceUsedBytes").value(VALID_PNG.length))
                .andExpect(jsonPath("$.workspaceQuotaBytes").value(3072));

        // Batched TaskListItem and TaskResponse both expose accurate attachmentCount.
        mvc.perform(get("/api/v1/columns/{col}/tasks", column).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].attachmentCount").value(1))
                .andExpect(jsonPath("$.items[1].attachmentCount").value(0));
        mvc.perform(get("/api/v1/tasks/{taskId}", task).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attachmentCount").value(1));

        // B1 regression: re-uploading malicious bytes to the still-valid presigned PUT URL after confirm
        // cannot overwrite the immutable permanent object returned by GET /attachments/{id}/download.
        memoryStorage.uploadViaPresignedUrl(uploadUrl, "image/png", PE_BINARY);
        JsonNode inlineDownload = json.readTree(mvc.perform(get("/api/v1/attachments/{id}/download", attachmentId)
                        .param("disposition", "inline")
                        .header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.downloadUrl").isString())
                .andExpect(jsonPath("$.filename").value("screenshot.png"))
                .andReturn().getResponse().getContentAsString());
        var downloaded = memoryStorage.downloadViaPresignedUrl(inlineDownload.get("downloadUrl").asText());
        assertThat(downloaded.bytes()).containsExactly(VALID_PNG);
        assertThat(downloaded.contentDisposition()).startsWith("inline; filename=\"screenshot.png\"");

        // Verify delayed staging cleanup outbox entry exists and cleans staging object once due.
        String stagingKey = "staging/" + expectedKey;
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachment_deletion_outbox WHERE object_key = ?",
                Long.class, stagingKey)).isEqualTo(1L);
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = ? WHERE object_key = ?",
                Timestamp.from(Instant.now().minusSeconds(5)), stagingKey);
        awaitDeletedFromStorage(stagingKey);
        assertThat(memoryStorage.exists(confirmedKey)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attachment_deletion_outbox WHERE object_key = ?",
                Long.class, confirmedKey)).as("the confirmed copy is no longer due for deletion").isZero();

        // Verify STOMP CARD_ATTACHMENTS_CHANGED was broadcast after commit.
        ArgumentCaptor<BoardMutationMessage> msgCaptor = ArgumentCaptor.forClass(BoardMutationMessage.class);
        verify(realtimeBroadcaster, atLeastOnce()).broadcast(msgCaptor.capture());
        assertThat(msgCaptor.getAllValues())
                .anySatisfy(msg -> {
                    assertThat(msg.type()).isEqualTo(BoardMutationType.CARD_ATTACHMENTS_CHANGED);
                    assertThat(msg.data().taskId()).isEqualTo(task);
                    assertThat(msg.data().refresh()).contains(
                            BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL);
                });

        // Deleting attachment reclaims workspace quota immediately and deletes stored object via outbox.
        mvc.perform(delete("/api/v1/attachments/{id}", attachmentId).header("Authorization", actor))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", actor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.workspaceUsedBytes").value(0));
        awaitDeletedFromStorage(confirmedKey);

        assertThat(meters.find("devflow.board.attachments").tags("action", "confirm", "outcome", "success")
                .counter()).isNotNull();
    }

    @Test
    void rejectsSpoofedMimeExecutablesOversizedAndSizeMismatchedUploadsAndCleansStorage() throws Exception {
        String actor = bearer(member);

        // 1. Oversized file at presign returns 413 FILE_TOO_LARGE
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "too-big.png",
                                "contentType", "image/png",
                                "byteSize", 2049))))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("FILE_TOO_LARGE"));

        // 2. Executable MIME / extension rejected at presign
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "evil.exe",
                                "contentType", "application/octet-stream",
                                "byteSize", 100))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXECUTABLE_FILE_REJECTED"));

        // 3. PE executable renamed to .png rejected at confirm AND deleted from staging (never copied to permanent)
        JsonNode pePresign = presign(actor, task, "fake.png", "image/png", PE_BINARY.length);
        UUID peId = UUID.fromString(pePresign.get("attachmentId").asText());
        String peKey = "workspaces/" + workspace + "/tasks/" + task + "/" + peId;
        String peStagingKey = "staging/" + peKey;
        memoryStorage.uploadViaPresignedUrl(pePresign.get("uploadUrl").asText(), "image/png", PE_BINARY);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", peId))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXECUTABLE_FILE_REJECTED"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_attachments WHERE id = ?", Long.class, peId))
                .isZero();
        assertNeverCopied(peKey);
        awaitRemovedFromStorage(peStagingKey);

        // 4. Spoofed MIME (PDF bytes uploaded as image/png) rejected at confirm AND deleted from staging
        JsonNode spoofPresign = presign(actor, task, "spoof.png", "image/png", VALID_PDF.length);
        UUID spoofId = UUID.fromString(spoofPresign.get("attachmentId").asText());
        String spoofKey = "workspaces/" + workspace + "/tasks/" + task + "/" + spoofId;
        String spoofStagingKey = "staging/" + spoofKey;
        memoryStorage.uploadViaPresignedUrl(spoofPresign.get("uploadUrl").asText(), "image/png", VALID_PDF);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", spoofId))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MIME_TYPE_MISMATCH"));
        assertNeverCopied(spoofKey);
        awaitRemovedFromStorage(spoofStagingKey);

        // 5. SVG/HTML active script disguised as text/plain rejected at confirm AND deleted from staging
        byte[] svgPayload = "<svg xmlns=\"http://www.w3.org/2000/svg\" onload=\"alert(1)\"/>"
                .getBytes(StandardCharsets.UTF_8);
        JsonNode svgPresign = presign(actor, task, "notes.txt", "text/plain", svgPayload.length);
        UUID svgId = UUID.fromString(svgPresign.get("attachmentId").asText());
        String svgKey = "workspaces/" + workspace + "/tasks/" + task + "/" + svgId;
        String svgStagingKey = "staging/" + svgKey;
        memoryStorage.uploadViaPresignedUrl(svgPresign.get("uploadUrl").asText(), "text/plain", svgPayload);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", svgId))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("EXECUTABLE_FILE_REJECTED"));
        assertNeverCopied(svgKey);
        awaitRemovedFromStorage(svgStagingKey);
    }

    @Test
    void enforcesWorkspaceQuotaTaskCapAndExpiredPendingReclamation() throws Exception {
        String actor = bearer(member);

        // Upload 2 attachments of 1500 bytes each (total 3000 <= 3072 quota, task cap = 2).
        byte[] png1500 = buildPng(1500);
        UUID first = uploadAndConfirm(actor, task, "one.png", "image/png", png1500);
        uploadAndConfirm(actor, task, "two.png", "image/png", png1500);

        // 3rd attachment on same task hits TASK_ATTACHMENT_LIMIT_REACHED (cap = 2)
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", task)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "three.png",
                                "contentType", "image/png",
                                "byteSize", 50))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("TASK_ATTACHMENT_LIMIT_REACHED"));

        // Attachment on secondTask hits WORKSPACE_STORAGE_QUOTA_EXCEEDED (3000 + 200 > 3072)
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", secondTask)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "over-quota.png",
                                "contentType", "image/png",
                                "byteSize", 200))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WORKSPACE_STORAGE_QUOTA_EXCEEDED"));

        // Deleting first attachment reclaims 1500 bytes, letting a PENDING reservation succeed.
        mvc.perform(delete("/api/v1/attachments/{id}", first).header("Authorization", actor))
                .andExpect(status().isNoContent());

        JsonNode pending = presign(actor, secondTask, "abandoned.png", "image/png", 1500);
        UUID pendingId = UUID.fromString(pending.get("attachmentId").asText());
        String pendingKey = "workspaces/" + workspace + "/tasks/" + secondTask + "/" + pendingId;
        memoryStorage.uploadViaPresignedUrl(pending.get("uploadUrl").asText(), "image/png", png1500);

        // While unexpired, PENDING holds workspace quota (1500 READY + 1500 PENDING = 3000).
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", secondTask)
                        .header("Authorization", actor)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "blocked-by-pending.png",
                                "contentType", "image/png",
                                "byteSize", 200))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WORKSPACE_STORAGE_QUOTA_EXCEEDED"));

        // Expire the PENDING reservation and sweep -> reclaims quota and removes abandoned staging object!
        jdbc.update("UPDATE task_attachments SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(10)), pendingId);
        assertThat(deletionWorker.sweepExpiredPending()).isEqualTo(1);
        awaitDeletedFromStorage("staging/" + pendingKey);

        // B2 regression: sweepExpiredPending and discardPendingAndQueueObjectDeletion never touch READY rows.
        UUID readyId = jdbc.queryForObject(
                "SELECT id FROM task_attachments WHERE task_id = ? AND status = 'READY' LIMIT 1",
                UUID.class, task);
        String readyKey = jdbc.queryForObject(
                "SELECT object_key FROM task_attachments WHERE id = ?", String.class, readyId);
        jdbc.update("UPDATE task_attachments SET expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(10)), readyId);
        assertThat(deletionWorker.sweepExpiredPending()).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM task_attachments WHERE id = ?", String.class, readyId)).isEqualTo("READY");
        assertThat(memoryStorage.exists(readyKey)).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachment_deletion_outbox WHERE object_key = ?",
                Long.class, readyKey)).isZero();

        // Quota is now reclaimed.
        presign(actor, secondTask, "now-fits.png", "image/png", 1000);
    }

    @Test
    void enforcesMembershipIdorArchivedStateStorageOutageAndRateLimiting() throws Exception {
        String memberBearer = bearer(member);
        String outsiderBearer = bearer(outsider);
        UUID readyId = uploadAndConfirm(memberBearer, task, "spec.pdf", "application/pdf", VALID_PDF);

        // Unauthenticated requests get 401.
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task)).andExpect(status().isUnauthorized());

        // Non-member receives generic 404 across all attachment endpoints (IDOR protection).
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", outsiderBearer))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", task)
                        .header("Authorization", outsiderBearer)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "x.png", "contentType", "image/png", "byteSize", 100))))
                .andExpect(status().isNotFound());
        // Nit 13: non-member confirm also returns generic 404.
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", task)
                        .header("Authorization", outsiderBearer)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", readyId))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/attachments/{id}/download", readyId).header("Authorization", outsiderBearer))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/attachments/{id}", readyId).header("Authorization", outsiderBearer))
                .andExpect(status().isNotFound());

        // PDF download NEVER returns inline even if disposition=inline is requested.
        JsonNode pdfDownload = json.readTree(mvc.perform(get("/api/v1/attachments/{id}/download", readyId)
                        .param("disposition", "inline")
                        .header("Authorization", memberBearer))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(memoryStorage.downloadViaPresignedUrl(pdfDownload.get("downloadUrl").asText()).contentDisposition())
                .startsWith("attachment; filename=\"spec.pdf\"");

        // Archived board rejects attachment mutations with 409 while still permitting reads.
        jdbc.update("UPDATE boards SET is_archived = true WHERE id = ?", board);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", task)
                        .header("Authorization", memberBearer)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "x.png", "contentType", "image/png", "byteSize", 100))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOARD_ARCHIVED"));
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", memberBearer))
                .andExpect(status().isOk());
        jdbc.update("UPDATE boards SET is_archived = false WHERE id = ?", board);

        // Storage outage returns safe 503 STORAGE_UNAVAILABLE and cleans up failed reservation.
        memoryStorage.setUnavailable(true);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", secondTask)
                        .header("Authorization", memberBearer)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of(
                                "filename", "outage.png", "contentType", "image/png", "byteSize", 100))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("STORAGE_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_attachments WHERE task_id = ?",
                Long.class, secondTask)).isZero();
        memoryStorage.setUnavailable(false);

        // Per-actor mutation rate limit triggers 429 with Retry-After.
        UUID burstUser = insertUser();
        jdbc.update("""
                INSERT INTO workspace_members(id, workspace_id, user_id, role, created_at, updated_at)
                VALUES (?, ?, ?, 'MEMBER', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), workspace, burstUser);
        String burstBearer = bearer(burstUser);
        int rateLimitedCount = 0;
        for (int i = 0; i < 12; i++) {
            var result = mvc.perform(post("/api/v1/tasks/{taskId}/attachments/presign", secondTask)
                            .header("Authorization", burstBearer)
                            .contentType("application/json")
                            .content(json.writeValueAsString(Map.of(
                                    "filename", "burst.exe", "contentType", "application/x-msdownload", "byteSize", 50))))
                    .andReturn().getResponse();
            if (result.getStatus() == 429) {
                rateLimitedCount++;
                assertThat(result.getHeader("Retry-After")).isNotBlank();
            }
        }
        assertThat(rateLimitedCount).isGreaterThan(0);
    }

    @Test
    void cascadesObjectDeletionWithTransientRetryAndSupportsTaskBoardWorkspaceAndUserGdprCleanup() throws Exception {
        String ownerBearer = bearer(owner);
        String memberBearer = bearer(member);

        // 1. Attachment deletion under transient storage outage retains outbox key with backoff and recovers.
        UUID retryFileId = uploadAndConfirm(memberBearer, task, "retry-file.png", "image/png", VALID_PNG);
        String retryKey = storedKey(retryFileId);
        assertThat(memoryStorage.exists(retryKey)).isTrue();

        memoryStorage.setUnavailable(true);
        mvc.perform(delete("/api/v1/attachments/{id}", retryFileId).header("Authorization", ownerBearer))
                .andExpect(status().isNoContent());
        awaitCondition(() -> jdbc.queryForObject(
                "SELECT attempts FROM attachment_deletion_outbox WHERE object_key = ?",
                Integer.class, retryKey) >= 1);
        assertThat(memoryStorage.exists(retryKey)).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT last_error FROM attachment_deletion_outbox WHERE object_key = ?",
                String.class, retryKey)).isNotBlank();

        // Storage recovers and retry window arrives -> outbox deletes object and clears row!
        memoryStorage.setUnavailable(false);
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = ? WHERE object_key = ?",
                Timestamp.from(Instant.now().minusSeconds(5)), retryKey);
        assertThat(deletionWorker.processDue()).isGreaterThanOrEqualTo(1);
        assertThat(memoryStorage.exists(retryKey)).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachment_deletion_outbox WHERE object_key = ?",
                Long.class, retryKey)).isZero();

        // 2. Task-level outbox enqueue deletes READY immediately and schedules unexpired PENDING staging after TTL (W1).
        UUID taskFileId = uploadAndConfirm(memberBearer, task, "task-file.png", "image/png", VALID_PNG);
        String taskKey = storedKey(taskFileId);
        JsonNode inflightPending = presign(memberBearer, task, "inflight.png", "image/png", VALID_PNG.length);
        UUID inflightId = UUID.fromString(inflightPending.get("attachmentId").asText());
        String inflightStagingKey = "staging/workspaces/" + workspace + "/tasks/" + task + "/" + inflightId;
        new TransactionTemplate(transactionManager).executeWithoutResult(
                // 1 READY key + 2 dual keys (staging/<key> and <key>) for PENDING attachment (T-064).
                status -> assertThat(deletionWorker.enqueueForTaskAndDeleteMetadata(task)).isEqualTo(3));
        awaitDeletedFromStorage(taskKey);
        Timestamp scheduledNextAttempt = jdbc.queryForObject(
                "SELECT next_attempt_at FROM attachment_deletion_outbox WHERE object_key = ?",
                Timestamp.class, inflightStagingKey);
        assertThat(scheduledNextAttempt.toInstant()).isAfter(Instant.now());
        // Late PUT arriving after task deletion gets cleaned once the delayed outbox row becomes due.
        memoryStorage.uploadViaPresignedUrl(inflightPending.get("uploadUrl").asText(), "image/png", VALID_PNG);
        assertThat(memoryStorage.exists(inflightStagingKey)).isTrue();
        jdbc.update("UPDATE attachment_deletion_outbox SET next_attempt_at = ? WHERE object_key = ?",
                Timestamp.from(Instant.now().minusSeconds(5)), inflightStagingKey);
        awaitDeletedFromStorage(inflightStagingKey);

        // 3. User account deletion anonymizes uploader_id on surviving attachments to DeletedUser.ID.
        UUID survivingFileId = uploadAndConfirm(memberBearer, secondTask, "keep.png", "image/png", VALID_PNG);
        String survivingKey = storedKey(survivingFileId);
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> eventPublisher.publishEvent(new UserAccountDeletedEvent(member)));
        awaitCondition(() -> DeletedUser.ID.equals(jdbc.queryForObject(
                "SELECT uploader_id FROM task_attachments WHERE id = ?", UUID.class, survivingFileId)));
        assertThat(memoryStorage.exists(survivingKey)).isTrue();

        // 4. Board-level outbox enqueue removes stored objects across tasks on that board.
        UUID board2 = UUID.randomUUID();
        UUID col2 = UUID.randomUUID();
        UUID taskOnBoard2 = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO boards(id, workspace_id, name, is_archived, created_at, updated_at)
                VALUES (?, ?, 'Board 2', false, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, board2, workspace);
        jdbc.update("""
                INSERT INTO columns(id, board_id, name, position, status_category, created_at, updated_at)
                VALUES (?, ?, 'Todo 2', 0, 'TODO', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, col2, board2);
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, version, created_at, updated_at)
                VALUES (?, ?, 'Card B2', 0, 'MEDIUM', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, taskOnBoard2, col2);
        UUID board2FileId = uploadAndConfirm(ownerBearer, taskOnBoard2, "board2.pdf", "application/pdf", VALID_PDF);
        String board2Key = storedKey(board2FileId);
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> assertThat(deletionWorker.enqueueForBoardAndDeleteMetadata(board2)).isEqualTo(1));
        awaitDeletedFromStorage(board2Key);

        // 5. Workspace-level GDPR cascade enqueue deletes remaining workspace attachment metadata and objects.
        // Full cross-module WorkspaceDeletedEvent -> AccountCleanupProcessor -> board delete cascade is also
        // verified end-to-end on PostgreSQL 17 + MinIO in TaskAttachmentMinioIntegrationTest.
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> assertThat(deletionWorker.enqueueForWorkspaceAndDeleteMetadata(workspace)).isEqualTo(1));
        awaitDeletedFromStorage(survivingKey);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM task_attachments WHERE workspace_id = ?", Long.class, workspace)).isZero();
    }

    @Test
    void aCommentHoldsFilesAloneListsThemAndDeletingItRemovesThem() throws Exception {
        String actor = bearer(member);
        UUID image = uploadAndConfirm(actor, task, "shot.png", "image/png", VALID_PNG);
        UUID report = uploadAndConfirm(actor, task, "report.pdf", "application/pdf", VALID_PDF);
        String imageKey = storedKey(image);

        String created = comment(actor, task, "   ", image, report)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.content").value(""))
                .andExpect(jsonPath("$.attachments.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        String commentId = json.readTree(created).get("id").asText();
        assertThat(json.readTree(created).get("attachments").findValuesAsText("commentId"))
                .containsExactly(commentId, commentId);
        mvc.perform(get("/api/v1/tasks/{taskId}/comments", task).header("Authorization", actor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].attachments.length()").value(2));
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", actor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].commentId").value(commentId));

        mvc.perform(delete("/api/v1/tasks/{taskId}/comments/{commentId}", task, commentId)
                        .header("Authorization", actor).header("If-Match", "\"comment-" + commentId + "-v0\""))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/tasks/{taskId}/attachments", task).header("Authorization", actor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0))
                .andExpect(jsonPath("$.workspaceUsedBytes").value(0));
        awaitDeletedFromStorage(imageKey);
    }

    @Test
    void refusesForeignLinkedUnconfirmedOrTooManyFilesAndCreatesNoComment() throws Exception {
        String actor = bearer(member);
        UUID mine = uploadAndConfirm(actor, task, "mine.png", "image/png", VALID_PNG);
        UUID elsewhere = uploadAndConfirm(actor, secondTask, "other.png", "image/png", VALID_PNG);
        UUID theirs = uploadAndConfirm(bearer(owner), task, "theirs.png", "image/png", VALID_PNG);
        UUID pending = UUID.fromString(presign(actor, secondTask, "later.png", "image/png", VALID_PNG.length)
                .get("attachmentId").asText());
        for (UUID[] ids : new UUID[][] {{mine, elsewhere}, {mine, theirs}, {mine, pending}, {mine, mine},
                {mine, UUID.randomUUID()}}) {
            comment(actor, task, "See the files", ids).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("COMMENT_ATTACHMENT_INVALID"));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_comments WHERE task_id = ?", Long.class, task)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM task_attachments WHERE comment_id IS NOT NULL AND task_id = ?",
                Long.class, task)).isZero();

        comment(actor, task, "First", mine).andExpect(status().isCreated());
        comment(actor, task, "Again", mine).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMENT_ATTACHMENT_INVALID"));
        comment(actor, task, " ").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMENT_REQUIRED"));
    }

    @Test
    void aCommentTakesTenFilesAndNotEleven() throws Exception {
        String actor = bearer(member);
        UUID[] ids = new UUID[11];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO task_attachments(id, task_id, workspace_id, object_key, original_filename,
                        content_type, byte_size, status, uploader_id, created_at)
                    VALUES (?, ?, ?, ?, 'f.png', 'image/png', 1, 'READY', ?, CURRENT_TIMESTAMP)
                    """, ids[i], task, workspace, "k/" + ids[i], member);
        }
        comment(actor, task, "", ids).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMENT_ATTACHMENT_INVALID"));
        comment(actor, task, "", java.util.Arrays.copyOf(ids, 10)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.attachments.length()").value(10));
    }

    private org.springframework.test.web.servlet.ResultActions comment(String auth, UUID targetTask, String content,
            UUID... files) throws Exception {
        return mvc.perform(post("/api/v1/tasks/{taskId}/comments", targetTask)
                .header("Authorization", auth)
                .contentType("application/json")
                .content(json.writeValueAsString(Map.of("content", content, "attachmentIds", files))));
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

    private UUID uploadAndConfirm(String auth, UUID targetTask, String filename, String contentType, byte[] bytes)
            throws Exception {
        JsonNode presigned = presign(auth, targetTask, filename, contentType, bytes.length);
        UUID id = UUID.fromString(presigned.get("attachmentId").asText());
        memoryStorage.uploadViaPresignedUrl(presigned.get("uploadUrl").asText(), contentType, bytes);
        mvc.perform(post("/api/v1/tasks/{taskId}/attachments", targetTask)
                        .header("Authorization", auth)
                        .contentType("application/json")
                        .content(json.writeValueAsString(Map.of("attachmentId", id))))
                .andExpect(status().isCreated());
        return id;
    }

    private void awaitRemovedFromStorage(String key) throws InterruptedException {
        awaitCondition(() -> {
            if (memoryStorage.exists(key)) {
                deletionWorker.processDue();
            }
            return !memoryStorage.exists(key);
        });
    }

    /** A copy is announced in the deletion outbox before it starts, under a key of its own below {@code key}. */
    private void assertNeverCopied(String key) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attachment_deletion_outbox WHERE object_key LIKE ?",
                Long.class, key + "/%")).isZero();
    }

    /** Every confirm copies to a key of its own under the key of the upload. */
    private String storedKey(UUID attachment) {
        return jdbc.queryForObject("SELECT object_key FROM task_attachments WHERE id = ?", String.class, attachment);
    }

    private void awaitDeletedFromStorage(String key) throws InterruptedException {
        awaitCondition(() -> {
            if (memoryStorage.exists(key)) {
                deletionWorker.processDue();
            }
            return !memoryStorage.exists(key)
                    && jdbc.queryForObject("SELECT count(*) FROM attachment_deletion_outbox WHERE object_key = ?",
                            Long.class, key) == 0L;
        });
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (condition.getAsBoolean()) {
                    return;
                }
            } catch (RuntimeException ignored) {
                // Retry until deadline.
            }
            Thread.sleep(25);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO users(id, email, password_hash, full_name, status, created_at, updated_at)
                VALUES (?, ?, 'test-hash', 'Fixture User', 'ACTIVE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, id + "@devflow.test");
        return id;
    }

    private UUID insertTask(int position) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO tasks(id, column_id, title, position, priority, version, created_at, updated_at)
                VALUES (?, ?, 'Attachment Card', ?, 'MEDIUM', 0, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, id, column, position);
        jdbc.update("UPDATE tasks SET task_number = ? WHERE id = ?", position + 1, id);
        return id;
    }

    private String bearer(UUID user) {
        return "Bearer " + tokens.generateAccessToken(user, user + "@devflow.test");
    }

    private static byte[] buildPng(int size) {
        byte[] data = new byte[Math.max(16, size)];
        byte[] header = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        System.arraycopy(header, 0, data, 0, header.length);
        return data;
    }
}
