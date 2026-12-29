package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.board.api.TaskCommentExcerpt;
import io.devflow.board.api.TaskCommentThread;
import io.devflow.board.internal.entity.BoardEntity;
import io.devflow.board.internal.entity.ColumnEntity;
import io.devflow.board.internal.entity.CommentEntity;
import io.devflow.board.internal.entity.StatusCategory;
import io.devflow.board.internal.entity.TaskEntity;
import io.devflow.board.internal.repository.BoardRepository;
import io.devflow.board.internal.repository.CommentRepository;
import io.devflow.board.internal.repository.TaskRepository;
import io.devflow.board.internal.repository.TaskWatcherRepository;
import io.devflow.common.event.DeletedUser;
import java.lang.reflect.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/** Unit tests for {@link BoardService#findTaskCommentThread(UUID, UUID, int)} (T-073 task 2.1). */
class BoardServiceCommentThreadUnitTest {

    private static final UUID WORKSPACE_A = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID WORKSPACE_B = UUID.fromString("10000000-0000-0000-0000-000000000002");

    private TaskRepository taskRepository;
    private BoardRepository boardRepository;
    private TaskWatcherRepository watcherRepository;
    private CommentRepository commentRepository;
    private AuthApi authApi;
    private BoardService boardService;

    @BeforeEach
    void setUp() {
        taskRepository = mock(TaskRepository.class);
        boardRepository = mock(BoardRepository.class);
        watcherRepository = mock(TaskWatcherRepository.class);
        commentRepository = mock(CommentRepository.class);
        authApi = mock(AuthApi.class);
        boardService = new BoardService(taskRepository, boardRepository, watcherRepository, commentRepository, authApi);
    }

    @Test
    void returnsEmptyForNullInputsUnknownTaskOrForeignWorkspace() {
        UUID taskId = UUID.randomUUID();
        TaskEntity taskInWorkspaceA = buildTask(WORKSPACE_A, StatusCategory.IN_PROGRESS, false, false);
        when(taskRepository.findTaskWithBoard(taskId)).thenReturn(Optional.of(taskInWorkspaceA));

        assertThat(boardService.findTaskCommentThread(null, taskId, 20)).isEmpty();
        assertThat(boardService.findTaskCommentThread(WORKSPACE_A, null, 20)).isEmpty();
        assertThat(boardService.findTaskCommentThread(WORKSPACE_A, UUID.randomUUID(), 20)).isEmpty();
        assertThat(boardService.findTaskCommentThread(WORKSPACE_B, taskId, 20)).isEmpty();

        verify(commentRepository, never()).findAllByTask_Id(any(), any());
        verify(authApi, never()).findUsers(any());
    }

    @Test
    void returnsTaskFieldsEmptyThreadAndActiveFlagForArchivedTaskAndBoard() {
        TaskEntity archivedTask = buildTask(WORKSPACE_A, StatusCategory.IN_REVIEW, true, false);
        TaskEntity archivedBoardTask = buildTask(WORKSPACE_A, StatusCategory.DONE, false, true);
        when(taskRepository.findTaskWithBoard(archivedTask.getId())).thenReturn(Optional.of(archivedTask));
        when(taskRepository.findTaskWithBoard(archivedBoardTask.getId())).thenReturn(Optional.of(archivedBoardTask));
        when(commentRepository.findAllByTask_Id(any(), any())).thenReturn(new PageImpl<>(List.of()));

        TaskCommentThread archivedTaskThread =
                boardService.findTaskCommentThread(WORKSPACE_A, archivedTask.getId(), 50).orElseThrow();
        assertThat(archivedTaskThread.taskId()).isEqualTo(archivedTask.getId());
        assertThat(archivedTaskThread.workspaceId()).isEqualTo(WORKSPACE_A);
        assertThat(archivedTaskThread.boardId()).isEqualTo(archivedTask.getColumn().getBoard().getId());
        assertThat(archivedTaskThread.title()).isEqualTo("Fix auth timeout");
        assertThat(archivedTaskThread.description()).isEqualTo("Detailed task description");
        assertThat(archivedTaskThread.status()).isEqualTo("IN_REVIEW");
        assertThat(archivedTaskThread.active()).isFalse();
        assertThat(archivedTaskThread.totalCommentCount()).isZero();
        assertThat(archivedTaskThread.truncated()).isFalse();
        assertThat(archivedTaskThread.comments()).isEmpty();

        TaskCommentThread archivedBoardThread =
                boardService.findTaskCommentThread(WORKSPACE_A, archivedBoardTask.getId(), 50).orElseThrow();
        assertThat(archivedBoardThread.active()).isFalse();
        assertThat(archivedBoardThread.status()).isEqualTo("DONE");

        verify(authApi, never()).findUsers(any());
    }

    @Test
    void boundsMaxCommentsBetweenOneAndTwoHundredAndOrdersNewestFirst() {
        TaskEntity task = buildTask(WORKSPACE_A, StatusCategory.TODO, false, false);
        when(taskRepository.findTaskWithBoard(task.getId())).thenReturn(Optional.of(task));
        CommentEntity newest = buildComment(task, UUID.randomUUID(), "Newest", Instant.parse("2026-12-15T10:00:00Z"));
        when(commentRepository.findAllByTask_Id(eq(task.getId()), any()))
                .thenReturn(new PageImpl<>(List.of(newest), Pageable.ofSize(1), 250));
        when(authApi.findUsers(any())).thenReturn(Map.of());

        TaskCommentThread clampedHigh = boardService.findTaskCommentThread(WORKSPACE_A, task.getId(), 999).orElseThrow();
        TaskCommentThread clampedLow = boardService.findTaskCommentThread(WORKSPACE_A, task.getId(), 0).orElseThrow();

        assertThat(clampedHigh.totalCommentCount()).isEqualTo(250);
        assertThat(clampedHigh.truncated()).isTrue();
        assertThat(clampedLow.truncated()).isTrue();

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(commentRepository, times(2)).findAllByTask_Id(eq(task.getId()), pageableCaptor.capture());
        List<Pageable> captured = pageableCaptor.getAllValues();
        assertThat(captured.get(0).getPageSize()).isEqualTo(TaskCommentThread.MAX_COMMENTS);
        assertThat(captured.get(0).getSort()).isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        assertThat(captured.get(1).getPageSize()).isEqualTo(1);
    }

    @Test
    void batchResolvesDisplayNamesNeverExposesEmailMapsDeletedUserAndFallsBackForMissingOrBlank() {
        TaskEntity task = buildTask(WORKSPACE_A, StatusCategory.IN_PROGRESS, false, false);
        UUID aliceId = UUID.randomUUID();
        UUID missingId = UUID.randomUUID();
        UUID blankNameId = UUID.randomUUID();

        CommentEntity c1 = buildComment(task, aliceId, "Checked logs", Instant.parse("2026-12-15T10:03:00Z"));
        CommentEntity c2 = buildComment(task, DeletedUser.ID, "Old note", Instant.parse("2026-12-15T10:02:00Z"));
        CommentEntity c3 = buildComment(task, missingId, "Missing author", Instant.parse("2026-12-15T10:01:00Z"));
        CommentEntity c4 = buildComment(task, blankNameId, "Blank name", Instant.parse("2026-12-15T10:00:00Z"));

        when(taskRepository.findTaskWithBoard(task.getId())).thenReturn(Optional.of(task));
        when(commentRepository.findAllByTask_Id(eq(task.getId()), any()))
                .thenReturn(new PageImpl<>(List.of(c1, c2, c3, c4)));
        when(authApi.findUsers(Set.of(aliceId, missingId, blankNameId))).thenReturn(Map.of(
                aliceId, new UserSummary(aliceId, "alice.secret@example.com", "  Alice Nguyen  "),
                blankNameId, new UserSummary(blankNameId, "secret-blank@example.com", "   ")));

        TaskCommentThread thread = boardService.findTaskCommentThread(WORKSPACE_A, task.getId(), 50).orElseThrow();

        assertThat(thread.active()).isTrue();
        assertThat(thread.totalCommentCount()).isEqualTo(4);
        assertThat(thread.truncated()).isFalse();
        assertThat(thread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .containsExactly("Alice Nguyen", DeletedUser.DISPLAY_NAME, "Thành viên", "Thành viên");
        assertThat(thread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .noneMatch(name -> name.contains("@") || name.contains("example.com"));
        verify(authApi, times(1)).findUsers(Set.of(aliceId, missingId, blankNameId));
    }

    @Test
    void failsOpenToFallbackLabelWhenAuthApiThrows() {
        TaskEntity task = buildTask(WORKSPACE_A, StatusCategory.TODO, false, false);
        UUID aliceId = UUID.randomUUID();
        CommentEntity c1 = buildComment(task, aliceId, "Need review", Instant.parse("2026-12-15T10:01:00Z"));
        CommentEntity c2 = buildComment(task, DeletedUser.ID, "Legacy", Instant.parse("2026-12-15T10:00:00Z"));

        when(taskRepository.findTaskWithBoard(task.getId())).thenReturn(Optional.of(task));
        when(commentRepository.findAllByTask_Id(eq(task.getId()), any()))
                .thenReturn(new PageImpl<>(List.of(c1, c2)));
        when(authApi.findUsers(Set.of(aliceId))).thenThrow(new IllegalStateException("Auth lookup unavailable"));

        TaskCommentThread thread = boardService.findTaskCommentThread(WORKSPACE_A, task.getId(), 50).orElseThrow();

        assertThat(thread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .containsExactly("Thành viên", DeletedUser.DISPLAY_NAME);
    }

    @Test
    void replacesEmailShapedDisplayNamesWithGenericFallback() {
        TaskEntity task = buildTask(WORKSPACE_A, StatusCategory.TODO, false, false);
        UUID emailOnlyUserId = UUID.randomUUID();
        UUID normalUserId = UUID.randomUUID();
        CommentEntity c1 = buildComment(task, emailOnlyUserId, "Fallback check", Instant.parse("2026-12-15T10:00:00Z"));
        CommentEntity c2 = buildComment(task, normalUserId, "Normal user", Instant.parse("2026-12-15T10:01:00Z"));

        when(taskRepository.findTaskWithBoard(task.getId())).thenReturn(Optional.of(task));
        when(commentRepository.findAllByTask_Id(eq(task.getId()), any()))
                .thenReturn(new PageImpl<>(List.of(c2, c1)));
        when(authApi.findUsers(Set.of(normalUserId, emailOnlyUserId))).thenReturn(Map.of(
                emailOnlyUserId, new UserSummary(emailOnlyUserId, "alice@example.com", "alice@example.com"),
                normalUserId, new UserSummary(normalUserId, "alice.nguyen@example.com", "Alice Nguyen")));

        TaskCommentThread thread = boardService.findTaskCommentThread(WORKSPACE_A, task.getId(), 50).orElseThrow();

        assertThat(thread.comments())
                .extracting(TaskCommentExcerpt::authorDisplayName)
                .containsExactly("Alice Nguyen", "Thành viên");
    }

    private static TaskEntity buildTask(
            UUID workspaceId, StatusCategory statusCategory, boolean taskArchived, boolean boardArchived) {
        BoardEntity board = new BoardEntity(workspaceId, "Platform Board");
        setBaseId(board, UUID.randomUUID());
        board.setArchived(boardArchived);
        ColumnEntity column = new ColumnEntity(board, statusCategory.name(), 0, statusCategory);
        setBaseId(column, UUID.randomUUID());
        TaskEntity task = new TaskEntity(column, "Fix auth timeout", 0);
        setBaseId(task, UUID.randomUUID());
        task.setDescription("Detailed task description");
        if (taskArchived) {
            task.archive(Instant.parse("2026-12-14T00:00:00Z"), UUID.randomUUID());
        }
        return task;
    }

    private static CommentEntity buildComment(TaskEntity task, UUID authorId, String content, Instant createdAt) {
        CommentEntity comment = new CommentEntity(task, authorId, content);
        setBaseId(comment, UUID.randomUUID());
        setCreatedAt(comment, createdAt);
        return comment;
    }

    private static void setBaseId(Object entity, UUID id) {
        setField(entity, "id", id);
    }

    private static void setCreatedAt(Object entity, Instant createdAt) {
        setField(entity, "createdAt", createdAt);
    }

    private static void setField(Object target, String name, Object value) {
        Class<?> current = target.getClass();
        while (current != null) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                field.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            } catch (IllegalAccessException exception) {
                throw new IllegalStateException(exception);
            }
        }
        throw new IllegalStateException("Field not found: " + name);
    }
}
