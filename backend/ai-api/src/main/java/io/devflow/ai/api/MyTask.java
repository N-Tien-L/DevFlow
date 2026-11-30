package io.devflow.ai.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One open task assigned to the caller ("what am I working on", PRODUCT_SPEC.md Section 5.2c).
 *
 * @param taskId        the task
 * @param title         task title
 * @param status        status category of the task's column: TODO, IN_PROGRESS or IN_REVIEW
 * @param dueDate       due date, or {@code null}
 * @param workspaceId   workspace the task belongs to
 * @param workspaceName that workspace's name
 */
public record MyTask(UUID taskId, String title, String status, LocalDate dueDate, UUID workspaceId,
        String workspaceName) {
}
