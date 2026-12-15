# Proposal

Trello: [T-067](https://trello.com/c/CObUx3FY/94-t-067-implement-task-file-image-attachments-cloudflare-r2-minio-local) (Backlog)

## Why

Board members need to attach screenshots, logs, and documents directly to tasks instead of scattering files across chat tools. Attachments must upload and download safely via short-lived presigned URLs over S3-compatible object storage (MinIO locally, Cloudflare R2 in production), enforce content verification and workspace quotas, and clean up stored objects when tasks or workspaces are deleted.

### Acceptance criteria from Trello

> Upload files via presigned URL to MinIO (local) and download via presigned GET; links expire according to the configured TTL.
>
> Validate magic bytes and MIME type, reject executable files and oversized files with clear 4xx `ProblemDetail` responses.
>
> Enforce per-workspace storage quota and return a clear error when the limit is exceeded.
>
> Deleting a task or workspace deletes the corresponding objects from storage (GDPR cascade) with automated tests verifying object removal.

## What Changes

- Add an S3-compatible `ObjectStorageClient` abstraction in `board-impl` configured for MinIO locally (added to `docker-compose.yml` and `.env.example`) and Cloudflare R2 in production, with explicit network timeouts, Resilience4j retry/circuit breaker, and all outbound storage calls executed outside database transactions (per T-050 concurrency rules).
- Add attachment presign, confirm/finalize, list, presigned download, and delete APIs (`POST /api/v1/tasks/{taskId}/attachments/presign`, `POST /api/v1/tasks/{taskId}/attachments`, `GET /api/v1/tasks/{taskId}/attachments`, `GET /api/v1/attachments/{id}/download`, `DELETE /api/v1/attachments/{id}`) with generated server-owned object keys, magic-byte + MIME verification, executable rejection, per-file size cap, and per-workspace quota enforcement.
- Add durable `attachment_deletion_outbox` cascade cleanup on attachment, task, board, and workspace deletion so stored objects are reliably removed even across transient storage failures, plus GDPR uploader anonymization on user account deletion.
- Add `TaskAttachmentsSection` in `TaskDetailModal` (direct presigned PUT upload, image preview, presigned GET download, delete, quota/validation error handling) and attachment count indicator on `TaskCard`.

## Capabilities

### New Capabilities

- `task-file-attachments`: covers presigned object-storage upload/download, magic-byte/MIME and executable validation, workspace storage quotas, and durable GDPR cascade cleanup.

### Modified Capabilities

None.

## Impact

| Area | Owner | Impact |
|---|---|---|
| `board-api` | Xuan Le | Attachment DTOs, presign/confirm/download contracts, additive card attachment count, and STOMP invalidation types |
| `board-impl` | Xuan Le | `task_attachments` and `attachment_deletion_outbox` persistence, S3-compatible `ObjectStorageClient`, magic-byte validator, quota enforcement, outbox deletion worker, controller/service, and GDPR hooks |
| `app` & Infra | Xuan Le | `devflow.storage.*` config and Resilience4j policy in `application.yml`, MinIO service in `docker-compose.yml`, and `.env.example` variables |
| Frontend | Xuan Le | `TaskAttachmentsSection` in `TaskDetailModal`, attachment badge on `TaskCard`, and `boardApi` presign/upload/download methods |
| Board schema via `app` | Xuan Le | Append-only Flyway migration adding `task_attachments` and `attachment_deletion_outbox` |

Inline virus-scanning appliances, image transcoding pipelines, public unauthenticated file sharing links, and versioned file history are out of scope.
