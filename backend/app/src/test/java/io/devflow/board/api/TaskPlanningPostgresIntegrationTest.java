package io.devflow.board.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.devflow.split.TaskPlanningFixture;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Keys, sprints, points and completion dates of a project's tasks, read the same way as in the Board service. */
@Testcontainers
@SpringBootTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.ai.model.chat=none",
        "spring.ai.model.embedding=none",
        "spring.ai.model.image=none",
        "spring.ai.model.moderation=none",
        "spring.ai.model.audio.speech=none",
        "spring.ai.model.audio.transcription=none"
})
class TaskPlanningPostgresIntegrationTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @DynamicPropertySource
    static void configurePostgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
    }

    @Autowired private BoardApi boards;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManagerFactory entityManagerFactory;

    @Test
    void readsThePlanningFactsOfOneWorkspace() {
        UUID workspace = workspace();
        new TaskPlanningFixture(jdbc, workspace);
        new TaskPlanningFixture(jdbc, workspace());

        List<String> lines = boards.findTasksByProject(workspace).stream()
                .map(TaskPlanningPostgresIntegrationTest::line).toList();

        assertThat(lines).isEqualTo(TaskPlanningFixture.EXPECTED);
    }

    @Test
    void readsManyTasksWithAsManyQueriesAsFew() {
        UUID workspace = workspace();
        var fixture = new TaskPlanningFixture(jdbc, workspace);
        long few = queries(workspace, 6);
        for (int i = 0; i < 50; i++) {
            fixture.addFinishedTask(i);
        }

        assertThat(queries(workspace, 56)).isEqualTo(few);
    }

    private long queries(UUID workspace, int expectedTasks) {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        assertThat(boards.findTasksByProject(workspace)).hasSize(expectedTasks);
        return statistics.getPrepareStatementCount();
    }

    private UUID workspace() {
        UUID owner = UUID.randomUUID();
        jdbc.update("INSERT INTO users(id, email, password_hash, full_name, status) VALUES (?, ?, 'hash', 'Owner', "
                + "'ACTIVE')", owner, owner + "@devflow.test");
        UUID workspace = UUID.randomUUID();
        jdbc.update("INSERT INTO workspaces(id, name, slug, owner_id) VALUES (?, 'Planning', ?, ?)", workspace,
                "ws-" + workspace, owner);
        return workspace;
    }

    private static String line(TaskSummary task) {
        TaskPlanning planning = task.planning();
        TaskSprint sprint = planning.sprint();
        return TaskPlanningFixture.line(task.title(), planning.taskKey(), planning.storyPoints(),
                Objects.toString(planning.dueAt(), null), Objects.toString(planning.completedAt(), null),
                sprint == null ? null : sprint.name(), sprint == null ? null : sprint.status(),
                sprint == null ? null : Objects.toString(sprint.startDate(), null),
                sprint == null ? null : Objects.toString(sprint.endDate(), null));
    }
}
