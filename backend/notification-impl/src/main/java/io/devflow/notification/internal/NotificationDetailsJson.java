package io.devflow.notification.internal;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.common.event.RiskDeadlineFlaggedEvent.Reason;
import io.devflow.notification.api.NotificationDetails;
import java.util.List;

/** The JSON columns of the deadline alerts, shared by both runners. */
public final class NotificationDetailsJson {
    private static final ObjectMapper MAPPER =
            new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private NotificationDetailsJson() {
    }

    public static String write(NotificationDetails details) {
        return details == null ? null : json(details);
    }

    /** Null for a value that this version cannot read, so that the alert keeps its general sentence. */
    static NotificationDetails read(String details) {
        try {
            return details == null ? null : MAPPER.readValue(details, NotificationDetails.class);
        } catch (JsonProcessingException unknown) {
            return null;
        }
    }

    static String writeReasons(List<Reason> reasons) {
        return json(reasons);
    }

    static List<Reason> readReasons(String reasons) {
        try {
            return MAPPER.readValue(reasons, new TypeReference<>() { });
        } catch (JsonProcessingException unknown) {
            return List.of();
        }
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException impossible) {
            throw new IllegalStateException("Cannot store the details of an alert", impossible);
        }
    }
}
