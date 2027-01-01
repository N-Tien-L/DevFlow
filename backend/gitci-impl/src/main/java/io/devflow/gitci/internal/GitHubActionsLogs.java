package io.devflow.gitci.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * The monolith's GitHub log download for the split worker. Each token belongs to one connected repository and one
 * GitHub repository, so nobody can read private logs by connecting a repository that somebody else's token covers.
 */
public final class GitHubActionsLogs implements AutoCloseable {
    /** The whole download. It must end before the 30 second claim of the split worker. */
    private static final int BUDGET_SECONDS = 20;
    /** Plain logs rarely shrink more than 20 times. */
    private static final int MAX_EXPANSION_RATIO = 100;
    private static final int MAX_FILE_BYTES = 256 * 1024;

    private final GitHubActionsProperties properties;
    private final GitHubActionsReadClient client;
    private final CiLogSanitizer sanitizer;

    public record Run(UUID repositoryId, String remoteRepoId, String repositoryUrl, String runId, int attempt,
            String commitSha) {
    }

    /** Carries a code only. Messages of the HTTP client may name addresses with signatures. */
    public static final class Unavailable extends Exception {
        private final String code;
        private final String finalStatus;
        private final long delaySeconds;
        private final boolean notFound;
        private final boolean asked;

        Unavailable(GitHubActionsReadClient.FetchFailure failure) {
            super(failure.code, null, false, false);
            code = failure.code;
            delaySeconds = failure.delay;
            notFound = failure.kind == GitHubActionsReadClient.Kind.NOT_FOUND;
            asked = failure.kind != GitHubActionsReadClient.Kind.CIRCUIT_OPEN;
            finalStatus = switch (failure.kind) {
                case DENIED -> "PERMISSION_DENIED";
                case UNAVAILABLE -> "UNAVAILABLE";
                case TRANSIENT, NOT_FOUND, CIRCUIT_OPEN -> null;
            };
        }

        public String code() { return code; }
        /** The log status when another attempt cannot help, otherwise null. */
        public String finalStatus() { return finalStatus; }
        /** The wait after the given attempt, as in the monolith. */
        public long delaySeconds(int attempts) { return Math.max(delaySeconds, CiLogFetchWorker.backoff(attempts)); }
        /** GitHub may still be writing the log, so only the third such answer is final. */
        public boolean notFound() { return notFound; }
        /** False when no request was made, so the attempt does not count. */
        public boolean asked() { return asked; }
    }

    GitHubActionsLogs(GitHubActionsProperties properties, GitHubActionsReadClient client) {
        this.properties = properties;
        this.client = client;
        this.sanitizer = new CiLogSanitizer(properties);
    }

    /** Reads one {@code <repository ID> <GitHub repository ID> <token>} per line. */
    public static GitHubActionsLogs load(Path credentials, boolean evidence) throws IOException {
        var properties = properties(credentials);
        properties.setEvidenceEnabled(evidence);
        return new GitHubActionsLogs(properties, new GitHubActionsReadClient(properties));
    }

    static GitHubActionsProperties properties(Path file) throws IOException {
        var properties = new GitHubActionsProperties();
        properties.setBudgetSeconds(BUDGET_SECONDS);
        properties.setMaxExpansionRatio(MAX_EXPANSION_RATIO);
        Map<UUID, GitHubActionsProperties.Credential> tokens = new HashMap<>();
        try {
            byte[] content;
            try (var input = Files.newInputStream(file)) {
                content = input.readNBytes(MAX_FILE_BYTES + 1);
            }
            if (content.length > MAX_FILE_BYTES) throw new IllegalArgumentException();
            for (String line : new String(content, StandardCharsets.UTF_8).lines().map(String::strip).toList()) {
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+");
                if (parts.length != 3) throw new IllegalArgumentException();
                var credential = new GitHubActionsProperties.Credential();
                credential.setRepositoryId(parts[1]);
                credential.setToken(parts[2]);
                if (tokens.put(UUID.fromString(parts[0]), credential) != null) throw new IllegalArgumentException();
            }
            if (tokens.isEmpty()) throw new IllegalArgumentException();
            properties.setCredentials(tokens);
            properties.validate();
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            // Without the cause, which may quote the line.
            throw new IllegalStateException("The GitHub log credentials file is not valid");
        }
        return properties;
    }

    public boolean covers(UUID repositoryId, String remoteRepoId) {
        return properties.token(repositoryId, remoteRepoId) != null;
    }

    /** @param evidence null when nobody has looked for it, because it is turned off or the text is a whole log */
    public record Log(String text, CiEvidenceExtractor.Result evidence) {
        @Override public String toString() { return "Log[evidence=" + evidence + "]"; }
    }

    /** Returns the redacted lines around the errors. Asks {@code live} before each request. */
    public Log download(Run run, List<String> secrets, BooleanSupplier live) throws Unavailable {
        long deadline = System.nanoTime() + properties.budget().toNanos();
        try {
            var archive = client.fetch(new GitHubActionsReadClient.Target(run.repositoryId(), run.remoteRepoId(),
                    run.repositoryUrl(), run.runId(), run.attempt(), run.commitSha()), deadline, live);
            var hidden = Stream.concat(secrets.stream(),
                    Stream.of(properties.token(run.repositoryId(), run.remoteRepoId()))).toList();
            var excerpt = sanitizer.extract(archive, hidden, deadline);
            return new Log(excerpt.text(), excerpt.evidence());
        } catch (GitHubActionsReadClient.FetchFailure failure) {
            throw new Unavailable(failure);
        }
    }

    @Override
    public void close() throws IOException {
        client.close();
    }
}
