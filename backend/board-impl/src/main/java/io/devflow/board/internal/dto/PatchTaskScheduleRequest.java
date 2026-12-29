package io.devflow.board.internal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * PATCH DTO for updating task schedule dates ({@code startDate}, {@code dueDate}) while
 * distinguishing omitted fields from explicit JSON {@code null} and rejecting unknown fields.
 */
public final class PatchTaskScheduleRequest {

    private Instant startDate;
    private Instant dueDate;
    private boolean startDatePresent;
    private boolean dueDatePresent;
    private final Set<String> suppliedFields = new LinkedHashSet<>();
    private final Set<String> unknownFields = new LinkedHashSet<>();

    @JsonProperty("startDate")
    public void setStartDate(Instant startDate) {
        this.startDatePresent = true;
        suppliedFields.add("startDate");
        this.startDate = startDate;
    }

    @JsonProperty("dueDate")
    public void setDueDate(Instant dueDate) {
        this.dueDatePresent = true;
        suppliedFields.add("dueDate");
        this.dueDate = dueDate;
    }

    @JsonAnySetter
    public void addUnknownField(String name, Object value) {
        unknownFields.add(name);
    }

    public Instant startDate() {
        return startDate;
    }

    public Instant dueDate() {
        return dueDate;
    }

    public boolean isStartDatePresent() {
        return startDatePresent;
    }

    public boolean isDueDatePresent() {
        return dueDatePresent;
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }

    public Set<String> unknownFields() {
        return Set.copyOf(unknownFields);
    }
}
