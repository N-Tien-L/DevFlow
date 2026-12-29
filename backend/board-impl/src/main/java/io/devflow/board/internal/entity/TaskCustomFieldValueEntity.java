package io.devflow.board.internal.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

/**
 * Strongly typed custom field value attached to a single task (T-076).
 *
 * <p>Exactly one of {@code textValue}, {@code numberValue}, {@code selectValue}, or {@code dateValue}
 * is non-null per persisted row; clearing a value deletes the row.
 */
@Entity
@Table(
        name = "task_custom_field_values",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_task_custom_field_value",
                columnNames = {"task_id", "field_id"}))
@EntityListeners(AuditingEntityListener.class)
public class TaskCustomFieldValueEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "task_id", nullable = false, updatable = false)
    private UUID taskId;

    @Column(name = "field_id", nullable = false, updatable = false)
    private UUID fieldId;

    @Column(name = "text_value", length = 500)
    private String textValue;

    @Column(name = "number_value", precision = 18, scale = 4)
    private BigDecimal numberValue;

    @Column(name = "select_value", length = 100)
    private String selectValue;

    @Column(name = "date_value")
    private LocalDate dateValue;

    @LastModifiedDate
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected TaskCustomFieldValueEntity() {
        // Required by JPA.
    }

    private TaskCustomFieldValueEntity(
            UUID taskId,
            UUID fieldId,
            String textValue,
            BigDecimal numberValue,
            String selectValue,
            LocalDate dateValue) {
        this.taskId = Objects.requireNonNull(taskId, "taskId must not be null");
        this.fieldId = Objects.requireNonNull(fieldId, "fieldId must not be null");
        this.textValue = textValue;
        this.numberValue = numberValue;
        this.selectValue = selectValue;
        this.dateValue = dateValue;
    }

    public static TaskCustomFieldValueEntity forText(UUID taskId, UUID fieldId, String value) {
        return new TaskCustomFieldValueEntity(
                taskId, fieldId, Objects.requireNonNull(value, "textValue must not be null"), null, null, null);
    }

    public static TaskCustomFieldValueEntity forNumber(UUID taskId, UUID fieldId, BigDecimal value) {
        return new TaskCustomFieldValueEntity(
                taskId, fieldId, null, Objects.requireNonNull(value, "numberValue must not be null"), null, null);
    }

    public static TaskCustomFieldValueEntity forSelect(UUID taskId, UUID fieldId, String value) {
        return new TaskCustomFieldValueEntity(
                taskId, fieldId, null, null, Objects.requireNonNull(value, "selectValue must not be null"), null);
    }

    public static TaskCustomFieldValueEntity forDate(UUID taskId, UUID fieldId, LocalDate value) {
        return new TaskCustomFieldValueEntity(
                taskId, fieldId, null, null, null, Objects.requireNonNull(value, "dateValue must not be null"));
    }

    @PrePersist
    void ensureTimestampOnInsert() {
        if (updatedAt == null) {
            updatedAt = Instant.now();
        }
    }

    @PreUpdate
    void touchUpdatedAt() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getTaskId() {
        return taskId;
    }

    public UUID getFieldId() {
        return fieldId;
    }

    public String getTextValue() {
        return textValue;
    }

    public BigDecimal getNumberValue() {
        return numberValue;
    }

    public String getSelectValue() {
        return selectValue;
    }

    public LocalDate getDateValue() {
        return dateValue;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setText(String value) {
        this.textValue = Objects.requireNonNull(value, "textValue must not be null");
        this.numberValue = null;
        this.selectValue = null;
        this.dateValue = null;
        this.updatedAt = Instant.now();
    }

    public void setNumber(BigDecimal value) {
        this.textValue = null;
        this.numberValue = Objects.requireNonNull(value, "numberValue must not be null");
        this.selectValue = null;
        this.dateValue = null;
        this.updatedAt = Instant.now();
    }

    public void setSelect(String value) {
        this.textValue = null;
        this.numberValue = null;
        this.selectValue = Objects.requireNonNull(value, "selectValue must not be null");
        this.dateValue = null;
        this.updatedAt = Instant.now();
    }

    public void setDate(LocalDate value) {
        this.textValue = null;
        this.numberValue = null;
        this.selectValue = null;
        this.dateValue = Objects.requireNonNull(value, "dateValue must not be null");
        this.updatedAt = Instant.now();
    }
}
