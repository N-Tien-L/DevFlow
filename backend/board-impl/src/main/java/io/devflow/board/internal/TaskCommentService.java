package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.CreateTaskCommentRequest;
import io.devflow.board.api.UpdateTaskCommentRequest;
import io.devflow.board.api.TaskCommentPageResponse;
import io.devflow.board.api.TaskCommentResponse;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import org.jsoup.safety.Safelist;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read and write access to Board-owned task comments. */
@Service
public class TaskCommentService {

    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_CONTENT_CODE_POINTS = 5_000;
    private final CommentRepository commentRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final BoardTaskMutationMetrics mutationMetrics;
    private final AuthApi authApi;
    private final Clock clock;

    public TaskCommentService(CommentRepository commentRepository, TaskRepository taskRepository,
            BoardRepository boardRepository, AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService, BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher, BoardTaskMutationMetrics mutationMetrics,
            AuthApi authApi, ObjectProvider<Clock> clockProvider) {
        this.commentRepository = commentRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.mutationMetrics = mutationMetrics;
        this.authApi = authApi;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true)
    public TaskCommentPageResponse list(UUID taskId, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw BoardApiException.badRequest("INVALID_PAGE", "page must be non-negative and size must be 1..100.");
        }
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = task.getColumn().getBoard();
        requireMember(actorProvider.requireUserId(), board.getWorkspaceId());
        Page<CommentEntity> result = commentRepository.findAllByTask_Id(taskId,
                PageRequest.of(page, size, Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"))));
        return new TaskCommentPageResponse(result.getContent().stream().map(this::toResponse).toList(),
                result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    @Transactional
    public TaskCommentResponse create(UUID taskId, CreateTaskCommentRequest request) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = lockAccessibleTask(taskId, actorId);
        BoardEntity board = task.getColumn().getBoard();
        requireWritableTask(task);
        CommentEntity saved = commentRepository.saveAndFlush(new CommentEntity(task, actorId,
                cleanContent(request == null ? null : request.content())));
        auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("comments"));
        publishCommentChange(task, actorId);
        return toResponse(saved);
    }

    @Transactional(timeout = 6)
    public TaskCommentResponse edit(UUID taskId, UUID commentId, String ifMatch, UpdateTaskCommentRequest request) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = lockAccessibleTask(taskId, actorId);
        CommentEntity comment = scopedComment(taskId, commentId);
        requireWritableTask(task);
        if (!actorId.equals(comment.getAuthorId())) {
            throw BoardApiException.commentForbidden();
        }
        requireVersion(commentId, comment.getVersion(), ifMatch);
        String content = cleanContent(request.content());
        if (content.equals(comment.getContent())) {
            mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.EDIT, BoardTaskMutationMetrics.Outcome.NO_OP);
            return toResponse(comment);
        }
        comment.edit(content, clock.instant().truncatedTo(ChronoUnit.MICROS));
        commentRepository.flush();
        recordCommentChange(task, commentId, actorId, "EDIT");
        mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.EDIT, BoardTaskMutationMetrics.Outcome.CHANGED);
        return toResponse(comment);
    }

    @Transactional(timeout = 6)
    public void delete(UUID taskId, UUID commentId, String ifMatch) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = lockAccessibleTask(taskId, actorId);
        var target = commentRepository.findDeletionTargetByIdAndTask_Id(commentId, taskId)
                .orElseThrow(BoardApiException::notFound);
        requireWritableTask(task);
        if (!actorId.equals(target.getAuthorId())) {
            requireModerator(actorId, task.getColumn().getBoard().getWorkspaceId());
        }
        requireVersion(commentId, target.getVersion(), ifMatch);
        if (commentRepository.deleteScopedVersion(taskId, commentId, target.getVersion()) != 1) {
            throw BoardApiException.commentChanged();
        }
        recordCommentChange(task, commentId, actorId, "DELETE");
        mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.DELETE, BoardTaskMutationMetrics.Outcome.CHANGED);
    }

    private TaskEntity lockAccessibleTask(UUID taskId, UUID actorId) {
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);
        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, board.getWorkspaceId());
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) throw BoardApiException.notFound();
        return task;
    }

    private static void requireWritableTask(TaskEntity task) {
        if (task.getColumn().getBoard().isArchived()) throw BoardApiException.boardArchived();
        TaskManagementService.requireActiveTask(task);
    }

    private CommentEntity scopedComment(UUID taskId, UUID commentId) {
        return commentRepository.findByIdAndTask_Id(commentId, taskId).orElseThrow(BoardApiException::notFound);
    }

    private void requireModerator(UUID actorId, UUID workspaceId) {
        List<WorkspaceSummary> memberships;
        try {
            memberships = authApi.findWorkspacesForUser(actorId);
        } catch (RuntimeException exception) {
            throw BoardApiException.unavailable();
        }
        if (memberships == null) {
            throw BoardApiException.unavailable();
        }
        WorkspaceSummary membership = memberships.stream().filter(item -> workspaceId.equals(item.id()))
                .findFirst().orElseThrow(BoardApiException::notFound);
        if (!"ADMIN".equals(membership.role()) && !"OWNER".equals(membership.role())) {
            throw BoardApiException.commentForbidden();
        }
    }

    private static void requireVersion(UUID commentId, long version, String ifMatch) {
        if (version != BoardEntityTag.require(ifMatch, "comment", commentId)) {
            throw BoardApiException.commentChanged();
        }
    }

    private static String cleanContent(String raw) {
        if (raw == null) {
            throw BoardApiException.badRequest("COMMENT_REQUIRED", "Comment content is required.");
        }
        String content = Jsoup.clean(raw, Safelist.none()).strip();
        boolean hasVisibleText = Parser.unescapeEntities(content, false).codePoints()
                .anyMatch(point -> !Character.isWhitespace(point) && !Character.isSpaceChar(point)
                        && !Character.isISOControl(point) && Character.getType(point) != Character.FORMAT);
        if (!hasVisibleText) {
            throw BoardApiException.badRequest("COMMENT_REQUIRED", "Comment content must contain visible text.");
        }
        if (content.codePointCount(0, content.length()) > MAX_CONTENT_CODE_POINTS) {
            throw BoardApiException.badRequest("COMMENT_TOO_LONG", "Comment content exceeds 5000 characters.");
        }
        return content;
    }

    private void recordCommentChange(TaskEntity task, UUID commentId, UUID actorId, String operation) {
        auditService.recordComment(actorId, task.getId(), task.getColumn().getBoard().getWorkspaceId(),
                commentId, operation);
        publishCommentChange(task, actorId);
    }

    private void publishCommentChange(TaskEntity task, UUID actorId) {
        UUID columnId = task.getColumn().getId();
        realtimePublisher.publish(task.getColumn().getBoard().getId(), BoardMutationType.CARD_UPDATED,
                new BoardMutationData(task.getId(), columnId, null, null, null, task.getPosition(),
                        List.of(columnId), List.of("comments"), List.of(BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) throw BoardApiException.notFound();
    }

    private TaskCommentResponse toResponse(CommentEntity comment) {
        return new TaskCommentResponse(comment.getId(), comment.getTask().getId(), comment.getAuthorId(),
                comment.getContent(), comment.getCreatedAt(), comment.getUpdatedAt(), comment.getEditedAt(),
                comment.getVersion());
    }
}
