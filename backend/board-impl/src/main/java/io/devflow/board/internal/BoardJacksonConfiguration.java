package io.devflow.board.internal;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.InputCoercionException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.devflow.board.api.AddCommentReactionRequest;
import io.devflow.board.api.BoardBulkActionRequest;
import io.devflow.board.api.BoardBulkActionType;
import io.devflow.board.api.BoardFilterCriteria;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CommentReactionEmoji;
import io.devflow.board.api.CreateBoardCustomFieldRequest;
import io.devflow.board.api.CreateBoardFilterPresetRequest;
import io.devflow.board.api.CreateColumnRequest;
import io.devflow.board.api.CreateSprintRequest;
import io.devflow.board.api.CreateTaskRequest;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.FilterDueOption;
import io.devflow.board.api.FilterPresetScope;
import io.devflow.board.api.SprintStatus;
import io.devflow.board.api.SprintUnfinishedAction;
import io.devflow.board.api.StartSprintRequest;
import io.devflow.board.api.TaskCustomFieldValueInput;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskLinkDirection;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.UpdateTaskCustomFieldValuesRequest;
import io.devflow.board.api.UpdateTaskRequest;
import io.devflow.board.internal.dto.PatchBoardCustomFieldRequest;
import io.devflow.board.internal.dto.PatchColumnRequest;
import io.devflow.board.internal.dto.PatchSprintRequest;
import io.devflow.board.internal.dto.PatchTaskScheduleRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers strict JSON token deserializers for board DTOs inside {@code board-impl} so
 * {@code board-api} stays Jackson-free while rejecting float truncation, string/number coercion,
 * numeric enum ordinals, and unknown properties.
 */
@Configuration
class BoardJacksonConfiguration {

    @Bean
    Module boardStrictEstimationJacksonModule() {
        SimpleModule module = new SimpleModule("boardStrictEstimation");
        module.addDeserializer(ColumnStatusCategory.class, new StrictStringEnumDeserializer<>(ColumnStatusCategory.class));
        module.addDeserializer(TaskIssueType.class, new StrictStringEnumDeserializer<>(TaskIssueType.class));
        module.addDeserializer(TaskLinkDirection.class, new StrictStringEnumDeserializer<>(TaskLinkDirection.class));
        module.addDeserializer(TaskPriority.class, new StrictStringEnumDeserializer<>(TaskPriority.class));
        module.addDeserializer(FilterPresetScope.class, new StrictStringEnumDeserializer<>(FilterPresetScope.class));
        module.addDeserializer(FilterDueOption.class, new StrictStringEnumDeserializer<>(FilterDueOption.class));
        module.addDeserializer(BoardBulkActionType.class, new StrictStringEnumDeserializer<>(BoardBulkActionType.class));
        module.addDeserializer(SprintStatus.class, new StrictStringEnumDeserializer<>(SprintStatus.class));
        module.addDeserializer(SprintUnfinishedAction.class, new StrictStringEnumDeserializer<>(SprintUnfinishedAction.class));
        module.addDeserializer(CustomFieldType.class, new StrictStringEnumDeserializer<>(CustomFieldType.class));
        module.addDeserializer(CommentReactionEmoji.class, new StrictStringEnumDeserializer<>(CommentReactionEmoji.class));
        module.addDeserializer(AddCommentReactionRequest.class, new StrictAddCommentReactionRequestDeserializer());
        module.addDeserializer(BoardFilterCriteria.class, new StrictBoardFilterCriteriaDeserializer());
        module.addDeserializer(CreateBoardFilterPresetRequest.class, new StrictCreateFilterPresetRequestDeserializer());
        module.addDeserializer(BoardBulkActionRequest.class, new StrictBoardBulkActionRequestDeserializer());
        module.setMixInAnnotation(CreateColumnRequest.class, CreateColumnRequestMixIn.class);
        module.setMixInAnnotation(PatchColumnRequest.class, PatchColumnRequestMixIn.class);
        module.addDeserializer(CreateBoardCustomFieldRequest.class, new StrictCreateBoardCustomFieldRequestDeserializer());
        module.addDeserializer(PatchBoardCustomFieldRequest.class, new StrictPatchBoardCustomFieldRequestDeserializer());
        module.addDeserializer(UpdateTaskCustomFieldValuesRequest.class, new StrictUpdateTaskCustomFieldValuesRequestDeserializer());
        module.setMixInAnnotation(CreateTaskRequest.class, CreateTaskRequestMixIn.class);
        module.setMixInAnnotation(UpdateTaskRequest.class, UpdateTaskRequestMixIn.class);
        module.setMixInAnnotation(PatchTaskScheduleRequest.class, PatchTaskScheduleRequestMixIn.class);
        module.setMixInAnnotation(CreateSprintRequest.class, CreateSprintRequestMixIn.class);
        module.setMixInAnnotation(StartSprintRequest.class, StartSprintRequestMixIn.class);
        module.setMixInAnnotation(PatchSprintRequest.class, PatchSprintRequestMixIn.class);
        BoardAutomationJacksonDeserializers.register(module);
        return module;
    }

    abstract static class CreateColumnRequestMixIn {
        @JsonCreator
        CreateColumnRequestMixIn(
                @JsonProperty("name") String name,
                @JsonProperty("statusCategory") ColumnStatusCategory statusCategory,
                @JsonProperty("wipLimit") @JsonDeserialize(using = StrictWipLimitDeserializer.class)
                Integer wipLimit) {
        }
    }

    abstract static class PatchColumnRequestMixIn {
        @JsonDeserialize(using = StrictWipLimitDeserializer.class)
        abstract void setWipLimit(Integer wipLimit);
    }

    abstract static class CreateTaskRequestMixIn {
        @JsonDeserialize(using = StrictStoryPointsDeserializer.class)
        abstract void setStoryPoints(Integer storyPoints);

        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setStartDate(Instant startDate);

        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setDueDate(Instant dueDate);
    }

    abstract static class UpdateTaskRequestMixIn {
        @JsonDeserialize(using = StrictStoryPointsDeserializer.class)
        abstract void setStoryPoints(Integer storyPoints);

        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setStartDate(Instant startDate);

        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setDueDate(Instant dueDate);
    }

    abstract static class PatchTaskScheduleRequestMixIn {
        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setStartDate(Instant startDate);

        @JsonDeserialize(using = StrictIsoInstantDeserializer.class)
        abstract void setDueDate(Instant dueDate);
    }

    abstract static class CreateSprintRequestMixIn {
        @JsonCreator
        CreateSprintRequestMixIn(
                @JsonProperty("name") String name,
                @JsonProperty("goal") String goal,
                @JsonProperty("startDate") @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
                LocalDate startDate,
                @JsonProperty("endDate") @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
                LocalDate endDate) {
        }
    }

    abstract static class StartSprintRequestMixIn {
        @JsonCreator
        StartSprintRequestMixIn(
                @JsonProperty("startDate") @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
                LocalDate startDate,
                @JsonProperty("endDate") @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
                LocalDate endDate,
                @JsonProperty("goal") String goal) {
        }
    }

    abstract static class PatchSprintRequestMixIn {
        @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
        abstract void setStartDate(LocalDate startDate);

        @JsonDeserialize(using = StrictIsoLocalDateDeserializer.class)
        abstract void setEndDate(LocalDate endDate);
    }

    static final class StrictIsoInstantDeserializer extends StdDeserializer<Instant> {

        private static final DateTimeFormatter STRICT_OFFSET_DATE_TIME =
                DateTimeFormatter.ISO_OFFSET_DATE_TIME.withResolverStyle(ResolverStyle.STRICT);

        StrictIsoInstantDeserializer() {
            super(Instant.class);
        }

        @Override
        public Instant deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token != JsonToken.VALUE_STRING) {
                return (Instant) context.handleUnexpectedToken(Instant.class, parser);
            }
            String text = parser.getText();
            try {
                return OffsetDateTime.parse(text, STRICT_OFFSET_DATE_TIME).toInstant();
            } catch (DateTimeParseException invalid) {
                return (Instant) context.handleWeirdStringValue(
                        Instant.class, text, "Expected ISO-8601 timestamp with timezone offset");
            }
        }
    }

    static final class StrictWipLimitDeserializer extends StdDeserializer<Integer> {

        private static final String INVALID_WIP_LIMIT_MESSAGE =
                "wipLimit must be an integer between 1 and 500, or null.";

        StrictWipLimitDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token == JsonToken.VALUE_NUMBER_INT) {
                try {
                    return parser.getIntValue();
                } catch (InputCoercionException overflow) {
                    throw BoardApiException.badRequest("INVALID_WIP_LIMIT", INVALID_WIP_LIMIT_MESSAGE);
                }
            }
            throw BoardApiException.badRequest("INVALID_WIP_LIMIT", INVALID_WIP_LIMIT_MESSAGE);
        }
    }

    static final class StrictIsoLocalDateDeserializer extends StdDeserializer<LocalDate> {

        StrictIsoLocalDateDeserializer() {
            super(LocalDate.class);
        }

        @Override
        public LocalDate deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token != JsonToken.VALUE_STRING) {
                return (LocalDate) context.handleUnexpectedToken(LocalDate.class, parser);
            }
            String text = parser.getText();
            try {
                return LocalDate.parse(text);
            } catch (DateTimeParseException invalid) {
                return (LocalDate) context.handleWeirdStringValue(
                        LocalDate.class, text, "Expected ISO-8601 date string (YYYY-MM-DD)");
            }
        }
    }

    static final class StrictStoryPointsDeserializer extends StdDeserializer<Integer> {

        private static final String INVALID_STORY_POINTS_MESSAGE =
                "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.";

        StrictStoryPointsDeserializer() {
            super(Integer.class);
        }

        @Override
        public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            JsonToken token = parser.currentToken();
            if (token == JsonToken.VALUE_NULL) {
                return null;
            }
            if (token == JsonToken.VALUE_NUMBER_INT) {
                try {
                    return parser.getIntValue();
                } catch (InputCoercionException overflow) {
                    throw BoardApiException.badRequest("INVALID_STORY_POINTS", INVALID_STORY_POINTS_MESSAGE);
                }
            }
            throw BoardApiException.badRequest("INVALID_STORY_POINTS", INVALID_STORY_POINTS_MESSAGE);
        }
    }

    static final class StrictStringEnumDeserializer<E extends Enum<E>> extends StdDeserializer<E> {

        private final Class<E> enumType;

        StrictStringEnumDeserializer(Class<E> enumType) {
            super(enumType);
            this.enumType = enumType;
        }

        @Override
        @SuppressWarnings("unchecked")
        public E deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (E) context.handleUnexpectedToken(enumType, parser);
            }
            String text = parser.getText();
            try {
                return Enum.valueOf(enumType, text);
            } catch (IllegalArgumentException invalid) {
                return (E) context.handleWeirdStringValue(enumType, text, "Invalid value for " + enumType.getSimpleName());
            }
        }
    }

    static final class StrictBoardFilterCriteriaDeserializer extends StdDeserializer<BoardFilterCriteria> {

        StrictBoardFilterCriteriaDeserializer() {
            super(BoardFilterCriteria.class);
        }

        @Override
        public BoardFilterCriteria deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (parser.currentToken() == JsonToken.VALUE_NULL) {
                return null;
            }
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA", "criteria must be a JSON object.");
            }
            String text = null;
            String assigneeId = null;
            TaskPriority priority = null;
            List<UUID> labelIds = List.of();
            FilterDueOption due = null;
            TaskIssueType issueType = null;
            Boolean blockedOnly = null;

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (field) {
                    case "text" -> text = readNullableStrictString(parser, valueToken, "INVALID_FILTER_CRITERIA",
                            "criteria.text must be a string.");
                    case "assigneeId" -> assigneeId = readNullableStrictString(parser, valueToken,
                            "INVALID_FILTER_CRITERIA", "criteria.assigneeId must be a string.");
                    case "priority" -> priority = readNullableStrictEnum(parser, valueToken, TaskPriority.class,
                            "INVALID_FILTER_CRITERIA", "criteria.priority is invalid.");
                    case "labelIds" -> labelIds = readNullableUuidList(parser, valueToken,
                            "INVALID_FILTER_CRITERIA", "criteria.labelIds must be an array of valid UUIDs.");
                    case "due" -> due = readNullableStrictEnum(parser, valueToken, FilterDueOption.class,
                            "INVALID_FILTER_CRITERIA", "criteria.due is invalid.");
                    case "issueType" -> issueType = readNullableStrictEnum(parser, valueToken, TaskIssueType.class,
                            "INVALID_FILTER_CRITERIA", "criteria.issueType is invalid.");
                    case "blockedOnly" -> blockedOnly = readNullableStrictBoolean(valueToken,
                            "INVALID_FILTER_CRITERIA", "criteria.blockedOnly must be a boolean.");
                    default -> throw BoardApiException.badRequest(
                            "INVALID_FILTER_CRITERIA", "criteria contains an unsupported field.");
                }
            }
            return new BoardFilterCriteria(text, assigneeId, priority, labelIds, due, issueType, blockedOnly);
        }
    }

    static final class StrictCreateFilterPresetRequestDeserializer
            extends StdDeserializer<CreateBoardFilterPresetRequest> {

        StrictCreateFilterPresetRequestDeserializer() {
            super(CreateBoardFilterPresetRequest.class);
        }

        @Override
        public CreateBoardFilterPresetRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            String name = null;
            FilterPresetScope scope = null;
            BoardFilterCriteria criteria = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (field) {
                    case "name" -> name = readNullableStrictString(parser, valueToken, "INVALID_REQUEST",
                            "name must be a string.");
                    case "scope" -> scope = readNullableStrictEnum(parser, valueToken, FilterPresetScope.class,
                            "INVALID_FILTER_SCOPE", "scope must be USER or BOARD.");
                    case "criteria" -> criteria = valueToken == JsonToken.VALUE_NULL
                            ? null
                            : context.readValue(parser, BoardFilterCriteria.class);
                    default -> throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            return new CreateBoardFilterPresetRequest(name, scope, criteria);
        }
    }

    static final class StrictBoardBulkActionRequestDeserializer extends StdDeserializer<BoardBulkActionRequest> {

        StrictBoardBulkActionRequestDeserializer() {
            super(BoardBulkActionRequest.class);
        }

        @Override
        public BoardBulkActionRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            BoardBulkActionType action = null;
            List<UUID> taskIds = null;
            UUID destinationColumnId = null;
            UUID assigneeId = null;
            List<UUID> assigneeIds = null;
            TaskPriority priority = null;
            Boolean archived = null;

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (field) {
                    case "action" -> action = readNullableStrictEnum(parser, valueToken, BoardBulkActionType.class,
                            "INVALID_BULK_ACTION", "action must be MOVE, ASSIGN, PRIORITY, or ARCHIVE.");
                    case "taskIds" -> taskIds = valueToken == JsonToken.VALUE_NULL
                            ? null
                            : readUuidArrayStrict(parser, valueToken, "INVALID_TASK_IDS",
                                    "taskIds must be an array of valid UUIDs.");
                    case "destinationColumnId" -> destinationColumnId = readNullableUuid(parser, valueToken,
                            "INVALID_REQUEST", "destinationColumnId must be a valid UUID.");
                    case "assigneeId" -> assigneeId = readNullableUuid(parser, valueToken,
                            "INVALID_ASSIGNEE", "assigneeId must be a valid UUID or null.");
                    case "assigneeIds" -> assigneeIds = valueToken == JsonToken.VALUE_NULL
                            ? null
                            : readUuidArrayStrict(parser, valueToken, "INVALID_ASSIGNEE",
                                    "assigneeIds must be an array of valid UUIDs.");
                    case "priority" -> priority = readNullableStrictEnum(parser, valueToken, TaskPriority.class,
                            "INVALID_PRIORITY", "priority must be LOW, MEDIUM, HIGH, or URGENT.");
                    case "archived" -> archived = readNullableStrictBoolean(valueToken,
                            "INVALID_REQUEST", "archived must be a boolean.");
                    default -> throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            return new BoardBulkActionRequest(
                    action, taskIds, destinationColumnId, assigneeId, priority, archived, assigneeIds);
        }
    }

    static final class StrictCreateBoardCustomFieldRequestDeserializer
            extends StdDeserializer<CreateBoardCustomFieldRequest> {

        StrictCreateBoardCustomFieldRequestDeserializer() {
            super(CreateBoardCustomFieldRequest.class);
        }

        @Override
        public CreateBoardCustomFieldRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            String name = null;
            CustomFieldType fieldType = null;
            List<String> options = null;
            Boolean required = null;

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (field) {
                    case "name" -> name = readNullableStrictString(parser, valueToken,
                            "CUSTOM_FIELD_NAME_REQUIRED", "name must be a string.");
                    case "fieldType" -> fieldType = readNullableStrictEnum(parser, valueToken,
                            CustomFieldType.class, "INVALID_CUSTOM_FIELD_TYPE",
                            "fieldType must be TEXT, NUMBER, SELECT, or DATE.");
                    case "options" -> options = readNullableStrictStringList(parser, valueToken,
                            "INVALID_CUSTOM_FIELD_OPTIONS", "options must be an array of strings.");
                    case "required" -> required = readNullableStrictBoolean(valueToken,
                            "INVALID_REQUEST", "required must be a boolean.");
                    default -> throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            return new CreateBoardCustomFieldRequest(name, fieldType, options, required);
        }
    }

    static final class StrictPatchBoardCustomFieldRequestDeserializer
            extends StdDeserializer<PatchBoardCustomFieldRequest> {

        StrictPatchBoardCustomFieldRequestDeserializer() {
            super(PatchBoardCustomFieldRequest.class);
        }

        @Override
        public PatchBoardCustomFieldRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            String name = null;
            CustomFieldType fieldType = null;
            List<String> options = null;
            Boolean required = null;
            Integer position = null;
            Set<String> suppliedFields = new LinkedHashSet<>();

            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (field) {
                    case "name" -> {
                        suppliedFields.add("name");
                        name = readNullableStrictString(parser, valueToken,
                                "CUSTOM_FIELD_NAME_REQUIRED", "name must be a string.");
                    }
                    case "fieldType" -> {
                        suppliedFields.add("fieldType");
                        fieldType = readNullableStrictEnum(parser, valueToken, CustomFieldType.class,
                                "INVALID_CUSTOM_FIELD_TYPE",
                                "fieldType must be TEXT, NUMBER, SELECT, or DATE.");
                    }
                    case "options" -> {
                        suppliedFields.add("options");
                        options = readNullableStrictStringList(parser, valueToken,
                                "INVALID_CUSTOM_FIELD_OPTIONS", "options must be an array of strings.");
                    }
                    case "required" -> {
                        suppliedFields.add("required");
                        required = readNullableStrictBoolean(valueToken,
                                "INVALID_REQUEST", "required must be a boolean.");
                    }
                    case "position" -> {
                        suppliedFields.add("position");
                        position = readNullableStrictInt(parser, valueToken,
                                "INVALID_POSITION", "position must be an integer.");
                    }
                    default -> throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            return new PatchBoardCustomFieldRequest(name, fieldType, options, required, position, suppliedFields);
        }
    }

    static final class StrictUpdateTaskCustomFieldValuesRequestDeserializer
            extends StdDeserializer<UpdateTaskCustomFieldValuesRequest> {

        private static final int MAX_ENTRIES = 50;
        private static final int MAX_NUMBER_TEXT_LENGTH = 64;

        StrictUpdateTaskCustomFieldValuesRequestDeserializer() {
            super(UpdateTaskCustomFieldValuesRequest.class);
        }

        @Override
        public UpdateTaskCustomFieldValuesRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            List<TaskCustomFieldValueInput> values = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if ("values".equals(field)) {
                    values = readValueEntries(parser, valueToken);
                } else {
                    throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            if (values == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "values array is required.");
            }
            return new UpdateTaskCustomFieldValuesRequest(values);
        }

        private static List<TaskCustomFieldValueInput> readValueEntries(JsonParser parser, JsonToken token)
                throws IOException {
            if (token != JsonToken.START_ARRAY) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "values must be a JSON array.");
            }
            List<TaskCustomFieldValueInput> entries = new ArrayList<>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (entries.size() >= MAX_ENTRIES) {
                    throw BoardApiException.badRequest("INVALID_REQUEST",
                            "Too many custom field values in a single request.");
                }
                entries.add(readSingleEntry(parser));
            }
            return List.copyOf(entries);
        }

        private static TaskCustomFieldValueInput readSingleEntry(JsonParser parser) throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST",
                        "Each custom field entry must be a JSON object.");
            }
            UUID fieldId = null;
            boolean hasValue = false;
            TaskCustomFieldValueInput parsedValue = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String prop = parser.currentName();
                JsonToken propToken = parser.nextToken();
                switch (prop) {
                    case "fieldId" -> fieldId = readNullableUuid(parser, propToken,
                            "INVALID_CUSTOM_FIELD", "fieldId must be a valid UUID.");
                    case "value" -> {
                        hasValue = true;
                        parsedValue = parseTypedValue(parser, propToken);
                    }
                    default -> throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            if (fieldId == null) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD", "fieldId is required.");
            }
            if (!hasValue || parsedValue == null) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_VALUE", "value is required.");
            }
            return new TaskCustomFieldValueInput(
                    fieldId, parsedValue.valueKind(), parsedValue.stringValue(), parsedValue.numberValue());
        }

        private static TaskCustomFieldValueInput parseTypedValue(JsonParser parser, JsonToken token)
                throws IOException {
            return switch (token) {
                case VALUE_NULL -> TaskCustomFieldValueInput.ofNull(null);
                case VALUE_STRING -> TaskCustomFieldValueInput.ofString(null, parser.getText());
                case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> {
                    String rawNumber = parser.getText();
                    if (rawNumber == null || rawNumber.length() > MAX_NUMBER_TEXT_LENGTH) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE",
                                "Number custom field value is out of range.");
                    }
                    BigDecimal number;
                    try {
                        number = new BigDecimal(rawNumber);
                    } catch (NumberFormatException invalid) {
                        throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_VALUE",
                                "Number custom field value must be a finite JSON number.");
                    }
                    if (number.scale() < -32 || number.scale() > 32 || number.precision() > 32) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE",
                                "Number custom field value is out of range.");
                    }
                    yield TaskCustomFieldValueInput.ofNumber(null, number);
                }
                default -> throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_VALUE",
                        "Custom field value has an unsupported JSON type.");
            };
        }
    }

    private static List<String> readNullableStrictStringList(
            JsonParser parser, JsonToken token, String errorCode, String message) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_ARRAY) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        List<String> values = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw BoardApiException.badRequest(errorCode, message);
            }
            values.add(parser.getText());
        }
        return values;
    }

    static final class StrictAddCommentReactionRequestDeserializer
            extends StdDeserializer<AddCommentReactionRequest> {

        private static final String INVALID_EMOJI_MESSAGE =
                "emoji must be one of THUMBS_UP, HEART, LAUGH, HOORAY, ROCKET, EYES.";

        StrictAddCommentReactionRequestDeserializer() {
            super(AddCommentReactionRequest.class);
        }

        @Override
        public AddCommentReactionRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
            }
            CommentReactionEmoji emoji = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if ("emoji".equals(field)) {
                    emoji = readNullableStrictEnum(parser, valueToken, CommentReactionEmoji.class,
                            "INVALID_REACTION_EMOJI", INVALID_EMOJI_MESSAGE);
                } else {
                    throw BoardApiException.badRequest(
                            "UNKNOWN_FIELDS", "The request contains unsupported fields.");
                }
            }
            if (emoji == null) {
                throw BoardApiException.badRequest("INVALID_REACTION_EMOJI", INVALID_EMOJI_MESSAGE);
            }
            return new AddCommentReactionRequest(emoji);
        }
    }

    private static Integer readNullableStrictInt(
            JsonParser parser, JsonToken token, String errorCode, String message) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_NUMBER_INT) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        try {
            return parser.getIntValue();
        } catch (InputCoercionException overflow) {
            throw BoardApiException.badRequest(errorCode, message);
        }
    }

    private static String readNullableStrictString(
            JsonParser parser, JsonToken token, String errorCode, String message) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        return parser.getText();
    }

    private static Boolean readNullableStrictBoolean(JsonToken token, String errorCode, String message) {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        throw BoardApiException.badRequest(errorCode, message);
    }

    private static <E extends Enum<E>> E readNullableStrictEnum(
            JsonParser parser, JsonToken token, Class<E> enumType, String errorCode, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        try {
            return Enum.valueOf(enumType, parser.getText());
        } catch (IllegalArgumentException invalid) {
            throw BoardApiException.badRequest(errorCode, message);
        }
    }

    private static UUID readNullableUuid(JsonParser parser, JsonToken token, String errorCode, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        return parseStrictUuid(parser.getText(), errorCode, message);
    }

    private static List<UUID> readNullableUuidList(
            JsonParser parser, JsonToken token, String errorCode, String message) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return List.of();
        }
        return readUuidArrayStrict(parser, token, errorCode, message);
    }

    private static List<UUID> readUuidArrayStrict(
            JsonParser parser, JsonToken token, String errorCode, String message) throws IOException {
        if (token != JsonToken.START_ARRAY) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        List<UUID> values = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw BoardApiException.badRequest(errorCode, message);
            }
            values.add(parseStrictUuid(parser.getText(), errorCode, message));
        }
        return values;
    }

    static UUID parseStrictUuid(String raw, String errorCode, String message) {
        if (raw == null || raw.length() != 36) {
            throw BoardApiException.badRequest(errorCode, message);
        }
        try {
            UUID parsed = UUID.fromString(raw);
            if (!parsed.toString().equalsIgnoreCase(raw)) {
                throw BoardApiException.badRequest(errorCode, message);
            }
            return parsed;
        } catch (IllegalArgumentException invalid) {
            throw BoardApiException.badRequest(errorCode, message);
        }
    }
}
