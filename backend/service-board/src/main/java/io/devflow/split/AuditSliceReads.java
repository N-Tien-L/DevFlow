package io.devflow.split;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.devflow.board.api.WorkspaceAuditSliceQuery;
import io.devflow.board.internal.WorkspaceAuditSliceReader;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;

/** Answers Auth's private {@code audit-slice} read. {@link ScopedReads} has checked the caller and the arguments. */
final class AuditSliceReads implements ApplicationListener<ContextRefreshedEvent> {

    private static final ObjectMapper JSON = JsonMapper.builder().addModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    private volatile WorkspaceAuditSliceReader reader;

    /** The private port opens before the context is complete. */
    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        if (event.getApplicationContext().getParent() == null) {
            reader = event.getApplicationContext().getBean(WorkspaceAuditSliceReader.class);
        }
    }

    String answer(String[] path) {
        var ready = reader;
        if (ready == null) {
            throw new IllegalStateException("Board is still starting");
        }
        var slice = ready.read(new WorkspaceAuditSliceQuery(UUID.fromString(path[5]),
                filter(path[6], UUID::fromString), filter(path[7], Function.identity()),
                filter(path[8], AuditSliceReads::instant), filter(path[9], AuditSliceReads::instant), instant(path[10]),
                filter(path[11], AuditSliceReads::instant), filter(path[12], UUID::fromString),
                Integer.parseInt(path[13])));
        try {
            return JSON.writeValueAsString(slice);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static <T> T filter(String argument, Function<String, T> parse) {
        return ScopedReads.NO_FILTER.equals(argument) ? null : parse.apply(argument);
    }

    private static Instant instant(String micros) {
        return Instant.EPOCH.plus(Long.parseLong(micros), ChronoUnit.MICROS);
    }
}
