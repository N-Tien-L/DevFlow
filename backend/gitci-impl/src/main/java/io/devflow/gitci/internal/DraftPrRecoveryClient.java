package io.devflow.gitci.internal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class DraftPrRecoveryClient implements AutoCloseable {
    private static final int MAX_REQUESTS = 32;
    private static final int MAX_PR_PAGES = 10;
    private static final int MAX_PR_PAGE_SIZE = 100;
    private static final long TOTAL_DEADLINE_NANOS = Duration.ofSeconds(20).toNanos();
    private static final long REQUEST_TIMEOUT_NANOS = Duration.ofSeconds(2).toNanos();
    private static final Pattern OWNER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9-]{0,38}");
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern BRANCH_SEGMENT = Pattern.compile("[A-Za-z0-9._-]{1,100}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern CREDENTIAL = Pattern.compile("[A-Za-z0-9._~-]{8,4096}");
    private static final int MAX_BRANCH_SEGMENTS = 32;

    private final GitHubAppTransport transport;
    private final GitHubAppTransport.Exchange exchange;

    @Autowired
    DraftPrRecoveryClient(ObjectMapper json) {
        this.transport = new GitHubAppTransport(json);
        this.exchange = transport::exchange;
    }

    DraftPrRecoveryClient(GitHubAppTransport.Exchange exchange) {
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

    DraftPrReconciliation.Observation reconcile(DraftPrAdmission.Scope scope,
            String credential, DraftPrOperation.Status operation, String baseBranch) {
        if (credential == null || !CREDENTIAL.matcher(credential).matches()) {
            throw GitCiReadException.draftAccessDenied();
        }
        try {
            requireOperation(scope, operation);
            String repository = repositoryName(scope.repositoryName());
            String branch = branch(baseBranch);
            return new Run(scope.remoteId(), credential, operation, repository, branch).execute();
        } catch (ConflictSignal signal) {
            return new DraftPrReconciliation.Conflict(signal.reason());
        }
    }

    /**
     * Read-only evidence for a previously verified head commit. A PR's live base SHA can move
     * after dispatch, so the stored expected head is checked against the provider's exact PR.
     */
    DraftPrReconciliation.Observation observePullRequest(long remoteId, String name, String credential,
            DraftPrOperation.Status operation) {
        if (credential == null || !CREDENTIAL.matcher(credential).matches()) {
            throw GitCiReadException.draftAccessDenied();
        }
        try {
            Run run = new Run(remoteId, credential, operation, repositoryName(name), branch(operation.baseRef()));
            PullRequest pull = run.findPullRequest(false);
            return pull == null
                    ? new DraftPrReconciliation.Conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_UNRESOLVED)
                    : new DraftPrReconciliation.VerifiedPullRequest(
                            pull.number(), pull.url(), pull.baseDrift());
        } catch (ConflictSignal signal) {
            return new DraftPrReconciliation.Conflict(signal.reason());
        }
    }

    private static void requireOperation(DraftPrAdmission.Scope scope,
            DraftPrOperation.Status operation) {
        if (scope == null || operation == null || operation.id() == null
                || operation.stage() == null || scope.actorId() == null
                || scope.workspaceId() == null || scope.repositoryId() == null
                || scope.taskId() == null || scope.remoteId() <= 0
                || !scope.actorId().equals(operation.actorId())
                || !scope.workspaceId().equals(operation.workspaceId())
                || !scope.repositoryId().equals(operation.repositoryId())
                || !scope.taskId().equals(operation.taskId())) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        if (!validSha(operation.baseSha())) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        if (operation.expectedTreeSha() != null && !validSha(operation.expectedTreeSha())) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        if (operation.expectedCommitSha() != null
                && (!validSha(operation.expectedCommitSha())
                    || operation.expectedTreeSha() == null)) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        if (operation.prNumber() != null && operation.prNumber() <= 0) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
    }

    private static String repositoryName(String value) {
        if (value == null) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        String[] parts = value.split("/", -1);
        if (parts.length != 2 || !OWNER.matcher(parts[0]).matches()
                || !REPOSITORY.matcher(parts[1]).matches()
                || ".".equals(parts[1]) || "..".equals(parts[1])) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
        }
        return value;
    }

    private static String branch(String value) {
        if (value == null || value.isEmpty() || value.length() > 1024) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
        }
        String[] segments = value.split("/", -1);
        if (segments.length == 0 || segments.length > MAX_BRANCH_SEGMENTS) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
        }
        for (String segment : segments) {
            if (!BRANCH_SEGMENT.matcher(segment).matches()
                    || ".".equals(segment) || "..".equals(segment)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
            }
        }
        return value;
    }

    private static boolean validSha(String value) {
        return value != null && SHA.matcher(value).matches();
    }

    private static ConflictSignal conflict(DraftPrReconciliation.Conflict.Reason reason) {
        return new ConflictSignal(reason);
    }

    private static String sha(String value) {
        if (!validSha(value)) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        return value;
    }

    private static String requiredText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual()) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        return value.textValue();
    }

    private static String requiredSha(JsonNode object, String field) {
        return sha(requiredText(object, field));
    }

    private static JsonNode requiredObject(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isObject()) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        return value;
    }

    private static boolean requiredBoolean(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isBoolean()) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        return value.booleanValue();
    }

    private static long positiveLong(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        long result = value.longValue();
        if (result <= 0) {
            throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
        }
        return result;
    }

    private static String encodeQuery(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static RuntimeException readFailure(GitHubAppTransport.ProviderFailure failure) {
        return switch (failure.category()) {
            case QUOTA -> DraftPrPreviewException.providerRateLimited(
                    retrySeconds(failure.retryAt()));
            case UNAUTHORIZED, REJECTED -> GitCiReadException.draftAccessDenied();
            case INVALID -> conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
            case INTERRUPTED -> {
                Thread.currentThread().interrupt();
                yield GitCiReadException.unavailable();
            }
            default -> GitCiReadException.unavailable();
        };
    }

    private static long retrySeconds(Instant retryAt) {
        if (retryAt == null) {
            return 60L;
        }
        long seconds = Duration.between(Instant.now(), retryAt).getSeconds();
        return Math.clamp(seconds, 1L, 3600L);
    }

    private final class Run {
        private final long remoteId;
        private final DraftPrOperation.Status operation;
        private final String repository;
        private final String baseBranch;
        private final String headBranch;
        private final Call call;

        private Run(long remoteId, String credential,
                DraftPrOperation.Status operation, String repository, String baseBranch) {
            this.remoteId = remoteId;
            this.operation = operation;
            this.repository = repository;
            this.baseBranch = baseBranch;
            this.headBranch = "devflow/draft-pr/" + operation.id();
            this.call = new Call(credential);
        }

        DraftPrReconciliation.Observation execute() {
            verifyRepository();
            verifyBase();
            verifyOptionalTree();
            verifyOptionalCommit();
            boolean refExists = verifyHeadReference();
            PullRequest pullRequest = findPullRequest(true);
            if (pullRequest != null) {
                return new DraftPrReconciliation.VerifiedPullRequest(
                        pullRequest.number(), pullRequest.url(), pullRequest.baseDrift());
            }
            return withoutPullRequest(refExists);
        }

        private void verifyRepository() {
            JsonNode payload = object("/repos/" + repository);
            long reportedId = positiveLong(payload, "id");
            String fullName = requiredText(payload, "full_name");
            if (reportedId != remoteId || !repository.equals(fullName)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.REPOSITORY_DRIFT);
            }
        }

        private void verifyBase() {
            JsonNode refs = array("/repos/" + repository + "/git/matching-refs/heads/"
                    + baseBranch);
            String expectedRef = "refs/heads/" + baseBranch;
            JsonNode found = null;
            for (JsonNode raw : refs) {
                if (raw == null || !raw.isObject()) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
                }
                if (expectedRef.equals(requiredText(raw, "ref"))) {
                    if (found != null) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
                    }
                    found = raw;
                }
            }
            if (found == null) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
            }
            JsonNode object = requiredObject(found, "object");
            if (!"commit".equals(requiredText(object, "type"))
                    || !operation.baseSha().equals(requiredSha(object, "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
            }

            JsonNode commit = object("/repos/" + repository + "/git/commits/"
                    + operation.baseSha());
            if (!operation.baseSha().equals(requiredSha(commit, "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
            }
            requiredSha(requiredObject(commit, "tree"), "sha");
        }

        private void verifyOptionalTree() {
            if (operation.expectedTreeSha() == null) {
                return;
            }
            JsonNode tree = object("/repos/" + repository + "/git/trees/"
                    + operation.expectedTreeSha());
            if (!operation.expectedTreeSha().equals(requiredSha(tree, "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.TREE_MISMATCH);
            }
        }

        private void verifyOptionalCommit() {
            if (operation.expectedCommitSha() == null) {
                return;
            }
            JsonNode commit = object("/repos/" + repository + "/git/commits/"
                    + operation.expectedCommitSha());
            if (!operation.expectedCommitSha().equals(requiredSha(commit, "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.COMMIT_MISMATCH);
            }
            JsonNode tree = requiredObject(commit, "tree");
            if (!operation.expectedTreeSha().equals(requiredSha(tree, "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.COMMIT_MISMATCH);
            }
            JsonNode parents = commit.get("parents");
            if (parents == null || !parents.isArray()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
            }
            if (parents.size() != 1 || !parents.get(0).isObject()
                    || !operation.baseSha().equals(requiredSha(parents.get(0), "sha"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.COMMIT_MISMATCH);
            }
        }

        private boolean verifyHeadReference() {
            JsonNode refs = array("/repos/" + repository + "/git/matching-refs/heads/"
                    + headBranch);
            String expectedRef = "refs/heads/" + headBranch;
            String commitSha = null;
            for (JsonNode raw : refs) {
                if (raw == null || !raw.isObject()) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
                }
                if (!expectedRef.equals(requiredText(raw, "ref"))) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
                }
                if (commitSha != null) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
                }
                JsonNode object = requiredObject(raw, "object");
                if (!"commit".equals(requiredText(object, "type"))) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
                }
                commitSha = requiredSha(object, "sha");
            }

            if (commitSha == null) {
                return false;
            }
            if (operation.expectedCommitSha() == null) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.UNKNOWN_COMMIT);
            }
            if (!operation.expectedCommitSha().equals(commitSha)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
            }
            return true;
        }

        private PullRequest findPullRequest(boolean requirePinnedBase) {
            String owner = repository.substring(0, repository.indexOf('/'));
            String encodedHead = encodeQuery(owner + ":" + headBranch);
            String encodedBase = encodeQuery(baseBranch);
            PullRequest match = null;
            int page = 1;
            while (true) {
                String path = "/repos/" + repository
                        + "/pulls?state=all&head=" + encodedHead
                        + "&base=" + encodedBase
                        + "&per_page=" + MAX_PR_PAGE_SIZE + "&page=" + page;
                GitHubAppTransport.Reply reply = call.read(path);
                JsonNode payload = reply.payload();
                if (payload == null || !payload.isArray()
                        || payload.size() > MAX_PR_PAGE_SIZE) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
                }
                for (JsonNode raw : payload) {
                    PullRequest candidate = verifyPullRequest(raw, requirePinnedBase);
                    if (match != null) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.DUPLICATE_PULL_REQUEST);
                    }
                    if (operation.prNumber() == null && !candidate.draft()) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_NOT_DRAFT);
                    }
                    if (operation.prNumber() != null
                            && operation.prNumber().longValue() != candidate.number()) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_DRIFT);
                    }
                    match = candidate;
                }
                if (!reply.hasNext()) {
                    return match;
                }
                if (page >= MAX_PR_PAGES) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.PAGINATION_EXHAUSTED);
                }
                page++;
            }
        }

        private PullRequest verifyPullRequest(JsonNode raw, boolean requirePinnedBase) {
            if (raw == null || !raw.isObject()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
            }
            long number = positiveLong(raw, "number");
            String state = requiredText(raw, "state");
            if (!"open".equals(state) && !"closed".equals(state)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_DRIFT);
            }
            boolean draft = requiredBoolean(raw, "draft");
            String url = requiredText(raw, "html_url");
            String expectedUrl = "https://github.com/" + repository + "/pull/" + number;
            if (!expectedUrl.equals(url)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_DRIFT);
            }

            JsonNode base = requiredObject(raw, "base");
            String reportedBaseSha = requiredSha(base, "sha");
            if (!baseBranch.equals(requiredText(base, "ref"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.BASE_DRIFT);
            }
            boolean baseDrift = !operation.baseSha().equals(reportedBaseSha);
            verifyPullRequestRepository(requiredObject(base, "repo"));

            JsonNode head = requiredObject(raw, "head");
            if (!headBranch.equals(requiredText(head, "ref"))) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_DRIFT);
            }
            verifyPullRequestRepository(requiredObject(head, "repo"));
            String headSha = requiredSha(head, "sha");
            if (operation.expectedCommitSha() == null) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.UNKNOWN_COMMIT);
            }
            if (!operation.expectedCommitSha().equals(headSha)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_DRIFT);
            }
            return new PullRequest(number, url, draft, baseDrift);
        }

        private void verifyPullRequestRepository(JsonNode repositoryPayload) {
            long reportedId = positiveLong(repositoryPayload, "id");
            String fullName = requiredText(repositoryPayload, "full_name");
            if (reportedId != remoteId || !repository.equals(fullName)) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.REPOSITORY_DRIFT);
            }
        }

        private DraftPrReconciliation.Observation withoutPullRequest(boolean refExists) {
            if (operation.prNumber() != null) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_MISSING);
            }
            return switch (operation.stage()) {
                case CLAIMED -> {
                    if (operation.expectedTreeSha() != null
                            || operation.expectedCommitSha() != null || refExists) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
                    }
                    yield new DraftPrReconciliation.Progress(
                            DraftPrOperation.Stage.CLAIMED, null, null);
                }
                case TREE_READY -> {
                    if (operation.expectedTreeSha() == null
                            || operation.expectedCommitSha() != null || refExists) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
                    }
                    yield new DraftPrReconciliation.Progress(
                            DraftPrOperation.Stage.TREE_READY,
                            operation.expectedTreeSha(), null);
                }
                case COMMIT_READY, REF_PENDING -> {
                    requireCommit();
                    yield new DraftPrReconciliation.Progress(
                            refExists ? DraftPrOperation.Stage.REF_READY
                                    : DraftPrOperation.Stage.COMMIT_READY,
                            operation.expectedTreeSha(), operation.expectedCommitSha());
                }
                case REF_READY -> {
                    requireCommit();
                    if (!refExists) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.CONFLICTING_REFERENCE);
                    }
                    yield new DraftPrReconciliation.Progress(
                            DraftPrOperation.Stage.REF_READY,
                            operation.expectedTreeSha(), operation.expectedCommitSha());
                }
                case PR_PENDING ->
                        throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_UNRESOLVED);
                case RECONCILIATION_REQUIRED -> {
                    if (operation.reconciliationFrom() != DraftPrOperation.Stage.REF_PENDING) {
                        throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
                    }
                    requireCommit();
                    yield new DraftPrReconciliation.Progress(
                            refExists ? DraftPrOperation.Stage.REF_READY : DraftPrOperation.Stage.COMMIT_READY,
                            operation.expectedTreeSha(), operation.expectedCommitSha());
                }
                case TREE_PENDING, COMMIT_PENDING ->
                        throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
                case PR_READY, SUCCEEDED ->
                        throw conflict(DraftPrReconciliation.Conflict.Reason.PULL_REQUEST_MISSING);
            };
        }

        private void requireCommit() {
            if (operation.expectedTreeSha() == null
                    || operation.expectedCommitSha() == null) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.UNVERIFIED_STATE);
            }
        }

        private JsonNode object(String path) {
            GitHubAppTransport.Reply reply = call.read(path);
            if (reply.hasNext()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PAGINATION_EXHAUSTED);
            }
            JsonNode payload = reply.payload();
            if (payload == null || !payload.isObject()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
            }
            return payload;
        }

        private JsonNode array(String path) {
            GitHubAppTransport.Reply reply = call.read(path);
            if (reply.hasNext()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.PAGINATION_EXHAUSTED);
            }
            JsonNode payload = reply.payload();
            if (payload == null || !payload.isArray()) {
                throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
            }
            return payload;
        }
    }

    private final class Call {
        private final String credential;
        private final long deadline = System.nanoTime() + TOTAL_DEADLINE_NANOS;
        private int requests;

        private Call(String credential) {
            this.credential = credential;
        }

        GitHubAppTransport.Reply read(String path) {
            if (++requests > MAX_REQUESTS) {
                throw GitCiReadException.unavailable();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw GitCiReadException.unavailable();
            }
            Duration timeout = Duration.ofNanos(
                    Math.min(remaining, REQUEST_TIMEOUT_NANOS));
            try {
                GitHubAppTransport.Reply reply = exchange.exchange(
                        path, credential, null, timeout);
                if (reply == null) {
                    throw conflict(DraftPrReconciliation.Conflict.Reason.MALFORMED_RESPONSE);
                }
                return reply;
            } catch (GitHubAppTransport.ProviderFailure failure) {
                throw readFailure(failure);
            } catch (IOException failure) {
                throw GitCiReadException.unavailable();
            }
        }
    }

    private record PullRequest(long number, String url, boolean draft, boolean baseDrift) {
    }

    private static final class ConflictSignal extends RuntimeException {
        private final DraftPrReconciliation.Conflict.Reason reason;

        private ConflictSignal(DraftPrReconciliation.Conflict.Reason reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }

        DraftPrReconciliation.Conflict.Reason reason() {
            return reason;
        }
    }
}
