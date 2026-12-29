package io.devflow.board.internal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Set;

/** PATCH DTO for sprint edits distinguishing omitted properties from explicit JSON nulls. */
public final class PatchSprintRequest {

    private String name;
    private String goal;
    private LocalDate startDate;
    private LocalDate endDate;
    private final Set<String> suppliedFields = new LinkedHashSet<>();
    private final Set<String> unknownFields = new LinkedHashSet<>();

    @JsonProperty("name")
    public void setName(String name) {
        suppliedFields.add("name");
        this.name = name;
    }

    @JsonProperty("goal")
    public void setGoal(String goal) {
        suppliedFields.add("goal");
        this.goal = goal;
    }

    @JsonProperty("startDate")
    public void setStartDate(LocalDate startDate) {
        suppliedFields.add("startDate");
        this.startDate = startDate;
    }

    @JsonProperty("endDate")
    public void setEndDate(LocalDate endDate) {
        suppliedFields.add("endDate");
        this.endDate = endDate;
    }

    @JsonAnySetter
    public void addUnknownField(String fieldName, Object value) {
        unknownFields.add(fieldName);
    }

    public String name() {
        return name;
    }

    public String goal() {
        return goal;
    }

    public LocalDate startDate() {
        return startDate;
    }

    public LocalDate endDate() {
        return endDate;
    }

    public boolean hasName() {
        return suppliedFields.contains("name");
    }

    public boolean hasGoal() {
        return suppliedFields.contains("goal");
    }

    public boolean hasStartDate() {
        return suppliedFields.contains("startDate");
    }

    public boolean hasEndDate() {
        return suppliedFields.contains("endDate");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }

    public Set<String> unknownFields() {
        return Set.copyOf(unknownFields);
    }
}
