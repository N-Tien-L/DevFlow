package io.devflow.board.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Full replacement for task content; column and position are changed only by the move API.
 * Additive estimation fields ({@code issueType}, {@code storyPoints}) preserve existing values
 * when omitted by legacy clients.
 */
public final class UpdateTaskRequest {

    @NotBlank
    private String title;

    private String description;

    @NotNull
    private TaskPriority priority;

    private UUID assigneeId;
    private List<UUID> assigneeIds;
    private Instant startDate;
    private Instant dueDate;
    private TaskIssueType issueType;
    private Integer storyPoints;
    private boolean startDateProvided;
    private boolean issueTypeProvided;
    private boolean storyPointsProvided;

    public UpdateTaskRequest() {
    }

    public UpdateTaskRequest(
            String title,
            String description,
            TaskPriority priority,
            UUID assigneeId,
            Instant dueDate) {
        this.title = title;
        this.description = description;
        this.priority = priority;
        this.assigneeId = assigneeId;
        this.dueDate = dueDate;
    }

    public String getTitle() {
        return title;
    }

    public String title() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getDescription() {
        return description;
    }

    public String description() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public TaskPriority getPriority() {
        return priority;
    }

    public TaskPriority priority() {
        return priority;
    }

    public void setPriority(TaskPriority priority) {
        this.priority = priority;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public UUID assigneeId() {
        return assigneeId;
    }

    public void setAssigneeId(UUID assigneeId) {
        this.assigneeId = assigneeId;
    }

    public List<UUID> getAssigneeIds() {
        return assigneeIds;
    }

    public List<UUID> assigneeIds() {
        return assigneeIds;
    }

    public void setAssigneeIds(List<UUID> assigneeIds) {
        this.assigneeIds = assigneeIds;
    }

    public Instant getStartDate() {
        return startDate;
    }

    public Instant startDate() {
        return startDate;
    }

    public void setStartDate(Instant startDate) {
        this.startDateProvided = true;
        this.startDate = startDate;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public Instant dueDate() {
        return dueDate;
    }

    public void setDueDate(Instant dueDate) {
        this.dueDate = dueDate;
    }

    public TaskIssueType getIssueType() {
        return issueType;
    }

    public TaskIssueType issueType() {
        return issueType;
    }

    public void setIssueType(TaskIssueType issueType) {
        this.issueTypeProvided = true;
        this.issueType = issueType;
    }

    public Integer getStoryPoints() {
        return storyPoints;
    }

    public Integer storyPoints() {
        return storyPoints;
    }

    public void setStoryPoints(Integer storyPoints) {
        this.storyPointsProvided = true;
        this.storyPoints = storyPoints;
    }

    public boolean hasStartDate() {
        return startDateProvided;
    }

    public boolean hasIssueType() {
        return issueTypeProvided;
    }

    public boolean hasStoryPoints() {
        return storyPointsProvided;
    }
}
