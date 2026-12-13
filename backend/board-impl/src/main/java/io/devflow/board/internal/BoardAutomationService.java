package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.AutomationActionConfig;
import io.devflow.board.api.AutomationActionType;
import io.devflow.board.api.AutomationExecutionStatus;
import io.devflow.board.api.AutomationTriggerConfig;
import io.devflow.board.api.AutomationTriggerType;
import io.devflow.board.api.BoardAutomationExecutionResponse;
import io.devflow.board.api.BoardAutomationRuleResponse;
import io.devflow.board.api.CreateAutomationRuleRequest;
import io.devflow.board.internal.dto.PatchAutomationRuleRequest;
import io.devflow.board.internal.entity.BoardAutomationExecutionEntity;
import io.devflow.board.internal.entity.BoardAutomationRuleEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.repository.BoardAutomationExecutionRepository;
import io.devflow.board.internal.repository.BoardAutomationRuleRepository;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.ColumnRepository;
import io.devflow.board.internal.repository.TaskLabelRepository;
import jakarta.persistence.EntityManager;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Admin-governed CRUD and read queries for board automation rules and execution history (T-075). */
@Service
public class BoardAutomationService {

    private static final Logger log = LoggerFactory.getLogger(BoardAutomationService.class);
    static final int MAX_RULES_PER_BOARD = 50;
    static final int MAX_EXECUTION_HISTORY_LIMIT = 50;
    private static final int MAX_NAME_CODE_POINTS = 120;
    private static final int MAX_COMMENT_CODE_POINTS = 1_000;

    private final BoardAutomationRuleRepository ruleRepository;
    private final BoardAutomationExecutionRepository executionRepository;
    private final BoardRepository boardRepository;
    private final ColumnRepository columnRepository;
    private final TaskLabelRepository labelRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardAuditService auditService;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    public BoardAutomationService(
            BoardAutomationRuleRepository ruleRepository,
            BoardAutomationExecutionRepository executionRepository,
            BoardRepository boardRepository,
            ColumnRepository columnRepository,
            TaskLabelRepository labelRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardAuditService auditService,
            ObjectMapper objectMapper,
            EntityManager entityManager) {
        this.ruleRepository = ruleRepository;
        this.executionRepository = executionRepository;
        this.boardRepository = boardRepository;
        this.columnRepository = columnRepository;
        this.labelRepository = labelRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true, timeout = 4)
    public List<BoardAutomationRuleResponse> listRules(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        requireAccessibleBoard(boardId, actorId);
        return ruleRepository.findByBoardIdOrderByCreatedAtAscIdAsc(boardId).stream()
                .map(this::toRuleResponse)
                .toList();
    }

    @Transactional(readOnly = true, timeout = 4)
    public List<BoardAutomationExecutionResponse> listExecutions(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        requireAccessibleBoard(boardId, actorId);
        Map<UUID, String> ruleNamesById = new HashMap<>();
        for (BoardAutomationRuleEntity rule : ruleRepository.findByBoardIdOrderByCreatedAtAscIdAsc(boardId)) {
            ruleNamesById.put(rule.getId(), rule.getName());
        }
        return executionRepository.findByBoardIdOrderByExecutedAtDescIdDesc(
                        boardId, PageRequest.of(0, MAX_EXECUTION_HISTORY_LIMIT)).stream()
                .map(exec -> toExecutionResponse(exec, ruleNamesById))
                .toList();
    }

    @Transactional(timeout = 6)
    public BoardAutomationRuleResponse createRule(UUID boardId, CreateAutomationRuleRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (request == null) {
            throw BoardApiException.badRequest("INVALID_REQUEST", "Automation rule data is required.");
        }
        if (ruleRepository.countByBoardId(boardId) >= MAX_RULES_PER_BOARD) {
            throw BoardApiException.conflict("AUTOMATION_RULE_LIMIT_REACHED",
                    "A board may contain at most 50 automation rules.");
        }

        String name = cleanRequiredName(request.name());
        boolean enabled = request.enabled() == null || request.enabled();
        if (request.triggerType() == null) {
            throw BoardApiException.badRequest("INVALID_TRIGGER_TYPE", "triggerType is required.");
        }
        if (request.actionType() == null) {
            throw BoardApiException.badRequest("INVALID_ACTION_TYPE", "actionType is required.");
        }
        AutomationTriggerConfig triggerConfig = validateTriggerConfig(
                board, request.triggerType(), request.triggerConfig());
        AutomationActionConfig actionConfig = validateActionConfig(
                board, request.actionType(), request.actionConfig());

        BoardAutomationRuleEntity saved = ruleRepository.saveAndFlush(new BoardAutomationRuleEntity(
                boardId,
                name,
                enabled,
                io.devflow.board.internal.entity.AutomationTriggerType.valueOf(request.triggerType().name()),
                serializeJson(triggerConfig),
                io.devflow.board.internal.entity.AutomationActionType.valueOf(request.actionType().name()),
                serializeJson(actionConfig),
                actorId));
        auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(),
                List.of("automationRules"));
        log.info("Board automation rule created correlationId={} boardId={} ruleId={} trigger={} action={}",
                BoardRequestContext.correlationId(), boardId, saved.getId(),
                saved.getTriggerType(), saved.getActionType());
        return toRuleResponse(saved, triggerConfig, actionConfig);
    }

    @Transactional(timeout = 6)
    public BoardAutomationRuleResponse updateRule(UUID boardId, UUID ruleId, PatchAutomationRuleRequest request) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        if (request == null || request.suppliedFields().isEmpty()) {
            throw BoardApiException.badRequest("EMPTY_PATCH", "At least one supported field is required.");
        }
        BoardAutomationRuleEntity rule = ruleRepository.findByIdAndBoardId(ruleId, boardId)
                .orElseThrow(BoardApiException::notFound);

        if (request.hasName()) {
            rule.setName(cleanRequiredName(request.name()));
        }
        if (request.hasEnabled()) {
            if (request.enabled() == null) {
                throw BoardApiException.badRequest("INVALID_REQUEST", "enabled must be true or false.");
            }
            rule.setEnabled(request.enabled());
        }

        boolean triggerModified = request.hasTriggerType() || request.hasTriggerConfig();
        boolean actionModified = request.hasActionType() || request.hasActionConfig();
        boolean shouldValidateTrigger = triggerModified || rule.isEnabled();
        boolean shouldValidateAction = actionModified || rule.isEnabled();

        AutomationTriggerType effectiveTriggerType = request.hasTriggerType()
                ? request.triggerType()
                : AutomationTriggerType.valueOf(rule.getTriggerType().name());
        if (effectiveTriggerType == null) {
            throw BoardApiException.badRequest("INVALID_TRIGGER_TYPE", "triggerType cannot be null.");
        }
        AutomationTriggerConfig rawTriggerConfig = request.hasTriggerConfig()
                ? request.triggerConfig()
                : (request.hasTriggerType()
                        ? AutomationTriggerConfig.empty()
                        : deserializeTriggerConfig(rule.getTriggerConfigJson()));
        AutomationTriggerConfig effectiveTriggerConfig = shouldValidateTrigger
                ? validateTriggerConfig(board, effectiveTriggerType, rawTriggerConfig)
                : rawTriggerConfig;

        AutomationActionType effectiveActionType = request.hasActionType()
                ? request.actionType()
                : AutomationActionType.valueOf(rule.getActionType().name());
        if (effectiveActionType == null) {
            throw BoardApiException.badRequest("INVALID_ACTION_TYPE", "actionType cannot be null.");
        }
        AutomationActionConfig rawActionConfig = request.hasActionConfig()
                ? request.actionConfig()
                : (request.hasActionType()
                        ? AutomationActionConfig.empty()
                        : deserializeActionConfig(rule.getActionConfigJson()));
        AutomationActionConfig effectiveActionConfig = shouldValidateAction
                ? validateActionConfig(board, effectiveActionType, rawActionConfig)
                : rawActionConfig;

        if (triggerModified) {
            rule.setTriggerType(io.devflow.board.internal.entity.AutomationTriggerType.valueOf(effectiveTriggerType.name()));
            rule.setTriggerConfigJson(serializeJson(effectiveTriggerConfig));
        }
        if (actionModified) {
            rule.setActionType(io.devflow.board.internal.entity.AutomationActionType.valueOf(effectiveActionType.name()));
            rule.setActionConfigJson(serializeJson(effectiveActionConfig));
        }

        ruleRepository.flush();
        auditService.record(actorId, "UPDATE", "BOARD", boardId, board.getWorkspaceId(),
                List.of("automationRules"));
        log.info("Board automation rule updated correlationId={} boardId={} ruleId={} enabled={}",
                BoardRequestContext.correlationId(), boardId, ruleId, rule.isEnabled());
        return toRuleResponse(rule, effectiveTriggerConfig, effectiveActionConfig);
    }

    @Transactional(timeout = 6)
    public void deleteRule(UUID boardId, UUID ruleId) {
        UUID actorId = actorProvider.requireUserId();
        BoardEntity board = lockAccessibleBoard(boardId, actorId);
        requireAdminOrOwner(actorId, board.getWorkspaceId());
        requireActive(board);
        BoardAutomationRuleEntity rule = ruleRepository.findByIdAndBoardId(ruleId, boardId)
                .orElseThrow(BoardApiException::notFound);
        executionRepository.clearRuleReference(ruleId);
        ruleRepository.delete(rule);
        ruleRepository.flush();
        auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                List.of("automationRules", "deleted"));
        log.info("Board automation rule deleted correlationId={} boardId={} ruleId={}",
                BoardRequestContext.correlationId(), boardId, ruleId);
    }

    private AutomationTriggerConfig validateTriggerConfig(
            BoardEntity board, AutomationTriggerType triggerType, AutomationTriggerConfig raw) {
        AutomationTriggerConfig cfg = raw == null ? AutomationTriggerConfig.empty() : raw;
        return switch (triggerType) {
            case TASK_CREATED, CHECKLIST_COMPLETED -> {
                if (cfg.columnId() != null || cfg.statusCategory() != null
                        || cfg.priority() != null || cfg.assigneeId() != null) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            triggerType + " does not accept triggerConfig parameters.");
                }
                yield AutomationTriggerConfig.empty();
            }
            case TASK_MOVED_TO_COLUMN -> {
                if (cfg.columnId() == null || cfg.statusCategory() != null
                        || cfg.priority() != null || cfg.assigneeId() != null) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "TASK_MOVED_TO_COLUMN requires only triggerConfig.columnId.");
                }
                if (columnRepository.findByIdAndBoard_Id(cfg.columnId(), board.getId()).isEmpty()) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "triggerConfig.columnId must reference a column on this board.");
                }
                yield new AutomationTriggerConfig(cfg.columnId(), null, null, null);
            }
            case TASK_MOVED_TO_CATEGORY -> {
                if (cfg.statusCategory() == null || cfg.columnId() != null
                        || cfg.priority() != null || cfg.assigneeId() != null) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "TASK_MOVED_TO_CATEGORY requires only triggerConfig.statusCategory.");
                }
                yield new AutomationTriggerConfig(null, cfg.statusCategory(), null, null);
            }
            case TASK_PRIORITY_CHANGED -> {
                if (cfg.priority() == null || cfg.columnId() != null
                        || cfg.statusCategory() != null || cfg.assigneeId() != null) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "TASK_PRIORITY_CHANGED requires only triggerConfig.priority.");
                }
                yield new AutomationTriggerConfig(null, null, cfg.priority(), null);
            }
            case TASK_ASSIGNED -> {
                if (cfg.columnId() != null || cfg.statusCategory() != null || cfg.priority() != null) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "TASK_ASSIGNED accepts only an optional triggerConfig.assigneeId.");
                }
                if (cfg.assigneeId() != null
                        && !permissionService.isMember(cfg.assigneeId(), board.getWorkspaceId())) {
                    throw BoardApiException.badRequest("INVALID_TRIGGER_CONFIG",
                            "triggerConfig.assigneeId must reference a member of this workspace.");
                }
                yield new AutomationTriggerConfig(null, null, null, cfg.assigneeId());
            }
        };
    }

    private AutomationActionConfig validateActionConfig(
            BoardEntity board, AutomationActionType actionType, AutomationActionConfig raw) {
        AutomationActionConfig cfg = raw == null ? AutomationActionConfig.empty() : raw;
        return switch (actionType) {
            case MOVE_TO_COLUMN -> {
                if (cfg.columnId() == null || cfg.priority() != null || cfg.assigneeId() != null
                        || cfg.labelId() != null || cfg.content() != null) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "MOVE_TO_COLUMN requires only actionConfig.columnId.");
                }
                if (columnRepository.findByIdAndBoard_Id(cfg.columnId(), board.getId()).isEmpty()) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "actionConfig.columnId must reference a column on this board.");
                }
                yield new AutomationActionConfig(cfg.columnId(), null, null, null, null);
            }
            case SET_PRIORITY -> {
                if (cfg.priority() == null || cfg.columnId() != null || cfg.assigneeId() != null
                        || cfg.labelId() != null || cfg.content() != null) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "SET_PRIORITY requires only actionConfig.priority.");
                }
                yield new AutomationActionConfig(null, cfg.priority(), null, null, null);
            }
            case ASSIGN_USER -> {
                if (cfg.assigneeId() == null || cfg.columnId() != null || cfg.priority() != null
                        || cfg.labelId() != null || cfg.content() != null) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "ASSIGN_USER requires only actionConfig.assigneeId.");
                }
                if (!permissionService.isMember(cfg.assigneeId(), board.getWorkspaceId())) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "actionConfig.assigneeId must reference a member of this workspace.");
                }
                yield new AutomationActionConfig(null, null, cfg.assigneeId(), null, null);
            }
            case ADD_LABEL -> {
                if (cfg.labelId() == null || cfg.columnId() != null || cfg.priority() != null
                        || cfg.assigneeId() != null || cfg.content() != null) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "ADD_LABEL requires only actionConfig.labelId.");
                }
                if (labelRepository.findByIdAndBoardId(cfg.labelId(), board.getId()).isEmpty()) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "actionConfig.labelId must reference a label on this board.");
                }
                yield new AutomationActionConfig(null, null, null, cfg.labelId(), null);
            }
            case ADD_COMMENT -> {
                if (cfg.content() == null || cfg.columnId() != null || cfg.priority() != null
                        || cfg.assigneeId() != null || cfg.labelId() != null) {
                    throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                            "ADD_COMMENT requires only actionConfig.content.");
                }
                String cleaned = cleanCommentContent(cfg.content());
                yield new AutomationActionConfig(null, null, null, null, cleaned);
            }
        };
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
            throw BoardApiException.automationForbidden();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static String cleanRequiredName(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "Rule name is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("FIELD_REQUIRED", "Rule name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("FIELD_TOO_LONG", "Rule name exceeds 120 characters.");
        }
        return cleaned;
    }

    private static String cleanCommentContent(String raw) {
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        if (!hasVisibleText(cleaned)) {
            throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                    "actionConfig.content must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_COMMENT_CODE_POINTS) {
            throw BoardApiException.badRequest("INVALID_ACTION_CONFIG",
                    "actionConfig.content exceeds 1000 characters.");
        }
        return cleaned;
    }

    private static boolean hasVisibleText(String cleaned) {
        return Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
    }

    private String serializeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize automation config", exception);
        }
    }

    private AutomationTriggerConfig deserializeTriggerConfig(String json) {
        try {
            AutomationTriggerConfig parsed = objectMapper.readValue(json, AutomationTriggerConfig.class);
            return parsed == null ? AutomationTriggerConfig.empty() : parsed;
        } catch (JsonProcessingException exception) {
            return AutomationTriggerConfig.empty();
        }
    }

    private AutomationActionConfig deserializeActionConfig(String json) {
        try {
            AutomationActionConfig parsed = objectMapper.readValue(json, AutomationActionConfig.class);
            return parsed == null ? AutomationActionConfig.empty() : parsed;
        } catch (JsonProcessingException exception) {
            return AutomationActionConfig.empty();
        }
    }

    private BoardAutomationRuleResponse toRuleResponse(BoardAutomationRuleEntity entity) {
        return toRuleResponse(
                entity,
                deserializeTriggerConfig(entity.getTriggerConfigJson()),
                deserializeActionConfig(entity.getActionConfigJson()));
    }

    private BoardAutomationRuleResponse toRuleResponse(
            BoardAutomationRuleEntity entity,
            AutomationTriggerConfig triggerConfig,
            AutomationActionConfig actionConfig) {
        return new BoardAutomationRuleResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getName(),
                entity.isEnabled(),
                AutomationTriggerType.valueOf(entity.getTriggerType().name()),
                triggerConfig,
                AutomationActionType.valueOf(entity.getActionType().name()),
                actionConfig,
                entity.getCreatedBy(),
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private static BoardAutomationExecutionResponse toExecutionResponse(
            BoardAutomationExecutionEntity entity, Map<UUID, String> ruleNamesById) {
        return new BoardAutomationExecutionResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getRuleId(),
                entity.getRuleId() == null ? null : ruleNamesById.get(entity.getRuleId()),
                entity.getTriggerTaskId(),
                entity.getDepth(),
                AutomationExecutionStatus.valueOf(entity.getStatus().name()),
                entity.getReason(),
                entity.getExecutedAt());
    }
}
