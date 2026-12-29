package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/** Board-owned recurring task schedule (T-075); {@code assigneeId} and {@code createdBy} are soft Auth refs. */
@Entity
@Table(name = "board_recurring_tasks")
@EntityListeners(AuditingEntityListener.class)
public class BoardRecurringTaskEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "board_id", nullable = false, updatable = false)
    private UUID boardId;

    @Column(name = "column_id", nullable = false)
    private UUID columnId;

    @Column(name = "template_id")
    private UUID templateId;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 20)
    @ColumnDefault("'MEDIUM'")
    private TaskPriority priority = TaskPriority.MEDIUM;

    @Enumerated(EnumType.STRING)
    @Column(name = "issue_type", nullable = false, length = 20)
    @ColumnDefault("'TASK'")
    private TaskIssueType issueType = TaskIssueType.TASK;

    @Column(name = "story_points")
    private Integer storyPoints;

    @Column(name = "assignee_id")
    private UUID assigneeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "cadence", nullable = false, length = 20)
    private RecurringCadence cadence;

    @Column(name = "interval_value", nullable = false)
    @ColumnDefault("1")
    private int intervalValue = 1;

    @Column(name = "day_of_week")
    private Integer dayOfWeek;

    @Column(name = "day_of_month")
    private Integer dayOfMonth;

    @Column(name = "next_run_at", nullable = false)
    private Instant nextRunAt;

    @Column(name = "last_run_at")
    private Instant lastRunAt;

    @Column(name = "enabled", nullable = false)
    @ColumnDefault("true")
    private boolean enabled = true;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @CreatedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected BoardRecurringTaskEntity() {
        // Required by JPA.
    }

    public BoardRecurringTaskEntity(
            UUID boardId,
            UUID columnId,
            UUID templateId,
            String title,
            String description,
            TaskPriority priority,
            TaskIssueType issueType,
            Integer storyPoints,
            UUID assigneeId,
            RecurringCadence cadence,
            int intervalValue,
            Integer dayOfWeek,
            Integer dayOfMonth,
            Instant nextRunAt,
            boolean enabled,
            UUID createdBy) {
        this.boardId = Objects.requireNonNull(boardId, "boardId must not be null");
        this.columnId = Objects.requireNonNull(columnId, "columnId must not be null");
        this.templateId = templateId;
        this.title = Objects.requireNonNull(title, "title must not be null");
        this.description = description;
        this.priority = priority == null ? TaskPriority.MEDIUM : priority;
        this.issueType = issueType == null ? TaskIssueType.TASK : issueType;
        this.storyPoints = storyPoints;
        this.assigneeId = assigneeId;
        this.cadence = Objects.requireNonNull(cadence, "cadence must not be null");
        this.intervalValue = intervalValue;
        this.dayOfWeek = dayOfWeek;
        this.dayOfMonth = dayOfMonth;
        this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt must not be null");
        this.enabled = enabled;
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
    }

    @PrePersist
    void ensureTimestampsOnInsert() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (updatedAt == null) {
            updatedAt = createdAt;
        }
    }

    @PreUpdate
    void touchUpdatedAt() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getBoardId() {
        return boardId;
    }

    public UUID getColumnId() {
        return columnId;
    }

    public void setColumnId(UUID columnId) {
        this.columnId = Objects.requireNonNull(columnId, "columnId must not be null");
    }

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
        this.title = Objects.requireNonNull(title, "title must not be null");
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
        this.priority = Objects.requireNonNull(priority, "priority must not be null");
    }

    public TaskIssueType getIssueType() {
        return issueType;
    }

    public void setIssueType(TaskIssueType issueType) {
        this.issueType = Objects.requireNonNull(issueType, "issueType must not be null");
    }

    public Integer getStoryPoints() {
        return storyPoints;
    }

    public void setStoryPoints(Integer storyPoints) {
        this.storyPoints = storyPoints;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public void setAssigneeId(UUID assigneeId) {
        this.assigneeId = assigneeId;
    }

    public RecurringCadence getCadence() {
        return cadence;
    }

    public void setCadence(RecurringCadence cadence) {
        this.cadence = Objects.requireNonNull(cadence, "cadence must not be null");
    }

    public int getIntervalValue() {
        return intervalValue;
    }

    public void setIntervalValue(int intervalValue) {
        this.intervalValue = intervalValue;
    }

    public Integer getDayOfWeek() {
        return dayOfWeek;
    }

    public void setDayOfWeek(Integer dayOfWeek) {
        this.dayOfWeek = dayOfWeek;
    }

    public Integer getDayOfMonth() {
        return dayOfMonth;
    }

    public void setDayOfMonth(Integer dayOfMonth) {
        this.dayOfMonth = dayOfMonth;
    }

    public Instant getNextRunAt() {
        return nextRunAt;
    }

    public void setNextRunAt(Instant nextRunAt) {
        this.nextRunAt = Objects.requireNonNull(nextRunAt, "nextRunAt must not be null");
    }

    public Instant getLastRunAt() {
        return lastRunAt;
    }

    public void setLastRunAt(Instant lastRunAt) {
        this.lastRunAt = lastRunAt;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public UUID getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(UUID createdBy) {
        this.createdBy = Objects.requireNonNull(createdBy, "createdBy must not be null");
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
