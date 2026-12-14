package io.devflow.board.internal;

import io.devflow.board.api.AddCommentReactionRequest;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.CommentReactionEmoji;
import io.devflow.board.api.CommentReactionSummary;
import io.devflow.board.api.CommentReactionsResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.TaskCommentReactionEntity;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.CommentReactionAggregateRow;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Add, remove, and batch-aggregate allowlisted emoji reactions on task comments (T-077). */
@Service
public class TaskCommentReactionService {

    private static final Logger log = LoggerFactory.getLogger(TaskCommentReactionService.class);
    private static final String INVALID_EMOJI_DETAIL =
            "emoji must be one of THUMBS_UP, HEART, LAUGH, HOORAY, ROCKET, EYES.";

    private final TaskCommentReactionRepository reactionRepository;
    private final CommentRepository commentRepository;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardRealtimePublisher realtimePublisher;
    private final EntityManager entityManager;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    public TaskCommentReactionService(
            TaskCommentReactionRepository reactionRepository,
            CommentRepository commentRepository,
            TaskRepository taskRepository,
            BoardRepository boardRepository,
            AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService,
            BoardRealtimePublisher realtimePublisher,
            EntityManager entityManager,
            ObjectProvider<MeterRegistry> meterRegistryProvider) {
        this.reactionRepository = reactionRepository;
        this.commentRepository = commentRepository;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.realtimePublisher = realtimePublisher;
        this.entityManager = entityManager;
        this.meterRegistryProvider = meterRegistryProvider;
    }

    public record MutationResult(CommentReactionsResponse response, boolean created) {
    }

    @Transactional(timeout = 6)
    public MutationResult addReaction(UUID taskId, UUID commentId, AddCommentReactionRequest request) {
        String outcome = "error";
        try {
            UUID actorId = actorProvider.requireUserId();
            if (request == null || request.emoji() == null) {
                outcome = "invalid";
                throw BoardApiException.badRequest("INVALID_REACTION_EMOJI", INVALID_EMOJI_DETAIL);
            }
            CommentReactionEmoji emoji = request.emoji();
            ScopedTarget target = lockWritableComment(taskId, commentId, actorId);
            boolean created = false;
            if (!reactionRepository.existsByCommentIdAndUserIdAndEmoji(commentId, actorId, emoji)) {
                reactionRepository.saveAndFlush(new TaskCommentReactionEntity(commentId, actorId, emoji));
                publishReactionChange(target.task(), actorId);
                created = true;
                outcome = "added";
            } else {
                outcome = "noop";
            }
            List<CommentReactionSummary> summary = reactionsForComment(commentId, actorId);
            log.info("Comment reaction mutation action=add outcome={} taskId={} commentId={} actorId={} emoji={}",
                    outcome, taskId, commentId, actorId, emoji);
            return new MutationResult(new CommentReactionsResponse(taskId, commentId, summary), created);
        } catch (BoardApiException exception) {
            outcome = outcomeFor(exception);
            throw exception;
        } finally {
            recordMetric("add", outcome);
        }
    }

    @Transactional(timeout = 6)
    public CommentReactionsResponse removeReaction(UUID taskId, UUID commentId, String emojiRaw) {
        String outcome = "error";
        try {
            UUID actorId = actorProvider.requireUserId();
            CommentReactionEmoji emoji = parseEmojiPathParam(emojiRaw);
            ScopedTarget target = lockWritableComment(taskId, commentId, actorId);
            int deleted = reactionRepository.deleteByCommentIdAndUserIdAndEmoji(commentId, actorId, emoji);
            if (deleted > 0) {
                publishReactionChange(target.task(), actorId);
                outcome = "removed";
            } else {
                outcome = "noop";
            }
            List<CommentReactionSummary> summary = reactionsForComment(commentId, actorId);
            log.info("Comment reaction mutation action=remove outcome={} taskId={} commentId={} actorId={} emoji={}",
                    outcome, taskId, commentId, actorId, emoji);
            return new CommentReactionsResponse(taskId, commentId, summary);
        } catch (BoardApiException exception) {
            outcome = outcomeFor(exception);
            throw exception;
        } finally {
            recordMetric("remove", outcome);
        }
    }

    /** Batch-aggregates reactions for a page of comments in a single SQL query (zero N+1). */
    Map<UUID, List<CommentReactionSummary>> reactionsByCommentIds(Collection<UUID> commentIds, UUID viewerId) {
        if (commentIds == null || commentIds.isEmpty()) {
            return Map.of();
        }
        List<CommentReactionAggregateRow> rows = reactionRepository.aggregateByCommentIds(commentIds, viewerId);
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<CommentReactionSummary>> grouped = new HashMap<>();
        for (CommentReactionAggregateRow row : rows) {
            grouped.computeIfAbsent(row.commentId(), ignored -> new ArrayList<>())
                    .add(new CommentReactionSummary(row.emoji(), row.count(), row.viewerCount() > 0));
        }
        for (List<CommentReactionSummary> list : grouped.values()) {
            list.sort(Comparator.comparingInt(item -> item.emoji().ordinal()));
        }
        return grouped;
    }

    private List<CommentReactionSummary> reactionsForComment(UUID commentId, UUID viewerId) {
        return reactionsByCommentIds(List.of(commentId), viewerId).getOrDefault(commentId, List.of());
    }

    private ScopedTarget lockWritableComment(UUID taskId, UUID commentId, UUID actorId) {
        UUID boardId = taskRepository.findBoardIdByTaskId(taskId).orElseThrow(BoardApiException::notFound);
        UUID workspaceId = boardRepository.findWorkspaceIdByBoardId(boardId).orElseThrow(BoardApiException::notFound);
        requireMember(actorId, workspaceId);

        BoardEntity board = boardRepository.findByIdForUpdate(boardId).orElseThrow(BoardApiException::notFound);
        entityManager.refresh(board);
        requireMember(actorId, board.getWorkspaceId());

        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        if (!task.getColumn().getBoard().getId().equals(boardId)) {
            throw BoardApiException.notFound();
        }
        CommentEntity comment = commentRepository.findByIdAndTask_Id(commentId, taskId)
                .orElseThrow(BoardApiException::notFound);
        if (board.isArchived()) {
            throw BoardApiException.boardArchived();
        }
        TaskManagementService.requireActiveTask(task);
        return new ScopedTarget(task, comment);
    }

    private void requireMember(UUID actorId, UUID workspaceId) {
        if (!permissionService.isMember(actorId, workspaceId)) {
            throw BoardApiException.notFound();
        }
    }

    private void publishReactionChange(TaskEntity task, UUID actorId) {
        UUID columnId = task.getColumn().getId();
        realtimePublisher.publish(
                task.getColumn().getBoard().getId(),
                BoardMutationType.CARD_UPDATED,
                new BoardMutationData(
                        task.getId(),
                        columnId,
                        null,
                        null,
                        null,
                        task.getPosition(),
                        List.of(columnId),
                        List.of("commentReactions"),
                        List.of(BoardRefreshTarget.TASK_DETAIL)),
                actorId);
    }

    private static CommentReactionEmoji parseEmojiPathParam(String raw) {
        if (raw == null || raw.isBlank()) {
            throw BoardApiException.badRequest("INVALID_REACTION_EMOJI", INVALID_EMOJI_DETAIL);
        }
        try {
            return CommentReactionEmoji.valueOf(raw);
        } catch (IllegalArgumentException invalid) {
            throw BoardApiException.badRequest("INVALID_REACTION_EMOJI", INVALID_EMOJI_DETAIL);
        }
    }

    private static String outcomeFor(BoardApiException exception) {
        return switch (exception.status().value()) {
            case 400 -> "invalid";
            case 401, 403, 404 -> "denied";
            case 409 -> "conflict";
            case 429 -> "rate_limited";
            default -> "error";
        };
    }

    private void recordMetric(String action, String outcome) {
        try {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("devflow.board.comment_reactions", "action", action, "outcome", outcome).increment();
            }
        } catch (RuntimeException exception) {
            log.warn("Comment reaction metric failed action={} exceptionType={}",
                    action, exception.getClass().getSimpleName());
        }
    }

    private record ScopedTarget(TaskEntity task, CommentEntity comment) {
    }
}
