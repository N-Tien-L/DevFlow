package io.devflow.board.internal.dto;

import io.devflow.board.api.CustomFieldType;
import java.util.List;
import java.util.Set;

/**
 * PATCH DTO for updating a board custom field definition while distinguishing omitted properties
 * from explicit JSON nulls (T-076).
 */
public final class PatchBoardCustomFieldRequest {

    private final String name;
    private final CustomFieldType fieldType;
    private final List<String> options;
    private final Boolean required;
    private final Integer position;
    private final Set<String> suppliedFields;

    public PatchBoardCustomFieldRequest(
            String name,
            CustomFieldType fieldType,
            List<String> options,
            Boolean required,
            Integer position,
            Set<String> suppliedFields) {
        this.name = name;
        this.fieldType = fieldType;
        this.options = options == null ? null : List.copyOf(options);
        this.required = required;
        this.position = position;
        this.suppliedFields = suppliedFields == null ? Set.of() : Set.copyOf(suppliedFields);
    }

    public String name() {
        return name;
    }

    public CustomFieldType fieldType() {
        return fieldType;
    }

    public List<String> options() {
        return options;
    }

    public Boolean required() {
        return required;
    }

    public Integer position() {
        return position;
    }

    public boolean hasName() {
        return suppliedFields.contains("name");
    }

    public boolean hasFieldType() {
        return suppliedFields.contains("fieldType");
    }

    public boolean hasOptions() {
        return suppliedFields.contains("options");
    }

    public boolean hasRequired() {
        return suppliedFields.contains("required");
    }

    public boolean hasPosition() {
        return suppliedFields.contains("position");
    }

    public Set<String> suppliedFields() {
        return suppliedFields;
    }
}
