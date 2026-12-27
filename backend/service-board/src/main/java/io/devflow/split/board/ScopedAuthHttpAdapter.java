package io.devflow.split.board;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.devflow.auth.api.AuthApi;
import io.devflow.auth.api.UserSummary;
import io.devflow.auth.api.WorkspaceSummary;
import io.devflow.split.contract.auth.SplitAuthHeaders;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Scoped HTTP adapter for Board's permitted Appendix A {@link AuthApi} reads only:
 * {@code findUsers} (max {@value SplitAuthHeaders#MAX_BATCH_IDS} IDs), {@code findWorkspacesForUser},
 * and {@code isWorkspaceMember}.
 *
 * <p>Enforces explicit connect timeout (&le; 300ms), shared deadline budget (&le; 2000ms),
 * correlation ID propagation, fail-closed batch semantics, and hard refusal if invoked inside
 * an active Board write transaction via {@link WriteTransactionNetworkGuard}.
 */
public final class ScopedAuthHttpAdapter implements AuthApi {

    public static final String CALLER_SERVICE = "board";
    public static final int MAX_BATCH_IDS = SplitAuthHeaders.MAX_BATCH_IDS;
    public static final String PATH_USERS_BATCH = "/internal/auth/users/batch";
    public static final String PATH_USER_WORKSPACES_PREFIX = "/internal/auth/users/";
    public static final String PATH_WORKSPACES_PREFIX = "/internal/auth/workspaces/";

    private final URI baseUri;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final Supplier<String> correlationIdSupplier;
    private final long connectTimeoutMs;
    private final long budgetMs;

    public ScopedAuthHttpAdapter(URI baseUri) {
        this(
                baseUri,
                SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS,
                SplitAuthHeaders.INTERNAL_BUDGET_MS,
                Clock.systemUTC(),
                () -> UUID.randomUUID().toString()
        );
    }

    public ScopedAuthHttpAdapter(
            URI baseUri,
            long connectTimeoutMs,
            long budgetMs,
            Clock clock,
            Supplier<String> correlationIdSupplier
    ) {
        this(
                baseUri,
                createHttpClient(validateConnectTimeout(connectTimeoutMs)),
                new ObjectMapper().findAndRegisterModules(),
                clock,
                correlationIdSupplier,
                connectTimeoutMs,
                budgetMs
        );
    }

    ScopedAuthHttpAdapter(
            URI baseUri,
            HttpClient httpClient,
            ObjectMapper objectMapper,
            Clock clock,
            Supplier<String> correlationIdSupplier,
            long connectTimeoutMs,
            long budgetMs
    ) {
        this.baseUri = normalizeBaseUri(baseUri);
        this.connectTimeoutMs = validateConnectTimeout(connectTimeoutMs);
        this.budgetMs = validateBudget(budgetMs, this.connectTimeoutMs);
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient must not be null");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper must not be null");
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
        this.correlationIdSupplier = Objects.requireNonNull(
                correlationIdSupplier, "correlationIdSupplier must not be null");
    }

    @Override
    public Optional<String> findVerifiedEmail(UUID userId) {
        throw new IllegalStateException("Operation findVerifiedEmail not granted to service-board per Appendix A");
    }

    @Override
    public Optional<UUID> findUserIdByGitHubId(long githubUserId) {
        throw new IllegalStateException("Operation findUserIdByGitHubId not granted to service-board per Appendix A");
    }

    @Override
    public Optional<UserSummary> findUser(UUID userId) {
        WriteTransactionNetworkGuard.assertNoActiveWriteTransaction("AuthApi.findUser");
        if (userId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(findUsers(List.of(userId)).get(userId));
    }

    @Override
    public Map<UUID, UserSummary> findUsers(Collection<UUID> userIds) {
        WriteTransactionNetworkGuard.assertNoActiveWriteTransaction("AuthApi.findUsers");
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        if (userIds.size() > MAX_BATCH_IDS) {
            throw new IllegalArgumentException(
                    "findUsers batch size " + userIds.size() + " exceeds MAX_BATCH_IDS=" + MAX_BATCH_IDS);
        }
        Set<UUID> distinctIds = new LinkedHashSet<>();
        for (UUID id : userIds) {
            if (id != null) {
                distinctIds.add(id);
            }
        }
        if (distinctIds.isEmpty()) {
            return Map.of();
        }

        Instant deadline = clock.instant().plusMillis(budgetMs);
        String correlationId = resolveCorrelationId();
        String payload;
        try {
            payload = objectMapper.writeValueAsString(Map.of("userIds", distinctIds));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to serialize findUsers batch request", e);
        }

        HttpResponse<String> response = executeWithBudget(
                deadline,
                remaining -> buildBaseRequest(PATH_USERS_BATCH, correlationId, deadline, remaining)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                        .build(),
                "AuthApi.findUsers"
        );

        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "AuthApi.findUsers batch failed with HTTP " + response.statusCode());
        }
        return parseUsersBatchResponse(response.body(), distinctIds);
    }

    @Override
    public List<WorkspaceSummary> findWorkspacesForUser(UUID userId) {
        WriteTransactionNetworkGuard.assertNoActiveWriteTransaction("AuthApi.findWorkspacesForUser");
        Objects.requireNonNull(userId, "userId must not be null");

        Instant deadline = clock.instant().plusMillis(budgetMs);
        String correlationId = resolveCorrelationId();
        String path = PATH_USER_WORKSPACES_PREFIX + userId + "/workspaces";

        HttpResponse<String> response = executeWithBudget(
                deadline,
                remaining -> buildBaseRequest(path, correlationId, deadline, remaining)
                        .GET()
                        .build(),
                "AuthApi.findWorkspacesForUser"
        );

        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "AuthApi.findWorkspacesForUser failed with HTTP " + response.statusCode());
        }
        return parseWorkspacesResponse(response.body());
    }

    @Override
    public boolean isWorkspaceMember(UUID userId, UUID workspaceId) {
        WriteTransactionNetworkGuard.assertNoActiveWriteTransaction("AuthApi.isWorkspaceMember");
        Objects.requireNonNull(userId, "userId must not be null");
        Objects.requireNonNull(workspaceId, "workspaceId must not be null");

        Instant deadline = clock.instant().plusMillis(budgetMs);
        String correlationId = resolveCorrelationId();
        String path = PATH_WORKSPACES_PREFIX + workspaceId + "/members/" + userId;

        HttpResponse<String> response = executeWithBudget(
                deadline,
                remaining -> buildBaseRequest(path, correlationId, deadline, remaining)
                        .GET()
                        .build(),
                "AuthApi.isWorkspaceMember"
        );

        if (response.statusCode() == 404) {
            return false;
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "AuthApi.isWorkspaceMember failed with HTTP " + response.statusCode());
        }
        try {
            JsonNode root = objectMapper.readTree(response.body());
            JsonNode memberNode = root == null ? null : root.get("member");
            if (memberNode == null || !memberNode.isBoolean()) {
                throw new IllegalStateException("AuthApi.isWorkspaceMember returned malformed response");
            }
            return memberNode.asBoolean();
        } catch (IOException e) {
            throw new IllegalStateException("AuthApi.isWorkspaceMember returned invalid JSON", e);
        }
    }

    public long connectTimeoutMs() {
        return connectTimeoutMs;
    }

    public long budgetMs() {
        return budgetMs;
    }

    private Map<UUID, UserSummary> parseUsersBatchResponse(String body, Set<UUID> requestedIds) {
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isObject()) {
                throw new IllegalStateException("Incomplete findUsers batch response: expected JSON object");
            }
            JsonNode completeNode = root.get("complete");
            if (completeNode == null || !completeNode.isBoolean() || !completeNode.asBoolean()) {
                throw new IllegalStateException("Incomplete findUsers batch response from Auth");
            }
            JsonNode usersNode = root.get("users");
            if (usersNode == null || !usersNode.isArray()) {
                throw new IllegalStateException("Incomplete findUsers batch response: missing users array");
            }

            Map<UUID, UserSummary> result = new LinkedHashMap<>();
            for (JsonNode node : usersNode) {
                if (node == null || !node.isObject()
                        || !node.hasNonNull("id")
                        || !node.hasNonNull("email")
                        || !node.hasNonNull("fullName")) {
                    throw new IllegalStateException("Incomplete user record in AuthApi.findUsers batch response");
                }
                UUID id = UUID.fromString(node.get("id").asText());
                if (!requestedIds.contains(id)) {
                    throw new IllegalStateException("Unexpected user id in AuthApi.findUsers batch response: " + id);
                }
                String avatarUrl = node.hasNonNull("avatarUrl") ? node.get("avatarUrl").asText() : null;
                result.put(id, new UserSummary(
                        id,
                        node.get("email").asText(),
                        node.get("fullName").asText(),
                        avatarUrl
                ));
            }
            return Map.copyOf(result);
        } catch (IOException | IllegalArgumentException e) {
            if (e instanceof IllegalStateException ise) {
                throw ise;
            }
            throw new IllegalStateException("AuthApi.findUsers returned malformed batch payload", e);
        }
    }

    private List<WorkspaceSummary> parseWorkspacesResponse(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            if (root == null || !root.isArray()) {
                throw new IllegalStateException("AuthApi.findWorkspacesForUser expected JSON array");
            }
            List<WorkspaceSummary> workspaces = new ArrayList<>();
            for (JsonNode node : root) {
                if (node == null || !node.isObject()
                        || !node.hasNonNull("id")
                        || !node.hasNonNull("name")
                        || !node.hasNonNull("slug")
                        || !node.hasNonNull("role")
                        || !node.hasNonNull("createdAt")) {
                    throw new IllegalStateException("Malformed workspace record in AuthApi.findWorkspacesForUser");
                }
                UUID defaultBoardId = node.hasNonNull("defaultBoardId")
                        ? UUID.fromString(node.get("defaultBoardId").asText())
                        : null;
                workspaces.add(new WorkspaceSummary(
                        UUID.fromString(node.get("id").asText()),
                        node.get("name").asText(),
                        node.get("slug").asText(),
                        node.get("role").asText(),
                        Instant.parse(node.get("createdAt").asText()),
                        defaultBoardId
                ));
            }
            return List.copyOf(workspaces);
        } catch (IOException | IllegalArgumentException e) {
            if (e instanceof IllegalStateException ise) {
                throw ise;
            }
            throw new IllegalStateException("AuthApi.findWorkspacesForUser returned invalid JSON", e);
        }
    }

    private HttpResponse<String> executeWithBudget(
            Instant deadline,
            RequestBuilderFactory requestFactory,
            String operation
    ) {
        int attempt = 0;
        while (true) {
            attempt++;
            long remainingMs = Duration.between(clock.instant(), deadline).toMillis();
            if (remainingMs <= 0) {
                throw new IllegalStateException(operation + " deadline budget exhausted before request");
            }
            HttpRequest request = requestFactory.build(remainingMs);
            try {
                return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (ConnectException e) {
                long afterFailureMs = Duration.between(clock.instant(), deadline).toMillis();
                if (attempt == 1 && afterFailureMs > 0) {
                    continue;
                }
                throw new IllegalStateException(operation + " failed to connect within budget", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(operation + " interrupted", e);
            } catch (IOException e) {
                throw new IllegalStateException(operation + " I/O failure", e);
            }
        }
    }

    private HttpRequest.Builder buildBaseRequest(
            String path,
            String correlationId,
            Instant deadline,
            long remainingMs
    ) {
        URI target = baseUri.resolve(path);
        return HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(remainingMs))
                .header(SplitAuthHeaders.HEADER_CALLER_SERVICE, CALLER_SERVICE)
                .header(SplitAuthHeaders.HEADER_CORRELATION_ID, correlationId)
                .header(SplitAuthHeaders.HEADER_DEADLINE_EPOCH_MS, Long.toString(deadline.toEpochMilli()))
                .header("Accept", "application/json");
    }

    private String resolveCorrelationId() {
        String id = correlationIdSupplier.get();
        if (id == null || id.isBlank()) {
            return UUID.randomUUID().toString();
        }
        return id.trim();
    }

    private static HttpClient createHttpClient(long connectTimeoutMs) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                .build();
    }

    private static URI normalizeBaseUri(URI baseUri) {
        Objects.requireNonNull(baseUri, "baseUri must not be null");
        if (baseUri.getScheme() == null || baseUri.getHost() == null) {
            throw new IllegalArgumentException("baseUri must be an absolute HTTP/HTTPS URI: " + baseUri);
        }
        String raw = baseUri.toString();
        return raw.endsWith("/") ? URI.create(raw.substring(0, raw.length() - 1)) : baseUri;
    }

    private static long validateConnectTimeout(long connectTimeoutMs) {
        if (connectTimeoutMs <= 0 || connectTimeoutMs > SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS) {
            throw new IllegalArgumentException(
                    "connectTimeoutMs must be in (0, " + SplitAuthHeaders.INTERNAL_CONNECT_TIMEOUT_MS + "]");
        }
        return connectTimeoutMs;
    }

    private static long validateBudget(long budgetMs, long connectTimeoutMs) {
        if (budgetMs <= 0 || budgetMs > SplitAuthHeaders.INTERNAL_BUDGET_MS) {
            throw new IllegalArgumentException(
                    "budgetMs must be in (0, " + SplitAuthHeaders.INTERNAL_BUDGET_MS + "]");
        }
        if (connectTimeoutMs > budgetMs) {
            throw new IllegalArgumentException("connectTimeoutMs must not exceed budgetMs");
        }
        return budgetMs;
    }

    @FunctionalInterface
    private interface RequestBuilderFactory {
        HttpRequest build(long remainingMs);
    }
}
