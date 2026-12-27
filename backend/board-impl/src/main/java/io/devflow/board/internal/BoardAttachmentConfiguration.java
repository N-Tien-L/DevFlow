package io.devflow.board.internal;

import io.devflow.board.internal.storage.AttachmentContentValidator;
import io.devflow.board.internal.storage.ObjectStorageConfiguration;
import org.springframework.context.annotation.Import;

/** The attachment beans and their two jobs, for split Board. The monolith scans them itself. */
@Import({TaskAttachmentController.class, TaskAttachmentService.class, TaskAttachmentRateLimiter.class,
        TaskAttachmentMetrics.class, WorkspaceAttachmentLock.class, AttachmentContentValidator.class,
        AttachmentDeletionWorker.class, AttachmentCleanupExecutor.class, ObjectStorageConfiguration.class})
class BoardAttachmentConfiguration {
}
