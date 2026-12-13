package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.board.api.CreateBoardCustomFieldRequest;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.CustomFieldValueKind;
import io.devflow.board.api.UpdateTaskCustomFieldValuesRequest;
import io.devflow.board.internal.dto.PatchBoardCustomFieldRequest;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Unit tests for strict custom field Jackson deserializers in {@link BoardJacksonConfiguration} (T-076). */
class BoardCustomFieldJacksonTest {

    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        mapper.registerModule(new BoardJacksonConfiguration().boardStrictEstimationJacksonModule());
    }

    @Test
    void rejectsNumericEnumOrdinalsAndUnknownFieldsOnCreateAndPatch() {
        assertThatThrownBy(() -> mapper.readValue(
                "{\"name\":\"Env\",\"fieldType\":0}", CreateBoardCustomFieldRequest.class))
                .isInstanceOf(BoardApiException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"name\":\"Env\",\"fieldType\":\"TEXT\",\"unknown\":1}", CreateBoardCustomFieldRequest.class))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("UNKNOWN_FIELDS"));
        assertThatThrownBy(() -> mapper.readValue(
                "{\"name\":\"Env\",\"fieldType\":\"TEXT\",\"required\":\"true\"}", CreateBoardCustomFieldRequest.class))
                .isInstanceOf(BoardApiException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"position\":1.5}", PatchBoardCustomFieldRequest.class))
                .isInstanceOf(BoardApiException.class);
        assertThatThrownBy(() -> mapper.readValue(
                "{\"extra\":true}", PatchBoardCustomFieldRequest.class))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("UNKNOWN_FIELDS"));
    }

    @Test
    void capturesExactJsonValueTokensAndRejectsBooleansArraysHugeExponentsAndUnknownProperties() throws Exception {
        UUID f1 = UUID.randomUUID();
        UUID f2 = UUID.randomUUID();
        UUID f3 = UUID.randomUUID();
        String json = """
                {
                  "values": [
                    {"fieldId": "%s", "value": "prod"},
                    {"fieldId": "%s", "value": 42.5},
                    {"fieldId": "%s", "value": null}
                  ]
                }
                """.formatted(f1, f2, f3);
        UpdateTaskCustomFieldValuesRequest parsed = mapper.readValue(json, UpdateTaskCustomFieldValuesRequest.class);
        assertThat(parsed.values()).hasSize(3);
        assertThat(parsed.values().get(0).valueKind()).isEqualTo(CustomFieldValueKind.STRING);
        assertThat(parsed.values().get(0).stringValue()).isEqualTo("prod");
        assertThat(parsed.values().get(1).valueKind()).isEqualTo(CustomFieldValueKind.NUMBER);
        assertThat(parsed.values().get(1).numberValue()).isEqualByComparingTo(new BigDecimal("42.5"));
        assertThat(parsed.values().get(2).valueKind()).isEqualTo(CustomFieldValueKind.NULL);

        // Boolean value rejected.
        assertThatThrownBy(() -> mapper.readValue(
                "{\"values\":[{\"fieldId\":\"" + f1 + "\",\"value\":true}]}",
                UpdateTaskCustomFieldValuesRequest.class))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_CUSTOM_FIELD_VALUE"));

        // Array date coercion rejected.
        assertThatThrownBy(() -> mapper.readValue(
                "{\"values\":[{\"fieldId\":\"" + f1 + "\",\"value\":[2026,12,31]}]}",
                UpdateTaskCustomFieldValuesRequest.class))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_CUSTOM_FIELD_VALUE"));

        // Huge exponent DoS and Integer.MIN_VALUE scale overflow (Math.abs(Integer.MIN_VALUE) trap) rejected.
        for (String dangerousNumber : new String[] {"1e99999999", "1e2147483648", "0e2147483648"}) {
            assertThatThrownBy(() -> mapper.readValue(
                    "{\"values\":[{\"fieldId\":\"" + f1 + "\",\"value\":" + dangerousNumber + "}]}",
                    UpdateTaskCustomFieldValuesRequest.class))
                    .isInstanceOf(BoardApiException.class)
                    .satisfies(ex -> assertThat(((BoardApiException) ex).code())
                            .isEqualTo("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE"));
        }

        // Defense-in-depth service guard also rejects Integer.MIN_VALUE scale directly without overflow or silent zero.
        for (String dangerousNumber : new String[] {"1e2147483648", "0e2147483648"}) {
            BigDecimal direct = new BigDecimal(dangerousNumber);
            assertThatThrownBy(() -> BoardCustomFieldService.validateNumberValue(direct))
                    .isInstanceOf(BoardApiException.class)
                    .satisfies(ex -> assertThat(((BoardApiException) ex).code())
                            .isEqualTo("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE"));
        }

        // Unknown property inside entry rejected.
        assertThatThrownBy(() -> mapper.readValue(
                "{\"values\":[{\"fieldId\":\"" + f1 + "\",\"value\":\"ok\",\"extra\":1}]}",
                UpdateTaskCustomFieldValuesRequest.class))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("UNKNOWN_FIELDS"));
    }

    @Test
    void parsesValidCreateAndPatchPayloads() throws Exception {
        CreateBoardCustomFieldRequest created = mapper.readValue(
                "{\"name\":\"Severity\",\"fieldType\":\"SELECT\",\"options\":[\"P1\",\"P2\"],\"required\":true}",
                CreateBoardCustomFieldRequest.class);
        assertThat(created.name()).isEqualTo("Severity");
        assertThat(created.fieldType()).isEqualTo(CustomFieldType.SELECT);
        assertThat(created.options()).containsExactly("P1", "P2");
        assertThat(created.required()).isTrue();

        PatchBoardCustomFieldRequest patched = mapper.readValue(
                "{\"name\":\"New Name\",\"position\":2}",
                PatchBoardCustomFieldRequest.class);
        assertThat(patched.hasName()).isTrue();
        assertThat(patched.hasPosition()).isTrue();
        assertThat(patched.hasRequired()).isFalse();
        assertThat(patched.hasOptions()).isFalse();
        assertThat(patched.hasFieldType()).isFalse();
        assertThat(patched.position()).isEqualTo(2);
    }
}
