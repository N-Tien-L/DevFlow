package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.exc.InputCoercionException;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.devflow.board.api.AutomationActionConfig;
import io.devflow.board.api.AutomationActionType;
import io.devflow.board.api.AutomationExecutionStatus;
import io.devflow.board.api.AutomationTriggerConfig;
import io.devflow.board.api.AutomationTriggerType;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.CreateAutomationRuleRequest;
import io.devflow.board.api.CreateRecurringTaskRequest;
import io.devflow.board.api.CreateTaskFromTemplateRequest;
import io.devflow.board.api.CreateTaskTemplateRequest;
import io.devflow.board.api.RecurringCadence;
import io.devflow.board.api.TaskIssueType;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.internal.dto.PatchAutomationRuleRequest;
import io.devflow.board.internal.dto.PatchRecurringTaskRequest;
import io.devflow.board.internal.dto.PatchTaskTemplateRequest;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Strict Jackson deserializers for T-075 board automation rules, task templates, and recurring
 * task schedules. Rejects float/string/boolean coercions, numeric enum ordinals, malformed UUIDs,
 * and unknown JSON properties while keeping {@code :board-api} completely Jackson-free.
 */
final class BoardAutomationJacksonDeserializers {

    private BoardAutomationJacksonDeserializers() {
    }

    static void register(SimpleModule module) {
        module.addDeserializer(AutomationTriggerType.class,
                new BoardJacksonConfiguration.StrictStringEnumDeserializer<>(AutomationTriggerType.class));
        module.addDeserializer(AutomationActionType.class,
                new BoardJacksonConfiguration.StrictStringEnumDeserializer<>(AutomationActionType.class));
        module.addDeserializer(AutomationExecutionStatus.class,
                new BoardJacksonConfiguration.StrictStringEnumDeserializer<>(AutomationExecutionStatus.class));
        module.addDeserializer(RecurringCadence.class,
                new BoardJacksonConfiguration.StrictStringEnumDeserializer<>(RecurringCadence.class));
        module.addDeserializer(AutomationTriggerConfig.class, new StrictTriggerConfigDeserializer());
        module.addDeserializer(AutomationActionConfig.class, new StrictActionConfigDeserializer());
        module.addDeserializer(CreateAutomationRuleRequest.class, new StrictCreateRuleDeserializer());
        module.addDeserializer(PatchAutomationRuleRequest.class, new StrictPatchRuleDeserializer());
        module.addDeserializer(CreateTaskTemplateRequest.class, new StrictCreateTemplateDeserializer());
        module.addDeserializer(PatchTaskTemplateRequest.class, new StrictPatchTemplateDeserializer());
        module.addDeserializer(CreateTaskFromTemplateRequest.class, new StrictCreateTaskFromTemplateDeserializer());
        module.addDeserializer(CreateRecurringTaskRequest.class, new StrictCreateRecurringDeserializer());
        module.addDeserializer(PatchRecurringTaskRequest.class, new StrictPatchRecurringDeserializer());
    }

    static final class StrictTriggerConfigDeserializer extends StdDeserializer<AutomationTriggerConfig> {

        StrictTriggerConfigDeserializer() {
            super(AutomationTriggerConfig.class);
        }

        @Override
        public AutomationTriggerConfig deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() == JsonToken.VALUE_NULL) {
                return null;
            }
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG", "triggerConfig must be a JSON object.");
            }
            UUID columnId = null;
            ColumnStatusCategory statusCategory = null;
            TaskPriority priority = null;
            UUID assigneeId = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "columnId" -> columnId = readNullableUuid(parser, token, "INVALID_TRIGGER_CONFIG",
                            "triggerConfig.columnId must be a valid UUID.");
                    case "statusCategory" -> statusCategory = readNullableEnum(parser, token,
                            ColumnStatusCategory.class, "INVALID_TRIGGER_CONFIG",
                            "triggerConfig.statusCategory is invalid.");
                    case "priority" -> priority = readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_TRIGGER_CONFIG", "triggerConfig.priority is invalid.");
                    case "assigneeId" -> assigneeId = readNullableUuid(parser, token, "INVALID_TRIGGER_CONFIG",
                            "triggerConfig.assigneeId must be a valid UUID or null.");
                    default -> throw BoardApiException.badRequest(
                            "INVALID_TRIGGER_CONFIG", "triggerConfig contains an unsupported field.");
                }
            }
            return new AutomationTriggerConfig(columnId, statusCategory, priority, assigneeId);
        }
    }

    static final class StrictActionConfigDeserializer extends StdDeserializer<AutomationActionConfig> {

        StrictActionConfigDeserializer() {
            super(AutomationActionConfig.class);
        }

        @Override
        public AutomationActionConfig deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            if (parser.currentToken() == JsonToken.VALUE_NULL) {
                return null;
            }
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                throw BoardApiException.badRequest("INVALID_ACTION_CONFIG", "actionConfig must be a JSON object.");
            }
            UUID columnId = null;
            TaskPriority priority = null;
            UUID assigneeId = null;
            UUID labelId = null;
            String content = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "columnId" -> columnId = readNullableUuid(parser, token, "INVALID_ACTION_CONFIG",
                            "actionConfig.columnId must be a valid UUID.");
                    case "priority" -> priority = readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_ACTION_CONFIG", "actionConfig.priority is invalid.");
                    case "assigneeId" -> assigneeId = readNullableUuid(parser, token, "INVALID_ACTION_CONFIG",
                            "actionConfig.assigneeId must be a valid UUID.");
                    case "labelId" -> labelId = readNullableUuid(parser, token, "INVALID_ACTION_CONFIG",
                            "actionConfig.labelId must be a valid UUID.");
                    case "content" -> content = readNullableString(parser, token, "INVALID_ACTION_CONFIG",
                            "actionConfig.content must be a string.");
                    default -> throw BoardApiException.badRequest(
                            "INVALID_ACTION_CONFIG", "actionConfig contains an unsupported field.");
                }
            }
            return new AutomationActionConfig(columnId, priority, assigneeId, labelId, content);
        }
    }

    static final class StrictCreateRuleDeserializer extends StdDeserializer<CreateAutomationRuleRequest> {

        StrictCreateRuleDeserializer() {
            super(CreateAutomationRuleRequest.class);
        }

        @Override
        public CreateAutomationRuleRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            String name = null;
            Boolean enabled = null;
            AutomationTriggerType triggerType = null;
            AutomationTriggerConfig triggerConfig = null;
            AutomationActionType actionType = null;
            AutomationActionConfig actionConfig = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "name" -> name = readNullableString(parser, token, "INVALID_REQUEST", "name must be a string.");
                    case "enabled" -> enabled = readNullableBoolean(token, "INVALID_REQUEST", "enabled must be a boolean.");
                    case "triggerType" -> triggerType = readNullableEnum(parser, token, AutomationTriggerType.class,
                            "INVALID_TRIGGER_TYPE", "triggerType is invalid.");
                    case "triggerConfig" -> triggerConfig = token == JsonToken.VALUE_NULL
                            ? null
                            : context.readValue(parser, AutomationTriggerConfig.class);
                    case "actionType" -> actionType = readNullableEnum(parser, token, AutomationActionType.class,
                            "INVALID_ACTION_TYPE", "actionType is invalid.");
                    case "actionConfig" -> actionConfig = token == JsonToken.VALUE_NULL
                            ? null
                            : context.readValue(parser, AutomationActionConfig.class);
                    default -> throw unknownFields();
                }
            }
            return new CreateAutomationRuleRequest(name, enabled, triggerType, triggerConfig, actionType, actionConfig);
        }
    }

    static final class StrictPatchRuleDeserializer extends StdDeserializer<PatchAutomationRuleRequest> {

        StrictPatchRuleDeserializer() {
            super(PatchAutomationRuleRequest.class);
        }

        @Override
        public PatchAutomationRuleRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            PatchAutomationRuleRequest patch = new PatchAutomationRuleRequest();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "name" -> patch.setName(readNullableString(parser, token, "INVALID_REQUEST",
                            "name must be a string."));
                    case "enabled" -> patch.setEnabled(readNullableBoolean(token, "INVALID_REQUEST",
                            "enabled must be a boolean."));
                    case "triggerType" -> patch.setTriggerType(readNullableEnum(parser, token,
                            AutomationTriggerType.class, "INVALID_TRIGGER_TYPE", "triggerType is invalid."));
                    case "triggerConfig" -> patch.setTriggerConfig(token == JsonToken.VALUE_NULL
                            ? null
                            : context.readValue(parser, AutomationTriggerConfig.class));
                    case "actionType" -> patch.setActionType(readNullableEnum(parser, token,
                            AutomationActionType.class, "INVALID_ACTION_TYPE", "actionType is invalid."));
                    case "actionConfig" -> patch.setActionConfig(token == JsonToken.VALUE_NULL
                            ? null
                            : context.readValue(parser, AutomationActionConfig.class));
                    default -> throw unknownFields();
                }
            }
            return patch;
        }
    }

    static final class StrictCreateTemplateDeserializer extends StdDeserializer<CreateTaskTemplateRequest> {

        StrictCreateTemplateDeserializer() {
            super(CreateTaskTemplateRequest.class);
        }

        @Override
        public CreateTaskTemplateRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            String name = null;
            String descriptionTemplate = null;
            TaskIssueType defaultIssueType = null;
            TaskPriority defaultPriority = null;
            Integer defaultStoryPoints = null;
            List<String> checklistItems = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "name" -> name = readNullableString(parser, token, "INVALID_REQUEST", "name must be a string.");
                    case "descriptionTemplate" -> descriptionTemplate = readNullableString(parser, token,
                            "INVALID_REQUEST", "descriptionTemplate must be a string.");
                    case "defaultIssueType" -> defaultIssueType = readNullableEnum(parser, token, TaskIssueType.class,
                            "INVALID_ISSUE_TYPE", "defaultIssueType is invalid.");
                    case "defaultPriority" -> defaultPriority = readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_PRIORITY", "defaultPriority is invalid.");
                    case "defaultStoryPoints" -> defaultStoryPoints = readNullableStrictInt(parser, token,
                            "INVALID_STORY_POINTS",
                            "defaultStoryPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
                    case "checklistItems" -> checklistItems = readNullableStringList(parser, token,
                            "TEMPLATE_CHECKLIST_ITEM_INVALID", "checklistItems must be an array of strings.");
                    default -> throw unknownFields();
                }
            }
            return new CreateTaskTemplateRequest(
                    name, descriptionTemplate, defaultIssueType, defaultPriority, defaultStoryPoints, checklistItems);
        }
    }

    static final class StrictPatchTemplateDeserializer extends StdDeserializer<PatchTaskTemplateRequest> {

        StrictPatchTemplateDeserializer() {
            super(PatchTaskTemplateRequest.class);
        }

        @Override
        public PatchTaskTemplateRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            PatchTaskTemplateRequest patch = new PatchTaskTemplateRequest();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "name" -> patch.setName(readNullableString(parser, token, "INVALID_REQUEST",
                            "name must be a string."));
                    case "descriptionTemplate" -> patch.setDescriptionTemplate(readNullableString(parser, token,
                            "INVALID_REQUEST", "descriptionTemplate must be a string."));
                    case "defaultIssueType" -> patch.setDefaultIssueType(readNullableEnum(parser, token,
                            TaskIssueType.class, "INVALID_ISSUE_TYPE", "defaultIssueType is invalid."));
                    case "defaultPriority" -> patch.setDefaultPriority(readNullableEnum(parser, token,
                            TaskPriority.class, "INVALID_PRIORITY", "defaultPriority is invalid."));
                    case "defaultStoryPoints" -> patch.setDefaultStoryPoints(readNullableStrictInt(parser, token,
                            "INVALID_STORY_POINTS",
                            "defaultStoryPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null."));
                    case "checklistItems" -> patch.setChecklistItems(readNullableStringList(parser, token,
                            "TEMPLATE_CHECKLIST_ITEM_INVALID", "checklistItems must be an array of strings."));
                    default -> throw unknownFields();
                }
            }
            return patch;
        }
    }

    static final class StrictCreateTaskFromTemplateDeserializer
            extends StdDeserializer<CreateTaskFromTemplateRequest> {

        StrictCreateTaskFromTemplateDeserializer() {
            super(CreateTaskFromTemplateRequest.class);
        }

        @Override
        public CreateTaskFromTemplateRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            CreateTaskFromTemplateRequest request = new CreateTaskFromTemplateRequest();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "templateId" -> request.setTemplateId(readNullableUuid(parser, token,
                            "INVALID_TEMPLATE", "templateId must be a valid UUID."));
                    case "title" -> request.setTitle(readNullableString(parser, token,
                            "INVALID_REQUEST", "title must be a string."));
                    case "description" -> request.setDescription(readNullableString(parser, token,
                            "INVALID_REQUEST", "description must be a string."));
                    case "priority" -> request.setPriority(readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_PRIORITY", "priority is invalid."));
                    case "assigneeId" -> request.setAssigneeId(readNullableUuid(parser, token,
                            "INVALID_ASSIGNEE", "assigneeId must be a valid UUID or null."));
                    case "dueDate" -> request.setDueDate(readNullableInstant(parser, token,
                            "INVALID_DUE_DATE", "dueDate must be a valid ISO-8601 timestamp."));
                    case "issueType" -> request.setIssueType(readNullableEnum(parser, token, TaskIssueType.class,
                            "INVALID_ISSUE_TYPE", "issueType is invalid."));
                    case "storyPoints" -> request.setStoryPoints(readNullableStrictInt(parser, token,
                            "INVALID_STORY_POINTS",
                            "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null."));
                    default -> throw unknownFields();
                }
            }
            return request;
        }
    }

    static final class StrictCreateRecurringDeserializer extends StdDeserializer<CreateRecurringTaskRequest> {

        StrictCreateRecurringDeserializer() {
            super(CreateRecurringTaskRequest.class);
        }

        @Override
        public CreateRecurringTaskRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            UUID columnId = null;
            UUID templateId = null;
            String title = null;
            String description = null;
            TaskPriority priority = null;
            TaskIssueType issueType = null;
            Integer storyPoints = null;
            UUID assigneeId = null;
            RecurringCadence cadence = null;
            Integer intervalValue = null;
            Integer dayOfWeek = null;
            Integer dayOfMonth = null;
            Instant nextRunAt = null;
            Boolean enabled = null;
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "columnId" -> columnId = readNullableUuid(parser, token,
                            "INVALID_COLUMN", "columnId must be a valid UUID.");
                    case "templateId" -> templateId = readNullableUuid(parser, token,
                            "INVALID_TEMPLATE", "templateId must be a valid UUID or null.");
                    case "title" -> title = readNullableString(parser, token,
                            "INVALID_REQUEST", "title must be a string.");
                    case "description" -> description = readNullableString(parser, token,
                            "INVALID_REQUEST", "description must be a string.");
                    case "priority" -> priority = readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_PRIORITY", "priority is invalid.");
                    case "issueType" -> issueType = readNullableEnum(parser, token, TaskIssueType.class,
                            "INVALID_ISSUE_TYPE", "issueType is invalid.");
                    case "storyPoints" -> storyPoints = readNullableStrictInt(parser, token,
                            "INVALID_STORY_POINTS",
                            "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.");
                    case "assigneeId" -> assigneeId = readNullableUuid(parser, token,
                            "INVALID_ASSIGNEE", "assigneeId must be a valid UUID or null.");
                    case "cadence" -> cadence = readNullableEnum(parser, token, RecurringCadence.class,
                            "INVALID_RECURRENCE_CONFIG", "cadence must be DAILY, WEEKLY, or MONTHLY.");
                    case "intervalValue" -> intervalValue = readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "intervalValue must be an integer.");
                    case "dayOfWeek" -> dayOfWeek = readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "dayOfWeek must be an integer between 1 and 7.");
                    case "dayOfMonth" -> dayOfMonth = readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "dayOfMonth must be an integer between 1 and 28.");
                    case "nextRunAt" -> nextRunAt = readNullableInstant(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "nextRunAt must be a valid ISO-8601 timestamp.");
                    case "enabled" -> enabled = readNullableBoolean(token,
                            "INVALID_REQUEST", "enabled must be a boolean.");
                    default -> throw unknownFields();
                }
            }
            return new CreateRecurringTaskRequest(
                    columnId, templateId, title, description, priority, issueType, storyPoints, assigneeId,
                    cadence, intervalValue, dayOfWeek, dayOfMonth, nextRunAt, enabled);
        }
    }

    static final class StrictPatchRecurringDeserializer extends StdDeserializer<PatchRecurringTaskRequest> {

        StrictPatchRecurringDeserializer() {
            super(PatchRecurringTaskRequest.class);
        }

        @Override
        public PatchRecurringTaskRequest deserialize(JsonParser parser, DeserializationContext context)
                throws IOException {
            requireObject(parser);
            PatchRecurringTaskRequest patch = new PatchRecurringTaskRequest();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (field) {
                    case "columnId" -> patch.setColumnId(readNullableUuid(parser, token,
                            "INVALID_COLUMN", "columnId must be a valid UUID."));
                    case "templateId" -> patch.setTemplateId(readNullableUuid(parser, token,
                            "INVALID_TEMPLATE", "templateId must be a valid UUID or null."));
                    case "title" -> patch.setTitle(readNullableString(parser, token,
                            "INVALID_REQUEST", "title must be a string."));
                    case "description" -> patch.setDescription(readNullableString(parser, token,
                            "INVALID_REQUEST", "description must be a string."));
                    case "priority" -> patch.setPriority(readNullableEnum(parser, token, TaskPriority.class,
                            "INVALID_PRIORITY", "priority is invalid."));
                    case "issueType" -> patch.setIssueType(readNullableEnum(parser, token, TaskIssueType.class,
                            "INVALID_ISSUE_TYPE", "issueType is invalid."));
                    case "storyPoints" -> patch.setStoryPoints(readNullableStrictInt(parser, token,
                            "INVALID_STORY_POINTS",
                            "storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null."));
                    case "assigneeId" -> patch.setAssigneeId(readNullableUuid(parser, token,
                            "INVALID_ASSIGNEE", "assigneeId must be a valid UUID or null."));
                    case "cadence" -> patch.setCadence(readNullableEnum(parser, token, RecurringCadence.class,
                            "INVALID_RECURRENCE_CONFIG", "cadence must be DAILY, WEEKLY, or MONTHLY."));
                    case "intervalValue" -> patch.setIntervalValue(readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "intervalValue must be an integer."));
                    case "dayOfWeek" -> patch.setDayOfWeek(readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "dayOfWeek must be an integer between 1 and 7."));
                    case "dayOfMonth" -> patch.setDayOfMonth(readNullableStrictInt(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "dayOfMonth must be an integer between 1 and 28."));
                    case "nextRunAt" -> patch.setNextRunAt(readNullableInstant(parser, token,
                            "INVALID_RECURRENCE_CONFIG", "nextRunAt must be a valid ISO-8601 timestamp."));
                    case "enabled" -> patch.setEnabled(readNullableBoolean(token,
                            "INVALID_REQUEST", "enabled must be a boolean."));
                    default -> throw unknownFields();
                }
            }
            return patch;
        }
    }

    private static void requireObject(JsonParser parser) {
        if (parser.currentToken() != JsonToken.START_OBJECT) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Request body must be a JSON object.");
        }
    }

    private static BoardApiException unknownFields() {
        return BoardApiException.badRequest("UNKNOWN_FIELDS", "The request contains unsupported fields.");
    }

    private static String readNullableString(JsonParser parser, JsonToken token, String code, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(code, message);
        }
        return parser.getText();
    }

    private static Boolean readNullableBoolean(JsonToken token, String code, String message) {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        throw BoardApiException.badRequest(code, message);
    }

    private static Integer readNullableStrictInt(JsonParser parser, JsonToken token, String code, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token == JsonToken.VALUE_NUMBER_INT) {
            try {
                return parser.getIntValue();
            } catch (InputCoercionException overflow) {
                throw BoardApiException.badRequest(code, message);
            }
        }
        throw BoardApiException.badRequest(code, message);
    }

    private static <E extends Enum<E>> E readNullableEnum(
            JsonParser parser, JsonToken token, Class<E> enumType, String code, String message) throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(code, message);
        }
        try {
            return Enum.valueOf(enumType, parser.getText());
        } catch (IllegalArgumentException invalid) {
            throw BoardApiException.badRequest(code, message);
        }
    }

    private static UUID readNullableUuid(JsonParser parser, JsonToken token, String code, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(code, message);
        }
        return BoardJacksonConfiguration.parseStrictUuid(parser.getText(), code, message);
    }

    private static Instant readNullableInstant(JsonParser parser, JsonToken token, String code, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.VALUE_STRING) {
            throw BoardApiException.badRequest(code, message);
        }
        try {
            return Instant.parse(parser.getText());
        } catch (DateTimeParseException invalid) {
            throw BoardApiException.badRequest(code, message);
        }
    }

    private static List<String> readNullableStringList(JsonParser parser, JsonToken token, String code, String message)
            throws IOException {
        if (token == JsonToken.VALUE_NULL) {
            return null;
        }
        if (token != JsonToken.START_ARRAY) {
            throw BoardApiException.badRequest(code, message);
        }
        List<String> items = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                throw BoardApiException.badRequest(code, message);
            }
            items.add(parser.getText());
        }
        return items;
    }
}
