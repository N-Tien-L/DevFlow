package io.devflow.board.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.BoardFilterCriteria;
import io.devflow.board.api.BoardFilterPresetListResponse;
import io.devflow.board.api.BoardFilterPresetResponse;
import io.devflow.board.api.CreateBoardFilterPresetRequest;
import io.devflow.board.api.FilterPresetScope;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.BoardFilterPresetEntity;
import io.devflow.board.internal.repository.BoardFilterPresetRepository;
import io.devflow.board.internal.repository.BoardRepository;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saved filter preset use cases for both personal ({@code USER}) and shared ({@code BOARD}) scopes (T-068).
 *
 * <p>All writes acquire the Board pessimistic write lock so per-scope uniqueness and the 25-preset cap
 * cannot be bypassed by concurrent requests.
 */
@Service
public class BoardFilterPresetService {

    private static final Logger log = LoggerFactory.getLogger(BoardFilterPresetService.class);

    static final int MAX_PRESETS_PER_SCOPE = 25;
    static final int MAX_NAME_CODE_POINTS = 80;
    static final int MAX_TEXT_CODE_POINTS = 200;
    static final int MAX_LABEL_IDS = 20;

    private final BoardFilterPresetRepository presetRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final AuthApi authApi;
    private final BoardAuditService auditService;
    private final BoardListAndBulkMetrics metrics;
    private final ObjectMapper objectMapper;
    private final EntityManager entityManager;

    public BoardFilterPresetService(
            BoardFilterPresetRepository presetRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            AuthApi authApi,
            BoardAuditService auditService,
            BoardListAndBulkMetrics metrics,
            ObjectMapper objectMapper,
            EntityManager entityManager) {
        this.presetRepository = presetRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.authApi = authApi;
        this.auditService = auditService;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.entityManager = entityManager;
    }

    @Transactional(readOnly = true, timeout = 4)
    public BoardFilterPresetListResponse listPresets(UUID boardId) {
        UUID actorId = actorProvider.requireUserId();
        try {
            requireAccessibleBoard(boardId, actorId);
            List<BoardFilterPresetResponse> presets = presetRepository.findVisibleForUser(boardId, actorId)
                    .stream()
                    .map(this::toResponse)
                    .toList();
            metrics.recordFilterPreset("list", "all", "success");
            return new BoardFilterPresetListResponse(boardId, presets);
        } catch (BoardApiException exception) {
            metrics.recordFilterPreset("list", "all", "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public BoardFilterPresetResponse createPreset(UUID boardId, CreateBoardFilterPresetRequest request) {
        UUID actorId = actorProvider.requireUserId();
        String scopeTag = request == null || request.scope() == null
                ? "unknown"
                : request.scope().name().toLowerCase(Locale.ROOT);
        try {
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            if (request == null || request.scope() == null) {
                throw BoardApiException.badRequest("INVALID_FILTER_SCOPE", "scope must be USER or BOARD.");
            }
            if (request.scope() == FilterPresetScope.BOARD) {
                requireAdminOrOwner(actorId, board.getWorkspaceId());
            }
            String cleanName = cleanRequiredName(request.name());
            BoardFilterCriteria normalizedCriteria = validateAndNormalizeCriteria(request.criteria());
            String serializedCriteria = serializeCriteria(normalizedCriteria);

            io.devflow.board.internal.entity.FilterPresetScope entityScope = toEntityScope(request.scope());
            if (entityScope == io.devflow.board.internal.entity.FilterPresetScope.USER) {
                if (presetRepository.existsUserPresetWithNameIgnoreCase(boardId, actorId, cleanName)) {
                    throw BoardApiException.conflict("FILTER_PRESET_NAME_TAKEN",
                            "A personal filter preset with this name already exists on the board.");
                }
                if (presetRepository.countByBoardIdAndOwnerUserIdAndScope(boardId, actorId, entityScope)
                        >= MAX_PRESETS_PER_SCOPE) {
                    throw BoardApiException.conflict("FILTER_PRESET_LIMIT_REACHED",
                            "You may save at most 25 personal filter presets per board.");
                }
            } else {
                if (presetRepository.existsBoardPresetWithNameIgnoreCase(boardId, cleanName)) {
                    throw BoardApiException.conflict("FILTER_PRESET_NAME_TAKEN",
                            "A board filter preset with this name already exists on the board.");
                }
                if (presetRepository.countByBoardIdAndScope(boardId, entityScope) >= MAX_PRESETS_PER_SCOPE) {
                    throw BoardApiException.conflict("FILTER_PRESET_LIMIT_REACHED",
                            "A board may have at most 25 shared filter presets.");
                }
            }

            BoardFilterPresetEntity saved = presetRepository.saveAndFlush(
                    new BoardFilterPresetEntity(boardId, actorId, entityScope, cleanName, serializedCriteria));
            auditService.record(actorId, "CREATE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("filterPresets", "scope"));
            metrics.recordFilterPresetAfterCommit("create", scopeTag, "success");
            log.info("Filter preset created correlationId={} boardId={} presetId={} scope={}",
                    BoardRequestContext.correlationId(), boardId, saved.getId(), scopeTag);
            return toResponse(saved, normalizedCriteria);
        } catch (BoardApiException exception) {
            metrics.recordFilterPreset("create", scopeTag, "rejected");
            throw exception;
        }
    }

    @Transactional(timeout = 6)
    public void deletePreset(UUID boardId, UUID presetId) {
        UUID actorId = actorProvider.requireUserId();
        String scopeTag = "unknown";
        try {
            BoardEntity board = lockAccessibleBoard(boardId, actorId);
            requireActive(board);
            BoardFilterPresetEntity preset = presetRepository.findByIdAndBoardId(presetId, boardId)
                    .orElseThrow(BoardApiException::notFound);
            if (preset.getScope() == io.devflow.board.internal.entity.FilterPresetScope.USER) {
                if (!actorId.equals(preset.getOwnerUserId())) {
                    // Never confirm existence of another member's private preset.
                    throw BoardApiException.notFound();
                }
                scopeTag = "user";
            } else {
                scopeTag = "board";
                requireAdminOrOwner(actorId, board.getWorkspaceId());
            }

            presetRepository.delete(preset);
            presetRepository.flush();
            auditService.record(actorId, "DELETE", "BOARD", boardId, board.getWorkspaceId(),
                    List.of("filterPresets", "deleted"));
            metrics.recordFilterPresetAfterCommit("delete", scopeTag, "success");
            log.info("Filter preset deleted correlationId={} boardId={} presetId={} scope={}",
                    BoardRequestContext.correlationId(), boardId, presetId, scopeTag);
        } catch (BoardApiException exception) {
            metrics.recordFilterPreset("delete", scopeTag, "rejected");
            throw exception;
        }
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
            throw BoardApiException.filterPresetForbidden();
        }
    }

    private static void requireActive(BoardEntity board) {
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
    }

    private static String cleanRequiredName(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("FILTER_PRESET_NAME_REQUIRED", "Preset name is required.");
        }
        String cleaned = Jsoup.clean(raw, Safelist.none()).strip();
        boolean hasVisibleText = Parser.unescapeEntities(cleaned, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
        if (!hasVisibleText) {
            throw BoardApiException.badRequest("FILTER_PRESET_NAME_REQUIRED",
                    "Preset name must contain visible text.");
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_NAME_CODE_POINTS) {
            throw BoardApiException.badRequest("FILTER_PRESET_NAME_TOO_LONG",
                    "Preset name exceeds 80 characters.");
        }
        return cleaned;
    }

    private static BoardFilterCriteria validateAndNormalizeCriteria(BoardFilterCriteria raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA", "criteria is required.");
        }
        String text = normalizeText(raw.text());
        String assigneeId = normalizeAssigneeFilter(raw.assigneeId());
        List<UUID> labelIds = normalizeLabelIds(raw.labelIds());
        return new BoardFilterCriteria(
                text,
                assigneeId,
                raw.priority(),
                labelIds,
                raw.due(),
                raw.issueType(),
                raw.blockedOnly());
    }

    private static String normalizeText(String raw) {
        if (raw == null) {
            return null;
        }
        if (raw.codePoints().anyMatch(Character::isISOControl)) {
            throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA",
                    "criteria.text must not contain control characters.");
        }
        String cleaned = raw.strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        if (cleaned.codePointCount(0, cleaned.length()) > MAX_TEXT_CODE_POINTS) {
            throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA",
                    "criteria.text exceeds 200 characters.");
        }
        return cleaned;
    }

    private static String normalizeAssigneeFilter(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if ("unassigned".equalsIgnoreCase(trimmed)) {
            return "unassigned";
        }
        return BoardJacksonConfiguration.parseStrictUuid(
                trimmed, "INVALID_FILTER_CRITERIA", "criteria.assigneeId must be 'unassigned' or a valid UUID.")
                .toString();
    }

    private static List<UUID> normalizeLabelIds(List<UUID> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() > MAX_LABEL_IDS) {
            throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA",
                    "criteria.labelIds may contain at most 20 labels.");
        }
        LinkedHashSet<UUID> deduplicated = new LinkedHashSet<>(raw.size());
        for (UUID id : raw) {
            if (id == null) {
                throw BoardApiException.badRequest("INVALID_FILTER_CRITERIA",
                        "criteria.labelIds must not contain null entries.");
            }
            deduplicated.add(id);
        }
        return new ArrayList<>(deduplicated);
    }

    private String serializeCriteria(BoardFilterCriteria criteria) {
        try {
            return objectMapper.writeValueAsString(criteria);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize board filter criteria", exception);
        }
    }

    private BoardFilterCriteria deserializeCriteria(String json) {
        try {
            BoardFilterCriteria parsed = objectMapper.readValue(json, BoardFilterCriteria.class);
            return parsed == null
                    ? new BoardFilterCriteria(null, null, null, List.of(), null, null, null)
                    : parsed;
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored board filter criteria could not be parsed", exception);
        }
    }

    private BoardFilterPresetResponse toResponse(BoardFilterPresetEntity entity) {
        return toResponse(entity, deserializeCriteria(entity.getCriteriaJson()));
    }

    private BoardFilterPresetResponse toResponse(BoardFilterPresetEntity entity, BoardFilterCriteria criteria) {
        return new BoardFilterPresetResponse(
                entity.getId(),
                entity.getBoardId(),
                entity.getOwnerUserId(),
                toApiScope(entity.getScope()),
                entity.getName(),
                criteria,
                entity.getCreatedAt(),
                entity.getUpdatedAt());
    }

    private static io.devflow.board.internal.entity.FilterPresetScope toEntityScope(FilterPresetScope scope) {
        return io.devflow.board.internal.entity.FilterPresetScope.valueOf(scope.name());
    }

    private static FilterPresetScope toApiScope(io.devflow.board.internal.entity.FilterPresetScope scope) {
        return FilterPresetScope.valueOf(scope.name());
    }
}
