package io.devflow.board.api;

import java.util.List;
import java.util.UUID;

/** Response payload listing all custom fields and their values for a single task (T-076). */
public record TaskCustomFieldsResponse(
        UUID taskId,
        UUID boardId,
        List<TaskCustomFieldValueResponse> fields) {
}
