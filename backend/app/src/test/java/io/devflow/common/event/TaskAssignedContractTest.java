package io.devflow.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TaskAssignedContractTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void serializesTaskAssigned() throws Exception {
        var event = new TaskAssignedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(), Instant.now());
        assertThat(event.eventType()).isEqualTo("task.assigned");
        assertThat(mapper.readValue(mapper.writeValueAsBytes(event), event.getClass())).isEqualTo(event);
    }

    @Test
    void serializesCiTaskFailed() throws Exception {
        var event = new CiTaskFailedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(), Instant.now());
        assertThat(event.eventType()).isEqualTo("ci.task_failed");
        assertThat(mapper.readValue(mapper.writeValueAsBytes(event), event.getClass())).isEqualTo(event);
    }

    @Test
    void rejectsMissingRequiredMetadataAndIdentifiers() {
        UUID id = UUID.randomUUID();
        assertThatNullPointerException().isThrownBy(() -> new TaskAssignedEvent(id, id, id, id, id, id, id, null))
                .withMessage("occurredAt");
        assertThatNullPointerException().isThrownBy(() -> new CiTaskFailedEvent(id, id, id, id, id, id, null))
                .withMessage("occurredAt");
        assertThatNullPointerException().isThrownBy(() -> CiTaskFailedEvent.idFor(null, id)).withMessage("pipelineId");
    }
}
