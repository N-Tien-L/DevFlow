package io.devflow.ai.internal.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.TaskBreakdownProposal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.openai.api.ResponseFormat;
import org.springframework.lang.Nullable;

@DisplayName("StructuredOutputSchemaBuilder normalization, nullability, strictness, and caching")
class StructuredOutputSchemaBuilderTest {

    record FreeFormMetadata(String name, Map<String, Object> metadata) {}

    record WithUntypedObject(String name, Object payload) {}

    record WithJakartaNullable(String requiredField, @jakarta.annotation.Nullable String optionalField) {}

    record NestedChild(String label, @Nullable String note) {}

    record WithNullableNested(NestedChild first, @Nullable NestedChild second) {}

    record CyclicNode(String value, @Nullable CyclicNode next) {}

    record ExtremelyLongRecordNameThatClearlyExceedsSixtyFourCharactersWhenConvertedToSnakeCase(String value) {}

    private final StructuredOutputSchemaBuilder builder = new StructuredOutputSchemaBuilder();

    @Test
    @SuppressWarnings("unchecked")
    void normalizesTaskBreakdownProposalAsStrictSchema() {
        ResponseFormat format = builder.forType(TaskBreakdownProposal.class);

        assertThat(format).isNotNull();
        assertThat(format.getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
        ResponseFormat.JsonSchema jsonSchema = format.getJsonSchema();
        assertThat(jsonSchema.getName()).isEqualTo("task_breakdown_proposal");
        assertThat(jsonSchema.getStrict()).isTrue();

        Map<String, Object> schema = jsonSchema.getSchema();
        assertThat(schema).doesNotContainKeys("$schema", "$id", "$comment");
        assertThat(schema.get("additionalProperties")).isEqualTo(false);
        assertThat((List<String>) schema.get("required")).containsExactly("subtasks");

        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        Map<String, Object> subtasks = (Map<String, Object>) properties.get("subtasks");
        assertThat(subtasks.get("type")).isEqualTo("array");
        Map<String, Object> itemSchema = resolveRef(schema, (Map<String, Object>) subtasks.get("items"));
        assertThat(itemSchema).doesNotContainKeys("$schema", "$id", "$comment");
        assertThat(itemSchema.get("additionalProperties")).isEqualTo(false);
        assertThat((List<String>) itemSchema.get("required")).containsExactly("title", "description", "checklist");
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalizesSuggestedFixDraftWithNullableDiffAndCaveats() throws Exception {
        Class<?> suggestedFixDraft = Class.forName("io.devflow.ai.internal.fix.SuggestedFixDraft");

        ResponseFormat format = builder.forType(suggestedFixDraft);

        assertThat(format).isNotNull();
        assertThat(format.getType()).isEqualTo(ResponseFormat.Type.JSON_SCHEMA);
        assertThat(format.getJsonSchema().getName()).isEqualTo("suggested_fix_draft");
        assertThat(format.getJsonSchema().getStrict()).isTrue();

        Map<String, Object> schema = format.getJsonSchema().getSchema();
        assertThat(schema).doesNotContainKeys("$schema", "$id", "$comment");
        assertThat(schema.get("additionalProperties")).isEqualTo(false);
        assertThat((List<String>) schema.get("required"))
                .containsExactly("summary", "steps", "diff", "confidence", "caveats");

        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertThat(((Map<String, Object>) properties.get("summary")).get("type")).isEqualTo("string");
        assertThat(((Map<String, Object>) properties.get("steps")).get("type")).isEqualTo("array");
        assertThat(((Map<String, Object>) properties.get("diff")).get("type")).isEqualTo(List.of("string", "null"));
        assertThat(((Map<String, Object>) properties.get("confidence")).get("type")).isEqualTo("string");
        assertThat(((Map<String, Object>) properties.get("caveats")).get("type")).isEqualTo(List.of("array", "null"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalizesAiChecklistDraftAsStrictSchema() throws Exception {
        Class<?> aiChecklistDraft = Class.forName("io.devflow.ai.internal.fix.AiChecklistDraft");

        ResponseFormat format = builder.forType(aiChecklistDraft);

        assertThat(format).isNotNull();
        assertThat(format.getJsonSchema().getName()).isEqualTo("ai_checklist_draft");
        assertThat(format.getJsonSchema().getStrict()).isTrue();

        Map<String, Object> schema = format.getJsonSchema().getSchema();
        assertThat(schema.get("additionalProperties")).isEqualTo(false);
        assertThat((List<String>) schema.get("required")).containsExactly("cause", "items");
    }

    @Test
    void degradesFreeFormMapRecordToStrictFalse() {
        ResponseFormat format = builder.forType(FreeFormMetadata.class);

        assertThat(format).isNotNull();
        assertThat(format.getJsonSchema().getName()).isEqualTo("free_form_metadata");
        assertThat(format.getJsonSchema().getStrict()).isFalse();
        assertThat(format.getJsonSchema().getSchema()).doesNotContainKey("$schema");
    }

    @Test
    @SuppressWarnings("unchecked")
    void recognizesJakartaNullableAndNestedNullableRefWithoutSiblings() {
        ResponseFormat jakartaFormat = builder.forType(WithJakartaNullable.class);
        assertThat(jakartaFormat.getJsonSchema().getStrict()).isTrue();
        Map<String, Object> props = (Map<String, Object>) jakartaFormat.getJsonSchema().getSchema().get("properties");
        assertThat(((Map<String, Object>) props.get("requiredField")).get("type")).isEqualTo("string");
        assertThat(((Map<String, Object>) props.get("optionalField")).get("type"))
                .isEqualTo(List.of("string", "null"));

        ResponseFormat nestedFormat = builder.forType(WithNullableNested.class);
        assertThat(nestedFormat.getJsonSchema().getStrict()).isTrue();
        Map<String, Object> nestedSchema = nestedFormat.getJsonSchema().getSchema();
        Map<String, Object> nestedProps = (Map<String, Object>) nestedSchema.get("properties");
        Map<String, Object> second = (Map<String, Object>) nestedProps.get("second");
        if (second.containsKey("anyOf")) {
            assertThat((List<Map<String, Object>>) second.get("anyOf")).hasSize(2)
                    .anySatisfy(branch -> assertThat(branch).containsEntry("type", "null"))
                    .anySatisfy(branch -> assertThat(branch).containsKey("$ref"));
        } else {
            assertThat(second.get("type")).isEqualTo(List.of("object", "null"));
        }
        Map<String, Object> childDef = resolveRef(nestedSchema, (Map<String, Object>) nestedProps.get("first"));
        Map<String, Object> childProps = (Map<String, Object>) childDef.get("properties");
        assertThat(((Map<String, Object>) childProps.get("note")).get("type")).isEqualTo(List.of("string", "null"));
        assertThat((List<String>) childDef.get("required")).containsExactly("label", "note");
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesCyclicRecordWithoutInfiniteRecursion() {
        ResponseFormat format = builder.forType(CyclicNode.class);

        assertThat(format).isNotNull();
        Map<String, Object> schema = format.getJsonSchema().getSchema();
        assertThat(schema).doesNotContainKey("$schema");
        assertThat(schema.get("additionalProperties")).isEqualTo(false);
        assertThat((List<String>) schema.get("required")).containsExactly("value", "next");
    }

    @Test
    void returnsNullForNonObjectSchema() {
        assertThat(builder.forType(String.class)).isNull();
        assertThat(builder.forType(String.class)).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void cachesSameInstanceAndFreezesSchemaMap() {
        ResponseFormat first = builder.forType(TaskBreakdownProposal.class);
        ResponseFormat second = builder.forType(TaskBreakdownProposal.class);

        assertThat(second).isSameAs(first);
        Map<String, Object> schema = first.getJsonSchema().getSchema();
        assertThatThrownBy(() -> schema.put("injected", true))
                .isInstanceOf(UnsupportedOperationException.class);
        Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
        assertThatThrownBy(() -> properties.put("injected", Map.of()))
                .isInstanceOf(UnsupportedOperationException.class);
        Map<String, Object> subtasks = (Map<String, Object>) properties.get("subtasks");
        assertThatThrownBy(() -> subtasks.put("injected", true))
                .isInstanceOf(UnsupportedOperationException.class);
        List<String> required = (List<String>) schema.get("required");
        assertThatThrownBy(() -> required.add("injected"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void sanitizesUnicodeOnlyAndAnonymousClassNamesToSafeSchemaName() {
        class 日本語 {
        }
        Class<?> anonymous = new Object() {}.getClass();

        assertThat(StructuredOutputSchemaBuilder.toSchemaName(日本語.class))
                .isEqualTo("structured_output")
                .matches("^[a-zA-Z0-9_-]{1,64}$");
        assertThat(StructuredOutputSchemaBuilder.toSchemaName(anonymous))
                .isEqualTo("structured_output")
                .matches("^[a-zA-Z0-9_-]{1,64}$");
    }

    @Test
    void degradesStrictFalseForUnsupportedKeywordsRefSiblingsAndEmptySchemas() {
        assertThat(builder.forType(WithUntypedObject.class).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> validControl = Map.of("type", "object", "properties",
                Map.of("x", Map.of("type", "string")));
        assertThat(builder.buildFromRaw(NestedChild.class, validControl).getJsonSchema().getStrict()).isTrue();

        Map<String, Object> withOneOf = Map.of("type", "object", "properties",
                Map.of("x", Map.of("oneOf", List.of(Map.of("type", "string"), Map.of("type", "integer")))));
        assertThat(builder.buildFromRaw(NestedChild.class, withOneOf).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> withAllOf = Map.of("type", "object", "properties",
                Map.of("x", Map.of("allOf", List.of(Map.of("type", "string")))));
        assertThat(builder.buildFromRaw(NestedChild.class, withAllOf).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> withNot = Map.of("type", "object", "properties",
                Map.of("x", Map.of("type", "string", "not", Map.of("const", "bad"))));
        assertThat(builder.buildFromRaw(NestedChild.class, withNot).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> withPatternProps = Map.of("type", "object",
                "properties", Map.of("a", Map.of("type", "string")),
                "patternProperties", Map.of("^x-", Map.of("type", "string")));
        assertThat(builder.buildFromRaw(NestedChild.class, withPatternProps).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> withRefSibling = Map.of("type", "object",
                "$defs", Map.of("Child", Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")))),
                "properties", Map.of("child", Map.of("$ref", "#/$defs/Child", "description", "sibling")));
        assertThat(builder.buildFromRaw(NestedChild.class, withRefSibling).getJsonSchema().getStrict()).isFalse();

        Map<String, Object> withEmptyPropSchema = Map.of("type", "object",
                "properties", Map.of("anything", Map.of()));
        assertThat(builder.buildFromRaw(NestedChild.class, withEmptyPropSchema).getJsonSchema().getStrict()).isFalse();
    }

    @Test
    void truncatesLongSchemaNamesToSixtyFourSafeCharacters() {
        ResponseFormat format = builder.forType(
                ExtremelyLongRecordNameThatClearlyExceedsSixtyFourCharactersWhenConvertedToSnakeCase.class);

        assertThat(format).isNotNull();
        assertThat(format.getJsonSchema().getName())
                .hasSizeLessThanOrEqualTo(64)
                .matches("^[a-zA-Z0-9_-]{1,64}$");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> resolveRef(Map<String, Object> root, Map<String, Object> node) {
        Object ref = node.get("$ref");
        if (!(ref instanceof String refStr)) {
            return node;
        }
        if (refStr.startsWith("#/$defs/")) {
            String key = refStr.substring("#/$defs/".length());
            return (Map<String, Object>) ((Map<String, Object>) root.get("$defs")).get(key);
        }
        if (refStr.startsWith("#/definitions/")) {
            String key = refStr.substring("#/definitions/".length());
            return (Map<String, Object>) ((Map<String, Object>) root.get("definitions")).get(key);
        }
        return node;
    }
}
