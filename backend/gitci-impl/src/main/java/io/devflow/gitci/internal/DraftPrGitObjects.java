package io.devflow.gitci.internal;

import static io.devflow.ai.api.DraftPrSuggestion.MAX_FILES;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class DraftPrGitObjects implements AutoCloseable {
    private static final int MAX_TREE_ENTRIES = 100_000;
    private static final int MAX_REQUESTS = 8;
    private static final long TOTAL_DEADLINE_NANOS = Duration.ofSeconds(20).toNanos();
    private static final long REQUEST_TIMEOUT_NANOS = Duration.ofSeconds(2).toNanos();
    private static final int MAX_BRANCH_SEGMENTS = 32;
    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}");
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern BRANCH_SEGMENT = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9._~-]{8,4096}");

    private final GitHubAppTransport transport;
    private final GitHubAppTransport.Exchange exchange;
    private final ObjectMapper json;

    @Autowired
    DraftPrGitObjects(ObjectMapper json) {
        this(json, true);
    }

    DraftPrGitObjects(GitHubAppTransport.Exchange exchange) {
        this(new ObjectMapper(), exchange);
    }

    private DraftPrGitObjects(ObjectMapper json, boolean createTransport) {
        this.json = json;
        this.transport = createTransport ? new GitHubAppTransport(json) : null;
        this.exchange = createTransport ? transport::exchange : null;
    }

    private DraftPrGitObjects(ObjectMapper json, GitHubAppTransport.Exchange exchange) {
        this.json = json;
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

    Tree createTree(DraftPrAdmission.Scope scope, String credential,
            Operation operation, Runnable beforeMutation) {
        String repository = validateScope(scope, credential);
        if (operation == null) {
            throw invalid();
        }
        Call call = new Call();
        TreeSnapshot base = verifyBase(repository, scope.remoteId(), credential, operation, call);
        String body = treeBody(operation, base);
        GitHubAppTransport.Reply reply = call.mutate("/repos/" + repository + "/git/trees", credential, body, beforeMutation);
        try {
            JsonNode payload = successObject(reply);
            return new Tree(requiredText(payload, "sha"));
        } catch (PublishFailure failure) {
            throw uncertain();
        }
    }

    Commit createCommit(DraftPrAdmission.Scope scope, String credential,
            Operation operation, Tree tree, Runnable beforeMutation) {
        String repository = validateScope(scope, credential);
        if (operation == null || tree == null) {
            throw invalid();
        }
        Call call = new Call();
        TreeSnapshot base = verifyBase(repository, scope.remoteId(), credential, operation, call);
        verifyCreatedTree(tree.sha(), operation, base, credential, repository, call);
        String body = commitBody(operation, tree.sha());
        GitHubAppTransport.Reply reply = call.mutate("/repos/" + repository + "/git/commits", credential, body, beforeMutation);
        try {
            JsonNode payload = successObject(reply);
            String commitSha = requireSha(requiredText(payload, "sha"));
            JsonNode treeNode = requiredObject(payload, "tree");
            if (!tree.sha().equals(requireSha(requiredText(treeNode, "sha")))) {
                throw invalid();
            }
            JsonNode parents = payload.get("parents");
            if (parents == null || !parents.isArray() || parents.size() != 1
                    || !parents.get(0).isObject()) {
                throw invalid();
            }
            String parent = requireSha(requiredText(parents.get(0), "sha"));
            if (!operation.baseSha().equals(parent)) {
                throw invalid();
            }
            return new Commit(commitSha, tree.sha());
        } catch (PublishFailure failure) {
            throw uncertain();
        }
    }

    Head createRef(DraftPrAdmission.Scope scope, String credential,
            Operation operation, Tree tree, Commit commit, Runnable beforeMutation) {
        String repository = validateScope(scope, credential);
        if (operation == null || tree == null || commit == null || !tree.sha().equals(commit.treeSha())) {
            throw invalid();
        }
        Call call = new Call();
        TreeSnapshot base = verifyBase(repository, scope.remoteId(), credential, operation, call);
        verifyCreatedTree(tree.sha(), operation, base, credential, repository, call);
        verifyCommit(commit.sha(), commit.treeSha(), operation.baseSha(), credential, repository, call);
        verifyNoHeadRef(operation, credential, repository, call);
        String refName = headRef(operation);
        String body = refBody(refName, commit.sha());
        GitHubAppTransport.Reply reply = call.mutate("/repos/" + repository + "/git/refs", credential, body, beforeMutation);
        try {
            JsonNode payload = successObject(reply);
            if (!refName.equals(requiredText(payload, "ref"))) {
                throw invalid();
            }
            JsonNode object = requiredObject(payload, "object");
            if (!"commit".equals(requiredText(object, "type"))) {
                throw invalid();
            }
            if (!commit.sha().equals(requireSha(requiredText(object, "sha")))) {
                throw invalid();
            }
            return new Head(refName, commit.sha());
        } catch (PublishFailure failure) {
            throw uncertain();
        }
    }

    String verifyForPullRequest(DraftPrAdmission.Scope scope, String credential,
                                Operation operation, Commit commit) {
        String repository = validateScope(scope, credential);
        if (operation == null || commit == null) {
            throw invalid();
        }
        Call call = new Call();
        TreeSnapshot base = verifyBase(repository, scope.remoteId(), credential, operation, call);
        verifyCreatedTree(commit.treeSha(), operation, base, credential, repository, call);
        verifyCommit(commit.sha(), commit.treeSha(), operation.baseSha(), credential, repository, call);
        verifyHeadRef(operation, commit.sha(), credential, repository, call);
        return repository;
    }

    static GitHubAppTransport.Reply sendMutation(GitHubAppTransport.Exchange exchange, String path,
                                                 String credential, String body) {
        try {
            GitHubAppTransport.Reply reply = exchange.exchange(path, credential, body,
                    Duration.ofNanos(REQUEST_TIMEOUT_NANOS));
            if (reply == null) {
                throw uncertain();
            }
            return reply;
        } catch (GitHubAppTransport.ProviderFailure failure) {
            throw mutationFailure(failure);
        } catch (IOException failure) {
            throw uncertain();
        }
    }

    static JsonNode successObject(GitHubAppTransport.Reply reply) {
        if (reply == null || reply.hasNext()) {
            throw invalid();
        }
        JsonNode payload = reply.payload();
        if (payload == null || !payload.isObject()) {
            throw invalid();
        }
        return payload;
    }

    static PublishFailure invalid() {
        return new PublishFailure(FailureCode.INVALID, null);
    }

    static PublishFailure uncertain() {
        return new PublishFailure(FailureCode.UNCERTAIN, null);
    }

    private TreeSnapshot verifyBase(String repository, long remoteId, String credential,
                                    Operation operation, Call call) {
        JsonNode repositoryPayload = getObject(call, "/repos/" + repository, credential);
        if (requiredLong(repositoryPayload, "id") != remoteId
                || !repository.equals(requiredText(repositoryPayload, "full_name"))
                || !operation.baseBranch().equals(
                        requiredText(repositoryPayload, "default_branch"))) {
            throw drift();
        }

        String baseRef = "refs/heads/" + operation.baseBranch();
        JsonNode ref = getObject(call, "/repos/" + repository + "/git/ref/heads/"
                + operation.baseBranch(), credential);
        if (!baseRef.equals(requiredText(ref, "ref"))) {
            throw drift();
        }
        JsonNode refObject = requiredObject(ref, "object");
        if (!"commit".equals(requiredText(refObject, "type"))
                || !operation.baseSha().equals(requireSha(requiredText(refObject, "sha")))) {
            throw drift();
        }

        JsonNode commit = getObject(call, "/repos/" + repository + "/git/commits/"
                + operation.baseSha(), credential);
        if (!operation.baseSha().equals(requireSha(requiredText(commit, "sha")))) {
            throw drift();
        }
        JsonNode commitTree = requiredObject(commit, "tree");
        if (!operation.baseTreeSha().equals(requireSha(requiredText(commitTree, "sha")))) {
            throw drift();
        }

        JsonNode treePayload = getObject(call, "/repos/" + repository + "/git/trees/"
                + operation.baseTreeSha() + "?recursive=1", credential);
        TreeSnapshot snapshot = readTreeSnapshot(treePayload, operation.baseTreeSha());
        validateBaseTargets(snapshot, operation);
        return snapshot;
    }

    private void verifyCreatedTree(String treeSha, Operation operation, TreeSnapshot base,
                                   String credential, String repository, Call call) {
        JsonNode treePayload = getObject(call, "/repos/" + repository + "/git/trees/"
                + treeSha + "?recursive=1", credential);
        TreeSnapshot snapshot = readTreeSnapshot(treePayload, treeSha);
        Map<String, byte[]> files = operation.files();
        Set<String> affectedDirectories = snapshot.requireTargets(files.keySet());
        if (!snapshot.entries().keySet().equals(base.entries().keySet())) {
            throw conflict();
        }
        for (Map.Entry<String, TreeEntry> before : base.entries().entrySet()) {
            String path = before.getKey();
            if (!files.containsKey(path) && !affectedDirectories.contains(path)
                    && !before.getValue().equals(snapshot.entries().get(path))) {
                throw conflict();
            }
        }
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            String path = file.getKey();
            TreeEntry entry = snapshot.entries().get(path);
            if (!base.entries().get(path).mode().equals(entry.mode())
                    || !entry.sha().equals(gitBlobSha(file.getValue()))) {
                throw conflict();
            }
        }
    }

    private void verifyCommit(String commitSha, String expectedTree, String expectedParent,
                              String credential, String repository, Call call) {
        JsonNode commit = getObject(call, "/repos/" + repository + "/git/commits/" + commitSha, credential);
        if (!commitSha.equals(requireSha(requiredText(commit, "sha")))) {
            throw drift();
        }
        JsonNode tree = requiredObject(commit, "tree");
        if (!expectedTree.equals(requireSha(requiredText(tree, "sha")))) {
            throw drift();
        }
        JsonNode parents = commit.get("parents");
        if (parents == null || !parents.isArray() || parents.size() != 1
                || !parents.get(0).isObject()
                || !expectedParent.equals(requireSha(requiredText(parents.get(0), "sha")))) {
            throw drift();
        }
    }

    private void verifyNoHeadRef(Operation operation, String credential, String repository, Call call) {
        GitHubAppTransport.Reply reply = call.read(
                "/repos/" + repository + "/git/matching-refs/heads/" + headBranch(operation), credential);
        if (reply.hasNext()) {
            throw conflict();
        }
        JsonNode payload = reply.payload();
        if (payload == null || !payload.isArray()) {
            throw invalid();
        }
        if (payload.size() != 0) {
            throw conflict();
        }
    }

    private void verifyHeadRef(Operation operation, String commitSha,
                               String credential, String repository, Call call) {
        String expectedRef = headRef(operation);
        JsonNode ref = getObject(call, "/repos/" + repository + "/git/ref/heads/"
                + headBranch(operation), credential);
        if (!expectedRef.equals(requiredText(ref, "ref"))) {
            throw conflict();
        }
        JsonNode object = requiredObject(ref, "object");
        if (!"commit".equals(requiredText(object, "type"))
                || !commitSha.equals(requireSha(requiredText(object, "sha")))) {
            throw conflict();
        }
    }

    private void validateBaseTargets(TreeSnapshot snapshot, Operation operation) {
        Map<String, byte[]> files = operation.files();
        snapshot.requireTargets(files.keySet());
        boolean changed = false;
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            String path = file.getKey();
            TreeEntry entry = snapshot.entries().get(path);
            if (!entry.sha().equals(gitBlobSha(file.getValue()))) {
                changed = true;
            }
        }
        if (!changed) {
            throw invalid();
        }
    }

    static TreeSnapshot readTreeSnapshot(JsonNode payload, String expectedSha) {
        if (!expectedSha.equals(requireSha(requiredText(payload, "sha")))) {
            throw drift();
        }
        JsonNode truncated = payload.get("truncated");
        if (truncated == null || !truncated.isBoolean()) {
            throw invalid();
        }
        if (truncated.booleanValue()) {
            throw unsafe();
        }
        JsonNode entriesNode = payload.get("tree");
        if (entriesNode == null || !entriesNode.isArray() || entriesNode.size() > MAX_TREE_ENTRIES) {
            throw invalid();
        }
        Map<String, TreeEntry> entries = new HashMap<>();
        for (JsonNode raw : entriesNode) {
            if (raw == null || !raw.isObject()) {
                throw invalid();
            }
            String path = validateTreePath(requiredText(raw, "path"));
            String mode = requiredText(raw, "mode");
            String type = requiredText(raw, "type");
            String sha = requireSha(requiredText(raw, "sha"));
            String expectedType = switch (mode) {
                case "040000" -> "tree";
                case "100644", "100755", "120000" -> "blob";
                case "160000" -> "commit";
                default -> throw unsafe();
            };
            if (!expectedType.equals(type)) {
                throw unsafe();
            }
            if (entries.put(path, new TreeEntry(mode, sha)) != null) {
                throw unsafe();
            }
        }
        return new TreeSnapshot(Collections.unmodifiableMap(entries));
    }

    private String treeBody(Operation operation, TreeSnapshot base) {
        ObjectNode root = json.createObjectNode();
        root.put("base_tree", operation.baseTreeSha());
        ArrayNode entries = root.putArray("tree");
        Map<String, byte[]> files = operation.files();
        for (Map.Entry<String, byte[]> file : files.entrySet()) {
            ObjectNode entry = entries.addObject();
            entry.put("path", file.getKey());
            entry.put("mode", base.entries().get(file.getKey()).mode());
            entry.put("type", "blob");
            entry.put("content", decodeUtf8(file.getValue()));
        }
        return serialize(root);
    }

    private String commitBody(Operation operation, String treeSha) {
        ObjectNode root = json.createObjectNode();
        root.put("message", "DevFlow draft " + operation.operationId());
        root.put("tree", treeSha);
        ArrayNode parents = root.putArray("parents");
        parents.add(operation.baseSha());
        root.set("author", signature(operation.instant()));
        root.set("committer", signature(operation.instant()));
        return serialize(root);
    }

    private ObjectNode signature(Instant instant) {
        ObjectNode signature = json.createObjectNode();
        signature.put("name", "DevFlow");
        signature.put("email", "devflow@example.invalid");
        signature.put("date", DateTimeFormatter.ISO_INSTANT.format(instant));
        return signature;
    }

    private String refBody(String refName, String sha) {
        ObjectNode root = json.createObjectNode();
        root.put("ref", refName);
        root.put("sha", sha);
        return serialize(root);
    }

    private String serialize(JsonNode node) {
        try {
            return json.writeValueAsString(node);
        } catch (JsonProcessingException failure) {
            throw invalid();
        }
    }

    private JsonNode getObject(Call call, String path, String credential) {
        GitHubAppTransport.Reply reply = call.read(path, credential);
        if (reply.hasNext()) {
            throw invalid();
        }
        JsonNode payload = reply.payload();
        if (payload == null || !payload.isObject()) {
            throw invalid();
        }
        return payload;
    }

    private static String validateScope(DraftPrAdmission.Scope scope, String credential) {
        if (scope == null) {
            throw invalid();
        }
        if (credential == null || !CREDENTIAL.matcher(credential).matches() || scope.remoteId() <= 0) {
            throw denied();
        }
        return repositoryName(scope.repositoryName());
    }

    private static String repositoryName(String value) {
        if (value == null) {
            throw invalid();
        }
        String[] parts = value.split("/", -1);
        if (parts.length != 2 || !OWNER.matcher(parts[0]).matches()
                || !REPOSITORY.matcher(parts[1]).matches()
                || ".".equals(parts[1]) || "..".equals(parts[1])) {
            throw invalid();
        }
        return value;
    }

    private static String branch(String value) {
        if (value == null || value.length() > 1024) {
            throw invalid();
        }
        String[] segments = value.split("/", -1);
        if (segments.length == 0 || segments.length > MAX_BRANCH_SEGMENTS) {
            throw invalid();
        }
        for (String segment : segments) {
            if (!BRANCH_SEGMENT.matcher(segment).matches() || ".".equals(segment) || "..".equals(segment)) {
                throw invalid();
            }
        }
        return value;
    }

    private static String validateTreePath(String value) {
        if (value.indexOf('\0') >= 0) {
            throw invalid();
        }
        String[] segments = value.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || ".git".equalsIgnoreCase(segment)) {
                throw invalid();
            }
        }
        return value;
    }

    private static String validateOperationPath(String value) {
        try {
            return DraftPrPatch.validatePath(value);
        } catch (IllegalArgumentException failure) {
            throw invalid();
        }
    }

    private static String requireSha(String value) {
        if (value == null || !SHA.matcher(value).matches()) {
            throw invalid();
        }
        return value;
    }

    private static String requireToken(String value) {
        if (value == null || !CREDENTIAL.matcher(value).matches()) {
            throw denied();
        }
        return value;
    }

    private static String requiredText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual()) {
            throw invalid();
        }
        return value.textValue();
    }

    private static JsonNode requiredObject(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isObject()) {
            throw invalid();
        }
        return value;
    }

    private static long requiredLong(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalid();
        }
        return value.longValue();
    }

    private static String decodeUtf8(byte[] bytes) {
        if (bytes == null) {
            throw invalid();
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException failure) {
            throw invalid();
        }
    }

    static String gitBlobSha(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            digest.update(("blob " + content.length + "\0").getBytes(StandardCharsets.US_ASCII));
            digest.update(content);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw invalid();
        }
    }

    private static String headBranch(Operation operation) {
        return "devflow/draft-pr/" + operation.operationId();
    }

    private static String headRef(Operation operation) {
        return "refs/heads/" + headBranch(operation);
    }

    private static PublishFailure drift() {
        return new PublishFailure(FailureCode.DRIFT, null);
    }

    private static PublishFailure conflict() {
        return new PublishFailure(FailureCode.CONFLICT, null);
    }

    private static PublishFailure unsafe() {
        return new PublishFailure(FailureCode.UNSAFE, null);
    }

    private static PublishFailure denied() {
        return new PublishFailure(FailureCode.DENIED, null);
    }

    private static PublishFailure rateLimited(Instant retryAt) {
        return new PublishFailure(FailureCode.RATE_LIMITED, retryAt);
    }

    private static PublishFailure rejected() {
        return new PublishFailure(FailureCode.REJECTED, null);
    }

    private static PublishFailure readFailure(GitHubAppTransport.ProviderFailure failure) {
        return switch (failure.category()) {
            case QUOTA -> rateLimited(failure.retryAt());
            case UNAUTHORIZED -> denied();
            case REJECTED -> rejected();
            case INVALID -> invalid();
            case INTERRUPTED -> {
                Thread.currentThread().interrupt();
                yield unavailable();
            }
            default -> unavailable();
        };
    }

    private static PublishFailure mutationFailure(GitHubAppTransport.ProviderFailure failure) {
        return switch (failure.category()) {
            case QUOTA -> rateLimited(failure.retryAt());
            case UNAUTHORIZED -> denied();
            case REJECTED -> rejected();
            case INTERRUPTED -> {
                Thread.currentThread().interrupt();
                yield uncertain();
            }
            default -> uncertain();
        };
    }

    private static PublishFailure unavailable() {
        return new PublishFailure(FailureCode.UNAVAILABLE, null);
    }

    enum FailureCode {
        INVALID, DRIFT, CONFLICT, UNSAFE, DENIED, RATE_LIMITED, REJECTED, UNAVAILABLE, UNCERTAIN
    }

    static final class PublishFailure extends RuntimeException {
        private final FailureCode code;
        private final Instant retryAt;

        PublishFailure(FailureCode code, Instant retryAt) {
            super(code.name());
            this.code = code;
            this.retryAt = retryAt;
        }

        FailureCode code() {
            return code;
        }

        Instant retryAt() {
            return retryAt;
        }

        @Override
        public String toString() {
            return "Draft PR publish failure: " + code.name();
        }
    }

    record Operation(UUID operationId, Instant instant, String baseBranch,
                     String baseSha, String baseTreeSha, Map<String, byte[]> files) {
        Operation {
            if (operationId == null || instant == null) {
                throw invalid();
            }
            baseBranch = branch(baseBranch);
            baseSha = requireSha(baseSha);
            baseTreeSha = requireSha(baseTreeSha);
            if (files == null || files.isEmpty() || files.size() > MAX_FILES) {
                throw invalid();
            }
            TreeMap<String, byte[]> copy = new TreeMap<>();
            for (Map.Entry<String, byte[]> entry : files.entrySet()) {
                String path = validateOperationPath(entry.getKey());
                byte[] content = entry.getValue();
                if (content == null) {
                    throw invalid();
                }
                copy.put(path, content.clone());
            }
            try {
                DraftPrPatch.validatePathSet(copy.keySet());
                DraftPrPatch.validateFileBounds(copy);
            } catch (IllegalArgumentException failure) {
                throw invalid();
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
            return "Draft PR operation";
        }
    }

    record Tree(String sha) {
        Tree {
            sha = requireSha(sha);
        }

        @Override
        public String toString() {
            return "Draft Git tree";
        }
    }

    record Commit(String sha, String treeSha) {
        Commit {
            sha = requireSha(sha);
            treeSha = requireSha(treeSha);
        }

        @Override
        public String toString() {
            return "Draft Git commit";
        }
    }

    record Head(String ref, String sha) {
        Head {
            if (ref == null || ref.isEmpty()) {
                throw invalid();
            }
            sha = requireSha(sha);
        }

        @Override
        public String toString() {
            return "Draft Git head";
        }
    }

    record TreeSnapshot(Map<String, TreeEntry> entries) {
        Set<String> requireTargets(Set<String> paths) {
            Map<String, String> requiredByFoldedPath = new HashMap<>();
            Set<String> parents = new HashSet<>();
            for (String path : paths) {
                validateOperationPath(path);
                TreeEntry target = entries.get(path);
                if (target == null || !target.regularBlob()) {
                    throw unsafe();
                }
                requiredByFoldedPath.put(path.toLowerCase(Locale.ROOT), path);
                for (int slash = path.indexOf('/'); slash >= 0; slash = path.indexOf('/', slash + 1)) {
                    String parent = path.substring(0, slash);
                    TreeEntry directory = entries.get(parent);
                    if (directory == null || !"040000".equals(directory.mode())) {
                        throw unsafe();
                    }
                    requiredByFoldedPath.put(parent.toLowerCase(Locale.ROOT), parent);
                    parents.add(parent);
                }
            }
            for (String path : entries.keySet()) {
                String required = requiredByFoldedPath.get(path.toLowerCase(Locale.ROOT));
                if (required != null && !required.equals(path)) {
                    throw unsafe();
                }
            }
            return parents;
        }
    }

    record TreeEntry(String mode, String sha) {
        boolean regularBlob() {
            return "100644".equals(mode) || "100755".equals(mode);
        }
    }

    private final class Call {
        private final long deadline = System.nanoTime() + TOTAL_DEADLINE_NANOS;
        private int requests;

        GitHubAppTransport.Reply read(String path, String credential) {
            Duration timeout = timeout();
            try {
                return exchange.exchange(path, credential, null, timeout);
            } catch (GitHubAppTransport.ProviderFailure failure) {
                throw readFailure(failure);
            } catch (IOException failure) {
                throw unavailable();
            }
        }

        GitHubAppTransport.Reply mutate(String path, String credential, String body, Runnable beforeMutation) {
            timeout();
            beforeMutation.run();
            return sendMutation(exchange, path, credential, body);
        }

        private Duration timeout() {
            if (++requests > MAX_REQUESTS) {
                throw unavailable();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw unavailable();
            }
            return Duration.ofNanos(Math.min(remaining, REQUEST_TIMEOUT_NANOS));
        }
    }
}
