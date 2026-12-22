package io.devflow.auth.internal;

import io.devflow.board.api.BoardApi;
import io.devflow.board.api.BoardSummary;
import io.devflow.board.api.TaskContext;
import io.devflow.board.api.TaskDeadlineCandidate;
import io.devflow.board.api.TaskSummary;
import io.devflow.common.config.JpaAuditingConfig;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * Spring Boot test application configuration for auth-impl module slice tests.
 */
@SpringBootApplication
@Import(JpaAuditingConfig.class)
public class TestAuthApplication {

    /** Minimal BoardApi stand-in for auth slice tests; tests override it with @MockitoBean when needed. */
    @Bean
    BoardApi boardApi() {
        return new BoardApi() {
            @Override
            public List<TaskSummary> findTasksByProject(UUID projectId) {
                return List.of();
            }

            @Override
            public Optional<TaskSummary> findTask(UUID taskId) {
                return Optional.empty();
            }

            @Override
            public Optional<BoardSummary> findBoard(UUID boardId) {
                return Optional.empty();
            }

            @Override
            public List<TaskDeadlineCandidate> findOpenAssignedTasksDueBetween(Instant from, Instant to, int limit) {
                return List.of();
            }

            @Override
            public List<UUID> findTaskWatcherIds(UUID taskId) {
                return List.of();
            }
        };
    }
}
