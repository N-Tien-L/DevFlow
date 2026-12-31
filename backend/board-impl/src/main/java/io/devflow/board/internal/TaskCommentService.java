package io.devflow.board.internal;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.board.api.CommentReactionSummary;
import io.devflow.board.api.CreateTaskCommentRequest;
import io.devflow.board.api.UpdateTaskCommentRequest;
import io.devflow.board.api.BoardMutationData;
import io.devflow.board.api.BoardMutationType;
import io.devflow.board.api.BoardRefreshTarget;
import io.devflow.board.api.TaskAttachmentResponse;
import io.devflow.board.api.TaskCommentMention;
import io.devflow.board.api.TaskCommentPageResponse;
import io.devflow.board.api.TaskCommentResponse;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.CommentMentionEntity;
import io.devflow.board.internal.entity.TaskAttachmentEntity;
import io.devflow.board.internal.entity.TaskAttachmentStatus;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.CommentMentionRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskAttachmentRepository;
import io.devflow.board.internal.repository.TaskCommentReactionRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.storage.AttachmentContentValidator;
import io.devflow.common.event.TaskCommentedEvent;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read and write access to Board-owned task comments. */
@Service
public class TaskCommentService {

    private static final Logger log = LoggerFactory.getLogger(TaskCommentService.class);
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_CONTENT_CODE_POINTS = 5_000;
    private static final int MAX_MENTIONS = 10;
    private static final int MAX_ATTACHMENTS = 10;
    private final CommentRepository commentRepository;
    private final CommentMentionRepository mentionRepository;
    private final TaskCommentReactionRepository reactionRepository;
    private final TaskCommentReactionService reactionService;
    private final TaskRepository taskRepository;
    private final BoardRepository boardRepository;
    private final AuthenticatedActorProvider actorProvider;
    private final WorkspaceMembershipPermissionService permissionService;
    private final BoardAuditService auditService;
    private final BoardRealtimePublisher realtimePublisher;
    private final TaskEventPublisher eventPublisher;
    private final BoardTaskMutationMetrics mutationMetrics;
    private final AuthApi authApi;
    private final TaskAttachmentRepository attachmentRepository;
    private final AttachmentContentValidator contentValidator;
    private final AttachmentDeletionWorker deletionWorker;
    private final Clock clock;

    public TaskCommentService(CommentRepository commentRepository, CommentMentionRepository mentionRepository,
            TaskCommentReactionRepository reactionRepository, TaskCommentReactionService reactionService,
            TaskRepository taskRepository, BoardRepository boardRepository, AuthenticatedActorProvider actorProvider,
            WorkspaceMembershipPermissionService permissionService, BoardAuditService auditService,
            BoardRealtimePublisher realtimePublisher, TaskEventPublisher eventPublisher,
            BoardTaskMutationMetrics mutationMetrics, AuthApi authApi,
            TaskAttachmentRepository attachmentRepository, AttachmentContentValidator contentValidator,
            AttachmentDeletionWorker deletionWorker, ObjectProvider<Clock> clockProvider) {
        this.commentRepository = commentRepository;
        this.mentionRepository = mentionRepository;
        this.reactionRepository = reactionRepository;
        this.reactionService = reactionService;
        this.taskRepository = taskRepository;
        this.boardRepository = boardRepository;
        this.actorProvider = actorProvider;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.realtimePublisher = realtimePublisher;
        this.eventPublisher = eventPublisher;
        this.mutationMetrics = mutationMetrics;
        this.authApi = authApi;
        this.attachmentRepository = attachmentRepository;
        this.contentValidator = contentValidator;
        this.deletionWorker = deletionWorker;
        this.clock = clockProvider.getIfAvailable(Clock::systemUTC);
    }

    @Transactional(readOnly = true)
    public TaskCommentPageResponse list(UUID taskId, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw BoardApiException.badRequest("INVALID_PAGE", "page must be non-negative and size must be 1..100.");
        }
        TaskEntity task = taskRepository.findTaskWithBoard(taskId).orElseThrow(BoardApiException::notFound);
        BoardEntity board = task.getColumn().getBoard();
        UUID actorId = actorProvider.requireUserId();
        requireMember(actorId, board.getWorkspaceId());
        Page<CommentEntity> result = commentRepository.findAllByTask_Id(taskId,
                PageRequest.of(page, size, Sort.by(Sort.Order.asc("createdAt"), Sort.Order.asc("id"))));
        Map<UUID, List<CommentMentionEntity>> mentionsByComment = mentionsFor(result.getContent());
        List<UUID> commentIds = result.getContent().stream().map(CommentEntity::getId).toList();
        Map<UUID, List<CommentReactionSummary>> reactionsByComment =
                reactionService.reactionsByCommentIds(commentIds, actorId);
        Map<UUID, List<TaskAttachmentResponse>> filesByComment = attachmentsByCommentIds(commentIds);
        return new TaskCommentPageResponse(result.getContent().stream()
                .map(comment -> toResponse(
                        comment,
                        mentionsByComment.getOrDefault(comment.getId(), List.of()),
                        reactionsByComment.getOrDefault(comment.getId(), List.of()),
                        filesByComment.getOrDefault(comment.getId(), List.of())))
                .toList(), result.getNumber(), result.getSize(), result.getTotalElements(),
                result.getTotalPages());
    }

    @Transactional
    public TaskCommentResponse create(UUID taskId, CreateTaskCommentRequest request) {
        UUID actorId = actorProvider.requireUserId();
        TaskEntity task = lockAccessibleTask(taskId, actorId);
        BoardEntity board = task.getColumn().getBoard();
        requireWritableTask(task);
        List<UUID> attachmentIds = requireAttachmentIds(request == null ? null : request.attachmentIds());
        String content = attachmentIds.isEmpty()
                ? cleanContent(request == null ? null : request.content())
                : cleanCaption(request.content());
        List<ValidatedMention> validatedMentions = validateMentions(content,
                request == null ? null : request.mentions(), board.getWorkspaceId());
        CommentEntity saved = commentRepository.saveAndFlush(new CommentEntity(task, actorId, content));
        for (ValidatedMention mention : validatedMentions) {
            saved.addMention(new CommentMentionEntity(mention.userId(), mention.start(), mention.end()));
        }
        commentRepository.saveAndFlush(saved);
        // Same transaction as the comment: a file that cannot be linked takes the comment with it.
        if (!attachmentIds.isEmpty() && attachmentRepository.linkToComment(saved.getId(), taskId, actorId,
                attachmentIds) != attachmentIds.size()) {
            throw invalidAttachment();
        }
        auditService.record(actorId, "UPDATE", "TASK", taskId, board.getWorkspaceId(), List.of("comments"));
        publishCommentChange(task, actorId);
        eventPublisher.publishCommented(taskId, board.getId(), board.getWorkspaceId(), task.getTaskKey(),
                saved.getId(), actorId, task.getAssigneeId(),
                validatedMentions.stream().map(ValidatedMention::userId).toList(),
                TaskCommentedEvent.excerptOf(content.isEmpty() ? TaskCommentResponse.FILES_ONLY_TEXT : content));
        return toResponse(saved, saved.getMentions(), List.of(),
                attachmentsByCommentIds(List.of(saved.getId())).getOrDefault(saved.getId(), List.of()));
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
        List<CommentReactionSummary> existingReactions = reactionService
                .reactionsByCommentIds(List.of(commentId), actorId)
                .getOrDefault(commentId, List.of());
        if (content.equals(comment.getContent())) {
            mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.EDIT, BoardTaskMutationMetrics.Outcome.NO_OP);
            return toResponse(comment, comment.getMentions(), existingReactions, filesOf(commentId));
        }
        comment.edit(content, clock.instant().truncatedTo(ChronoUnit.MICROS));
        mentionRepository.deleteByCommentId(commentId);
        commentRepository.flush();
        recordCommentChange(task, commentId, actorId, "EDIT");
        mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.EDIT, BoardTaskMutationMetrics.Outcome.CHANGED);
        return toResponse(comment, List.of(), existingReactions, filesOf(commentId));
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
        deleteFiles(task, commentId, actorId);
        reactionRepository.deleteByCommentId(commentId);
        mentionRepository.deleteByCommentId(commentId);
        if (commentRepository.deleteScopedVersion(taskId, commentId, target.getVersion()) != 1) {
            throw BoardApiException.commentChanged();
        }
        recordCommentChange(task, commentId, actorId, "DELETE");
        mutationMetrics.afterCommit(BoardTaskMutationMetrics.Operation.DELETE, BoardTaskMutationMetrics.Outcome.CHANGED);
    }

    /** The files of a comment go with it. Their rows carry the quota, and the worker removes the objects. */
    private void deleteFiles(TaskEntity task, UUID commentId, UUID actorId) {
        List<TaskAttachmentEntity> files = attachmentRepository.findAllByCommentId(commentId);
        if (files.isEmpty()) return;
        files.forEach(file -> deletionWorker.enqueueObject(file.getObjectKey(), file.getWorkspaceId()));
        attachmentRepository.deleteByIdIn(files.stream().map(TaskAttachmentEntity::getId).toList());
        UUID columnId = task.getColumn().getId();
        realtimePublisher.publish(task.getColumn().getBoard().getId(), BoardMutationType.CARD_ATTACHMENTS_CHANGED,
                new BoardMutationData(task.getId(), columnId, null, null, null, null, List.of(columnId),
                        List.of("attachments"),
                        List.of(BoardRefreshTarget.TASK_LISTS, BoardRefreshTarget.TASK_DETAIL)), actorId);
    }

    private List<TaskAttachmentResponse> filesOf(UUID commentId) {
        return attachmentsByCommentIds(List.of(commentId)).getOrDefault(commentId, List.of());
    }

    /** One query for a page of comments. */
    private Map<UUID, List<TaskAttachmentResponse>> attachmentsByCommentIds(List<UUID> commentIds) {
        if (commentIds.isEmpty()) return Map.of();
        return attachmentRepository
                .findAllByCommentIdInAndStatusOrderByCreatedAtAscIdAsc(commentIds, TaskAttachmentStatus.READY)
                .stream()
                .map(file -> TaskAttachmentService.toResponse(file, contentValidator))
                .collect(Collectors.groupingBy(TaskAttachmentResponse::commentId));
    }

    private static List<UUID> requireAttachmentIds(List<UUID> requested) {
        if (requested == null || requested.isEmpty()) return List.of();
        if (requested.size() > MAX_ATTACHMENTS || requested.stream().anyMatch(java.util.Objects::isNull)
                || requested.stream().distinct().count() != requested.size()) {
            throw invalidAttachment();
        }
        return List.copyOf(requested);
    }

    private static BoardApiException invalidAttachment() {
        return BoardApiException.badRequest("COMMENT_ATTACHMENT_INVALID",
                "A comment holds at most ten files that you uploaded to this task and that no other comment holds.");
    }

    /** The text beside files may be blank, which is stored as empty. */
    private static String cleanCaption(String raw) {
        if (raw == null) return "";
        return PlainText.hasVisibleText(PlainText.multiLine(raw)) ? cleanContent(raw) : "";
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
        String content = PlainText.multiLine(raw);
        boolean hasVisibleText = PlainText.hasVisibleText(content);
        if (!hasVisibleText) {
            throw BoardApiException.badRequest("COMMENT_REQUIRED", "Comment content must contain visible text.");
        }
        if (content.codePointCount(0, content.length()) > MAX_CONTENT_CODE_POINTS) {
            throw BoardApiException.badRequest("COMMENT_TOO_LONG", "Comment content exceeds 5000 characters.");
        }
        return content;
    }

    private List<ValidatedMention> validateMentions(String content,
            List<CreateTaskCommentRequest.MentionSelection> requested, UUID workspaceId) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        if (requested.size() > MAX_MENTIONS) {
            log.warn("Rejected comment with too many mention selections count={}", requested.size());
            throw BoardApiException.badRequest("INVALID_MENTION",
                    "A comment may mention at most 10 distinct workspace members.");
        }
        Set<UUID> userIds = new HashSet<>();
        List<ValidatedMention> ranges = new ArrayList<>(requested.size());
        for (CreateTaskCommentRequest.MentionSelection selection : requested) {
            if (selection == null || selection.userId() == null) {
                throw invalidMention();
            }
            if (!userIds.add(selection.userId())) {
                throw invalidMention();
            }
            ranges.add(new ValidatedMention(selection.userId(), selection.start(), selection.end()));
        }
        ranges.sort(Comparator.comparingInt(ValidatedMention::start));
        int previousEnd = -1;
        for (ValidatedMention range : ranges) {
            if (!isWellFormed(content, range, previousEnd)) {
                throw invalidMention();
            }
            previousEnd = range.end();
        }
        for (ValidatedMention range : ranges) {
            if (!isCurrentMember(range.userId(), workspaceId)) {
                throw invalidMention();
            }
        }
        return List.copyOf(ranges);
    }

    private static boolean isWellFormed(String content, ValidatedMention range, int previousEnd) {
        int start = range.start();
        int end = range.end();
        if (start < 0 || end > content.length() || end <= start + 1 || start < previousEnd) {
            return false;
        }
        if (content.charAt(start) != '@') {
            return false;
        }
        // Must be a word-boundary token: start of the text or preceded by whitespace.
        if (start > 0 && !Character.isWhitespace(content.charAt(start - 1))) {
            return false;
        }
        // UTF-16 offsets must not split a surrogate pair.
        if (Character.isLowSurrogate(content.charAt(start))
                || Character.isHighSurrogate(content.charAt(end - 1))) {
            return false;
        }
        // The token must not span whitespace or contain another '@' (no prose or nested tokens).
        for (int index = start + 1; index < end; index++) {
            char current = content.charAt(index);
            if (Character.isWhitespace(current) || current == '@') {
                return false;
            }
        }
        // The token must end at the text boundary, whitespace, or non-word punctuation; a nested '@' is not a token end.
        if (end < content.length()) {
            char next = content.charAt(end);
            if (Character.isLetterOrDigit(next) || next == '_' || next == '@') {
                return false;
            }
        }
        return true;
    }

    private boolean isCurrentMember(UUID userId, UUID workspaceId) {
        boolean member;
        try {
            member = authApi.isWorkspaceMember(userId, workspaceId);
        } catch (RuntimeException exception) {
            log.error("Mention workspace membership check failed; exceptionType={}",
                    exception.getClass().getSimpleName());
            throw BoardApiException.unavailable();
        }
        return member;
    }

    private static BoardApiException invalidMention() {
        return BoardApiException.badRequest("INVALID_MENTION",
                "One or more mentions are invalid or not members of this workspace.");
    }

    private Map<UUID, List<CommentMentionEntity>> mentionsFor(List<CommentEntity> comments) {
        List<UUID> commentIds = comments.stream().map(CommentEntity::getId).toList();
        if (commentIds.isEmpty()) {
            return Map.of();
        }
        return mentionRepository.findAllByComment_IdIn(commentIds).stream()
                .collect(Collectors.groupingBy(mention -> mention.getComment().getId(),
                        Collectors.mapping(Function.identity(), Collectors.toList())));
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

    private TaskCommentResponse toResponse(
            CommentEntity comment,
            List<CommentMentionEntity> mentions,
            List<CommentReactionSummary> reactions,
            List<TaskAttachmentResponse> attachments) {
        return new TaskCommentResponse(comment.getId(), comment.getTask().getId(), comment.getAuthorId(),
                comment.getContent(), mentions.stream()
                        .sorted(Comparator.comparingInt(CommentMentionEntity::getStartOffset))
                        .map(mention -> new TaskCommentMention(mention.getUserId(), mention.getStartOffset(),
                                mention.getEndOffset()))
                        .toList(),
                comment.getCreatedAt(), comment.getUpdatedAt(), comment.getEditedAt(), comment.getVersion(),
                reactions, attachments);
    }

    private record ValidatedMention(UUID userId, int start, int end) {
        private ValidatedMention {
            if (start < 0 || end < start) {
                throw invalidMention();
            }
        }
    }
}