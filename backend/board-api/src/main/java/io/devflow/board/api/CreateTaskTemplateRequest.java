package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/** Request payload to create a custom board task template (T-075). */
public record CreateTaskTemplateRequest(
        @NotBlank @Size(max = 120) String name,
        String descriptionTemplate,
        TaskIssueType defaultIssueType,
        TaskPriority defaultPriority,
        Integer defaultStoryPoints,
        List<String> checklistItems) {
}
