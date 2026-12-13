package io.devflow.board.api;

import java.math.BigDecimal;
import java.util.UUID;

/** Single custom field value submission with strict JSON token provenance (T-076). */
public record TaskCustomFieldValueInput(
        UUID fieldId,
        CustomFieldValueKind valueKind,
        String stringValue,
        BigDecimal numberValue) {

    public static TaskCustomFieldValueInput ofNull(UUID fieldId) {
        return new TaskCustomFieldValueInput(fieldId, CustomFieldValueKind.NULL, null, null);
    }

    public static TaskCustomFieldValueInput ofString(UUID fieldId, String value) {
        return new TaskCustomFieldValueInput(fieldId, CustomFieldValueKind.STRING, value, null);
    }

    public static TaskCustomFieldValueInput ofNumber(UUID fieldId, BigDecimal value) {
        return new TaskCustomFieldValueInput(fieldId, CustomFieldValueKind.NUMBER, null, value);
    }
}
