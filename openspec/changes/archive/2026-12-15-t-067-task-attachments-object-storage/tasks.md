# Tasks

## 1. Local MinIO infrastructure, storage config, and schema

- [x] 1.1 Write Testcontainers PostgreSQL migration tests verifying `task_attachments` constraints/indexes (`object_key` uniqueness, positive size, status check, cascade deletes) and `attachment_deletion_outbox` schema.
- [x] 1.2 Add `minio` and `minio-init` services to `docker-compose.yml`, document `STORAGE_*` variables in `.env.example`, configure `devflow.storage.*` and Resilience4j `objectStorage` in `application.yml`, add AWS SDK v2 S3 (`url-connection-client`) to `board-impl/build.gradle.kts`, and add the next free number Flyway migration + entities/repositories. Verify Testcontainers migration tests pass.

## 2. Object storage abstraction, validation, and quota enforcement

- [x] 2.1 Write unit tests for `AttachmentContentValidator` (PNG/JPEG/GIF/WEBP/PDF/ZIP/text magic bytes, MIME spoofing rejection, PE/ELF/Mach-O/script/HTML/SVG blocking, filename sanitization) and `S3ObjectStorageClient` (timeouts, Resilience4j retry/circuit breaker, non-pinning execution outside transactions).
- [x] 2.2 Implement `ObjectStorageClient`, `S3ObjectStorageClient`, `AttachmentContentValidator`, and test in-memory fake `InMemoryObjectStorageClient`. Verify unit tests pass.

## 3. Attachment REST API and GDPR cascade deletion outbox

- [x] 3.1 Write H2 API integration tests covering `POST /tasks/{id}/attachments/presign`, `POST /tasks/{id}/attachments`, `GET /tasks/{id}/attachments`, `GET /attachments/{id}/download`, `DELETE /attachments/{id}`, workspace quota enforcement, per-task cap, spoofed MIME/executable/oversized rejections, membership IDOR checks, rate limiting, storage outage `503`, and GDPR cascade object deletion on attachment, task, board, and workspace deletion plus user deletion uploader anonymization.
- [x] 3.2 Write Testcontainers integration test against `minio/minio` verifying real presigned PUT upload, presigned GET download, expired presigned URL rejection, and actual object removal in MinIO after task and workspace deletion.
- [x] 3.3 Implement `TaskAttachmentService`, `TaskAttachmentController`, `TaskAttachmentReader` (batch card counts), `AttachmentDeletionWorker` (outbox retry + expired `PENDING` sweeper, zero S3 calls inside `@Transactional`), hooks in `TaskManagementService` / `BoardManagementService` / `AccountCleanupProcessor`, and STOMP `CARD_ATTACHMENTS_CHANGED`. Verify H2 and Testcontainers MinIO tests pass.

## 4. Frontend attachments UI and card indicator

- [x] 4.1 Write Vitest tests for `boardApi` presign/PUT/confirm/download/delete flow, `TaskAttachmentsSection` (upload progress, image preview, download, delete, quota/type/size ProblemDetail errors), and attachment count badge on `TaskCard`.
- [x] 4.2 Implement `TaskAttachmentsSection.tsx`, integrate it into `TaskDetailModal.tsx`, display attachment count on `TaskCard.tsx`, and wire `CARD_ATTACHMENTS_CHANGED` in `boardMutation.ts` / `useBoardSync.ts`. Verify Vitest tests pass.

## 5. Verification

- [x] 5.1 Run `./gradlew check` (including `:verifyModuleBoundaries` and Testcontainers) from `backend/`.
- [x] 5.2 Run `npm run lint`, `npm test`, and `npm run build` from `frontend/`.
- [x] 5.3 Run `openspec validate t-067-task-attachments-object-storage --strict` and verify all tasks are complete.
- [x] 5.4 Open the implementation PR targeting `develop` with test evidence and link it on Trello T-067 ([PR #83](https://github.com/N-Tien-L/DevFlow/pull/83) merged, follow-up [PR #90](https://github.com/N-Tien-L/DevFlow/pull/90)).

## Workflow follow-up

- Archive the change with `/openspec-archive-change` after the PR merges into `develop` and move Trello T-067 to `Done`.
