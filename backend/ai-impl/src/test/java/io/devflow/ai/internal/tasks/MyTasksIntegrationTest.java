package io.devflow.ai.internal.tasks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.ai.api.AiServiceApi;
import io.devflow.ai.api.MyTask;
import io.devflow.ai.api.MyTasks;
import io.devflow.ai.internal.TestAiApplication;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.exception.AiApiException;
import io.devflow.ai.internal.support.TestBoardDirectory;
import io.devflow.ai.internal.support.TestMembershipDirectory;
import io.devflow.ai.internal.support.TestUserDirectory;
import io.devflow.board.api.TaskPlanning;
import io.devflow.board.api.TaskPriority;
import io.devflow.board.api.TaskSummary;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * T-035 D4: {@link AiServiceApi#getMyTasks} lists the caller's open assigned tasks from their own workspaces only.
 */
@SpringBootTest(classes = TestAiApplication.class)
@DisplayName("getMyTasks: the caller's open assigned tasks")
class MyTasksIntegrationTest {

    @Autowired
    private AiServiceApi aiService;

    @Autowired
    private AiProperties properties;

    @Autowired
    private TestUserDirectory users;

    @Autowired
    private TestBoardDirectory boards;

    @Autowired
    private TestMembershipDirectory memberships;

    private final UUID me = UUID.randomUUID();
    private final UUID colleague = UUID.randomUUID();

    @AfterEach
    void clearFailures() {
        users.failWorkspaceReads(null);
    }

    @Test
    void listsOpenTasksAssignedToTheCallerAcrossTheirWorkspacesByDueDate() {
        UUID api = workspace("API");
        UUID web = workspace("Web");
        boards.setTasks(api, List.of(
                task(api, "No due date", "TODO", me, null),
                task(api, "Ship login", "IN_PROGRESS", me, LocalDate.of(2026, 12, 3)),
                task(api, "Already done", "DONE", me, LocalDate.of(2026, 12, 1)),
                task(api, "Colleague's task", "TODO", colleague, LocalDate.of(2026, 12, 1))));
        boards.setTasks(web, List.of(
                task(web, "Review page", "IN_REVIEW", me, LocalDate.of(2026, 12, 2)),
                task(web, "Unassigned", "TODO", null, LocalDate.of(2026, 12, 2))));

        MyTasks result = aiService.getMyTasks(me, null);

        assertThat(result.truncated()).isFalse();
        assertThat(result.tasks()).extracting(MyTask::title)
                .containsExactly("Review page", "Ship login", "No due date");
        MyTask first = result.tasks().get(0);
        assertThat(first.workspaceId()).isEqualTo(web);
        assertThat(first.workspaceName()).isEqualTo("Web");
        assertThat(first.status()).isEqualTo("IN_REVIEW");
        assertThat(first.dueDate()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(first.taskId()).isNotNull();
    }

    @Test
    void givesTheDueDateInTheZoneOfAProjectAnswerWithoutOne() {
        UUID api = workspace("API");
        Instant due = Instant.parse("2026-12-29T23:14:00Z");
        boards.setTasks(api, List.of(new TaskSummary(UUID.randomUUID(), api, "Late in UTC", "TODO", me,
                LocalDate.of(2026, 12, 29), null, null, false, new TaskPlanning("T-001", null, due, null, null))));
        ZoneId before = properties.getDefaultTimeZone();
        properties.setDefaultTimeZone(ZoneId.of("Asia/Ho_Chi_Minh"));
        try {
            assertThat(aiService.getMyTasks(me, api).tasks().get(0).dueDate()).isEqualTo(LocalDate.of(2026, 12, 30));
        } finally {
            properties.setDefaultTimeZone(before);
        }
    }

    @Test
    void givesKeyPriorityAndBlocked() {
        UUID api = workspace("API");
        boards.setTasks(api, List.of(new TaskSummary(UUID.randomUUID(), api, "Blocked one", "TODO", me, null, null,
                TaskPriority.HIGH, true, new TaskPlanning("T-013", null, null, null, null))));

        MyTask task = aiService.getMyTasks(me, api).tasks().get(0);

        assertThat(task.key()).isEqualTo("T-013");
        assertThat(task.priority()).isEqualTo("HIGH");
        assertThat(task.blocked()).isTrue();
    }

    @Test
    void filtersToOneMemberWorkspace() {
        UUID api = workspace("API");
        UUID web = workspace("Web");
        boards.setTasks(api, List.of(task(api, "API task", "TODO", me, null)));
        boards.setTasks(web, List.of(task(web, "Web task", "TODO", me, null)));

        MyTasks result = aiService.getMyTasks(me, web);

        assertThat(result.tasks()).extracting(MyTask::title).containsExactly("Web task");
        assertThat(result.tasks().get(0).workspaceName()).isEqualTo("Web");
    }

    @Test
    void capsTheListAndFlagsTruncation() {
        UUID api = workspace("API");
        List<TaskSummary> many = new ArrayList<>();
        for (int i = 0; i < MyTasksService.MAX_TASKS + 5; i++) {
            many.add(task(api, "Task " + i, "TODO", me, LocalDate.of(2026, 1, 1).plusDays(i)));
        }
        boards.setTasks(api, many);

        MyTasks result = aiService.getMyTasks(me, null);

        assertThat(result.tasks()).hasSize(MyTasksService.MAX_TASKS);
        assertThat(result.truncated()).isTrue();
        assertThat(result.tasks().get(0).title()).isEqualTo("Task 0");
    }

    @Test
    void foreignWorkspaceIsForbiddenBeforeAnyBoardRead() {
        UUID foreign = UUID.randomUUID();
        int reads = boards.projectReads();

        assertThatThrownBy(() -> aiService.getMyTasks(me, foreign))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.code()).isEqualTo("WORKSPACE_ACCESS_DENIED"));
        assertThat(boards.projectReads()).isEqualTo(reads);
    }

    @Test
    void failingBoardGivesUnavailableNeverAPartialList() {
        UUID api = workspace("API");
        UUID broken = workspace("Broken");
        boards.setTasks(api, List.of(task(api, "Fine", "TODO", me, null)));
        boards.failReads(broken, new IllegalStateException("db down"));

        assertThatThrownBy(() -> aiService.getMyTasks(me, null))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.status().value()).isEqualTo(503));
    }

    @Test
    void failingWorkspaceListGivesUnavailable() {
        users.failWorkspaceReads(new IllegalStateException("auth down"));

        assertThatThrownBy(() -> aiService.getMyTasks(me, null))
                .isInstanceOfSatisfying(AiApiException.class,
                        failure -> assertThat(failure.status().value()).isEqualTo(503));
    }

    @Test
    void userWithoutWorkspacesGetsAnEmptyList() {
        MyTasks result = aiService.getMyTasks(UUID.randomUUID(), null);

        assertThat(result.tasks()).isEmpty();
        assertThat(result.truncated()).isFalse();
    }

    private UUID workspace(String name) {
        UUID id = UUID.randomUUID();
        users.addWorkspace(me, id, name);
        memberships.addMember(me, id);
        return id;
    }

    private static TaskSummary task(UUID workspaceId, String title, String status, UUID assignee, LocalDate due) {
        return new TaskSummary(UUID.randomUUID(), workspaceId, title, status, assignee, due);
    }
}
