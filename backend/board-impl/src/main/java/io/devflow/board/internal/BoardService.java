package io.devflow.board.internal;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardAuditProjectionItem;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.ColumnStatusCategory;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.board.api.WorkspaceAuditSlice;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.board.internal.entity.BoardAuditEntity;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import io.devflow.common.event.DeletedUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

/** Read-only public BoardApi implementation. Project ids represent workspace ids. */
@Service
public class BoardService implements BoardApi {

    private static final Logger log = LoggerFactory.getLogger(BoardService.class);

    /** Upper bound on one deadline-candidate read, whatever the caller asks for. */
    static final int MAX_DEADLINE_CANDIDATES = 5000;

    /** Non-PII fallback author label when AuthApi lookup fails transiently or user is missing. */
    static final String FALLBACK_AUTHOR_DISPLAY_NAME = "Th\u00e0nh vi\u00ean";

    private static final Sort NEWEST_COMMENTS_FIRST =
            Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final TaskWatcherRepository watcherRepository;
    private final CommentRepository commentRepository;
    private final TaskAssigneeReader assigneeReader;
    private final TaskLinkReader linkReader;
    private final AuthApi authApi;
    private final TransactionTemplate readTx;
    private final EntityManager entityManager;
    private final ObjectMapper objectMapper;

    @Autowired
    public BoardService(
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            TaskWatcherRepository watcherRepository,
            CommentRepository commentRepository,
            ObjectProvider<TaskAssigneeReader> assigneeReaderProvider,
            ObjectProvider<TaskLinkReader> linkReaderProvider,
            ObjectProvider<AuthApi> authApiProvider,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
            ObjectProvider<EntityManager> entityManagerProvider,
            ObjectProvider<ObjectMapper> objectMapperProvider) {
        this(
                taskRepository,
                boardRepository,
                watcherRepository,
                commentRepository,
                assigneeReaderProvider == null ? null : assigneeReaderProvider.getIfAvailable(),
                linkReaderProvider == null ? null : linkReaderProvider.getIfAvailable(),
                authApiProvider == null ? null : authApiProvider.getIfAvailable(),
                transactionManagerProvider == null ? null : transactionManagerProvider.getIfAvailable(),
                entityManagerProvider == null ? null : entityManagerProvider.getIfAvailable(),
                objectMapperProvider == null ? null : objectMapperProvider.getIfAvailable());
    }

    BoardService(
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            TaskWatcherRepository watcherRepository,
            CommentRepository commentRepository,
            AuthApi authApi) {
        this(taskRepository, boardRepository, watcherRepository, commentRepository, null, null, authApi, null, null, null);
    }

    private BoardService(
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            TaskWatcherRepository watcherRepository,
            CommentRepository commentRepository,
            TaskAssigneeReader assigneeReader,
            TaskLinkReader linkReader,
            AuthApi authApi,
            PlatformTransactionManager transactionManager,
            EntityManager entityManager,
            ObjectMapper objectMapper) {
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.watcherRepository = watcherRepository;
        this.commentRepository = commentRepository;
        this.assigneeReader = assigneeReader;
        this.linkReader = linkReader;
        this.authApi = authApi;
        this.entityManager = entityManager;
        this.objectMapper = objectMapper;
        if (transactionManager != null) {
            TransactionTemplate template = new TransactionTemplate(transactionManager);
            template.setReadOnly(true);
            template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
            this.readTx = template;
        } else {
            this.readTx = null;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<TaskSummary> findTasksByProject(UUID projectId) {
        List<TaskEntity> tasks = taskRepository.findActiveByWorkspaceIdInDisplayOrder(projectId);
        if (tasks.isEmpty()) {
            return List.of();
        }
        Map<UUID, List<UUID>> assigneesByTask = assigneeReader == null
                ? Map.of()
                : assigneeReader.assigneeIdsByTaskIds(tasks.stream().map(TaskEntity::getId).toList());
        Set<UUID> blocked = blockedTaskIds(tasks.stream().map(TaskEntity::getId).toList());
        return tasks.stream()
                .map(task -> toSummary(task, TaskAssigneeReader.resolveWithFallback(
                        task.getId(), task.getAssigneeId(), assigneesByTask), blocked.contains(task.getId())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TaskContext> findTaskContext(UUID taskId) {
        return taskRepository.findTaskWithBoard(taskId).map(task -> taskContext(task, loadAssigneeIds(task)));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, TaskContext> findTaskContexts(Set<UUID> taskIds) {
        if (taskIds.size() > 100) throw new IllegalArgumentException("At most 100 task IDs are supported");
        if (taskIds.isEmpty()) return Map.of();
        List<TaskEntity> tasks = taskRepository.findByIdIn(taskIds);
        Map<UUID, List<UUID>> assigneesByTask = assigneeReader == null
                ? Map.of()
                : assigneeReader.assigneeIdsByTaskIds(tasks.stream().map(TaskEntity::getId).toList());
        return tasks.stream().collect(Collectors.toUnmodifiableMap(
                TaskEntity::getId,
                task -> taskContext(task, TaskAssigneeReader.resolveWithFallback(
                        task.getId(), task.getAssigneeId(), assigneesByTask))));
    }

    private static TaskContext taskContext(TaskEntity task, List<UUID> assigneeIds) {
        var board = task.getColumn().getBoard();
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        return new TaskContext(board.getWorkspaceId(), board.getId(), primaryAssigneeId,
                !board.isArchived() && !task.isArchived(), assigneeIds);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<TaskSummary> findTask(UUID taskId) {
        return taskRepository.findTaskWithBoard(taskId).map(task -> toSummary(task, loadAssigneeIds(task),
                blockedTaskIds(List.of(taskId)).contains(taskId)));
    }

    private Set<UUID> blockedTaskIds(List<UUID> taskIds) {
        return linkReader == null ? Set.of() : linkReader.blockedByCountByTaskIds(taskIds).keySet();
    }

    private List<UUID> loadAssigneeIds(TaskEntity task) {
        if (assigneeReader == null) {
            return task.getAssigneeId() == null ? List.of() : List.of(task.getAssigneeId());
        }
        return assigneeReader.assigneeIdsForTask(task.getId(), task.getAssigneeId());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BoardSummary> findBoard(UUID boardId) {
        if (boardId == null) return Optional.empty();
        return boardRepository.findById(boardId).map(board -> new BoardSummary(
                board.getId(),
                board.getWorkspaceId(),
                board.getName(),
                board.getDescription(),
                board.isArchived(),
                board.getCreatedAt(),
                board.getUpdatedAt()));
    }

    /** A stuck candidate read fails after this long instead of holding the caller (the AI scan thread). */
    static final int DEADLINE_CANDIDATES_TIMEOUT_SECONDS = 10;

    @Override
    @Transactional(readOnly = true, timeout = DEADLINE_CANDIDATES_TIMEOUT_SECONDS)
    public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
        if (from == null || to == null || from.isAfter(to)) {
            throw new IllegalArgumentException("A valid due-date range is required");
        }
        if (limit < 1 || limit > MAX_DEADLINE_CANDIDATES) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_DEADLINE_CANDIDATES);
        }
        return taskRepository.findOpenAssignedDueBetween(from, to, PageRequest.of(0, limit)).stream()
                .map(row -> new TaskDeadlineCandidate(row.taskId(), row.workspaceId(), row.assigneeId(),
                        row.dueDate(), ColumnStatusCategory.valueOf(row.statusCategory().name())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> findTaskWatcherIds(UUID taskId) {
        if (taskId == null) {
            return List.of();
        }
        return watcherRepository.findWatcherUserIdsByTaskId(taskId);
    }

    @Override
    public Optional<TaskCommentThread> findTaskCommentThread(UUID workspaceId, UUID taskId, int maxComments) {
        if (workspaceId == null || taskId == null) {
            return Optional.empty();
        }
        int boundedLimit = Math.clamp(maxComments, 1, TaskCommentThread.MAX_COMMENTS);
        Optional<ThreadSnapshot> snapshotOpt = readTx != null
                ? readTx.execute(ignored -> loadThreadSnapshot(workspaceId, taskId, boundedLimit))
                : loadThreadSnapshot(workspaceId, taskId, boundedLimit);
        if (snapshotOpt == null || snapshotOpt.isEmpty()) {
            return Optional.empty();
        }
        ThreadSnapshot snapshot = snapshotOpt.get();
        Map<UUID, UserSummary> resolvedAuthors = resolveAuthorsOutsideTx(snapshot.comments());
        List<TaskCommentExcerpt> excerpts = snapshot.comments().stream()
                .map(row -> new TaskCommentExcerpt(
                        row.id(),
                        resolveAuthorDisplayName(row.authorId(), resolvedAuthors),
                        row.content(),
                        row.createdAt()))
                .toList();
        boolean truncated = snapshot.totalCommentCount() > excerpts.size();
        return Optional.of(new TaskCommentThread(
                snapshot.taskId(),
                snapshot.workspaceId(),
                snapshot.boardId(),
                snapshot.title(),
                snapshot.description(),
                snapshot.status(),
                snapshot.active(),
                snapshot.totalCommentCount(),
                truncated,
                excerpts));
    }

    private Optional<ThreadSnapshot> loadThreadSnapshot(UUID workspaceId, UUID taskId, int limit) {
        Optional<TaskEntity> taskOpt = taskRepository.findTaskWithBoard(taskId);
        if (taskOpt.isEmpty()) {
            return Optional.empty();
        }
        TaskEntity task = taskOpt.get();
        BoardEntity board = task.getColumn().getBoard();
        if (!workspaceId.equals(board.getWorkspaceId())) {
            return Optional.empty();
        }
        boolean active = !board.isArchived() && !task.isArchived();
        if (!active) {
            return Optional.of(new ThreadSnapshot(
                    task.getId(),
                    board.getWorkspaceId(),
                    board.getId(),
                    task.getTitle(),
                    task.getDescription(),
                    task.getColumn().getStatusCategory().name(),
                    false,
                    0,
                    List.of()));
        }
        Page<CommentEntity> page = commentRepository.findAllByTask_Id(
                taskId, PageRequest.of(0, limit, NEWEST_COMMENTS_FIRST));
        List<CommentRow> rows = page.getContent().stream()
                .map(comment -> new CommentRow(
                        comment.getId(),
                        comment.getAuthorId(),
                        comment.getContent(),
                        comment.getCreatedAt()))
                .toList();
        int totalCount = (int) Math.min(page.getTotalElements(), Integer.MAX_VALUE);
        return Optional.of(new ThreadSnapshot(
                task.getId(),
                board.getWorkspaceId(),
                board.getId(),
                task.getTitle(),
                task.getDescription(),
                task.getColumn().getStatusCategory().name(),
                true,
                totalCount,
                rows));
    }

    private Map<UUID, UserSummary> resolveAuthorsOutsideTx(List<CommentRow> comments) {
        if (comments.isEmpty() || authApi == null) {
            return Map.of();
        }
        Set<UUID> authorIds = new LinkedHashSet<>();
        for (CommentRow comment : comments) {
            UUID authorId = comment.authorId();
            if (authorId != null && !DeletedUser.ID.equals(authorId)) {
                authorIds.add(authorId);
            }
        }
        if (authorIds.isEmpty()) {
            return Map.of();
        }
        try {
            Map<UUID, UserSummary> users = authApi.findUsers(authorIds);
            return users == null ? Map.of() : users;
        } catch (RuntimeException exception) {
            log.warn("Comment author display-name lookup failed; falling back to generic label exceptionType={}",
                    exception.getClass().getSimpleName());
            return Map.of();
        }
    }

    private static String resolveAuthorDisplayName(UUID authorId, Map<UUID, UserSummary> resolvedAuthors) {
        if (DeletedUser.ID.equals(authorId)) {
            return DeletedUser.DISPLAY_NAME;
        }
        if (authorId == null) {
            return FALLBACK_AUTHOR_DISPLAY_NAME;
        }
        UserSummary summary = resolvedAuthors.get(authorId);
        if (summary != null && StringUtils.hasText(summary.displayName())) {
            String candidate = summary.displayName().strip();
            // D2: never forward email-shaped display names (including email fallbacks) to AI prompts.
            if (!looksLikeEmail(candidate)) {
                return candidate;
            }
        }
        return FALLBACK_AUTHOR_DISPLAY_NAME;
    }

    private static boolean looksLikeEmail(String value) {
        return value.indexOf('@') >= 0;
    }

    @Override
    @Transactional(readOnly = true)
    public WorkspaceAuditSlice findWorkspaceAuditSlice(WorkspaceAuditSliceQuery query) {
        Objects.requireNonNull(query, "query must not be null");
        if (entityManager == null) {
            throw new IllegalStateException("EntityManager is required for findWorkspaceAuditSlice");
        }
        BoardWorkspaceAuditProjector.RawActionKey rawAction = null;
        if (query.action() != null) {
            rawAction = BoardWorkspaceAuditProjector.toRawKey(query.action()).orElse(null);
            if (rawAction == null) {
                return WorkspaceAuditSlice.empty();
            }
        }

        CriteriaBuilder cb = entityManager.getCriteriaBuilder();
        CriteriaQuery<BoardAuditEntity> cq = cb.createQuery(BoardAuditEntity.class);
        Root<BoardAuditEntity> root = cq.from(BoardAuditEntity.class);

        List<Predicate> predicates = new ArrayList<>();
        predicates.add(cb.equal(root.get("workspaceId"), query.workspaceId()));
        predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), query.cutoff()));
        if (query.from() != null) {
            predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), query.from()));
        }
        if (query.to() != null) {
            predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), query.to()));
        }
        if (query.actorId() != null) {
            predicates.add(cb.equal(root.get("actorId"), query.actorId()));
        }
        if (rawAction != null) {
            predicates.add(cb.equal(root.get("resourceType"), rawAction.resourceType()));
            predicates.add(cb.equal(root.get("action"), rawAction.action()));
            if (rawAction.commentOperation() == null) {
                predicates.add(cb.isNull(root.get("commentOperation")));
            } else {
                predicates.add(cb.equal(root.get("commentOperation"), rawAction.commentOperation()));
            }
        }
        if (query.beforeOccurredAt() != null && query.beforeLocalId() != null) {
            predicates.add(cb.or(
                    cb.lessThan(root.get("createdAt"), query.beforeOccurredAt()),
                    cb.and(
                            cb.equal(root.get("createdAt"), query.beforeOccurredAt()),
                            cb.lessThan(root.get("id"), query.beforeLocalId()))));
        }

        cq.where(predicates.toArray(Predicate[]::new));
        cq.orderBy(cb.desc(root.get("createdAt")), cb.desc(root.get("id")));

        List<BoardAuditEntity> rows = entityManager.createQuery(cq)
                .setMaxResults(query.limit() + 1)
                .getResultList();

        boolean hasMore = rows.size() > query.limit();
        List<BoardAuditEntity> bounded = hasMore ? rows.subList(0, query.limit()) : rows;
        List<BoardAuditProjectionItem> items = new ArrayList<>(bounded.size());
        for (BoardAuditEntity row : bounded) {
            BoardWorkspaceAuditProjector.project(row, objectMapper).ifPresent(items::add);
        }
        return new WorkspaceAuditSlice(items, hasMore);
    }

    private TaskSummary toSummary(TaskEntity task, List<UUID> assigneeIds, boolean blocked) {
        UUID workspaceId = task.getColumn().getBoard().getWorkspaceId();
        String status = task.getColumn().getStatusCategory().name();
        UUID primaryAssigneeId = assigneeIds.isEmpty() ? null : assigneeIds.get(0);
        return new TaskSummary(
                task.getId(),
                workspaceId,
                task.getTitle(),
                status,
                primaryAssigneeId,
                task.getDueDate() == null ? null : task.getDueDate().atZone(ZoneOffset.UTC).toLocalDate(),
                assigneeIds,
                task.getPriority() == null ? null
                        : io.devflow.board.api.TaskPriority.valueOf(task.getPriority().name()),
                blocked);
    }

    private record CommentRow(UUID id, UUID authorId, String content, Instant createdAt) {}

    private record ThreadSnapshot(
            UUID taskId,
            UUID workspaceId,
            UUID boardId,
            String title,
            String description,
            String status,
            boolean active,
            int totalCommentCount,
            List<CommentRow> comments) {}
}
