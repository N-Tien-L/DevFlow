package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardCustomFieldResponse;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CreateBoardCustomFieldRequest;
import io.devflow.board.api.CustomFieldType;
import io.devflow.board.api.CustomFieldValueKind;
import io.devflow.board.api.TaskCustomFieldValueInput;
import io.devflow.board.api.TaskCustomFieldValueResponse;
import io.devflow.board.api.TaskCustomFieldsResponse;
import io.devflow.board.api.UpdateTaskCustomFieldValuesRequest;
import io.devflow.board.internal.dto.PatchBoardCustomFieldRequest;
import io.devflow.board.internal.entity.BoardCustomFieldEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.TaskCustomFieldValueEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardCustomFieldRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.TaskCustomFieldValueRepository;
import io.devflow.board.internal.repository.TaskRepository;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Use cases for board-scoped custom field definitions and strictly validated task custom field
 * values (T-076).
 *
 * <p>All mutations acquire the Board pessimistic write lock so field uniqueness, the 20-field cap,
 * and atomic value updates cannot be bypassed by concurrent requests.
 */
@Service
public class BoardCustomFieldService {

    private static final Logger log = LoggerFactory.getLogger(BoardCustomFieldService.class);

    static final int MAX_FIELDS_PER_BOARD = 20;
    static final int MAX_NAME_CODE_POINTS = 80;
    static final int MAX_SELECT_OPTIONS = 30;
    static final int MAX_OPTION_CODE_POINTS = 100;
    static final int MAX_TEXT_VALUE_CODE_POINTS = 500;
    static final int MAX_NUMBER_SCALE = 4;
    static final BigDecimal MAX_NUMBER_VALUE = new BigDecimal("999999999999.9999");
    static final BigDecimal MIN_NUMBER_VALUE = MAX_NUMBER_VALUE.negate();

    private static final Pattern STRICT_ISO_DATE = Pattern.compile("^\\d{4}-\\d{2}-\\d{2}$");
    private static final DateTimeFormatter STRICT_DATE_FORMATTER =
            DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);
    private static final Document.OutputSettings PRESERVE_NEWLINES =
            new Document.OutputSettings().prettyPrint(false);
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {};

    private final BoardCustomFieldRepository fieldRepository;
    private final TaskCustomFieldValueRepository valueRepository;
    private final BoardRepository boardRepository;
    private final TaskRepository taskRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardCustomFieldAndExportMetrics metrics;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    public BoardCustomFieldService(
            BoardCustomFieldRepository fieldRepository,
            TaskCustomFieldValueRepository valueRepository,
            BoardRepository boardRepository,
            TaskRepository taskRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher,
            BoardCustomFieldAndExportMetrics metrics,
            ObjectMapper objectMapper,
            EntityManager entityManager) {
        this.fieldRepository = fieldRepository;
        this.valueRepository = valueRepository;
        this.boardRepository = boardRepository;
        this.taskRepository = taskRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true, timeout = 5)
    public List<BoardCustomFieldResponse> listFields(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            requireAccessibleBoard(boardId, actorId);
            List<BoardCustomFieldResponse> fields = fieldRepository
                    .findAllByBoardIdOrderByPositionAscIdAsc(boardId)
                    .stream()
                    .map(this::toFieldResponse)
                    .toList();
            metrics.recordCustomField("list", "success");
            return fields;
        } catch (BoardApiException exception) {
            metrics.recordCustomField("list", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public BoardCustomFieldResponse createField(UUID boardId, CreateBoardCustomFieldRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            BoardEntity board = requireAccessibleBoard(boardId, actorId);
            requireAdminOrOwner(actorId, board.getWorkspaceId());
            board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            requireAdminOrOwner(actorId, board.getWorkspaceId());

            if (request == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "Custom field payload is required.");
            }
            if (request.fieldType() == null) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_TYPE",
                        "fieldType must be TEXT, NUMBER, SELECT, or DATE.");
            }
            String cleanName = cleanFieldName(request.name());
            List<String> cleanOptions = validateOptionsForType(request.fieldType(), request.options());
            String optionsJson = request.fieldType() == CustomFieldType.SELECT
                    ? serializeOptions(cleanOptions)
                    : null;

            List<BoardCustomFieldEntity> existing = fieldRepository.findAllByBoardIdOrderByPositionAscIdAsc(boardId);
            if (existing.size() >= MAX_FIELDS_PER_BOARD) {
                throw BoardApiException.conflict("CUSTOM_FIELD_LIMIT_REACHED",
                        "A board may define at most 20 custom fields.");
            }
            if (fieldRepository.existsByBoardIdAndNameIgnoreCase(boardId, cleanName)) {
                throw BoardApiException.conflict("CUSTOM_FIELD_NAME_TAKEN",
                        "A custom field with this name already exists on the board.");
            }

            normalizeFieldPositions(existing);
            BoardCustomFieldEntity saved = fieldRepository.saveAndFlush(new BoardCustomFieldEntity(
                    boardId,
                    cleanName,
                    toEntityType(request.fieldType()),
                    optionsJson,
                    Boolean.TRUE.equals(request.required()),
                    existing.size(),
                    actorId));

            auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("customFields"));
            realtimePublisher.publish(boardId, BoardMutationType.BOARD_UPDATED,
                    new BoardMutationData(null, null, null, null, null, null, List.of(),
                            List.of("customFields"), List.of(BoardRefreshTarget.BOARD, BoardRefreshTarget.TASK_DETAIL)),
                    actorId);
            metrics.recordCustomFieldAfterCommit("create", "success");
            log.info("Custom field created correlationId={} boardId={} fieldId={} fieldType={}",
                    BoardRequestContext.correlationId(), boardId, saved.getId(), saved.getFieldType());
            return toFieldResponse(saved, cleanOptions);
        } catch (BoardApiException exception) {
            metrics.recordCustomField("create", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public BoardCustomFieldResponse updateField(UUID boardId, UUID fieldId, PatchBoardCustomFieldRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            BoardEntity board = requireAccessibleBoard(boardId, actorId);
            requireAdminOrOwner(actorId, board.getWorkspaceId());
            board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            requireAdminOrOwner(actorId, board.getWorkspaceId());

            if (request == null || request.suppliedFields().isEmpty()) {
                throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
            }

            List<BoardCustomFieldEntity> allFields = fieldRepository.findAllByBoardIdOrderByPositionAscIdAsc(boardId);
            BoardCustomFieldEntity target = allFields.stream()
                    .filter(candidate -> candidate.getId().equals(fieldId))
                    .findFirst()
                    .orElseThrow(BoardApiException::notFound);

            CustomFieldType currentType = toApiType(target.getFieldType());
            if (request.hasFieldType()) {
                if (request.fieldType() == null) {
                    throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_TYPE",
                            "fieldType must be TEXT, NUMBER, SELECT, or DATE.");
                }
                if (request.fieldType() != currentType) {
                    throw BoardApiException.conflict("FIELD_TYPE_IMMUTABLE",
                            "Custom field type cannot be changed after creation.");
                }
            }

            boolean changed = false;
            if (request.hasName()) {
                String cleanName = cleanFieldName(request.name());
                if (fieldRepository.existsByBoardIdAndNameIgnoreCaseAndIdNot(boardId, cleanName, fieldId)) {
                    throw BoardApiException.conflict("CUSTOM_FIELD_NAME_TAKEN",
                            "A custom field with this name already exists on the board.");
                }
                if (!cleanName.equals(target.getName())) {
                    target.setName(cleanName);
                    changed = true;
                }
            }

            List<String> updatedOptions = currentType == CustomFieldType.SELECT
                    ? parseOptions(target.getOptionsJson())
                    : List.of();
            if (request.hasOptions()) {
                List<String> cleanOptions = validateOptionsForType(currentType, request.options());
                String newOptionsJson = currentType == CustomFieldType.SELECT
                        ? serializeOptions(cleanOptions)
                        : null;
                if (!Objects.equals(newOptionsJson, target.getOptionsJson())) {
                    target.setOptionsJson(newOptionsJson);
                    updatedOptions = cleanOptions;
                    changed = true;
                }
            }

            if (request.hasRequired()) {
                if (request.required() == null) {
                    throw BoardApiException.badRequest("INVALID_REQUEST", "required must be true or false.");
                }
                if (target.isRequired() != request.required()) {
                    target.setRequired(request.required());
                    changed = true;
                }
            }

            if (request.hasPosition()) {
                if (request.position() == null) {
                    throw BoardApiException.badRequest("INVALID_POSITION", "position must be an integer.");
                }
                int targetPos = request.position();
                if (targetPos < 0 || targetPos >= allFields.size()) {
                    throw BoardApiException.badRequest("INVALID_POSITION",
                            "position must be between 0 and " + (allFields.size() - 1) + ".");
                }
                List<BoardCustomFieldEntity> reordered = new ArrayList<>(allFields);
                reordered.remove(target);
                reordered.add(targetPos, target);
                for (int index = 0; index < reordered.size(); index++) {
                    if (reordered.get(index).getPosition() != index) {
                        reordered.get(index).setPosition(index);
                        changed = true;
                    }
                }
            }

            fieldRepository.flush();
            if (changed) {
                auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(),
                        List.of("customFields"));
                realtimePublisher.publish(boardId, BoardMutationType.BOARD_UPDATED,
                        new BoardMutationData(null, null, null, null, null, null, List.of(),
                                List.of("customFields"),
                                List.of(BoardRefreshTarget.BOARD, BoardRefreshTarget.TASK_DETAIL)),
                        actorId);
            }
            metrics.recordCustomFieldAfterCommit("update", "success");
            log.info("Custom field updated correlationId={} boardId={} fieldId={}",
                    BoardRequestContext.correlationId(), boardId, fieldId);
            return toFieldResponse(target, updatedOptions);
        } catch (BoardApiException exception) {
            metrics.recordCustomField("update", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public void deleteField(UUID boardId, UUID fieldId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            BoardEntity board = requireAccessibleBoard(boardId, actorId);
            requireAdminOrOwner(actorId, board.getWorkspaceId());
            board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);
            requireAdminOrOwner(actorId, board.getWorkspaceId());

            List<BoardCustomFieldEntity> allFields = fieldRepository.findAllByBoardIdOrderByPositionAscIdAsc(boardId);
            BoardCustomFieldEntity target = allFields.stream()
                    .filter(candidate -> candidate.getId().equals(fieldId))
                    .findFirst()
                    .orElseThrow(BoardApiException::notFound);

            // Explicit delete of child values guarantees H2 and PostgreSQL parity.
            valueRepository.deleteByFieldId(fieldId);
            fieldRepository.delete(target);
            List<BoardCustomFieldEntity> remaining = new ArrayList<>(allFields);
            remaining.remove(target);
            normalizeFieldPositions(remaining);
            fieldRepository.flush();

            auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("customFields"));
            realtimePublisher.publish(boardId, BoardMutationType.BOARD_UPDATED,
                    new BoardMutationData(null, null, null, null, null, null, List.of(),
                            List.of("customFields"), List.of(BoardRefreshTarget.BOARD, BoardRefreshTarget.TASK_DETAIL)),
                    actorId);
            metrics.recordCustomFieldAfterCommit("delete", "success");
            log.info("Custom field deleted correlationId={} boardId={} fieldId={}",
                    BoardRequestContext.correlationId(), boardId, fieldId);
        } catch (BoardApiException exception) {
            metrics.recordCustomField("delete", "rejected");
            throw exception;
        }
    }

    @Transactional(readOnly = true, timeout = 5)
    public TaskCustomFieldsResponse getTaskValues(UUID taskId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            TaskEntity task = requireAccessibleTask(taskId, actorId);
            UUID boardId = task.getColumn().getBoard().getId();
            TaskCustomFieldsResponse response = buildTaskCustomFieldsResponse(taskId, boardId);
            metrics.recordCustomField("get_values", "success");
            return response;
        } catch (BoardApiException exception) {
            metrics.recordCustomField("get_values", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public TaskCustomFieldsResponse putTaskValues(UUID taskId, UpdateTaskCustomFieldValuesRequest request) {
        UUID actorId = actorProvider.requireUserId();
        try {
            UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActiveBoard(board);

            TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
            if (!task.getColumn().getBoard().getId().equals(boardId)) {
                throw BoardApiException.notFound();
            }
            if (task.isArchived()) {
                throw BoardApiException.conflict("TASK_ARCHIVED",
                        "Restore the task before changing its custom fields.");
            }
            if (request == null || request.values() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "values array is required.");
            }

            List<BoardCustomFieldEntity> definitions = fieldRepository.findAllByBoardIdOrderByPositionAscIdAsc(boardId);
            Map<UUID, BoardCustomFieldEntity> fieldsById = new LinkedHashMap<>(definitions.size());
            for (BoardCustomFieldEntity definition : definitions) {
                fieldsById.put(definition.getId(), definition);
            }

            List<TaskCustomFieldValueEntity> existingRows = valueRepository.findAllByTaskId(taskId);
            Map<UUID, TaskCustomFieldValueEntity> existingByFieldId = new HashMap<>(existingRows.size());
            for (TaskCustomFieldValueEntity row : existingRows) {
                existingByFieldId.put(row.getFieldId(), row);
            }

            List<PlannedValueWrite> plannedWrites = validateValueBatch(request.values(), fieldsById);
            boolean mutated = false;
            for (PlannedValueWrite write : plannedWrites) {
                TaskCustomFieldValueEntity current = existingByFieldId.get(write.fieldId());
                if (write.clear()) {
                    if (current != null) {
                        valueRepository.delete(current);
                        existingByFieldId.remove(write.fieldId());
                        mutated = true;
                    }
                    continue;
                }
                if (current == null) {
                    TaskCustomFieldValueEntity created = createTypedValueEntity(taskId, write);
                    valueRepository.save(created);
                    existingByFieldId.put(write.fieldId(), created);
                    mutated = true;
                } else if (applyTypedValueUpdate(current, write)) {
                    mutated = true;
                }
            }
            valueRepository.flush();

            if (mutated) {
                auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(),
                        List.of("customFields"));
                realtimePublisher.publish(boardId, BoardMutationType.CARD_UPDATED,
                        new BoardMutationData(
                                taskId,
                                task.getColumn().getId(),
                                null,
                                null,
                                null,
                                null,
                                List.of(task.getColumn().getId()),
                                List.of("customFields"),
                                List.of(BoardRefreshTarget.TASK_DETAIL)),
                        actorId);
            }

            metrics.recordCustomFieldAfterCommit("set_values", "success");
            log.info("Task custom fields updated correlationId={} boardId={} taskId={} entries={}",
                    BoardRequestContext.correlationId(), boardId, taskId, plannedWrites.size());
            return assembleTaskCustomFieldsResponse(taskId, boardId, definitions, existingByFieldId);
        } catch (BoardApiException exception) {
            metrics.recordCustomField("set_values", "rejected");
            throw exception;
        }
    }

    private List<PlannedValueWrite> validateValueBatch(
            List<TaskCustomFieldValueInput> inputs,
            Map<UUID, BoardCustomFieldEntity> fieldsById) {
        Set<UUID> seenFieldIds = new HashSet<>(inputs.size());
        List<PlannedValueWrite> planned = new ArrayList<>(inputs.size());

        for (TaskCustomFieldValueInput input : inputs) {
            if (input == null || input.fieldId() == null) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD", "fieldId is required.");
            }
            if (!seenFieldIds.add(input.fieldId())) {
                throw BoardApiException.badRequest("DUPLICATE_CUSTOM_FIELD",
                        "Each custom field may only appear once per update.");
            }
            BoardCustomFieldEntity field = fieldsById.get(input.fieldId());
            if (field == null) {
                // Identical error for non-existent and foreign-board field IDs prevents cross-board probing.
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD",
                        "Custom field does not belong to this board.");
            }

            CustomFieldValueKind kind = input.valueKind() == null ? CustomFieldValueKind.NULL : input.valueKind();
            if (kind == CustomFieldValueKind.NULL) {
                if (field.isRequired()) {
                    throw BoardApiException.badRequest("CUSTOM_FIELD_REQUIRED",
                            "Required custom field cannot be cleared.");
                }
                planned.add(PlannedValueWrite.clear(field.getId(), field.getFieldType()));
                continue;
            }

            switch (field.getFieldType()) {
                case TEXT -> {
                    if (kind != CustomFieldValueKind.STRING) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_TYPE_MISMATCH",
                                "TEXT custom field requires a string value.");
                    }
                    String cleaned = cleanTextValue(input.stringValue());
                    if (cleaned == null) {
                        if (field.isRequired()) {
                            throw BoardApiException.badRequest("CUSTOM_FIELD_REQUIRED",
                                    "Required custom field must contain visible text.");
                        }
                        planned.add(PlannedValueWrite.clear(field.getId(), field.getFieldType()));
                    } else {
                        planned.add(PlannedValueWrite.text(field.getId(), cleaned));
                    }
                }
                case NUMBER -> {
                    if (kind != CustomFieldValueKind.NUMBER || input.numberValue() == null) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_TYPE_MISMATCH",
                                "NUMBER custom field requires a numeric JSON value.");
                    }
                    BigDecimal validated = validateNumberValue(input.numberValue());
                    planned.add(PlannedValueWrite.number(field.getId(), validated));
                }
                case SELECT -> {
                    if (kind != CustomFieldValueKind.STRING || input.stringValue() == null) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_TYPE_MISMATCH",
                                "SELECT custom field requires a string option value.");
                    }
                    List<String> allowedOptions = parseOptions(field.getOptionsJson());
                    if (!allowedOptions.contains(input.stringValue())) {
                        throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTION",
                                "Selected value is not a configured option for this custom field.");
                    }
                    planned.add(PlannedValueWrite.select(field.getId(), input.stringValue()));
                }
                case DATE -> {
                    if (kind != CustomFieldValueKind.STRING || input.stringValue() == null) {
                        throw BoardApiException.badRequest("CUSTOM_FIELD_TYPE_MISMATCH",
                                "DATE custom field requires an ISO date string (YYYY-MM-DD).");
                    }
                    LocalDate parsed = parseStrictIsoDate(input.stringValue());
                    planned.add(PlannedValueWrite.date(field.getId(), parsed));
                }
            }
        }
        return planned;
    }

    private TaskCustomFieldsResponse buildTaskCustomFieldsResponse(UUID taskId, UUID boardId) {
        List<BoardCustomFieldEntity> definitions = fieldRepository.findAllByBoardIdOrderByPositionAscIdAsc(boardId);
        List<TaskCustomFieldValueEntity> rows = valueRepository.findAllByTaskId(taskId);
        Map<UUID, TaskCustomFieldValueEntity> byField = new HashMap<>(rows.size());
        for (TaskCustomFieldValueEntity row : rows) {
            byField.put(row.getFieldId(), row);
        }
        return assembleTaskCustomFieldsResponse(taskId, boardId, definitions, byField);
    }

    private TaskCustomFieldsResponse assembleTaskCustomFieldsResponse(
            UUID taskId,
            UUID boardId,
            List<BoardCustomFieldEntity> definitions,
            Map<UUID, TaskCustomFieldValueEntity> valuesByFieldId) {
        List<TaskCustomFieldValueResponse> items = new ArrayList<>(definitions.size());
        for (BoardCustomFieldEntity definition : definitions) {
            TaskCustomFieldValueEntity row = valuesByFieldId.get(definition.getId());
            Object displayValue = row == null ? null : extractDisplayValue(definition.getFieldType(), row);
            items.add(new TaskCustomFieldValueResponse(
                    definition.getId(),
                    definition.getName(),
                    toApiType(definition.getFieldType()),
                    definition.getFieldType() == io.devflow.board.internal.entity.CustomFieldType.SELECT
                            ? parseOptions(definition.getOptionsJson())
                            : List.of(),
                    definition.isRequired(),
                    definition.getPosition(),
                    displayValue,
                    row == null ? null : row.getUpdatedAt()));
        }
        return new TaskCustomFieldsResponse(taskId, boardId, List.copyOf(items));
    }

    private static TaskCustomFieldValueEntity createTypedValueEntity(UUID taskId, PlannedValueWrite write) {
        return switch (write.type()) {
            case TEXT -> TaskCustomFieldValueEntity.forText(taskId, write.fieldId(), write.textValue());
            case NUMBER -> TaskCustomFieldValueEntity.forNumber(taskId, write.fieldId(), write.numberValue());
            case SELECT -> TaskCustomFieldValueEntity.forSelect(taskId, write.fieldId(), write.selectValue());
            case DATE -> TaskCustomFieldValueEntity.forDate(taskId, write.fieldId(), write.dateValue());
        };
    }

    private static boolean applyTypedValueUpdate(TaskCustomFieldValueEntity entity, PlannedValueWrite write) {
        return switch (write.type()) {
            case TEXT -> {
                if (Objects.equals(entity.getTextValue(), write.textValue())) {
                    yield false;
                }
                entity.setText(write.textValue());
                yield true;
            }
            case NUMBER -> {
                if (entity.getNumberValue() != null
                        && entity.getNumberValue().compareTo(write.numberValue()) == 0) {
                    yield false;
                }
                entity.setNumber(write.numberValue());
                yield true;
            }
            case SELECT -> {
                if (Objects.equals(entity.getSelectValue(), write.selectValue())) {
                    yield false;
                }
                entity.setSelect(write.selectValue());
                yield true;
            }
            case DATE -> {
                if (Objects.equals(entity.getDateValue(), write.dateValue())) {
                    yield false;
                }
                entity.setDate(write.dateValue());
                yield true;
            }
        };
    }

    static Object extractDisplayValue(
            io.devflow.board.internal.entity.CustomFieldType fieldType,
            TaskCustomFieldValueEntity row) {
        return switch (fieldType) {
            case TEXT -> row.getTextValue();
            case NUMBER -> normalizeNumberForDisplay(row.getNumberValue());
            case SELECT -> row.getSelectValue();
            case DATE -> row.getDateValue();
        };
    }

    static BigDecimal normalizeNumberForDisplay(BigDecimal value) {
        if (value == null) {
            return null;
        }
        BigDecimal normalized = value.stripTrailingZeros();
        if (normalized.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        return normalized.scale() < 0 ? normalized.setScale(0) : normalized;
    }

    static BigDecimal validateNumberValue(BigDecimal raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_TYPE_MISMATCH",
                    "NUMBER custom field requires a numeric JSON value.");
        }
        if (raw.scale() < -32 || raw.scale() > 32 || raw.precision() > 32) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE",
                    "Number custom field value is out of range.");
        }
        BigDecimal normalized = normalizeNumberForDisplay(raw);
        if (normalized.scale() > MAX_NUMBER_SCALE) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE",
                    "Number custom field supports at most 4 decimal places.");
        }
        if (normalized.compareTo(MIN_NUMBER_VALUE) < 0 || normalized.compareTo(MAX_NUMBER_VALUE) > 0) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NUMBER_OUT_OF_RANGE",
                    "Number custom field value exceeds allowed bounds.");
        }
        return normalized;
    }

    static LocalDate parseStrictIsoDate(String raw) {
        if (raw == null || !STRICT_ISO_DATE.matcher(raw).matches()) {
            throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_DATE",
                    "Date custom field value must be an ISO date string (YYYY-MM-DD) with year 1..9999.");
        }
        try {
            LocalDate date = LocalDate.parse(raw, STRICT_DATE_FORMATTER);
            if (date.getYear() < 1 || date.getYear() > 9999) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_DATE",
                        "Date custom field year must be between 0001 and 9999.");
            }
            return date;
        } catch (DateTimeParseException invalid) {
            throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_DATE",
                    "Date custom field value must be a valid ISO date string (YYYY-MM-DD).");
        }
    }

    static String cleanFieldName(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NAME_REQUIRED", "Custom field name is required.");
        }
        if (raw.codePoints().anyMatch(cp -> cp == 0 || (Character.isISOControl(cp) && !Character.isWhitespace(cp)))) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NAME_REQUIRED",
                    "Custom field name must not contain control characters.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NAME_REQUIRED",
                    "Custom field name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_NAME_TOO_LONG",
                    "Custom field name exceeds 80 characters.");
        }
        return cleaned;
    }

    static List<String> validateOptionsForType(CustomFieldType type, List<String> rawOptions) {
        if (type != CustomFieldType.SELECT) {
            if (rawOptions != null && !rawOptions.isEmpty()) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "Options are only supported for SELECT custom fields.");
            }
            return List.of();
        }
        if (rawOptions == null || rawOptions.isEmpty() || rawOptions.size() > MAX_SELECT_OPTIONS) {
            throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                    "SELECT custom field requires between 1 and 30 options.");
        }
        List<String> cleaned = new ArrayList<>(rawOptions.size());
        Set<String> seenLower = new HashSet<>(rawOptions.size());
        for (String rawOption : rawOptions) {
            if (rawOption == null) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "SELECT custom field options must not be null.");
            }
            if (rawOption.codePoints().anyMatch(cp -> cp == 0 || (Character.isISOControl(cp) && !Character.isWhitespace(cp)))) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "SELECT custom field options must not contain control characters.");
            }
            String option = Jsoup.clean(rawOption, Safelist.none()).strip();
            if (!hasVisibleText(option)) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "SELECT custom field options must contain visible text.");
            }
            if (option.codePointCount(0, option.length()) > MAX_OPTION_CODE_POINTS) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "SELECT custom field option exceeds 100 characters.");
            }
            if (!seenLower.add(option.toLowerCase(Locale.ROOT))) {
                throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_OPTIONS",
                        "SELECT custom field options must be unique.");
            }
            cleaned.add(option);
        }
        return List.copyOf(cleaned);
    }

    static String cleanTextValue(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.codePoints().anyMatch(cp -> cp == 0 || (Character.isISOControl(cp) && cp != '\n' && cp != '\r' && cp != '\t'))) {
            throw BoardApiException.badRequest("INVALID_CUSTOM_FIELD_VALUE",
                    "Text custom field value must not contain control characters.");
        }
        String normalizedNewlines = raw.replace("\r\n", "\n").replace('\r', '\n');
        String cleaned = Jsoup.clean(normalizedNewlines, "", Safelist.none(), PRESERVE_NEWLINES).strip();
        if (!hasVisibleText(cleaned)) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TEXT_VALUE_CODE_POINTS) {
            throw BoardApiException.badRequest("CUSTOM_FIELD_VALUE_TOO_LONG",
                    "Text custom field value exceeds 500 characters.");
        }
        return cleaned;
    }

    private static boolean hasVisibleText(String cleaned) {
        if (cleaned == null || cleaned.isEmpty()) {
            return false;
        }
        return Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
    }

    private BoardEntity requireAccessibleBoard(UUID boardId, UUID actorId) {
        BoardEntity board = boardRepository.findById(boardId).orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, board.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return board;
    }

    private BoardEntity lockAccessibleBoard(UUID boardId, UUID actorId) {
        requireAccessibleBoard(boardId, actorId);
        BoardEntity locked = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(locked);
        if (!permissionService.isMember(actorId, locked.getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return locked;
    }

    private TaskEntity requireAccessibleTask(UUID taskId, UUID actorId) {
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!permissionService.isMember(actorId, task.getColumn().getBoard().getWorkspaceId())) {
            throw BoardApiException.notFound();
        }
        return task;
    }

    private void requireAdminOrOwner(UUID actorId, UUID workspaceId) {
        List<WorkspaceSummary> memberships;
        try {
            memberships = authApi.findWorkspacesForUser(actorId);
        } catch (RuntimeException exception) {
            throw BoardApiException.unavailable();
        }
        if (memberships == null) {
            throw BoardApiException.unavailable();
        }
        WorkspaceSummary membership = memberships.stream()
                .filter(item -> workspaceId.equals(item.id()))
                .findFirst()
                .orElseThrow(BoardApiException::notFound);
        if (!"ADMIN".equals(membership.role()) && !"OWNER".equals(membership.role())) {
            throw BoardApiException.customFieldForbidden();
        }
    }

    private static void requireActiveBoard(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static void normalizeFieldPositions(List<BoardCustomFieldEntity> fields) {
        for (int index = 0; index < fields.size(); index++) {
            fields.get(index).setPosition(index);
        }
    }

    private String serializeOptions(List<String> options) {
        try {
            return objectMapper.writeValueAsString(options);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize custom field options", exception);
        }
    }

    List<String> parseOptions(String optionsJson) {
        if (optionsJson == null || optionsJson.isBlank()) {
            return List.of();
        }
        try {
            List<String> parsed = objectMapper.readValue(optionsJson, STRING_LIST_TYPE);
            return parsed == null ? List.of() : List.copyOf(parsed);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored custom field options could not be parsed", exception);
        }
    }

    private BoardCustomFieldResponse toFieldResponse(BoardCustomFieldEntity entity) {
        List<String> options = entity.getFieldType() == io.devflow.board.internal.entity.CustomFieldType.SELECT
                ? parseOptions(entity.getOptionsJson())
                : List.of();
        return toFieldResponse(entity, options);
    }

    private static BoardCustomFieldResponse toFieldResponse(BoardCustomFieldEntity entity, List<String> options) {
        return new BoardCustomFieldResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getName(),
                toApiType(entity.getFieldType()),
                options,
                entity.isRequired(),
                entity.getPosition(),
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private static io.devflow.board.internal.entity.CustomFieldType toEntityType(CustomFieldType type) {
        return io.devflow.board.internal.entity.CustomFieldType.valueOf(type.name());
    }

    private static CustomFieldType toApiType(io.devflow.board.internal.entity.CustomFieldType type) {
        return CustomFieldType.valueOf(type.name());
    }

    private record PlannedValueWrite(
            UUID fieldId,
            io.devflow.board.internal.entity.CustomFieldType type,
            boolean clear,
            String textValue,
            BigDecimal numberValue,
            String selectValue,
            LocalDate dateValue) {

        static PlannedValueWrite clear(UUID fieldId, io.devflow.board.internal.entity.CustomFieldType type) {
            return new PlannedValueWrite(fieldId, type, true, null, null, null, null);
        }

        static PlannedValueWrite text(UUID fieldId, String value) {
            return new PlannedValueWrite(fieldId, io.devflow.board.internal.entity.CustomFieldType.TEXT,
                    false, value, null, null, null);
        }

        static PlannedValueWrite number(UUID fieldId, BigDecimal value) {
            return new PlannedValueWrite(fieldId, io.devflow.board.internal.entity.CustomFieldType.NUMBER,
                    false, null, value, null, null);
        }

        static PlannedValueWrite select(UUID fieldId, String value) {
            return new PlannedValueWrite(fieldId, io.devflow.board.internal.entity.CustomFieldType.SELECT,
                    false, null, null, value, null);
        }

        static PlannedValueWrite date(UUID fieldId, LocalDate value) {
            return new PlannedValueWrite(fieldId, io.devflow.board.internal.entity.CustomFieldType.DATE,
                    false, null, null, null, value);
        }
    }
}
