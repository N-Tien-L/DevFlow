package io.devflow.board.internal.dto;

import io.devflow.board.api.RecurringCadence;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** PATCH DTO for recurring task schedule edits distinguishing omitted fields from explicit nulls (T-075). */
public final class PatchRecurringTaskRequest {

    private UUID columnId;
    private UUID templateId;
    private String title;
    private String description;
    private TaskPriority priority;
    private TaskIssueType issueType;
    private Integer storyPoints;
    private UUID assigneeId;
    private RecurringCadence cadence;
    private Integer intervalValue;
    private Integer dayOfWeek;
    private Integer dayOfMonth;
    private Instant nextRunAt;
    private Boolean enabled;
    private final Set<String> suppliedFields = new LinkedHashSet<>();

    public void setColumnId(UUID columnId) {
        suppliedFields.add("columnId");
        this.columnId = columnId;
    }

    public void setTemplateId(UUID templateId) {
        suppliedFields.add("templateId");
        this.templateId = templateId;
    }

    public void setTitle(String title) {
        suppliedFields.add("title");
        this.title = title;
    }

    public void setDescription(String description) {
        suppliedFields.add("description");
        this.description = description;
    }

    public void setPriority(TaskPriority priority) {
        suppliedFields.add("priority");
        this.priority = priority;
    }

    public void setIssueType(TaskIssueType issueType) {
        suppliedFields.add("issueType");
        this.issueType = issueType;
    }

    public void setStoryPoints(Integer storyPoints) {
        suppliedFields.add("storyPoints");
        this.storyPoints = storyPoints;
    }

    public void setAssigneeId(UUID assigneeId) {
        suppliedFields.add("assigneeId");
        this.assigneeId = assigneeId;
    }

    public void setCadence(RecurringCadence cadence) {
        suppliedFields.add("cadence");
        this.cadence = cadence;
    }

    public void setIntervalValue(Integer intervalValue) {
        suppliedFields.add("intervalValue");
        this.intervalValue = intervalValue;
    }

    public void setDayOfWeek(Integer dayOfWeek) {
        suppliedFields.add("dayOfWeek");
        this.dayOfWeek = dayOfWeek;
    }

    public void setDayOfMonth(Integer dayOfMonth) {
        suppliedFields.add("dayOfMonth");
        this.dayOfMonth = dayOfMonth;
    }

    public void setNextRunAt(Instant nextRunAt) {
        suppliedFields.add("nextRunAt");
        this.nextRunAt = nextRunAt;
    }

    public void setEnabled(Boolean enabled) {
        suppliedFields.add("enabled");
        this.enabled = enabled;
    }

    public UUID columnId() {
        return columnId;
    }

    public UUID templateId() {
        return templateId;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }

    public TaskPriority priority() {
        return priority;
    }

    public TaskIssueType issueType() {
        return issueType;
    }

    public Integer storyPoints() {
        return storyPoints;
    }

    public UUID assigneeId() {
        return assigneeId;
    }

    public RecurringCadence cadence() {
        return cadence;
    }

    public Integer intervalValue() {
        return intervalValue;
    }

    public Integer dayOfWeek() {
        return dayOfWeek;
    }

    public Integer dayOfMonth() {
        return dayOfMonth;
    }

    public Instant nextRunAt() {
        return nextRunAt;
    }

    public Boolean enabled() {
        return enabled;
    }

    public boolean hasColumnId() {
        return suppliedFields.contains("columnId");
    }

    public boolean hasTemplateId() {
        return suppliedFields.contains("templateId");
    }

    public boolean hasTitle() {
        return suppliedFields.contains("title");
    }

    public boolean hasDescription() {
        return suppliedFields.contains("description");
    }

    public boolean hasPriority() {
        return suppliedFields.contains("priority");
    }

    public boolean hasIssueType() {
        return suppliedFields.contains("issueType");
    }

    public boolean hasStoryPoints() {
        return suppliedFields.contains("storyPoints");
    }

    public boolean hasAssigneeId() {
        return suppliedFields.contains("assigneeId");
    }

    public boolean hasCadence() {
        return suppliedFields.contains("cadence");
    }

    public boolean hasIntervalValue() {
        return suppliedFields.contains("intervalValue");
    }

    public boolean hasDayOfWeek() {
        return suppliedFields.contains("dayOfWeek");
    }

    public boolean hasDayOfMonth() {
        return suppliedFields.contains("dayOfMonth");
    }

    public boolean hasNextRunAt() {
        return suppliedFields.contains("nextRunAt");
    }

    public boolean hasEnabled() {
        return suppliedFields.contains("enabled");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }
}
