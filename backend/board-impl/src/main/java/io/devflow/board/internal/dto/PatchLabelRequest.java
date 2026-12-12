package io.devflow.board.internal.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashSet;
import java.util.Set;

/** PATCH DTO for a board label that distinguishes an omitted property from an explicit JSON null. */
public final class PatchLabelRequest {

    private String name;
    private String color;
    private final Set<String> suppliedFields = new LinkedHashSet<>();
    private final Set<String> unknownFields = new LinkedHashSet<>();

    @JsonProperty("name")
    public void setName(String name) {
        suppliedFields.add("name");
        this.name = name;
    }

    @JsonProperty("color")
    public void setColor(String color) {
        suppliedFields.add("color");
        this.color = color;
    }

    @JsonAnySetter
    public void addUnknownField(String name, Object value) {
        unknownFields.add(name);
    }

    public String name() {
        return name;
    }

    public String color() {
        return color;
    }

    public boolean hasName() {
        return suppliedFields.contains("name");
    }

    public boolean hasColor() {
        return suppliedFields.contains("color");
    }

    public Set<String> suppliedFields() {
        return Set.copyOf(suppliedFields);
    }

    public Set<String> unknownFields() {
        return Set.copyOf(unknownFields);
    }
}