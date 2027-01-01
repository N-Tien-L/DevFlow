package io.devflow.ai.internal.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.devflow.ai.internal.analysis.CiAnalysisService;
import io.devflow.ai.internal.ci.TaskCiSummaryResolver;
import io.devflow.ai.internal.config.AiProperties;
import io.devflow.ai.internal.util.LogSanitizer;
import io.devflow.board.api.BoardApi;
import io.devflow.board.api.TaskSummary;
import io.devflow.gitci.api.GitCiApi;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TaskAiContextLoaderTest {

    private final UUID workspaceId = UUID.randomUUID();
    private final UUID taskId = UUID.randomUUID();

    @Test
    void theModelIsToldTheDueDateAndTheCurrentTime() {
        assertThat(dataOfTaskDue(LocalDate.of(2027, 1, 3)))
                .contains("Due date (UTC day): 2027-01-03\n")
                .containsPattern("Current time: \\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:00Z\n");
    }

    @Test
    void aTaskWithoutADueDateSaysSo() {
        assertThat(dataOfTaskDue(null)).contains("Due date (UTC day): none\n");
    }

    private String dataOfTaskDue(LocalDate due) {
        BoardApi board = mock(BoardApi.class);
        when(board.findTask(taskId)).thenReturn(Optional.of(
                new TaskSummary(taskId, UUID.randomUUID(), "Refund", "TODO", null, due)));
        when(board.findTaskCommentThread(any(), any(), anyInt())).thenReturn(Optional.empty());
        TaskCiSummaryResolver resolver = mock(TaskCiSummaryResolver.class);
        when(resolver.findLatestAttempt(workspaceId, taskId)).thenReturn(Optional.empty());
        return new TaskAiContextLoader(board, mock(GitCiApi.class), resolver, mock(CiAnalysisService.class),
                new LogSanitizer(new AiProperties())).load(workspaceId, taskId).data();
    }
}
