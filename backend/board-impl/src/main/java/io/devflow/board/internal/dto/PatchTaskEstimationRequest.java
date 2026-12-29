package io.devflow.board.internal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.devflow.board.api.TaskIssueType;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * PATCH DTO for task estimation ({@code issueType}, {@code storyPoints}) that distinguishes
 * omitted fields from explicit JSON {@code null}, rejects non-integral story points, and
 * rejects unknown/mass-assigned properties.
 */
public final class PatchTaskEstimationRequest {

    private TaskIssueType issueType;
    private Integer storyPoints;
    private boolean invalidStoryPoints;
    private final Set<String> suppliedFields = new LinkedHashSet<>();
    private final Set<String> unknownFields = new LinkedHashSet<>();

    @JsonProperty("issueType")
    public void setIssueType(TaskIssueType issueType) {
        suppliedFields.add("issueType");
        this.issueType = issueType;
    }

    @JsonProperty("storyPoints")
    public void setStoryPoints(JsonNode value) {
        suppliedFields.add("storyPoints");
        if (value == null || value.isNull()) {
            this.storyPoints = null;
            this.invalidStoryPoints = false;
        } else if (value.isIntegralNumber() && value.canConvertToInt()) {
            this.storyPoints = value.intValue();
            this.invalidStoryPoints = false;
        } else {
            this.storyPoints = null;
            this.invalidStoryPoints = true;
        }
    }

    @JsonAnySetter
    public void addUnknownField(String name, Object value) {
        unknownFields.add(name);
    }

    public TaskIssueType issueType() {
        return issueType;
    }

    public Integer storyPoints() {
        return storyPoints;
    }

    public boolean isInvalidStoryPoints() {
        return invalidStoryPoints;
    }

    public boolean hasIssueType() {
        return suppliedFields.contains("issueType");
    }

    public boolean hasStoryPoints() {
        return suppliedFields.contains("storyPoints");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }

    public Set<String> unknownFields() {
        return Set.copyOf(unknownFields);
    }
}
