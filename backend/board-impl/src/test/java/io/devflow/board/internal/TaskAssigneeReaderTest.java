package io.devflow.board.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.devflow.auth.api.UserSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class TaskAssigneeReaderTest {

    @Test
    void normalizeRequestedAssignees_deduplicatesAndPreservesOrder() {
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID u3 = UUID.randomUUID();

        List<UUID> result = TaskAssigneeReader.normalizeRequestedAssignees(List.of(u1, u2, u1, u3, u2), null);

        assertThat(result).containsExactly(u1, u2, u3);
    }

    @Test
    void normalizeRequestedAssignees_assigneeIdsTakesPrecedenceOverLegacyAssigneeId() {
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        UUID legacy = UUID.randomUUID();

        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(List.of(u2, u1), legacy))
                .containsExactly(u2, u1);
        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(List.of(), legacy))
                .isEmpty();
    }

    @Test
    void normalizeRequestedAssignees_fallsBackToLegacyAssigneeIdWhenListOmitted() {
        UUID legacy = UUID.randomUUID();

        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(null, legacy))
                .containsExactly(legacy);
        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(null, null))
                .isEmpty();
    }

    @Test
    void normalizeRequestedAssignees_allowsTenAndRejectsElevenDistinctAssignees() {
        List<UUID> ten = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ten.add(UUID.randomUUID());
        }
        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(ten, null)).hasSize(10);

        List<UUID> eleven = new ArrayList<>(ten);
        eleven.add(UUID.randomUUID());
        assertThatThrownBy(() -> TaskAssigneeReader.normalizeRequestedAssignees(eleven, null))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> {
                    BoardApiException apiEx = (BoardApiException) ex;
                    assertThat(apiEx.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(apiEx.code()).isEqualTo("ASSIGNEE_LIMIT_EXCEEDED");
                });
    }

    @Test
    void normalizeRequestedAssignees_dedupesBeforeCheckingLimit() {
        List<UUID> withDuplicates = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            withDuplicates.add(UUID.randomUUID());
        }
        withDuplicates.add(withDuplicates.get(0));
        withDuplicates.add(withDuplicates.get(1));

        assertThat(TaskAssigneeReader.normalizeRequestedAssignees(withDuplicates, null)).hasSize(10);
    }

    @Test
    void normalizeRequestedAssignees_rejectsNullElementInList() {
        List<UUID> listWithNull = new ArrayList<>();
        listWithNull.add(UUID.randomUUID());
        listWithNull.add(null);

        assertThatThrownBy(() -> TaskAssigneeReader.normalizeRequestedAssignees(listWithNull, null))
                .isInstanceOf(BoardApiException.class)
                .satisfies(ex -> assertThat(((BoardApiException) ex).code()).isEqualTo("INVALID_ASSIGNEE"));
    }

    @Test
    void csvExporter_joinsMultipleAssigneeNamesWithCommaSpace() {
        UUID u1 = UUID.randomUUID();
        UUID u2 = UUID.randomUUID();
        Map<UUID, UserSummary> users = Map.of(
                u1, new UserSummary(u1, "alice@devflow.local", "Alice Nguyen", null),
                u2, new UserSummary(u2, "bob@devflow.local", "Bob Tran", null));

        assertThat(BoardCsvExporter.resolveAssigneeLabels(List.of(), users)).isEqualTo("Unassigned");
        assertThat(BoardCsvExporter.resolveAssigneeLabels(List.of(u1), users)).isEqualTo("Alice Nguyen");
        assertThat(BoardCsvExporter.resolveAssigneeLabels(List.of(u1, u2), users))
                .isEqualTo("Alice Nguyen, Bob Tran");
    }
}
