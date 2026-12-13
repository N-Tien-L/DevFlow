package io.devflow.board.api;

import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

/** Request payload for instantiating a task and its checklist items atomically from a template (T-075). */
public final class CreateTaskFromTemplateRequest {

    @NotNull
    private UUID templateId;
    private String title;
    private String description;
    private TaskPriority priority;
    private UUID assigneeId;
    private Instant dueDate;
    private TaskIssueType issueType;
    private Integer storyPoints;
    private boolean titleProvided;
    private boolean descriptionProvided;
    private boolean priorityProvided;
    private boolean issueTypeProvided;
    private boolean storyPointsProvided;

    public UUID getTemplateId() {
        return templateId;
    }

    public void setTemplateId(UUID templateId) {
        this.templateId = templateId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.titleProvided = true;
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.descriptionProvided = true;
        this.description = description;
    }

    public TaskPriority getPriority() {
        return priority;
    }

    public void setPriority(TaskPriority priority) {
        this.priorityProvided = true;
        this.priority = priority;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public void setAssigneeId(UUID assigneeId) {
        this.assigneeId = assigneeId;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public void setDueDate(Instant dueDate) {
        this.dueDate = dueDate;
    }

    public TaskIssueType getIssueType() {
        return issueType;
    }

    public void setIssueType(TaskIssueType issueType) {
        this.issueTypeProvided = true;
        this.issueType = issueType;
    }

    public Integer getStoryPoints() {
        return storyPoints;
    }

    public void setStoryPoints(Integer storyPoints) {
        this.storyPointsProvided = true;
        this.storyPoints = storyPoints;
    }

    public boolean isTitleProvided() {
        return titleProvided;
    }

    public boolean isDescriptionProvided() {
        return descriptionProvided;
    }

    public boolean isPriorityProvided() {
        return priorityProvided;
    }

    public boolean isIssueTypeProvided() {
        return issueTypeProvided;
    }

    public boolean isStoryPointsProvided() {
        return storyPointsProvided;
    }
}
