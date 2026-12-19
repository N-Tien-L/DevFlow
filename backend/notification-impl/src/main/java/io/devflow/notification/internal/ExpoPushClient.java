package io.devflow.notification.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.notification.api.NotificationResponse;
import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Outbound HTTP client for the Expo Push API ({@code POST /--/api/v2/push/send}).
 *
 * <p>Uses explicit connect/read timeouts, disables redirect following, and never includes raw push
 * tokens, titles, bodies, or raw upstream response messages in returned errors or {@link #toString()}.
 */
@Component
class ExpoPushClient {
    static final String DEVICE_NOT_REGISTERED = "DeviceNotRegistered";

    record TicketResult(boolean ok, boolean deviceNotRegistered, String errorKind) {
        static TicketResult delivered() {
            return new TicketResult(true, false, null);
        }

        static TicketResult unregistered() {
            return new TicketResult(false, true, DEVICE_NOT_REGISTERED);
        }

        static TicketResult failed(String errorKind) {
            return new TicketResult(false, false, errorKind);
        }
    }

    record PushResult(int statusCode, List<TicketResult> tickets, boolean transientFailure, String errorKind) {
        static PushResult transientError(int statusCode, String errorKind) {
            return new PushResult(statusCode, List.of(), true, errorKind);
        }

        static PushResult permanentError(int statusCode, String errorKind) {
            return new PushResult(statusCode, List.of(), false, errorKind);
        }

        @Override
        public String toString() {
            return "PushResult[statusCode=" + statusCode
                    + ", ticketCount=" + tickets.size()
                    + ", transientFailure=" + transientFailure
                    + ", errorKind=" + errorKind + "]";
        }
    }

    private final NotificationPushProperties properties;
    private final ObjectMapper mapper;
    private final RestClient client;

    @Autowired
    ExpoPushClient(NotificationPushProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.getReadTimeout());
        this.client = RestClient.builder().requestFactory(requestFactory).build();
    }

    PushResult sendBatch(List<String> tokens, NotificationResponse notification) {
        if (tokens == null || tokens.isEmpty()) {
            return new PushResult(0, List.of(), false, null);
        }
        String payload;
        try {
            payload = mapper.writeValueAsString(buildMessages(tokens, notification));
        } catch (IOException exception) {
            return PushResult.permanentError(0, "serialization_error");
        }

        try {
            var request = client.post()
                    .uri(properties.getApiUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
            String accessToken = properties.getAccessToken();
            if (accessToken != null && !accessToken.isBlank()) {
                request.header("Authorization", "Bearer " + accessToken);
            }
            return request.body(payload).exchange((req, response) -> {
                int status = response.getStatusCode().value();
                if (status == 408 || status == 429 || status >= 500) {
                    return PushResult.transientError(status, "http_" + status);
                }
                if (status < 200 || status >= 300) {
                    return PushResult.permanentError(status, "http_" + status);
                }
                byte[] bytes = response.getBody().readAllBytes();
                return parseTickets(status, new String(bytes, StandardCharsets.UTF_8));
            });
        } catch (ResourceAccessException exception) {
            return PushResult.transientError(0, "io_error");
        } catch (RuntimeException exception) {
            return PushResult.transientError(0, exception.getClass().getSimpleName());
        }
    }

    private PushResult parseTickets(int status, String body) {
        try {
            JsonNode root = mapper.readTree(body);
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                return PushResult.permanentError(status, "invalid_response");
            }
            List<TicketResult> results = new ArrayList<>(data.size());
            for (JsonNode ticket : data) {
                String ticketStatus = ticket.path("status").asText("");
                if ("ok".equals(ticketStatus)) {
                    results.add(TicketResult.delivered());
                } else if ("error".equals(ticketStatus)) {
                    String detail = ticket.path("details").path("error").asText("");
                    if (DEVICE_NOT_REGISTERED.equals(detail)) {
                        results.add(TicketResult.unregistered());
                    } else {
                        results.add(TicketResult.failed(sanitizeErrorKind(detail)));
                    }
                } else {
                    results.add(TicketResult.failed("unknown_ticket_status"));
                }
            }
            return new PushResult(status, List.copyOf(results), false, null);
        } catch (IOException exception) {
            return PushResult.permanentError(status, "invalid_json");
        }
    }

    private static List<Map<String, Object>> buildMessages(List<String> tokens, NotificationResponse notification) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("notificationId", notification.id().toString());
        data.put("type", notification.type());
        if (notification.workspaceId() != null) {
            data.put("workspaceId", notification.workspaceId().toString());
        }
        if (notification.referenceId() != null) {
            data.put("referenceId", notification.referenceId().toString());
        }
        List<Map<String, Object>> messages = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("to", token);
            message.put("title", notification.title());
            message.put("body", notification.content());
            message.put("sound", "default");
            message.put("data", data);
            messages.add(message);
        }
        return messages;
    }

    private static String sanitizeErrorKind(String raw) {
        if (raw == null || raw.isBlank()) {
            return "ticket_error";
        }
        String cleaned = raw.replaceAll("[^A-Za-z0-9_]", "");
        if (cleaned.isEmpty()) {
            return "ticket_error";
        }
        return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
    }
}
