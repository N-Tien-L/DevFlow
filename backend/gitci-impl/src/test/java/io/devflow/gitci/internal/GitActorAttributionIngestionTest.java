package io.devflow.gitci.internal;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.EventTypes;
import io.devflow.common.event.TaskReferencesResolveRequestedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

/** T-049 D8: the webhook sender id is stored on PR outbox rows for human senders only. */
class GitActorAttributionIngestionTest {
    private final ObjectMapper json = new ObjectMapper();
    private final GitDomainEventOutbox outbox = mock(GitDomainEventOutbox.class);
    private final GitWebhookIngestion ingestion = new GitWebhookIngestion(mock(JdbcTemplate.class), resolver(),
            new GitReferenceSourcePolicy(new TaskReferenceParser()), new SimpleMeterRegistry(), outbox);

    private static ApplicationEventPublisher resolver() {
        return event -> {
            var request = (TaskReferencesResolveRequestedEvent) event;
            request.respond(java.util.Map.of("T-001", new TaskReferencesResolveRequestedEvent.Resolution(
                    request.workspaceId(), "T-001", UUID.randomUUID(), TaskReferencesResolveRequestedEvent.Outcome.ELIGIBLE)));
        };
    }

    private String pr(String action, String sender) {
        boolean closed = action.equals("closed");
        return """
                {"action":"%s","number":1,%s"pull_request":{"number":1,"title":"T-001 work","state":"%s","merged":%s,
                 "updated_at":"2026-11-01T12:00:00Z","head":{"ref":"feature/x"},"base":{"ref":"main","repo":{"id":123}}}}
                """.formatted(action, sender, closed ? "closed" : "open", closed);
    }

    private GitDomainEventOutbox.Pending persistPr(String action, String sender) throws Exception {
        var plan = ingestion.prepare("pull_request", json.readTree(pr(action, sender)), "123");
        ingestion.persist(UUID.randomUUID(), UUID.randomUUID(), "https://github.com/test/repo", plan);
        @SuppressWarnings("unchecked") ArgumentCaptor<List<GitDomainEventOutbox.Pending>> captured = ArgumentCaptor.forClass(List.class);
        verify(outbox).enqueue(captured.capture());
        assertThat(captured.getValue()).hasSize(1);
        return captured.getValue().get(0);
    }

    @Test void userSenderIdIsStoredOnOpenedRows() throws Exception {
        var opened = persistPr("opened", "\"sender\":{\"id\":4242,\"type\":\"User\"},");
        assertThat(opened.type()).isEqualTo(EventTypes.GIT_PR_OPENED);
        assertThat(opened.actorGithubId()).isEqualTo(4242L);
    }

    @Test void mergerIsTheSenderOfTheClosedEvent() throws Exception {
        var merged = persistPr("closed", "\"sender\":{\"id\":77,\"type\":\"User\"},");
        assertThat(merged.type()).isEqualTo(EventTypes.GIT_PR_MERGED);
        assertThat(merged.actorGithubId()).isEqualTo(77L);
    }

    @Test void botMissingAndMalformedSendersStoreNullAndDoNotRejectTheDelivery() throws Exception {
        for (String sender : List.of("\"sender\":{\"id\":9,\"type\":\"Bot\"},", "\"sender\":{\"id\":9,\"type\":\"Organization\"},",
                "\"sender\":{\"id\":9},", "", "\"sender\":null,", "\"sender\":\"x\",",
                "\"sender\":{\"id\":\"9\",\"type\":\"User\"},", "\"sender\":{\"id\":0,\"type\":\"User\"},",
                "\"sender\":{\"id\":-5,\"type\":\"User\"},", "\"sender\":{\"id\":1.5,\"type\":\"User\"},",
                "\"sender\":{\"id\":99999999999999999999999,\"type\":\"User\"},", "\"sender\":{\"id\":9,\"type\":1},")) {
            clearInvocations(outbox);
            assertThat(persistPr("opened", sender).actorGithubId()).as(sender).isNull();
        }
    }
}
