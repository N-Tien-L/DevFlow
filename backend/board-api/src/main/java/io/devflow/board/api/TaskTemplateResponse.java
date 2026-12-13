package io.devflow.board.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Built-in or custom task template representation returned by the Board REST API (T-075). */
public record TaskTemplateResponse(
        UUID id,
        UUID boardId,
        String name,
        String descriptionTemplate,
        TaskIssueType defaultIssueType,
        TaskPriority defaultPriority,
        Integer defaultStoryPoints,
        List<String> checklistItems,
        boolean builtIn,
        String builtInKey,
        UUID createdBy,
        Instant createdAt,
        Instant updatedAt) {
}
