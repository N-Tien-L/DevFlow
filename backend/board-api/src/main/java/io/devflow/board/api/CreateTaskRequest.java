package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request data for creating a task; IDs for actor, board, and position are server-owned. */
public final class CreateTaskRequest {

    @NotBlank
    private String title;

    private String description;

    private TaskPriority priority;
    private UUID assigneeId;
    private List<UUID> assigneeIds;
    private Instant startDate;
    private Instant dueDate;
    private TaskIssueType issueType;
    private Integer storyPoints;
    private boolean priorityProvided;
    private boolean startDateProvided;
    private boolean issueTypeProvided;
    private boolean storyPointsProvided;

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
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

    public List<UUID> getAssigneeIds() {
        return assigneeIds;
    }

    public void setAssigneeIds(List<UUID> assigneeIds) {
        this.assigneeIds = assigneeIds;
    }

    public Instant getStartDate() {
        return startDate;
    }

    public void setStartDate(Instant startDate) {
        this.startDateProvided = true;
        this.startDate = startDate;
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

    public boolean isPriorityProvided() {
        return priorityProvided;
    }

    public boolean isStartDateProvided() {
        return startDateProvided;
    }

    public boolean isIssueTypeProvided() {
        return issueTypeProvided;
    }

    public boolean isStoryPointsProvided() {
        return storyPointsProvided;
    }
}
