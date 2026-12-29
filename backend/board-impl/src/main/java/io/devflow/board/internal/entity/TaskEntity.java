package io.devflow.board.internal.entity;

import io.devflow.common.entity.BaseEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.Hibernate;

/** A task in a Kanban column. */
@Entity
@Table(name = "tasks")
public class TaskEntity extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "column_id", nullable = false)
    private ColumnEntity column;

    @Column(name = "title", nullable = false, length = 255)
    private String title;

    @Column(name = "description", columnDefinition = "text")
    private String description;

    @Column(name = "position", nullable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 50)
    private TaskPriority priority = TaskPriority.MEDIUM;

    @Enumerated(EnumType.STRING)
    @Column(name = "issue_type", nullable = false, length = 20)
    @org.hibernate.annotations.ColumnDefault("'TASK'")
    private TaskIssueType issueType = TaskIssueType.TASK;

    @Column(name = "story_points")
    private Integer storyPoints;

    @Column(name = "sprint_id")
    private UUID sprintId;

    @Column(name = "backlog_rank", length = 64)
    private String backlogRank;

    @Column(name = "assignee_id")
    private UUID assigneeId;

    @Column(name = "start_date")
    private Instant startDate;

    @Column(name = "due_date")
    private Instant dueDate;

    @org.hibernate.annotations.Generated(event = org.hibernate.generator.EventType.INSERT)
    @Column(name = "task_number", insertable = false, updatable = false)
    private Integer taskNumber;

    public String getTaskKey() {
        return taskNumber == null ? null : String.format(java.util.Locale.ROOT, "T-%03d", taskNumber);
    }

    @Column(name = "last_manual_status_changed_at")
    private Instant lastManualStatusChangedAt;

    public Instant getLastManualStatusChangedAt() { return lastManualStatusChangedAt; }

    public void setLastManualStatusChangedAt(Instant value) { lastManualStatusChangedAt = value; }

    @Column(name = "is_archived", nullable = false)
    @org.hibernate.annotations.ColumnDefault("false")
    private boolean archived;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "archived_by")
    private UUID archivedBy;

    public boolean isArchived() {
        return archived;
    }

    public Instant getArchivedAt() {
        return archivedAt;
    }

    public UUID getArchivedBy() {
        return archivedBy;
    }

    public void archive(Instant timestamp, UUID actorId) {
        archived = true;
        archivedAt = timestamp;
        archivedBy = actorId;
    }

    public void restore() {
        archived = false;
        archivedAt = null;
        archivedBy = null;
    }

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @OneToMany(mappedBy = "task", cascade = {CascadeType.PERSIST, CascadeType.MERGE, CascadeType.REMOVE})
    private List<CommentEntity> comments = new ArrayList<>();

    protected TaskEntity() {
        // Required by JPA.
    }

    public TaskEntity(ColumnEntity column, String title, int position) {
        if (column == null) {
            throw new IllegalArgumentException("column must not be null");
        }
        this.title = title;
        this.position = position;
        moveTo(column);
    }

    public ColumnEntity getColumn() {
        return column;
    }

    /**
     * Changes the owning column while keeping both in-memory sides synchronized. A list that was not loaded stays so:
     * loading it brings every card of the column into the session, and each later flush checks all of them.
     */
    public void moveTo(ColumnEntity newColumn) {
        if (newColumn == null) {
            throw new IllegalArgumentException("column must not be null");
        }
        boolean created = this.column == null;
        if (!created && this.column != newColumn && Hibernate.isInitialized(this.column.getTasks())) {
            this.column.removeTask(this);
        }
        this.column = newColumn;
        // A new card may be saved through its column.
        if ((created || Hibernate.isInitialized(newColumn.getTasks())) && !newColumn.getTasks().contains(this)) {
            newColumn.getTasks().add(this);
        }
    }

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

    public int getPosition() {
        return position;
    }

    public void setPosition(int position) {
        this.position = position;
    }

    public TaskPriority getPriority() {
        return priority;
    }

    public void setPriority(TaskPriority priority) {
        this.priority = priority;
    }

    public TaskIssueType getIssueType() {
        return issueType;
    }

    public void setIssueType(TaskIssueType issueType) {
        if (issueType == null) {
            throw new IllegalArgumentException("issueType must not be null");
        }
        this.issueType = issueType;
    }

    public Integer getStoryPoints() {
        return storyPoints;
    }

    public void setStoryPoints(Integer storyPoints) {
        this.storyPoints = storyPoints;
    }

    public UUID getSprintId() {
        return sprintId;
    }

    public void setSprintId(UUID sprintId) {
        this.sprintId = sprintId;
    }

    public String getBacklogRank() {
        return backlogRank;
    }

    public void setBacklogRank(String backlogRank) {
        this.backlogRank = backlogRank;
    }

    public UUID getAssigneeId() {
        return assigneeId;
    }

    public void setAssigneeId(UUID assigneeId) {
        this.assigneeId = assigneeId;
    }

    public Instant getStartDate() {
        return startDate;
    }

    public void setStartDate(Instant startDate) {
        this.startDate = startDate;
    }

    public Instant getDueDate() {
        return dueDate;
    }

    public long getVersion() {
        return version;
    }

    public void markModified(Instant timestamp) {
        Instant current = getUpdatedAt();
        Instant next = timestamp == null ? Instant.now() : timestamp;
        if (current != null && !next.isAfter(current)) {
            next = current.plusNanos(1_000);
        }
        touchUpdatedAt(next);
    }

    public void setDueDate(Instant dueDate) {
        this.dueDate = dueDate;
    }

    public List<CommentEntity> getComments() {
        return comments;
    }

    public void addComment(CommentEntity comment) {
        if (comment == null) {
            throw new IllegalArgumentException("comment must not be null");
        }
        comment.attachToTask(this);
    }

    /** Removes a child from this in-memory collection; it does not delete the database row. */
    public void removeComment(CommentEntity comment) {
        comments.removeIf(candidate -> sameEntity(candidate, comment));
    }

    private static boolean sameEntity(BaseEntity left, BaseEntity right) {
        return left == right || (left.getId() != null && left.getId().equals(right.getId()));
    }
}
