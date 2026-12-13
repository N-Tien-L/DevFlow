package io.devflow.board.internal.dto;

import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** PATCH DTO for custom board task template edits distinguishing omitted fields from explicit nulls (T-075). */
public final class PatchTaskTemplateRequest {

    private String name;
    private String descriptionTemplate;
    private TaskIssueType defaultIssueType;
    private TaskPriority defaultPriority;
    private Integer defaultStoryPoints;
    private List<String> checklistItems;
    private final Set<String> suppliedFields = new LinkedHashSet<>();

    public void setName(String name) {
        suppliedFields.add("name");
        this.name = name;
    }

    public void setDescriptionTemplate(String descriptionTemplate) {
        suppliedFields.add("descriptionTemplate");
        this.descriptionTemplate = descriptionTemplate;
    }

    public void setDefaultIssueType(TaskIssueType defaultIssueType) {
        suppliedFields.add("defaultIssueType");
        this.defaultIssueType = defaultIssueType;
    }

    public void setDefaultPriority(TaskPriority defaultPriority) {
        suppliedFields.add("defaultPriority");
        this.defaultPriority = defaultPriority;
    }

    public void setDefaultStoryPoints(Integer defaultStoryPoints) {
        suppliedFields.add("defaultStoryPoints");
        this.defaultStoryPoints = defaultStoryPoints;
    }

    public void setChecklistItems(List<String> checklistItems) {
        suppliedFields.add("checklistItems");
        this.checklistItems = checklistItems;
    }

    public String name() {
        return name;
    }

    public String descriptionTemplate() {
        return descriptionTemplate;
    }

    public TaskIssueType defaultIssueType() {
        return defaultIssueType;
    }

    public TaskPriority defaultPriority() {
        return defaultPriority;
    }

    public Integer defaultStoryPoints() {
        return defaultStoryPoints;
    }

    public List<String> checklistItems() {
        return checklistItems;
    }

    public boolean hasName() {
        return suppliedFields.contains("name");
    }

    public boolean hasDescriptionTemplate() {
        return suppliedFields.contains("descriptionTemplate");
    }

    public boolean hasDefaultIssueType() {
        return suppliedFields.contains("defaultIssueType");
    }

    public boolean hasDefaultPriority() {
        return suppliedFields.contains("defaultPriority");
    }

    public boolean hasDefaultStoryPoints() {
        return suppliedFields.contains("defaultStoryPoints");
    }

    public boolean hasChecklistItems() {
        return suppliedFields.contains("checklistItems");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }
}
