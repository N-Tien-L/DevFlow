# task-file-attachments Specification

## Purpose

Lets workspace members upload, preview, download, and delete task file and image attachments via short-lived S3-compatible presigned URLs (MinIO locally, Cloudflare R2 in production) with strict content validation, workspace quotas, and GDPR cascade cleanup.

## Requirements

### Requirement: Board members upload and download task attachments via short-lived presigned URLs
Members SHALL manage attachments via `POST /api/v1/tasks/{taskId}/attachments/presign`, `POST` and `GET /api/v1/tasks/{taskId}/attachments`, `GET /api/v1/attachments/{id}/download`, and `DELETE /api/v1/attachments/{id}`. Every stored `object_key` SHALL be server-generated without client path segments, and presigned PUT/GET URLs SHALL expire at the configured short TTL.

#### Scenario: Uploading to MinIO and downloading via presigned URLs succeeds
- **WHEN** a workspace member requests a presigned PUT URL, uploads a valid PNG image to MinIO, confirms the attachment, and requests a download URL
- **THEN** the attachment is listed on the task, the presigned GET URL serves the file before its TTL expires, and expired URLs are rejected by storage

#### Scenario: Unauthorized caller, archived board/task, or storage outage is rejected safely
- **WHEN** a non-member requests upload or download, a member targets an archived task or board, or object storage is unreachable
- **THEN** the API returns generic `404` for unauthorized access, `409` for archived state, or `503` with safe `ProblemDetail` for storage unavailability without leaking credentials or signed URLs

### Requirement: Uploads enforce magic-byte verification, MIME matching, executable blocking, and size limits
Both presign and confirm steps SHALL enforce an allowlisted MIME catalog and maximum per-file byte size. During confirmation, the server SHALL read the uploaded object's leading bytes from storage to verify that its magic bytes match the declared MIME type and reject executable or active-script payloads (including PE/ELF/Mach-O binaries, shell scripts, HTML, and JavaScript). Rejected objects SHALL be removed from storage and never committed as active attachments.

#### Scenario: Spoofed MIME type, executable binary, or oversized file is rejected
- **WHEN** a caller uploads an executable renamed to `.png`, a file whose magic bytes contradict its declared `Content-Type`, or a file exceeding the maximum byte limit
- **THEN** the API rejects the request with `400` or `413` `ProblemDetail` carrying a stable error code, schedules object removal, and does not attach the file to the task

#### Scenario: Client path traversal filename is sanitized
- **WHEN** a caller submits a filename such as `../../etc/passwd.png`
- **THEN** the stored `object_key` uses only server-generated UUID segments and the displayed filename strips path separators and unsafe characters

### Requirement: Workspace storage quotas are enforced atomically
Each workspace SHALL enforce a configurable total storage byte quota across active and pending-reservation attachments, plus a per-task attachment count cap. Presigning or finalizing an upload that would exceed the workspace quota or task attachment cap SHALL be rejected with a clear 4xx `ProblemDetail` explaining the limit.

#### Scenario: Exceeding workspace storage quota blocks new uploads
- **WHEN** a workspace's stored attachment bytes plus a newly requested upload exceed the configured workspace quota
- **THEN** the presign endpoint returns `409` or `413` `ProblemDetail` (`WORKSPACE_STORAGE_QUOTA_EXCEEDED`) and issues no presigned URL

#### Scenario: Deleting an attachment reclaims workspace quota
- **WHEN** a member deletes an active attachment on a task
- **THEN** the attachment row is removed immediately, the workspace's used bytes decrease accordingly, and object deletion is queued durably

### Requirement: Task, board, and workspace deletion cascades object cleanup for GDPR compliance
Deleting an attachment, task, board, or workspace SHALL durably record every affected `object_key` in a deletion outbox inside the same database transaction before removing metadata rows, and delete those objects from object storage outside any database transaction with retry on transient storage failures. Deleting a user account SHALL anonymize `uploader_id` on remaining attachments.

#### Scenario: Deleting a task or workspace removes stored objects
- **WHEN** a task with uploaded attachments or its owning workspace is deleted
- **THEN** the corresponding objects are deleted from MinIO/R2 and automated tests confirm the objects no longer exist in storage

#### Scenario: Transient storage outage retries deletion without losing keys
- **WHEN** object storage returns an error during cascade object deletion
- **THEN** the outbox entry remains scheduled with exponential backoff and deletes the object once storage recovers

### Requirement: Attachment actions enforce rate limits, batch card counts, and real-time updates
Attachment endpoints SHALL require authentication and per-actor mutation rate limiting (`429` with `Retry-After`). Task list responses SHALL batch-load attachment counts without N+1 queries, and attachment additions or removals SHALL publish board-scoped STOMP invalidations after commit.

#### Scenario: Burst attachment requests are throttled and UI syncs on commit
- **WHEN** a member exceeds the attachment mutation rate limit, or confirms/deletes an attachment while another member views the board
- **THEN** excess requests receive `429` with `Retry-After`, and committed changes refresh the task card count and attachment list over STOMP

### Requirement: Files belong to comments
A member SHALL be able to add files to a new comment by pasting, dropping or choosing them. Images SHALL be shown in the comment and other files as a line with name and size. The existing checks of type, size, quota and access SHALL apply. A comment SHALL hold at most ten files and MAY have no text when it has a file.

#### Scenario: Paste a screenshot
- **WHEN** a member pastes an image and sends the comment
- **THEN** the image is uploaded, belongs to the comment and is shown in it

#### Scenario: File is refused
- **WHEN** a file has a type or size that is not allowed, or the workspace has no space left
- **THEN** the member sees the reason, the text of the comment stays and other files are kept

#### Scenario: File of another task or person
- **WHEN** a comment names a file of another task, of another uploader, of another comment or one that is not uploaded
- **THEN** the answer is 400 `COMMENT_ATTACHMENT_INVALID` and no comment is created

#### Scenario: Delete the comment
- **WHEN** a comment with files is deleted
- **THEN** its files are deleted and their space is free again

### Requirement: Earlier files stay reachable
Files that were uploaded before this change, or that belong to no comment, SHALL be shown among the comments with uploader and time, and SHALL keep the rights to download and delete.

#### Scenario: Task with old files
- **WHEN** a member opens the comments of a task with files from before
- **THEN** each is shown at its time as an entry that somebody attached it

#### Scenario: Files cannot be listed
- **WHEN** the files cannot be read
- **THEN** the comments stay visible and the tab offers a retry for the files
