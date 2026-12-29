package io.devflow.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CiFailureRecordedContractTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void serializesCiFailureRecorded() throws Exception {
        var event = new CiFailureRecordedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(), Instant.now());
        assertThat(event.eventType()).isEqualTo("ci.failure_recorded");
        assertThat(mapper.readValue(mapper.writeValueAsBytes(event), event.getClass())).isEqualTo(event);
    }

    @Test
    void rejectsMissingOccurrenceTime() {
        UUID id = UUID.randomUUID();
        assertThatNullPointerException().isThrownBy(() -> new CiFailureRecordedEvent(id, id, id, id, id, id, null))
                .withMessage("occurredAt");
    }
}
