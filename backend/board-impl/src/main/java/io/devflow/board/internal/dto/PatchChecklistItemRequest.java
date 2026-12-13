package io.devflow.board.internal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashSet;
import java.util.Set;

/** PATCH DTO for a task checklist item distinguishing omitted properties from explicit JSON nulls (T-065). */
public final class PatchChecklistItemRequest {

    private String title;
    private Boolean completed;
    private Integer position;
    private final Set<String> suppliedFields = new LinkedHashSet<>();
    private final Set<String> unknownFields = new LinkedHashSet<>();

    @JsonProperty("title")
    public void setTitle(String title) {
        suppliedFields.add("title");
        this.title = title;
    }

    @JsonProperty("completed")
    public void setCompleted(Boolean completed) {
        suppliedFields.add("completed");
        this.completed = completed;
    }

    @JsonProperty("position")
    public void setPosition(Integer position) {
        suppliedFields.add("position");
        this.position = position;
    }

    @JsonAnySetter
    public void addUnknownField(String name, Object value) {
        unknownFields.add(name);
    }

    public String title() {
        return title;
    }

    public Boolean completed() {
        return completed;
    }

    public Integer position() {
        return position;
    }

    public boolean hasTitle() {
        return suppliedFields.contains("title");
    }

    public boolean hasCompleted() {
        return suppliedFields.contains("completed");
    }

    public boolean hasPosition() {
        return suppliedFields.contains("position");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }

    public Set<String> unknownFields() {
        return Set.copyOf(unknownFields);
    }
}
