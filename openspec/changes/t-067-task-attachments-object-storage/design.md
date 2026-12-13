# Design

## Context

See `proposal.md` for motivation. DevFlow currently has no object storage integration in `docker-compose.yml` or `backend/`. `TaskManagementService` and `BoardManagementService` delete tasks and boards via `TaskReferenceLifecycle`, while `AccountCleanupProcessor` executes durable retryable `USER` and `WORKSPACE` GDPR cleanups using `FOR UPDATE SKIP LOCKED`. Under T-050 virtual-thread rules (`backend-dev` skill), outbound network calls MUST NEVER run inside `@Transactional` or hold a monitor (`synchronized`).

## Goals / Non-Goals

**Goals:**
- Provide one S3-compatible `ObjectStorageClient` interface supporting local MinIO and production Cloudflare R2 solely through environment-driven properties (`devflow.storage.*`).
- Verify real file bytes (magic bytes + declared MIME + byte length) on confirm before marking an attachment `READY`.
- Guarantee zero orphaned objects on task/board/workspace deletion via a durable outbox, while keeping all S3 network I/O outside database transactions.

**Non-Goals:**
- Proxying multi-megabyte binary upload streams through the Spring Boot JVM (uploads/downloads go directly between browser and MinIO/R2 via presigned URLs).
- Public unauthenticated CDN URLs or server-side image thumbnail transcoding.

## Decisions

### D1. Two-phase presigned upload with magic-byte verification outside transactions

1. **`POST /api/v1/tasks/{taskId}/attachments/presign`**:
   - Validate request (sanitized display filename, allowlisted declared MIME type, positive `byteSize <= maxFileBytes`, e.g., 10 MB default).
   - Open a short DB transaction (holding Board write lock): verify workspace membership, active board/task, task attachment count cap (e.g., 20), and workspace quota (`SUM(byte_size)` across `READY` + unexpired `PENDING` rows + requested size <= `workspaceQuotaBytes`, e.g., 250 MB default). Insert a `PENDING` `task_attachments` row with server-generated `object_key = "workspaces/{workspaceId}/tasks/{taskId}/{attachmentId}"` and short `expires_at` (matching presign TTL, default 300s). Commit transaction.
   - **Outside transaction:** call `ObjectStorageClient.presignPut(objectKey, contentType, byteSize, ttl)` and return `attachmentId`, `uploadUrl`, `expiresAt`, and required headers.
2. **`POST /api/v1/tasks/{taskId}/attachments`** (confirm/finalize with `{ attachmentId }`):
   - Short read transaction: verify membership, active board/task, and that `attachmentId` belongs to `taskId` in `PENDING` state and is not expired.
   - **Outside transaction:** call `ObjectStorageClient.headAndReadHeader(objectKey, 4096)` (protected by Resilience4j timeout/retry/circuit breaker). Verify actual stored `contentLength` matches declared `byteSize` and `<= maxFileBytes`, inspect leading magic bytes (`PNG`, `JPEG`, `GIF`, `WEBP`, `PDF`, `ZIP`/`DOCX`/`XLSX`, plain UTF-8 text/JSON/CSV/log without NUL/binary/HTML-script headers), and explicitly reject executable signatures (`MZ`, `\x7fELF`, Mach-O, `#!` scripts) and HTML/SVG/JS active content.
   - If validation fails: enqueue `objectKey` in `attachment_deletion_outbox` and delete the `PENDING` row in a short transaction, trigger async deletion outside transaction, and return `400` / `413` `ProblemDetail`.
   - If validation succeeds: short write transaction transitions row `PENDING -> READY`, updates audit + STOMP (`CARD_ATTACHMENTS_CHANGED`), and returns `201` with `TaskAttachmentResponse`.
3. **`GET /api/v1/attachments/{id}/download`**:
   - Short read transaction: verify attachment is `READY`, resolve owning task/board/workspace, verify current workspace membership.
   - **Outside transaction:** generate short-lived presigned GET URL (`Content-Disposition: attachment; filename="<sanitized>"` or `inline` only for verified raster images `png/jpeg/gif/webp`, never HTML/SVG) and return `{ downloadUrl, expiresAt, contentType, filename }`.
4. **Expired `PENDING` sweep:** Scheduled job cleans abandoned `PENDING` rows past `expires_at` by moving their `object_key` into `attachment_deletion_outbox` and removing the DB row so quota is automatically reclaimed.

**Alternatives considered:** Streaming multipart uploads through Spring Boot (ties up JVM memory/bandwidth and duplicates R2/MinIO transfer); calling `headObject` inside `@Transactional` (violates T-050 and risks Hikari pool exhaustion).

### D2. Durable GDPR cascade deletion outbox

Add Board-owned `attachment_deletion_outbox (id, object_key, workspace_id, attempts, next_attempt_at, last_error, created_at)`.
- **Attachment delete (`DELETE /api/v1/attachments/{id}`):** Inside Board-locked transaction, verify membership and active board/task, insert `object_key` into `attachment_deletion_outbox`, delete `task_attachments` row, record audit & STOMP invalidation; after commit, trigger immediate best-effort dispatch.
- **Task delete (`TaskManagementService.deleteTask`) & Board delete (`BoardManagementService.deleteBoard`):** Before deleting the task/board row, insert all matching `task_attachments.object_key` rows into `attachment_deletion_outbox` in the same transaction, then trigger post-commit dispatch.
- **Workspace delete (`AccountCleanupProcessor` `WORKSPACE` kind):** Before `boardRepository.deleteByWorkspaceId(subject)`, insert all `task_attachments.object_key` rows for `workspace_id = subject` into `attachment_deletion_outbox`, then trigger post-commit dispatch.
- **User delete (`AccountCleanupProcessor` `USER` kind):** Anonymize `task_attachments.uploader_id` to `DeletedUser.ID`.
- **Outbox worker (`AttachmentDeletionWorker`):** Runs on existing `taskScheduler` bean (plus immediate after-commit handoff on a bounded dedicated platform-thread pool `devflow-storage-cleanup-*`, max 4 threads, following T-050). Claims a small batch of due outbox IDs in a short transaction, calls `ObjectStorageClient.deleteObject(objectKey)` **outside any DB transaction** (idempotent: S3 `NoSuchKey` counts as deleted), and in a short final transaction deletes the outbox row on success or records exponential backoff (`30s` doubling, capped at `1h`) on failure.

### D3. S3-compatible client, local MinIO, and test doubles

- Add `software.amazon.awssdk:s3` (pinned BOM in `board-impl/build.gradle.kts`) configured with path-style access toggle (`path-style-access: true` for MinIO, configurable for Cloudflare R2), explicit HTTP connect/read timeouts (`2s`/`5s`), and Resilience4j `objectStorage` retry (transient 5xx/IO only, max 3) + circuit breaker in `application.yml`.
- Support separate `endpoint` (internal Docker URL, e.g. `http://minio:9000`) and `public-endpoint` (browser-reachable presign host, e.g. `http://localhost:9000` locally or R2 public endpoint in prod) so presigned URLs work seamlessly in both `docker compose` and browser sessions!
- Add `minio` (ports `9000`, `9001`, volume `minio-data`) and one-shot `minio-init` bucket setup (`devflow-attachments` + CORS for `localhost:5173` & `localhost:3000`) to `docker-compose.yml` and `.env.example`.
- In `app` test profile (`application.yml`), bind an in-memory `ObjectStorageClient` fake for fast H2 API tests (including simulated TTL expiry and storage failures), and write dedicated Testcontainers integration tests against `minio/minio` proving real presigned PUT/GET, TTL expiry, magic-byte checks, and GDPR object deletion!

### D4. Schema and cross-module events

- **Flyway migration (next free number, append-only, Board-owned):**
  - `CREATE TABLE task_attachments (id UUID PRIMARY KEY, task_id UUID NOT NULL REFERENCES tasks(id) ON DELETE CASCADE, workspace_id UUID NOT NULL, object_key VARCHAR(512) NOT NULL UNIQUE, original_filename VARCHAR(255) NOT NULL, content_type VARCHAR(127) NOT NULL, byte_size BIGINT NOT NULL, status VARCHAR(20) NOT NULL, uploader_id UUID NOT NULL, expires_at TIMESTAMPTZ, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, CONSTRAINT ck_task_attachments_size CHECK (byte_size > 0), CONSTRAINT ck_task_attachments_status CHECK (status IN ('PENDING','READY')))` + indexes `(task_id, status, created_at)` and `(workspace_id, status)` and `(status, expires_at)`.
  - `CREATE TABLE attachment_deletion_outbox (id UUID PRIMARY KEY, object_key VARCHAR(512) NOT NULL, workspace_id UUID NOT NULL, attempts INT NOT NULL DEFAULT 0, next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, last_error VARCHAR(120), created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP)` + index `(next_attempt_at, created_at)`.
- **Cross-module `DevFlowEvent`:** No new or changed `DevFlowEvent`. Board already consumes `WorkspaceDeletedEvent` and `UserAccountDeletedEvent` through `AccountCleanupProcessor` and uses synchronous fail-closed `WorkspaceMembershipCheckRequestedEvent`.

### D5. Security, Observability, Resilience

- **Security:** JWT + current workspace membership on all endpoints; generic `404` on foreign workspace/task/attachment IDs (IDOR prevention). Server-generated `object_key`, sanitized display filename, magic-byte + MIME verification, executable/HTML/SVG blocking, short presigned TTL (300s), per-actor rate limiting (`429` + `Retry-After`), never log presigned URLs, access keys, or file contents (add S3 wire-log suppression in `application.yml`).
- **Observability:** Micrometer counters `devflow.board.attachments{action,outcome}`, `devflow.board.attachment_cleanup{result}`, and gauge `devflow.board.attachment_cleanup.pending`. Structured logs record `correlationId`, `workspaceId`, `taskId`, `attachmentId`, `byteSize`, and outcome code only.
- **Resilience:** Explicit S3 SDK connect/read timeouts (`2s`/`5s`), Resilience4j retry + circuit breaker (`objectStorage`), zero outbound I/O inside `@Transactional` or `synchronized`, bounded cleanup executor pool, and durable retry outbox so transient storage outages degrade gracefully to `503` without corrupting DB state or losing deletion tasks.

## Risks / Trade-offs

- **Docker internal vs browser host for MinIO presigned URLs** → Separate `devflow.storage.endpoint` (backend-to-MinIO) from `devflow.storage.public-endpoint` (used by `S3Presigner`) and configure MinIO bucket CORS explicitly in `docker-compose.yml`.
- **Abandoned `PENDING` uploads holding workspace quota** → Short 5-minute TTL on `PENDING` reservations plus periodic sweep moving expired rows to `attachment_deletion_outbox`.
- **AWS SDK v2 dependency footprint** → Import only `software.amazon.awssdk:s3` with `url-connection-client` (lightweight, virtual-thread friendly, avoids Netty overhead).

## Migration Plan

Add MinIO service to `docker-compose.yml` and env vars to `.env.example`, run append-only Flyway migration, deploy backend with `devflow.storage.enabled` configurable (default enabled with MinIO in Docker Compose and deterministic fake in H2 tests; fails closed in production if enabled without credentials), then deploy frontend attachment UI.
