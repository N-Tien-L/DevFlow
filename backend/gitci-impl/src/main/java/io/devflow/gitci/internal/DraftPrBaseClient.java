package io.devflow.gitci.internal;

import static io.devflow.ai.api.DraftPrSuggestion.MAX_FILES;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class DraftPrBaseClient implements AutoCloseable {
    private static final int MAX_REQUESTS = 16;
    private static final int MAX_BRANCH_SEGMENTS = 32;
    private static final long MAX_TOTAL_BYTES = 1_048_576L;
    private static final long TOTAL_DEADLINE_NANOS = Duration.ofSeconds(10).toNanos();
    private static final long REQUEST_TIMEOUT_NANOS = Duration.ofSeconds(2).toNanos();
    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}");
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern BRANCH_SEGMENT = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");

    private final GitHubAppTransport transport;
    private final GitHubAppTransport.Exchange exchange;

    @Autowired
    DraftPrBaseClient(ObjectMapper json) {
        this.transport = new GitHubAppTransport(json);
        this.exchange = transport::exchange;
    }

    DraftPrBaseClient(GitHubAppTransport.Exchange exchange) {
        this.transport = null;
        this.exchange = exchange;
    }

    @Override
    @PreDestroy
    public void close() {
        if (transport != null) {
            transport.close();
        }
    }

    Base fetch(DraftPrAdmission.Scope scope, String credential, List<String> paths) {
        if (scope == null || credential == null || paths == null || paths.isEmpty() || paths.size() > MAX_FILES) {
            throw DraftPrPreviewException.unusable();
        }
        String repositoryName = repositoryName(scope.repositoryName());
        Set<String> wanted = new HashSet<>(paths);
        if (wanted.size() != paths.size()) {
            throw DraftPrPreviewException.unusable();
        }

        long deadline = System.nanoTime() + TOTAL_DEADLINE_NANOS;
        int[] requests = {0};
        JsonNode repository = object(read("/repos/" + repositoryName, credential, deadline, requests));
        if (!positive(repository.path("id"), scope.remoteId())
                || !repositoryName.equals(repository.path("full_name").textValue())) {
            throw DraftPrPreviewException.unusable();
        }
        String branch = branch(repository.path("default_branch").textValue());

        JsonNode ref = object(read("/repos/" + repositoryName + "/git/ref/heads/" + branch,
                credential, deadline, requests));
        if (!("refs/heads/" + branch).equals(ref.path("ref").textValue())) {
            throw DraftPrPreviewException.unusable();
        }
        JsonNode refObject = object(ref.path("object"));
        if (!"commit".equals(refObject.path("type").textValue())) {
            throw DraftPrPreviewException.unusable();
        }
        String baseSha = sha(refObject.path("sha").textValue());

        JsonNode commit = object(read("/repos/" + repositoryName + "/git/commits/" + baseSha,
                credential, deadline, requests));
        if (!baseSha.equals(commit.path("sha").textValue())) {
            throw DraftPrPreviewException.unusable();
        }
        String treeSha = sha(object(commit.path("tree")).path("sha").textValue());

        JsonNode tree = object(read("/repos/" + repositoryName + "/git/trees/" + treeSha + "?recursive=1",
                credential, deadline, requests));
        DraftPrGitObjects.TreeSnapshot snapshot;
        try {
            snapshot = DraftPrGitObjects.readTreeSnapshot(tree, treeSha);
            snapshot.requireTargets(wanted);
        } catch (DraftPrGitObjects.PublishFailure invalidTree) {
            throw DraftPrPreviewException.unusable();
        }

        TreeMap<String, byte[]> files = new TreeMap<>();
        long[] total = {0};
        for (String path : new TreeSet<>(wanted)) {
            String blobSha = snapshot.entries().get(path).sha();
            files.put(path, blob(repositoryName, blobSha, credential, deadline, requests, total));
        }
        return new Base(branch, baseSha, treeSha, files);
    }

    private byte[] blob(String repositoryName, String blobSha, String credential, long deadline,
            int[] requests, long[] total) {
        JsonNode payload = object(read("/repos/" + repositoryName + "/git/blobs/" + blobSha,
                credential, deadline, requests));
        if (!blobSha.equals(payload.path("sha").textValue())
                || !"base64".equals(payload.path("encoding").textValue())
                || !payload.path("content").isTextual() || !payload.path("size").isIntegralNumber()
                || !payload.path("size").canConvertToLong()) {
            throw DraftPrPreviewException.unusable();
        }
        long declaredSize = payload.path("size").longValue();
        if (declaredSize < 0 || declaredSize > DraftPrPatch.MAX_FILE_BYTES
                || total[0] + declaredSize > MAX_TOTAL_BYTES) {
            throw DraftPrPreviewException.unusable();
        }
        String content = payload.path("content").textValue().replace("\n", "").replace("\r", "");
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(content);
        } catch (IllegalArgumentException invalid) {
            throw DraftPrPreviewException.unusable();
        }
        if (decoded.length != declaredSize || decoded.length > DraftPrPatch.MAX_FILE_BYTES
                || total[0] + decoded.length > MAX_TOTAL_BYTES
                || !blobSha.equals(DraftPrGitObjects.gitBlobSha(decoded))) {
            throw DraftPrPreviewException.unusable();
        }
        total[0] += decoded.length;
        return decoded;
    }

    private JsonNode read(String path, String credential, long deadline, int[] requests) {
        if (++requests[0] > MAX_REQUESTS) {
            throw DraftPrPreviewException.unavailable();
        }
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            throw DraftPrPreviewException.unavailable();
        }
        Duration timeout = Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT_NANOS));
        try {
            GitHubAppTransport.Reply reply = exchange.exchange(path, credential, null, timeout);
            return reply == null ? null : reply.payload();
        } catch (GitHubAppTransport.ProviderFailure failure) {
            throw providerFailure(failure);
        } catch (IOException network) {
            throw DraftPrPreviewException.unavailable();
        }
    }

    private static RuntimeException providerFailure(GitHubAppTransport.ProviderFailure failure) {
        return switch (failure.category()) {
            case QUOTA -> DraftPrPreviewException.providerRateLimited(retrySeconds(failure.retryAt()));
            case UNAUTHORIZED, REJECTED -> GitCiReadException.draftAccessDenied();
            case INVALID -> DraftPrPreviewException.unusable();
            case INTERRUPTED -> {
                Thread.currentThread().interrupt();
                yield DraftPrPreviewException.unavailable(5L);
            }
            default -> DraftPrPreviewException.unavailable(5L);
        };
    }

    private static long retrySeconds(Instant retryAt) {
        if (retryAt == null) {
            return 60L;
        }
        long seconds = Duration.between(Instant.now(), retryAt).toSeconds();
        return Math.clamp(seconds, 1L, 3600L);
    }

    private static String repositoryName(String value) {
        if (value == null) {
            throw DraftPrPreviewException.unusable();
        }
        String[] parts = value.split("/", -1);
        if (parts.length != 2 || !OWNER.matcher(parts[0]).matches()
                || !REPOSITORY.matcher(parts[1]).matches() || ".".equals(parts[1]) || "..".equals(parts[1])) {
            throw DraftPrPreviewException.unusable();
        }
        return value;
    }

    private static String branch(String value) {
        if (value == null || value.isEmpty() || value.length() > 1024) {
            throw DraftPrPreviewException.unusable();
        }
        String[] segments = value.split("/", -1);
        if (segments.length > MAX_BRANCH_SEGMENTS) {
            throw DraftPrPreviewException.unusable();
        }
        for (String segment : segments) {
            if (!BRANCH_SEGMENT.matcher(segment).matches() || ".".equals(segment) || "..".equals(segment)) {
                throw DraftPrPreviewException.unusable();
            }
        }
        return value;
    }

    private static String sha(String value) {
        if (value == null || !SHA.matcher(value).matches()) {
            throw DraftPrPreviewException.unusable();
        }
        return value;
    }

    private static boolean positive(JsonNode value, long expected) {
        return expected > 0 && value.isIntegralNumber() && value.canConvertToLong()
                && value.longValue() == expected;
    }

    private static JsonNode object(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw DraftPrPreviewException.unusable();
        }
        return node;
    }

    record Base(String branch, String baseSha, String baseTreeSha, Map<String, byte[]> files) {
        Base {
            Objects.requireNonNull(branch, "branch");
            Objects.requireNonNull(baseSha, "baseSha");
            Objects.requireNonNull(baseTreeSha, "baseTreeSha");
            Objects.requireNonNull(files, "files");
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            files = Collections.unmodifiableMap(copy);
        }

        @Override
        public Map<String, byte[]> files() {
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                copy.put(entry.getKey(), entry.getValue().clone());
            }
            return Collections.unmodifiableMap(copy);
        }

        @Override
        public String toString() {
            return "Draft PR base";
        }
    }
}
